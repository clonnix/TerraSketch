package io.github.clonnix.terrasketch.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;

import java.nio.ByteBuffer;

/** Faces on the graphics card. */
final class Mesh implements AutoCloseable {
    private final GpuBuffer buffer;
    private final int indices;

    Mesh(String name, Vertices vertices) {
        ByteBuffer bytes = vertices.bytes();
        this.indices = bytes.remaining() / Vertices.VERTEX_SIZE / 4 * 6;
        this.buffer = RenderSystem.getDevice().createBuffer(() -> name, GpuBuffer.USAGE_VERTEX, bytes);
    }

    GpuBuffer buffer() {
        return this.buffer;
    }

    /** Every face has four corners and is drawn as two triangles. */
    int indices() {
        return this.indices;
    }

    @Override
    public void close() {
        this.buffer.close();
    }
}
