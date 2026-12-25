package io.github.clonnix.terrasketch.client.graphics;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.Settings;
import io.github.clonnix.terrasketch.core.fast.FastGenerator;
import io.github.clonnix.terrasketch.core.fast.FastGenerator.Picture;
import io.github.clonnix.terrasketch.core.fast.FastGenerator.Shaders;
import io.github.clonnix.terrasketch.core.fast.FastGenerator.Sieve;
import io.github.clonnix.terrasketch.core.sketch.BatchSize;
import io.github.clonnix.terrasketch.core.sketch.RoughLayout;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import io.github.clonnix.terrasketch.core.sketch.SieveShare;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL43C;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/** Lets the graphics card take the first look at thousands of seeds at once. */
final class GraphicsScout implements SeedSearch.BulkScout {
    /** The connection can only belong to one thread at a time. */
    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final long MOST_MEMORY = 192L << 20;
    /** Nearly nothing gets as far as the real look. */
    private static final long LOOK_MEMORY = 192L << 20;
    private static final int MOST_RESULTS = 4096;
    private static final int THREADS = 32;
    /**
     * How many batches are with the card at the same time. The game only leaves some room between the pictures that it draws,
     * and the card has nothing to do for the rest of that when it runs out of batches. So there have to be enough for so many
     * seconds of its time.
     */
    private static final int FEWEST_AHEAD = 3;
    private static final int MOST_AHEAD = 24;
    private static final double TIME_AHEAD = 0.035;
    /** Before the first step, after the first sieve, and after both programs of the other two and of the look. */
    private static final int MARKS = 8;
    private static final String[] KINDS = {"strict", "lenient", "whole", "direct"};
    /** What older batches are still worth after a new one. */
    private static final double MEMORY = 0.9;
    private static final int FIRST_SEEDS = 256;
    /** The numbers in front of the list of seeds that got through the sieve: how many there are, and what comes after them. */
    private static final int CHOSEN_HEAD = 8;
    private static final int CHOSEN_BYTES = (CHOSEN_HEAD + SieveShare.GROUPS) * Integer.BYTES;
    /** The same for the finer sieves. The first of those also counts the scores of both. */
    private static final int LEFT_HEAD = 8;
    private static final int BOTH_COUNTS = SieveShare.BOTH * SieveShare.BOTH;
    private static final int LEFT_BYTES = (LEFT_HEAD + BOTH_COUNTS) * Integer.BYTES;
    /** Which seed it is, and one bit for each place of the drawing. */
    private static final int LEFT_NUMBERS = 9;
    /** The drawing is only tried where the finer sieve gave it nearly the best score of that seed. More than one means everywhere. */
    private static final float NEARLY_BEST = 0.07F;
    private static final float EVERYWHERE = 2.0F;
    /** What is left after the first sieve is numbered with 16 bits. */
    private static final int MOST_SEEDS = 60_000;
    /**
     * The first sieve leaves so little that the other steps would hardly have anything to do at once, and a card is slow then.
     * So it can go through this many times as many seeds as fit in its memory before the next step starts.
     */
    private static final int MOST_ROUNDS = 8;
    /** The longest time for the seeds of a batch, in seconds. With sieves it has many short steps, and the game can draw between those. */
    private static final double LONGEST = 0.016;
    /** About how many finds every thread of the processor can compare in a second. */
    private static final double COMPARED_PER_THREAD = 500.0;
    private static final double LONGEST_SIEVES = 0.04;
    /** The last sieve gives nearly the same scores as the look, so whatever is this much too bad there does not get one. */
    private static final double NEARLY_SAME = 0.04;
    private static final float FULL_SIEVE_SCORE = 65535.0F;
    private static final long TELL_AFTER = 20_000_000_000L;
    private static final int FEWEST_SEEDS = 64;
    private static final float FULL_SCORE = 1048575.0F;
    /** How much of the memory for looking a batch should fill. */
    private static final double USUAL_LOOKS = 0.8;
    /** How many seeds are compared with what the processor says, and how many of them may be different. */
    private static final int COMPARED = 64;
    private static final int LARGEST_DIFFERENCE = 3;
    /** The card rounds more, so a height can be one block off. A driver that calculates something wrong is a lot further off. */
    private static final double CLOSE_SCORE = 0.1;
    /** How many steps of a batch have their time measured. */
    private static final int CLOCKS = 3;
    /** One in this many batches goes the way that was slower before, and fewer when it was a lot slower. */
    private static final int TRY_EVERY = 24;

