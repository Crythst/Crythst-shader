package io.mikaple.crythst.shader.mixin.client;

import com.mojang.blaze3d.vertex.MeshData;
import io.mikaple.crythst.shader.render.GeometryCapture;
import io.mikaple.crythst.shader.render.GeometryData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Owns the shaderpack-side vertex source of one compiled chunk section. */
@Mixin(CompiledSectionMesh.class)
public abstract class CompiledSectionMeshMixin {
    @Unique
    private List<GeometryData.SourceMesh> crythst$terrainSources;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void crythst$collectSources(TranslucencyPointOfView view, SectionCompiler.Results results,
                                        long compileTaskStartTimeNs, CallbackInfo ci) {
        try {
            if (results == null) {
                return;
            }
            for (Map.Entry<ChunkSectionLayer, MeshData> entry : results.renderedLayers.entrySet()) {
                GeometryData.SourceMesh source = GeometryCapture.takeMeshSource(entry.getValue());
                if (source != null) {
                    source.layer = entry.getKey();
                    GeometryData.registerTerrainGeometry(source);
                    if (this.crythst$terrainSources == null) {
                        this.crythst$terrainSources = new ArrayList<>();
                    }
                    this.crythst$terrainSources.add(source);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void crythst$releaseSources(CallbackInfo ci) {
        if (this.crythst$terrainSources == null) {
            return;
        }
        for (GeometryData.SourceMesh source : this.crythst$terrainSources) {
            try {
                GeometryData.unregisterTerrainGeometry(source);
            } catch (Throwable ignored) {
            }
        }
        this.crythst$terrainSources.clear();
    }
}
