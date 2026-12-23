package io.github.clonnix.terrasketch.worldgen;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

/** The biomes of a seed that is only looked at. */
abstract class SeedBiomeSource extends BiomeSource {
    public abstract Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler climate);

    @Override
    public BiomeResolver createResolver(Climate.Sampler climate) {
        return (x, y, z) -> this.getNoiseBiome(x, y, z, climate);
    }

    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        throw new UnsupportedOperationException("Only exists while seeds are searched");
    }
}
