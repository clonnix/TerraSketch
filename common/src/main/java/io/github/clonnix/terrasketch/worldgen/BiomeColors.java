package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.core.terrain.TerrainSampler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;

/** Picks a color for the ground of any biome. Reads the biome itself, so modded biomes work without a list. */
final class BiomeColors {
    private static final int SNOW = 0xF2F7FB;
    private static final int SAND = 0xDCCB95;
    private static final int TERRACOTTA = 0xBF6A3C;

    private BiomeColors() {
    }

    static int ground(Holder<Biome> holder, BlockPos pos, boolean underwater) {
        Biome biome = holder.value();

        if (underwater) {
            return biome.getWaterColor() & 0xFFFFFF;
        }

        if (biome.coldEnoughToSnow(pos)) {
            return SNOW;
        }

        if (holder.is(BiomeTags.IS_BADLANDS)) {
            return TERRACOTTA | TerrainSampler.KEEP_ON_CLIFFS;
        }

        if (holder.is(BiomeTags.IS_BEACH) || isNamed(holder, "desert") || isNamed(holder, "dune")) {
            return SAND;
        }

        if (holder.is(BiomeTags.IS_FOREST) || holder.is(BiomeTags.IS_TAIGA) || holder.is(BiomeTags.IS_JUNGLE)) {
            return darken(biome.getFoliageColor());
        }

        return biome.getGrassColor(pos.getX(), pos.getZ()) & 0xFFFFFF;
    }

    private static boolean isNamed(Holder<Biome> holder, String part) {
        return holder.unwrapKey().filter(key -> key.location().getPath().contains(part)).isPresent();
    }

    private static int darken(int color) {
        return (color >> 16 & 0xFF) * 7 / 8 << 16 | (color >> 8 & 0xFF) * 7 / 8 << 8 | (color & 0xFF) * 7 / 8;
    }
}
