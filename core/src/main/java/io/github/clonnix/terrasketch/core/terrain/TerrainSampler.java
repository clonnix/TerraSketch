package io.github.clonnix.terrasketch.core.terrain;

/** Reads one {@link Terrain}. Keeps caches, so every thread needs its own. */
public interface TerrainSampler {
    /** Set on a surface color when steep slopes keep it instead of turning into bare rock. */
    int KEEP_ON_CLIFFS = 1 << 24;

    /** Whether {@link #density} works. If not, only {@link #surfaceHeight} can be used. */
    boolean hasDensity();

    /** The density of one block, exactly like the game would use it. Above zero is solid, the rest is air or water. */
    double density(int x, int y, int z);

    /** The highest solid block of a column. Only called when there is no density to read. */
    int surfaceHeight(int x, int z);

    /** The color of the ground, or of the water above it, as 0xRRGGBB, optionally with {@link #KEEP_ON_CLIFFS}. */
    int surfaceColor(int x, int y, int z, boolean underwater);
}
