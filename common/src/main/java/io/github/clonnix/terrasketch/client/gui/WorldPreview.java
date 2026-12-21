package io.github.clonnix.terrasketch.client.gui;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.render.WorldRenderer;
import io.github.clonnix.terrasketch.core.sketch.Bounds;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.tile.TerrainTile;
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
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The world that the screen shows. The map appears right away, from the generator that was chosen. A hidden world
 * starts a moment later for the real chunks, and only one can run at a time.
 */
final class WorldPreview implements AutoCloseable {
    /** Waits until the player is done typing a seed, because starting a world is a lot of work. */
    private static final long SETTLE_TIME = 600L;
    /** Most drawings have more than one line, so this waits a bit longer. */
    private static final long DRAWING_TIME = 2000L;

    private final CreateWorldScreen parent;
    private final WorldRenderer renderer = new WorldRenderer();

    private TileStore store;
    private GeneratorTerrain natural;
    private Sketch sketch = Sketch.EMPTY;
    private volatile boolean failed;
    private long seed;
    private PreviewWorld world;
    private PreviewWorld closing;
    private long startAt;
    private boolean compared;

    WorldPreview(CreateWorldScreen parent) {
        this.parent = parent;
    }

    /** Shows another world, with the current settings of the create world screen. */
    void open(long seed, Sketch sketch) {
        this.stop();
        this.seed = seed;
        this.sketch = sketch;
        this.failed = false;
        this.compared = false;
        this.natural = null;
        this.startAt = Util.getMillis() + SETTLE_TIME;

        try {
            this.natural = GeneratorTerrain.open(this.parent.getUiState().getSettings(), LevelStem.OVERWORLD, seed);
            this.show(this.natural.withSketch(sketch));
        } catch (RuntimeException error) {
            this.onError(error);
        }
    }

    /** Changes the drawing. The terrain that it does not touch stays as it is. */
    void changeSketch(Sketch sketch) {
        if (this.natural == null || this.store == null || sketch.equals(this.sketch)) {
            return;
        }

        List<Bounds> changed = changes(this.sketch, sketch);
        this.sketch = sketch;

        try {
            TileStore old = this.store;
            this.store = null;
            this.show(this.natural.withSketch(sketch));
            this.store.takeFrom(old, key -> {
                // Tiles know the heights right next to them as well.
                double border = key.cell();
                double size = TerrainTile.SIZE * key.cell() + border;
                return changed.stream().noneMatch(bounds -> bounds.touches(key.startX() - border, key.startZ() - border,
                        key.startX() + size, key.startZ() + size));
            });
            old.close();
        } catch (RuntimeException error) {
            this.onError(error);
        }

        this.stopWorld();
        this.compared = false;
        this.startAt = Util.getMillis() + DRAWING_TIME;
    }

    private static List<Bounds> changes(Sketch before, Sketch after) {
        List<Bounds> changed = new ArrayList<>();
        int count = Math.max(before.strokes().size(), after.strokes().size());

        // The place in the list decides over the random details of a stroke, so it matters too.
        for (int i = 0; i < count; i++) {
            Stroke old = i < before.strokes().size() ? before.strokes().get(i) : null;
            Stroke next = i < after.strokes().size() ? after.strokes().get(i) : null;

            if (!Objects.equals(old, next)) {
                Stream.of(Optional.ofNullable(old), Optional.ofNullable(next))
                        .flatMap(Optional::stream).map(Bounds::of).forEach(changed::add);
            }
        }

        return changed;
    }

    private void show(GeneratorTerrain terrain) {
        if (this.store != null) {
            this.store.close();
        }

        this.store = new TileStore(terrain, Math.max(1, Runtime.getRuntime().availableProcessors() - 2), this::onError);
    }

    /** The world without the drawing, or null when it cannot be shown. */
    GeneratorTerrain natural() {
        return this.natural;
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

    void render(Camera camera, double groundHeight, int radius, int width, int height) {
        this.startWorld();

        if (this.world != null) {
            ChunkPos center = new ChunkPos((int) Math.floor(camera.x()) >> 4, (int) Math.floor(camera.z()) >> 4);
            this.world.update(center, radius);

            if (this.world.isReady() && !this.compared) {
                this.compareWithWorld();
            }
        }

        this.renderer.render(this.store, this.world, camera, groundHeight, width, height);
    }

    private void startWorld() {
        if (this.closing != null && this.closing.isGone()) {
            this.closing = null;
        }

        if (this.world == null && this.closing == null && Util.getMillis() >= this.startAt) {
            // The game only does this once a world is opened. Without it, leaves have no holes.
            ItemBlockRenderTypes.setFancy(Minecraft.useFancyGraphics());
            this.world = new PreviewWorld(this.parent, this.seed, this.sketch, this.renderer::removeChunk);
        }
    }

    /** Some mods only change the generator while a world starts, so the map has to follow. */
    private void compareWithWorld() {
        this.compared = true;

        try {
            GeneratorTerrain real = this.world.terrain();

            if (this.natural != null && !real.looksLike(this.natural)) {
                TerraSketch.LOGGER.info("Other mods changed the terrain while the world started, drawing the map again");
                this.natural = real;
                this.show(real.withSketch(this.sketch));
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
