package io.mikaple.crythst.shader.mixin.client;

import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Makes RenderPearl create 3D image views for our VK_IMAGE_TYPE_3D textures. */
@Mixin(targets = "com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView", remap = false)
public abstract class VulkanGpuTextureViewMixin {
    private static final int CRYTHST_USAGE_3D_FLAG = 0x200000;

    @Redirect(
            method = "<init>",
            at = @At(value = "INVOKE",
                    target = "Lorg/lwjgl/vulkan/VkImageViewCreateInfo;viewType(I)Lorg/lwjgl/vulkan/VkImageViewCreateInfo;"),
            remap = false
    )
    private VkImageViewCreateInfo crythst$viewType(VkImageViewCreateInfo info, int viewType) {
        if ((this.crythst$textureUsage() & CRYTHST_USAGE_3D_FLAG) != 0) {
            return info.viewType(2); // VK_IMAGE_VIEW_TYPE_3D
        }
        return info.viewType(viewType);
    }

    private int crythst$textureUsage() {
        try {
            return ((VulkanGpuTextureView) (Object) this).texture().usage();
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
