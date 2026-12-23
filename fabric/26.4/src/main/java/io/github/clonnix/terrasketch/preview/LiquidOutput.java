package io.github.clonnix.terrasketch.preview;

import io.github.clonnix.terrasketch.client.render.Daylight;
import io.github.clonnix.terrasketch.client.render.Vertices;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.joml.Vector3fc;

import java.util.function.Function;

/** Takes liquids from the game. */
final class LiquidOutput implements FluidRenderer.Output {
    private final Function<ChunkSectionLayer, Vertices> targets;
    private int height;

    LiquidOutput(Function<ChunkSectionLayer, Vertices> targets) {
        this.targets = targets;
    }

    /** Everything that follows is this many blocks higher. */
    void setHeight(int height) {
        this.height = height;
    }

    /** Has to be called after the last corner. */
    void finish() {
    }

    @Override
    public void put(ChunkSectionLayer layer, float x, float y, float z, BakedQuad quad, int tint, int brightness, int light) {
        Vertices target = this.targets.apply(layer);
        int color = Daylight.shine(QuadColors.shade(tint, brightness & 0xFF), light);

        for (int i = 0; i < 4; i++) {
            Vector3fc corner = quad.position(i);
            long uv = quad.packedUV(i);
            target.add(x + corner.x(), y + this.height + corner.y(), z + corner.z(), color, UVPair.unpackU(uv), UVPair.unpackV(uv));
        }
    }
}
