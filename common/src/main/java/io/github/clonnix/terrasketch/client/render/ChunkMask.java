package io.github.clonnix.terrasketch.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.world.level.ChunkPos;

/** Tells the shader of distant terrain where real chunks are drawn, as a texture with one pixel for every chunk. */
final class ChunkMask implements AutoCloseable {
    private static final int SIZE = 64;

    private final DynamicTexture texture = new DynamicTexture(new NativeImage(SIZE, SIZE, true));
    private int firstX;
    private int firstZ;

    void update(ChunkPos center, Iterable<ChunkPos> chunks) {
        NativeImage image = this.texture.getPixels();
        this.firstX = center.x - SIZE / 2;
        this.firstZ = center.z - SIZE / 2;
        image.fillRect(0, 0, SIZE, SIZE, 0);

        for (ChunkPos chunk : chunks) {
            int x = chunk.x - this.firstX;
            int z = chunk.z - this.firstZ;

            if (x >= 0 && z >= 0 && x < SIZE && z < SIZE) {
                image.setPixelRGBA(x, z, -1);
            }
        }

        this.texture.upload();
    }

    int texture() {
        return this.texture.getId();
    }

    double startX() {
        return this.firstX * 16.0;
    }

    double startZ() {
        return this.firstZ * 16.0;
    }

    @Override
    public void close() {
        this.texture.close();
    }
}
