package io.github.clonnix.terrasketch.smoketest;

import io.github.clonnix.terrasketch.core.terrain.HeightSampler;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import net.minecraft.client.gui.screens.packs.PackSelectionModel;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** A data pack that lifts the whole world far above the sea, which is easy to recognize. */
final class TestPack {
    private static final String NAME = "terrasketch_test";

    private TestPack() {
    }

    static void write(CreateWorldScreen screen) throws IOException {
        Path folder = screen.getDataPackSelectionSettings(screen.getUiState().getSettings().dataConfiguration()).getFirst().resolve(NAME);

        for (String type : new String[]{"overworld", "overworld_large_biomes"}) {
            Path offset = folder.resolve("data/minecraft/worldgen/density_function/" + type + "/offset.json");
            Files.createDirectories(offset.getParent());
            Files.writeString(offset, "0.5");
        }

        Files.writeString(folder.resolve("pack.mcmeta"), "{\"pack\": {\"pack_format\": 48, \"description\": \"TerraSketch test\"}}");
    }

    static void select(PackSelectionModel model) {
        model.getUnselected().filter(entry -> entry.getId().contains(NAME)).toList().getFirst().select();
    }

    static void check(TileStore store) {
        HeightSampler sampler = new HeightSampler(store.terrain(), store.terrain().openSampler());

        for (int i = 0; i < 64; i++) {
            int height = sampler.exact(i * 1009, i * -733);

            if (height < 90) {
                throw new IllegalStateException("The data pack does nothing, the ground is at " + height);
            }
        }
    }
}
