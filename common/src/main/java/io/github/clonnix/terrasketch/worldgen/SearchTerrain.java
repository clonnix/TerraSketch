package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseRouter;

/** A quick look at a seed: rough heights without small caves, read block by block instead of in whole cells. */
final class SearchTerrain implements SeedSearch.World {
    private static final int STEP = 16;

    private final DensityFunction density;
    private final Climate.Sampler climate;
    private final BiomeSource biomes;
    private final int minY;
    private final int maxY;

    /** @param biomes null when nobody asked for a biome, because looking those up takes time */
    SearchTerrain(NoiseRouter router, Climate.Sampler climate, BiomeSource biomes, int minY, int maxY) {
        this.density = PointReading.prepareRough(router.finalDensity());
        this.climate = climate;
        this.biomes = biomes;
        this.minY = minY;
        this.maxY = maxY;
    }

    @Override
    public int height(int x, int z) {
        for (int y = this.maxY - STEP; y > this.minY; y -= STEP) {
            if (this.isSolid(x, y, z)) {
                int solid = y;
                int air = y + STEP;

                while (air - solid > 2) {
                    int middle = (air + solid) / 2;

                    if (this.isSolid(x, middle, z)) {
                        solid = middle;
                    } else {
                        air = middle;
                    }
                }

                return solid;
            }
        }

        return this.minY;
    }

    private boolean isSolid(int x, int y, int z) {
        return this.density.compute(new DensityFunction.SinglePointContext(x, y, z)) > 0.0;
    }

    @Override
    public String biome(int x, int y, int z) {
        return this.biomes == null ? "" : this.biomes.getNoiseBiome(x >> 2, y >> 2, z >> 2, this.climate)
                .unwrapKey().map(key -> key.location().toString()).orElse("");
    }
}
