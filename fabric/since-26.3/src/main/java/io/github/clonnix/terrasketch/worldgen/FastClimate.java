package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.core.fast.FastGenerator;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

/** Lets the game choose biomes from numbers that were calculated outside of it. Used by one thread. */
final class FastClimate {
    private final FastGenerator.World world;
    private final long seed;
    private final float[] values = new float[6];
    private int x;
    private int y;
    private int z;
    private boolean known;

    FastClimate(FastGenerator.World world, long seed) {
        this.world = world;
        this.seed = seed;
    }

    /** All six are calculated together, because the game always asks for all of them. */
    private float get(int number, int x, int y, int z) {
        if (!this.known || this.x != x || this.y != y || this.z != z) {
            this.world.climate(this.seed, x, y, z, this.values);
            this.x = x;
            this.y = y;
            this.z = z;
            this.known = true;
        }

        return this.values[number];
    }

    /** One of the numbers, in the shape that the game expects. */
    DensitySampler.Bound value(int number) {
        return new DensitySampler() {
            @Override
            public void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
                DensitySampler.sampleVolumeNaive(context, output, volume, this);
            }

            @Override
            public float sampleValue(SamplerContext context, int x, int y, int z) {
                return FastClimate.this.get(number, x, y, z);
            }
        }.bind(SamplerContext.EMPTY_UNCACHED);
    }
}
