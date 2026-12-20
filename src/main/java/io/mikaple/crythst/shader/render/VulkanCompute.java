package io.mikaple.crythst.shader.render;

import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.vulkan.Destroyable;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.frontend.FrontendCommandEncoder;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageSubresourceLayers;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal Vulkan compute bridge layered on RenderPearl's Vulkan backend.
 *
 * <p>RenderPearl's public API has no compute pipeline or storage image/buffer
 * usage, but its Vulkan backend is backed by LWJGL Vulkan and records all
 * commands into a single persistent {@code VkCommandBuffer}. We create compute
 * pipelines and descriptor sets directly with LWJGL and record dispatch
 * commands into that same command buffer so compute passes execute in stream
 * order between RenderPearl render passes.</p>
 */
final class VulkanCompute {
    static final int USAGE_STORAGE_IMAGE = 0x100000;
    static final java.util.concurrent.atomic.AtomicInteger POOLS_CREATED = new java.util.concurrent.atomic.AtomicInteger();
    static final java.util.concurrent.atomic.AtomicInteger POOLS_DESTROYED = new java.util.concurrent.atomic.AtomicInteger();

    record ResourceSpec(String name, String kind, int binding, String glslType) {
    }

    record Binding(long imageView, long sampler, long buffer, long offset, long range) {
        static Binding image(long view, long sampler) {
            return new Binding(view, sampler, 0L, 0L, 0L);
        }

        static Binding buffer(long buffer, long range) {
            return new Binding(0L, 0L, buffer, 0L, range);
        }
    }

    static final class Pipeline implements Destroyable {
        final String key;
        final long setLayout;
        final long layout;
        final long pipeline;
        final List<ResourceSpec> resources;
        private final VkDeviceRef device;
        private boolean destroyed;

        Pipeline(String key, VkDeviceRef device, long setLayout, long layout, long pipeline,
                 List<ResourceSpec> resources) {
            this.key = key;
            this.device = device;
            this.setLayout = setLayout;
            this.layout = layout;
            this.pipeline = pipeline;
            this.resources = resources;
        }

        @Override
        public void destroy() {
            if (destroyed) {
                return;
            }
            destroyed = true;
            if (pipeline != 0L) {
                VK10.vkDestroyPipeline(device.vk, pipeline, null);
            }
            if (layout != 0L) {
                VK10.vkDestroyPipelineLayout(device.vk, layout, null);
            }
            if (setLayout != 0L) {
                VK10.vkDestroyDescriptorSetLayout(device.vk, setLayout, null);
            }
        }
    }

    private static final class VkDeviceRef {
        final org.lwjgl.vulkan.VkDevice vk;

        VkDeviceRef(org.lwjgl.vulkan.VkDevice vk) {
            this.vk = vk;
        }
    }

    private static final class PoolDestroyer implements Destroyable {
        final VkDeviceRef device;
        final long pool;

        PoolDestroyer(VkDeviceRef device, long pool) {
            this.device = device;
            this.pool = pool;
        }

        @Override
        public void destroy() {
            if (pool != 0L) {
                VK10.vkDestroyDescriptorPool(device.vk, pool, null);
            }
        }
    }

    private static final Method COMMAND_BUFFER_METHOD;
    private static final Field COMMAND_ENCODER_CURRENT_COMMAND_BUFFER;

