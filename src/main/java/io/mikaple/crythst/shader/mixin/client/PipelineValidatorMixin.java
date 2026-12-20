package io.mikaple.crythst.shader.mixin.client;

import com.mojang.renderpearl.api.pipeline.SpvModule;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * RenderPearl's pipeline validator only recognizes 2D/cube/rect sampled
 * images. Crythst binds real VK_IMAGE_TYPE_3D textures for shader-pack 3D
 * LUT samplers, so report 3D images as regular sampled images during the
 * validator's dimension check.
 */
@Mixin(targets = "com.mojang.renderpearl.frontend.shaders.PipelineValidator", remap = false)
public class PipelineValidatorMixin {
    @Redirect(
            method = "validatePipelineCreateInfo",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/api/pipeline/SpvModule$Reflection$Type;dimensions()I"),
            remap = false
    )
    private static int crythst$allow3dTextures(SpvModule.Reflection.Type type) {
        int dims = type.dimensions();
        return dims == 2 ? 1 : dims;
    }

    @Redirect(
            method = "validatePipelineCreateInfo",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/api/pipeline/SpvModule$Reflection$Descriptor;resourceType()I"),
            remap = false
    )
    private static int crythst$allowStorageImages(SpvModule.Reflection.Descriptor descriptor) {
        int resourceType = descriptor.resourceType();
        // SPIR-V-Cross resource type 6 = storage image. Crythst marks these as
        // combined-image-sampler uniforms and compiles a storage descriptor
        // layout separately.
        return resourceType == 6 ? 7 : resourceType;
    }
}
