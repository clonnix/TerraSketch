package io.github.clonnix.terrasketch.preview;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** One chunk and its neighbors, as the game's block renderer wants to see them. Belongs to one thread. */
final class SnapshotLevel implements BlockAndTintGetter {
    private static final int BLEND = 2;
    private static final int TINTS = 18;
    private static final int UNKNOWN = 0;

    private final ChunkSnapshot[] chunks;
    private final int firstX;
    private final int firstZ;
    private final LevelHeightAccessor bounds;
    private final Map<ColorResolver, int[]> tints = new HashMap<>();

    /** @param chunks three rows of three chunks, starting in the north-west */
    SnapshotLevel(ChunkSnapshot[] chunks, LevelHeightAccessor bounds) {
        this.chunks = chunks;
        this.firstX = chunks[0].pos().x;
        this.firstZ = chunks[0].pos().z;
        this.bounds = bounds;
    }

    private ChunkSnapshot chunk(int x, int z) {
        int column = Math.clamp((x >> 4) - this.firstX, 0, 2);
        int row = Math.clamp((z >> 4) - this.firstZ, 0, 2);
        return this.chunks[row * 3 + column];
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return this.chunk(pos.getX(), pos.getZ()).block(pos.getX(), pos.getY(), pos.getZ());
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return this.getBlockState(pos).getFluidState();
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    @Override
    public float getShade(Direction direction, boolean shade) {
        if (!shade) {
            return 1.0F;
        }

        return switch (direction) {
            case DOWN -> 0.5F;
            case UP -> 1.0F;
            case NORTH, SOUTH -> 0.8F;
            case WEST, EAST -> 0.6F;
        };
    }

    @Override
    public int getBrightness(LightLayer layer, BlockPos pos) {
        return this.chunk(pos.getX(), pos.getZ()).light(layer, pos.getX(), pos.getY(), pos.getZ());
    }

    @Override
    public int getRawBrightness(BlockPos pos, int darkening) {
        return Math.max(this.getBrightness(LightLayer.BLOCK, pos), this.getBrightness(LightLayer.SKY, pos) - darkening);
    }

    @Override
    public LevelLightEngine getLightEngine() {
        throw new UnsupportedOperationException("The light was copied, there is no engine");
    }

    /** Blends the colors of nearby biomes. Remembered per column, because biomes hardly change with height. */
    @Override
    public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        int column = pos.getX() - ((this.firstX + 1) << 4) + 1;
        int row = pos.getZ() - ((this.firstZ + 1) << 4) + 1;

        if (column < 0 || row < 0 || column >= TINTS || row >= TINTS) {
            return this.blendTint(pos, resolver);
        }

        int[] known = this.tints.computeIfAbsent(resolver, key -> {
            int[] colors = new int[TINTS * TINTS];
            Arrays.fill(colors, UNKNOWN);
            return colors;
        });
        int index = row * TINTS + column;

        if (known[index] == UNKNOWN) {
            known[index] = 0xFF000000 | this.blendTint(pos, resolver);
        }

        return known[index];
    }

    private int blendTint(BlockPos pos, ColorResolver resolver) {
        int red = 0;
        int green = 0;
        int blue = 0;
        int count = 0;

        for (int x = pos.getX() - BLEND; x <= pos.getX() + BLEND; x++) {
            for (int z = pos.getZ() - BLEND; z <= pos.getZ() + BLEND; z++) {
                int color = resolver.getColor(this.chunk(x, z).biome(x, pos.getY(), z).value(), x, z);
                red += color >> 16 & 0xFF;
                green += color >> 8 & 0xFF;
                blue += color & 0xFF;
                count++;
            }
        }

        return red / count << 16 | green / count << 8 | blue / count;
    }

    @Override
    public int getHeight() {
        return this.bounds.getHeight();
    }

    @Override
    public int getMinBuildHeight() {
        return this.bounds.getMinBuildHeight();
    }
}
