package io.github.clonnix.terrasketch.client.graphics;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.Settings;
import io.github.clonnix.terrasketch.core.fast.FastGenerator;
import io.github.clonnix.terrasketch.core.fast.FastGenerator.Shaders;
import io.github.clonnix.terrasketch.core.sketch.BatchSize;
import io.github.clonnix.terrasketch.core.sketch.RoughLayout;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL43C;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
    /** The part of the seeds that should pass the coarse look. Less of them would save hardly any time, but lose good ones. */
    private static final double PASSING = 0.08;
    private static final long TELL_AFTER = 20_000_000_000L;
    private static final int FEWEST_SEEDS = 64;
    private static final float FULL_SCORE = 1048575.0F;
    /** How many seeds are compared with what the processor says, and how many of them may be different. */
    private static final int COMPARED = 64;
    private static final int LARGEST_DIFFERENCE = 3;

    private final Shaders shaders;
    /** Where the grid starts, its columns and rows, and how many blocks are between them. */
    private final int[] grid;
    private final int step;
    private int probes;
    private int mostSeeds;
    private int shuffle;
    private int look;
    /** The tables of all seeds, and the drawing. */
    private final int[] buffers = new int[2];
    /** What the two programs read. */
    private final int[] numberBuffers = new int[2];
    /** Two for every batch, one for each program. */
    private final int[] clocks = new int[TURNS_AHEAD * 2];
    private long shuffleTime;
    private long lookTime;
    private final int[] seedBuffers = new int[TURNS_AHEAD];
    private final int[] resultBuffers = new int[TURNS_AHEAD];
    private final ArrayDeque<Batch> waiting = new ArrayDeque<>();
    private BatchSize size;
    private int nextSlot;
    private int lastSeeds;
    private long lastRead;
    private long allSeeds;
    private long opened;
    /** Only seeds with a better coarse score get a closer look. Follows from how many of them do. */
    private double coarseNeeded = -1.0;
    private long passedSeeds;
    private boolean told;

    /** Has to be used and closed by the thread that opens it. */
    GraphicsScout(long window, FastGenerator generator, RoughLayout layout) {
        FastGenerator.Scout scout = generator.openScout(layout);
        this.shaders = scout.shaders();
        this.grid = layout.grid();
        this.step = this.grid[4];
        LOCK.lock();

        try {
            Settings.setSearching(true);
            GLFW.glfwMakeContextCurrent(window);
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
            this.mostSeeds = (int) Math.min(60_000L, memory / ((long) this.shaders.octaves() * Shaders.TABLE_BYTES));
            this.size = new BatchSize(FIRST_SEEDS, FEWEST_SEEDS, this.mostSeeds);
            GL43C.glGenBuffers(this.buffers);
            GL43C.glGenBuffers(this.numberBuffers);
            GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numberBuffers[0]);
            GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, this.shaders.names(), GL43C.GL_STATIC_DRAW);
            GL43C.glBindBuffer(GL43C.GL_UNIFORM_BUFFER, this.numberBuffers[1]);
            GL43C.glBufferData(GL43C.GL_UNIFORM_BUFFER, this.shaders.numbers(), GL43C.GL_STATIC_DRAW);
            GL43C.glGenQueries(this.clocks);
            GL43C.glGenBuffers(this.seedBuffers);
            GL43C.glGenBuffers(this.resultBuffers);
            this.fill(this.buffers[0], (long) this.mostSeeds * this.shaders.octaves() * Shaders.TABLE_BYTES);
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 1, this.buffers[0]);
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 2, this.buffers[1]);
            GL43C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, words, GL43C.GL_STATIC_DRAW);

            for (int i = 0; i < TURNS_AHEAD; i++) {
                this.fill(this.seedBuffers[i], this.mostSeeds * 16L);
                this.fill(this.resultBuffers[i], 16L + MOST_RESULTS * 16L);
            }

            this.compare(scout);
            this.coarseNeeded = 0.0;
            this.passedSeeds = 0L;
            this.shuffleTime = 0L;
            this.lookTime = 0L;
            this.opened = System.nanoTime();
            TerraSketch.LOGGER.info("{} helps with searching, ready after {} ms", name, (System.nanoTime() - start) / 1_000_000L);
        } catch (RuntimeException | Error error) {
            this.close();
            throw error;
        }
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
        this.submit(20_000L, -1.0, true, Math.min(COMPARED, this.mostSeeds));
        List<SeedSearch.Match> found = this.read(this.waiting.removeFirst());
        long different = found.stream().filter(match -> Math.abs(scout.score(match) - match.score()) > 0.02).count();

        if (found.size() != COMPARED || different > LARGEST_DIFFERENCE) {
            throw new UnsupportedOperationException(different + " of " + found.size() + " scores are different");
        }
    }

    /** Gives the card something new to do before it reads the oldest results, so it never has to wait for this. */
    @Override
    public List<SeedSearch.Match> look(long random, double needed, boolean lenient) {
        this.submit(random, needed, lenient, this.size.next());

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
        this.size.add(batch.seeds.length, seconds);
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

    private void submit(long random, double needed, boolean lenient, int count) {
        long[] seeds = new long[count];
        int[] words = new int[count * 4];
        FastGenerator.makeSeeds(random, seeds, words);
        int slot = this.nextSlot;
        this.nextSlot = (slot + 1) % TURNS_AHEAD;
        long start = System.nanoTime();
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 0, this.seedBuffers[slot]);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, words);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 3, this.resultBuffers[slot]);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, new int[4]);

        GL43C.glUseProgram(this.shuffle);
        GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numberBuffers[0]);
        GL43C.glUniform1ui(0, count);
        GL43C.glBeginQuery(GL43C.GL_TIME_ELAPSED, this.clocks[slot * 2]);
        GL43C.glDispatchCompute((count * this.shaders.octaves() + THREADS - 1) / THREADS, 1, 1);
        GL43C.glEndQuery(GL43C.GL_TIME_ELAPSED);
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);

        GL43C.glUseProgram(this.look);
        GL43C.glBindBufferBase(GL43C.GL_UNIFORM_BUFFER, 0, this.numberBuffers[1]);
        GL43C.glUniform1ui(0, count);
        GL43C.glUniform1i(1, this.probes);
        GL43C.glUniform1i(2, this.step);
        GL43C.glUniform1f(3, (float) needed);
        GL43C.glUniform1i(4, lenient ? 1 : 0);
        GL43C.glUniform1ui(5, MOST_RESULTS);
        GL43C.glUniform2i(6, this.grid[0], this.grid[1]);
        GL43C.glUniform1i(7, this.grid[2]);
        GL43C.glUniform1f(8, (float) this.coarseNeeded);
        GL43C.glBeginQuery(GL43C.GL_TIME_ELAPSED, this.clocks[slot * 2 + 1]);
        GL43C.glDispatchCompute(count, 1, 1);
        GL43C.glEndQuery(GL43C.GL_TIME_ELAPSED);
        // The next batch uses the same memory for its tables.
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL43C.GL_BUFFER_UPDATE_BARRIER_BIT);
        GL43C.glFlush();
        this.waiting.addLast(new Batch(seeds, slot, lenient, start));
    }

    /** Drawings without coarse probes never report that a seed passed, so the number goes down and does nothing. */
    private void chooseCoarse(int passed, int seeds) {
        this.passedSeeds += passed;
        double change = Math.log(Math.max(0.25, passed) / seeds / PASSING) / Math.log(2.0);
        this.coarseNeeded = Math.clamp(this.coarseNeeded + Math.clamp(change, -2.0, 2.0) * 0.01, 0.0, 0.99);
    }

    private List<SeedSearch.Match> read(Batch batch) {
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, this.resultBuffers[batch.slot]);
        // Waits until the card is done.
        int[] head = new int[4];
        GL43C.glGetBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, head);
        this.shuffleTime += GL43C.glGetQueryObjectui64(this.clocks[batch.slot * 2], GL43C.GL_QUERY_RESULT);
        this.lookTime += GL43C.glGetQueryObjectui64(this.clocks[batch.slot * 2 + 1], GL43C.GL_QUERY_RESULT);
        this.chooseCoarse(head[1], batch.seeds.length);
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

        return found;
    }

    /** Seeds that the card was given, and has not told about yet. */
    private record Batch(long[] seeds, int slot, boolean lenient, long start) {
    }

    @Override
    public int lastSeeds() {
        return this.lastSeeds;
    }

    private void tellSpeed() {
        if (this.allSeeds > 0L) {
            TerraSketch.LOGGER.info("The graphics card looked at {} seeds, {} per second, about {} at once. A seed takes {} microseconds and a turn {} more. "
                            + "The card itself says {} for shuffling and {} for looking. {}",
                    this.allSeeds, (long) (this.allSeeds * 1.0e9 / (System.nanoTime() - this.opened)), this.size.usual(),
                    String.format(Locale.ROOT, "%.2f", this.size.perSeed() * 1.0e6), (long) (this.size.perTurn() * 1.0e6),
                    String.format(Locale.ROOT, "%.2f", this.shuffleTime / 1.0e3 / this.allSeeds), String.format(Locale.ROOT, "%.2f", this.lookTime / 1.0e3 / this.allSeeds),
                    this.passedSeeds == 0L ? "There was no coarse look" : String.format(Locale.ROOT, "%.1f%% passed the coarse look, which now needs %.2f", this.passedSeeds * 100.0 / this.allSeeds, this.coarseNeeded));
        }
    }

    @Override
    public void close() {
        this.tellSpeed();

        try {
            if (GLFW.glfwGetCurrentContext() != 0L) {
                GL43C.glUseProgram(0);
                GL43C.glDeleteProgram(this.shuffle);
                GL43C.glDeleteProgram(this.look);
                GL43C.glDeleteBuffers(this.buffers);
                GL43C.glDeleteBuffers(this.numberBuffers);
                GL43C.glDeleteQueries(this.clocks);
                GL43C.glDeleteBuffers(this.seedBuffers);
                GL43C.glDeleteBuffers(this.resultBuffers);
                GL.setCapabilities(null);
                GLFW.glfwMakeContextCurrent(0L);
            }
            Settings.setSearching(false);
        } finally {
            LOCK.unlock();
        }
    }
}
