package io.github.clonnix.terrasketch.smoketest;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import io.github.clonnix.terrasketch.client.Settings;
import io.github.clonnix.terrasketch.client.gui.TerraSketchScreen;
import io.github.clonnix.terrasketch.client.render.WorldRenderer;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.terrain.HeightSampler;
import io.github.clonnix.terrasketch.core.terrain.TerrainSampler;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.worldgen.GeneratorTerrain;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.packs.PackSelectionModel;
import net.minecraft.client.gui.screens.packs.PackSelectionScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;

/**
 * Presses the same buttons a player would, saves screenshots, creates the world, and compares the map with the blocks
 * that the game really generated.
 */
@Mod(value = "terrasketch_smoketest", dist = Dist.CLIENT)
public final class SmokeTest {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long SEED = 20261221L;
    private static final int FAR_CHUNK = 400;
    private static final int CHUNKS = 5;
    private static final double REQUIRED_MATCH = 0.95;
    /** Only counts land that no structure such as a village changed. */
    private static final double REQUIRED_MATCH_ON_LAND = 0.99;
    private static final int LEAVE = 12;
    private static final int DRAW = 20;
    private static final boolean DRAWING = Boolean.parseBoolean(System.getenv("SMOKE_TEST_DRAWING"));
    private static final boolean CUSTOM_SETTINGS = Boolean.parseBoolean(System.getenv("SMOKE_TEST_CUSTOM_SETTINGS"));

    private final Minecraft minecraft = Minecraft.getInstance();
    private WorldCreationContext context;
    private CompletableFuture<Match> comparison;
    private Screen lastScreen;
    private Sketch sketch = Sketch.EMPTY;
    private long seed = SEED;
    private GeneratorTerrain searched;
    private int step;
    private int wait;

    public SmokeTest() {
        NeoForge.EVENT_BUS.addListener(this::onTick);
    }

    private void onTick(ClientTickEvent.Post event) {
        if (this.wait > 0) {
            this.wait--;
            return;
        }

        try {
            Screen screen = this.minecraft.screen;
            boolean changed = screen != this.lastScreen;
            this.lastScreen = screen;

            if (changed) {
                LOGGER.info("SMOKE TEST: now on {}", screen == null ? "no screen" : screen.getClass().getSimpleName());
            }

            this.run();
        } catch (Throwable error) {
            LOGGER.error("SMOKE TEST FAILED at step {}", this.step, error);
            Runtime.getRuntime().halt(1);
        }
    }

