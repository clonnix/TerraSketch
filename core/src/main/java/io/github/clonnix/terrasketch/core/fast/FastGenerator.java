package io.github.clonnix.terrasketch.core.fast;

import io.github.clonnix.terrasketch.core.sketch.RoughLayout;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;

import java.lang.ref.Reference;
import java.util.Arrays;

/**
 * A terrain generator that runs outside of the game. It has the same numbers, but is a lot faster.
 *
 * <p>Everything native is freed once Java does not need the object anymore. That can already be while its last method
 * runs, so all of them keep it alive until they are done.
 */
public final class FastGenerator {
    /** How many numbers the graphics card needs for a seed. */
    public static final int SEED_WORDS = 6;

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
        try {
            return Native.estimateError(this.pointer);
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    /**
     * Makes random seeds.
     *
     * @param words gets the {@link #SEED_WORDS} numbers for each of them that the shaders need
     */
    public static void makeSeeds(long random, long[] seeds, int[] words) {
        if (words.length != seeds.length * SEED_WORDS) {
            throw new IllegalArgumentException("Every seed needs " + SEED_WORDS + " numbers");
        }

        Native.seeds(random, seeds, words);
    }

    /**
     * @param octaves how many octaves have to be shuffled for every seed
     * @param words   how many numbers those have together
     * @param shuffle makes these numbers
     * @param look    slides the drawing over the estimated heights of every seed
     * @param names   the numbers that the first one reads
     * @param numbers the numbers that the second one reads
     * @param sieve   sorts out most seeds before that, or null when it cannot
     * @param fine    sorts out most of the others with the numbers of the look, or null when it cannot
     */
    public record Shaders(int octaves, int words, String shuffle, String look, int[] names, int[] numbers, Sieve sieve, FineSieve fine) {
        public static final int PROBE_BYTES = 12 * 4;
        /** How far the drawing can move to each side, in steps of the grid. */
        public static final int RANGE = 14;
        /** Only every second step is tried. */
        public static final int ACROSS = RANGE + 1;

        /** The memory for one seed. */
        public long seedBytes() {
            return (long) this.words * Integer.BYTES;
        }
    }

    /**
     * The same for a much rougher look, with fewer octaves.
     *
     * @param drawing what it looks for
     */
    public record Sieve(int octaves, int words, String shuffle, String sift, int[] names, int[] numbers, Lattice drawing) {
        /** The memory for one seed. */
        public long seedBytes() {
            return (long) this.words * Integer.BYTES;
        }
    }

    /** Looks at the ground between the first sieve and the real look, and finds out where the drawing could be. */
    public record FineSieve(String sift, Lattice drawing) {
    }

    /**
     * The drawing for a sieve.
     *
     * @param layout the columns and rows of its lattice, the block where it starts, and how far its cells are apart
     */
    public record Lattice(int[] layout, int[] probes) {
        public static final int PROBE_BYTES = 8 * 4;
        private static final int LAYOUT = 5;

        private static Lattice of(int[] words) {
            return new Lattice(Arrays.copyOf(words, LAYOUT), Arrays.copyOfRange(words, LAYOUT, words.length));
        }
    }

    /** Whether there are heights without the underground. Some formulas have no caves in them. */
    public boolean hasSurface() {
        try {
            return Native.hasSurface(this.pointer);
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    public boolean hasClimate() {
        try {
            return Native.hasClimate(this.pointer);
        } finally {
            Reference.reachabilityFence(this);
        }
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
            Reference.reachabilityFence(generator);
            this.pointer = opened;
            Native.CLEANER.register(this, () -> Native.closeWorld(opened));
        }

        /** The highest solid block. */
        public int height(long seed, int x, int z) {
            this.open(seed);
            try {
                return Native.height(this.pointer, x, z);
            } finally {
                Reference.reachabilityFence(this);
            }
        }

        /** The highest solid block if there were no caves. Faster, and right for nearly all places. Only for generators that have it. */
        public int surface(long seed, int x, int z) {
            this.open(seed);
            try {
                return Native.surface(this.pointer, x, z);
            } finally {
                Reference.reachabilityFence(this);
            }
        }

        /**
         * Says which places will probably be asked for next. That costs nothing, but makes them faster.
         *
         * @param surface whether that is for {@link #surface} or for {@link #height}
         * @param places  see {@link SeedSearch.World#prepare}
         */
        public void prepare(long seed, boolean surface, int group, int[] places) {
            this.open(seed);
            try {
                Native.prepare(this.pointer, surface, group, places);
            } finally {
                Reference.reachabilityFence(this);
            }
        }

        /** About how high it is, which is a lot faster. Only for generators that have estimates. */
        public int estimate(long seed, int x, int z) {
            this.open(seed);
            try {
                return Native.estimate(this.pointer, x, z);
            } finally {
                Reference.reachabilityFence(this);
            }
        }

        /**
         * The numbers that biomes follow from. Only for generators that have a climate.
         *
         * @param values gets the temperature, vegetation, continents, erosion, depth and ridges
         */
        public void climate(long seed, int x, int y, int z, float[] values) {
            this.open(seed);
            try {
                Native.climate(this.pointer, x, y, z, values);
            } finally {
                Reference.reachabilityFence(this);
            }
        }

        private void open(long seed) {
            if (!this.isOpen || this.seed != seed) {
                this.isOpen = true;
                this.seed = seed;
                try {
                    Native.setSeed(this.pointer, seed);
                } finally {
                    Reference.reachabilityFence(this);
                }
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
            Reference.reachabilityFence(generator);
            this.pointer = opened;
            Native.CLEANER.register(this, () -> Native.closeScout(opened));
        }

        @Override
        public int look(long random, double needed, boolean lenient, SeedSearch.Match[] matches) {
            int count = Math.min(COUNT, matches.length);
            int promising;

            try {
                promising = Native.look(this.pointer, random, count, (float) needed, lenient, this.found);
            } finally {
                Reference.reachabilityFence(this);
            }

            for (int i = 0; i < promising; i++) {
                matches[i] = this.match(i, !lenient);
            }

            return promising;
        }

        @Override
        public SeedSearch.Match settle(SeedSearch.Match rough) {
            try {
                Native.settle(this.pointer, rough.seed(), rough.moveX(), rough.moveZ(), this.found);
            } finally {
                Reference.reachabilityFence(this);
            }
            return this.match(0, rough.complete());
        }

        private SeedSearch.Match match(int number, boolean complete) {
            long move = this.found[number * 3 + 1];
            return new SeedSearch.Match(this.found[number * 3], (int) (move >> 32), (int) move, Float.intBitsToFloat((int) this.found[number * 3 + 2]), complete);
        }

        /**
         * The same look, written for graphics cards.
         *
         * @throws UnsupportedOperationException when the formulas cannot be used there
         */
        public Shaders shaders() {
            try {
                String[] parts = Native.shaders(this.pointer).split("\n----\n");
                Sieve sieve = null;

                if (parts.length > 7) {
                    sieve = new Sieve(Integer.parseInt(parts[7]), Integer.parseInt(parts[8]), parts[9], parts[10], numbers(parts[11]), numbers(parts[12]),
                            Lattice.of(Native.sieveWords(this.pointer, false)));
                }

                FineSieve fine = parts[6].equals("none") ? null : new FineSieve(parts[6], Lattice.of(Native.sieveWords(this.pointer, true)));
                return new Shaders(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), parts[2], parts[3], numbers(parts[4]), numbers(parts[5]), sieve, fine);
            } catch (IllegalStateException error) {
                throw new UnsupportedOperationException(error.getMessage());
            } finally {
                Reference.reachabilityFence(this);
            }
        }

        private static int[] numbers(String text) {
            return Arrays.stream(text.split(" ")).mapToInt(Integer::parseInt).toArray();
        }

        /** How much a world is like the drawing on the coarse grid, to compare it with what a graphics card says. */
        public float score(SeedSearch.Match match) {
            try {
                return Native.score(this.pointer, match.seed(), match.moveX(), match.moveZ());
            } finally {
                Reference.reachabilityFence(this);
            }
        }

        /** The drawing, as the shaders need it. */
        public int[] words() {
            try {
                return Native.sketchWords(this.pointer);
            } finally {
                Reference.reachabilityFence(this);
            }
        }

        @Override
        public int seedsPerLook() {
            return COUNT;
        }
    }
}
