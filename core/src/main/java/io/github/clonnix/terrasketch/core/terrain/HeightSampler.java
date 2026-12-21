package io.github.clonnix.terrasketch.core.terrain;

/** Finds the highest solid block of a column. */
public final class HeightSampler {
    /** Caves only cut slightly below zero. Anything lower than this is open air, so the cell can be skipped. */
    private static final double OPEN_AIR = -0.15;

    private final Terrain terrain;
    private final TerrainSampler sampler;

    public HeightSampler(Terrain terrain, TerrainSampler sampler) {
        this.terrain = terrain;
        this.sampler = sampler;
    }

    /** The exact height. Looks at every block of a cell unless it is clearly open air. */
    public int exact(int x, int z) {
        if (!this.sampler.hasDensity()) {
            return this.sampler.surfaceHeight(x, z);
        }

        int cell = this.terrain.cellHeight();
        int top = Math.ceilDiv(this.terrain.maxY(), cell) * cell;
        boolean airAbove = this.sampler.density(x, top, z) < OPEN_AIR;

        for (int bottom = top - cell; bottom + cell > this.terrain.minY(); bottom -= cell) {
            boolean airBelow = this.sampler.density(x, bottom, z) < OPEN_AIR;

            if (!airAbove || !airBelow) {
                for (int y = Math.min(bottom + cell, this.terrain.maxY()) - 1; y >= Math.max(bottom, this.terrain.minY()); y--) {
                    if (this.sampler.density(x, y, z) > 0.0) {
                        return y;
                    }
                }
            }

            airAbove = airBelow;
        }

        return this.terrain.minY() - 1;
    }

    /**
     * A faster height for views where a pixel covers several blocks.
     *
     * @param step how far to move down between samples; features thinner than this can be missed
     */
    public int approximate(int x, int z, int step) {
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
}
