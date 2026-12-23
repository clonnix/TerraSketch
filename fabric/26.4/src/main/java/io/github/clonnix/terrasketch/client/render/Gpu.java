package io.github.clonnix.terrasketch.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Vector4f;

import java.util.Optional;
import java.util.OptionalDouble;

/** The parts of the drawing library that are different in every version of the game. */
final class Gpu {
    private static final RenderPassLayout LAYOUT = RenderPassLayout.simple("TerraSketch 3D view", GpuFormat.RGBA8_UNORM, 1, GpuFormat.D32_FLOAT);

    private Gpu() {
    }

    static BindGroupLayout.Builder withTexture(BindGroupLayout.Builder builder, String name) {
        return builder.withUniform(name, UniformType.COMBINED_IMAGE_SAMPLER);
    }

    static ColorTargetState colors(Optional<BlendFunction> blend) {
        return new ColorTargetState(blend, ColorTargetState.WRITE_ALL);
    }

    static int uniformAlignment() {
        return RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
    }

    /** Starts with a single color everywhere, and nothing in front of it. */
    static RenderPass begin(GpuTextureView colors, GpuTextureView depth, float red, float green, float blue) {
        return RenderSystem.getDevice().createCommandEncoder().createRenderPass(() -> "TerraSketch 3D view", LAYOUT,
                colors, Optional.of(new Vector4f(red, green, blue, 1.0F)), depth, OptionalDouble.of(0.0));
    }

    static void use(RenderPass pass, RenderPipeline pipeline) {
        pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()));
    }

    static void useTexture(RenderPass pass, String name, GpuTextureView texture, GpuSampler sampler) {
        pass.setUniform(name, texture, sampler);
    }

    static GpuTextureView blockTextures() {
        return Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
    }
}
