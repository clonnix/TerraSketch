package io.github.clonnix.terrasketch.worldgen;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.MapCodec;
import io.github.clonnix.terrasketch.TerraSketch;
import net.minecraft.core.Holder;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Mods can replace biomes through the Lithostitched library, at places that noise decides. That noise belongs to the
 * seed of the running world. This makes one copy of all those rules, with noise that follows whichever seed is being
 * searched by the current thread.
 */
final class SeededInjectors implements SeededBiomes {
    private static final String INJECTOR = "dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.InjectorBiomeSource";

    private final BiomeSource original;
    private final SeededBiomes base;
    private final BiomeSource copy;
    private int rules;
    private final ThreadLocal<Source> current = new ThreadLocal<>();
    private final Map<DensityFunction, FollowingNoise> noises = new HashMap<>();

    private SeededInjectors(BiomeSource original, SeededBiomes base) throws ReflectiveOperationException {
        this.original = original;
        this.base = base;
        this.copy = (BiomeSource) original.getClass().getMethod("clone").invoke(original);

        BiomeResolver resolver = (x, y, z, climate) -> this.current.get().base.getNoiseBiome(x, y, z, climate);
        original.getClass().getField("baseResolver").set(this.copy, resolver);
        this.copyRules();
        this.copyRegions();
        TerraSketch.LOGGER.info("Following {} biome rules from Lithostitched with {} noises", this.rules, this.noises.size());
    }

    static boolean isNeeded(BiomeSource source) {
        return source.getClass().getName().equals(INJECTOR);
    }

    /** The biomes below the rules. */
    static BiomeSource unwrap(BiomeSource source) {
        try {
            return (BiomeSource) source.getClass().getMethod("directDelegate").invoke(source);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("This version of Lithostitched is not supported", error);
        }
    }

    static SeededInjectors create(BiomeSource source, SeededBiomes base) {
        try {
            return new SeededInjectors(source, base);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("This version of Lithostitched is not supported", error);
        }
    }

    private void copyRules() throws ReflectiveOperationException {
        Field field = field(this.original.getClass(), "injectorsByType");
        Map<Object, List<Object>> rules = new HashMap<>();

        for (Map.Entry<?, ?> entry : ((Map<?, ?>) field.get(this.original)).entrySet()) {
            List<Object> copies = new ArrayList<>();

            for (Object rule : (List<?>) entry.getValue()) {
                copies.add(this.copyRule(rule));
                this.rules++;
            }

            rules.put(entry.getKey(), copies);
        }

        field.set(this.copy, rules);
    }

    private Object copyRule(Object rule) throws ReflectiveOperationException {
        RecordComponent[] components = rule.getClass().getRecordComponents();
        Class<?>[] types = new Class<?>[components.length];
        Object[] values = new Object[components.length];

        for (int i = 0; i < components.length; i++) {
            types[i] = components[i].getType();
            values[i] = components[i].getAccessor().invoke(rule);

            if (types[i].getSimpleName().equals("ParameterMap")) {
                values[i] = this.copyParameters(values[i]);
            }
        }

        Constructor<?> constructor = rule.getClass().getDeclaredConstructor(types);
        constructor.setAccessible(true);
        return constructor.newInstance(values);
    }

    @SuppressWarnings("unchecked")
    private Object copyParameters(Object parameters) throws ReflectiveOperationException {
        Map<Object, Object> copies = new HashMap<>();
        ((Map<Either<Object, DensityFunction>, Object>) field(parameters.getClass(), "parameters").get(parameters))
                .forEach((key, range) -> copies.put(key.mapRight(this::follow), range));
        return parameters.getClass().getConstructor(Map.class, Optional.class)
                .newInstance(copies, field(parameters.getClass(), "region").get(parameters));
    }

    @SuppressWarnings("unchecked")
    private void copyRegions() throws ReflectiveOperationException {
        Field field = field(this.original.getClass(), "regionManager");
        Object regions = field.get(this.original);

        if (regions == null) {
            return;
        }

        Optional<DensityFunction> function = (Optional<DensityFunction>) field(regions.getClass(), "regionFunction").get(regions);
        Object copied = regions.getClass().getConstructors()[0].newInstance(function.map(this::follow), Map.of(), null, List.of());
        Field byBiome = field(regions.getClass(), "regionsByBiome");
        byBiome.set(copied, byBiome.get(regions));
        field.set(this.copy, copied);
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** Equal formulas share one, because the library only calculates those once. */
    private DensityFunction follow(DensityFunction function) {
        return this.noises.computeIfAbsent(function, FollowingNoise::new);
    }

    @Override
    public BiomeSource of(long seed, NoiseWiring wiring) {
        return new Source(this.base.of(seed, wiring), wiring);
    }

    private final class Source extends BiomeSource {
        private final BiomeSource base;
        private final NoiseWiring wiring;
        private final Map<FollowingNoise, DensityFunction> wired = new HashMap<>();

        private Source(BiomeSource base, NoiseWiring wiring) {
            this.base = base;
            this.wiring = wiring;
        }

        @Override
        public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler climate) {
            SeededInjectors.this.current.set(this);
            return SeededInjectors.this.copy.getNoiseBiome(x, y, z, climate);
        }

        @Override
        protected Stream<Holder<Biome>> collectPossibleBiomes() {
            return SeededInjectors.this.original.possibleBiomes().stream();
        }

        @Override
        protected MapCodec<? extends BiomeSource> codec() {
            throw new UnsupportedOperationException("Only exists while seeds are searched");
        }
    }

    private final class FollowingNoise implements DensityFunction.SimpleFunction {
        private final DensityFunction original;

        private FollowingNoise(DensityFunction original) {
            this.original = original;
        }

        @Override
        public double compute(FunctionContext context) {
            Source source = SeededInjectors.this.current.get();
            return source.wired.computeIfAbsent(this,
                    key -> PointReading.withoutMarks(this.original.mapAll(source.wiring))).compute(context);
        }

        @Override
        public double minValue() {
            return this.original.minValue();
        }

        @Override
        public double maxValue() {
            return this.original.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException("Only exists while seeds are searched");
        }
    }
}
