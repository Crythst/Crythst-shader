package io.mikaple.crythst.shader.mixin.client;

import io.mikaple.crythst.shader.render.CurrentBlockContext;

import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Publishes the current block state id to terrain quad capture. */
@Mixin(ModelBlockRenderer.class)
public abstract class ModelBlockRendererMixin {
    @Inject(method = "tesselateBlock", at = @At("HEAD"))
    private void crythst$pushBlock(BlockQuadOutput output, float x, float y, float z,
                                   BlockAndTintGetter level, BlockPos pos, BlockState blockState,
                                   BlockStateModel model, long seed, CallbackInfo ci) {
        CurrentBlockContext.set(10000 + Block.getId(blockState));
    }

    @Inject(method = "tesselateBlock", at = @At("RETURN"))
    private void crythst$popBlock(BlockQuadOutput output, float x, float y, float z,
                                  BlockAndTintGetter level, BlockPos pos, BlockState blockState,
                                  BlockStateModel model, long seed, CallbackInfo ci) {
        CurrentBlockContext.clear();
    }
}
