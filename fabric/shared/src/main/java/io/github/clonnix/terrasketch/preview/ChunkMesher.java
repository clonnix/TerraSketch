package io.github.clonnix.terrasketch.preview;

import com.mojang.blaze3d.vertex.QuadInstance;
import io.github.clonnix.terrasketch.client.render.Daylight;
import io.github.clonnix.terrasketch.client.render.Vertices;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.joml.Vector3fc;

/** Turns a chunk into triangles with the same code that the game uses for its own world. */
final class ChunkMesher {
    /** Caves further below the surface than this are left out, because nobody can see them from above. */
    private static final int DEPTH = 20;
    private static final int BUFFER_SIZE = 1 << 17;

    private final SnapshotLevel level;
    private final ChunkSnapshot chunk;
    private final Vertices solid = new Vertices(BUFFER_SIZE);
    private final Vertices translucent = new Vertices(BUFFER_SIZE);

    private ChunkMesher(SnapshotLevel level, ChunkSnapshot chunk) {
        this.level = level;
        this.chunk = chunk;
    }

    /** Has to be called on the render thread before anything is built. */
    static void prepare() {
    }

    static BuiltChunk build(SnapshotLevel level, ChunkSnapshot[] chunks) {
        int lowest = Integer.MAX_VALUE;

        for (ChunkSnapshot chunk : chunks) {
            lowest = Math.min(lowest, chunk.lowestSurface());
        }

        ChunkMesher mesher = new ChunkMesher(level, chunks[4]);

        try {
            return mesher.build(Math.max(level.getMinY(), lowest - DEPTH));
        } catch (RuntimeException | Error error) {
            mesher.solid.close();
            mesher.translucent.close();
            throw error;
        }
    }

    private BuiltChunk build(int bottom) {
        Minecraft minecraft = Minecraft.getInstance();
        BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
        boolean fancyLeaves = minecraft.options.cutoutLeaves().get();
        ModelBlockRenderer blocks = new ModelBlockRenderer(true, true, minecraft.getBlockColors());
        FluidRenderer liquids = new FluidRenderer(minecraft.getModelManager().getFluidStateModelSet());
        LiquidOutput liquidOutput = new LiquidOutput(this::vertices);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int startX = this.chunk.pos().getMinBlockX();
        int startZ = this.chunk.pos().getMinBlockZ();

        for (int y = bottom; y <= this.chunk.highestBlock(); y++) {
            for (int i = 0; i < 256; i++) {
                int x = i & 15;
                int z = i >> 4;
                BlockState state = this.chunk.block(x, y, z);

                if (state.isAir()) {
                    continue;
                }

                pos.set(startX + x, y, startZ + z);
                FluidState fluid = state.getFluidState();

                if (!fluid.isEmpty()) {
                    // The game writes liquids relative to a section of 16 blocks.
                    liquidOutput.setHeight(y & ~15);
                    liquids.tesselate(this.level, pos, liquidOutput, state, fluid);
                }

                if (state.getRenderShape() == RenderShape.MODEL) {
                    boolean opaque = ModelBlockRenderer.forceOpaque(fancyLeaves, state);
                    blocks.tesselateBlock((quadX, quadY, quadZ, quad, instance) -> this.addQuad(opaque, quadX, quadY, quadZ, quad, instance),
                            x, y, z, this.level, pos, state, models.get(state), state.getSeed(pos));
                }
            }
        }

        liquidOutput.finish();
        return new BuiltChunk(this.chunk.pos(), this.solid, this.translucent, bottom, this.chunk.highestBlock() + 1);
    }

    private Vertices vertices(ChunkSectionLayer layer) {
        return layer == ChunkSectionLayer.TRANSLUCENT ? this.translucent : this.solid;
    }

    private void addQuad(boolean opaque, float x, float y, float z, BakedQuad quad, QuadInstance instance) {
        Vertices target = opaque ? this.solid : this.vertices(quad.materialInfo().layer());

        for (int i = 0; i < 4; i++) {
            Vector3fc corner = quad.position(i);
            long uv = quad.packedUV(i);
            int color = Daylight.shine(QuadColors.of(instance, i), instance.getLightCoordsWithEmission(i, quad.materialInfo().lightEmission()));
            target.add(x + corner.x(), y + corner.y(), z + corner.z(), color, UVPair.unpackU(uv), UVPair.unpackV(uv));
        }
    }
}
