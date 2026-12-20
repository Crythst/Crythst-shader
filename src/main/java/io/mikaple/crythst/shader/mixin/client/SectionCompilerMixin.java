package io.mikaple.crythst.shader.mixin.client;

import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import com.mojang.blaze3d.vertex.VertexSorting;
import io.mikaple.crythst.shader.render.GeometryCapture;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/** Attaches section coordinates to captured terrain geometry. */
@Mixin(SectionCompiler.class)
public abstract class SectionCompilerMixin {
    @Inject(method = "compile", at = @At("HEAD"))
    private void crythst$beginCompile(SectionPos sectionPos, RenderSectionRegion region,
                                      VertexSorting vertexSorting, SectionBufferBuilderPack builders,
                                      CallbackInfoReturnable<SectionCompiler.Results> cir) {
        GeometryCapture.beginCompileContext();
    }

    @Inject(method = "compile", at = @At("RETURN"))
    private void crythst$tagSection(SectionPos sectionPos, RenderSectionRegion region,
                                   VertexSorting vertexSorting, SectionBufferBuilderPack builders,
                                   CallbackInfoReturnable<SectionCompiler.Results> cir) {
        try {
            SectionCompiler.Results results = cir.getReturnValue();
            if (results != null) {
                for (Map.Entry<net.minecraft.client.renderer.chunk.ChunkSectionLayer, MeshData> entry
                        : results.renderedLayers.entrySet()) {
                    GeometryCapture.tagMeshSource(entry.getValue(), sectionPos.minBlockX(),
                            sectionPos.minBlockY(), sectionPos.minBlockZ());
                }
            }
        } catch (Throwable ignored) {
        } finally {
            GeometryCapture.endCompileContext();
        }
    }
}
