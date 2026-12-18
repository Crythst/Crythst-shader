package io.mikaple.crythst.shader.mixin.client;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** Accesses private fields of {@code StagedVertexBuffer.Draw}. */
@Mixin(targets = "net.minecraft.client.renderer.StagedVertexBuffer$Draw")
public interface StagedDrawAccessor {
    @Accessor("format")
    VertexFormat crythstFormat();

    @Accessor("vertexBufferSlices")
    List<ByteBufferBuilder.Result> crythstVertexBufferSlices();

    @Accessor("vertexCount")
    int crythstVertexCount();

    @Accessor("primitiveTopology")
    PrimitiveTopology crythstPrimitiveTopology();

    @Accessor("vertexOffset")
    int crythstVertexOffset();
}
