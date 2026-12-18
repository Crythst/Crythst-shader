package io.mikaple.crythst.shader.mixin.client;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.IndexType;
import io.mikaple.crythst.shader.render.GeometryCapture;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Map;

/** Records terrain section draws before they are submitted to vanilla. */
@Mixin(targets = "net.minecraft.client.renderer.chunk.ChunkSectionsToRender$DrawSeparate")
public abstract class ChunkSectionsToRenderDrawSeparateMixin {
    @Shadow
    @Final
    private Map<ChunkSectionLayer, List<ChunkSectionsToRender.DrawSeparateDrawGroup>> drawGroupsPerLayer;

    @Shadow
    @Final
    private GpuBufferSlice[] chunkSectionInfos;

    @Inject(method = "render", at = @At("HEAD"))
    private void crythst$captureTerrain(ChunkSectionLayer layer, RenderPass renderPass,
                                        GpuBuffer defaultIndexBuffer, IndexType defaultIndexType,
                                        boolean improvedFog, boolean cloudsInFog, boolean wireframe,
                                        OitStage oitStage, boolean hasWaterMask, CallbackInfo ci) {
        if (!GeometryCapture.isEnabled()) {
            return;
        }
        try {
            List<ChunkSectionsToRender.DrawSeparateDrawGroup> groups = this.drawGroupsPerLayer.get(layer);
            if (groups == null) {
                return;
            }
            for (ChunkSectionsToRender.DrawSeparateDrawGroup group : groups) {
                for (RenderPass.Draw<GpuBufferSlice[]> draw : group.draws()) {
                    GeometryCapture.captureTerrainGroupDraw(layer, group.vertexBuffer(),
                            group.indexBuffer(), group.indexType(), draw, this.chunkSectionInfos,
                            this.chunkSectionInfos, defaultIndexBuffer, defaultIndexType);
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
