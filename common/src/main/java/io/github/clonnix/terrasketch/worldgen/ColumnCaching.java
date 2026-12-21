package io.github.clonnix.terrasketch.worldgen;

import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Generators mark the parts of their formulas that stay the same for a whole column. The game only acts on those marks
 * while it generates a chunk. This does the same for reading single points, which saves most of the work.
 * The result keeps state, so it must stay on one thread.
 */
final class ColumnCaching implements DensityFunction.Visitor {
    private final Map<DensityFunction, DensityFunction> replaced = new HashMap<>();

    static DensityFunction forPoints(DensityFunction function) {
        return function.mapAll(new ColumnCaching());
    }

    @Override
    public DensityFunction apply(DensityFunction function) {
        DensityFunction known = this.replaced.get(function);

        if (known == null) {
            known = replace(function);
            this.replaced.put(function, known);
        }

        return known;
    }

    private static DensityFunction replace(DensityFunction function) {
        if (function instanceof DensityFunctions.MarkerOrMarked marker) {
            return switch (marker.type()) {
                case FlatCache -> new Column(marker.wrapped(), 2);
                case Cache2D -> new Column(marker.wrapped(), 0);
                default -> marker.wrapped();
            };
        }

        return function;
    }

    /** Remembers values per column. With a shift, columns are grouped like the game's flat cache does. */
    private static final class Column implements DensityFunction.SimpleFunction {
        private static final int SIZE = 256;

        private final DensityFunction wrapped;
        private final int shift;
        private final long[] keys = new long[SIZE];
        private final double[] values = new double[SIZE];

        private Column(DensityFunction wrapped, int shift) {
            this.wrapped = wrapped;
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
                        : new DensityFunction.SinglePointContext(x << this.shift, 0, z << this.shift));
                this.keys[slot] = key;
            }

            return this.values[slot];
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
