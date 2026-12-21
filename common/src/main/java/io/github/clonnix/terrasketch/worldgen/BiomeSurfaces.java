package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.core.terrain.Ground;
import io.github.clonnix.terrasketch.core.terrain.Surface;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;

/** Guesses the surface of any biome from the biome itself, so modded biomes work without a list. */
final class BiomeSurfaces {
    private static final String[] SANDY = {"desert", "dune", "beach", "sand"};
    private static final String[] STONY = {"stony", "stone", "rock", "gravel", "basalt", "volcan"};
    private static final String[] WOODED = {"forest", "wood", "taiga", "jungle", "grove", "orchard", "pine", "redwood", "swamp", "mangrove", "bayou"};
    private static final String[] CONIFERS = {"taiga", "pine", "spruce", "conifer", "redwood", "grove", "boreal", "fir"};

    private BiomeSurfaces() {
    }

    static long of(Holder<Biome> holder, BlockPos pos, boolean underwater) {
        Biome biome = holder.value();

        if (underwater) {
            return Surface.of(Ground.WATER, biome.getWaterColor());
        }

        String name = holder.unwrapKey().map(key -> key.location().getPath()).orElse("");
        long surface = ground(holder, biome, name, pos);

        if (holder.is(BiomeTags.IS_FOREST) || holder.is(BiomeTags.IS_TAIGA) || holder.is(BiomeTags.IS_JUNGLE)
                || contains(name, WOODED)) {
            surface = Surface.withTrees(surface, biome.getFoliageColor(), contains(name, CONIFERS));
        }

        return surface;
    }

    private static long ground(Holder<Biome> holder, Biome biome, String name, BlockPos pos) {
        if (biome.coldEnoughToSnow(pos)) {
            return Surface.of(Ground.SNOW, 0xFFFFFF);
        }

        if (holder.is(BiomeTags.IS_BADLANDS)) {
            return Surface.of(Ground.TERRACOTTA, 0xFFFFFF);
        }

        if (holder.is(BiomeTags.IS_BEACH) || contains(name, SANDY)) {
            return Surface.of(contains(name, STONY) ? Ground.STONE : Ground.SAND, 0xFFFFFF);
        }

        if (contains(name, STONY)) {
            return Surface.of(Ground.STONE, 0xFFFFFF);
        }

        return Surface.of(Ground.GRASS, biome.getGrassColor(pos.getX(), pos.getZ()));
    }

    private static boolean contains(String name, String[] parts) {
        for (String part : parts) {
            if (name.contains(part)) {
                return true;
            }
        }

        return false;
    }
}
