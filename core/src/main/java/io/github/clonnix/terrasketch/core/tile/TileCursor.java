package io.github.clonnix.terrasketch.core.tile;

/** Reads single cells for a view. Remembers the last tile, because neighboring pixels mostly share it. */
public final class TileCursor {
    private static final int FALLBACK_LEVELS = 5;

    private final TileStore store;
    private TileKey wanted;
    private TerrainTile tile;
    private int index;

    public TileCursor(TileStore store) {
        this.store = store;
    }

    /** Moves to a block. Uses a coarser tile while the right one is still being built. */
    public boolean move(int level, int blockX, int blockZ, double priority) {
        int shift = level + TerrainTile.SHIFT;

        if (this.wanted == null || this.wanted.level() != level
                || this.wanted.x() != blockX >> shift || this.wanted.z() != blockZ >> shift) {
            this.wanted = TileKey.at(level, blockX, blockZ);
            this.tile = this.store.request(this.wanted, priority);

            for (int i = 1; this.tile == null && i <= FALLBACK_LEVELS && level + i <= TileKey.MAX_LEVEL; i++) {
                this.tile = this.store.peek(TileKey.at(level + i, blockX, blockZ));
            }
        }

        if (this.tile == null) {
            return false;
        }

        this.index = this.tile.index(blockX, blockZ);
        return true;
    }

    public int height() {
        return this.tile.height(this.index);
    }

    public int color() {
        return this.tile.color(this.index);
    }
}
