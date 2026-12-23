package io.github.clonnix.terrasketch.platform;

import net.fabricmc.fabric.impl.biome.MultiNoiseSamplerHooks;
import net.minecraft.world.level.biome.Climate;

/** The few things that Fabric does in its own way. */
public final class PlatformHooks {
    public static final PlatformHooks INSTANCE = new PlatformHooks();

    private PlatformHooks() {
    }

    /** Fabric keeps the seed of a world next to its climate as well, for biomes of mods. */
    public void setSeed(Climate.Sampler climate, long seed) {
        ((MultiNoiseSamplerHooks) (Object) climate).fabric_setSeed(seed);
    }
}
