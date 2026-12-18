package io.mikaple.crythst.shader.mixin.client;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import io.mikaple.crythst.shader.render.GeometryCapture;
import net.minecraft.client.renderer.DynamicGpuData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Associates terrain section uniform slices with their section coordinates. */
@Mixin(DynamicGpuData.class)
public abstract class DynamicGpuDataMixin {
    @Inject(method = "writeChunkSections", at = @At("RETURN"))
    private void crythst$captureSections(DynamicGpuData.ChunkSectionInfo[] infos,
                                         CallbackInfoReturnable<GpuBufferSlice[]> cir) {
        GpuBufferSlice[] slices = cir.getReturnValue();
        if (slices == null || infos == null) {
            return;
        }
        int count = Math.min(slices.length, infos.length);
        for (int i = 0; i < count; i++) {
            GeometryCapture.registerSectionSlice(slices[i], infos[i]);
        }
    }
}
