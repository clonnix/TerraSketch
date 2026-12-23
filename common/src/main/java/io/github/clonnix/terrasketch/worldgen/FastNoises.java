package io.github.clonnix.terrasketch.worldgen;

import com.google.gson.JsonElement;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;

import java.util.Optional;

/** The Lithostitched library has a list of its own for some noises. */
final class FastNoises {
    private static final ResourceKey<Registry<Object>> LIST = ResourceKey.createRegistryKey(ResourceLocation.fromNamespaceAndPath("lithostitched", "fast_noise_config"));

    private FastNoises() {
    }

    /** What a noise with this name is made of. Empty when there is none. */
    static Optional<JsonElement> describe(RegistryAccess registries, ResourceLocation id) {
        return registries.lookup(LIST).flatMap(list -> list.get(ResourceKey.create(LIST, id))).map(Holder::value).flatMap(FastNoises::write);
    }

    @SuppressWarnings("unchecked")
    private static Optional<JsonElement> write(Object noise) {
        Class<?> type = noise.getClass();

        while (type != null && !type.getSimpleName().equals("FastNoiseConfig")) {
            type = type.getSuperclass();
        }

        try {
            return type == null ? Optional.empty() : ((Codec<Object>) type.getField("CODEC").get(null)).encodeStart(JsonOps.INSTANCE, noise).result();
        } catch (ReflectiveOperationException error) {
            // Then the search is slower, but nothing else changes.
            return Optional.empty();
        }
    }
}
