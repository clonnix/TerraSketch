package io.github.clonnix.terrasketch.core.mesh;

import io.github.clonnix.terrasketch.core.terrain.Ground;
import io.github.clonnix.terrasketch.core.terrain.Surface;
import io.github.clonnix.terrasketch.core.tile.TerrainTile;

/**
 * Builds distant terrain out of large blocks, one for every cell of a tile. Neighbors that look the same become one
 * rectangle, which works because textures are repeated for every block when they are drawn.
 */
public final class TileMesher {
    private static final int WHITE = 0xFFFFFF;
    private static final float WATER_SURFACE = 8.0F / 9.0F;
    private static final int EARTH = 4;
    private static final int LEAVES_ABOVE_GROUND = 2;
    /** Cells of this size and more are too far away to see single layers of blocks, or the ground below trees. */
    private static final int COARSE = 8;

    private final TerrainTile tile;
    private final FaceSink sink;
    private final int cell;

    private TileMesher(TerrainTile tile, FaceSink sink) {
        this.tile = tile;
        this.sink = sink;
        this.cell = tile.key().cell();
    }

    public static void build(TerrainTile tile, FaceSink sink) {
        TileMesher mesher = new TileMesher(tile, sink);

        for (int line = 0; line < TerrainTile.SIZE; line++) {
            mesher.addTops(line);
            mesher.addWalls(Side.NORTH, line);
            mesher.addWalls(Side.SOUTH, line);
            mesher.addWalls(Side.WEST, line);
            mesher.addWalls(Side.EAST, line);

            for (int column = 0; column < TerrainTile.SIZE && mesher.cell < COARSE; column++) {
                mesher.addLeaves(column, line);
            }
        }
    }

    private void addTops(int row) {
        int start = 0;

        for (int column = 1; column <= TerrainTile.SIZE; column++) {
            if (column < TerrainTile.SIZE && this.top(column, row) == this.top(start, row)
                    && this.look(column, row) == this.look(start, row)) {
                continue;
            }

            long surface = this.surface(start, row);
            Ground ground = Surface.ground(surface);
            float y = this.top(start, row) + (ground == Ground.WATER ? WATER_SURFACE : 1.0F);
            this.sink.face(Side.UP, this.texture(surface), this.tint(surface), start * this.cell, y, row * this.cell,
                    column * this.cell, y, (row + 1) * this.cell);
            start = column;
        }
    }

    /** Adds the walls along one row for north and south, and along one column for west and east. */
    private void addWalls(Side side, int line) {
        boolean alongX = side.stepX() == 0;
        int start = 0;

        for (int i = 1; i <= TerrainTile.SIZE; i++) {
            int column = alongX ? start : line;
            int row = alongX ? line : start;
            int nextColumn = alongX ? i : line;
            int nextRow = alongX ? line : i;

            if (i < TerrainTile.SIZE && this.top(column, row) == this.top(nextColumn, nextRow)
                    && this.wallBottom(side, column, row) == this.wallBottom(side, nextColumn, nextRow)
                    && this.look(column, row) == this.look(nextColumn, nextRow)) {
                continue;
            }

            this.addWall(side, this.surface(column, row), this.top(column, row) + 1, this.wallBottom(side, column, row),
                    column * this.cell, row * this.cell,
                    (alongX ? i : line + 1) * this.cell, (alongX ? line + 1 : i) * this.cell);
            start = i;
        }
    }

    private int wallBottom(Side side, int column, int row) {
        int nextColumn = column + side.stepX();
        int nextRow = row + side.stepZ();

        // The next tile can have another level of detail, so walls at the edge go deeper to close any gap.
        if (nextColumn < 0 || nextRow < 0 || nextColumn >= TerrainTile.SIZE || nextRow >= TerrainTile.SIZE) {
            return Math.min(this.tile.top(nextColumn, nextRow), this.top(column, row)) + 1 - this.cell * 2;
        }

        return this.top(nextColumn, nextRow) + 1;
    }

