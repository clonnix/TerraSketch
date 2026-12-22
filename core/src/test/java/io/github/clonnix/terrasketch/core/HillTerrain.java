package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.terrain.CellInterpolator;
import io.github.clonnix.terrasketch.core.terrain.Ground;
import io.github.clonnix.terrasketch.core.terrain.Surface;
import io.github.clonnix.terrasketch.core.terrain.Terrain;
import io.github.clonnix.terrasketch.core.terrain.TerrainSampler;

/** Hills with small overhangs, simple enough to check against. */
final class HillTerrain implements Terrain {
    @Override
    public int minY() {
        return -64;
    }

    @Override
    public int maxY() {
        return 320;
    }

    @Override
    public int seaLevel() {
        return 63;
    }

    @Override
    public int cellWidth() {
        return 4;
    }

    @Override
    public int cellHeight() {
        return 8;
    }

    @Override
    public TerrainSampler openSampler() {
        CellInterpolator cells = new CellInterpolator(HillTerrain::density, this.cellWidth(), this.cellHeight(), this.minY(), this.maxY());

        return new TerrainSampler() {
            @Override
            public boolean hasDensity() {
                return true;
            }

            @Override
            public double density(int x, int y, int z) {
                return cells.at(x, y, z);
            }

            @Override
            public int surfaceHeight(int x, int z) {
                throw new AssertionError("Not needed when there is a density");
            }

            @Override
            public String biome(int x, int y, int z) {
                return "test:hills";
            }

            @Override
            public long surface(int x, int y, int z, boolean underwater) {
                return underwater
                        ? Surface.of(Ground.WATER, 0x3F76E4)
                        : Surface.withTrees(Surface.of(Ground.GRASS, 0x79C05A), 0x59AE30, false);
            }
        };
    }

    private static double density(int x, int y, int z) {
        double hills = 140.0 + 60.0 * Math.sin(x / 70.0) * Math.cos(z / 90.0);
        return hills - y + 9.0 * Math.sin(x / 9.0) * Math.sin(y / 11.0);
    }
}
