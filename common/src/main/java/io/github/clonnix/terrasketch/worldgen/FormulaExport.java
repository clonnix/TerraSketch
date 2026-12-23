package io.github.clonnix.terrasketch.worldgen;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

/**
 * Writes the formulas of a generator down in the format of data packs, together with everything they refer to. The
 * native search reads them, so it works for any mod that builds its terrain out of formulas it knows.
 */
final class FormulaExport {
    private final RegistryAccess registries;
    private final DynamicOps<JsonElement> ops;
    private final NoiseGeneratorSettings settings;
    private final JsonObject functions = new JsonObject();
    private final JsonObject noises = new JsonObject();
    private final JsonObject fastNoises = new JsonObject();
    private final Set<String> seen = new HashSet<>();
    private final Deque<JsonElement> open = new ArrayDeque<>();

    private FormulaExport(RegistryAccess registries, NoiseGeneratorSettings settings) {
        this.registries = registries;
        this.ops = registries.createSerializationContext(JsonOps.INSTANCE);
        this.settings = settings;
    }

    static JsonObject export(NoiseRouter router, NoiseGeneratorSettings settings, RegistryAccess registries) {
        FormulaExport export = new FormulaExport(registries, settings);
        JsonObject roots = new JsonObject();
        roots.add("depth", export.write(router.depth()));
        roots.add("final_density", export.write(router.finalDensity()));
        roots.add("temperature", export.write(router.temperature()));
        roots.add("vegetation", export.write(router.vegetation()));
        roots.add("continents", export.write(router.continents()));
        roots.add("erosion", export.write(router.erosion()));
        roots.add("ridges", export.write(router.ridges()));
        export.follow();

        JsonObject result = new JsonObject();
        result.add("roots", roots);
        result.add("functions", export.functions);
        result.add("noises", export.noises);
        result.add("fast_noises", export.fastNoises);
        return result;
    }

    private JsonElement write(DensityFunction function) {
        // Mods can put a named formula directly inside of another one, which the game cannot write down.
        DensityFunction plain = function.mapAll(FormulaExport::withoutName);
        JsonElement json = DensityFunction.HOLDER_HELPER_CODEC.encodeStart(this.ops, plain).getOrThrow();
        this.open.add(json);
        return json;
    }

    private static DensityFunction withoutName(DensityFunction function) {
        DensityFunction found = function;

        while (found instanceof DensityFunctions.HolderHolder named) {
            found = named.function().value();
        }

        return found;
    }

    /** Adds everything that is mentioned by name, until nothing new is mentioned any more. */
    private void follow() {
        while (!this.open.isEmpty()) {
            JsonElement json = this.open.poll();

            if (json instanceof JsonObject object) {
                object.entrySet().forEach(entry -> this.open.add(entry.getValue()));
            } else if (json instanceof JsonArray array) {
                array.forEach(this.open::add);
            } else if (json.isJsonPrimitive() && json.getAsJsonPrimitive().isString()) {
                this.resolve(json.getAsString());
            }
        }
    }

    private void resolve(String name) {
        ResourceLocation id = ResourceLocation.tryParse(name);

        if (id == null || !this.seen.add(name)) {
            return;
        }

        this.registries.lookupOrThrow(Registries.DENSITY_FUNCTION).get(ResourceKey.create(Registries.DENSITY_FUNCTION, id))
                .ifPresent(holder -> this.functions.add(name, this.write(holder.value())));
        this.registries.lookupOrThrow(Registries.NOISE).get(ResourceKey.create(Registries.NOISE, id))
                .ifPresent(holder -> this.noises.add(name, this.describe(holder)));
        FastNoises.describe(this.registries, id).ifPresent(noise -> this.fastNoises.add(name, noise));
    }

    private JsonObject describe(Holder.Reference<NormalNoise.NoiseParameters> noise) {
        // Tectonic gives some noises the seed of another one, so this asks the game which name it really uses.
        Recorder recorder = new Recorder(this.settings.getRandomSource().newInstance(0L).forkPositional());
        Noises.instantiate(this.registries.lookupOrThrow(Registries.NOISE), recorder, noise.key());
        JsonObject json = new JsonObject();
        json.addProperty("seed_name", recorder.name);
        json.addProperty("first_octave", noise.value().firstOctave());
        JsonArray amplitudes = new JsonArray();
        noise.value().amplitudes().forEach((double amplitude) -> amplitudes.add(amplitude));
        json.add("amplitudes", amplitudes);
        return json;
    }

    /** Remembers for which name a random source was made. */
    private static final class Recorder implements PositionalRandomFactory {
        private final PositionalRandomFactory real;
        private String name;

        private Recorder(PositionalRandomFactory real) {
            this.real = real;
        }

        @Override
        public RandomSource fromHashOf(String name) {
            this.name = name;
            return this.real.fromHashOf(name);
        }

        @Override
        public RandomSource fromSeed(long seed) {
            return this.real.fromSeed(seed);
        }

        @Override
        public RandomSource at(int x, int y, int z) {
            return this.real.at(x, y, z);
        }

        @Override
        public void parityConfigString(StringBuilder builder) {
            this.real.parityConfigString(builder);
        }
    }
}
