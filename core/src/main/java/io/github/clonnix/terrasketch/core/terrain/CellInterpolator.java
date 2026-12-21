package io.github.clonnix.terrasketch.core.terrain;

import java.util.Arrays;

/**
 * Reads a density at the corners of cells and blends between them, which is how the game smooths its terrain.
 * Corners are kept, because neighboring blocks share them. Not thread safe.
 */
public final class CellInterpolator {
    private static final int SHIFT = 5;
    private static final int COLUMNS = 1 << SHIFT;

    private final Source source;
    private final int cellWidth;
    private final int cellHeight;
    private final int firstLayer;
    private final int layers;

    private final double[][] corners = new double[COLUMNS * COLUMNS][];
    private final long[] keys = new long[COLUMNS * COLUMNS];

    public CellInterpolator(Source source, int cellWidth, int cellHeight, int minY, int maxY) {
        this.source = source;
        this.cellWidth = cellWidth;
        this.cellHeight = cellHeight;
        this.firstLayer = Math.floorDiv(minY, cellHeight);
        this.layers = Math.ceilDiv(maxY, cellHeight) - this.firstLayer + 1;
    }

    public double at(int x, int y, int z) {
        int column = Math.floorDiv(x, this.cellWidth);
        int layer = Math.floorDiv(y, this.cellHeight);
        int row = Math.floorDiv(z, this.cellWidth);
        double u = (double) (x - column * this.cellWidth) / this.cellWidth;
        double t = (double) (y - layer * this.cellHeight) / this.cellHeight;
        double v = (double) (z - row * this.cellWidth) / this.cellWidth;

        // Blocks on the edge of a cell need fewer corners, which matters for distant terrain.
        double north = this.edge(column, layer, row, t);

        if (u != 0.0) {
            north += (this.edge(column + 1, layer, row, t) - north) * u;
        }

        if (v == 0.0) {
            return north;
        }

        double south = this.edge(column, layer, row + 1, t);

        if (u != 0.0) {
            south += (this.edge(column + 1, layer, row + 1, t) - south) * u;
        }

        return north + (south - north) * v;
    }

    private double edge(int column, int layer, int row, double t) {
        double below = this.corner(column, layer, row);
        return t == 0.0 ? below : below + (this.corner(column, layer + 1, row) - below) * t;
    }

    private double corner(int column, int layer, int row) {
        int index = layer - this.firstLayer;

        if (index < 0 || index >= this.layers) {
            return this.read(column, layer, row);
        }

        double[] values = this.column(column, row);
        double value = values[index];

        if (Double.isNaN(value)) {
            value = this.read(column, layer, row);
            values[index] = value;
        }

        return value;
    }

    private double[] column(int column, int row) {
        int slot = (row & COLUMNS - 1) << SHIFT | column & COLUMNS - 1;
        long key = (long) column << 32 | row & 0xFFFFFFFFL;
        double[] values = this.corners[slot];

        if (values == null) {
            values = new double[this.layers];
            this.corners[slot] = values;
        } else if (this.keys[slot] == key) {
            return values;
        }

        Arrays.fill(values, Double.NaN);
        this.keys[slot] = key;
        return values;
    }

    private double read(int column, int layer, int row) {
        return this.source.density(column * this.cellWidth, layer * this.cellHeight, row * this.cellWidth);
    }

    @FunctionalInterface
    public interface Source {
        double density(int x, int y, int z);
    }
}
