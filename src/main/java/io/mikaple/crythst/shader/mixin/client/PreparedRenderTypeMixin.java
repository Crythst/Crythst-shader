package io.mikaple.crythst.shader.mixin.client;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.commands.RenderPass;
import io.mikaple.crythst.shader.render.GeometryCapture;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Records every feature RenderType draw for the active shaderpack. */
@Mixin(PreparedRenderType.class)
public abstract class PreparedRenderTypeMixin {
    @Shadow
    @Final
    private String name;

    @Shadow
    @Final
    private List<PreparedRenderType.Texture> textures;

    @Inject(method = "draw", at = @At("TAIL"))
    private void crythst$captureDraw(StagedVertexBuffer.ExecuteInfo info, RenderPass renderPass,
                                     RenderPipeline pipeline, CallbackInfo ci) {
        try {
            GeometryCapture.captureRenderType(this.name, this.textures, info);
        } catch (Throwable ignored) {
        }
    }
}
