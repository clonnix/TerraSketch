package io.github.clonnix.terrasketch.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * One picture of the 3D view. The graphics card wants to know all places before anything is drawn, so everything is
 * collected here first.
 */
final class Drawing {
    private static final int FLOATS = 8;
    private static final int VIEW_BYTES = 96;

    private final Matrix4f transform;
    private final FrustumIntersection frustum;
    private final int fog;
    private final float fogStart;
    private final float fogEnd;
    private final List<Step> steps = new ArrayList<>();
    private int mostIndices;

    Drawing(Matrix4f transform, int fog, float fogStart, float fogEnd) {
        this.transform = transform;
        this.frustum = new FrustumIntersection(transform);
        this.fog = fog;
        this.fogStart = fogStart;
        this.fogEnd = fogEnd;
    }

    boolean canSee(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        return this.frustum.testAab(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** @param place where it is as seen from the eye, and then whatever else its shader wants to know */
    void add(RenderPipeline pipeline, Mesh mesh, float... place) {
        this.steps.add(new Step(pipeline, mesh, place));
        this.mostIndices = Math.max(this.mostIndices, mesh.indices());
    }

    void draw(Picture colors, Picture depth, int background, Picture mask) {
        int distance = Math.max(Gpu.uniformAlignment(), Math.max(VIEW_BYTES, FLOATS * Float.BYTES));
        ByteBuffer numbers = MemoryUtil.memCalloc((this.steps.size() + 1) * distance);

        this.transform.get(0, numbers);
        numbers.putFloat(64, red(this.fog)).putFloat(68, green(this.fog)).putFloat(72, blue(this.fog)).putFloat(76, 1.0F);
        numbers.putFloat(80, this.fogStart).putFloat(84, this.fogEnd);

        for (int i = 0; i < this.steps.size(); i++) {
            float[] place = this.steps.get(i).place;

            for (int j = 0; j < place.length; j++) {
                numbers.putFloat((i + 1) * distance + j * Float.BYTES, place[j]);
            }
        }

        RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        GpuBuffer indexBuffer = indices.getBuffer(this.mostIndices);

        try (GpuBuffer uniforms = RenderSystem.getDevice().createBuffer(() -> "TerraSketch places", GpuBuffer.USAGE_UNIFORM, numbers);
             RenderPass pass = Gpu.begin(colors.view(), depth.view(), red(background), green(background), blue(background))) {
            GpuBufferSlice view = uniforms.slice(0, VIEW_BYTES);
            RenderPipeline last = null;

            for (int i = 0; i < this.steps.size(); i++) {
                Step step = this.steps.get(i);

                if (step.pipeline != last) {
                    last = step.pipeline;
                    Gpu.use(pass, last);
                    pass.setUniform(Pipelines.VIEW, view);
                    pass.setIndexBuffer(indexBuffer, indices.type());

                    if (last != Pipelines.SKY) {
                        Gpu.useTexture(pass, Pipelines.BLOCK_TEXTURES, Gpu.blockTextures(),
                                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST, true));
                    }

                    if (last == Pipelines.DISTANT) {
                        Gpu.useTexture(pass, Pipelines.MASK, mask.view(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                    }
                }

                if (last != Pipelines.SKY) {
                    pass.setUniform(Pipelines.PLACE, uniforms.slice((long) (i + 1) * distance, FLOATS * Float.BYTES));
                }

                pass.setVertexBuffer(0, step.mesh.buffer().slice());
                pass.drawIndexed(step.mesh.indices(), 1, 0, 0, 0);
            }
        } finally {
            MemoryUtil.memFree(numbers);
        }
    }

    private static float red(int color) {
        return (color >> 16 & 0xFF) / 255.0F;
    }

    private static float green(int color) {
        return (color >> 8 & 0xFF) / 255.0F;
    }

    private static float blue(int color) {
        return (color & 0xFF) / 255.0F;
    }

    private record Step(RenderPipeline pipeline, Mesh mesh, float[] place) {
    }
}
