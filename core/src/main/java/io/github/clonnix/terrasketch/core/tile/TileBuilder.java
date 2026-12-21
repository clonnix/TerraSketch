package io.github.clonnix.terrasketch.core.tile;

import io.github.clonnix.terrasketch.core.terrain.Ground;
import io.github.clonnix.terrasketch.core.terrain.HeightSampler;
import io.github.clonnix.terrasketch.core.terrain.Surface;
import io.github.clonnix.terrasketch.core.terrain.Terrain;
import io.github.clonnix.terrasketch.core.terrain.TerrainSampler;

/** Turns terrain into a tile: heights first, then what the surface is made of, then the colors for the map. */
final class TileBuilder {
    /** Biomes only change every four blocks, so fine tiles share one lookup between neighbors. */
    private static final int BIOME_SIZE = 4;

    private TileBuilder() {
    }

    static TerrainTile build(TileKey key, Terrain terrain, TerrainSampler sampler) {
        int cell = key.cell();
        int surfaceLevel = terrain.seaLevel() - 1;
        int[] heights = heights(key, terrain, sampler);
        int cells = TerrainTile.SIZE * TerrainTile.SIZE;
        long[] surfaces = new long[cells];
        byte[] trees = new byte[cells];
        int[] colors = new int[cells];
        int shared = Math.max(1, BIOME_SIZE / cell);

        for (int index = 0; index < cells; index++) {
            int column = index & TerrainTile.SIZE - 1;
            int row = index >> TerrainTile.SHIFT;
            int x = key.startX() + column * cell;
            int z = key.startZ() + row * cell;
            int center = (row + 1) * TerrainTile.BORDERED + column + 1;
            int height = heights[center];
            boolean underwater = height < surfaceLevel;
            int first = (row - row % shared) << TerrainTile.SHIFT | (column - column % shared);

            if (first == index || underwater != (Surface.ground(surfaces[first]) == Ground.WATER)) {
                surfaces[index] = sampler.surface(x, Math.max(height, surfaceLevel), z, underwater);
            } else {
                surfaces[index] = surfaces[first];
            }

            double slopeX = (heights[center + 1] - heights[center - 1]) / (2.0 * cell);
            double slopeZ = (heights[center + TerrainTile.BORDERED] - heights[center - TerrainTile.BORDERED]) / (2.0 * cell);

            if (Surface.hasTrees(surfaces[index]) && !underwater && Math.max(Math.abs(slopeX), Math.abs(slopeZ)) < 1.2) {
                trees[index] = (byte) Trees.height(x, z, cell, Surface.hasConifers(surfaces[index]));
            }

            colors[index] = MapColors.of(surfaces[index], trees[index] > 0, slopeX, slopeZ, surfaceLevel - height);
        }

        return new TerrainTile(key, terrain.seaLevel(), heights, surfaces, trees, colors);
    }

    private static int[] heights(TileKey key, Terrain terrain, TerrainSampler sampler) {
        HeightSampler reader = new HeightSampler(terrain, sampler);
        int cell = key.cell();
        int startX = key.startX() - cell;
        int startZ = key.startZ() - cell;

        // Distant cells are wide, so looking twice as coarsely is not visible there.
        int step = cell >= 32 ? terrain.cellHeight() * 2 : terrain.cellHeight();
        int[] heights = new int[TerrainTile.BORDERED * TerrainTile.BORDERED];

        for (int i = 0; i < heights.length; i++) {
            int x = startX + (i % TerrainTile.BORDERED) * cell;
            int z = startZ + (i / TerrainTile.BORDERED) * cell;
            heights[i] = cell < terrain.cellWidth() ? reader.exact(x, z) : reader.approximate(x, z, step);
        }

        return heights;
    }
}
