package io.github.clonnix.terrasketch.client.render;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.core.mesh.Side;
import io.github.clonnix.terrasketch.core.mesh.Texture;
import io.github.clonnix.terrasketch.core.mesh.TileMesher;
import io.github.clonnix.terrasketch.core.tile.TerrainTile;
import io.github.clonnix.terrasketch.core.tile.TileKey;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.core.view.DetailSelector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Draws the terrain that is too far away for real chunks. Only used on the render thread. */
final class DistantTerrain implements DetailSelector.Source, AutoCloseable {
    private static final int MAX_MESHES = 600;
    private static final int MAX_BUILDING = 6;
    private static final int UPLOADS_PER_FRAME = 6;
    private static final int BUFFER_SIZE = 1 << 20;
    /** Water in the game is see-through and darker than its texture because of that. */
    private static final float WATER_LIGHT = 0.92F;

    private final Sprites sprites = new Sprites();
    private final Map<TileKey, Tile> meshes = new HashMap<>();
    private final Queue<Built> built = new ConcurrentLinkedQueue<>();
    private final List<TileKey> visible = new ArrayList<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "TerraSketch Distant Terrain");
        thread.setDaemon(true);
        return thread;
    });

    private TileStore store;
    private long frame;
    private int building;

    /** Asks for what can be seen. Returns whether anything new can be drawn. */
    boolean update(TileStore store, Camera camera, double viewDistance) {
        if (this.store != store) {
            this.clear();
            this.store = store;
        }

        this.frame++;
        boolean changed = this.upload();
        List<TileKey> before = List.copyOf(this.visible);
        this.visible.clear();
        DetailSelector.select(this, camera, viewDistance, this.visible::add);
        store.endFrame();
        this.evict();
        return changed || !before.equals(this.visible);
    }

    @Override
    public boolean prepare(TileKey key, double priority) {
        Tile mesh = this.meshes.get(key);

        if (mesh != null) {
            mesh.lastFrame = this.frame;
            return mesh.ready;
        }

        TerrainTile tile = this.store.request(key, priority);

        if (tile != null && this.building < MAX_BUILDING) {
            mesh = new Tile();
            mesh.lastFrame = this.frame;
            mesh.highest = tile.highest();
            this.meshes.put(key, mesh);
            this.build(key, tile, mesh);
        }

        return false;
    }

    @Override
    public int highest(TileKey key) {
        Tile mesh = this.meshes.get(key);
        return mesh != null ? mesh.highest : this.store.terrain().seaLevel() + 80;
    }

    boolean isBusy() {
        return this.building > 0;
    }

    private void build(TileKey key, TerrainTile tile, Tile mesh) {
        this.building++;
        this.worker.execute(() -> {
            Vertices vertices = new Vertices(BUFFER_SIZE);

            try {
                TileMesher.build(tile, (side, texture, tint, minX, minY, minZ, maxX, maxY, maxZ) ->
                        this.addFace(vertices, side, texture, tint, minX, minY, minZ, maxX, maxY, maxZ));
            } catch (RuntimeException error) {
                TerraSketch.LOGGER.error("Could not draw terrain {}", key, error);
            }

            this.built.add(new Built(mesh, vertices));
        });
    }

    private void addFace(Vertices vertices, Side side, Texture texture, int tint,
                         float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        Sprites.Sprite sprite = this.sprites.get(texture);
        float light = side.light() * (texture == Texture.WATER ? WATER_LIGHT : 1.0F);
        int color = sprite.size() << 24 | scale(tint, light) << 16 | scale(tint >> 8, light) << 8 | scale(tint >> 16, light);

        // Counterclockwise as seen from outside.
        switch (side) {
            case UP -> {
                addVertex(vertices, side, sprite, color, minX, maxY, minZ);
                addVertex(vertices, side, sprite, color, minX, maxY, maxZ);
                addVertex(vertices, side, sprite, color, maxX, maxY, maxZ);
                addVertex(vertices, side, sprite, color, maxX, maxY, minZ);
            }
            case NORTH -> {
                addVertex(vertices, side, sprite, color, maxX, maxY, minZ);
                addVertex(vertices, side, sprite, color, maxX, minY, minZ);
                addVertex(vertices, side, sprite, color, minX, minY, minZ);
                addVertex(vertices, side, sprite, color, minX, maxY, minZ);
            }
            case SOUTH -> {
                addVertex(vertices, side, sprite, color, minX, maxY, maxZ);
                addVertex(vertices, side, sprite, color, minX, minY, maxZ);
                addVertex(vertices, side, sprite, color, maxX, minY, maxZ);
                addVertex(vertices, side, sprite, color, maxX, maxY, maxZ);
            }
            case WEST -> {
                addVertex(vertices, side, sprite, color, minX, maxY, minZ);
                addVertex(vertices, side, sprite, color, minX, minY, minZ);
                addVertex(vertices, side, sprite, color, minX, minY, maxZ);
                addVertex(vertices, side, sprite, color, minX, maxY, maxZ);
            }
            case EAST -> {
                addVertex(vertices, side, sprite, color, maxX, maxY, maxZ);
                addVertex(vertices, side, sprite, color, maxX, minY, maxZ);
                addVertex(vertices, side, sprite, color, maxX, minY, minZ);
                addVertex(vertices, side, sprite, color, maxX, maxY, minZ);
            }
        }
    }

    private static void addVertex(Vertices vertices, Side side, Sprites.Sprite sprite, int color, float x, float y, float z) {
        vertices.addFar(x, y, z, color, sprite.u(), sprite.v(),
                part((int) side.stepX()) | part(side == Side.UP ? 1 : 0) << 8 | part((int) side.stepZ()) << 16);
    }

    private static int part(int direction) {
        return direction * 127 & 0xFF;
    }

    private static int scale(int channel, float light) {
        return (int) ((channel & 0xFF) * light);
    }

    private boolean upload() {
        boolean changed = false;

        for (int i = 0; i < UPLOADS_PER_FRAME; i++) {
            Built next = this.built.poll();

            if (next == null) {
                break;
            }

            this.building--;

            if (!next.vertices.isEmpty() && !next.mesh.dropped) {
                next.mesh.faces = new Mesh("TerraSketch terrain", next.vertices);
            }

            next.vertices.close();
            next.mesh.ready = true;
            changed = true;
        }

        return changed;
    }

    void draw(Drawing drawing, Camera camera, ChunkMask mask) {
        for (TileKey key : this.visible) {
            Tile tile = this.meshes.get(key);

            if (tile == null || tile.faces == null) {
                continue;
            }

            float x = (float) (key.startX() - camera.x());
            float y = (float) -camera.y();
            float z = (float) (key.startZ() - camera.z());
            float size = TerrainTile.SIZE * key.cell();

            if (drawing.canSee(x, y - 128.0F - key.cell() * 2.0F, z, x + size, y + tile.highest + 16.0F, z + size)) {
                drawing.add(Pipelines.DISTANT, tile.faces, x, y, z, 0.0F, (float) (key.startX() - mask.startX()), (float) (key.startZ() - mask.startZ()));
            }
        }
    }

    private void evict() {
        if (this.meshes.size() > MAX_MESHES) {
            this.meshes.values().removeIf(mesh -> {
                boolean old = mesh.ready && this.frame - mesh.lastFrame > 60;

                if (old) {
                    mesh.close();
                }

                return old;
            });
        }
    }

    private void clear() {
        this.meshes.values().forEach(Tile::close);
        this.meshes.clear();
        this.visible.clear();
    }

    @Override
    public void close() {
        this.clear();
        // Whatever is still being built frees its memory here instead of on the graphics card.
        this.worker.execute(() -> {
            for (Built next = this.built.poll(); next != null; next = this.built.poll()) {
                next.vertices.close();
            }
        });
        this.worker.shutdown();
    }

    private record Built(Tile mesh, Vertices vertices) {
    }

    private static final class Tile {
        private Mesh faces;
        private boolean ready;
        private boolean dropped;
        private long lastFrame;
        private int highest;

        private void close() {
            this.dropped = true;

            if (this.faces != null) {
                this.faces.close();
                this.faces = null;
            }
        }
    }
}
