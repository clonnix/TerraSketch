package io.github.clonnix.terrasketch.neoforge;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.clonnix.terrasketch.platform.PlatformHooks;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.util.function.Function;

/** Found by name, see META-INF/services. */
public final class NeoForgeHooks implements PlatformHooks {
    @Override
    public void onServerAboutToStart(MinecraftServer server) {
        ServerLifecycleHooks.handleServerAboutToStart(server);
    }

    @Override
    public void onServerStarting(MinecraftServer server) {
        ServerLifecycleHooks.handleServerStarting(server);
    }

    @Override
    public void renderBlock(BlockRenderDispatcher renderer, BlockState state, BlockPos pos, BlockAndTintGetter level,
                            PoseStack pose, Function<RenderType, VertexConsumer> buffers, RandomSource random) {
        BakedModel model = renderer.getBlockModel(state);
        ModelData data = model.getModelData(level, pos, state, ModelData.EMPTY);
        random.setSeed(state.getSeed(pos));

        for (RenderType type : model.getRenderTypes(state, random, data)) {
            renderer.renderBatched(state, pos, level, pose, buffers.apply(type), true, random, data, type);
        }
    }
}
