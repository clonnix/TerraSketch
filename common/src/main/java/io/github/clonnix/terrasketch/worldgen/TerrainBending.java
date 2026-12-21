package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.core.sketch.SketchField;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;

/** Puts a drawing into the formulas of a world. */
final class TerrainBending {
    private TerrainBending() {
    }

    /** @param natural the formulas of the same world, not compiled by any other mod */
    static void apply(RandomState random, NoiseRouter natural, NoiseGeneratorSettings settings, BiomeSource biomes, SketchField field) {
        BiomePoints points = new BiomePoints(biomes);
        int sea = settings.seaLevel();
        NoiseRouter bent = new NoiseRouter(
                natural.barrierNoise(), natural.fluidLevelFloodednessNoise(), natural.fluidLevelSpreadNoise(), natural.lavaNoise(),
                new SketchedClimate(natural.temperature(), field, points, BiomePoints.Number.TEMPERATURE, sea),
                new SketchedClimate(natural.vegetation(), field, points, BiomePoints.Number.HUMIDITY, sea),
                new SketchedClimate(natural.continents(), field, points, BiomePoints.Number.CONTINENTS, sea),
                new SketchedClimate(natural.erosion(), field, points, BiomePoints.Number.EROSION, sea),
                new ShiftedDensity(natural.depth(), field),
                new SketchedClimate(natural.ridges(), field, points, BiomePoints.Number.RIDGES, sea),
                new ShiftedDensity(natural.initialDensityWithoutJaggedness(), field),
                ShiftedDensity.insideCells(natural.finalDensity(), field),
                natural.veinToggle(), natural.veinRidged(), natural.veinGap());
        random.router = bent;
        random.sampler = sampler(bent, settings);
    }

    /** The numbers that biomes are chosen by, without caches that only work inside of a chunk. */
    static Climate.Sampler sampler(NoiseRouter router, NoiseGeneratorSettings settings) {
        DensityFunction.Visitor plain = function -> function instanceof DensityFunctions.MarkerOrMarked marker ? marker.wrapped() : function;
        return new Climate.Sampler(router.temperature().mapAll(plain), router.vegetation().mapAll(plain), router.continents().mapAll(plain),
                router.erosion().mapAll(plain), router.depth().mapAll(plain), router.ridges().mapAll(plain), settings.spawnTarget());
    }
}
