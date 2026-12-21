package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.terrain.HeightSampler;
import io.github.clonnix.terrasketch.core.terrain.TerrainSampler;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeightSamplerTest {
    private final HillTerrain terrain = new HillTerrain();
    private final TerrainSampler sampler = this.terrain.openSampler();
    private final HeightSampler heights = new HeightSampler(this.terrain, this.sampler);

    @Test
    void areaMatchesInterpolatingEveryBlock() {
        int size = 40;
        int[] area = this.heights.area(-37, -91, size, 1);

        for (int i = 0; i < area.length; i++) {
            int x = -37 + i % size;
            int z = -91 + i / size;
            assertEquals(this.highestInterpolated(x, z), area[i], "at " + x + ", " + z);
        }
    }

    @Test
    void strideSkipsBlocksWithoutChangingThem() {
        int[] every = this.heights.area(-20, 12, 41, 1);
        int[] second = this.heights.area(-20, 12, 21, 2);

        for (int i = 0; i < second.length; i++) {
            assertEquals(every[(i / 21) * 2 * 41 + (i % 21) * 2], second[i]);
        }
    }

    @Test
    void columnEndsOnSolidGround() {
        for (int x = -300; x < 300; x += 37) {
            int height = this.heights.column(x, x * 2, 8);
            assertTrue(this.sampler.density(x, height, x * 2) > 0.0);
            assertTrue(this.sampler.density(x, height + 1, x * 2) <= 0.0);
        }
    }

    private int highestInterpolated(int x, int z) {
        for (int y = this.terrain.maxY() - 1; y >= this.terrain.minY(); y--) {
            int cornerX = Math.floorDiv(x, 4) * 4;
            int cornerY = Math.floorDiv(y, 8) * 8;
            int cornerZ = Math.floorDiv(z, 4) * 4;
            double density = 0.0;

            for (int corner = 0; corner < 8; corner++) {
                int right = corner & 1;
                int up = corner >> 1 & 1;
                int back = corner >> 2 & 1;
                density += this.sampler.density(cornerX + right * 4, cornerY + up * 8, cornerZ + back * 4)
                        * weight((x - cornerX) / 4.0, right) * weight((y - cornerY) / 8.0, up) * weight((z - cornerZ) / 4.0, back);
            }

            if (density > 0.0) {
                return y;
            }
        }

        return this.terrain.minY() - 1;
    }

    private static double weight(double position, int side) {
        return side == 1 ? position : 1.0 - position;
    }
}
