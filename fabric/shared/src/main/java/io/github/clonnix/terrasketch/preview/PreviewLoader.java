package io.github.clonnix.terrasketch.preview;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.util.Util;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelDataAndDimensions;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.PrimaryLevelData;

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
    static CompletableFuture<PreviewServer> start(CreateWorldScreen screen, long seed, Path folder) {
        WorldCreationContext context = screen.getUiState().getSettings();
        WorldOptions options = context.options().withSeed(OptionalLong.of(seed)).withBonusChest(false);
        JsonElement settings = WorldGenSettings.CODEC.encodeStart(context.worldgenLoadContext().createSerializationContext(JsonOps.INSTANCE),
                new WorldGenSettings(options, context.selectedDimensions())).getOrThrow();
        PackRepository packs = packs(screen, context);

        WorldLoader.InitConfig config = new WorldLoader.InitConfig(
                new WorldLoader.PackConfig(packs, context.dataConfiguration(), false, false),
                Commands.CommandSelection.INTEGRATED, LevelBasedPermissionSet.OWNER);

        return CompletableFuture.supplyAsync(() -> WorldLoader.<LevelDataAndDimensions.WorldDataAndGenSettings, WorldStem>load(config,
                                loading -> loadData(loading, settings), WorldStem::new,
                                Util.backgroundExecutor(), Minecraft.getInstance()),
                        Util.backgroundExecutor())
                .thenCompose(stem -> stem)
                .thenApply(stem -> spin(stem, packs, folder));
    }

    private static PackRepository packs(CreateWorldScreen screen, WorldCreationContext context) {
        var selection = screen.getDataPackSelectionSettings(context.dataConfiguration());

        if (selection == null) {
            throw new IllegalStateException("There is no folder for data packs");
        }

        return (PackRepository) selection.getSecond();
    }

    private static WorldLoader.DataLoadOutput<LevelDataAndDimensions.WorldDataAndGenSettings> loadData(WorldLoader.DataLoadContext loading, JsonElement encoded) {
        WorldGenSettings settings = WorldGenSettings.CODEC
                .parse(loading.datapackWorldRegistries().createSerializationContext(JsonOps.INSTANCE), encoded).getOrThrow();
        WorldDimensions.Complete dimensions = settings.dimensions()
                .bake(loading.datapackDimensions().lookupOrThrow(Registries.LEVEL_STEM));

        LevelSettings level = new LevelSettings("TerraSketch", GameType.SPECTATOR, new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false),
                false, loading.dataConfiguration());
        PrimaryLevelData data = new PrimaryLevelData(level, dimensions.specialWorldProperty(), dimensions.lifecycle());
        // Looking for a good spot to spawn takes long and nobody spawns here.
        data.setSpawn(LevelData.RespawnData.DEFAULT);
        data.setInitialized(true);
        return new WorldLoader.DataLoadOutput<>(new LevelDataAndDimensions.WorldDataAndGenSettings(data, settings), dimensions.dimensionsRegistryAccess());
    }

    private static PreviewServer spin(WorldStem stem, PackRepository packs, Path folder) {
        try {
            Files.createDirectories(folder);
            LevelStorageSource.LevelStorageAccess storage = LevelStorageSource.createDefault(folder).createAccess("preview");
            return MinecraftServer.spin(thread -> new PreviewServer(thread, storage, packs, stem));
        } catch (IOException error) {
            stem.close();
            throw new UncheckedIOException(error);
        }
    }
}