    private void run() throws Exception {
        Screen screen = this.minecraft.screen;

        switch (this.step) {
            case 0 -> {
                if (screen instanceof TitleScreen && this.minecraft.getOverlay() == null) {
                    press(screen, "terrasketch.button.open");
                    this.next(0);
                }
            }
            case 1 -> {
                if (screen instanceof TerraSketchScreen) {
                    // Goes through the seed box, so typing a seed is covered as well.
                    ((net.minecraft.client.gui.components.EditBox) read(screen, "seedBox")).setValue(Long.toString(SEED));
                    this.next(40);
                }
            }
            case 2 -> {
                if (isFinished(screen)) {
                    this.save("1-overview");
                    double x = screen.width * 0.25;
                    double y = screen.height * 0.4;
                    screen.mouseScrolled(x, y, 0.0, 4.0);
                    screen.mouseClicked(x, y, 0);
                    screen.mouseReleased(x, y, 0);
                    this.next(40);
                }
            }
            case 3 -> {
                if (isFinished(screen)) {
                    Camera camera = (Camera) read(screen, "camera");
                    TileStore store = store(screen);
                    int ground = store.groundHeight((int) camera.x(), (int) camera.z(), 62);
                    write(screen, "camera", new Camera(camera.x(), Math.max(62, ground) + 14.0, camera.z(), 0.7, -0.15));
                    this.next(40);
                }
            }
            case 4 -> {
                if (isFinished(screen)) {
                    this.save("2-close");
                    this.checkRealChunks(screen);
                    press(screen, "terrasketch.button.layout");
                    press(screen, "terrasketch.button.layout");
                    this.next(40);
                }
            }
            case 5 -> {
                if (isFinished(screen)) {
                    this.save("3-only-3d");
                    this.next(0);

                    if (DRAWING) {
                        this.step = DRAW;
                    } else if (!CUSTOM_SETTINGS) {
                        this.step = LEAVE;
                    }
                }
            }
            case 6 -> {
                press(screen, "terrasketch.button.type");
                press(screen, "selectWorld.customizeType");
                this.next(5);
            }
            case 7 -> {
                // The superflat screen, which the game made.
                press(screen, "gui.done");
                this.next(20);
            }
            case 8 -> {
                if (screen instanceof TerraSketchScreen && isFinished(screen)) {
                    this.save("4-superflat");
                    this.checkRealChunks(screen);
                    this.next(0);
                }
            }
            case 9 -> {
                // Large biomes come after superflat.
                press(screen, "terrasketch.button.type");
                TestPack.write(((CreateWorldScreen) read(screen, "parent")));
                press(screen, "selectWorld.dataPacks");
                this.next(20);
            }
            case 10 -> {
                if (screen instanceof PackSelectionScreen) {
                    TestPack.select((PackSelectionModel) read(screen, "model"));
                    screen.onClose();
                    this.next(20);
                }
            }
            case 11 -> {
                if (screen instanceof ConfirmScreen) {
                    pressFirst(screen);
                } else if (screen instanceof TerraSketchScreen && isFinished(screen)) {
                    this.save("5-custom");
                    this.checkRealChunks(screen);
                    TestPack.check(store(screen));
                    this.next(0);
                }
            }
            case DRAW -> {
                press(screen, "terrasketch.button.layout");
                press(screen, "terrasketch.button.draw");
                double x = screen.width * 0.42;
                double y = screen.height * 0.5;
                screen.mouseScrolled(x, y, 0.0, -4.0);
                press(screen, "terrasketch.tool.mountains");
                drag(screen, x - 50, y - 30, x, y - 38, x + 50, y - 25);
                press(screen, "terrasketch.tool.river");
                drag(screen, x - 55, y + 30, x, y + 22, x + 55, y + 38);
                press(screen, "terrasketch.tool.canyon");
                drag(screen, x - 45, y + 52, x + 5, y + 58, x + 50, y + 50);
                press(screen, "terrasketch.tool.structure");
                drag(screen, x + 60, y, x + 60, y);
                press(screen, "terrasketch.tool.biome");
                chooseBiome(screen, "minecraft:forest");
                drag(screen, x - 60, y, x - 60, y);
                this.next(60);
            }
            case DRAW + 1 -> {
                if (isFinished(screen)) {
                    this.save("4-drawing");
                    this.checkRealChunks(screen);
                    // Kept from before the search, to make sure that other seeds are read correctly.
                    this.searched = (GeneratorTerrain) call(read(screen, "preview"), "terrain");
                    LOGGER.info("SMOKE TEST: {} biomes, {} structures", this.searched.biomes().size(), this.searched.structures().size());
                    Settings.setCutoff(100);
                    press(screen, "terrasketch.button.search");
                    this.next(20 * 30);
                }
            }
            case DRAW + 2 -> {
                press(screen, "terrasketch.button.stop");
                LOGGER.info("SMOKE TEST: search result: {}", ((Component) read(screen, "searchResult")).getString());
                this.next(60);
            }
            case DRAW + 3 -> {
                if (isFinished(screen)) {
                    this.save("5-found-seed");
                    this.sketch = ((Sketch) call(read(screen, "editor"), "sketch"));
                    this.seed = (long) read(screen, "seed");
                    Stroke.Point peak = this.sketch.strokes().getFirst().points().getFirst();
                    write(screen, "camera", new Camera(peak.x() - 500.0, 190.0, peak.z() + 1400.0, 0.5, -0.08));
                    press(screen, "terrasketch.button.layout");
                    press(screen, "terrasketch.button.layout");
                    this.next(60);
                }
            }
            case DRAW + 4 -> {
                if (isFinished(screen)) {
                    this.save("5-found-seed-3d");
                    this.step = LEAVE;
                }
            }
            case LEAVE -> {
                press(screen, "terrasketch.button.use");
                this.next(5);
            }
            case LEAVE + 1 -> {
                if (!(screen instanceof CreateWorldScreen)) {
                    return;
                }

                String seed = ((CreateWorldScreen) screen).getUiState().getSeed();

                if (!seed.equals(Long.toString(this.seed))) {
                    throw new IllegalStateException("The create world screen has seed " + seed);
                }

                this.context = ((CreateWorldScreen) screen).getUiState().getSettings();
                this.save("6-create-world");
                press(screen, "selectWorld.create");
                this.next(20);
            }
            case LEAVE + 2 -> {
                if (screen instanceof ConfirmScreen) {
                    // Terrain mods with a taller world make the game ask whether experimental settings are fine.
                    pressFirst(screen);
                    this.wait = 20;
                    return;
                }

                if (this.minecraft.level != null && this.minecraft.player != null && this.minecraft.getSingleplayerServer() != null) {
                    ServerLevel level = this.minecraft.getSingleplayerServer().overworld();
                    this.comparison = this.minecraft.getSingleplayerServer().submit(() -> this.compare(level));
                    this.next(0);
                }
            }
            case LEAVE + 3 -> {
                if (this.comparison.isDone()) {
                    Match match = this.comparison.get();

                    if (match.all < REQUIRED_MATCH || match.land < REQUIRED_MATCH_ON_LAND) {
                        throw new IllegalStateException("The map does not match the world: " + match);
                    }

                    LOGGER.info("SMOKE TEST PASSED");
                    Runtime.getRuntime().halt(0);
                }
            }
            default -> throw new IllegalStateException();
        }
    }

