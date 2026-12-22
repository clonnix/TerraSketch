package io.github.clonnix.terrasketch.worldgen;

import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Knows where the game puts structures, vanilla or from mods. Works for every kind that is spread over the world. */
final class StructurePlaces {
    private final ChunkGenerator generator;
    private final RegistryAccess registries;
    private final LevelHeightAccessor bounds;
    private final StructureTemplateManager templates;
    private final Map<String, List<StructureSet>> sets = new TreeMap<>();

    /** @param templates null if structures cannot be loaded yet, and then there are none */
    StructurePlaces(ChunkGenerator generator, RegistryAccess registries, LevelHeightAccessor bounds, StructureTemplateManager templates) {
        this.generator = generator;
        this.registries = registries;
        this.bounds = bounds;
        this.templates = templates;

        if (templates == null) {
            return;
        }

        Set<Holder<Biome>> biomes = generator.getBiomeSource().possibleBiomes();

        for (StructureSet set : registries.registryOrThrow(Registries.STRUCTURE_SET)) {
            // Strongholds are the only ones in rings instead. The game itself needs seconds to find those.
            if (!(set.placement() instanceof RandomSpreadStructurePlacement)) {
                continue;
            }

            for (StructureSet.StructureSelectionEntry entry : set.structures()) {
                if (entry.structure().value().biomes().stream().anyMatch(biomes::contains)) {
                    this.sets.computeIfAbsent(id(entry.structure()), key -> new ArrayList<>()).add(set);
                }
            }
        }
    }

    private static String id(Holder<Structure> structure) {
        return structure.unwrapKey().map(key -> key.location().toString()).orElse("");
    }

    List<String> ids() {
        return List.copyOf(this.sets.keySet());
    }

    /** Knows the biome on the ground. */
    @FunctionalInterface
    interface Surface {
        Holder<Biome> biome(int x, int z);
    }

    /** The structures of one seed. */
    final class OfSeed {
        private final long seed;
        private final BiomeSource biomes;
        private final Supplier<RandomState> random;
        private final Surface surface;
        private final Map<Long, Holder<Biome>> surfaceBiomes = new ConcurrentHashMap<>();
        private final Map<StructureSet, Map<Long, String>> confirmed = new ConcurrentHashMap<>();
        /** The game asks the generator for biomes, so it needs one that belongs to this seed. */
        private final ChunkGenerator generator;
        private RandomState state;

        OfSeed(long seed, BiomeSource biomes, Supplier<RandomState> random, Surface surface) {
            this.seed = seed;
            this.biomes = biomes;
            this.random = random;
            this.surface = surface;
            ChunkGenerator original = StructurePlaces.this.generator;
            this.generator = biomes != original.getBiomeSource() && original instanceof NoiseBasedChunkGenerator noise
                    ? new NoiseBasedChunkGenerator(biomes, noise.generatorSettings()) : original;
        }

        double distance(String id, int x, int z, double largest, boolean confirm) {
            double best = largest;

            for (StructureSet set : StructurePlaces.this.sets.getOrDefault(id, List.of())) {
                RandomSpreadStructurePlacement placement = (RandomSpreadStructurePlacement) set.placement();
                int spacing = placement.spacing();
                int reach = (int) largest / 16 + 1;

                for (int i = Math.floorDiv((x >> 4) - reach, spacing); i <= Math.floorDiv((x >> 4) + reach, spacing); i++) {
                    for (int j = Math.floorDiv((z >> 4) - reach, spacing); j <= Math.floorDiv((z >> 4) + reach, spacing); j++) {
                        ChunkPos chunk = placement.getPotentialStructureChunk(this.seed, i * spacing, j * spacing);
                        double distance = Math.hypot(chunk.getMinBlockX() + 8 - x, chunk.getMinBlockZ() + 8 - z);

                        if (distance < best && placement.applyAdditionalChunkRestrictions(chunk.x, chunk.z, this.seed)
                                && (confirm ? this.confirm(set, chunk).equals(id) : this.isLikely(set, id, chunk))) {
                            best = distance;
                        }
                    }
                }
            }

            return best;
        }

        /** Most places are in the wrong biome. Seeing that beforehand saves nearly all of the slow checks. */
        private boolean isLikely(StructureSet set, String id, ChunkPos chunk) {
            for (StructureSet.StructureSelectionEntry entry : set.structures()) {
                if (id(entry.structure()).equals(id)) {
                    Structure structure = entry.structure().value();
                    // Biomes deep below the ground are different ones.
                    return structure.step() != GenerationStep.Decoration.SURFACE_STRUCTURES || structure.biomes().contains(
                            this.surfaceBiomes.computeIfAbsent(chunk.toLong(), key -> this.surface.biome(chunk.getMiddleBlockX(), chunk.getMiddleBlockZ())));
                }
            }

            return false;
        }

        /** Which structure of a set really starts in a chunk. Follows the same steps as the game, so the result is the same. */
        private String confirm(StructureSet set, ChunkPos chunk) {
            return this.confirmed.computeIfAbsent(set, key -> new ConcurrentHashMap<>()).computeIfAbsent(chunk.toLong(), key -> this.find(set, chunk));
        }

        private String find(StructureSet set, ChunkPos chunk) {
            StructurePlaces places = StructurePlaces.this;

            if (this.state == null) {
                this.state = this.random.get();
            }

            if (!set.placement().isStructureChunk(this.generator.createState(
                    places.registries.lookupOrThrow(Registries.STRUCTURE_SET), this.state, this.seed), chunk.x, chunk.z)) {
                return "";
            }

            List<StructureSet.StructureSelectionEntry> entries = new ArrayList<>(set.structures());
            int total = entries.stream().mapToInt(StructureSet.StructureSelectionEntry::weight).sum();
            WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
            random.setLargeFeatureSeed(this.seed, chunk.x, chunk.z);

            while (!entries.isEmpty()) {
                int index = 0;

                if (set.structures().size() > 1) {
                    int number = random.nextInt(total);

                    while ((number -= entries.get(index).weight()) >= 0) {
                        index++;
                    }
                }

                StructureSet.StructureSelectionEntry entry = entries.remove(index);
                total -= entry.weight();
                Structure structure = entry.structure().value();

                if (structure.findValidGenerationPoint(new Structure.GenerationContext(places.registries, this.generator, this.biomes, this.state,
                        places.templates, this.seed, chunk, places.bounds, structure.biomes()::contains)).isPresent()) {
                    return id(entry.structure());
                }
            }

            return "";
        }
    }
}
