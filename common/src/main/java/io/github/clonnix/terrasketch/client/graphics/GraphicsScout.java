package io.github.clonnix.terrasketch.client.graphics;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.Settings;
import io.github.clonnix.terrasketch.core.fast.FastGenerator;
import io.github.clonnix.terrasketch.core.fast.FastGenerator.Shaders;
import io.github.clonnix.terrasketch.core.sketch.RoughLayout;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL43C;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;

/** Lets the graphics card take the first look at thousands of seeds at once. */
final class GraphicsScout implements SeedSearch.BulkScout {
    /** The connection can only belong to one thread at a time. */
    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final long MOST_MEMORY = 64L << 20;
    private static final int MOST_RESULTS = 4096;
    private static final int THREADS = 64;
    /** The card cannot draw while it calculates, so each turn is short enough to keep the game smooth. */
    private static final double TURN = 0.006;
    private static final int FEWEST_SEEDS = 16;
    private static final float FULL_SCORE = 1048575.0F;
    /** How many seeds are compared with what the processor says, and how many of them may be different. */
    private static final int COMPARED = 64;
    private static final int LARGEST_DIFFERENCE = 3;

    private final Shaders shaders;
    private final int step;
    private int probes;
    private int mostSeeds;
    private int shuffle;
    private int look;
    private final int[] buffers = new int[4];
    private int seeds = 256;
    private int lastSeeds;

    /** Has to be used and closed by the thread that opens it. */
    GraphicsScout(long window, FastGenerator generator, RoughLayout layout) {
        this.shaders = generator.shaders();
        this.step = layout.grid()[4];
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
            FastGenerator.Scout scout = generator.openScout(layout);
            int[] words = scout.words();
            this.probes = words.length * Integer.BYTES / Shaders.PROBE_BYTES;
            long memory = Math.min(MOST_MEMORY, GL43C.glGetInteger(GL43C.GL_MAX_SHADER_STORAGE_BLOCK_SIZE) & 0xFFFFFFFFL);
            this.mostSeeds = (int) Math.min(60_000L, memory / ((long) this.shaders.octaves() * Shaders.TABLE_BYTES));
            GL43C.glGenBuffers(this.buffers);
            this.fill(0, this.mostSeeds * 16L);
            this.fill(1, (long) this.mostSeeds * this.shaders.octaves() * Shaders.TABLE_BYTES);
            GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, this.buffers[2]);
            GL43C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, words, GL43C.GL_STATIC_DRAW);
            this.fill(3, 16L + MOST_RESULTS * 16L);

            for (int i = 0; i < this.buffers.length; i++) {
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, i, this.buffers[i]);
            }

            this.compare(scout);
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
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, this.buffers[buffer]);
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
        List<SeedSearch.Match> found = this.look(20_000L, -1.0, true, COMPARED);
        long different = found.stream().filter(match -> Math.abs(scout.score(match) - match.score()) > 0.02).count();

        if (found.size() != COMPARED || different > LARGEST_DIFFERENCE) {
            throw new UnsupportedOperationException(different + " of " + found.size() + " scores are different");
        }
    }

    @Override
    public List<SeedSearch.Match> look(long random, double needed, boolean lenient) {
        long start = System.nanoTime();
        List<SeedSearch.Match> found = this.look(random, needed, lenient, this.seeds);
        double seconds = (System.nanoTime() - start) / 1.0e9;
        this.seeds = Math.clamp((int) (this.seeds * Math.clamp(TURN / seconds, 0.25, 1.5)), FEWEST_SEEDS, this.mostSeeds);
        this.rest(seconds);
        return found;
    }

    /** Leaves as much of the card to others as the player wants. */
    private void rest(double seconds) {
        int part = Math.max(1, Settings.graphics());

        if (part < 100) {
            try {
                Thread.sleep((long) Math.min(1000.0, seconds * 1000.0 * (100 - part) / part));
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private List<SeedSearch.Match> look(long random, double needed, boolean lenient, int count) {
        long[] seeds = new long[count];
        int[] words = new int[count * 4];
        FastGenerator.makeSeeds(random, seeds, words);
        this.lastSeeds = count;
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, this.buffers[0]);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, words);
        GL43C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, this.buffers[3]);
        GL43C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, new int[4]);

        GL43C.glUseProgram(this.shuffle);
        GL43C.glUniform1ui(0, count);
        GL43C.glDispatchCompute((count * this.shaders.octaves() + THREADS - 1) / THREADS, 1, 1);
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);

        GL43C.glUseProgram(this.look);
        GL43C.glUniform1ui(0, count);
        GL43C.glUniform1i(1, this.probes);
        GL43C.glUniform1i(2, this.step);
        GL43C.glUniform1f(3, (float) needed);
        GL43C.glUniform1i(4, lenient ? 1 : 0);
        GL43C.glUniform1ui(5, MOST_RESULTS);
        GL43C.glDispatchCompute(count, 1, 1);
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL43C.GL_BUFFER_UPDATE_BARRIER_BIT);

        // Waits until the card is done.
        int[] head = new int[4];
        GL43C.glGetBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, head);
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
            found.add(new SeedSearch.Match(seeds[results[i]], (move % Shaders.ACROSS * 2 - Shaders.RANGE) * this.step,
                    (move / Shaders.ACROSS * 2 - Shaders.RANGE) * this.step, results[i + 2] / FULL_SCORE, !lenient));
        }

        return found;
    }

    @Override
    public int lastSeeds() {
        return this.lastSeeds;
    }

    @Override
    public void close() {
        try {
            if (GLFW.glfwGetCurrentContext() != 0L) {
                GL43C.glUseProgram(0);
                GL43C.glDeleteProgram(this.shuffle);
                GL43C.glDeleteProgram(this.look);
                GL43C.glDeleteBuffers(this.buffers);
                GL.setCapabilities(null);
                GLFW.glfwMakeContextCurrent(0L);
            }
            Settings.setSearching(false);
        } finally {
            LOCK.unlock();
        }
    }
}
