package io.github.clonnix.terrasketch.core.terrain;

/**
 * A world that can be looked at without generating any chunks. Implementations are thread safe;
 * the samplers they open are not.
 */
public interface Terrain {
    /** The lowest block that can be solid. */
    int minY();

    /** The first block above the highest one that can be solid. */
    int maxY();

    int seaLevel();

    /** Horizontal size of the cells the generator interpolates between. */
    int cellWidth();

    /** Vertical size of the cells the generator interpolates between. */
    int cellHeight();

    TerrainSampler openSampler();
}
