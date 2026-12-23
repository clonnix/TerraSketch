package io.github.clonnix.terrasketch.worldgen;

import com.mojang.serialization.MapCodec;
import io.github.clonnix.terrasketch.core.terrain.CellInterpolator;
import net.minecraft.util.Interval;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.op.CacheFunction;

import java.util.Arrays;

/**
 * The game is made for calculating whole chunks. These parts of formulas make single places fast, by remembering a lot of
 * them. Every one of them belongs to the thread that made it.
 */
final class RememberedFormulas {
    private RememberedFormulas() {
    }

    /** Whether a part is the same for a whole column, and important enough for the game to remember it as well. */
    static boolean isColumn(DensityFunction function) {
        return function instanceof CacheFunction && (function.domainAxes() & DensityFunction.AXIS_Y) == 0;
    }

    static DensityFunction withoutCache(DensityFunction function) {
        return ((CacheFunction) function).input();
    }

    private abstract static class Part implements DensityFunction {
        protected final DensityFunction input;

        private Part(DensityFunction input) {
            this.input = input;
        }

        protected abstract DensityFunction with(DensityFunction input);

        @Override
        public DensityFunction rewriteChildren(DfRewriteRule rule) {
            DensityFunction changed = rule.rewrite(this.input);
            return changed == this.input ? this : this.with(changed);
        }

        @Override
        public Interval range() {
            return this.input.range();
        }

        @Override
        public int domainAxes() {
            return this.input.domainAxes();
        }

        @Override
        public MapCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException("Only exists while the map is open");
        }
    }

    private interface PointSampler extends DensitySampler {
        @Override
        default void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
            DensitySampler.sampleVolumeNaive(context, output, volume, this);
        }
    }

    /** Calculated at the corners of cells, blended for the blocks in between. */
    static final class Smooth extends Part {
        private final int width;
        private final int height;
        private final int minY;
        private final int maxY;

        Smooth(DensityFunction input, int width, int height, int minY, int maxY) {
            super(input);
            this.width = width;
            this.height = height;
            this.minY = minY;
            this.maxY = maxY;
        }

        @Override
        protected DensityFunction with(DensityFunction input) {
            return new Smooth(input, this.width, this.height, this.minY, this.maxY);
        }

        @Override
        public DensitySampler compileSampler(CompileContext context) {
            DensitySampler sampler = this.input.compileSampler(context);
            SamplerContext[] current = new SamplerContext[1];
            CellInterpolator cells = new CellInterpolator((x, y, z) -> sampler.sampleValue(current[0], x, y, z), this.width, this.height, this.minY, this.maxY);
            return (PointSampler) (samplerContext, x, y, z) -> {
                current[0] = samplerContext;
                return (float) cells.at(x, y, z);
            };
        }
    }

    /** Remembers values per column. */
    static final class Column extends Part {
        private static final int SIZE = 256;

        Column(DensityFunction input) {
            super(input);
        }

        @Override
        protected DensityFunction with(DensityFunction input) {
            return new Column(input);
        }

        @Override
        public DensitySampler compileSampler(CompileContext context) {
            DensitySampler sampler = this.input.compileSampler(context);
            long[] keys = new long[SIZE];
            float[] values = new float[SIZE];
            Arrays.fill(keys, Long.MIN_VALUE);
            return (PointSampler) (samplerContext, x, y, z) -> {
                long key = (long) x << 32 | z & 0xFFFFFFFFL;
                int slot = (int) ((key * 0x9E3779B97F4A7C15L) >>> 56);

                if (keys[slot] != key) {
                    values[slot] = sampler.sampleValue(samplerContext, x, 0, z);
                    keys[slot] = key;
                }

                return values[slot];
            };
        }
    }
}
