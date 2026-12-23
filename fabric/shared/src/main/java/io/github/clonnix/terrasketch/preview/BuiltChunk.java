package io.github.clonnix.terrasketch.preview;

import io.github.clonnix.terrasketch.client.render.Vertices;
import net.minecraft.world.level.ChunkPos;

/** A chunk that is ready to be sent to the graphics card. Holds native memory until it is closed. */
public record BuiltChunk(ChunkPos pos, Vertices solid, Vertices translucent, int bottom, int top) implements AutoCloseable {
    @Override
    public void close() {
        this.solid.close();
        this.translucent.close();
    }
}
