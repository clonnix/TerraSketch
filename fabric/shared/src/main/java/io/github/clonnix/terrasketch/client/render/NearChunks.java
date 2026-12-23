package io.github.clonnix.terrasketch.client.render;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.preview.BuiltChunk;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Draws real chunks. Only used on the render thread. */
final class NearChunks implements AutoCloseable {
    private final Map<ChunkPos, Chunk> chunks = new HashMap<>();

    Iterable<ChunkPos> positions() {
        return this.chunks.keySet();
    }

    int size() {
        return this.chunks.size();
    }

    /** Sends a chunk to the graphics card and frees its memory. */
    void add(BuiltChunk chunk) {
        try (chunk) {
            Chunk old = this.chunks.put(chunk.pos(), new Chunk(chunk.pos(), upload(chunk.solid()), upload(chunk.translucent()), chunk.bottom(), chunk.top()));

            if (old != null) {
                old.close();
            }
        }
    }

    private static Mesh upload(Vertices vertices) {
        return vertices.isEmpty() ? null : new Mesh("TerraSketch chunk", vertices);
    }

    boolean remove(ChunkPos pos) {
        Chunk chunk = this.chunks.remove(pos);

        if (chunk != null) {
            chunk.close();
        }

        return chunk != null;
    }

    void clear() {
        this.chunks.values().forEach(Chunk::close);
        this.chunks.clear();
    }

    void draw(Drawing drawing, Camera camera) {
        List<Chunk> visible = new ArrayList<>();

        for (Chunk chunk : this.chunks.values()) {
            float x = (float) (chunk.pos.getMinBlockX() - camera.x());
            float z = (float) (chunk.pos.getMinBlockZ() - camera.z());

            if (drawing.canSee(x, (float) (chunk.bottom - camera.y()), z, x + 16.0F, (float) (chunk.top - camera.y()), z + 16.0F)) {
                visible.add(chunk);
            }
        }

        // The farthest first, so water and glass blend with what is behind them.
        visible.sort(Comparator.comparingDouble(chunk -> -distance(chunk.pos, camera)));
        visible.forEach(chunk -> add(drawing, Pipelines.SOLID, chunk, chunk.solid, camera));
        visible.forEach(chunk -> add(drawing, Pipelines.TRANSLUCENT, chunk, chunk.translucent, camera));
    }

    private static void add(Drawing drawing, RenderPipeline pipeline, Chunk chunk, Mesh mesh, Camera camera) {
        if (mesh != null) {
            drawing.add(pipeline, mesh, (float) (chunk.pos.getMinBlockX() - camera.x()), (float) -camera.y(), (float) (chunk.pos.getMinBlockZ() - camera.z()));
        }
    }

    private static double distance(ChunkPos pos, Camera camera) {
        double x = pos.getMinBlockX() + 8 - camera.x();
        double z = pos.getMinBlockZ() + 8 - camera.z();
        return x * x + z * z;
    }

    @Override
    public void close() {
        this.clear();
    }

    /** The meshes are null when there is nothing to draw. */
    private record Chunk(ChunkPos pos, Mesh solid, Mesh translucent, int bottom, int top) {
        private void close() {
            if (this.solid != null) {
                this.solid.close();
            }

            if (this.translucent != null) {
                this.translucent.close();
            }
        }
    }
}
