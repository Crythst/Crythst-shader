package io.mikaple.crythst.shader.mixin.client;

import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.resource.ResourceHandle;
import io.mikaple.crythst.api.render.CrythstRenderEvents;
import io.mikaple.crythst.api.render.FramePassPoint;
import io.mikaple.crythst.shader.render.GeometryCapture;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Dispatches Crythst's frame-pass hooks while the level framegraph is being
 * executed and prepares vanilla geometry capture for the active shaderpack.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Shadow
    private LevelTargetBundle targets;

    @Shadow
    @Mutable
    @Final
    private boolean multiDrawIndirectAvailable;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void crythstShader$disableTerrainIndirect(EntityRenderDispatcher entityRenderDispatcher,
                                                      BlockEntityRenderDispatcher blockEntityRenderDispatcher,
                                                      ModelManager modelManager,
                                                      TextureManager textureManager,
                                                      AtlasManager atlasManager,
                                                      ShaderManager shaderManager,
                                                      GameRenderer gameRenderer,
                                                      int width, int height,
                                                      CallbackInfo ci) {
        // Geometry capture consumes per-section DrawSeparate draws; the indirect
        // path batches sections into GPU commands that cannot be replayed with
        // shaderpack vertex layouts yet.
        this.multiDrawIndirectAvailable = false;
    }

    @Inject(method = "render", at = @At("HEAD"))
    private void crythstShader$beginGeometryCapture(GraphicsResourceAllocator allocator,
                                                    boolean renderOutline,
                                                    net.minecraft.client.renderer.state.level.CameraRenderState cameraState,
                                                    com.mojang.renderpearl.api.buffers.GpuBufferSlice fogBuffer,
                                                    boolean consistentDepthRequired,
                                                    CallbackInfo ci) {
        try {
            GeometryCapture.beginFrame();
        } catch (Throwable ignored) {
        }
    }

    @Redirect(
            method = "render",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;execute(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder$Inspector;)V"
            )
    )
    private void crythstShader$executeWithFramePasses(FrameGraphBuilder frame,
                                                      GraphicsResourceAllocator allocator,
                                                      FrameGraphBuilder.Inspector inspector) {
        ResourceHandle<RenderTarget> main = CrythstRenderEvents.fireFramePasses(
                FramePassPoint.AFTER_PORTALS, frame, this.targets.main);
        if (main != null) {
            this.targets.main = main;
        }
        frame.execute(allocator, inspector);
    }
}
