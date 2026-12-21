package io.github.clonnix.terrasketch.preview;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.PrimaryLevelData;
import net.minecraft.world.level.storage.WorldData;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;

/**
 * Starts a {@link PreviewServer} with the packs, world type and settings of the create world screen. Everything is
 * loaded again instead of shared, because terrain mods change what they are given while a server starts, and the
 * world that the player creates afterwards must not notice any of that.
 */
final class PreviewLoader {
    private PreviewLoader() {
    }

    /** Must be called on the render thread. The result fails if the packs or settings cannot be loaded. */
    static CompletableFuture<PreviewServer> start(CreateWorldScreen screen, long seed, Sketch sketch, Path folder) {
        WorldCreationContext context = screen.getUiState().getSettings();
        WorldOptions options = context.options().withSeed(OptionalLong.of(seed)).withBonusChest(false);
        JsonElement settings = WorldGenSettings.encode(context.worldgenLoadContext().createSerializationContext(JsonOps.INSTANCE),
                options, context.selectedDimensions()).getOrThrow();
        PackRepository packs = packs(screen, context);

        WorldLoader.InitConfig config = new WorldLoader.InitConfig(
                new WorldLoader.PackConfig(packs, context.dataConfiguration(), false, false),
                Commands.CommandSelection.INTEGRATED, 2);

        return CompletableFuture.supplyAsync(() -> WorldLoader.<WorldData, WorldStem>load(config,
                                loading -> loadData(loading, settings), WorldStem::new,
                                Util.backgroundExecutor(), Minecraft.getInstance()),
                        Util.backgroundExecutor())
                .thenCompose(stem -> stem)
                .thenApply(stem -> spin(stem, packs, sketch, folder));
    }

    private static PackRepository packs(CreateWorldScreen screen, WorldCreationContext context) {
        var selection = screen.getDataPackSelectionSettings(context.dataConfiguration());

        if (selection == null) {
            throw new IllegalStateException("There is no folder for data packs");
        }

        return (PackRepository) selection.getSecond();
    }

    private static WorldLoader.DataLoadOutput<WorldData> loadData(WorldLoader.DataLoadContext loading, JsonElement encoded) {
        WorldGenSettings settings = WorldGenSettings.CODEC
                .parse(loading.datapackWorldgen().createSerializationContext(JsonOps.INSTANCE), encoded).getOrThrow();
        WorldDimensions.Complete dimensions = settings.dimensions()
                .bake(loading.datapackDimensions().registryOrThrow(Registries.LEVEL_STEM));

        GameRules rules = new GameRules();
        rules.getRule(GameRules.RULE_SPAWN_CHUNK_RADIUS).set(0, null);
        LevelSettings level = new LevelSettings("TerraSketch", GameType.SPECTATOR, false, Difficulty.PEACEFUL, false, rules,
                loading.dataConfiguration());
        PrimaryLevelData data = new PrimaryLevelData(level, settings.options(), dimensions.specialWorldProperty(), dimensions.lifecycle());

        // Looking for a good spot to spawn takes long and nobody spawns here.
        data.setSpawn(BlockPos.ZERO, 0.0F);
        data.setInitialized(true);
        return new WorldLoader.DataLoadOutput<>(data, dimensions.dimensionsRegistryAccess());
    }

    private static PreviewServer spin(WorldStem stem, PackRepository packs, Sketch sketch, Path folder) {
        try {
            Files.createDirectories(folder);
            LevelStorageSource.LevelStorageAccess storage = LevelStorageSource.createDefault(folder).createAccess("preview");
            return MinecraftServer.spin(thread -> new PreviewServer(thread, storage, packs, stem, sketch));
        } catch (IOException error) {
            stem.close();
            throw new UncheckedIOException(error);
        }
    }
}
