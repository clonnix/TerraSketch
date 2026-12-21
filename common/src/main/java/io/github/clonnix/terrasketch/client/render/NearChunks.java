package io.github.clonnix.terrasketch.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.preview.BuiltChunk;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.world.level.ChunkPos;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Draws real chunks, with the game's own shaders. Only used on the render thread. */
final class NearChunks implements AutoCloseable {
    private static final int LIGHT_SAMPLER = 2;

    private final Map<ChunkPos, Mesh> chunks = new HashMap<>();
    private final Daylight daylight = new Daylight();

    Iterable<ChunkPos> positions() {
        return this.chunks.keySet();
    }

    int size() {
        return this.chunks.size();
    }

    /** Sends a chunk to the graphics card and frees its memory. */
    void add(BuiltChunk chunk) {
        try (chunk) {
            Map<RenderType, VertexBuffer> layers = new HashMap<>();

            chunk.layers().forEach((type, data) -> {
                VertexBuffer buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
                buffer.bind();
                buffer.upload(data);
                layers.put(type, buffer);
            });
            VertexBuffer.unbind();

            Mesh old = this.chunks.put(chunk.pos(), new Mesh(chunk.pos(), layers, chunk.bottom(), chunk.top()));

            if (old != null) {
                old.close();
            }
        }
    }

    boolean remove(ChunkPos pos) {
        Mesh mesh = this.chunks.remove(pos);

        if (mesh != null) {
            mesh.close();
        }

        return mesh != null;
    }

    void clear() {
        this.chunks.values().forEach(Mesh::close);
        this.chunks.clear();
    }

    void draw(Camera camera, Matrix4f view, Matrix4f projection) {
        FrustumIntersection frustum = new FrustumIntersection(new Matrix4f(projection).mul(view));
        List<Mesh> visible = new ArrayList<>();

        for (Mesh mesh : this.chunks.values()) {
            float x = (float) (mesh.pos.getMinBlockX() - camera.x());
            float z = (float) (mesh.pos.getMinBlockZ() - camera.z());

            if (frustum.testAab(x, (float) (mesh.bottom - camera.y()), z, x + 16.0F, (float) (mesh.top - camera.y()), z + 16.0F)) {
                visible.add(mesh);
            }
        }

        // The farthest first, so water and glass blend with what is behind them.
        visible.sort(Comparator.comparingDouble(mesh -> -distance(mesh.pos, camera)));

        for (RenderType type : RenderType.chunkBufferLayers()) {
            this.drawLayer(type, visible, camera, view, projection);
        }

        RenderSystem.disableBlend();
        RenderSystem.defaultBlendFunc();
        VertexBuffer.unbind();
    }

    private void drawLayer(RenderType type, List<Mesh> visible, Camera camera, Matrix4f view, Matrix4f projection) {
        ShaderInstance shader = shader(type);

        if (shader == null) {
            return;
        }

        if (type == RenderType.translucent() || type == RenderType.tripwire()) {
            RenderSystem.enableBlend();
            RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                    GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        } else {
            RenderSystem.disableBlend();
        }

        Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).setFilter(false, type != RenderType.cutout());
        RenderSystem.setShaderTexture(0, TextureAtlas.LOCATION_BLOCKS);
        RenderSystem.setShaderTexture(LIGHT_SAMPLER, this.daylight.texture());
        shader.setDefaultUniforms(VertexFormat.Mode.QUADS, view, projection, Minecraft.getInstance().getWindow());
        shader.apply();

        for (Mesh mesh : visible) {
            VertexBuffer buffer = mesh.layers.get(type);

            if (buffer == null) {
                continue;
            }

            if (shader.CHUNK_OFFSET != null) {
                shader.CHUNK_OFFSET.set((float) (mesh.pos.getMinBlockX() - camera.x()), (float) -camera.y(),
                        (float) (mesh.pos.getMinBlockZ() - camera.z()));
                shader.CHUNK_OFFSET.upload();
            }

            buffer.bind();
            buffer.draw();
        }

        if (shader.CHUNK_OFFSET != null) {
            shader.CHUNK_OFFSET.set(0.0F, 0.0F, 0.0F);
        }

        shader.clear();
    }

    private static ShaderInstance shader(RenderType type) {
        if (type == RenderType.solid()) {
            return GameRenderer.getRendertypeSolidShader();
        } else if (type == RenderType.cutoutMipped()) {
            return GameRenderer.getRendertypeCutoutMippedShader();
        } else if (type == RenderType.translucent()) {
            return GameRenderer.getRendertypeTranslucentShader();
        } else if (type == RenderType.tripwire()) {
            return GameRenderer.getRendertypeTripwireShader();
        } else {
            return GameRenderer.getRendertypeCutoutShader();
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
        this.daylight.close();
    }

    private record Mesh(ChunkPos pos, Map<RenderType, VertexBuffer> layers, int bottom, int top) {
        private void close() {
            this.layers.values().forEach(VertexBuffer::close);
        }
    }
}
