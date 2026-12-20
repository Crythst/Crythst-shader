package io.mikaple.crythst.shader.mixin.client;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import it.unimi.dsi.fastutil.objects.ReferenceList;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferViewCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.LongBuffer;
import java.util.List;

/**
 * Replaces {@link VulkanRenderPass}'s descriptor upload path so bindings
 * marked as storage images by Crythst are written with
 * {@code VK_DESCRIPTOR_TYPE_STORAGE_IMAGE} instead of a combined sampler.
 */
@Mixin(targets = "com.mojang.renderpearl.backend.vulkan.VulkanRenderPass", remap = false)
public abstract class VulkanRenderPassStorageMixin {
    @Shadow
    @Final
    private VulkanDevice device;
    @Shadow
    @Final
    private VulkanCommandEncoder encoder;
    @Shadow
    private VkCommandBuffer commandBuffer;
    @Shadow
    protected VulkanRenderPipeline pipeline;
    @Shadow
    private boolean anyDescriptorDirty;
    @Shadow
    protected ReferenceList<Object> uniforms;

    @Inject(method = "pushDescriptors", at = @At("HEAD"), cancellable = true, remap = false)
    private void crythst$pushDescriptors(CallbackInfo ci) {
        ci.cancel();
        if (!this.anyDescriptorDirty) {
            return;
        }
        if (this.pipeline == null) {
            return;
        }
        long descriptorSet = ((VulkanCommandEncoderAccessor) (Object) this.encoder)
                .crythst$allocateDescriptorSet(this.pipeline.descriptorSetLayout());
        List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms = this.pipeline.uniforms();
        MemoryStack stack = MemoryStack.stackPush();
        try {
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(uniforms.size(), stack);
            for (int i = 0; i < uniforms.size(); i++) {
                CompiledRenderPipeline.CreateInfo.Uniform uniform = uniforms.get(i);
                VkWriteDescriptorSet set = writes.get(i).sType$Default();
                set.dstBinding(uniform.binding());
                set.dstSet(descriptorSet);
                set.dstArrayElement(0);
                set.descriptorCount(1);
                Object uniformValue = this.uniforms.get(uniform.binding());
                if (uniformValue == null) {
                    throw new IllegalStateException("Missing uniform binding(" + uniform.binding()
                            + ") should be a " + uniform.type());
                }
                if (uniform.type() == UniformType.UNIFORM_BUFFER) {
                    GpuBufferSlice buffer = (GpuBufferSlice) uniformValue;
                    VkDescriptorBufferInfo.Buffer bufferInfo = VkDescriptorBufferInfo.calloc(1, stack);
                    bufferInfo.buffer(((VulkanGpuBuffer) buffer.buffer()).vkBuffer());
                    bufferInfo.offset(buffer.offset());
                    bufferInfo.range(buffer.length());
                    set.descriptorType(6);
                    set.pBufferInfo(bufferInfo);
                } else if (uniform.type() == UniformType.COMBINED_IMAGE_SAMPLER) {
                    TextureViewAndSampler value = (TextureViewAndSampler) uniformValue;
                    VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack);
                    if (uniform.gpuFormat() != null) {
                        // Crythst storage-image marker.
                        imageInfo.sampler(0L);
                        imageInfo.imageView(((VulkanGpuTextureView) value.view()).vkImageView());
                        imageInfo.imageLayout(1); // VK_IMAGE_LAYOUT_GENERAL
                        set.descriptorType(3); // VK_DESCRIPTOR_TYPE_STORAGE_IMAGE
                        set.pImageInfo(imageInfo);
                    } else {
                        imageInfo.sampler(((VulkanGpuSampler) value.sampler()).vkSampler());
                        imageInfo.imageView(((VulkanGpuTextureView) value.view()).vkImageView());
                        imageInfo.imageLayout(1);
                        set.descriptorType(1);
                        set.pImageInfo(imageInfo);
                    }
                } else if (uniform.type() == UniformType.TEXEL_BUFFER) {
                    GpuBufferSlice value = (GpuBufferSlice) uniformValue;
                    LongBuffer bufferViewPtr = stack.callocLong(1);
                    if (uniform.gpuFormat() == null) {
                        throw new IllegalStateException("Texel buffer uniform has no format");
                    }
                    VkBufferViewCreateInfo viewCreateInfo = VkBufferViewCreateInfo.calloc(stack).sType$Default();
                    viewCreateInfo.buffer(((VulkanGpuBuffer) value.buffer()).vkBuffer());
                    viewCreateInfo.offset(value.offset());
                    viewCreateInfo.range(value.length());
                    viewCreateInfo.format(com.mojang.renderpearl.backend.vulkan.VulkanConst.toVk(
                            uniform.gpuFormat()));
                    int result = VK12.vkCreateBufferView(this.device.vkDevice(), viewCreateInfo, null,
                            bufferViewPtr);
                    if (result != 0) {
                        throw new IllegalStateException("Couldn't create buffer view for texel buffer: "
                                + result);
                    }
                    long bufferViewHandle = bufferViewPtr.get(0);
                    ((VulkanCommandEncoderAccessor) (Object) this.encoder).crythst$queueForDestroy(
                            () -> VK12.vkDestroyBufferView(this.device.vkDevice(), bufferViewHandle, null));
                    set.descriptorType(4);
                    set.pTexelBufferView(bufferViewPtr);
                } else if (uniform.type() == UniformType.INPUT_ATTACHMENT) {
                    VulkanGpuTextureView value = (VulkanGpuTextureView) uniformValue;
                    VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack);
                    imageInfo.sampler(0L);
                    imageInfo.imageView(value.vkImageView());
                    imageInfo.imageLayout(1);
                    set.descriptorType(10);
                    set.pImageInfo(imageInfo);
                }
            }
            writes.position(0);
            writes.limit(uniforms.size());
            VK12.vkUpdateDescriptorSets(this.device.vkDevice(), writes, null);
            VK12.vkCmdBindDescriptorSets(this.commandBuffer, 0, this.pipeline.pipelineLayout(),
                    0, stack.longs(descriptorSet), null);
        } finally {
            stack.close();
        }
        this.anyDescriptorDirty = false;
    }
}