    /**
     * Compares the map with generated chunks. Columns under water may differ a little: the game puts stone walls between
     * the sea and flooded caves, and the map leaves those out because they cost a lot of time and cannot be seen.
     */
    private Match compare(ServerLevel level) {
        GeneratorTerrain terrain = GeneratorTerrain.open(this.context, LevelStem.OVERWORLD, this.seed);
        int middleX = this.sketch.isEmpty() ? FAR_CHUNK : (int) this.sketch.strokes().getFirst().points().getFirst().x() >> 4;
        int middleZ = this.sketch.isEmpty() ? -FAR_CHUNK : (int) this.sketch.strokes().getFirst().points().getFirst().z() >> 4;
        if (this.searched != null) {
            this.compareSearch(level);
        }

        HeightSampler sampler = new HeightSampler(terrain, terrain.openSampler());
        int same = 0;
        int total = 0;
        int largest = 0;
        int land = 0;
        int sameLand = 0;
        int higher = 0;
        int changed = 0;

        for (int i = 0; i < CHUNKS * CHUNKS; i++) {
            // Spread out, and stopped before trees and caves are added.
            int chunkX = middleX + (i % CHUNKS) * (this.sketch.isEmpty() ? 37 : 16);
            int chunkZ = middleZ + (i / CHUNKS) * (this.sketch.isEmpty() ? 41 : 15);
            ChunkAccess chunk = level.getChunk(chunkX, chunkZ, ChunkStatus.NOISE);
            boolean structures = isChangedByStructures(chunk);
            changed += structures ? 1 : 0;

            for (int column = 0; column < 256; column++) {
                // The game's own way of reading the height, which makes the same blocks as new chunks. Chunks that were
                // finished before also have trees, and those would count as ground.
                int height = level.getChunkSource().getGenerator().getBaseHeight((chunkX << 4) + (column & 15),
                        (chunkZ << 4) + (column >> 4), Heightmap.Types.OCEAN_FLOOR_WG, level, level.getChunkSource().randomState()) - 1;
                int expected = sampler.exact((chunkX << 4) + (column & 15), (chunkZ << 4) + (column >> 4));
                boolean equal = height == expected;

                same += equal ? 1 : 0;
                higher += height > expected ? 1 : 0;
                largest = Math.max(largest, Math.abs(height - expected));
                total++;

                if (!structures && Math.max(height, expected) >= terrain.seaLevel()) {
                    land++;
                    sameLand += equal ? 1 : 0;
                }
            }
        }

        LOGGER.info("SMOKE TEST: {} of {} columns are exactly right, on land {} of {}. The largest difference is {} blocks, the world is higher in {} columns. Structures changed the ground in {} chunks, which do not count as land",
                same, total, sameLand, land, largest, higher, changed);
        return new Match((double) same / total, land == 0 ? 1.0 : (double) sameLand / land);
    }

