package io.mikaple.crythst.shader.render;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.api.pipeline.StencilTest;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import com.mojang.renderpearl.frontend.shaders.PipelineValidator;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.objects.Object2IntMaps;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceLists;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputDivisorStateCreateInfoEXT;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkStencilOpState;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDivisorDescriptionEXT;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;

/**
 * Compiles RenderPearl pipelines that contain storage-image uniforms.
 *
 * <p>RenderPearl's public {@link UniformType} enum has no storage-image entry.
 * Crythst marks storage-image uniforms by passing
 * {@link UniformType#COMBINED_IMAGE_SAMPLER} together with a non-null
 * {@code gpuFormat} marker. This class builds the descriptor set layout and
 * pipeline layout using {@code VK_DESCRIPTOR_TYPE_STORAGE_IMAGE} for those
 * bindings and wraps the result in a regular {@link FrontendRenderPipeline}.
 * The matching descriptor-write path lives in
 * {@code VulkanRenderPassStorageMixin}.</p>
 */
final class StoragePipelineCompiler {
    static final GpuFormat STORAGE_IMAGE_MARKER = GpuFormat.RGBA16_FLOAT;

    private StoragePipelineCompiler() {
    }

    static boolean isStorageImageUniform(CompiledRenderPipeline.CreateInfo.Uniform uniform) {
        return uniform != null && uniform.type() == UniformType.COMBINED_IMAGE_SAMPLER
                && uniform.gpuFormat() != null;
    }

    static boolean hasStorageImage(CompiledRenderPipeline.CreateInfo info) {
        for (CompiledRenderPipeline.CreateInfo.Uniform uniform : info.uniforms()) {
            if (isStorageImageUniform(uniform)) {
                return true;
            }
        }
        return false;
    }

