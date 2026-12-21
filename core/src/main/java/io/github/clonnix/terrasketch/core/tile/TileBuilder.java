package io.github.clonnix.terrasketch.core.tile;

import io.github.clonnix.terrasketch.core.terrain.HeightSampler;
import io.github.clonnix.terrasketch.core.terrain.Terrain;
import io.github.clonnix.terrasketch.core.terrain.TerrainSampler;

/** Turns terrain into a tile: heights first, then colors with light, rock and water. */
public final class TileBuilder {
    private static final int BORDER = TerrainTile.SIZE + 2;
    private static final int COLOR_CELL = 4;

    private TileBuilder() {
    }

    public static TerrainTile build(TileKey key, Terrain terrain, TerrainSampler sampler) {
        int cell = key.cell();
        int[] bordered = heights(key, terrain, sampler);
        int[] heights = new int[TerrainTile.SIZE * TerrainTile.SIZE];
        int[] colors = new int[heights.length];

        // Biomes only change every four blocks, so fine tiles share one lookup between neighbors.
        int shared = Math.max(1, COLOR_CELL / cell);
        int[] ground = new int[heights.length];

        for (int row = 0; row < TerrainTile.SIZE; row++) {
            for (int column = 0; column < TerrainTile.SIZE; column++) {
                int index = row << TerrainTile.SHIFT | column;
                int center = (row + 1) * BORDER + column + 1;
                int height = bordered[center];
                heights[index] = height;

                boolean underwater = height < terrain.seaLevel() - 1;
                int first = (row - row % shared) << TerrainTile.SHIFT | (column - column % shared);

                if (first == index || underwater != heights[first] < terrain.seaLevel() - 1) {
                    ground[index] = sampler.surfaceColor(key.startX() + column * cell,
                            Math.max(height, terrain.seaLevel() - 1), key.startZ() + row * cell, underwater);
                } else {
                    ground[index] = ground[first];
                }

                double slopeX = (bordered[center + 1] - bordered[center - 1]) / (2.0 * cell);
                double slopeZ = (bordered[center + BORDER] - bordered[center - BORDER]) / (2.0 * cell);
                colors[index] = underwater
                        ? SurfaceShading.water(ground[index], terrain.seaLevel() - 1 - height)
                        : SurfaceShading.ground(ground[index], slopeX, slopeZ);
            }
        }

        return new TerrainTile(key, heights, colors);
    }

    /** Heights with one extra cell on every side, so slopes at the edge match the next tile. */
    private static int[] heights(TileKey key, Terrain terrain, TerrainSampler sampler) {
        HeightSampler reader = new HeightSampler(terrain, sampler);
        int cell = key.cell();
        int startX = key.startX() - cell;
        int startZ = key.startZ() - cell;

        if (cell < terrain.cellWidth()) {
            return reader.area(startX, startZ, BORDER, cell);
        }

        // Distant cells are wide, so looking twice as coarsely is not visible there.
        int step = cell >= 32 ? terrain.cellHeight() * 2 : terrain.cellHeight();
        int[] heights = new int[BORDER * BORDER];

        for (int i = 0; i < heights.length; i++) {
            heights[i] = reader.column(startX + (i % BORDER) * cell, startZ + (i / BORDER) * cell, step);
        }

        return heights;
    }
}
