package io.mikaple.crythst.shader.mixin.client;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import io.mikaple.crythst.shader.render.GeometryCapture;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Lowers the per-frame staged feature geometry into shaderpack vertex buffers. */
@Mixin(StagedVertexBuffer.class)
public abstract class StagedVertexBufferMixin {
    @Shadow
    private GpuBuffer currentVertexBuffer;

    @Shadow
    private List<StagedVertexBuffer.Draw> draws;

    @Shadow
    private void finishLastVertexBuilder() {
        throw new AssertionError();
    }

    @Inject(method = "upload", at = @At("HEAD"))
    private void crythst$captureGeometry(CallbackInfo ci) {
        try {
            this.finishLastVertexBuilder();
            GeometryCapture.captureStagedDraws(this.draws);
        } catch (Throwable ignored) {
            GeometryCapture.finishStagedCapture(null);
        }
    }

    @Inject(method = "upload", at = @At("TAIL"))
    private void crythst$finishCapture(CallbackInfo ci) {
        try {
            GeometryCapture.finishStagedCapture(this.currentVertexBuffer);
        } catch (Throwable ignored) {
            GeometryCapture.finishStagedCapture(null);
        }
    }
}