    static CompiledRenderPipeline compile(GpuDevice device, CompiledRenderPipeline.CreateInfo info,
                                          List<SpvModule> modules) {
        if (!hasStorageImage(info)) {
            CompiledRenderPipeline.Pending pending = device.compilePipeline(info);
            for (SpvModule module : modules) {
                module.close();
            }
            return pending.finishCompile();
        }
        try {
            PipelineValidator.validatePipelineCreateInfo(device.getDeviceInfo(), info);
            VulkanDevice vulkanDevice = VulkanCompute.unwrapDevice(device);
            VulkanRenderPipeline backend = compileBackend(vulkanDevice, info);
            List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms = info.uniforms();
            IntList usedVertexBufferSlots = new IntArrayList();
            for (CompiledRenderPipeline.CreateInfo.VertexBuffer vertexBuffer : info.vertexBuffers()) {
                usedVertexBufferSlots.add(vertexBuffer.bufferSlot());
            }
            Object2IntOpenHashMap<String> uniformBindings = new Object2IntOpenHashMap<>();
            for (CompiledRenderPipeline.CreateInfo.Uniform uniform : uniforms) {
                uniformBindings.put(uniform.name(), uniform.binding());
            }
            return new FrontendRenderPipeline(
                    info.name(),
                    backend,
                    usedVertexBufferSlots,
                    Object2IntMaps.unmodifiable(uniformBindings),
                    uniforms,
                    ReferenceLists.unmodifiable(new ReferenceArrayList<>(info.colorTargetStates())),
                    info.depthStencilState() != null,
                    info.pushConstantsSize(),
                    info.subpass());
        } catch (Throwable error) {
            if (error instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("Could not compile storage-image pipeline " + info.name(), error);
        } finally {
            for (SpvModule module : modules) {
                module.close();
            }
        }
    }

    private static VulkanRenderPipeline compileBackend(VulkanDevice device,
                                                       CompiledRenderPipeline.CreateInfo pipelineCreateInfo) {
        long descriptorSetLayout;
        MemoryStack stack = MemoryStack.stackPush();
        try {
            int descriptorCount = pipelineCreateInfo.uniforms().size();
            VkDescriptorSetLayoutBinding.Buffer bindings =
                    VkDescriptorSetLayoutBinding.calloc(descriptorCount, stack);
            for (int i = 0; i < descriptorCount; i++) {
                VkDescriptorSetLayoutBinding binding = VkDescriptorSetLayoutBinding.calloc(stack);
                CompiledRenderPipeline.CreateInfo.Uniform uniform = pipelineCreateInfo.uniforms().get(i);
                int descriptorType;
                if (isStorageImageUniform(uniform)) {
                    descriptorType = 3; // VK_DESCRIPTOR_TYPE_STORAGE_IMAGE
                } else {
                    descriptorType = switch (uniform.type()) {
                        case UNIFORM_BUFFER -> 6;
                        case COMBINED_IMAGE_SAMPLER -> 1;
                        case TEXEL_BUFFER -> 4;
                        case INPUT_ATTACHMENT -> 10;
                    };
                }
                binding.descriptorType(descriptorType);
                binding.descriptorCount(1);
                binding.binding(uniform.binding());
                binding.stageFlags(16); // FRAGMENT
                if (uniform.type() != UniformType.INPUT_ATTACHMENT) {
                    binding.stageFlags(binding.stageFlags() | 1); // VERTEX
                }
                bindings.put(binding);
            }
            bindings.flip();
            VkDescriptorSetLayoutCreateInfo setCreateInfo =
                    VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default();
            setCreateInfo.pBindings(bindings);
            LongBuffer pointer = stack.callocLong(1);
            VulkanUtils.crashIfFailure(device,
                    VK12.vkCreateDescriptorSetLayout(device.vkDevice(), setCreateInfo, null, pointer),
                    "Can't create descriptor set layout for " + pipelineCreateInfo.name());
            descriptorSetLayout = pointer.get(0);
        } finally {
            stack.close();
        }

        long pipelineLayout;
        stack = MemoryStack.stackPush();
        try {
            VkPipelineLayoutCreateInfo createInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default();
            if (pipelineCreateInfo.pushConstantsSize() != 0) {
                VkPushConstantRange.Buffer range = VkPushConstantRange.calloc(1, stack);
                range.stageFlags(Integer.MAX_VALUE);
                range.offset(0);
                range.size(pipelineCreateInfo.pushConstantsSize());
                createInfo.pPushConstantRanges(range);
            }
            createInfo.pSetLayouts(stack.longs(descriptorSetLayout));
            LongBuffer pointer = stack.callocLong(1);
            VulkanUtils.crashIfFailure(device,
                    VK12.vkCreatePipelineLayout(device.vkDevice(), createInfo, null, pointer),
                    "Can't create pipeline layout for " + pipelineCreateInfo.name());
            pipelineLayout = pointer.get(0);
        } finally {
            stack.close();
        }

        LongList compiledShaderModules = new LongArrayList();
        stack = MemoryStack.stackPush();
        try {
            VkPipelineShaderStageCreateInfo.Buffer shaderStages =
                    VkPipelineShaderStageCreateInfo.calloc(pipelineCreateInfo.shaders().size(), stack);
            for (SpvModule shader : pipelineCreateInfo.shaders()) {
                VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack).sType$Default()
                        .pCode(shader.spv());
                LongBuffer pointer = stack.callocLong(1);
                VulkanUtils.crashIfFailure(device,
                        VK12.vkCreateShaderModule(device.vkDevice(), info, null, pointer),
                        "Can't compile " + shader.name() + " (" + shader.type() + ") for pipeline "
                                + pipelineCreateInfo.name());
                long module = pointer.get(0);
                compiledShaderModules.add(module);
                ByteBuffer entryPoint = stack.UTF8(shader.entryPoint());
                VkPipelineShaderStageCreateInfo stage = VkPipelineShaderStageCreateInfo.calloc(stack)
                        .sType$Default()
                        .stage(VulkanConst.toVk(shader.type()))
                        .module(module)
                        .pName(entryPoint);
                shaderStages.put(stage);
            }
            shaderStages.flip();

            List<CompiledRenderPipeline.CreateInfo.VertexBuffer> vertexBindings =
                    pipelineCreateInfo.vertexBuffers();
            org.lwjgl.vulkan.VkVertexInputBindingDescription.Buffer vertexBindingDescriptions =
                    VkVertexInputBindingDescription.calloc(vertexBindings.size(), stack);
            org.lwjgl.vulkan.VkVertexInputBindingDivisorDescriptionEXT.Buffer vertexBindingDivisorDescriptions =
                    VkVertexInputBindingDivisorDescriptionEXT.calloc(vertexBindings.size(), stack);
            for (CompiledRenderPipeline.CreateInfo.VertexBuffer vertexBinding : vertexBindings) {
                VkVertexInputBindingDescription bindingDescription = VkVertexInputBindingDescription.calloc(stack)
                        .binding(vertexBinding.bufferSlot())
                        .stride(vertexBinding.stride())
                        .inputRate(vertexBinding.stepRate() > 0 ? 1 : 0);
                vertexBindingDescriptions.put(bindingDescription);
                if (vertexBinding.stepRate() > 0) {
                    org.lwjgl.vulkan.VkVertexInputBindingDivisorDescriptionEXT divisorBinding =
                            VkVertexInputBindingDivisorDescriptionEXT.calloc(stack)
                                    .binding(vertexBinding.bufferSlot())
                                    .divisor(vertexBinding.stepRate());
                    vertexBindingDivisorDescriptions.put(divisorBinding);
                }
            }
            vertexBindingDescriptions.flip();
            vertexBindingDivisorDescriptions.flip();
            VkVertexInputAttributeDescription.Buffer vertexAttributeDescriptions =
                    VkVertexInputAttributeDescription.calloc(
                            pipelineCreateInfo.attribBindings().size(), stack);
            for (CompiledRenderPipeline.CreateInfo.AttribBinding attribBinding
                    : pipelineCreateInfo.attribBindings()) {
                VkVertexInputAttributeDescription attributeDescription =
                        VkVertexInputAttributeDescription.calloc(stack)
                                .location(attribBinding.location())
                                .binding(attribBinding.bufferSlot())
                                .offset(attribBinding.offset())
                                .format(VulkanConst.toVk(attribBinding.format()));
                vertexAttributeDescriptions.put(attributeDescription);
            }
            vertexAttributeDescriptions.flip();
            VkPipelineVertexInputDivisorStateCreateInfoEXT vertexInputDivisorState =
                    VkPipelineVertexInputDivisorStateCreateInfoEXT.calloc(stack)
                            .sType$Default()
                            .pVertexBindingDivisors(vertexBindingDivisorDescriptions);
            VkPipelineVertexInputStateCreateInfo vertexInputState =
                    VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                            .pVertexAttributeDescriptions(vertexAttributeDescriptions)
                            .pVertexBindingDescriptions(vertexBindingDescriptions);
            if (vertexInputDivisorState.vertexBindingDivisorCount() > 0) {
                vertexInputState.pNext(vertexInputDivisorState);
            }
            VkPipelineInputAssemblyStateCreateInfo inputAssemblyState =
                    VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
                            .topology(VulkanConst.toVk(pipelineCreateInfo.primitiveTopology()));
            VkPipelineRasterizationStateCreateInfo rasterizationState =
                    VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
                            .polygonMode(VulkanConst.toVk(pipelineCreateInfo.polygonMode()))
                            .cullMode(pipelineCreateInfo.cull() ? 2 : 0)
                            .frontFace(1)
                            .lineWidth(1.0F);
            VkPipelineDepthStencilStateCreateInfo vkDepthStencilState =
                    VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default();
            DepthStencilState depthStencilState = pipelineCreateInfo.depthStencilState();
            if (depthStencilState != null) {
                rasterizationState.depthBiasEnable(depthStencilState.depthBiasConstant() != 0.0F
                        || depthStencilState.depthBiasScaleFactor() != 0.0F);
                rasterizationState.depthBiasConstantFactor(depthStencilState.depthBiasConstant());
                rasterizationState.depthBiasSlopeFactor(depthStencilState.depthBiasScaleFactor());
                vkDepthStencilState.depthTestEnable(true);
                vkDepthStencilState.depthWriteEnable(depthStencilState.writeDepth());
                vkDepthStencilState.depthCompareOp(VulkanConst.toVk(depthStencilState.depthTest()));
                StencilTest stencilTest = depthStencilState.stencilTest();
                if (stencilTest != null) {
                    vkDepthStencilState.stencilTestEnable(true);
                    setupStencilState(stencilTest.front(), vkDepthStencilState.front());
                    setupStencilState(stencilTest.back(), vkDepthStencilState.back());
                }
            }
            VkPipelineColorBlendAttachmentState.Buffer blendAttachments =
                    VkPipelineColorBlendAttachmentState.calloc(
                            pipelineCreateInfo.subpass().colorAttachments().size(), stack);
            List<ColorTargetState> colorTargetStates = pipelineCreateInfo.colorTargetStates();
            for (int i = 0; i < colorTargetStates.size(); i++) {
                ColorTargetState state = colorTargetStates.get(i);
                VkPipelineColorBlendAttachmentState attachment = blendAttachments.get(i);
                if (state == null) {
                    attachment.colorWriteMask(0);
                } else {
                    attachment.colorWriteMask(VulkanConst.toVk(state));
                    if (state.blendFunction().isPresent()) {
                        com.mojang.renderpearl.api.pipeline.BlendFunction blendFunction =
                                state.blendFunction().get();
                        attachment.blendEnable(true);
                        attachment.colorBlendOp(VulkanConst.toVk(blendFunction.color().op()));
                        attachment.alphaBlendOp(VulkanConst.toVk(blendFunction.alpha().op()));
                        attachment.dstAlphaBlendFactor(VulkanConst.toVk(blendFunction.alpha().destFactor()));
                        attachment.dstColorBlendFactor(VulkanConst.toVk(blendFunction.color().destFactor()));
                        attachment.srcAlphaBlendFactor(VulkanConst.toVk(blendFunction.alpha().sourceFactor()));
                        attachment.srcColorBlendFactor(VulkanConst.toVk(blendFunction.color().sourceFactor()));
                    }
                }
            }
            VkPipelineColorBlendStateCreateInfo colorBlendState =
                    VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default()
                            .pAttachments(blendAttachments);
            VkPipelineViewportStateCreateInfo viewportState =
                    VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default()
                            .scissorCount(1).viewportCount(1);
            VkPipelineMultisampleStateCreateInfo multisampleState =
                    VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
                            .rasterizationSamples(1).sampleShadingEnable(false);
            VkPipelineDynamicStateCreateInfo dynamicStateInfo =
                    VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
                            .pDynamicStates(stack.ints(1, 0));
            VkGraphicsPipelineCreateInfo.Buffer createInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack)
                    .sType$Default()
                    .flags(0)
                    .pStages(shaderStages)
                    .pVertexInputState(vertexInputState)
                    .pInputAssemblyState(inputAssemblyState)
                    .pRasterizationState(rasterizationState)
                    .pDepthStencilState(vkDepthStencilState)
                    .pColorBlendState(colorBlendState)
                    .pViewportState(viewportState)
                    .pMultisampleState(multisampleState)
                    .pDynamicState(dynamicStateInfo)
                    .layout(pipelineLayout)
                    .renderPass(device.renderpassCache().getRenderPass(
                            pipelineCreateInfo.subpass().renderPassLayout()))
                    .subpass(pipelineCreateInfo.subpass().index());
            LongBuffer pointer = stack.callocLong(1);
            VulkanUtils.crashIfFailure(device,
                    VK12.vkCreateGraphicsPipelines(device.vkDevice(), 0L, createInfo, null, pointer),
                    "Can't compile pipeline " + pipelineCreateInfo.name());
            long pipeline = pointer.get(0);
            return new VulkanRenderPipeline(device, pipeline, pipelineLayout, descriptorSetLayout,
                    compiledShaderModules, pipelineCreateInfo.uniforms());
        } finally {
            stack.close();
        }
    }

    private static void setupStencilState(StencilTest.PerFace face, VkStencilOpState vkState) {
        vkState.failOp(VulkanConst.toVk(face.fail()));
        vkState.passOp(VulkanConst.toVk(face.pass()));
        vkState.depthFailOp(VulkanConst.toVk(face.depthFail()));
        vkState.compareOp(VulkanConst.toVk(face.compare()));
        vkState.compareMask(face.compareMask());
        vkState.writeMask(face.writeMask());
        vkState.reference(face.reference());
    }
}