    private final Shaders shaders;
    /** Where the grid starts, its columns and rows, and how many blocks are between them. */
    private final int[] grid;
    private final int step;
    private int probes;
    private int mostSeeds;
    /** How many seeds fit in the memory for the real look. */
    private int mostLooks;
    private Program shuffle;
    private Program look;
    /** From the roughest to the finest. Every one only gets what the one before it left. */
    private final List<Stage> stages = new ArrayList<>();
    /** The octaves of all seeds, and the drawing. */
    private final int[] buffers = new int[2];
    /** What the two programs read. */
    private final int[] numberBuffers = new int[2];
    private SieveShare share;
    /** For every batch: the sieve, the finer one, and everything after that. */
    private final int[] clocks = new int[MOST_AHEAD * CLOCKS];
    private final long[] times = new long[CLOCKS];
    private final int[] resultBuffers = new int[MOST_AHEAD];
    private final ArrayDeque<Batch> waiting = new ArrayDeque<>();
    private BatchSize size;
    private int nextSlot;
    /** How long the card itself is busy with a batch, in seconds. */
    private double busy = TIME_AHEAD;
    private double readTime;
    /** When every step of a batch was done, and what that adds up to for each kind of batch. */
    private final int[] marks = new int[MOST_AHEAD * MARKS];
    private int marked;
    private final double[][] steps = new double[KINDS.length][MARKS - 1];
    /** For each kind: batches, seeds, those that every sieve left, and finds. */
    private final long[][] amounts = new long[KINDS.length][6];
    /** The scores that all of them needed together. */
    private final double[] neededScores = new double[KINDS.length];
    private long turns;
    /** What a seed costs after the second sieve, without and with the last one, in seconds. */
    private final double[] restCosts = new double[2];
    private int untilTry = 2;
    private int lastSeeds;
    private long lastRead;
    private long allSeeds;
    private long opened;
    private boolean told;

