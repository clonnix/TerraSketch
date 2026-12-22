package io.github.clonnix.terrasketch.core.fast;

import io.github.clonnix.terrasketch.core.sketch.RoughLayout;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;

/** A terrain generator that runs outside of the game. It has the same numbers, but is a lot faster. */
public final class FastGenerator {
    private final long pointer;

    private FastGenerator(long pointer) {
        this.pointer = pointer;
        Native.CLEANER.register(this, () -> Native.closeGenerator(pointer));
    }

    /**
     * @param formulas everything that the generator is made of, see FormulaExport
     * @throws UnsupportedOperationException when this computer or one of the formulas is not supported
     */
    public static FastGenerator open(String formulas) {
        if (Native.PROBLEM != null) {
            throw new UnsupportedOperationException(Native.PROBLEM);
        }

        try {
            return new FastGenerator(Native.openGenerator(formulas));
        } catch (IllegalStateException error) {
            throw new UnsupportedOperationException(error.getMessage());
        }
    }

    /** How many blocks its quick estimates are off for most places, or -1 when it does not use any. */
    public int estimateError() {
        return Native.estimateError(this.pointer);
    }

    public World openWorld() {
        return new World(this);
    }

    public Scout openScout(RoughLayout layout) {
        return new Scout(this, layout);
    }

    /** The ground of one seed after another. For one thread. */
    public static final class World {
        /** Keeps it from being closed. */
        private final FastGenerator generator;
        private final long pointer;
        private long seed;
        private boolean isOpen;

        private World(FastGenerator generator) {
            this.generator = generator;
            long opened = Native.openWorld(generator.pointer);
            this.pointer = opened;
            Native.CLEANER.register(this, () -> Native.closeWorld(opened));
        }

        /** The highest solid block. */
        public int height(long seed, int x, int z) {
            this.open(seed);
            return Native.height(this.pointer, x, z);
        }

        /** About how high it is, which is a lot faster. Only for generators that have estimates. */
        public int estimate(long seed, int x, int z) {
            this.open(seed);
            return Native.estimate(this.pointer, x, z);
        }

        private void open(long seed) {
            if (!this.isOpen || this.seed != seed) {
                this.isOpen = true;
                this.seed = seed;
                Native.setSeed(this.pointer, seed);
            }
        }
    }

    /** Looks at many seeds and only tells about the promising ones. For one thread. */
    public static final class Scout implements SeedSearch.Scout {
        private static final int COUNT = 32;

        private final FastGenerator generator;
        private final long pointer;
        private final long[] found = new long[COUNT * 3];

        private Scout(FastGenerator generator, RoughLayout layout) {
            this.generator = generator;
            long opened = Native.openScout(generator.pointer, layout.grid(), layout.wholes(), layout.parts());
            this.pointer = opened;
            Native.CLEANER.register(this, () -> Native.closeScout(opened));
        }

        @Override
        public int look(long random, double needed, boolean lenient, SeedSearch.Match[] matches) {
            int count = Math.min(COUNT, matches.length);
            int promising = Native.look(this.pointer, random, count, (float) needed, lenient, this.found);

            for (int i = 0; i < promising; i++) {
                long move = this.found[i * 3 + 1];
                matches[i] = new SeedSearch.Match(this.found[i * 3], (int) (move >> 32), (int) move,
                        Float.intBitsToFloat((int) this.found[i * 3 + 2]), !lenient);
            }

            return promising;
        }

        @Override
        public int seedsPerLook() {
            return COUNT;
        }
    }
}
