package io.github.clonnix.terrasketch.worldgen;

import com.mojang.datafixers.util.Pair;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Finds a climate for every biome that makes a generator choose exactly that biome. */
final class BiomePoints {
    private final BiomeSource source;
    private final Map<String, Optional<double[]>> known = new ConcurrentHashMap<>();

    BiomePoints(BiomeSource source) {
        this.source = source;
    }

    /** The climate in the order of {@link Number}, or null if this generator never makes the biome. */
    double[] find(String biome) {
        return this.known.computeIfAbsent(biome, key -> Optional.ofNullable(this.search(key))).orElse(null);
    }

    private double[] search(String id) {
        ResourceLocation name = ResourceLocation.tryParse(id);

        if (name == null || !(this.source instanceof MultiNoiseBiomeSource noise)) {
            return null;
        }

        double[] fallback = null;
        List<Pair<Climate.ParameterPoint, Holder<Biome>>> values = noise.parameters().values();

        for (Pair<Climate.ParameterPoint, Holder<Biome>> value : values) {
            if (!value.getSecond().is(name)) {
                continue;
            }

            Climate.ParameterPoint point = value.getFirst();
            double[] climate = {middle(point.temperature()), middle(point.humidity()), middle(point.continentalness()),
                    middle(point.erosion()), middle(point.weirdness())};
            Climate.TargetPoint target = Climate.target((float) climate[0], (float) climate[1], (float) climate[2],
                    (float) climate[3], middle(point.depth()), (float) climate[4]);

            if (noise.getNoiseBiome(target).is(name)) {
                return climate;
            }

            fallback = climate;
        }

        return fallback;
    }

    private static float middle(Climate.Parameter parameter) {
        return Climate.unquantizeCoord((parameter.min() + parameter.max()) / 2L);
    }

    enum Number {
        TEMPERATURE,
        HUMIDITY,
        CONTINENTS,
        EROSION,
        RIDGES
    }
}