    /** Like in the game, there is some earth below the surface and stone below that. */
    private void addWall(Side side, long surface, int top, int bottom, int minX, int minZ, int maxX, int maxZ) {
        if (bottom >= top) {
            return;
        }

        Ground ground = Surface.ground(surface);

        if (ground == Ground.WATER) {
            this.sink.face(side, this.texture(surface), this.tint(surface), minX, bottom, minZ, maxX, top - 1 + WATER_SURFACE, maxZ);
            return;
        }

        if (ground == Ground.STONE || ground == Ground.TERRACOTTA) {
            this.sink.face(side, this.texture(surface), this.tint(surface), minX, bottom, minZ, maxX, top, maxZ);
            return;
        }

        int earth = Math.max(bottom, top - Math.max(EARTH, this.cell));

        if (ground == Ground.GRASS && this.cell >= COARSE && !this.isCanopy(surface)) {
            this.sink.face(side, Texture.GRASS_TOP, earthy(Surface.tint(surface)), minX, earth, minZ, maxX, top, maxZ);
        } else if (ground == Ground.GRASS && this.cell > 1 && this.cell < COARSE) {
            // A large step stands for a slope of small ones, and those have grass on every block.
            this.sink.face(side, Texture.GRASS_SIDE, WHITE, minX, earth, minZ, maxX, top, maxZ);
        } else if (this.cell > 1 || ground == Ground.SAND) {
            this.sink.face(side, this.texture(surface), this.tint(surface), minX, earth, minZ, maxX, top, maxZ);
        } else {
            Texture first = ground == Ground.GRASS ? Texture.GRASS_SIDE : Texture.SNOW;
            this.sink.face(side, first, WHITE, minX, top - 1, minZ, maxX, top, maxZ);

            if (earth < top - 1) {
                this.sink.face(side, Texture.DIRT, WHITE, minX, earth, minZ, maxX, top - 1, maxZ);
            }
        }

        if (bottom < earth) {
            this.sink.face(side, Texture.STONE, WHITE, minX, bottom, minZ, maxX, earth, maxZ);
        }
    }

    private void addLeaves(int column, int row) {
        int index = row << TerrainTile.SHIFT | column;
        int trees = this.tile.trees(index);

        if (trees == 0) {
            return;
        }

        long surface = this.tile.surface(index);
        Texture texture = Surface.hasConifers(surface) ? Texture.CONIFER_LEAVES : Texture.LEAVES;
        int tint = Surface.leaves(surface);
        int ground = this.tile.top(column, row) + 1;
        int top = ground + trees;
        int bottom = ground + LEAVES_ABOVE_GROUND;
        int minX = column * this.cell;
        int minZ = row * this.cell;
        int maxX = minX + this.cell;
        int maxZ = minZ + this.cell;
        this.sink.face(Side.UP, texture, tint, minX, top, minZ, maxX, top, maxZ);

        for (Side side : Side.WALLS) {
            int nextColumn = column + side.stepX();
            int nextRow = row + side.stepZ();
            int next = bottom;

            if (nextColumn >= 0 && nextRow >= 0 && nextColumn < TerrainTile.SIZE && nextRow < TerrainTile.SIZE) {
                int nextTrees = this.tile.trees(nextRow << TerrainTile.SHIFT | nextColumn);

                if (nextTrees > 0) {
                    next = Math.max(bottom, this.tile.top(nextColumn, nextRow) + 1 + nextTrees);
                }
            }

            if (next < top) {
                this.sink.face(side, texture, tint, minX, next, minZ, maxX, top, maxZ);
            }
        }
    }

    /** The color of a slope where grass and the earth below it are too small to tell apart. */
    private static int earthy(int tint) {
        int red = ((tint >> 16 & 0xFF) * 3 + 0xE8) / 4;
        int green = ((tint >> 8 & 0xFF) * 3 + 0xA6) / 4;
        int blue = ((tint & 0xFF) * 3 + 0x74) / 4;
        return red << 16 | green << 8 | blue;
    }

    private long surface(int column, int row) {
        return this.tile.surface(row << TerrainTile.SHIFT | column);
    }

    /** Equal for cells whose ground looks the same. */
    private long look(int column, int row) {
        long surface = this.surface(column, row);
        long look = Surface.of(Surface.ground(surface), this.tint(surface));
        return this.isCanopy(surface) ? Surface.withTrees(look, 0, Surface.hasConifers(surface)) : look;
    }

    /** The highest visible block, which is the top of the trees in coarse tiles. */
    private int top(int column, int row) {
        int trees = this.cell < COARSE ? 0 : this.tile.trees(row << TerrainTile.SHIFT | column);
        return this.tile.top(column, row) + trees;
    }

    private boolean isCanopy(long surface) {
        return this.cell >= COARSE && Surface.hasTrees(surface);
    }

    private int tint(long surface) {
        if (this.isCanopy(surface)) {
            return Surface.leaves(surface);
        }

        Ground ground = Surface.ground(surface);
        return ground == Ground.GRASS || ground == Ground.WATER ? Surface.tint(surface) : WHITE;
    }

    private Texture texture(long surface) {
        if (this.isCanopy(surface)) {
            return Surface.hasConifers(surface) ? Texture.CONIFER_LEAVES : Texture.LEAVES;
        }

        return switch (Surface.ground(surface)) {
            case GRASS -> Texture.GRASS_TOP;
            case SAND -> Texture.SAND;
            case SNOW -> Texture.SNOW;
            case STONE -> Texture.STONE;
            case TERRACOTTA -> Texture.TERRACOTTA;
            case WATER -> Texture.WATER;
        };
    }
}
