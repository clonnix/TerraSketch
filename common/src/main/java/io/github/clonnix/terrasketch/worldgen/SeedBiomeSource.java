package io.github.clonnix.terrasketch.worldgen;

import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.biome.BiomeSource;

/** The biomes of a seed that is only looked at. */
abstract class SeedBiomeSource extends BiomeSource {
    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        throw new UnsupportedOperationException("Only exists while seeds are searched");
    }
}
