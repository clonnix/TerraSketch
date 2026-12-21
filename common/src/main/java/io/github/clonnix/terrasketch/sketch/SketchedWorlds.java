package io.github.clonnix.terrasketch.sketch;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.terrain.HeightSampler;
import io.github.clonnix.terrasketch.preview.PreviewServer;
import io.github.clonnix.terrasketch.worldgen.GeneratorTerrain;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Brings drawings from the map to the worlds that are created from them. */
public final class SketchedWorlds {
    private static final String FILE = "terrasketch.json";

    private static final Map<CreateWorldScreen, Sketch> DRAFTS = new WeakHashMap<>();
    private static final Set<ServerLevel> DONE = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static volatile Request request;

    private SketchedWorlds() {
    }

    /** What was drawn before for a world that is not created yet. */
    public static Sketch draft(CreateWorldScreen screen) {
        return DRAFTS.getOrDefault(screen, Sketch.EMPTY);
    }

    public static void keepDraft(CreateWorldScreen screen, Sketch sketch) {
        DRAFTS.put(screen, sketch);
    }

    /** The next world that is created with this seed gets the drawing. */
    public static void useForNextWorld(long seed, Sketch sketch) {
        request = sketch.isEmpty() ? null : new Request(seed, sketch);
    }

    /** Forgets the drawing of a world that was not created after all. */
    public static void forget() {
        request = null;
    }

    /** Must be called for every level before any of its chunks are made. Calling it again does nothing. */
    public static void onLevelOpened(ServerLevel level) {
        if (level.dimension() != Level.OVERWORLD || level.getServer() instanceof PreviewServer || !DONE.add(level)) {
            return;
        }

        Path file = level.getServer().getWorldPath(LevelResource.ROOT).resolve(FILE);

        try {
            Request wanted = request;

            if (wanted != null && !level.getServer().getWorldData().overworldData().isInitialized() && wanted.seed == level.getSeed()) {
                request = null;
                SketchFile.write(file, wanted.sketch);
            }

            if (Files.exists(file)) {
                GeneratorTerrain.bend(level, SketchFile.read(file));
                TerraSketch.LOGGER.info("This world has a drawing in it");
            }
        } catch (IOException error) {
            // Going on would ruin the world with new chunks that do not fit the old ones.
            throw new UncheckedIOException("Could not open the drawing of this world, see " + file, error);
        }
    }

    /** A dry place close to what was drawn, or null to let the game choose. */
    public static BlockPos findSpawn(ServerLevel level) {
        Path file = level.getServer().getWorldPath(LevelResource.ROOT).resolve(FILE);

        if (level.dimension() != Level.OVERWORLD || !Files.exists(file)) {
            return null;
        }

        Sketch sketch;

        try {
            sketch = SketchFile.read(file);
        } catch (IOException error) {
            return null;
        }

        GeneratorTerrain terrain = GeneratorTerrain.of(level).withSketch(sketch);
        HeightSampler sampler = new HeightSampler(terrain, terrain.openSampler());
        double middleX = sketch.strokes().stream().flatMap(stroke -> stroke.points().stream()).mapToDouble(Stroke.Point::x).average().orElse(0.0);
        double middleZ = sketch.strokes().stream().flatMap(stroke -> stroke.points().stream()).mapToDouble(Stroke.Point::z).average().orElse(0.0);

        for (int i = 0; i < 400; i++) {
            // A spiral, so close places are tried first.
            double angle = i * 2.4;
            double distance = 40.0 * Math.sqrt(i);
            int x = (int) (middleX + Math.cos(angle) * distance);
            int z = (int) (middleZ + Math.sin(angle) * distance);
            int height = sampler.exact(x, z);

            if (height >= terrain.seaLevel() && height < terrain.seaLevel() + 50) {
                return new BlockPos(x, height + 1, z);
            }
        }

        return null;
    }

    private record Request(long seed, Sketch sketch) {
    }
}
