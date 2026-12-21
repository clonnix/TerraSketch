package io.github.clonnix.terrasketch.preview;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.worldgen.GeneratorTerrain;
import net.minecraft.Util;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.DirectoryLock;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.apache.commons.io.FileUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Real chunks around the eye. Starts a hidden world, asks it for chunks nearest first, and builds meshes from copies of
 * them. All methods must be called on the render thread and never wait for anything.
 */
public final class PreviewWorld implements AutoCloseable {
    private static final TicketType<ChunkPos> TICKET = TicketType.create("terrasketch", Comparator.comparingLong(ChunkPos::toLong));
    private static final String FOLDER = "terrasketch-";
    private static final int GENERATING = 24;
    private static final int MESHING = 8;

    private final Path folder;
    private final CompletableFuture<PreviewServer> loading;
    private final ExecutorService workers;
    private final Map<Long, Entry> chunks = new HashMap<>();
    private final Queue<Runnable> results = new ConcurrentLinkedQueue<>();
    private final Queue<BuiltChunk> built = new ConcurrentLinkedQueue<>();
    private final Consumer<ChunkPos> onRemoved;

    private final long openedAt = Util.getMillis();
    private PreviewServer server;
    private ServerLevel level;
    private int generating;
    private int meshing;
    private boolean failed;
    private volatile boolean closed;
    private volatile boolean gone;

    /** @param onRemoved called for chunks that are too far away to be drawn any longer */
    public PreviewWorld(CreateWorldScreen screen, long seed, Sketch sketch, Consumer<ChunkPos> onRemoved) {
        this.onRemoved = onRemoved;

        try {
            this.folder = Files.createTempDirectory(FOLDER);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }

        CompletableFuture<PreviewServer> loading;

        try {
            loading = PreviewLoader.start(screen, seed, sketch, this.folder);
        } catch (RuntimeException error) {
            loading = CompletableFuture.failedFuture(error);
        }

        this.loading = loading;
        this.workers = Executors.newFixedThreadPool(Math.clamp(Runtime.getRuntime().availableProcessors() / 4, 1, 4), task -> {
            Thread thread = new Thread(task, "TerraSketch Mesher");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        });
    }

    /** Deletes what is left of preview worlds when the game crashed or was closed while the map was open. */
    public static void deleteLeftovers() {
        try (Stream<Path> folders = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            for (Path folder : folders.filter(path -> path.getFileName().toString().startsWith(FOLDER)).toList()) {
                Path world = folder.resolve("preview");

                // Another game that is running now keeps its world locked.
                if (!Files.exists(world.resolve("session.lock")) || !DirectoryLock.isLocked(world)) {
                    FileUtils.deleteQuietly(folder.toFile());
                }
            }
        } catch (IOException | RuntimeException error) {
            TerraSketch.LOGGER.warn("Could not look for old preview worlds", error);
        }
    }

    /** Whether real chunks can be asked for. */
    public boolean isReady() {
        return this.level != null;
    }

    public boolean hasFailed() {
        return this.failed;
    }

    /** The natural terrain of the running world, including everything other mods changed while it started. */
    public GeneratorTerrain terrain() {
        return GeneratorTerrain.of(this.level);
    }

    /** How many chunks within the last radius are not finished yet. */
    public int missing() {
        int missing = 0;

        for (Entry entry : this.chunks.values()) {
            missing += entry.wantsMesh && !entry.meshed ? 1 : 0;
        }

        return missing;
    }

    /** The next finished mesh, or null. The caller has to close it. */
    public BuiltChunk poll() {
        return this.built.poll();
    }

    /** Asks for all chunks around a place. Call every frame. */
    public void update(ChunkPos center, int radius) {
        this.connect();

        for (Runnable result = this.results.poll(); result != null; result = this.results.poll()) {
            result.run();
        }

        if (this.level == null || this.closed) {
            return;
        }

        if (!this.server.isRunning()) {
            this.fail(new IllegalStateException("The preview world stopped by itself"));
            return;
        }

        this.forget(center, radius);

        for (int[] offset : Rings.around(radius + 1)) {
            ChunkPos pos = new ChunkPos(center.x + offset[0], center.z + offset[1]);
            Entry entry = this.chunks.computeIfAbsent(pos.toLong(), key -> new Entry(pos));
            entry.wantsMesh = Rings.contains(offset[0], offset[1], radius);

            if (!entry.requested && this.generating < GENERATING) {
                this.generate(entry);
            }

            if (entry.wantsMesh && !entry.meshed && !entry.meshing && this.meshing < MESHING) {
                this.mesh(entry);
            }
        }
    }

