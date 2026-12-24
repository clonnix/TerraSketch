package io.github.clonnix.terrasketch.client.graphics;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.Settings;
import io.github.clonnix.terrasketch.core.fast.FastGenerator;
import io.github.clonnix.terrasketch.core.fast.FastGenerator.FineSieve;
import io.github.clonnix.terrasketch.core.fast.FastGenerator.Lattice;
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
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/** Lets the graphics card take the first look at thousands of seeds at once. */
final class GraphicsScout implements SeedSearch.BulkScout {
    /** The connection can only belong to one thread at a time. */
    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final long MOST_MEMORY = 128L << 20;
    private static final int MOST_RESULTS = 4096;
    private static final int THREADS = 64;
    /** How many batches are with the card at the same time. */
    private static final int TURNS_AHEAD = 3;
    private static final int FIRST_SEEDS = 256;
    /** The numbers in front of the list of seeds that got through the sieve: how many there are, and what comes after them. */
    private static final int CHOSEN_HEAD = 8;
    private static final int CHOSEN_BYTES = (CHOSEN_HEAD + SieveShare.GROUPS) * Integer.BYTES;
    /** The same for the finer sieve, which also counts the scores of both. */
    private static final int LEFT_HEAD = 4;
    private static final int BOTH_COUNTS = SieveShare.BOTH * SieveShare.BOTH;
    private static final int LEFT_BYTES = (LEFT_HEAD + BOTH_COUNTS) * Integer.BYTES;
    /** Which seed it is, and one bit for each place of the drawing. */
    private static final int LEFT_NUMBERS = 9;
    /** The drawing is only tried where the finer sieve gave it nearly the best score of that seed. More than one means everywhere. */
    private static final float NEARLY_BEST = 0.07F;
    private static final float EVERYWHERE = 2.0F;
    /** Seeds are numbered with 16 bits there. */
    private static final int MOST_SEEDS = 60_000;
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
    /** How many seeds fit in the memory for the whole tables. More than these can only go through the sieve. */
    private int mostLooks;
    private int shuffle;
    private int look;
    private int sieveShuffle;
    private int sift;
    private int fineSift;
    /** The octaves of all seeds, the drawing, the same for the sieve, and the drawing for the finer one. */
    private final int[] buffers = new int[5];
    /** What the programs read, the last two for the sieve. */
    private final int[] numberBuffers = new int[4];
    /** Which seeds of a batch got through the sieve. */
    private final int[] chosenBuffers = new int[TURNS_AHEAD];
    /** The same for the finer one. */
    private final int[] leftBuffers = new int[TURNS_AHEAD];
    private SieveShare share;
    /** For every batch: the sieve, the finer one, and the look. */
    private final int[] clocks = new int[TURNS_AHEAD * CLOCKS];
    private final long[] times = new long[CLOCKS];
    private final int[] seedBuffers = new int[TURNS_AHEAD];
    private final int[] resultBuffers = new int[TURNS_AHEAD];
    private final ArrayDeque<Batch> waiting = new ArrayDeque<>();
    private BatchSize size;
    private int nextSlot;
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
            long memory = Math.min(MOST_MEMORY, GL43C.glGetInteger(GL43C.GL_MAX_SHADER_STORAGE_BLOCK_SIZE) & 0xFFFFFFFFL);
            Sieve sieve = this.shaders.sieve();
            this.mostLooks = (int) Math.min(MOST_SEEDS, memory / this.shaders.seedBytes());
            this.mostSeeds = sieve == null ? this.mostLooks : (int) Math.clamp(memory / sieve.seedBytes(), this.mostLooks, MOST_SEEDS);
            this.size = new BatchSize(FIRST_SEEDS, FEWEST_SEEDS, this.mostSeeds);
            GL43C.glGenBuffers(this.buffers);
            GL43C.glGenBuffers(this.numberBuffers);
            GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numberBuffers[0]);
            GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, this.shaders.names(), GL43C.GL_STATIC_DRAW);
            GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numberBuffers[1]);
            GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, this.shaders.numbers(), GL43C.GL_STATIC_DRAW);
            GL43C.glGenQueries(this.clocks);

            if (sieve != null) {
                this.openSieve(sieve);
            }

            GL43C.glGenBuffers(this.seedBuffers);
            GL43C.glGenBuffers(this.resultBuffers);
            this.fill(this.buffers[0], this.mostLooks * this.shaders.seedBytes());
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 2, this.buffers[1]);
            GL43C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, words, GL43C.GL_STATIC_DRAW);

            for (int i = 0; i < TURNS_AHEAD; i++) {
                this.fill(this.seedBuffers[i], (this.mostSeeds + 1L) * FastGenerator.SEED_WORDS * Integer.BYTES);
                this.fill(this.resultBuffers[i], 16L + MOST_RESULTS * 16L);
            }

            this.compare(scout);
            Arrays.fill(this.times, 0L);
            this.opened = System.nanoTime();
            TerraSketch.LOGGER.info("{} helps with searching, ready after {} ms", name, (System.nanoTime() - start) / 1_000_000L);
        } catch (RuntimeException | Error error) {
            this.close();
            throw error;
        }
    }

    private void openSieve(Sieve sieve) {
        this.sieveShuffle = compile(sieve.shuffle());
        this.sift = compile(sieve.sift());
        GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numberBuffers[2]);
        GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, sieve.names(), GL43C.GL_STATIC_DRAW);
        GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numberBuffers[3]);
        GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, sieve.numbers(), GL43C.GL_STATIC_DRAW);
        GL43C.glGenBuffers(this.chosenBuffers);
        this.fill(this.buffers[2], this.mostSeeds * sieve.seedBytes());

        for (int buffer : this.chosenBuffers) {
            this.fill(buffer, CHOSEN_BYTES + (long) this.mostSeeds * Integer.BYTES);
        }

        this.fill(this.buffers[3], sieve.drawing().probes());
        FineSieve fine = this.shaders.fine();

        if (fine != null) {
            this.fineSift = compile(fine.sift());
            this.fill(this.buffers[4], fine.drawing().probes());
            GL43C.glGenBuffers(this.leftBuffers);

            for (int buffer : this.leftBuffers) {
                this.fill(buffer, LEFT_BYTES + (long) this.mostLooks * LEFT_NUMBERS * Integer.BYTES);
            }
        }

        this.share = new SieveShare(fine != null);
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

    private static int compile(String code) {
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

        return program;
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
            // Those that get through the sieve need a lot more memory, and there can be a few more of them than usual.
            most = (int) Math.min(this.mostSeeds, this.mostLooks * USUAL_LOOKS / this.share.share());
        }

        this.submit(random, needed, lenient, Math.min(this.size.next(), most), way, NEARLY_BEST);

        if (this.waiting.size() < TURNS_AHEAD) {
            this.lastSeeds = 0;
            return List.of();
        }

        Batch batch = this.waiting.removeFirst();
        List<SeedSearch.Match> found = this.read(batch);
        long now = System.nanoTime();
        double seconds = (now - Math.max(this.lastRead, batch.start)) / 1.0e9;
        this.lastRead = now;
        this.lastSeeds = batch.seeds.length;
        this.allSeeds += batch.seeds.length;

        if (batch.way != Way.WHOLE_SIEVE) {
            // The others take longer, and say nothing about the usual ones.
            this.size.add(batch.seeds.length, seconds);
        }

        this.rest(seconds);

        if (!this.told && now - this.opened > TELL_AFTER) {
            // Also when the game is closed without stopping the search first.
            this.told = true;
            this.tellSpeed();
        }

        return found;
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

    /** Leaves a list of the seeds that are worth a look. */
    private void sieve(Sieve sieve, int slot, int count, int needed) {
        int[] head = new int[CHOSEN_HEAD + SieveShare.GROUPS];
        // Nothing got through yet, so there are no groups of threads for the two programs after this one.
        head[1] = this.shaders.octaves();
        head[3] = head[5] = head[6] = 1;
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 5, this.chosenBuffers[slot]);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, head);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 1, this.buffers[2]);
        GL43C.glBeginQuery(GL43C.GL_TIME_ELAPSED, this.clocks[slot * CLOCKS]);
        GL43C.glUseProgram(this.sieveShuffle);
        GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numberBuffers[2]);
        GL43C.glUniform1ui(0, count);
        GL43C.glDispatchCompute(sieve.octaves(), Math.ceilDiv(count, THREADS), 1);
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
        GL43C.glUseProgram(this.sift);
        GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numberBuffers[3]);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 6, this.buffers[3]);
        this.describe(sieve.drawing(), count, needed);
        GL43C.glDispatchCompute(count, 1, 1);
        GL43C.glEndQuery(GL43C.GL_TIME_ELAPSED);
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL43C.GL_COMMAND_BARRIER_BIT);
        GL43C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, this.chosenBuffers[slot]);
    }

    /** Tells the current program about its drawing. */
    private void describe(Lattice drawing, int count, int needed) {
        int[] layout = drawing.layout();
        GL43C.glUniform1ui(0, count);
        GL43C.glUniform1i(1, drawing.probes().length * Integer.BYTES / Lattice.PROBE_BYTES);
        GL43C.glUniform1ui(2, needed);
        GL43C.glUniform2i(3, layout[0], layout[1]);
        GL43C.glUniform2i(4, layout[2], layout[3]);
        GL43C.glUniform1i(5, layout[4]);
        GL43C.glUniform1ui(6, this.mostLooks);
    }

    /** Leaves a shorter list, with the places that are worth a look. */
    private void sieveAgain(FineSieve fine, int slot, int count, int needed, float margin, boolean learns) {
        int[] head = new int[LEFT_HEAD + (learns ? BOTH_COUNTS : 0)];
        head[2] = head[3] = 1;
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 7, this.leftBuffers[slot]);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, head);
        GL43C.glUseProgram(this.fineSift);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 6, this.buffers[4]);
        this.describe(fine.drawing(), count, needed);
        GL43C.glUniform1f(8, margin);
        GL43C.glUniform1i(9, learns ? 1 : 0);
        GL43C.glUniform1ui(10, this.mostLooks);
        GL43C.glDispatchComputeIndirect(4L * Integer.BYTES);
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL43C.GL_COMMAND_BARRIER_BIT);
        GL43C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, this.leftBuffers[slot]);
    }

    private void submit(long random, double needed, boolean lenient, int count, Way way, float margin) {
        long[] seeds = new long[count];
        int[] words = new int[count * FastGenerator.SEED_WORDS];
        FastGenerator.makeSeeds(random, seeds, words);
        int slot = this.nextSlot;
        this.nextSlot = (slot + 1) % TURNS_AHEAD;
        long start = System.nanoTime();
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 0, this.seedBuffers[slot]);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, words);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 3, this.resultBuffers[slot]);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, new int[4]);

        boolean chosen = way != Way.ALL;

        if (chosen) {
            this.sieve(this.shaders.sieve(), slot, count, way == Way.SIEVE ? this.share.needed() : 0);
        }

        FineSieve fine = chosen ? this.shaders.fine() : null;

        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 1, this.buffers[0]);
        GL43C.glBeginQuery(GL43C.GL_TIME_ELAPSED, this.clocks[slot * CLOCKS + 1]);
        GL43C.glUseProgram(this.shuffle);
        GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numberBuffers[0]);
        GL43C.glUniform1ui(0, count);
        GL43C.glUniform1ui(10, chosen ? this.mostLooks : 0);

        if (chosen) {
            GL43C.glDispatchComputeIndirect(Integer.BYTES);
        } else {
            GL43C.glDispatchCompute(this.shaders.octaves(), Math.ceilDiv(count, THREADS), 1);
        }

        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
        GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numberBuffers[1]);

        if (fine != null) {
            this.sieveAgain(fine, slot, count, way == Way.SIEVE ? this.share.neededFine() : 0, margin, way == Way.WHOLE_SIEVE);
        }

        GL43C.glEndQuery(GL43C.GL_TIME_ELAPSED);
        GL43C.glBeginQuery(GL43C.GL_TIME_ELAPSED, this.clocks[slot * CLOCKS + 2]);
        GL43C.glUseProgram(this.look);
        GL43C.glUniform1ui(0, count);
        GL43C.glUniform1i(1, this.probes);
        GL43C.glUniform1i(2, this.step);
        GL43C.glUniform1f(3, (float) needed);
        GL43C.glUniform1i(4, lenient ? 1 : 0);
        GL43C.glUniform1ui(5, MOST_RESULTS);
        GL43C.glUniform2i(6, this.grid[0], this.grid[1]);
        GL43C.glUniform1i(7, this.grid[2]);
        GL43C.glUniform1ui(10, chosen ? this.mostLooks : 0);
        GL43C.glUniform1ui(11, fine != null ? this.mostLooks : 0);

        if (fine != null) {
            GL43C.glDispatchComputeIndirect(Integer.BYTES);
        } else if (chosen) {
            GL43C.glDispatchComputeIndirect(4L * Integer.BYTES);
        } else {
            GL43C.glDispatchCompute(count, 1, 1);
        }

        GL43C.glEndQuery(GL43C.GL_TIME_ELAPSED);
        // The next batch uses the same memory for its tables.
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL43C.GL_BUFFER_UPDATE_BARRIER_BIT);
        GL43C.glFlush();
        this.waiting.addLast(new Batch(seeds, slot, lenient, way, start));
    }

    /** How long the card took for a step of a batch, in seconds. Waits until it is done. */
    private double time(int slot, int step) {
        long time = GL43C.glGetQueryObjectui64(this.clocks[slot * CLOCKS + step], GL43C.GL_QUERY_RESULT);
        this.times[step] += time;
        return time / 1.0e9;
    }

    private List<SeedSearch.Match> read(Batch batch) {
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
            found.add(new SeedSearch.Match(batch.seeds[results[i]], (move % Shaders.ACROSS * 2 - Shaders.RANGE) * this.step,
                    (move / Shaders.ACROSS * 2 - Shaders.RANGE) * this.step, results[i + 2] / FULL_SCORE, !batch.lenient));
        }

        if (batch.way != Way.ALL) {
            this.learn(batch, results, checking, looking);
        }

        return found;
    }

    /** Tells the sieves how well they did. */
    private void learn(Batch batch, int[] results, double checking, double looking) {
        boolean isWhole = batch.way == Way.WHOLE_SIEVE;
        boolean hasFine = this.shaders.fine() != null;
        int[] chosen = new int[CHOSEN_HEAD + SieveShare.GROUPS];
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, this.chosenBuffers[batch.slot]);
        GL43C.glGetBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, chosen);
        int checked = Math.min(chosen[0], this.mostLooks);
        int[] left = {checked};

        if (hasFine) {
            left = new int[LEFT_HEAD + (isWhole ? BOTH_COUNTS : 0)];
            GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, this.leftBuffers[batch.slot]);
            GL43C.glGetBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, left);
        }

        if (isWhole && !batch.lenient) {
            this.share.addWhole(batch.seeds.length, Arrays.copyOfRange(left, Math.min(left.length, LEFT_HEAD), left.length));

            for (int i = 0; i < results.length; i += 4) {
                this.share.addFind(results[i + 2], results[i + 3] >>> 16, results[i + 3] & 0xFFFF);
            }
        }

        // Most seeds of a whole batch are bad ones, and looking at those is a lot faster.
        boolean isUsual = !isWhole || !hasFine;
        this.share.add(Arrays.copyOfRange(chosen, CHOSEN_HEAD, chosen.length), this.time(batch.slot, 0), checked, hasFine ? checking : 0.0,
                isUsual ? Math.min(left[0], this.mostLooks) : 0, isUsual ? looking + (hasFine ? 0.0 : checking) : 0.0);
    }

    /** Seeds that the card was given, and has not told about yet. */
    private record Batch(long[] seeds, int slot, boolean lenient, Way way, long start) {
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
            TerraSketch.LOGGER.info("The graphics card looked at {} seeds, {} per second, about {} at once. A seed takes {} microseconds and a turn {} more. "
                            + "The card itself says {} for the sieve, {} for the finer one, and {} for looking. {}",
                    this.allSeeds, (long) (this.allSeeds * 1.0e9 / (System.nanoTime() - this.opened)), this.size.usual(),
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
                GL43C.glDeleteProgram(this.shuffle);
                GL43C.glDeleteProgram(this.look);
                GL43C.glDeleteProgram(this.sieveShuffle);
                GL43C.glDeleteProgram(this.sift);
                GL43C.glDeleteProgram(this.fineSift);
                GL43C.glDeleteBuffers(this.chosenBuffers);
                GL43C.glDeleteBuffers(this.leftBuffers);
                GL43C.glDeleteBuffers(this.buffers);
                GL43C.glDeleteBuffers(this.numberBuffers);
                GL43C.glDeleteQueries(this.clocks);
                GL43C.glDeleteBuffers(this.seedBuffers);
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
