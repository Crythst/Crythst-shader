package io.mikaple.crythst.shader.render;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VkBufferCreateInfo;

import java.nio.LongBuffer;

/**
 * Persistent storage buffer created directly through VMA so compute shaders
 * can bind it as a Vulkan storage buffer (RenderPearl's public GpuBuffer API
 * has no storage-buffer usage flag).
 */
final class VulkanStorageBuffer extends VulkanGpuBuffer {
    /** Synthetic usage bit understood by our bridge; includes copy-dst for uploads. */
    static final int BRIDGE_STORAGE_USAGE = 0x100000;

    private final VulkanDevice device;
    private final long allocation;
    private boolean closed;

    VulkanStorageBuffer(VulkanDevice device, String label, long size) {
        this(device, allocate(device, label, size), alignedSize(size));
    }

    private VulkanStorageBuffer(VulkanDevice device, long buffer, long size) {
        super(buffer, BRIDGE_STORAGE_USAGE | GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_COPY_SRC, size);
        this.device = device;
        this.allocation = 0L;
    }

    private VulkanStorageBuffer(VulkanDevice device, Allocation allocation, long size) {
        super(allocation.buffer(), BRIDGE_STORAGE_USAGE | GpuBuffer.USAGE_COPY_DST
                | GpuBuffer.USAGE_COPY_SRC, size);
        this.device = device;
        this.allocation = allocation.memory();
    }

    private static long alignedSize(long size) {
        long s = Math.max(4L, size);
        return (s + 15L) & ~15L;
    }

    private static Allocation allocate(VulkanDevice device, String label, long size) {
        long aligned = alignedSize(size);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default()
                    .size(aligned)
                    .usage(0x1 | 0x2 | 0x20) // TRANSFER_SRC | TRANSFER_DST | STORAGE_BUFFER
                    .sharingMode(0);
            VmaAllocationCreateInfo alloc = VmaAllocationCreateInfo.calloc(stack)
                    .usage(7); // AUTO
            LongBuffer buffer = stack.mallocLong(1);
            PointerBuffer memory = stack.mallocPointer(1);
            int result = Vma.vmaCreateBuffer(device.vma(), info, alloc, buffer, memory, null);
            if (result != 0) {
                throw new IllegalStateException("Failed to allocate storage buffer " + label + " (" + result + ")");
            }
            device.instance().debug().setObjectName(device.vkDevice(), 9, buffer.get(0), label);
            return new Allocation(buffer.get(0), memory.get(0));
        }
    }

    private record Allocation(long buffer, long memory) {
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        device.createCommandEncoder().queueForDestroy(this);
    }

    @Override
    public void destroy() {
        if (allocation != 0L) {
            Vma.vmaDestroyBuffer(device.vma(), vkBuffer(), allocation);
        }
    }

    @Override
    public GpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
        throw new UnsupportedOperationException("storage buffers use staging uploads");
    }
}
