package io.mikaple.crythst.shader.render;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanTransientMemory;
import io.mikaple.crythst.shader.mixin.client.VulkanCommandEncoderAccessor;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

/**
 * Minimal 3D Vulkan texture wrapper. RenderPearl's GpuTexture is always 2D;
 * this subclass keeps the public GpuTexture/GpuTextureView API while backing
 * shader pack 3D LUTs with a real VK_IMAGE_TYPE_3D image and a 3D image view
 * (see VulkanGpuTextureViewMixin).
 */
final class VulkanTexture3D extends VulkanGpuTexture {
    static final int USAGE_3D_FLAG = 0x200000;

    private final VulkanDevice device;
    private final long rawImage;
    private final long rawAllocation;
    private final int depth;
    private boolean rawDestroyed;

    VulkanTexture3D(VulkanDevice device, String label, GpuFormat format,
                    int width, int height, int depth) {
        this(device, label, format, width, height, depth, false);
    }

    VulkanTexture3D(VulkanDevice device, String label, GpuFormat format,
                    int width, int height, int depth, boolean storage) {
        super(device, GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST
                        | GpuTexture.USAGE_COPY_SRC
                        | USAGE_3D_FLAG | (storage ? VulkanCompute.USAGE_STORAGE_IMAGE : 0),
                label, format, width, height, 1, 1);
        this.device = device;
        this.depth = Math.max(1, depth);
        long[] handles = createRawImage(device, label, format, width, height, this.depth, storage);
        this.rawImage = handles[0];
        this.rawAllocation = handles[1];
        device.instance().debug().setObjectName(device.vkDevice(), 10, rawImage, label);
    }

    private static long[] createRawImage(VulkanDevice device, String label, GpuFormat format,
                                         int width, int height, int depth, boolean storage) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default()
                    .imageType(2) // VK_IMAGE_TYPE_3D
                    .format(VulkanConst.toVk(format))
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(1)
                    .tiling(0)
                    .usage(0x1 | 0x2 | 0x4 | (storage ? 0x20 : 0)) // TRANSFER_SRC | TRANSFER_DST | SAMPLED | STORAGE
                    .sharingMode(0);
            info.extent().set(width, height, depth);
            LongBuffer imageHandle = stack.mallocLong(1);
            PointerBuffer memory = stack.mallocPointer(1);
            VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack).usage(8);
            int result = Vma.vmaCreateImage(device.vma(), info, alloc, imageHandle, memory, null);
            if (result != 0) {
                throw new IllegalStateException("Failed to allocate 3D texture " + label + ": " + result);
            }
            // Transition UNDEFINED -> GENERAL on the object-init command buffer
            // (executes before the frame command buffer just like RenderPearl textures).
            long image = imageHandle.get(0);
            VkCommandBuffer init = VulkanCompute.currentCommandBuffer(device.createCommandEncoder());
            transition(init, image, 0, 1, 0x1, 0x10000, 0, 0x18000);
            return new long[]{image, memory.get(0)};
        }
    }

    private static void transition(VkCommandBuffer cmd, long image, int oldLayout, int newLayout,
                                   int srcStage, int dstStage, int srcAccess, int dstAccess) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                    .sType$Default()
                    .oldLayout(oldLayout)
                    .newLayout(newLayout)
                    .srcAccessMask(srcAccess)
                    .dstAccessMask(dstAccess)
                    .srcQueueFamilyIndex(-1)
                    .dstQueueFamilyIndex(-1)
                    .image(image);
            VkImageSubresourceRange range = barrier.get(0).subresourceRange();
            range.aspectMask(1).baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            VK10.vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barrier);
        }
    }

    void upload(ByteBuffer tightlyPackedData, int width, int height, int depth) {
        // RenderPearl keeps a persistent staging buffer alive until the GPU
        // executed the recorded copy, so the upload stays valid across frames.
        GpuBuffer staging = device.createBuffer(() -> getLabel() + " upload",
                GpuBuffer.USAGE_COPY_SRC, tightlyPackedData);
        try {
            VkCommandBuffer cmd = VulkanCompute.currentCommandBuffer(device.createCommandEncoder());
            transition(cmd, rawImage, 1, 7, 0x10000, 0x1000, 0x18000, 0x1000);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
                region.get(0).bufferOffset(0)
                        .bufferRowLength(0)
                        .bufferImageHeight(0);
                region.get(0).imageSubresource().aspectMask(1).mipLevel(0).baseArrayLayer(0).layerCount(1);
                region.get(0).imageExtent().set(width, height, Math.max(1, depth));
                VK10.vkCmdCopyBufferToImage(cmd, ((VulkanGpuBuffer) staging).vkBuffer(), rawImage, 7, region);
                transition(cmd, rawImage, 7, 1, 0x1000, 0x10000, 0x1000, 0x20);
            }
        } finally {
            staging.close();
        }
    }

    @Override
    public long vkImage() {
        return rawImage;
    }

    @Override
    public void destroy() {
        super.destroy();
        if (!rawDestroyed) {
            rawDestroyed = true;
            Vma.vmaDestroyImage(device.vma(), rawImage, rawAllocation);
        }
    }
}