    private void connect() {
        if (this.server == null && !this.failed && this.loading.isDone()) {
            try {
                this.server = this.loading.join();
            } catch (RuntimeException error) {
                this.fail(error);
            }
        }

        if (this.server != null && this.level == null && !this.failed) {
            if (this.server.isStarted()) {
                this.level = this.server.overworld();
                TerraSketch.LOGGER.info("The preview world started in {} ms", Util.getMillis() - this.openedAt);
            } else if (this.server.hasEnded()) {
                this.fail(new IllegalStateException("The preview world did not start"));
            }
        }
    }

    private void fail(Throwable error) {
        if (!this.failed) {
            this.failed = true;
            TerraSketch.LOGGER.error("Could not open a world for the 3D view, only distant terrain will be shown", error);
        }
    }

    private void generate(Entry entry) {
        entry.requested = true;
        this.generating++;
        ServerChunkCache source = this.level.getChunkSource();
        ChunkPos pos = entry.pos;

        this.server.submit(() -> source.addRegionTicket(TICKET, pos, 0, pos))
                .thenComposeAsync(done -> source.getChunkFuture(pos.x, pos.z, ChunkStatus.FULL, true), this.workers)
                .thenApplyAsync(result -> {
                    ChunkAccess chunk = result.orElse(null);
                    return chunk == null ? null : new ChunkSnapshot(chunk, this.level.getLightEngine());
                }, this.server)
                .whenComplete((snapshot, error) -> this.results.add(() -> {
                    this.generating--;
                    entry.snapshot = snapshot;
                    entry.requested = snapshot != null;

                    if (error != null && !this.closed) {
                        this.fail(error);
                        entry.requested = true;
                    }
                }));
    }

    private void mesh(Entry entry) {
        ChunkSnapshot[] around = new ChunkSnapshot[9];

        for (int i = 0; i < 9; i++) {
            Entry neighbor = this.chunks.get(ChunkPos.asLong(entry.pos.x + i % 3 - 1, entry.pos.z + i / 3 - 1));

            if (neighbor == null || neighbor.snapshot == null) {
                return;
            }

            around[i] = neighbor.snapshot;
        }

        entry.meshing = true;
        this.meshing++;

        CompletableFuture.supplyAsync(() -> ChunkMesher.build(new SnapshotLevel(around, this.level), around), this.workers)
                .whenComplete((mesh, error) -> this.results.add(() -> {
                    this.meshing--;
                    entry.meshing = false;
                    entry.meshed = true;

                    if (mesh != null) {
                        if (this.closed || this.chunks.get(entry.pos.toLong()) != entry) {
                            mesh.close();
                        } else {
                            this.built.add(mesh);
                        }
                    } else if (!this.closed) {
                        TerraSketch.LOGGER.error("Could not draw chunk {}", entry.pos, error);
                    }
                }));
    }

    private void forget(ChunkPos center, int radius) {
        List<ChunkPos> removed = new ArrayList<>();

        for (Iterator<Entry> iterator = this.chunks.values().iterator(); iterator.hasNext(); ) {
            Entry entry = iterator.next();

            // A little further than needed, so moving back and forth does not throw everything away.
            if (!Rings.contains(entry.pos.x - center.x, entry.pos.z - center.z, radius + 4)) {
                iterator.remove();
                removed.add(entry.pos);
            }
        }

        if (!removed.isEmpty()) {
            removed.forEach(this.onRemoved);
            ServerChunkCache source = this.level.getChunkSource();
            this.server.execute(() -> removed.forEach(pos -> source.removeRegionTicket(TICKET, pos, 0, pos)));
        }
    }

    /** Stops the world and deletes its files. That takes a moment, see {@link #isGone}. */
    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        this.loading.whenComplete((server, error) -> {
            if (server != null) {
                server.halt(false);
            }
        });

        Thread cleaner = new Thread(this::cleanUp, "TerraSketch Cleanup");
        cleaner.setDaemon(true);
        cleaner.start();
    }

    /** Whether the world is completely gone, so that another one can start. */
    public boolean isGone() {
        return this.gone;
    }

    private void cleanUp() {
        try {
            PreviewServer server = this.loading.exceptionally(error -> null).join();

            if (server != null) {
                server.getRunningThread().join();
            }

            this.workers.shutdown();

            if (this.workers.awaitTermination(1, TimeUnit.MINUTES)) {
                // Closes meshes that were finished too late.
                for (Runnable result = this.results.poll(); result != null; result = this.results.poll()) {
                    result.run();
                }

                for (BuiltChunk mesh = this.built.poll(); mesh != null; mesh = this.built.poll()) {
                    mesh.close();
                }
            }

            FileUtils.deleteQuietly(this.folder.toFile());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        } finally {
            this.gone = true;
        }
    }

    private static final class Entry {
        private final ChunkPos pos;
        private ChunkSnapshot snapshot;
        private boolean requested;
        private boolean wantsMesh;
        private boolean meshing;
        private boolean meshed;

        private Entry(ChunkPos pos) {
            this.pos = pos;
        }
    }
}
