package io.github.clonnix.terrasketch.core.tile;

/** Finished heights and colors of one tile. Never changes after it is built. */
public final class TerrainTile {
    public static final int SHIFT = 6;
    public static final int SIZE = 1 << SHIFT;

    private final TileKey key;
    private final int[] heights;
    private final int[] colors;

    TerrainTile(TileKey key, int[] heights, int[] colors) {
        this.key = key;
        this.heights = heights;
        this.colors = colors;
    }

    public TileKey key() {
        return this.key;
    }

    /** The cell that holds a block. The block must be inside this tile. */
    public int index(int blockX, int blockZ) {
        int mask = SIZE - 1;
        return ((blockZ >> this.key.level()) & mask) << SHIFT | ((blockX >> this.key.level()) & mask);
    }

    public boolean contains(int blockX, int blockZ) {
        int shift = this.key.level() + SHIFT;
        return blockX >> shift == this.key.x() && blockZ >> shift == this.key.z();
    }

    /** The highest solid block, which is below sea level under water. */
    public int height(int index) {
        return this.heights[index];
    }

    /** The shaded color as 0xRRGGBB. */
    public int color(int index) {
        return this.colors[index];
    }
}
