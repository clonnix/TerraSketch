package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.core.terrain.CellInterpolator;
import io.github.clonnix.terrasketch.core.terrain.Terrain;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Generators mark parts of their formulas: some stay the same for a whole column, others are only calculated at the
 * corners of cells and blended in between. The game acts on those marks while it generates a chunk. This does the same
 * for reading single blocks, which gives the same result as the game and saves most of the work.
 * A prepared function keeps state, so it must stay on one thread.
 */
final class PointReading implements DensityFunction.Visitor {
    private final Terrain terrain;
    private final Map<DensityFunction, DensityFunction> replaced = new HashMap<>();

    private PointReading(Terrain terrain) {
        this.terrain = terrain;
    }

    static DensityFunction prepare(DensityFunction function, Terrain terrain) {
        return function.mapAll(new PointReading(terrain));
    }

    /** For formulas that the game reads directly, without paying attention to any marks. */
    static DensityFunction withoutMarks(DensityFunction function) {
        return function.mapAll(part -> part instanceof DensityFunctions.MarkerOrMarked marker ? marker.wrapped() : part);
    }

    /** Without cells, which is faster for places that are far apart. */
    static DensityFunction prepareRough(DensityFunction function) {
        return function.mapAll(new PointReading(null));
    }

    /**
     * The numbers that biomes are chosen by, read the way the game does it while it makes chunks. Its own shortcut
     * for single places ignores the marks, and that gives other biomes with formulas that depend on the height.
     */
    static Climate.Sampler climate(NoiseRouter router, NoiseGeneratorSettings settings) {
        PointReading reading = new PointReading(null);
        return new Climate.Sampler(router.temperature().mapAll(reading), router.vegetation().mapAll(reading),
                router.continents().mapAll(reading), router.erosion().mapAll(reading), router.depth().mapAll(reading),
                router.ridges().mapAll(reading), settings.spawnTarget());
    }

    @Override
    public DensityFunction apply(DensityFunction function) {
        DensityFunction known = this.replaced.get(function);

        if (known == null) {
            known = this.replace(function);
            this.replaced.put(function, known);
        }

        return known;
    }

    private DensityFunction replace(DensityFunction function) {
        if (function instanceof DensityFunctions.MarkerOrMarked marker) {
            return switch (marker.type()) {
                case FlatCache -> new Column(marker.wrapped(), 2);
                case Cache2D -> new Column(marker.wrapped(), 0);
                case Interpolated -> this.terrain == null ? marker.wrapped() : new Interpolated(marker.wrapped(), this.terrain);
                default -> marker.wrapped();
            };
        }

        return function;
    }

    /** Calculated at the corners of cells, blended for the blocks in between. */
    private static final class Interpolated extends Replacement {
        private final CellInterpolator cells;

        private Interpolated(DensityFunction wrapped, Terrain terrain) {
            super(wrapped);
            this.cells = new CellInterpolator((x, y, z) -> wrapped.compute(new SinglePointContext(x, y, z)),
                    terrain.cellWidth(), terrain.cellHeight(), terrain.minY(), terrain.maxY());
        }

        @Override
        public double compute(FunctionContext context) {
            return this.cells.at(context.blockX(), context.blockY(), context.blockZ());
        }
    }

    /** Remembers values per column. With a shift, columns are grouped like the game's flat cache does. */
    private static final class Column extends Replacement {
        private static final int SIZE = 256;

        private final int shift;
        private final long[] keys = new long[SIZE];
        private final double[] values = new double[SIZE];

        private Column(DensityFunction wrapped, int shift) {
            super(wrapped);
            this.shift = shift;
            Arrays.fill(this.keys, Long.MIN_VALUE);
        }

        @Override
        public double compute(FunctionContext context) {
            int x = context.blockX() >> this.shift;
            int z = context.blockZ() >> this.shift;
            long key = (long) x << 32 | z & 0xFFFFFFFFL;
            int slot = (int) ((key * 0x9E3779B97F4A7C15L) >>> 56);

            if (this.keys[slot] != key) {
                this.values[slot] = this.wrapped.compute(this.shift == 0
                        ? context
                        : new SinglePointContext(x << this.shift, 0, z << this.shift));
                this.keys[slot] = key;
            }

            return this.values[slot];
        }
    }

    private abstract static class Replacement implements DensityFunction.SimpleFunction {
        protected final DensityFunction wrapped;

        private Replacement(DensityFunction wrapped) {
            this.wrapped = wrapped;
        }

        @Override
        public double minValue() {
            return this.wrapped.minValue();
        }

        @Override
        public double maxValue() {
            return this.wrapped.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException("Only exists while the map is open");
        }
    }
}
