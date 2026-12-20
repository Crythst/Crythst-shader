package io.mikaple.crythst.shader.mixin.client;

import io.mikaple.crythst.shader.render.CurrentBlockContext;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import io.mikaple.crythst.shader.render.GeometryCapture;
import io.mikaple.crythst.shader.render.GeometryData;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.util.ARGB;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

/** Captures full-attribute quad vertices while vanilla compiles a section. */
@Mixin(SectionBufferBuilder.class)
public abstract class SectionBufferBuilderMixin {
    @Shadow
    @Final
    private ChunkSectionLayer layer;

    @Unique
    private List<GeometryData.QuadCapture> crythst$quads;
    @Unique
    private static final java.util.concurrent.atomic.AtomicInteger crythst$DBG_QUAD =
            new java.util.concurrent.atomic.AtomicInteger();
    @Unique
    private static final java.util.concurrent.atomic.AtomicInteger crythst$DBG_BUILD =
            new java.util.concurrent.atomic.AtomicInteger();
    @Unique
    private static final java.util.concurrent.atomic.AtomicInteger crythst$DBG_RETURN =
            new java.util.concurrent.atomic.AtomicInteger();

    @Inject(method = "addQuad(Lnet/minecraft/client/resources/model/geometry/BakedQuad;FFFIIJ)V",
            at = @At("HEAD"))
    private void crythst$captureQuad(BakedQuad quad, float x, float y, float z, int color,
                                     int brightnessPacked, long lightCoordsPacked, CallbackInfo ci) {
        try {
            if (this.crythst$quads == null) {
                this.crythst$quads = new ArrayList<>();
            }
            GeometryData.QuadCapture capture = new GeometryData.QuadCapture();
            float minU = Float.MAX_VALUE, minV = Float.MAX_VALUE;
            float maxU = -Float.MAX_VALUE, maxV = -Float.MAX_VALUE;
            for (int corner = 0; corner < 4; corner++) {
                Vector3fc pos = quad.position(corner);
                int p = corner * 3;
                capture.positions[p] = pos.x() + x;
                capture.positions[p + 1] = pos.y() + y;
                capture.positions[p + 2] = pos.z() + z;
                long packedUv = quad.packedUV(corner);
                float u = UVPair.unpackU(packedUv);
                float v = UVPair.unpackV(packedUv);
                int uv = corner * 2;
                capture.uvs[uv] = u;
                capture.uvs[uv + 1] = v;
                minU = Math.min(minU, u);
                minV = Math.min(minV, v);
                maxU = Math.max(maxU, u);
                maxV = Math.max(maxV, v);
                int brightness = (brightnessPacked >> (8 * corner)) & 0xFF;
                int scaled = ARGB.scaleRGB(color, brightness);
                int c = corner * 4;
                capture.colors[c] = ARGB.red(scaled) / 255f;
                capture.colors[c + 1] = ARGB.green(scaled) / 255f;
                capture.colors[c + 2] = ARGB.blue(scaled) / 255f;
                capture.colors[c + 3] = ARGB.alpha(scaled) / 255f;
                int light = (int) ((lightCoordsPacked >>> (16 * corner)) & 0xFFFFL);
                int l = corner * 2;
                capture.lights[l] = light & 0xFF;
                capture.lights[l + 1] = (light >> 8) & 0xFF;
            }
            capture.midU = (minU + maxU) * 0.5f;
            capture.midV = (minV + maxV) * 0.5f;
            Vector3fc normal = quad.direction().getUnitVec3f();
            capture.nx = normal.x();
            capture.ny = normal.y();
            capture.nz = normal.z();
            // Derive a tangent from the first edge and its UV delta.
            float e1x = capture.positions[3] - capture.positions[0];
            float e1y = capture.positions[4] - capture.positions[1];
            float e1z = capture.positions[5] - capture.positions[2];
            float e2x = capture.positions[6] - capture.positions[0];
            float e2y = capture.positions[7] - capture.positions[1];
            float e2z = capture.positions[8] - capture.positions[2];
            float du1 = capture.uvs[2] - capture.uvs[0];
            float dv1 = capture.uvs[3] - capture.uvs[1];
            float du2 = capture.uvs[4] - capture.uvs[0];
            float dv2 = capture.uvs[5] - capture.uvs[1];
            float det = du1 * dv2 - du2 * dv1;
            float tx, ty, tz;
            if (Math.abs(det) > 1e-8f) {
                float inv = 1f / det;
                tx = (e1x * dv2 - e2x * dv1) * inv;
                ty = (e1y * dv2 - e2y * dv1) * inv;
                tz = (e1z * dv2 - e2z * dv1) * inv;
            } else {
                tx = 1f;
                ty = 0f;
                tz = 0f;
            }
            float len = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (len > 1e-6f) {
                tx /= len;
                ty /= len;
                tz /= len;
            } else {
                tx = 1f;
                ty = 0f;
                tz = 0f;
            }
            // Make tangent orthogonal to the face normal.
            float dot = tx * capture.nx + ty * capture.ny + tz * capture.nz;
            tx -= capture.nx * dot;
            ty -= capture.ny * dot;
            tz -= capture.nz * dot;
            len = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (len > 1e-6f) {
                capture.tx = tx / len;
                capture.ty = ty / len;
                capture.tz = tz / len;
            } else {
                capture.tx = 1f;
                capture.ty = 0f;
                capture.tz = 0f;
            }
            capture.tw = 1f;
            capture.mcEntity = CurrentBlockContext.get();
            this.crythst$quads.add(capture);
        } catch (Throwable error) {
            if (crythst$DBG_QUAD.incrementAndGet() <= 3) {
                io.mikaple.crythst.shader.CrythstShader.LOGGER.warn(
                        "Crythst quad capture failed", error);
            }
        }
        if (crythst$DBG_QUAD.incrementAndGet() <= 3) {
            io.mikaple.crythst.shader.CrythstShader.LOGGER.info(
                    "Crythst quad capture count={} quadsList={}",
                    crythst$DBG_QUAD.get(), this.crythst$quads.size());
        }
    }

    @Inject(method = "build", at = @At("RETURN"))
    private void crythst$buildSource(CallbackInfoReturnable<MeshData> cir) {
        try {
            MeshData mesh = cir.getReturnValue();
            List<GeometryData.QuadCapture> indigoQuads = GeometryCapture.consumeIndigoQuads(this.layer);
            List<GeometryData.QuadCapture> vanillaQuads = this.crythst$quads == null
                    ? List.of() : this.crythst$quads;
            List<GeometryData.QuadCapture> allQuads;
            if (vanillaQuads.isEmpty()) {
                allQuads = indigoQuads;
            } else {
                allQuads = new ArrayList<>(vanillaQuads);
                allQuads.addAll(indigoQuads);
            }
            if (mesh != null && !allQuads.isEmpty()) {
                GeometryData.SourceMesh source = GeometryData.SourceMesh.fromQuads(allQuads, this.layer);
                GeometryCapture.registerMeshSource(mesh, source);
            }
        } catch (Throwable ignored) {
        }
    }
}