    /** What the search says about a seed has to be true in the world that is created from it. */
    private void compareSearch(ServerLevel level) {
        SeedSearch.World world = this.searched.searchWorlds().open(this.seed);
        int biomes = 0;
        int modded = 0;
        int close = 0;

        int map = 0;
        SeedSearch.World own = this.searched.searchWorlds().open(SEED);
        TerrainSampler preview = this.searched.openSampler();
        int agree = 0;
        java.util.Map<String, Integer> first = new java.util.TreeMap<>();
        java.util.Map<String, Integer> second = new java.util.TreeMap<>();

        for (int i = 0; i < 2500; i++) {
            int x = (i % 50 - 25) * 97;
            int z = (i / 50 - 25) * 101;
            String a = own.biome(x, 100, z);
            String b = preview.biome(x, 100, z);
            agree += a.equals(b) ? 1 : 0;
            first.merge(a.split(":")[0], 1, Integer::sum);
            second.merge(b.split(":")[0], 1, Integer::sum);
        }

        LOGGER.info("SMOKE TEST: search and preview agree at {} of 2500 places, {} and {}", agree, first, second);
        int logged = 0;
        TerrainSampler sampler = GeneratorTerrain.of(level).openSampler();

        for (int i = 0; i < 225; i++) {
            int chunkX = (i % 15 - 7) * 23;
            int chunkZ = (i / 15 - 7) * 19;
            int x = chunkX << 4;
            int z = chunkZ << 4;
            var biome = level.getChunk(chunkX, chunkZ, ChunkStatus.BIOMES).getNoiseBiome(x >> 2, 100 >> 2, z >> 2);
            String expected = biome.unwrapKey().orElseThrow().location().toString();
            map += sampler.biome(x, 100, z).equals(expected) ? 1 : 0;
            String searched = world.biome(x, 100, z);
            biomes += expected.equals(searched) ? 1 : 0;

            if (!expected.equals(searched) && ++logged <= 8) {
                LOGGER.info("SMOKE TEST: search says {} but it is {} in {}", searched, expected,
                        level.getChunkSource().getGenerator().getBiomeSource().getClass().getName());
            }

            modded += expected.startsWith("minecraft:") ? 0 : 1;
            close += Math.abs(world.roughHeight(x, z) - world.height(x, z)) <= 20 ? 1 : 0;
        }

        LOGGER.info("SMOKE TEST: {} of 225 biomes are right, on the map {}, and {} are from mods. {} estimated heights are close", biomes, map, modded, close);

        if (biomes < 222 || map < 222) {
            throw new IllegalStateException("The search is wrong about biomes");
        }

        int right = 0;
        int claimed = 0;

        for (String id : this.searched.structures()) {
            if (claimed >= 12) {
                break;
            }

            // Closes in on one structure, because the search only tells how far away it is.
            double distance = world.structureDistance(id, 0, 0, 1500.0, true);

            if (distance >= 1500.0) {
                continue;
            }

            claimed++;
            boolean found = false;
            int reach = (int) distance / 16 + 1;

            for (int i = 0; i < (reach * 2 + 1) * (reach * 2 + 1) && !found; i++) {
                int chunkX = i % (reach * 2 + 1) - reach;
                int chunkZ = i / (reach * 2 + 1) - reach;

                if (Math.abs(Math.hypot(chunkX * 16 + 8, chunkZ * 16 + 8) - distance) < 1.0) {
                    found = level.getChunk(chunkX, chunkZ, ChunkStatus.STRUCTURE_STARTS).getAllStarts().entrySet().stream()
                            .anyMatch(entry -> entry.getValue().isValid() && level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                                    .getKey(entry.getKey()).toString().equals(id));
                }
            }

            LOGGER.info("SMOKE TEST: {} at {} blocks: {}", id, (int) distance, found);
            right += found ? 1 : 0;
        }

        if (right < claimed - 1) {
            throw new IllegalStateException("Only " + right + " of " + claimed + " structures are there");
        }
    }

