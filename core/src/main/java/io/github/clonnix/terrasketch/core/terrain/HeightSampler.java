package io.github.clonnix.terrasketch.core.terrain;

/** Finds the highest solid block of columns, either exactly at a point or interpolated like the game does. */
public final class HeightSampler {
    private final Terrain terrain;
    private final TerrainSampler sampler;

    public HeightSampler(Terrain terrain, TerrainSampler sampler) {
        this.terrain = terrain;
        this.sampler = sampler;
    }

    /**
     * Heights of single columns, for views where a pixel covers several blocks.
     *
     * @param step how far to move down between samples; features thinner than this can be missed
     */
    public int column(int x, int z, int step) {
        if (!this.sampler.hasDensity()) {
            return this.sampler.surfaceHeight(x, z);
        }

        int air = this.terrain.maxY();

        while (air > this.terrain.minY()) {
            int y = Math.max(this.terrain.minY(), air - step);

            if (this.sampler.density(x, y, z) > 0.0) {
                return this.refine(x, z, y, air);
            }

            air = y;
        }

        return this.terrain.minY() - 1;
    }

    private int refine(int x, int z, int solid, int air) {
        while (air - solid > 1) {
            int middle = (air + solid) >> 1;

            if (this.sampler.density(x, middle, z) > 0.0) {
                solid = middle;
            } else {
                air = middle;
            }
        }

        return solid;
    }

    /**
     * Heights of a square area, sampled at the corners of the generator's cells and interpolated in between.
     * This is how the game places blocks, so the result matches the real terrain block by block.
     *
     * @param stride blocks between two neighboring results
     */
    public int[] area(int startX, int startZ, int size, int stride) {
        int[] heights = new int[size * size];

        if (!this.sampler.hasDensity()) {
            for (int i = 0; i < heights.length; i++) {
                heights[i] = this.sampler.surfaceHeight(startX + (i % size) * stride, startZ + (i / size) * stride);
            }

            return heights;
        }

        CornerGrid grid = new CornerGrid(startX, startZ, (size - 1) * stride + 1);

        for (int i = 0; i < heights.length; i++) {
            heights[i] = grid.height(startX + (i % size) * stride, startZ + (i / size) * stride);
        }

        return heights;
    }

    /** Densities at cell corners, read from the generator only when needed. */
    private final class CornerGrid {
        private final int width = HeightSampler.this.terrain.cellWidth();
        private final int height = HeightSampler.this.terrain.cellHeight();
        private final int minY = HeightSampler.this.terrain.minY();
        private final int layers = Math.ceilDiv(HeightSampler.this.terrain.maxY() - this.minY, this.height);

        private final int firstX;
        private final int firstZ;
        private final int columns;
        private final double[][] corners;

        private CornerGrid(int startX, int startZ, int blocks) {
            this.firstX = Math.floorDiv(startX, this.width);
            this.firstZ = Math.floorDiv(startZ, this.width);
            this.columns = Math.ceilDiv(blocks, this.width) + 2;
            this.corners = new double[this.columns * this.columns][];
        }

        private double[] corner(int column, int row) {
            int index = row * this.columns + column;
            double[] values = this.corners[index];

            if (values == null) {
                values = new double[this.layers + 1];
                java.util.Arrays.fill(values, Double.NaN);
                this.corners[index] = values;
            }

            return values;
        }

        private double read(double[] values, int column, int row, int layer) {
            double value = values[layer];

            if (Double.isNaN(value)) {
                value = HeightSampler.this.sampler.density((this.firstX + column) * this.width,
                        this.minY + layer * this.height, (this.firstZ + row) * this.width);
                values[layer] = value;
            }

            return value;
        }

        private int height(int x, int z) {
            int column = Math.floorDiv(x, this.width) - this.firstX;
            int row = Math.floorDiv(z, this.width) - this.firstZ;
            double u = (double) Math.floorMod(x, this.width) / this.width;
            double v = (double) Math.floorMod(z, this.width) / this.width;

            double[] a = this.corner(column, row);
            double[] b = this.corner(column + 1, row);
            double[] c = this.corner(column, row + 1);
            double[] d = this.corner(column + 1, row + 1);

            double above = this.blend(a, b, c, d, column, row, this.layers, u, v);

            for (int layer = this.layers - 1; layer >= 0; layer--) {
                double below = this.blend(a, b, c, d, column, row, layer, u, v);

                if (above > 0.0 || below > 0.0) {
                    for (int block = this.height - 1; block >= 0; block--) {
                        double t = (double) block / this.height;

                        if (below + (above - below) * t > 0.0) {
                            return this.minY + layer * this.height + block;
                        }
                    }
                }

                above = below;
            }

            return this.minY - 1;
        }

        private double blend(double[] a, double[] b, double[] c, double[] d, int column, int row, int layer,
                             double u, double v) {
            double north = this.read(a, column, row, layer);
            double south = v == 0.0 ? 0.0 : this.read(c, column, row + 1, layer);

            if (u != 0.0) {
                north += (this.read(b, column + 1, row, layer) - north) * u;

                if (v != 0.0) {
                    south += (this.read(d, column + 1, row + 1, layer) - south) * u;
                }
            }

            return v == 0.0 ? north : north + (south - north) * v;
        }
    }
}
