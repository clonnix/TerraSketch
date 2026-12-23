package io.github.clonnix.terrasketch.preview;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.github.clonnix.terrasketch.platform.PlatformHooks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

import java.util.HashMap;
import java.util.Map;

/** Turns a chunk into triangles with the same code that the game uses for its own world. */
final class ChunkMesher {
    /** Caves further below the surface than this are left out, because nobody can see them from above. */
    private static final int DEPTH = 20;
    private static final int BUFFER_SIZE = 1 << 17;

    private final SnapshotLevel level;
    private final ChunkSnapshot chunk;
    private final Map<RenderType, ByteBufferBuilder> memory = new HashMap<>();
    private final Map<RenderType, BufferBuilder> builders = new HashMap<>();

    private ChunkMesher(SnapshotLevel level, ChunkSnapshot chunk) {
        this.level = level;
        this.chunk = chunk;
    }

    /** Has to be called on the render thread before anything is built. */
    static void prepare() {
        // The game only does this once a world is opened. Without it, leaves have no holes.
        ItemBlockRenderTypes.setFancy(Minecraft.useFancyGraphics());
    }

    static BuiltChunk build(SnapshotLevel level, ChunkSnapshot[] chunks) {
        int lowest = Integer.MAX_VALUE;

        for (ChunkSnapshot chunk : chunks) {
            lowest = Math.min(lowest, chunk.lowestSurface());
        }

        ChunkMesher mesher = new ChunkMesher(level, chunks[4]);

        try {
            return mesher.build(Math.max(level.getMinBuildHeight(), lowest - DEPTH));
        } catch (RuntimeException | Error error) {
            mesher.memory.values().forEach(ByteBufferBuilder::close);
            throw error;
        }
    }

    private BuiltChunk build(int bottom) {
        BlockRenderDispatcher renderer = Minecraft.getInstance().getBlockRenderer();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        RandomSource random = RandomSource.create();
        PoseStack pose = new PoseStack();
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
                    VertexConsumer buffer = new RaisedVertices(this.buffer(ItemBlockRenderTypes.getRenderLayer(fluid)), y & ~15);
                    renderer.renderLiquid(pos, this.level, buffer, state, fluid);
                }

                if (state.getRenderShape() == RenderShape.MODEL) {
                    pose.pushPose();
                    pose.translate(x, y, z);
                    PlatformHooks.INSTANCE.renderBlock(renderer, state, pos, this.level, pose, this::buffer, random);
                    pose.popPose();
                }
            }
        }

        Map<RenderType, MeshData> layers = new HashMap<>();

        this.builders.forEach((type, builder) -> {
            MeshData mesh = builder.build();

            if (mesh != null) {
                layers.put(type, mesh);
            }
        });

        return new BuiltChunk(this.chunk.pos(), layers, this.memory.values(), bottom, this.chunk.highestBlock() + 1);
    }

    private VertexConsumer buffer(RenderType type) {
        return this.builders.computeIfAbsent(type, key -> new BufferBuilder(
                this.memory.computeIfAbsent(key, other -> new ByteBufferBuilder(BUFFER_SIZE)),
                VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK));
    }

    /** Moves everything up by a number of blocks. */
    private record RaisedVertices(VertexConsumer target, int offset) implements VertexConsumer {
        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            this.target.addVertex(x, y + this.offset, z);
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            this.target.setColor(red, green, blue, alpha);
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            this.target.setUv(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            this.target.setUv1(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            this.target.setUv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            this.target.setNormal(x, y, z);
            return this;
        }
    }
}
