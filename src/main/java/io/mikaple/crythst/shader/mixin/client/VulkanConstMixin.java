package io.mikaple.crythst.shader.mixin.client;

import com.mojang.renderpearl.api.GpuFormat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Teaches RenderPearl's Vulkan texture-usage mapping about the synthetic
 * storage-image usage bit used by Crythst compute passes.
 */
@Mixin(targets = "com.mojang.renderpearl.backend.vulkan.VulkanConst", remap = false)
public class VulkanConstMixin {
    private static final int CRYTHST_USAGE_STORAGE_IMAGE = 0x100000;

    @Inject(method = "textureUsageToVk", at = @At("RETURN"), cancellable = true, remap = false)
    private static void crythst$storageImageUsage(int usage, GpuFormat format,
                                                  CallbackInfoReturnable<Integer> cir) {
        if ((usage & CRYTHST_USAGE_STORAGE_IMAGE) != 0) {
            cir.setReturnValue(cir.getReturnValueI() | 0x8); // VK_IMAGE_USAGE_STORAGE_BIT
        }
    }
}
