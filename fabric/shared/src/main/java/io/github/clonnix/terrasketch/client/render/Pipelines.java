package io.github.clonnix.terrasketch.client.render;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.clonnix.terrasketch.TerraSketch;

import java.util.Optional;

/**
 * The ways in which the 3D view draws something. It has its own shaders, because those of the game are different in
 * every version. Depth goes from one at the eye to zero far away, which is much more exact over long distances.
 */
final class Pipelines {
    /** For the whole picture: see {@link WorldRenderer}. */
    static final String VIEW = "View";
    /** For every mesh: where it is. */
    static final String PLACE = "Place";
    static final String BLOCK_TEXTURES = "Blocks";
    static final String MASK = "Mask";

    private static final VertexFormat NEAR = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("Color", GpuFormat.RGBA8_UNORM)
            .addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .build();
    private static final VertexFormat FAR = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("Color", GpuFormat.RGBA8_UNORM)
            .addAttribute("Sprite", GpuFormat.RG16_UINT)
            .addAttribute("Normal", GpuFormat.RGBA8_SNORM)
            .build();

    static final RenderPipeline SKY = pipeline("sky", NEAR, false)
            .withBindGroupLayout(BindGroupLayout.builder().withUniform(VIEW, UniformType.UNIFORM_BUFFER).build())
            .build();
    static final RenderPipeline SOLID = blocks("blocks").build();
    static final RenderPipeline TRANSLUCENT = blocks("translucent_blocks")
            .withColorTargetState(Gpu.colors(Optional.of(BlendFunction.TRANSLUCENT)))
            .withShaderDefine("TRANSLUCENT")
            .build();
    static final RenderPipeline DISTANT = pipeline("distant_terrain", FAR, true)
            .withBindGroupLayout(Gpu.withTexture(Gpu.withTexture(places(), BLOCK_TEXTURES), MASK).build())
            .build();

    private Pipelines() {
    }

    private static BindGroupLayout.Builder places() {
        return BindGroupLayout.builder().withUniform(VIEW, UniformType.UNIFORM_BUFFER).withUniform(PLACE, UniformType.UNIFORM_BUFFER);
    }

    private static RenderPipeline.Builder blocks(String name) {
        return pipeline(name, NEAR, true)
                .withVertexShader(TerraSketch.id("core/blocks"))
                .withFragmentShader(TerraSketch.id("core/blocks"))
                .withBindGroupLayout(Gpu.withTexture(places(), BLOCK_TEXTURES).build());
    }

    private static RenderPipeline.Builder pipeline(String name, VertexFormat format, boolean solid) {
        return RenderPipeline.builder()
                .withLocation(TerraSketch.id("pipeline/" + name))
                .withVertexShader(TerraSketch.id("core/" + name))
                .withFragmentShader(TerraSketch.id("core/" + name))
                .withVertexBinding(0, format)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .withColorTargetState(Gpu.colors(Optional.empty()))
                .withDepthStencilState(new DepthStencilState(solid ? CompareOp.GREATER_THAN_OR_EQUAL : CompareOp.ALWAYS_PASS, solid))
                .withCull(solid);
    }
}
