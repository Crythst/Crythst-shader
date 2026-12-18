package io.mikaple.crythst.shader.mixin.client;

import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.resource.ResourceHandle;
import io.mikaple.crythst.api.render.CrythstRenderEvents;
import io.mikaple.crythst.api.render.FramePassPoint;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Dispatches Crythst's frame-pass hooks while the level framegraph is being
 * executed. Crythst's public API exposes {@code fireFramePasses}, but the
 * render dispatcher does not currently call it, so this mixin bridges the
 * framegraph build/execution point for shader post-processing passes.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Shadow
    private LevelTargetBundle targets;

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
