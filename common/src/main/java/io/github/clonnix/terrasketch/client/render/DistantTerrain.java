package io.github.clonnix.terrasketch.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.core.mesh.Side;
import io.github.clonnix.terrasketch.core.mesh.Texture;
import io.github.clonnix.terrasketch.core.mesh.TileMesher;
import io.github.clonnix.terrasketch.core.tile.TerrainTile;
import io.github.clonnix.terrasketch.core.tile.TileKey;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.core.view.DetailSelector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

import java.io.IOException;
import java.io.UncheckedIOException;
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
    private static final VertexFormat FORMAT = VertexFormat.builder()
            .add("Position", VertexFormatElement.POSITION)
            .add("Color", VertexFormatElement.COLOR)
            .add("UV2", VertexFormatElement.UV2)
            .add("Normal", VertexFormatElement.NORMAL)
            .padding(1)
            .build();

    private static final int MASK_SAMPLER = 3;
    private static final int MAX_MESHES = 600;
    private static final int MAX_BUILDING = 6;
    private static final int UPLOADS_PER_FRAME = 6;
    private static final int BUFFER_SIZE = 1 << 20;
    /** Water in the game is see-through and darker than its texture because of that. */
    private static final float WATER_LIGHT = 0.92F;

    private final Sprites sprites = new Sprites();
    private final ShaderInstance shader;
    private final Map<TileKey, Mesh> meshes = new HashMap<>();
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

    DistantTerrain() {
        try {
            this.shader = new ShaderInstance(Minecraft.getInstance().getResourceManager(), "terrasketch_distant_terrain", FORMAT);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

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
        Mesh mesh = this.meshes.get(key);

        if (mesh != null) {
            mesh.lastFrame = this.frame;
            return mesh.ready;
        }

        TerrainTile tile = this.store.request(key, priority);

        if (tile != null && this.building < MAX_BUILDING) {
            mesh = new Mesh();
            mesh.lastFrame = this.frame;
            mesh.highest = tile.highest();
            this.meshes.put(key, mesh);
            this.build(key, tile, mesh);
        }

        return false;
    }

    @Override
    public int highest(TileKey key) {
        Mesh mesh = this.meshes.get(key);
        return mesh != null ? mesh.highest : this.store.terrain().seaLevel() + 80;
    }

    boolean isBusy() {
        return this.building > 0;
    }

    private void build(TileKey key, TerrainTile tile, Mesh mesh) {
        this.building++;
        this.worker.execute(() -> {
            ByteBufferBuilder memory = new ByteBufferBuilder(BUFFER_SIZE);
            MeshData data = null;

            try {
                BufferBuilder builder = new BufferBuilder(memory, VertexFormat.Mode.QUADS, FORMAT);
                TileMesher.build(tile, (side, texture, tint, minX, minY, minZ, maxX, maxY, maxZ) ->
                        this.addFace(builder, side, texture, tint, minX, minY, minZ, maxX, maxY, maxZ));
                data = builder.build();
            } catch (RuntimeException error) {
                TerraSketch.LOGGER.error("Could not draw terrain {}", key, error);
            }

            this.built.add(new Built(mesh, data, memory));
        });
    }

    private void addFace(BufferBuilder builder, Side side, Texture texture, int tint,
                         float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        Sprites.Sprite sprite = this.sprites.get(texture);
        float light = side.light() * (texture == Texture.WATER ? WATER_LIGHT : 1.0F);
        int color = sprite.size() << 24 | scale(tint >> 16, light) << 16 | scale(tint >> 8, light) << 8 | scale(tint, light);

        // Counterclockwise as seen from outside.
        switch (side) {
            case UP -> {
                this.addVertex(builder, side, sprite, color, minX, maxY, minZ);
                this.addVertex(builder, side, sprite, color, minX, maxY, maxZ);
                this.addVertex(builder, side, sprite, color, maxX, maxY, maxZ);
                this.addVertex(builder, side, sprite, color, maxX, maxY, minZ);
            }
            case NORTH -> {
                this.addVertex(builder, side, sprite, color, maxX, maxY, minZ);
                this.addVertex(builder, side, sprite, color, maxX, minY, minZ);
                this.addVertex(builder, side, sprite, color, minX, minY, minZ);
                this.addVertex(builder, side, sprite, color, minX, maxY, minZ);
            }
            case SOUTH -> {
                this.addVertex(builder, side, sprite, color, minX, maxY, maxZ);
                this.addVertex(builder, side, sprite, color, minX, minY, maxZ);
                this.addVertex(builder, side, sprite, color, maxX, minY, maxZ);
                this.addVertex(builder, side, sprite, color, maxX, maxY, maxZ);
            }
            case WEST -> {
                this.addVertex(builder, side, sprite, color, minX, maxY, minZ);
                this.addVertex(builder, side, sprite, color, minX, minY, minZ);
                this.addVertex(builder, side, sprite, color, minX, minY, maxZ);
                this.addVertex(builder, side, sprite, color, minX, maxY, maxZ);
            }
            case EAST -> {
                this.addVertex(builder, side, sprite, color, maxX, maxY, maxZ);
                this.addVertex(builder, side, sprite, color, maxX, minY, maxZ);
                this.addVertex(builder, side, sprite, color, maxX, minY, minZ);
                this.addVertex(builder, side, sprite, color, maxX, maxY, minZ);
            }
        }
    }

    private void addVertex(BufferBuilder builder, Side side, Sprites.Sprite sprite, int color, float x, float y, float z) {
        builder.addVertex(x, y, z).setColor(color).setUv2(sprite.u(), sprite.v())
                .setNormal(side.stepX(), side == Side.UP ? 1.0F : 0.0F, side.stepZ());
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

            if (next.data != null && !next.mesh.dropped) {
                next.mesh.buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
                next.mesh.buffer.bind();
                next.mesh.buffer.upload(next.data);
                VertexBuffer.unbind();
            } else if (next.data != null) {
                next.data.close();
            }

            next.memory.close();
            next.mesh.ready = true;
            changed = true;
        }

        return changed;
    }

    void draw(Camera camera, Matrix4f view, Matrix4f projection, ChunkMask mask) {
        Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).setFilter(false, true);
        RenderSystem.setShaderTexture(0, TextureAtlas.LOCATION_BLOCKS);
        RenderSystem.setShaderTexture(MASK_SAMPLER, mask.texture());
        this.shader.setDefaultUniforms(VertexFormat.Mode.QUADS, view, projection, Minecraft.getInstance().getWindow());
        this.shader.apply();
        FrustumIntersection frustum = new FrustumIntersection(new Matrix4f(projection).mul(view));

        for (TileKey key : this.visible) {
            Mesh mesh = this.meshes.get(key);

            if (mesh == null || mesh.buffer == null) {
                continue;
            }

            float x = (float) (key.startX() - camera.x());
            float y = (float) -camera.y();
            float z = (float) (key.startZ() - camera.z());
            float size = TerrainTile.SIZE * key.cell();

            if (!frustum.testAab(x, y - 128.0F - key.cell() * 2.0F, z, x + size, y + mesh.highest + 16.0F, z + size)) {
                continue;
            }

            this.shader.safeGetUniform("ChunkOffset").set(x, y, z);
            this.shader.safeGetUniform("MaskOffset").set((float) (key.startX() - mask.startX()), (float) (key.startZ() - mask.startZ()));
            this.uploadUniforms();
            mesh.buffer.bind();
            mesh.buffer.draw();
        }

        this.shader.clear();
        VertexBuffer.unbind();
    }

    private void uploadUniforms() {
        for (String name : new String[]{"ChunkOffset", "MaskOffset"}) {
            var uniform = this.shader.getUniform(name);

            if (uniform != null) {
                uniform.upload();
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
        this.meshes.values().forEach(Mesh::close);
        this.meshes.clear();
        this.visible.clear();
    }

    @Override
    public void close() {
        this.clear();
        this.shader.close();
        // Whatever is still being built frees its memory here instead of on the graphics card.
        this.worker.execute(() -> {
            for (Built next = this.built.poll(); next != null; next = this.built.poll()) {
                if (next.data != null) {
                    next.data.close();
                }

                next.memory.close();
            }
        });
        this.worker.shutdown();
    }

    private record Built(Mesh mesh, MeshData data, ByteBufferBuilder memory) {
    }

    private static final class Mesh {
        private VertexBuffer buffer;
        private boolean ready;
        private boolean dropped;
        private long lastFrame;
        private int highest;

        private void close() {
            this.dropped = true;

            if (this.buffer != null) {
                this.buffer.close();
                this.buffer = null;
            }
        }
    }
}
