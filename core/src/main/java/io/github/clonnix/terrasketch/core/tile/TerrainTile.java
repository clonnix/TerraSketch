package io.github.clonnix.terrasketch.core.tile;

/** A finished square of terrain. Never changes after it is built. */
public final class TerrainTile {
    public static final int SHIFT = 6;
    public static final int SIZE = 1 << SHIFT;

    /** Heights include one more cell on every side, so slopes and walls at the edge are known. */
    static final int BORDERED = SIZE + 2;

    private final TileKey key;
    private final int seaLevel;
    private final int[] heights;
    private final long[] surfaces;
    private final byte[] trees;
    private final int[] colors;
    private final int highest;

    TerrainTile(TileKey key, int seaLevel, int[] heights, long[] surfaces, byte[] trees, int[] colors) {
        this.key = key;
        this.seaLevel = seaLevel;
        this.heights = heights;
        this.surfaces = surfaces;
        this.trees = trees;
        this.colors = colors;

        int highest = seaLevel;

        for (int height : heights) {
            highest = Math.max(highest, height);
        }

        this.highest = highest;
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

    /** The highest solid block of the ground, which is below sea level under water. */
    public int height(int index) {
        return this.ground(index & SIZE - 1, index >> SHIFT);
    }

    /** Like {@link #height}, by column and row. One cell outside of the tile is allowed. */
    public int ground(int column, int row) {
        return this.heights[(row + 1) * BORDERED + column + 1];
    }

    /** The highest visible block, which is the water where there is some. */
    public int top(int column, int row) {
        return Math.max(this.ground(column, row), this.seaLevel - 1);
    }

    public long surface(int index) {
        return this.surfaces[index];
    }

    /** How far trees rise above the ground, or zero without trees. */
    public int trees(int index) {
        return this.trees[index];
    }

    /** The shaded color for maps, as 0xRRGGBB. */
    public int color(int index) {
        return this.colors[index];
    }

    /** The highest block in this tile, not counting trees. */
    public int highest() {
        return this.highest;
    }
}
