package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.core.fast.FastGenerator;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/** Lets the game choose biomes from numbers that were calculated outside of it. Used by one thread. */
final class FastClimate {
    private final FastGenerator.World world;
    private final long seed;
    private final float[] values = new float[6];
    private int x;
    private int y;
    private int z;
    private boolean known;

    FastClimate(FastGenerator.World world, long seed) {
        this.world = world;
        this.seed = seed;
    }

    /** All six are calculated together, because the game always asks for all of them. */
    private double get(int number, int x, int y, int z) {
        if (!this.known || this.x != x || this.y != y || this.z != z) {
            this.world.climate(this.seed, x, y, z, this.values);
            this.x = x;
            this.y = y;
            this.z = z;
            this.known = true;
        }

        return this.values[number];
    }

    /** One of the numbers, in the shape that the game expects. */
    final class Value implements DensityFunction.SimpleFunction {
        private final int number;

        Value(int number) {
            this.number = number;
        }

        @Override
        public double compute(FunctionContext context) {
            return FastClimate.this.get(this.number, context.blockX(), context.blockY(), context.blockZ());
        }

        @Override
        public double minValue() {
            return -1000000.0;
        }

        @Override
        public double maxValue() {
            return 1000000.0;
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException("Only exists while seeds are searched");
        }
    }
}
