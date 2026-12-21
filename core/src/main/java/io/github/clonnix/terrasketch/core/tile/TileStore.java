package io.github.clonnix.terrasketch.core.tile;

import io.github.clonnix.terrasketch.core.terrain.Terrain;
import io.github.clonnix.terrasketch.core.terrain.TerrainSampler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Builds tiles in the background and keeps the ones used most recently. Views ask for what they need whenever they draw;
 * tiles that nobody asked for lately are not built, so moving around never leaves a backlog.
 */
public final class TileStore implements AutoCloseable {
    private static final int MAX_TILES = 1400;
    private static final long STALE_AFTER = TimeUnit.SECONDS.toNanos(3);

    private final Terrain terrain;
    private final Consumer<Throwable> onError;
    private final ExecutorService workers;
    private final int threads;

    private final Map<TileKey, Entry> entries = new ConcurrentHashMap<>();
    private final Queue<TerrainSampler> samplers = new ConcurrentLinkedQueue<>();
    private final AtomicInteger running = new AtomicInteger();
    private final AtomicInteger finished = new AtomicInteger();

    private volatile boolean closed;

    /**
     * @param onError called from a worker thread when the terrain cannot be read; the tile stays empty
     */
    public TileStore(Terrain terrain, int threads, Consumer<Throwable> onError) {
        this.terrain = terrain;
        this.threads = threads;
        this.onError = onError;

        AtomicInteger number = new AtomicInteger();
        this.workers = Executors.newFixedThreadPool(threads, task -> {
            Thread thread = new Thread(task, "TerraSketch Worker " + number.incrementAndGet());
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        });
    }

    /** Takes over finished tiles from another store, for terrain that is the same in most places. */
    public void takeFrom(TileStore other, Predicate<TileKey> unchanged) {
        other.entries.forEach((key, entry) -> {
            if (entry.tile != null && unchanged.test(key)) {
                Entry copy = new Entry(key);
                copy.tile = entry.tile;
                copy.started = true;
                this.entries.put(key, copy);
            }
        });
        this.finished.incrementAndGet();
    }

    public Terrain terrain() {
        return this.terrain;
    }

    /** Goes up every time a tile is ready, so a view knows when to draw again. */
    public int revision() {
        return this.finished.get();
    }

    /** Whether tiles that were asked for lately are still being built. */
    public boolean isBusy() {
        return this.running.get() > 0;
    }

    /** The tile if it is ready, without asking for it. */
    public TerrainTile peek(TileKey key) {
        Entry entry = this.entries.get(key);

        if (entry == null) {
            return null;
        }

        entry.lastUse = System.nanoTime();
        return entry.tile;
    }

    /**
     * The tile if it is ready, otherwise asks for it.
     *
     * @param priority tiles with the lowest number are built first
     */
    public TerrainTile request(TileKey key, double priority) {
        Entry entry = this.entries.computeIfAbsent(key, Entry::new);
        entry.lastUse = System.nanoTime();
        entry.priority = priority;
        entry.wanted = true;
        return entry.tile;
    }

    /** The highest solid block according to the finest tile that is ready, or the fallback without one. */
    public int groundHeight(int blockX, int blockZ, int fallback) {
        for (int level = 0; level <= TileKey.MAX_LEVEL; level++) {
            TerrainTile tile = this.peek(TileKey.at(level, blockX, blockZ));

            if (tile != null) {
                return tile.height(tile.index(blockX, blockZ));
            }
        }

        return fallback;
    }

    /** Starts work on whatever was asked for. Call once after a view has made its requests. */
    public void endFrame() {
        this.evict();
        this.startWork();
    }

    private synchronized void startWork() {
        if (this.closed) {
            return;
        }

        while (this.running.get() < this.threads) {
            Entry next = this.entries.values().stream()
                    .filter(entry -> entry.wanted && !entry.started && System.nanoTime() - entry.lastUse <= STALE_AFTER)
                    .min(Comparator.comparingDouble(entry -> entry.priority))
                    .orElse(null);

            if (next == null) {
                return;
            }

            next.started = true;
            this.running.incrementAndGet();
            this.workers.execute(() -> this.build(next));
        }
    }

    private void build(Entry entry) {
        TerrainSampler sampler = this.samplers.poll();

        try {
            if (sampler == null) {
                sampler = this.terrain.openSampler();
            }

            entry.tile = TileBuilder.build(entry.key, this.terrain, sampler);
            this.samplers.add(sampler);
        } catch (Throwable error) {
            // The sampler may be broken now, so it is not reused.
            if (!this.closed) {
                this.onError.accept(error);
            }
        } finally {
            this.running.decrementAndGet();
            this.finished.incrementAndGet();
            this.startWork();
        }
    }

    private void evict() {
        if (this.entries.size() <= MAX_TILES) {
            return;
        }

        List<Entry> idle = new ArrayList<>(this.entries.values());
        idle.removeIf(entry -> entry.started && entry.tile == null);
        // Written down first, because other threads change these times while the list is sorted.
        Map<Entry, Long> times = new HashMap<>();
        idle.forEach(entry -> times.put(entry, entry.lastUse));
        idle.sort(Comparator.comparingLong(times::get));

        for (Entry entry : idle.subList(0, Math.min(idle.size(), this.entries.size() - MAX_TILES * 3 / 4))) {
            this.entries.remove(entry.key);
        }
    }

    @Override
    public void close() {
        this.closed = true;
        this.workers.shutdownNow();
        this.entries.clear();
    }

    private static final class Entry {
        private final TileKey key;
        private volatile TerrainTile tile;
        private volatile long lastUse = System.nanoTime();
        private volatile double priority;
        private volatile boolean wanted;
        private volatile boolean started;

        private Entry(TileKey key) {
            this.key = key;
        }
    }
}
