package io.mikaple.crythst.shader.mixin.client;

import io.mikaple.crythst.shader.render.CurrentBlockContext;

import com.mojang.blaze3d.vertex.QuadInstance;
import io.mikaple.crythst.shader.render.GeometryCapture;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Captures terrain quads emitted through Fabric's Indigo renderer. */
@Mixin(targets = "net.fabricmc.fabric.impl.client.indigo.renderer.render.TerrainAltModelBlockRendererImpl")
public abstract class TerrainAltModelBlockRendererMixin {
    @Unique
    private static java.lang.reflect.Field crythst$offsetField;
    @Unique
    private static final java.util.concurrent.atomic.AtomicInteger crythst$DBG_ERROR =
            new java.util.concurrent.atomic.AtomicInteger();

    @Shadow
    @Final
    private QuadInstance quadInstance;

    @Inject(method = "transform", at = @At("RETURN"))
    private void crythst$captureIndigoQuad(MutableQuadView quad, CallbackInfoReturnable<Boolean> cir) {
        if (cir == null || !cir.getReturnValueZ()) {
            return;
        }
        try {
            Vector3f offset = crythst$offset(this);
            if (offset == null || this.quadInstance == null) {
                if (crythst$DBG_ERROR.incrementAndGet() <= 4) {
                    io.mikaple.crythst.shader.CrythstShader.LOGGER.warn(
                            "Crythst indigo missing data offset={} instance={}",
                            offset, this.quadInstance);
                }
                return;
            }
            GeometryCapture.captureIndigoQuad(quad, offset, this.quadInstance, CurrentBlockContext.get());
        } catch (Throwable error) {
            if (crythst$DBG_ERROR.incrementAndGet() <= 4) {
                io.mikaple.crythst.shader.CrythstShader.LOGGER.warn(
                        "Crythst indigo capture error", error);
            }
        }
    }

    @Unique
    private static Vector3f crythst$offset(Object self) throws IllegalAccessException {
        java.lang.reflect.Field field = crythst$offsetField;
        if (field == null) {
            Class<?> type = self.getClass();
            while (type != null && field == null) {
                try {
                    field = type.getDeclaredField("offset");
                } catch (NoSuchFieldException ignored) {
                    type = type.getSuperclass();
                }
            }
            if (field == null) {
                return null;
            }
            field.setAccessible(true);
            crythst$offsetField = field;
        }
        return (Vector3f) field.get(self);
    }
}
