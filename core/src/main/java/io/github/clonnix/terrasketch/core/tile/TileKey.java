package io.github.clonnix.terrasketch.core.tile;

/** A square of {@link TerrainTile#SIZE} cells. A cell of level n is 2^n blocks wide. */
public record TileKey(int level, int x, int z) {
    public static final int MAX_LEVEL = 12;

    public static TileKey at(int level, int blockX, int blockZ) {
        int shift = level + TerrainTile.SHIFT;
        return new TileKey(level, blockX >> shift, blockZ >> shift);
    }

    public int cell() {
        return 1 << this.level;
    }

    public int startX() {
        return this.x << (this.level + TerrainTile.SHIFT);
    }

    public int startZ() {
        return this.z << (this.level + TerrainTile.SHIFT);
    }
}
