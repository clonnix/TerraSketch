package io.github.clonnix.terrasketch.platform;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ServiceLoader;
import java.util.function.Function;

/** The few things that every mod loader does in its own way. */
public interface PlatformHooks {
    PlatformHooks INSTANCE = ServiceLoader.load(PlatformHooks.class, PlatformHooks.class.getClassLoader()).findFirst()
            .orElseThrow(() -> new IllegalStateException("TerraSketch has no support for this mod loader"));

    /** Lets other mods prepare a server before its worlds are created. Many terrain mods do their work here. */
    void onServerAboutToStart(MinecraftServer server);

    /** Tells other mods that the worlds of a server exist now. */
    void onServerStarting(MinecraftServer server);

    /** Some loaders keep the seed of a world next to its climate as well. */
    default void setSeed(Climate.Sampler climate, long seed) {
    }

    /** Draws a block into the buffer of every render type that its model uses. */
    void renderBlock(BlockRenderDispatcher renderer, BlockState state, BlockPos pos, BlockAndTintGetter level,
                     PoseStack pose, Function<RenderType, VertexConsumer> buffers, RandomSource random);
}
