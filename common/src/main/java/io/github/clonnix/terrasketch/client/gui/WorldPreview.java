package io.github.clonnix.terrasketch.client.gui;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.render.WorldRenderer;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.preview.PreviewWorld;
import io.github.clonnix.terrasketch.worldgen.GeneratorTerrain;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.dimension.LevelStem;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * The world that the screen shows. The map appears right away, from the generator that was chosen. A hidden world
 * starts a moment later for the real chunks, and only one can run at a time.
 */
final class WorldPreview implements AutoCloseable {
    /** Waits until the player is done typing a seed, because starting a world is a lot of work. */
    private static final long SETTLE_TIME = 600L;

    private final CreateWorldScreen parent;
    private final WorldRenderer renderer = new WorldRenderer();

    private TileStore store;
    private GeneratorTerrain terrain;
    private volatile boolean failed;
    private long seed;
    private PreviewWorld world;
    private PreviewWorld closing;
    private long startAt;
    private boolean compared;
    /** Whether the running world has the terrain that is shown, while that is being found out. */
    private CompletableFuture<Boolean> comparison;
    private CompletableFuture<Integer> landHeight;
    private final List<Thread> questions = new ArrayList<>();

    WorldPreview(CreateWorldScreen parent) {
        this.parent = parent;
    }

    /** Shows another world, with the current settings of the create world screen. */
    void open(long seed) {
        this.stop();
        this.seed = seed;
        this.failed = false;
        this.compared = false;
        this.comparison = null;
        this.landHeight = null;
        this.terrain = null;
        this.startAt = Util.getMillis() + SETTLE_TIME;

        try {
            this.terrain = GeneratorTerrain.open(this.parent.getUiState().getSettings(), LevelStem.OVERWORLD, seed);
            this.show(this.terrain);
            this.landHeight = inBackground(this.terrain::typicalLandHeight);
        } catch (RuntimeException error) {
            this.onError(error);
        }
    }

    /** The pools of the game are for short tasks, and some generators need minutes to answer. */
    private <T> CompletableFuture<T> inBackground(Supplier<T> task) {
        return CompletableFuture.supplyAsync(task, run -> {
            Thread thread = new Thread(run, "TerraSketch Questions");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            this.questions.add(thread);
            thread.start();
        });
    }

    /** About how high the land is, or null as long as nobody knows. */
    Integer landHeight() {
        return this.landHeight != null && this.landHeight.isDone() && !this.landHeight.isCompletedExceptionally() ? this.landHeight.join() : null;
    }

    private void show(GeneratorTerrain terrain) {
        if (this.store != null) {
            this.store.close();
        }

        this.store = new TileStore(terrain, Math.max(1, Runtime.getRuntime().availableProcessors() - 2), this::onError);
    }

    /** The terrain, or null when it cannot be shown. */
    GeneratorTerrain terrain() {
        return this.terrain;
    }

    /** Null when the world cannot be shown at all. */
    TileStore store() {
        return this.store;
    }

    boolean hasFailed() {
        return this.failed;
    }

    /** Whether something is still missing in the picture. */
    boolean isBusy() {
        return this.store != null && this.store.isBusy() || this.renderer.isBusy() || !this.hasRealChunks();
    }

    private boolean hasRealChunks() {
        return this.world != null && (this.world.hasFailed() || this.world.isReady() && this.compared && this.world.missing() == 0);
    }

    WorldRenderer renderer() {
        return this.renderer;
    }

    /** Whether everything is known about the terrain, including what mods add while a world starts. */
    boolean isSettled() {
        return this.world != null && (this.compared || this.world.hasFailed());
    }

    /** Keeps the hidden world going. Has to be called every frame, also while the 3D view is not shown. */
    void update(Camera camera, int radius) {
        this.startWorld();

        if (this.world != null) {
            ChunkPos center = new ChunkPos((int) Math.floor(camera.x()) >> 4, (int) Math.floor(camera.z()) >> 4);
            this.world.update(center, radius);

            if (this.world.isReady() && !this.compared) {
                this.compareWithWorld();
            }
        }
    }

    void render(Camera camera, double groundHeight, int width, int height) {
        this.renderer.render(this.store, this.world, camera, groundHeight, width, height);
    }

    private void startWorld() {
        if (this.closing != null && this.closing.isGone()) {
            this.closing = null;
        }

        if (this.world == null && this.closing == null && Util.getMillis() >= this.startAt) {
            // The game only does this once a world is opened. Without it, leaves have no holes.
            ItemBlockRenderTypes.setFancy(Minecraft.useFancyGraphics());
            this.world = new PreviewWorld(this.parent, this.seed, this.renderer::removeChunk);
        }
    }

    /** Some mods only change the generator while a world starts, so the map has to follow. */
    private void compareWithWorld() {
        if (this.comparison == null) {
            GeneratorTerrain real = this.world.terrain();
            GeneratorTerrain first = this.terrain;
            this.terrain = real;
            this.comparison = first == null ? CompletableFuture.completedFuture(true) : inBackground(() -> real.looksLike(first));
        }

        if (!this.comparison.isDone()) {
            return;
        }

        this.compared = true;

        try {
            if (!this.comparison.join()) {
                TerraSketch.LOGGER.info("Other mods changed the terrain while the world started, drawing the map again");
                this.show(this.terrain);
            }
        } catch (RuntimeException error) {
            TerraSketch.LOGGER.warn("Could not compare the map with the world", error);
        }
    }

    private void onError(Throwable error) {
        if (!this.failed) {
            this.failed = true;
            TerraSketch.LOGGER.error("Could not show the terrain", error);
        }
    }

    /** Closes everything that belongs to the current world. */
    void stop() {
        this.questions.forEach(Thread::interrupt);
        this.questions.clear();

        if (this.store != null) {
            this.store.close();
            this.store = null;
        }

        this.stopWorld();
    }

    private void stopWorld() {
        if (this.world != null) {
            this.world.close();
            this.closing = this.world;
            this.world = null;
        }

        this.renderer.clearChunks();
    }

    /** Whether no hidden world is running any more. The game cannot run two worlds at the same time. */
    boolean isStopped() {
        return this.world == null && (this.closing == null || this.closing.isGone());
    }

    @Override
    public void close() {
        this.stop();
        this.renderer.close();
    }
}
