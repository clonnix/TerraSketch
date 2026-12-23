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
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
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
    private static final DfRewriteRule WITH_NAMES = new DfRewriteRule() {
        @Override
        public DensityFunction rewrite(DensityFunction function) {
            DensityFunction changed = Lithostitched.withChanges(function);

            if (changed != null) {
                return this.rewrite(changed);
            }

            DensityFunction game = Tectonic.withGameNoise(function);
            return !(function instanceof DensityFunctions.HolderHolder named) ? (game == null ? function : game).rewriteChildren(this)
                    : named.function().unwrapKey().isPresent() ? function : this.rewrite(named.function().value());
        }
    };

    private final RegistryAccess registries;
    private final DynamicOps<JsonElement> ops;
    private final JsonObject functions = new JsonObject();
    private final JsonObject noises = new JsonObject();
    private final Set<String> seen = new HashSet<>();
    private final Deque<JsonElement> open = new ArrayDeque<>();

    private FormulaExport(RegistryAccess registries) {
        this.registries = registries;
        this.ops = registries.createSerializationContext(JsonOps.INSTANCE);
    }

    static JsonObject export(NoiseRouter router, RegistryAccess registries) {
        FormulaExport export = new FormulaExport(registries);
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
        return result;
    }

    private JsonElement write(DensityFunction function) {
        // Mods can put a named formula directly inside of another one, which the game cannot write down.
        DensityFunction plain = WITH_NAMES.rewrite(function);
        JsonElement json = DensityFunction.CODEC.encodeStart(this.ops, plain).getOrThrow();
        this.open.add(json);
        return json;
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
        Identifier id = Identifier.tryParse(name);

        if (id == null || !this.seen.add(name)) {
            return;
        }

        this.registries.lookupOrThrow(Registries.DENSITY_FUNCTION).get(ResourceKey.create(Registries.DENSITY_FUNCTION, id))
                .ifPresent(holder -> this.functions.add(name, this.write(holder.value())));
        this.registries.lookupOrThrow(Registries.NOISE).get(ResourceKey.create(Registries.NOISE, id))
                .ifPresent(holder -> this.noises.add(name, this.describe(holder)));
    }

    private JsonObject describe(Holder.Reference<NormalNoise> noise) {
        // Tectonic gives some noises the seed of another one, so this asks the game which name it really uses.
        Recorder recorder = new Recorder(WorldgenRandom.Algorithm.XOROSHIRO.newInstance(0L).forkPositional());
        Noises.instantiate(this.registries.lookupOrThrow(Registries.NOISE), recorder, noise.key());
        JsonObject json = NormalNoise.DIRECT_CODEC.encodeStart(this.ops, noise.value()).getOrThrow().getAsJsonObject();
        json.addProperty("seed_name", recorder.name);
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