    static {
        try {
            COMMAND_BUFFER_METHOD = VulkanCommandEncoder.class.getDeclaredMethod("commandBuffer");
            COMMAND_BUFFER_METHOD.setAccessible(true);
            Field f = null;
            try {
                f = VulkanCommandEncoder.class.getDeclaredField("currentCommandBuffer");
                f.setAccessible(true);
            } catch (Throwable ignored) {
            }
            COMMAND_ENCODER_CURRENT_COMMAND_BUFFER = f;
        } catch (Throwable error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    final VulkanDevice device;
    final VulkanCommandEncoder encoder;
    final VkDeviceRef vk;
    final VkCommandBuffer commandBuffer;
    private final long pipelineCache;
    private final Map<String, Pipeline> pipelines = new LinkedHashMap<>();
    private final long[] framePools = new long[4];
    private int framePoolCursor;
    private boolean closed;

    VulkanCompute(GpuDevice gpuDevice, CommandEncoder encoder) {
        this.device = unwrapDevice(gpuDevice);
        this.encoder = unwrapEncoder(encoder);
        this.vk = new VkDeviceRef(this.device.vkDevice());
        try {
            this.commandBuffer = (VkCommandBuffer) COMMAND_BUFFER_METHOD.invoke(this.encoder);
        } catch (Throwable error) {
            throw new IllegalStateException("Could not access RenderPearl command buffer", error);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            int result = VK10.vkCreatePipelineCache(vk.vk,
                    VkPipelineCacheCreateInfo.calloc(stack).sType$Default(), null, handle);
            if (result != 0) {
                throw new IllegalStateException("vkCreatePipelineCache failed: " + result);
            }
            this.pipelineCache = handle.get(0);
        }
    }

    static VulkanDevice unwrapDevice(GpuDevice device) {
        Object current = device;
        for (int depth = 0; depth < 8 && current != null; depth++) {
            if (current instanceof VulkanDevice vk) {
                return vk;
            }
            Object next = readField(current, "backend");
            if (next == null) {
                next = readField(current, "delegate");
            }
            if (next == null) {
                next = readField(current, "device");
            }
            if (next == current) {
                break;
            }
            current = next;
        }
        throw new IllegalStateException("Could not unwrap VulkanDevice from " + (device == null ? "null" : device.getClass().getName()));
    }

    static VulkanCommandEncoder unwrapEncoder(CommandEncoder encoder) {
        if (encoder instanceof VulkanCommandEncoder direct) {
            return direct;
        }
        if (encoder instanceof FrontendCommandEncoder frontend) {
            Object backend = frontend.backend();
            if (backend instanceof VulkanCommandEncoder vulkan) {
                return vulkan;
            }
        }
        Object backend = readField(encoder, "backend");
        if (backend instanceof VulkanCommandEncoder vulkan) {
            return vulkan;
        }
        throw new IllegalStateException("Could not unwrap VulkanCommandEncoder from "
                + (encoder == null ? "null" : encoder.getClass().getName()));
    }

    private static Object readField(Object target, String name) {
        if (target == null) {
            return null;
        }
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    /** Returns the VkCommandBuffer RenderPearl is currently recording into. */
    static VkCommandBuffer currentCommandBuffer(CommandEncoder encoder) {
        return currentCommandBuffer(unwrapEncoder(encoder));
    }

    static VkCommandBuffer currentCommandBuffer(VulkanCommandEncoder vkEncoder) {
        try {
            return (VkCommandBuffer) COMMAND_BUFFER_METHOD.invoke(vkEncoder);
        } catch (Throwable error) {
            throw new IllegalStateException("Could not access Vulkan command buffer", error);
        }
    }

    VkCommandBuffer commandBuffer() {
        try {
            VkCommandBuffer current = (VkCommandBuffer) COMMAND_BUFFER_METHOD.invoke(encoder);
            if (current != null) {
                return current;
            }
        } catch (Throwable ignored) {
        }
        return commandBuffer;
    }

    long beginFramePool() {
        int slot = framePoolCursor++ & (framePools.length - 1);
        long pool = framePools[slot];
        if (pool == 0L) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(4, stack);
                sizes.get(0).type(1).descriptorCount(4096); // COMBINED_IMAGE_SAMPLER
                sizes.get(1).type(3).descriptorCount(256); // STORAGE_IMAGE
                sizes.get(2).type(6).descriptorCount(128); // UNIFORM_BUFFER
                sizes.get(3).type(7).descriptorCount(128); // STORAGE_BUFFER
                VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                        .sType$Default()
                        .maxSets(64)
                        .pPoolSizes(sizes);
                LongBuffer handle = stack.mallocLong(1);
                int result = VK10.vkCreateDescriptorPool(vk.vk, info, null, handle);
                if (result != 0) {
                    throw new IllegalStateException("vkCreateDescriptorPool failed: " + result);
                }
                pool = handle.get(0);
                framePools[slot] = pool;
                POOLS_CREATED.incrementAndGet();
            }
        } else {
            int result = VK10.vkResetDescriptorPool(vk.vk, pool, 0);
            if (result != 0) {
                throw new IllegalStateException("vkResetDescriptorPool failed: " + result);
            }
        }
        return pool;
    }

    void copyImage3D(long srcImage, long dstImage, int width, int height, int depth) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
            VkImageSubresourceLayers srcLayers = region.get(0).srcSubresource();
            srcLayers.aspectMask(1).mipLevel(0).baseArrayLayer(0).layerCount(1);
            VkImageSubresourceLayers dstLayers = region.get(0).dstSubresource();
            dstLayers.aspectMask(1).mipLevel(0).baseArrayLayer(0).layerCount(1);
            region.get(0).srcOffset().set(0, 0, 0);
            region.get(0).dstOffset().set(0, 0, 0);
            region.get(0).extent().set(width, height, depth);
            VK10.vkCmdCopyImage(commandBuffer(), srcImage, 1, dstImage, 1, region);
        }
        barrier();
    }

    void barrier() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VulkanCommandEncoder.memoryBarrier(commandBuffer(), stack);
        }
    }

    Pipeline pipeline(String key, byte[] spirv, List<ResourceSpec> resources) {
        Pipeline existing = pipelines.get(key);
        if (existing != null) {
            return existing;
        }
        Pipeline created = createPipeline(key, spirv, resources);
        pipelines.put(key, created);
        return created;
    }

    private Pipeline createPipeline(String key, byte[] spirv, List<ResourceSpec> resources) {
        long setLayout = 0L;
        long layout = 0L;
        long module = 0L;
        long pipeline = 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int count = resources.size();
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(count, stack);
            for (int i = 0; i < count; i++) {
                ResourceSpec resource = resources.get(i);
                bindings.get(i)
                        .binding(resource.binding())
                        .descriptorType(vkDescriptorType(resource.kind()))
                        .descriptorCount(1)
                        .stageFlags(0x20); // VK_SHADER_STAGE_COMPUTE_BIT
            }
            VkDescriptorSetLayoutCreateInfo setInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType$Default()
                    .pBindings(bindings);
            LongBuffer handle = stack.mallocLong(1);
            int result = VK10.vkCreateDescriptorSetLayout(vk.vk, setInfo, null, handle);
            if (result != 0) {
                throw new IllegalStateException("vkCreateDescriptorSetLayout failed for " + key + ": " + result);
            }
            setLayout = handle.get(0);

            VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType$Default()
                    .pSetLayouts(stack.longs(setLayout));
            result = VK10.vkCreatePipelineLayout(vk.vk, layoutInfo, null, handle);
            if (result != 0) {
                throw new IllegalStateException("vkCreatePipelineLayout failed for " + key + ": " + result);
            }
            layout = handle.get(0);

            ByteBuffer code = MemoryUtil.memAlloc(spirv.length);
            try {
                code.put(spirv).flip();
                VkShaderModuleCreateInfo moduleInfo = VkShaderModuleCreateInfo.calloc(stack)
                        .sType$Default()
                        .pCode(code);
                result = VK10.vkCreateShaderModule(vk.vk, moduleInfo, null, handle);
                if (result != 0) {
                    throw new IllegalStateException("vkCreateShaderModule failed for " + key + ": " + result);
                }
                module = handle.get(0);
            } finally {
                MemoryUtil.memFree(code);
            }

            VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack);
            info.get(0).sType$Default().layout(layout);
            info.get(0).stage().sType$Default().stage(0x20).module(module).pName(stack.UTF8("main"));
            result = VK10.vkCreateComputePipelines(vk.vk, pipelineCache, info, null, handle);
            if (result != 0) {
                throw new IllegalStateException("vkCreateComputePipelines failed for " + key + ": " + result);
            }
            pipeline = handle.get(0);
        } finally {
            if (module != 0L) {
                VK10.vkDestroyShaderModule(vk.vk, module, null);
            }
        }
        if (setLayout == 0L || layout == 0L || pipeline == 0L) {
            if (pipeline != 0L) VK10.vkDestroyPipeline(vk.vk, pipeline, null);
            if (layout != 0L) VK10.vkDestroyPipelineLayout(vk.vk, layout, null);
            if (setLayout != 0L) VK10.vkDestroyDescriptorSetLayout(vk.vk, setLayout, null);
            throw new IllegalStateException("Compute pipeline creation failed for " + key);
        }
        return new Pipeline(key, vk, setLayout, layout, pipeline, List.copyOf(resources));
    }

    void dispatch(Pipeline pipeline, long pool, List<Binding> bindings, int groupsX, int groupsY, int groupsZ) {
        if (groupsX <= 0 || groupsY <= 0 || groupsZ <= 0) {
            return;
        }
        if (bindings.size() != pipeline.resources.size()) {
            throw new IllegalArgumentException("Binding count mismatch for " + pipeline.key + ": expected "
                    + pipeline.resources.size() + ", got " + bindings.size());
        }
        VkCommandBuffer cmd = commandBuffer();
        barrier();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetAllocateInfo allocateInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType$Default()
                    .descriptorPool(pool)
                    .pSetLayouts(stack.longs(pipeline.setLayout));
            LongBuffer setHandle = stack.mallocLong(1);
            int result = VK10.vkAllocateDescriptorSets(vk.vk, allocateInfo, setHandle);
            if (result != 0) {
                throw new IllegalStateException("vkAllocateDescriptorSets failed for " + pipeline.key + ": " + result);
            }
            long descriptorSet = setHandle.get(0);

            int count = pipeline.resources.size();
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(count, stack);
            for (int i = 0; i < count; i++) {
                ResourceSpec resource = pipeline.resources.get(i);
                Binding binding = bindings.get(i);
                VkWriteDescriptorSet write = writes.get(i);
                write.sType$Default()
                        .dstSet(descriptorSet)
                        .dstBinding(resource.binding())
                        .dstArrayElement(0)
                        .descriptorCount(1)
                        .descriptorType(vkDescriptorType(resource.kind()));
                switch (resource.kind()) {
                    case "COMBINED_SAMPLER" -> {
                        VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
                        info.get(0).imageView(binding.imageView())
                                .sampler(binding.sampler())
                                .imageLayout(1); // VK_IMAGE_LAYOUT_GENERAL
                        write.pImageInfo(info);
                    }
                    case "STORAGE_IMAGE" -> {
                        VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
                        info.get(0).imageView(binding.imageView())
                                .sampler(0L)
                                .imageLayout(1); // VK_IMAGE_LAYOUT_GENERAL
                        write.pImageInfo(info);
                    }
                    case "UNIFORM_BUFFER", "STORAGE_BUFFER" -> {
                        VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack);
                        info.get(0).buffer(binding.buffer())
                                .offset(binding.offset())
                                .range(binding.range() > 0 ? binding.range() : VK10.VK_WHOLE_SIZE);
                        write.pBufferInfo(info);
                    }
                    default -> throw new IllegalArgumentException("Unknown compute resource kind " + resource.kind());
                }
            }
            VK10.vkUpdateDescriptorSets(vk.vk, writes, null);
            VK10.vkCmdBindPipeline(cmd, 1, pipeline.pipeline); // VK_PIPELINE_BIND_POINT_COMPUTE
            VK10.vkCmdBindDescriptorSets(cmd, 1, pipeline.layout, 0,
                    stack.longs(descriptorSet), null);
            VK10.vkCmdDispatch(cmd, groupsX, groupsY, groupsZ);
        }
        barrier();
    }

    private static int vkDescriptorType(String kind) {
        return switch (kind) {
            case "UNIFORM_BUFFER" -> 6;
            case "STORAGE_BUFFER" -> 7;
            case "COMBINED_SAMPLER" -> 1;
            case "STORAGE_IMAGE" -> 3;
            default -> throw new IllegalArgumentException("Unknown compute resource kind: " + kind);
        };
    }

    void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (Pipeline pipeline : pipelines.values()) {
            encoder.queueForDestroy(pipeline);
        }
        pipelines.clear();
        for (int i = 0; i < framePools.length; i++) {
            if (framePools[i] != 0L) {
                encoder.queueForDestroy(new PoolDestroyer(vk, framePools[i]));
                framePools[i] = 0L;
            }
        }
        if (pipelineCache != 0L) {
            VK10.vkDestroyPipelineCache(vk.vk, pipelineCache, null);
        }
    }
}
