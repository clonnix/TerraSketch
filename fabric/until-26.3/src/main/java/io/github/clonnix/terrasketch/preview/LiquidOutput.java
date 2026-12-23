package io.github.clonnix.terrasketch.preview;

import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.clonnix.terrasketch.client.render.Daylight;
import io.github.clonnix.terrasketch.client.render.Vertices;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

import java.util.function.Function;

/** Takes liquids from the game, one part of a corner after the other. */
final class LiquidOutput implements FluidRenderer.Output, VertexConsumer {
    private final Function<ChunkSectionLayer, Vertices> targets;
    private Vertices target;
    private boolean open;
    private int height;
    private float x;
    private float y;
    private float z;
    private int color;
    private float u;
    private float v;
    private int light;

    LiquidOutput(Function<ChunkSectionLayer, Vertices> targets) {
        this.targets = targets;
    }

    /** Everything that follows is this many blocks higher. */
    void setHeight(int height) {
        this.finish();
        this.height = height;
    }

    /** Has to be called after the last corner. */
    void finish() {
        if (this.open) {
            this.open = false;
            this.target.add(this.x, this.y, this.z, Daylight.shine(this.color, this.light), this.u, this.v);
        }
    }

    @Override
    public VertexConsumer getBuilder(ChunkSectionLayer layer) {
        this.finish();
        this.target = this.targets.apply(layer);
        return this;
    }

    @Override
    public VertexConsumer addVertex(float x, float y, float z) {
        this.finish();
        this.open = true;
        this.x = x;
        this.y = y + this.height;
        this.z = z;
        return this;
    }

    @Override
    public VertexConsumer setColor(int red, int green, int blue, int alpha) {
        return this.setColor(alpha << 24 | red << 16 | green << 8 | blue);
    }

    @Override
    public VertexConsumer setColor(int color) {
        this.color = color;
        return this;
    }

    @Override
    public VertexConsumer setUv(float u, float v) {
        this.u = u;
        this.v = v;
        return this;
    }

    @Override
    public VertexConsumer setUv1(int u, int v) {
        return this;
    }

    @Override
    public VertexConsumer setUv2(int u, int v) {
        this.light = v << 16 | u;
        return this;
    }

    /** Only exists since 26.3. */
    public VertexConsumer setUv3(float u, float v) {
        return this;
    }

    @Override
    public VertexConsumer setNormal(float x, float y, float z) {
        return this;
    }

    @Override
    public VertexConsumer setLineWidth(float width) {
        return this;
    }
}