    /** Has to be used and closed by the thread that opens it. */
    GraphicsScout(FastGenerator generator, RoughLayout layout) {
        FastGenerator.Scout scout = generator.openScout(layout);
        this.shaders = scout.shaders();
        this.grid = layout.grid();
        this.step = this.grid[4];
        LOCK.lock();

        try {
            Settings.setSearching(true);
            GraphicsCard.makeCurrent();
            GL.createCapabilities();
            String name = GL43C.glGetString(GL43C.GL_RENDERER);

            if (!GraphicsCard.ALLOW_SLOW && isSlow(name)) {
                throw new GraphicsCard.SlowCardException(name);
            }

            long start = System.nanoTime();
            this.shuffle = compile(this.shaders.shuffle());
            this.look = compile(this.shaders.look());
            int[] words = scout.words();
            this.probes = words.length * Integer.BYTES / Shaders.PROBE_BYTES;
            long largest = GL43C.glGetInteger(GL43C.GL_MAX_SHADER_STORAGE_BLOCK_SIZE) & 0xFFFFFFFFL;
            this.mostLooks = (int) Math.min(MOST_SEEDS, Math.min(LOOK_MEMORY, largest) / this.shaders.seedBytes());

            for (Sieve sieve : this.shaders.sieves()) {
                this.stages.add(new Stage(sieve, this.stages.size(), (int) Math.min(MOST_SEEDS, Math.min(MOST_MEMORY, largest) / sieve.seedBytes())));
            }

            this.mostSeeds = this.stages.isEmpty() ? this.mostLooks : this.stages.getFirst().mostSeeds;
            this.size = new BatchSize(FIRST_SEEDS, FEWEST_SEEDS, this.stages.isEmpty() ? this.mostSeeds : this.mostSeeds * MOST_ROUNDS, this.stages.isEmpty() ? LONGEST : LONGEST_SIEVES);
            GL43C.glGenBuffers(this.buffers);
            GL43C.glGenBuffers(this.numberBuffers);
            GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numberBuffers[0]);
            GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, this.shaders.names(), GL43C.GL_STATIC_DRAW);
            GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numberBuffers[1]);
            GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, this.shaders.numbers(), GL43C.GL_STATIC_DRAW);
            GL43C.glGenQueries(this.clocks);
            GL43C.glGenQueries(this.marks);

            if (!this.stages.isEmpty()) {
                this.share = new SieveShare(this.stages.size() > 1, Runtime.getRuntime().availableProcessors() * COMPARED_PER_THREAD);
            }

            GL43C.glGenBuffers(this.resultBuffers);
            this.fill(this.buffers[0], this.mostLooks * this.shaders.seedBytes());
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 2, this.buffers[1]);
            GL43C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, words, GL43C.GL_STATIC_DRAW);

            for (int i = 0; i < MOST_AHEAD; i++) {
                this.fill(this.resultBuffers[i], 16L + MOST_RESULTS * 16L);
            }

            this.compare(scout);
            Arrays.stream(this.steps).forEach(list -> Arrays.fill(list, 0.0));
            Arrays.stream(this.amounts).forEach(list -> Arrays.fill(list, 0L));
            Arrays.fill(this.neededScores, 0.0);
            Arrays.fill(this.times, 0L);
            this.opened = System.nanoTime();
            TerraSketch.LOGGER.info("{} helps with searching, ready after {} ms", name, (System.nanoTime() - start) / 1_000_000L);
        } catch (RuntimeException | Error error) {
            this.close();
            throw error;
        }
    }

    /** The two programs of a sieve with everything that belongs to them. */
    private final class Stage {
        private final Sieve sieve;
        private final int number;
        /** How many seeds fit in its memory. */
        private final int mostSeeds;
        private final Program shuffle;
        private final Program sift;
        private final int tables;
        private final int[] numbers = new int[2];
        private final int[] pictures;
        /** Which seeds of a batch got through. */
        private final int[] lists = new int[MOST_AHEAD];

        Stage(Sieve sieve, int number, int mostSeeds) {
            this.sieve = sieve;
            this.number = number;
            this.mostSeeds = mostSeeds;
            this.shuffle = compile(sieve.shuffle());
            this.sift = compile(sieve.sift());
            this.tables = GL43C.glGenBuffers();
            GraphicsScout.this.fill(this.tables, mostSeeds * sieve.seedBytes());
            GL43C.glGenBuffers(this.numbers);
            GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numbers[0]);
            GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, sieve.names(), GL43C.GL_STATIC_DRAW);
            GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numbers[1]);
            GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, sieve.numbers(), GL43C.GL_STATIC_DRAW);
            this.pictures = sieve.pictures().stream().mapToInt(GraphicsScout::load).toArray();
            GL43C.glGenBuffers(this.lists);

            for (int list : this.lists) {
                GraphicsScout.this.fill(list, number == 0 ? CHOSEN_BYTES + (long) MOST_SEEDS * Integer.BYTES : LEFT_BYTES + (long) mostSeeds * LEFT_NUMBERS * Integer.BYTES);
            }
        }

        /** Where the programs know its list. */
        private int place() {
            return this.number == 0 ? 5 : 6 + this.number;
        }

        /**
         * Leaves a list of the seeds that are worth more work.
         *
         * @param round       how many seeds the first one looks at before it uses the same memory again
         * @param before      who made the list of what this one looks at, or null when it looks at all of them
         * @param needed      the lowest score that is good enough
         * @param nextOctaves how many octaves the next step shuffles, and how many seeds it has memory for
         */
        void run(int slot, long random, int count, int round, Stage before, int needed, int nextOctaves, int nextSeeds, float margin, boolean learns) {
            int[] head = new int[this.number == 0 ? CHOSEN_HEAD + SieveShare.GROUPS : LEFT_HEAD + (learns ? BOTH_COUNTS : 0)];
            // Nothing got through yet, so there are no groups of threads for the next programs.
            int shuffles = this.number == 0 ? 1 : 4;
            int looks = this.number == 0 ? 4 : 1;
            head[shuffles] = nextOctaves;
            head[shuffles + 2] = head[looks + 1] = head[looks + 2] = 1;
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, this.place(), this.lists[slot]);
            GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, head);
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 1, this.tables);

            if (before != null) {
                this.round(slot, random, count, 0, before, needed, nextSeeds, margin, learns);
                return;
            }

            for (int begin = 0; begin < count; begin += round) {
                this.round(slot, FastGenerator.skip(random, begin), Math.min(round, count - begin), begin, null, needed, nextSeeds, margin, learns);
                // Otherwise a driver might keep all of them until the end.
                GL43C.glFlush();
            }

            GraphicsScout.this.mark(slot);
        }

        /** @param begin how many seeds of this batch the rounds before this one had */
        private void round(int slot, long random, int count, int begin, Stage before, int needed, int nextSeeds, float margin, boolean learns) {
            this.shuffle.use(random);
            GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numbers[0]);
            this.describe(count);

            if (before == null) {
                GL43C.glDispatchCompute(this.sieve.octaves(), Math.ceilDiv(count, THREADS), 1);
            } else {
                before.dispatchShuffle(slot);
            }

            GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);

            if (before != null) {
                GraphicsScout.this.mark(slot);
            }

            this.sift.use(random);
            GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numbers[1]);

            for (int i = 0; i < this.pictures.length; i++) {
                GL43C.glActiveTexture(GL43C.GL_TEXTURE0 + i);
                GL43C.glBindTexture(target(this.sieve.pictures().get(i)), this.pictures[i]);
            }

            this.describe(count);
            GL43C.glUniform1ui(2, needed);
            GL43C.glUniform1ui(6, nextSeeds);

            if (this.number == 0) {
                GL43C.glUniform1ui(8, begin);
            } else if (this.number == 1) {
                GL43C.glUniform1f(8, margin);
                GL43C.glUniform1i(9, learns ? 1 : 0);
            }

            if (before == null) {
                GL43C.glDispatchCompute(count, 1, 1);
            } else {
                before.dispatchLook(slot);
            }

            GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL43C.GL_COMMAND_BARRIER_BIT);

            if (before != null) {
                GraphicsScout.this.mark(slot);
            }
        }

        /** Tells the current program which seeds there are, and where they are looked at. */
        private void describe(int count) {
            int[] layout = this.sieve.layout();
            GL43C.glUniform1ui(0, count);
            GL43C.glUniform2i(4, layout[2], layout[3]);

            if (this.number > 0) {
                GL43C.glUniform1ui(10, GraphicsScout.this.stages.get(1).mostSeeds);
            }

            if (this.number > 1) {
                GL43C.glUniform1ui(11, this.mostSeeds);
            }
        }

        void dispatchShuffle(int slot) {
            GL43C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, this.lists[slot]);
            GL43C.glDispatchComputeIndirect(this.number == 0 ? Integer.BYTES : 4L * Integer.BYTES);
        }

        void dispatchLook(int slot) {
            GL43C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, this.lists[slot]);
            GL43C.glDispatchComputeIndirect(this.number == 0 ? 4L * Integer.BYTES : Integer.BYTES);
        }

        int[] read(int slot, int size) {
            int[] numbers = new int[size];
            GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, this.lists[slot]);
            GL43C.glGetBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, numbers);
            return numbers;
        }

        void close() {
            delete(this.shuffle);
            delete(this.sift);
            GL43C.glDeleteBuffers(this.tables);
            GL43C.glDeleteBuffers(this.numbers);
            GL43C.glDeleteBuffers(this.lists);
            GL43C.glDeleteTextures(this.pictures);
        }
    }

    private static int target(Picture picture) {
        return switch (picture.kind()) {
            case LINES -> GL43C.GL_TEXTURE_2D;
            case LAYERS -> GL43C.GL_TEXTURE_2D_ARRAY;
            case SOLID -> GL43C.GL_TEXTURE_3D;
        };
    }

    private static int load(Picture picture) {
        int texture = GL43C.glGenTextures();
        int target = target(picture);
        GL43C.glBindTexture(target, texture);

        if (picture.kind() == Picture.Kind.LINES) {
            GL43C.glTexImage2D(target, 0, GL43C.GL_RGBA16F, picture.width(), picture.height(), 0, GL43C.GL_RGBA, GL43C.GL_FLOAT, picture.numbers());
        } else {
            GL43C.glTexImage3D(target, 0, GL43C.GL_RGBA16F, picture.width(), picture.height(), picture.depth(), 0, GL43C.GL_RGBA, GL43C.GL_FLOAT, picture.numbers());
        }

        GL43C.glTexParameteri(target, GL43C.GL_TEXTURE_MIN_FILTER, GL43C.GL_LINEAR);
        GL43C.glTexParameteri(target, GL43C.GL_TEXTURE_MAG_FILTER, GL43C.GL_LINEAR);
        GL43C.glTexParameteri(target, GL43C.GL_TEXTURE_WRAP_S, GL43C.GL_CLAMP_TO_EDGE);
        GL43C.glTexParameteri(target, GL43C.GL_TEXTURE_WRAP_T, GL43C.GL_CLAMP_TO_EDGE);
        GL43C.glTexParameteri(target, GL43C.GL_TEXTURE_WRAP_R, GL43C.GL_CLAMP_TO_EDGE);
        return texture;
    }

    private void fill(int buffer, int[] numbers) {
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer);
        GL43C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, numbers, GL43C.GL_STATIC_DRAW);
    }

    private static boolean isSlow(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.contains("llvmpipe") || lower.contains("softpipe") || lower.contains("swiftshader") || lower.contains("gdi generic") || lower.contains("basic render");
    }

    private void fill(int buffer, long size) {
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer);
        GL43C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, size, GL43C.GL_DYNAMIC_DRAW);
    }

    /** @param firstSeed where it wants to know which seeds a batch has, or -1 when it does not */
    private record Program(int id, int firstSeed) {
        void use(long random) {
            GL43C.glUseProgram(this.id);
            GL43C.glUniform2ui(this.firstSeed, (int) random, (int) (random >>> 32));
        }
    }

    private static Program compile(String code) {
        int shader = GL43C.glCreateShader(GL43C.GL_COMPUTE_SHADER);
        GL43C.glShaderSource(shader, code);
        GL43C.glCompileShader(shader);

        if (GL43C.glGetShaderi(shader, GL43C.GL_COMPILE_STATUS) == GL43C.GL_FALSE) {
            String problem = GL43C.glGetShaderInfoLog(shader);
            GL43C.glDeleteShader(shader);
            throw new UnsupportedOperationException(problem);
        }

        int program = GL43C.glCreateProgram();
        GL43C.glAttachShader(program, shader);
        GL43C.glLinkProgram(program);
        GL43C.glDeleteShader(shader);

        if (GL43C.glGetProgrami(program, GL43C.GL_LINK_STATUS) == GL43C.GL_FALSE) {
            String problem = GL43C.glGetProgramInfoLog(program);
            GL43C.glDeleteProgram(program);
            throw new UnsupportedOperationException(problem);
        }

        return new Program(program, GL43C.glGetUniformLocation(program, "first_seed"));
    }

    /** It can be missing when something went wrong before it was there. */
    private static void delete(Program program) {
        if (program != null) {
            GL43C.glDeleteProgram(program.id);
        }
    }

    /** Drivers have bugs, so it first has to show that it gets the same scores as the processor. */
    private void compare(FastGenerator.Scout scout) {
        this.submit(20_000L, -1.0, true, Math.min(COMPARED, this.mostLooks), COMPARED, Way.ALL, true, EVERYWHERE);
        List<SeedSearch.Match> found = this.read(this.waiting.removeFirst());
        long different = found.stream().filter(match -> Math.abs(scout.score(match) - match.score()) > CLOSE_SCORE).count();

        if (found.size() != COMPARED || different > LARGEST_DIFFERENCE) {
            throw new UnsupportedOperationException(different + " of " + found.size() + " scores are different");
        }

        if (this.share != null) {
            for (boolean last : new boolean[]{true, false}) {
                this.submit(20_000L, -1.0, true, Math.min(COMPARED, this.mostLooks), COMPARED / 2, Way.WHOLE_SIEVE, last, EVERYWHERE);

                // Looking at them in another order and in two rounds must not change anything.
                Map<Long, Double> others = this.read(this.waiting.removeFirst()).stream().collect(Collectors.toMap(SeedSearch.Match::seed, SeedSearch.Match::score, Math::max));
                // A card can round a bit differently every time. Only a score that is really different is a problem.
                List<SeedSearch.Match> missing = found.stream().filter(match -> Math.abs(others.getOrDefault(match.seed(), -1.0) - match.score()) > CLOSE_SCORE).toList();
                double largest = found.stream().mapToDouble(match -> Math.abs(others.getOrDefault(match.seed(), -1.0) - match.score())).max().orElse(0.0);

                if (largest > 0.0) {
                    TerraSketch.LOGGER.info("Scores change by up to {} when seeds go through the sieves, {} of {} are really different", String.format(Locale.ROOT, "%.6f", largest), missing.size(), found.size());
                }

                if (missing.size() > LARGEST_DIFFERENCE) {
                    TerraSketch.LOGGER.warn("The graphics card has problems with sorting out seeds, so it looks at all of them");
                    this.share = null;
                    break;
                }
            }
        }
    }

    /** Gives the card something new to do before it reads the oldest results, so it never has to wait for this. */
    @Override
    public List<SeedSearch.Match> look(long random, double needed, boolean lenient) {
        Way way = this.share == null ? Way.ALL : lenient ? Way.SIEVE : this.share.isNextWhole() ? Way.WHOLE_SIEVE : this.share.isNextDirect() ? Way.DIRECT : Way.SIEVE;
        boolean last = this.usesLastSieve(way);
        int most = this.mostLooks;

        if (way == Way.DIRECT) {
            most = (int) Math.min(this.mostSeeds * (double) MOST_ROUNDS, this.mostLooks * USUAL_LOOKS / this.share.directShare());
        } else if (way == Way.SIEVE) {
            // Those that get through the sieves need a lot more memory, and there can be a few more of them than usual.
            most = this.mostSeeds * MOST_ROUNDS;

            for (int i = 0; i < this.stages.size(); i++) {
                int next = i + 1 < this.stages.size() && (i < 1 || last) ? this.stages.get(i + 1).mostSeeds : this.mostLooks;
                double share = i == 0 ? this.share.share() : this.share.fineShare();

                // Nobody knows how many get through the last one, but it is hardly any.
                if (i < 2) {
                    most = (int) Math.min(most, next * USUAL_LOOKS / share);
                }
            }
        } else if (way == Way.WHOLE_SIEVE) {
            most = Math.min(this.mostLooks, this.stages.stream().limit(last ? 3 : 2).mapToInt(stage -> stage.mostSeeds).min().orElse(most));
        }

        this.submit(random, needed, lenient, Math.min(this.size.next(), most), this.mostSeeds, way, last, NEARLY_BEST);

        if (this.waiting.size() < this.ahead()) {
            this.lastSeeds = 0;
            return List.of();
        }

        Batch batch = this.waiting.removeFirst();
        List<SeedSearch.Match> found = this.read(batch);
        long now = System.nanoTime();
        double seconds = (now - Math.max(this.lastRead, batch.start)) / 1.0e9;
        this.lastRead = now;
        this.lastSeeds = batch.count;
        this.allSeeds += batch.count;
        this.turns++;

        if (batch.way == Way.ALL || batch.way == (this.share != null && this.share.isDirect() ? Way.DIRECT : Way.SIEVE)) {
            // The others take longer, and say nothing about the usual ones.
            this.size.add(batch.count, seconds);
        }

        this.rest(seconds);

        if (!this.told && now - this.opened > TELL_AFTER) {
            // Also when the game is closed without stopping the search first.
            this.told = true;
            this.tellSpeed();
        }

        return found;
    }

    private void mark(int slot) {
        if (this.stages.size() == 3) {
            GL43C.glQueryCounter(this.marks[slot * MARKS + this.marked++], GL43C.GL_TIMESTAMP);
        }
    }

    private void addSteps(Batch batch, int finds) {
        if (this.stages.size() != 3 || batch.way == Way.ALL) {
            return;
        }

        int kind = batch.way == Way.WHOLE_SIEVE ? 2 : batch.way == Way.DIRECT ? 3 : batch.lenient ? 1 : 0;
        long before = GL43C.glGetQueryObjectui64(this.marks[batch.slot * MARKS], GL43C.GL_QUERY_RESULT);

        for (int i = 0; i < MARKS - 1; i++) {
            long now = GL43C.glGetQueryObjectui64(this.marks[batch.slot * MARKS + i + 1], GL43C.GL_QUERY_RESULT);
            this.steps[kind][i] += (now - before) / 1.0e6;
            before = now;
        }

        this.amounts[kind][0]++;
        this.amounts[kind][1] += batch.count;

        for (int i = 0; i < 3; i++) {
            this.amounts[kind][i + 2] += this.stages.get(batch.way == Way.DIRECT ? 0 : batch.last ? i : Math.min(i, 1)).read(batch.slot, 1)[0];
        }

        this.amounts[kind][5] += finds;
        this.neededScores[kind] += batch.needed;
    }

    private int ahead() {
        return Math.clamp((int) Math.ceil(TIME_AHEAD / Math.max(this.busy, 1.0e-6)), FEWEST_AHEAD, MOST_AHEAD);
    }

    /** Leaves as much of the card to others as the player wants. */
    private void rest(double seconds) {
        int part = Math.max(1, Settings.graphics());

        if (part < 100) {
            // Otherwise the card would go on with what is already waiting.
            GL43C.glFinish();

            try {
                Thread.sleep((long) Math.min(1000.0, seconds * 1000.0 * (100 - part) / part));
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }

            this.lastRead = System.nanoTime();
        }
    }

    /**
     * Whether the last sieve is worth its time. It can sort out a lot of what the real look would have to do, but when nearly
     * everything gets through it is faster to look right away. The other way gets a try once in a while.
     */
    private boolean usesLastSieve(Way way) {
        if (this.stages.size() < 3 || way == Way.ALL) {
            return true;
        }

        boolean isBetter = this.restCosts[1] > 0.0 && this.restCosts[1] < this.restCosts[0];

        if (way == Way.WHOLE_SIEVE || --this.untilTry > 0) {
            return isBetter;
        }

        // A way that is a lot slower hardly ever gets better, and trying it takes just as much longer.
        double slower = this.restCosts[isBetter ? 0 : 1] / Math.max(1.0e-12, this.restCosts[isBetter ? 1 : 0]);
        this.untilTry = (int) (TRY_EVERY * Math.clamp(slower, 1.0, 20.0));
        return !isBetter;
    }

    /** What happens with the seeds of a batch. */
    private enum Way {
        /** Looks at every seed. */
        ALL,
        /** Only looks at seeds that get through the sieves. */
        SIEVE,
        /** Looks at every seed that gets through the first sieve. */
        DIRECT,
        /** Lets all seeds through the sieves, to learn what they do with the good ones. */
        WHOLE_SIEVE
    }

    private void submit(long random, double needed, boolean lenient, int count, int round, Way way, boolean last, float margin) {
        int most = Integer.MAX_VALUE;
        int slot = this.nextSlot;
        this.nextSlot = (slot + 1) % MOST_AHEAD;
        long start = System.nanoTime();
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 3, this.resultBuffers[slot]);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, new int[4]);

        List<Stage> stages = way == Way.ALL ? List.of() : last && way != Way.DIRECT ? this.stages : this.stages.subList(0, Math.min(way == Way.DIRECT ? 1 : 2, this.stages.size()));
        Stage before = null;
        this.marked = 0;
        this.mark(slot);

        for (int i = 0; i < Math.max(2, stages.size()); i++) {
            if (i < 2) {
                // Everything after the second sieve belongs together.
                GL43C.glBeginQuery(GL43C.GL_TIME_ELAPSED, this.clocks[slot * CLOCKS + i]);
            }

            if (i < stages.size()) {
                Stage next = i + 1 < stages.size() ? stages.get(i + 1) : null;
                int nextOctaves = next == null ? this.shaders.octaves() : next.sieve.octaves();
                int nextSeeds = next == null ? Math.min(this.mostLooks, stages.get(i).mostSeeds) : next.mostSeeds;

                if (i == 0 && way == Way.SIEVE) {
                    nextSeeds = most = Math.min(nextSeeds, this.share.most(count));
                } else if (i == 0 && way == Way.DIRECT) {
                    nextSeeds = most = Math.min(nextSeeds, this.share.mostDirect(count));
                }

                int least = i == 2 ? (int) Math.clamp((needed - NEARLY_SAME) * FULL_SIEVE_SCORE, 0.0, FULL_SIEVE_SCORE)
                        : way == Way.DIRECT ? this.share.neededDirect() : way != Way.SIEVE ? 0 : i == 0 ? this.share.needed() : this.share.neededFine();
                stages.get(i).run(slot, random, count, round, before, least, nextOctaves, nextSeeds, margin, way == Way.WHOLE_SIEVE);
                before = stages.get(i);
            }

            if (i < 2) {
                GL43C.glEndQuery(GL43C.GL_TIME_ELAPSED);
            }

            if (i == 1) {
                GL43C.glBeginQuery(GL43C.GL_TIME_ELAPSED, this.clocks[slot * CLOCKS + 2]);
            }
        }

        while (this.stages.size() == 3 && this.marked < MARKS - 2) {
            // Steps that are left out take no time.
            this.mark(slot);
        }

        boolean isClose = stages.size() > 1;

        if (isClose) {
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 7, before.lists[slot]);
        }

        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 1, this.buffers[0]);
        this.shuffle.use(random);
        GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numberBuffers[0]);
        this.describe(count, stages);

        if (before == null) {
            GL43C.glDispatchCompute(this.shaders.octaves(), Math.ceilDiv(count, THREADS), 1);
        } else {
            before.dispatchShuffle(slot);
        }

        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
        this.mark(slot);
        GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numberBuffers[1]);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 2, this.buffers[1]);
        this.look.use(random);
        this.describe(count, stages);
        GL43C.glUniform1i(1, this.probes);
        GL43C.glUniform1i(2, this.step);
        GL43C.glUniform1f(3, (float) needed);
        GL43C.glUniform1i(4, lenient ? 1 : 0);
        GL43C.glUniform1ui(5, MOST_RESULTS);
        GL43C.glUniform2i(6, this.grid[0], this.grid[1]);
        GL43C.glUniform1i(7, this.grid[2]);

        if (before == null) {
            GL43C.glDispatchCompute(count, 1, 1);
        } else {
            before.dispatchLook(slot);
        }

        this.mark(slot);
        GL43C.glEndQuery(GL43C.GL_TIME_ELAPSED);
        // The next batch uses the same memory for its tables.
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL43C.GL_BUFFER_UPDATE_BARRIER_BIT);
        GL43C.glFlush();
        this.waiting.addLast(new Batch(random, count, most, slot, needed, lenient, way, last, start));
    }

    /** Tells the current program which seeds are left for the real look. */
    private void describe(int count, List<Stage> stages) {
        GL43C.glUniform1ui(0, count);
        GL43C.glUniform1ui(10, stages.isEmpty() ? 0 : stages.size() > 1 ? stages.get(1).mostSeeds : this.mostLooks);
        GL43C.glUniform1ui(11, stages.size() > 1 ? Math.min(this.mostLooks, stages.getLast().mostSeeds) : 0);
    }

    /** How long the card took for a step of a batch, in seconds. Waits until it is done. */
    private double time(int slot, int step) {
        long time = GL43C.glGetQueryObjectui64(this.clocks[slot * CLOCKS + step], GL43C.GL_QUERY_RESULT);
        this.times[step] += time;
        this.readTime += time / 1.0e9;
        return time / 1.0e9;
    }

    private List<SeedSearch.Match> read(Batch batch) {
        this.readTime = 0.0;
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, this.resultBuffers[batch.slot]);
        // Waits until the card is done.
        int[] head = new int[4];
        GL43C.glGetBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, head);
        double checking = this.time(batch.slot, 1);
        double looking = this.time(batch.slot, 2);
        int problem = GL43C.glGetError();

        if (problem != GL43C.GL_NO_ERROR) {
            throw new UnsupportedOperationException("the graphics card reports error " + problem);
        }

        int[] results = new int[Math.min(head[0], MOST_RESULTS) * 4];
        List<SeedSearch.Match> found = new ArrayList<>(results.length / 4);

        if (results.length > 0) {
            GL43C.glGetBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 16L, results);
        }

        for (int i = 0; i < results.length; i += 4) {
            int move = results[i + 1];
            found.add(new SeedSearch.Match(FastGenerator.seedAt(batch.random, results[i]), (move % Shaders.ACROSS * 2 - Shaders.RANGE) * this.step,
                    (move / Shaders.ACROSS * 2 - Shaders.RANGE) * this.step, results[i + 2] / FULL_SCORE, !batch.lenient));
        }

        if (batch.way != Way.ALL) {
            this.learn(batch, results, checking, looking);
        }

        this.addSteps(batch, head[0]);
        this.busy = this.busy * MEMORY + this.readTime * (1.0 - MEMORY);
        return found;
    }

    /** Tells the sieves how well they did. */
    private void learn(Batch batch, int[] results, double checking, double looking) {
        if (batch.way == Way.DIRECT) {
            int[] chosen = this.stages.getFirst().read(batch.slot, CHOSEN_HEAD + SieveShare.GROUPS);
            double sifting = this.time(batch.slot, 0);
            this.share.addTime(sifting + checking + looking, false);
            this.share.addDirect(Arrays.copyOfRange(chosen, CHOSEN_HEAD, chosen.length), sifting, Math.min(Math.min(chosen[0], batch.most), this.mostLooks), checking + looking);
            return;
        }

        boolean isWhole = batch.way == Way.WHOLE_SIEVE;
        boolean hasFine = this.stages.size() > 1;
        int[] chosen = this.stages.getFirst().read(batch.slot, CHOSEN_HEAD + SieveShare.GROUPS);
        int checked = Math.min(Math.min(chosen[0], batch.most), hasFine ? this.stages.get(1).mostSeeds : this.mostLooks);
        int[] left = hasFine ? this.stages.get(1).read(batch.slot, LEFT_HEAD + (isWhole ? BOTH_COUNTS : 0)) : new int[]{checked};
        int mostLeft = this.stages.size() > 2 && batch.last ? this.stages.get(2).mostSeeds : this.mostLooks;

        if (isWhole && !batch.lenient) {
            this.share.addWhole(batch.count, Arrays.copyOfRange(left, Math.min(left.length, LEFT_HEAD), left.length));

            for (int i = 0; i < results.length; i += 4) {
                this.share.addFind(results[i + 2] / FULL_SCORE, results[i + 3] >>> 16, results[i + 3] & 0xFFFF);
            }
        }

        double sifting = this.time(batch.slot, 0);

        if (!batch.lenient) {
            this.share.addTime(sifting + checking + looking, isWhole);
        }

        if (batch.way == Way.SIEVE && !batch.lenient && left[0] > 0) {
            int which = batch.last ? 1 : 0;
            double cost = looking / Math.min(left[0], mostLeft);
            this.restCosts[which] = this.restCosts[which] == 0.0 ? cost : this.restCosts[which] * MEMORY + cost * (1.0 - MEMORY);
        }

        // Most seeds of a whole batch are bad ones, and looking at those is a lot faster.
        boolean isUsual = !isWhole || !hasFine;
        this.share.add(Arrays.copyOfRange(chosen, CHOSEN_HEAD, chosen.length), sifting, checked, hasFine ? checking : 0.0,
                isUsual ? Math.min(left[0], mostLeft) : 0, isUsual ? looking + (hasFine ? 0.0 : checking) : 0.0);
    }

    /**
     * Seeds that the card was given, and has not told about yet.
     *
     * @param most how many of them could go on after the first sieve
     * @param last whether they went through the last sieve
     */
    private record Batch(long random, int count, int most, int slot, double needed, boolean lenient, Way way, boolean last, long start) {
    }

    @Override
    public int lastSeeds() {
        return this.lastSeeds;
    }

    private String perSeed(int step) {
        return String.format(Locale.ROOT, "%.2f", this.times[step] / 1.0e3 / this.allSeeds);
    }

    private void tellSpeed() {
        if (this.allSeeds > 0L) {
            TerraSketch.LOGGER.info("The graphics card looked at {} seeds, {} per second, in {} batches, about {} at once and {} of those waiting. It was busy for {}% of the time. A seed takes {} microseconds and a turn {} more. "
                            + "The card itself says {} for the sieve, {} for the finer one, and {} for everything after that. {}",
                    this.allSeeds, (long) (this.allSeeds * 1.0e9 / (System.nanoTime() - this.opened)), this.turns, this.size.usual(), this.ahead(),
                    (long) (Arrays.stream(this.times).sum() * 100.0 / (System.nanoTime() - this.opened)),
                    String.format(Locale.ROOT, "%.2f", this.size.perSeed() * 1.0e6), (long) (this.size.perTurn() * 1.0e6),
                    this.perSeed(0), this.perSeed(1), this.perSeed(2), this.share == null ? "There is no sieve"
                            : (this.share.isDirect() ? String.format(Locale.ROOT, "The sieve lets %.1f%% through and there is no finer one, with ", this.share.directShare() * 100.0)
                            : String.format(Locale.ROOT, "The sieve lets %.1f%% through and the finer one %.1f%%, with ", this.share.share() * 100.0, this.share.fineShare() * 100.0))
                            + (this.share.isKnown() ? String.format(Locale.ROOT, "about %.0f%%", this.share.kept() * 100.0) : "an unknown part") + " of the good seeds" + (this.share.isEasy() ? ", which is enough because so many are perfect" : "")
                            + (this.stages.size() < 3 ? "" : String.format(Locale.ROOT, ". What is left costs %.1f microseconds without the last sieve and %.1f with it", this.restCosts[0] * 1.0e6, this.restCosts[1] * 1.0e6)));

            for (int kind = 0; kind < KINDS.length; kind++) {
                double batches = this.amounts[kind][0];

                if (batches > 0.0) {
                    TerraSketch.LOGGER.info("An average {} batch: {} seeds, {} and {} and {} left, {} found with a score of {}. Milliseconds for the first sieve, and for shuffling and looking of the other two and the last look: {}", KINDS[kind],
                            (long) (this.amounts[kind][1] / batches), (long) (this.amounts[kind][2] / batches), (long) (this.amounts[kind][3] / batches), (long) (this.amounts[kind][4] / batches),
                            (long) (this.amounts[kind][5] / batches), String.format(Locale.ROOT, "%.3f", this.neededScores[kind] / batches), Arrays.stream(this.steps[kind]).mapToObj(time -> String.format(Locale.ROOT, "%.2f", time / batches)).collect(Collectors.joining(" ")));
                }
            }
        }
    }

    @Override
    public void close() {
        this.tellSpeed();

        try {
            if (GraphicsCard.isCurrent()) {
                GL43C.glUseProgram(0);
                delete(this.shuffle);
                delete(this.look);
                this.stages.forEach(Stage::close);
                GL43C.glDeleteBuffers(this.buffers);
                GL43C.glDeleteBuffers(this.numberBuffers);
                GL43C.glDeleteQueries(this.clocks);
                GL43C.glDeleteQueries(this.marks);
                GL43C.glDeleteBuffers(this.resultBuffers);
                GL.setCapabilities(null);
                GraphicsCard.leave();
            }
            Settings.setSearching(false);
        } finally {
            LOCK.unlock();
        }
    }
}
