package io.github.clonnix.terrasketch.core.fast;

import io.github.clonnix.terrasketch.core.sketch.RoughLayout;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;

import java.lang.ref.Reference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A terrain generator that runs outside of the game. It has the same numbers, but is a lot faster.
 *
 * <p>Everything native is freed once Java does not need the object anymore. That can already be while its last method
 * runs, so all of them keep it alive until they are done.
 */
public final class FastGenerator {
    /** How far apart the numbers are that the seeds of a batch are made of. The native code and the card have the same one. */
    private static final long SEED_STEP = 0x9E3779B97F4A7C15L;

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

    /** Which seed a graphics card means. It makes its own ones, from the number of a batch and their place in it. */
    public static long seedAt(long random, int index) {
        return Native.seedAt(random, index);
    }

    /** What a batch has to start from to get the same seeds without the first ones. */
    public static long skip(long random, int seeds) {
        return random + seeds * SEED_STEP;
    }

    /**
     * @param octaves how many octaves have to be shuffled for every seed
     * @param words   how many numbers those have together
     * @param shuffle makes these numbers
     * @param look    slides the drawing over the estimated heights of every seed
     * @param names   the numbers that the first one reads
     * @param numbers the numbers that the second one reads
     * @param sieves  sort out most seeds before that, from the roughest to the finest. There can be fewer of them, or none.
     */
    public record Shaders(int octaves, int words, String shuffle, String look, int[] names, int[] numbers, List<Sieve> sieves) {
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
     * The same for a rougher look at fewer places.
     *
     * @param layout   the columns and rows of its lattice, the block where it starts, and how far its cells are apart
     * @param pictures what most of the formulas became
     */
    public record Sieve(int octaves, int words, String shuffle, String sift, int[] names, int[] numbers, int[] layout, List<Picture> pictures) {
        /** The memory for one seed. */
        public long seedBytes() {
            return (long) this.words * Integer.BYTES;
        }
    }

    /** A table that a graphics card reads as a picture, with four numbers for every point. */
    public record Picture(Kind kind, int width, int height, int depth, float[] numbers) {
        /** Every row is a table of its own, every layer is one, or all of it is a single one. */
        public enum Kind {
            LINES, LAYERS, SOLID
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
        /** How many numbers say where a sieve looks. */
        private static final int LAYOUT = 5;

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
                List<Sieve> sieves = new ArrayList<>();

                for (int at = 6; at < parts.length && !parts[at].equals("none"); at += 6) {
                    int number = sieves.size();
                    int[] words = Native.sieveWords(this.pointer, number);
                    List<Picture> pictures = new ArrayList<>();

                    for (int i = LAYOUT; i < words.length; i += 4) {
                        pictures.add(new Picture(Picture.Kind.values()[words[i]], words[i + 1], words[i + 2], words[i + 3], Native.picture(this.pointer, number, pictures.size())));
                    }

                    sieves.add(new Sieve(Integer.parseInt(parts[at]), Integer.parseInt(parts[at + 1]), parts[at + 2], parts[at + 3], numbers(parts[at + 4]), numbers(parts[at + 5]),
                            Arrays.copyOf(words, LAYOUT), List.copyOf(pictures)));
                }

                return new Shaders(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), parts[2], parts[3], numbers(parts[4]), numbers(parts[5]), List.copyOf(sieves));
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
