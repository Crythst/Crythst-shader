package io.mikaple.crythst.shader.render;

import com.mojang.blaze3d.framegraph.FramePass;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.ResourceHandle;
import io.mikaple.crythst.api.render.CrythstRenderEvents;
import io.mikaple.crythst.api.render.FramePassContext;
import io.mikaple.crythst.api.render.FramePassPoint;
import io.mikaple.crythst.api.render.RenderStage;
import io.mikaple.crythst.shader.CrythstShader;
import io.mikaple.crythst.shader.config.ShaderConfig;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hooks Crythst's public render event bus to run the compiled shader pack
 * pipeline as an extra framegraph pass after the main level render and
 * Crythst's portal pass.
 */
public final class ShaderRenderBridge {
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    private static final ShaderRenderRuntime RUNTIME = new ShaderRenderRuntime();

    private ShaderRenderBridge() {
    }

    public static ShaderRenderRuntime runtime() {
        return RUNTIME;
    }

    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        CrythstRenderEvents.registerRenderStage(RenderStage.AFTER_MAIN_RENDER, context ->
                RUNTIME.onFrameEnd(context.gameTime(), context.partialTick()));
        CrythstRenderEvents.registerFramePass(context -> addPass(context));
        CrythstShader.LOGGER.info("Crythst Shader render bridge registered on Crythst render API");
    }

    private static ResourceHandle<RenderTarget> addPass(FramePassContext context) {
        if (context.point() != FramePassPoint.AFTER_PORTALS) {
            return context.mainTarget();
        }
        ShaderConfig config = ShaderConfig.get();
        if (!config.enabled || !config.applyInGame || config.selectedPack == null
                || config.selectedPack.isBlank()) {
            RUNTIME.releaseActive();
            return context.mainTarget();
        }
        if (!RUNTIME.hasActiveStages()) {
            return context.mainTarget();
        }
        FrameGraphBuilder frame = context.frameGraph();
        FramePass pass = frame.addPass("crythst_shader_composite");
        pass.disableCulling();
        ResourceHandle<RenderTarget> updated = pass.readsAndWrites(context.mainTarget());
        float partialTick = context.partialTick();
        pass.executes(() -> RUNTIME.renderMainTarget(partialTick));
        return updated;
    }
}
