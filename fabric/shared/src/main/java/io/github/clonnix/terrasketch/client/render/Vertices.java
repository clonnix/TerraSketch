package io.github.clonnix.terrasketch.client.render;

import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/** Collects vertices for the graphics card in memory that grows when needed. Has to be closed. */
public final class Vertices implements AutoCloseable {
    /** Every kind of vertex in this mod has this many bytes, four of them make a face. */
    static final int VERTEX_SIZE = 24;

    private ByteBuffer memory;

    public Vertices(int capacity) {
        this.memory = MemoryUtil.memAlloc(capacity);
    }

    private ByteBuffer next() {
        if (this.memory.remaining() < VERTEX_SIZE) {
            this.memory = MemoryUtil.memRealloc(this.memory, this.memory.capacity() * 2);
        }

        return this.memory;
    }

    /** @param color red, green, blue and transparency, from the lowest to the highest bits */
    public void add(float x, float y, float z, int color, float u, float v) {
        this.next().putFloat(x).putFloat(y).putFloat(z).putInt(color).putFloat(u).putFloat(v);
    }

    /** @param normal three signed bytes, from the lowest to the highest bits */
    void addFar(float x, float y, float z, int color, int u, int v, int normal) {
        this.next().putFloat(x).putFloat(y).putFloat(z).putInt(color).putShort((short) u).putShort((short) v).putInt(normal);
    }

    public boolean isEmpty() {
        return this.memory.position() == 0;
    }

    /** Everything that was added. Only valid until this is closed. */
    ByteBuffer bytes() {
        return this.memory.duplicate().order(this.memory.order()).flip();
    }

    @Override
    public void close() {
        MemoryUtil.memFree(this.memory);
        this.memory = null;
    }
}
