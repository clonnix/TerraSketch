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
import org.lwjgl.opengl.GL44C;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/** Lets the graphics card take the first look at thousands of seeds at once. */
final class GraphicsScout implements SeedSearch.BulkScout {
    /** The connection can only belong to one thread at a time. */
    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final long MOST_MEMORY = 192L << 20;
    /** Nearly nothing gets as far as the real look. */
    private static final long LOOK_MEMORY = 64L << 20;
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
    /** Seeds are numbered with 16 bits there. */
    private static final int MOST_SEEDS = 60_000;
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
    /** Only for finding out what takes so long: when every step was done, and which score nothing is good enough for. */
    private int[] marks;
    private int marked;
    private int forced = -1;
    private long turns;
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
            this.size = new BatchSize(FIRST_SEEDS, FEWEST_SEEDS, this.mostSeeds);
            GL43C.glGenBuffers(this.buffers);
            GL43C.glGenBuffers(this.numberBuffers);
            GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numberBuffers[0]);
            GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, this.shaders.names(), GL43C.GL_STATIC_DRAW);
            GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numberBuffers[1]);
            GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, this.shaders.numbers(), GL43C.GL_STATIC_DRAW);
            GL43C.glGenQueries(this.clocks);

            if (!this.stages.isEmpty()) {
                this.share = new SieveShare(this.stages.size() > 1);
            }

            GL43C.glGenBuffers(this.resultBuffers);
            this.fill(this.buffers[0], this.mostLooks * this.shaders.seedBytes());
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 2, this.buffers[1]);
            GL43C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, words, GL43C.GL_STATIC_DRAW);

            for (int i = 0; i < MOST_AHEAD; i++) {
                this.fill(this.resultBuffers[i], 16L + MOST_RESULTS * 16L);
            }

            this.compare(scout);
            this.diagnose();
            Arrays.fill(this.times, 0L);
            this.opened = System.nanoTime();
            TerraSketch.LOGGER.info("{} helps with searching, ready after {} ms", name, (System.nanoTime() - start) / 1_000_000L);
        } catch (RuntimeException | Error error) {
            this.close();
            throw error;
        }
    }

    private void mark() {
        if (this.marks != null && this.marked < this.marks.length) {
            GL43C.glQueryCounter(this.marks[this.marked++], GL43C.GL_TIMESTAMP);
        }
    }

    private static String memory() {
        // How much there is, how much is free, and how much had to leave. Only NVIDIA knows these.
        String text = GL43C.glGetInteger(0x9048) / 1024 + " MB, " + GL43C.glGetInteger(0x9049) / 1024 + " free, " + GL43C.glGetInteger(0x904A) + " times " + GL43C.glGetInteger(0x904B) / 1024 + " MB evicted";
        while (GL43C.glGetError() != GL43C.GL_NO_ERROR) {
            text = "unknown";
        }
        return text;
    }

    /** Measures every step alone, with few and with many seeds, and with the tables in both kinds of memory. */
    private void diagnose() {
        if (this.stages.size() < 3) {
            return;
        }

        SieveShare kept = this.share;
        int whole = this.stages.stream().mapToInt(stage -> stage.mostSeeds).min().orElse(1);
        int[] queries = new int[9];
        GL43C.glGenQueries(queries);
        TerraSketch.LOGGER.info("DIAGNOSIS: memory of the card: {}", memory());

        try {
            for (boolean own : new boolean[]{false, true}) {
                if (own) {
                    if (!GL.getCapabilities().OpenGL44 && !GL.getCapabilities().GL_ARB_buffer_storage) {
                        return;
                    }

                    GL43C.glFinish();
                    this.stages.forEach(Stage::moveTables);
                    GL43C.glDeleteBuffers(this.buffers[0]);
                    this.buffers[0] = ownMemory(this.mostLooks * this.shaders.seedBytes());
                    TerraSketch.LOGGER.info("DIAGNOSIS: tables are in the memory of the card now, {}", memory());
                }

                for (int kind = 0; kind < 4; kind++) {
                    int count = Math.max(1, (kind < 2 ? this.mostSeeds : whole) / (kind % 2 == 0 ? 1 : 4));
                    this.share = new SieveShare(true);
                    // The first two let nothing through, so everything after the first sieve has nothing to do.
                    this.forced = kind < 2 ? (int) FULL_SIEVE_SCORE + 1 : 0;
                    double[][] times = new double[9][12];

                    for (int turn = 0; turn < 16; turn++) {
                        GL43C.glFinish();
                        long start = System.nanoTime();
                        this.marks = queries;
                        this.marked = 0;
                        this.submit(turn * 7919L + 1L, 0.8, true, count, Way.WHOLE_SIEVE, NEARLY_BEST);
                        this.marks = null;
                        this.read(this.waiting.removeFirst());
                        double all = (System.nanoTime() - start) / 1.0e6;
                        long before = GL43C.glGetQueryObjectui64(queries[0], GL43C.GL_QUERY_RESULT);

                        for (int i = 1; i < 9; i++) {
                            long now = GL43C.glGetQueryObjectui64(queries[i], GL43C.GL_QUERY_RESULT);

                            if (turn >= 4) {
                                times[i][turn - 4] = (now - before) / 1.0e6;
                            }

                            before = now;
                        }

                        if (turn >= 4) {
                            times[0][turn - 4] = all;
                        }
                    }

                    StringBuilder text = new StringBuilder();

                    for (double[] list : times) {
                        Arrays.sort(list);
                        text.append(String.format(Locale.ROOT, " %.2f/%.2f", list[0], list[list.length / 2]));
                    }

                    TerraSketch.LOGGER.info("DIAGNOSIS: {} seeds, {} memory, {}: fastest/usual ms for all, rough shuffle, sift, fine shuffle, sift, exact shuffle, sift, last shuffle, look:{}",
                            count, own ? "own" : "any", kind < 2 ? "nothing through" : "everything through", text);
                }
            }
        } finally {
            this.marks = null;
            this.forced = -1;
            this.share = kept;
            GL43C.glDeleteQueries(queries);
        }
    }

    private static int ownMemory(long size) {
        int buffer = GL43C.glGenBuffers();
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, buffer);
        GL44C.glBufferStorage(GL43C.GL_SHADER_STORAGE_BUFFER, size, 0);
        return buffer;
    }

    /** The two programs of a sieve with everything that belongs to them. */
    private final class Stage {
        private final Sieve sieve;
        private final int number;
        /** How many seeds fit in its memory. */
        private final int mostSeeds;
        private final Program shuffle;
        private final Program sift;
        private int tables;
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
                GraphicsScout.this.fill(list, number == 0 ? CHOSEN_BYTES + (long) mostSeeds * Integer.BYTES : LEFT_BYTES + (long) mostSeeds * LEFT_NUMBERS * Integer.BYTES);
            }
        }

        void moveTables() {
            GL43C.glDeleteBuffers(this.tables);
            this.tables = ownMemory(this.mostSeeds * this.sieve.seedBytes());
        }

        /** Where the programs know its list. */
        private int place() {
            return this.number == 0 ? 5 : 6 + this.number;
        }

        /**
         * Leaves a list of the seeds that are worth more work.
         *
         * @param before      who made the list of what this one looks at, or null when it looks at all of them
         * @param needed      the lowest score that is good enough
         * @param nextOctaves how many octaves the next step shuffles, and how many seeds it has memory for
         */
        void run(int slot, long random, int count, Stage before, int needed, int nextOctaves, int nextSeeds, float margin, boolean learns) {
            int[] head = new int[this.number == 0 ? CHOSEN_HEAD + SieveShare.GROUPS : LEFT_HEAD + (learns ? BOTH_COUNTS : 0)];
            // Nothing got through yet, so there are no groups of threads for the next programs.
            int shuffles = this.number == 0 ? 1 : 4;
            int looks = this.number == 0 ? 4 : 1;
            head[shuffles] = nextOctaves;
            head[shuffles + 2] = head[looks + 1] = head[looks + 2] = 1;
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, this.place(), this.lists[slot]);
            GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, head);
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 1, this.tables);
            this.shuffle.use(random);
            GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numbers[0]);
            this.describe(count);

            if (before == null) {
                GL43C.glDispatchCompute(this.sieve.octaves(), Math.ceilDiv(count, THREADS), 1);
            } else {
                before.dispatchShuffle(slot);
            }

            GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
            GraphicsScout.this.mark();
            this.sift.use(random);
            GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numbers[1]);

            for (int i = 0; i < this.pictures.length; i++) {
                GL43C.glActiveTexture(GL43C.GL_TEXTURE0 + i);
                GL43C.glBindTexture(target(this.sieve.pictures().get(i)), this.pictures[i]);
            }

            this.describe(count);
            GL43C.glUniform1ui(2, GraphicsScout.this.forced >= 0 && this.number < 2 ? GraphicsScout.this.forced : needed);
            GL43C.glUniform1ui(6, nextSeeds);

            if (this.number == 1) {
                GL43C.glUniform1f(8, margin);
                GL43C.glUniform1i(9, learns ? 1 : 0);
            }

            if (before == null) {
                GL43C.glDispatchCompute(count, 1, 1);
            } else {
                before.dispatchLook(slot);
            }

            GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL43C.GL_COMMAND_BARRIER_BIT);
            GraphicsScout.this.mark();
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
        this.submit(20_000L, -1.0, true, Math.min(COMPARED, this.mostLooks), Way.ALL, EVERYWHERE);
        List<SeedSearch.Match> found = this.read(this.waiting.removeFirst());
        long different = found.stream().filter(match -> Math.abs(scout.score(match) - match.score()) > CLOSE_SCORE).count();

        if (found.size() != COMPARED || different > LARGEST_DIFFERENCE) {
            throw new UnsupportedOperationException(different + " of " + found.size() + " scores are different");
        }

        if (this.share != null) {
            this.submit(20_000L, -1.0, true, Math.min(COMPARED, this.mostLooks), Way.WHOLE_SIEVE, EVERYWHERE);

            // Looking at them in another order must not change anything.
            if (!Set.copyOf(this.read(this.waiting.removeFirst())).equals(Set.copyOf(found))) {
                TerraSketch.LOGGER.warn("The graphics card has problems with sorting out seeds, so it looks at all of them");
                this.share = null;
            }
        }
    }

    /** Gives the card something new to do before it reads the oldest results, so it never has to wait for this. */
    @Override
    public List<SeedSearch.Match> look(long random, double needed, boolean lenient) {
        Way way = this.share == null ? Way.ALL : !lenient && this.share.isNextWhole() ? Way.WHOLE_SIEVE : Way.SIEVE;
        int most = this.mostLooks;

        if (way == Way.SIEVE) {
            // Those that get through the sieves need a lot more memory, and there can be a few more of them than usual.
            most = this.mostSeeds;

            for (int i = 0; i < this.stages.size(); i++) {
                int next = i + 1 < this.stages.size() ? this.stages.get(i + 1).mostSeeds : this.mostLooks;
                double share = i == 0 ? this.share.share() : this.share.fineShare();

                // Nobody knows how many get through the last one, but it is hardly any.
                if (i < 2) {
                    most = (int) Math.min(most, next * USUAL_LOOKS / share);
                }
            }
        } else if (way == Way.WHOLE_SIEVE) {
            most = this.stages.stream().mapToInt(stage -> stage.mostSeeds).min().orElse(most);
        }

        this.submit(random, needed, lenient, Math.min(this.size.next(), most), way, NEARLY_BEST);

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

        if (batch.way != Way.WHOLE_SIEVE) {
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

    /** What happens with the seeds of a batch. */
    private enum Way {
        /** Looks at every seed. */
        ALL,
        /** Only looks at seeds that get through the sieves. */
        SIEVE,
        /** Lets all seeds through the sieves, to learn what they do with the good ones. */
        WHOLE_SIEVE
    }

    private void submit(long random, double needed, boolean lenient, int count, Way way, float margin) {
        int slot = this.nextSlot;
        this.nextSlot = (slot + 1) % MOST_AHEAD;
        long start = System.nanoTime();
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 3, this.resultBuffers[slot]);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, new int[4]);

        List<Stage> stages = way == Way.ALL ? List.of() : this.stages;
        Stage before = null;
        this.mark();

        for (int i = 0; i < Math.max(2, stages.size()); i++) {
            if (i < 2) {
                // Everything after the second sieve belongs together.
                GL43C.glBeginQuery(GL43C.GL_TIME_ELAPSED, this.clocks[slot * CLOCKS + i]);
            }

            if (i < stages.size()) {
                Stage next = i + 1 < stages.size() ? stages.get(i + 1) : null;
                int nextOctaves = next == null ? this.shaders.octaves() : next.sieve.octaves();
                int nextSeeds = next == null ? this.mostLooks : next.mostSeeds;
                int least = i == 2 ? (int) Math.clamp((needed - NEARLY_SAME) * FULL_SIEVE_SCORE, 0.0, FULL_SIEVE_SCORE)
                        : way != Way.SIEVE ? 0 : i == 0 ? this.share.needed() : this.share.neededFine();
                stages.get(i).run(slot, random, count, before, least, nextOctaves, nextSeeds, margin, way == Way.WHOLE_SIEVE);
                before = stages.get(i);
            }

            if (i < 2) {
                GL43C.glEndQuery(GL43C.GL_TIME_ELAPSED);
            }

            if (i == 1) {
                GL43C.glBeginQuery(GL43C.GL_TIME_ELAPSED, this.clocks[slot * CLOCKS + 2]);
            }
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
        this.mark();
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

        this.mark();
        GL43C.glEndQuery(GL43C.GL_TIME_ELAPSED);
        // The next batch uses the same memory for its tables.
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL43C.GL_BUFFER_UPDATE_BARRIER_BIT);
        GL43C.glFlush();
        this.waiting.addLast(new Batch(random, count, slot, lenient, way, start));
    }

    /** Tells the current program which seeds are left for the real look. */
    private void describe(int count, List<Stage> stages) {
        GL43C.glUniform1ui(0, count);
        GL43C.glUniform1ui(10, stages.isEmpty() ? 0 : stages.size() > 1 ? stages.get(1).mostSeeds : this.mostLooks);
        GL43C.glUniform1ui(11, stages.size() > 1 ? this.mostLooks : 0);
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

        this.busy = this.busy * MEMORY + this.readTime * (1.0 - MEMORY);
        return found;
    }

    /** Tells the sieves how well they did. */
    private void learn(Batch batch, int[] results, double checking, double looking) {
        boolean isWhole = batch.way == Way.WHOLE_SIEVE;
        boolean hasFine = this.stages.size() > 1;
        int[] chosen = this.stages.getFirst().read(batch.slot, CHOSEN_HEAD + SieveShare.GROUPS);
        int checked = Math.min(chosen[0], hasFine ? this.stages.get(1).mostSeeds : this.mostLooks);
        int[] left = hasFine ? this.stages.get(1).read(batch.slot, LEFT_HEAD + (isWhole ? BOTH_COUNTS : 0)) : new int[]{checked};
        int mostLeft = this.stages.size() > 2 ? this.stages.get(2).mostSeeds : this.mostLooks;

        if (isWhole && !batch.lenient) {
            this.share.addWhole(batch.count, Arrays.copyOfRange(left, Math.min(left.length, LEFT_HEAD), left.length));

            for (int i = 0; i < results.length; i += 4) {
                this.share.addFind(results[i + 2], results[i + 3] >>> 16, results[i + 3] & 0xFFFF);
            }
        }

        // Most seeds of a whole batch are bad ones, and looking at those is a lot faster.
        boolean isUsual = !isWhole || !hasFine;
        this.share.add(Arrays.copyOfRange(chosen, CHOSEN_HEAD, chosen.length), this.time(batch.slot, 0), checked, hasFine ? checking : 0.0,
                isUsual ? Math.min(left[0], mostLeft) : 0, isUsual ? looking + (hasFine ? 0.0 : checking) : 0.0);
    }

    /** Seeds that the card was given, and has not told about yet. */
    private record Batch(long random, int count, int slot, boolean lenient, Way way, long start) {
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
                            : String.format(Locale.ROOT, "The sieve lets %.1f%% through and the finer one %.1f%%, with ", this.share.share() * 100.0, this.share.fineShare() * 100.0)
                            + (this.share.isKnown() ? String.format(Locale.ROOT, "about %.0f%%", this.share.kept() * 100.0) : "an unknown part") + " of the good seeds");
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
