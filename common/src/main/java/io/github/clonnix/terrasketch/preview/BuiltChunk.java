package io.github.clonnix.terrasketch.preview;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.level.ChunkPos;

import java.util.Collection;
import java.util.Map;

/** A chunk that is ready to be sent to the graphics card. Holds native memory until it is closed. */
public record BuiltChunk(ChunkPos pos, Map<RenderType, MeshData> layers, Collection<ByteBufferBuilder> memory,
                         int bottom, int top) implements AutoCloseable {
    @Override
    public void close() {
        this.layers.values().forEach(MeshData::close);
        this.memory.forEach(ByteBufferBuilder::close);
    }
}
