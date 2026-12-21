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
    void exactFindsTheHighestSolidBlock() {
        for (int x = -60; x < 60; x += 7) {
            for (int z = -50; z < 50; z++) {
                assertEquals(this.highestSolid(x, z), this.heights.exact(x, z), "at " + x + ", " + z);
            }
        }
    }

    @Test
    void approximateEndsOnSolidGround() {
        for (int x = -300; x < 300; x += 37) {
            int height = this.heights.approximate(x, x * 2, 8);
            assertTrue(this.sampler.density(x, height, x * 2) > 0.0);
            assertTrue(this.sampler.density(x, height + 1, x * 2) <= 0.0);
        }
    }

    private int highestSolid(int x, int z) {
        for (int y = this.terrain.maxY() - 1; y >= this.terrain.minY(); y--) {
            if (this.sampler.density(x, y, z) > 0.0) {
                return y;
            }
        }

        return this.terrain.minY() - 1;
    }
}