    private static boolean isChangedByStructures(ChunkAccess chunk) {
        return chunk.getAllReferences().entrySet().stream().anyMatch(entry ->
                !entry.getValue().isEmpty() && entry.getKey().terrainAdaptation() != TerrainAdjustment.NONE);
    }

    /** The part of the columns where the map and the generated blocks have exactly the same height. */
    private record Match(double all, double land) {
    }

    private void next(int ticks) {
        LOGGER.info("SMOKE TEST: step {} done", this.step);
        this.step++;
        this.wait = ticks;
    }

    private static boolean isFinished(Screen screen) throws ReflectiveOperationException {
        Object preview = read(screen, "preview");

        if ((boolean) call(preview, "hasFailed")) {
            throw new IllegalStateException("The map reported an error");
        }

        return !(boolean) call(preview, "isBusy");
    }

    private void checkRealChunks(Screen screen) throws ReflectiveOperationException {
        int chunks = ((WorldRenderer) call(read(screen, "preview"), "renderer")).chunks();
        LOGGER.info("SMOKE TEST: {} real chunks are drawn", chunks);

        if (chunks < 40) {
            throw new IllegalStateException("There are only " + chunks + " real chunks");
        }
    }

    private static void chooseBiome(Screen screen, String id) throws ReflectiveOperationException {
        Object editor = read(screen, "editor");
        var method = editor.getClass().getDeclaredMethod("changeShape", UnaryOperator.class);
        method.setAccessible(true);
        method.invoke(editor, (UnaryOperator<Stroke.Shape>) shape -> shape.withId(id));
    }

    private static void drag(Screen screen, double... points) {
        screen.mouseClicked(points[0], points[1], 0);

        for (int i = 2; i < points.length; i += 2) {
            for (int part = 1; part <= 10; part++) {
                screen.mouseDragged(points[i - 2] + (points[i] - points[i - 2]) * part / 10.0,
                        points[i - 1] + (points[i + 1] - points[i - 1]) * part / 10.0, 0, 5.0, 0.0);
            }
        }

        screen.mouseReleased(points[points.length - 2], points[points.length - 1], 0);
    }

    private static TileStore store(Screen screen) throws ReflectiveOperationException {
        return (TileStore) call(read(screen, "preview"), "store");
    }

    private static void pressFirst(Screen screen) {
        ((AbstractButton) screen.children().stream().filter(AbstractButton.class::isInstance).findFirst().orElseThrow()).onPress();
    }

    private void save(String name) throws IOException {
        Path folder = this.minecraft.gameDirectory.toPath().resolve("smoketest");
        Files.createDirectories(folder);

        try (NativeImage image = Screenshot.takeScreenshot(this.minecraft.getMainRenderTarget())) {
            image.writeToFile(folder.resolve(name + ".png"));
        }
    }

    private static void press(Screen screen, String key) {
        // Some buttons also show a value behind their name.
        String text = I18n.get(key, "").strip();

        for (var child : screen.children()) {
            if (child instanceof AbstractButton button && button.getMessage().getString().startsWith(text)) {
                button.onPress();
                return;
            }
        }

        throw new IllegalStateException("There is no button called " + text + " on " + screen);
    }

    private static Object read(Object target, String name) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Object call(Object target, String name) throws ReflectiveOperationException {
        var method = target.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(target);
    }

    private static void write(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
