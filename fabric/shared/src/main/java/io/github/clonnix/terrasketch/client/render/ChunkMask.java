package io.github.clonnix.terrasketch.client.render;

import net.minecraft.world.level.ChunkPos;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/** Tells the shader of distant terrain where real chunks are drawn, as a texture with one pixel for every chunk. */
final class ChunkMask implements AutoCloseable {
    private static final int SIZE = 64;

    private final Picture picture = new Picture("chunk mask", SIZE, SIZE);
    private int firstX;
    private int firstZ;

    void update(ChunkPos center, Iterable<ChunkPos> chunks) {
        ByteBuffer pixels = MemoryUtil.memCalloc(SIZE * SIZE * Integer.BYTES);
        this.firstX = center.x() - SIZE / 2;
        this.firstZ = center.z() - SIZE / 2;

        for (ChunkPos chunk : chunks) {
            int x = chunk.x() - this.firstX;
            int z = chunk.z() - this.firstZ;

            if (x >= 0 && z >= 0 && x < SIZE && z < SIZE) {
                pixels.putInt((z * SIZE + x) * Integer.BYTES, -1);
            }
        }

        this.picture.write(pixels, 0, SIZE);
        MemoryUtil.memFree(pixels);
    }

    Picture picture() {
        return this.picture;
    }

    double startX() {
        return this.firstX * 16.0;
    }

    double startZ() {
        return this.firstZ * 16.0;
    }

    @Override
    public void close() {
        this.picture.close();
    }
}
