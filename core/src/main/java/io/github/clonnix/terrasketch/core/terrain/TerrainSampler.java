package io.github.clonnix.terrasketch.core.terrain;

/** Reads one {@link Terrain}. Keeps caches, so every thread needs its own. */
public interface TerrainSampler {
    /** Whether {@link #density} works. If not, only {@link #surfaceHeight} can be used. */
    boolean hasDensity();

    /** The density of one block, exactly like the game would use it. Above zero is solid, the rest is air or water. */
    double density(int x, int y, int z);

    /** The highest solid block of a column. Only called when there is no density to read. */
    int surfaceHeight(int x, int z);

    /** The id of the biome at a place. */
    String biome(int x, int y, int z);

    /** The {@link Surface} of the ground, or of the water above it. */
    long surface(int x, int y, int z, boolean underwater);
}
