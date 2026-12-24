package io.github.clonnix.terrasketch.smoketest;

import com.mojang.logging.LogUtils;
import io.github.clonnix.terrasketch.client.Settings;
import io.github.clonnix.terrasketch.client.gui.TerraSketchScreen;
import io.github.clonnix.terrasketch.client.render.WorldRenderer;
import io.github.clonnix.terrasketch.core.sketch.LineRule;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.sketch.StrokeKind;
import io.github.clonnix.terrasketch.core.sketch.Strictness;
import io.github.clonnix.terrasketch.core.terrain.HeightSampler;
import io.github.clonnix.terrasketch.core.terrain.TerrainSampler;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.ui.TerraSketchUi;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.worldgen.GeneratorTerrain;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;

/**
 * Presses the same buttons a player would, saves screenshots, creates the world, and compares the map with the blocks
 * that the game really generated.
 */
final class SmokeTest {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long SEED = 20261221L;
    private static final int FAR_CHUNK = 400;
    private static final int CHUNKS = 5;
    private static final double REQUIRED_MATCH = 0.99;
    /** How many columns may be walls under water, see {@link #compare}. */
    private static final double MOST_WALLS = 0.15;
    /** Only counts land that no structure such as a village changed. */
    private static final double REQUIRED_MATCH_ON_LAND = 0.99;
    private static final int LEAVE = 12;
    private static final int DRAW = 20;
    private static final int OTHER_TYPE = 40;
    /** The game has to keep drawing, however long the generator needs for an answer. In milliseconds. */
    private static final long LONGEST_PAUSE = 4_000L;
    private static final long LONGEST_STEP = 480_000L;
    /** A world type that is only looked at, or empty. */
    private static final String TYPE = Objects.requireNonNullElse(System.getenv("SMOKE_TEST_TYPE"), "");
    private static final boolean DRAWING = Boolean.parseBoolean(System.getenv("SMOKE_TEST_DRAWING"));
    /** A drawing with many points and no strict ones, which the search starts with a coarse look for. */
    private static final boolean LARGE = Boolean.parseBoolean(System.getenv("SMOKE_TEST_LARGE"));
    private static final Strictness STRICTNESS = LARGE ? Strictness.MAYBE : Strictness.STRICT;
    private static final boolean EXPORT = Boolean.parseBoolean(System.getenv("SMOKE_TEST_EXPORT"));
    private static final boolean CUSTOM_SETTINGS = Boolean.parseBoolean(System.getenv("SMOKE_TEST_CUSTOM_SETTINGS"));

    private final Minecraft minecraft = Minecraft.getInstance();
    private WorldCreationContext context;
    private CompletableFuture<Match> comparison;
    private String biome = "minecraft:forest";
    private Screen lastScreen;
    private Sketch sketch = Sketch.EMPTY;
    private long seed = SEED;
    private GeneratorTerrain searched;
    private int step;
    private int wait;
    private long lastTick;
    private long longestPause;
    private volatile long lastStep;
    private Thread watchdog;

    /** Has to be called for every tick of the game. */
    void tick() {
        long now = Util.getMillis();
        this.longestPause = Math.max(this.longestPause, now - this.lastTick);
        this.lastTick = now;

        if (this.wait > 0) {
            this.wait--;
            return;
        }

        try {
            Screen screen = Hands.screen();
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
        Screen screen = Hands.screen();

        switch (this.step) {
            case 0 -> {
                if (screen instanceof TitleScreen && !Hands.isLoading()) {
                    press(screen, "terrasketch.button.open");
                    this.next(0);

                    if (!TYPE.isEmpty()) {
                        this.step = OTHER_TYPE;
                    }
                }
            }
            case 1 -> {
                if (screen instanceof TerraSketchScreen && hit(screen, "seed") != null) {
                    // Types a seed like a player would.
                    click(screen, "seed");

                    for (int i = 0; i < 25; i++) {
                        Hands.backspace(screen);
                    }

                    Hands.type(screen, Long.toString(SEED));
                    Hands.enter(screen);
                    this.next(60);
                }
            }
            case 2 -> {
                if (isMapFinished(screen)) {
                    if ((long) read(screen, "seed") != SEED) {
                        throw new IllegalStateException("The seed that was typed is not shown");
                    }

                    this.save("1-overview");
                    click(screen, "toolnull");
                    double[] place = place(screen, 0.3, 0.45);
                    screen.mouseMoved(place[0], place[1]);
                    screen.mouseScrolled(place[0], place[1], 0.0, 4.0);
                    Hands.press(screen, place[0], place[1]);
                    Hands.release(screen, place[0], place[1]);
                    this.next(40);
                }
            }
            case 3 -> {
                if (isMapFinished(screen)) {
                    this.save("2-close");
                    Camera camera = (Camera) read(screen, "camera");
                    TileStore store = store(screen);
                    int ground = store.groundHeight((int) camera.x(), (int) camera.z(), 62);
                    write(screen, "camera", new Camera(camera.x(), Math.max(62, ground) + 14.0, camera.z(), 0.7, -0.15));
                    click(screen, "3d");
                    this.next(40);
                }
            }
            case 4 -> {
                if (isFinished(screen) && hasRealChunks(screen)) {
                    this.save("3-only-3d");
                    this.checkRealChunks(screen);
                    this.next(0);
                }
            }
            case 5 -> {
                this.next(0);

                if (DRAWING) {
                    this.step = DRAW;
                } else if (!CUSTOM_SETTINGS) {
                    this.step = LEAVE;
                }
            }
            case 6 -> {
                click(screen, "type");
                this.next(5);
            }
            case 7 -> {
                if (screen instanceof TerraSketchScreen) {
                    if (hit(screen, "customize") != null) {
                        click(screen, "customize");
                    }
                } else {
                    // The superflat screen, which the game made.
                    press(screen, "gui.done");
                    this.next(20);
                }
            }
            case 8 -> {
                if (screen instanceof TerraSketchScreen && isFinished(screen) && hasRealChunks(screen)) {
                    this.save("4-superflat");
                    this.checkRealChunks(screen);
                    this.next(0);
                }
            }
            case 9 -> {
                // Large biomes come after superflat.
                click(screen, "type");
                TestPack.write(((CreateWorldScreen) read(screen, "parent")));
                this.next(5);
            }
            case 10 -> {
                if (screen instanceof TerraSketchScreen) {
                    click(screen, "packs");
                    this.wait = 20;
                } else if (screen instanceof PackSelectionScreen) {
                    TestPack.select((PackSelectionModel) read(screen, "model"));
                    screen.onClose();
                    this.next(20);
                }
            }
            case 11 -> {
                if (screen instanceof ConfirmScreen) {
                    pressFirst(screen);
                } else if (screen instanceof TerraSketchScreen && isFinished(screen) && hasRealChunks(screen)) {
                    this.save("5-custom");
                    this.checkRealChunks(screen);
                    TestPack.check(store(screen));
                    this.next(0);
                }
            }
            case DRAW -> {
                click(screen, "map");
                this.next(5);
            }
            case DRAW + 1 -> {
                double[] middle = place(screen, 0.4, 0.4);
                screen.mouseMoved(middle[0], middle[1]);
                screen.mouseScrolled(middle[0], middle[1], 0.0, -4.0);
                this.next(5);
            }
            case DRAW + 2 -> {
                this.draw(screen, StrokeKind.MOUNTAINS, 0.2, 0.36, 0.3, 0.26, 0.45, 0.26, 0.55, 0.37);
                this.next(5);
            }
            case DRAW + 3 -> {
                // The second point becomes strict, and is dragged up a little in the graph.
                click(screen, "point1");
                this.next(5);
            }
            case DRAW + 4 -> {
                click(screen, STRICTNESS);
                double[] dot = hit(screen, "graph1");
                screen.mouseMoved(dot[0], dot[1]);
                Hands.press(screen, dot[0], dot[1]);
                Hands.drag(screen, dot[0], dot[1] - 8.0, 0.0, -8.0);
                Hands.release(screen, dot[0], dot[1] - 8.0);
                this.next(5);
            }
            case DRAW + 5 -> {
                Stroke.Point point = ((TerraSketchUi) read(screen, "ui")).editor().sketch().strokes().getFirst().points().get(1);
                LOGGER.info("SMOKE TEST: the strict point is {}", point);

                if (point.strictness() != STRICTNESS || point.height() <= StrokeKind.MOUNTAINS.standardHeight()) {
                    throw new IllegalStateException("The point did not change");
                }

                click(screen, LineRule.COUNTS);

                if (((TerraSketchUi) read(screen, "ui")).editor().sketch().strokes().getFirst().shape().line() != LineRule.COUNTS) {
                    throw new IllegalStateException("The line did not change");
                }

                this.save("4-drawing-mountains");

                if (LARGE) {
                    this.draw(screen, StrokeKind.MOUNTAINS, 0.2, 0.2, 0.3, 0.17, 0.45, 0.17, 0.55, 0.2);
                    this.draw(screen, StrokeKind.HILLS, 0.2, 0.6, 0.3, 0.63, 0.45, 0.6, 0.55, 0.63);
                }

                this.draw(screen, StrokeKind.RIVER, 0.15, 0.5, 0.3, 0.46, 0.45, 0.5, 0.6, 0.47);
                this.draw(screen, StrokeKind.STRUCTURE, 0.63, 0.3);
                this.draw(screen, StrokeKind.BIOME, 0.14, 0.24);
                this.next(5);
            }
            case DRAW + 6 -> {
                click(screen, "biome");
                this.next(5);
            }
            case DRAW + 7 -> {
                // The real chunks are only drawn in the 3D view, so there is no use in waiting for those here.
                if ((boolean) call(read(screen, "preview"), "isSettled")) {
                    // Some mods replace all biomes of the game.
                    List<String> known = ((GeneratorTerrain) call(read(screen, "preview"), "terrain")).biomes();
                    this.biome = known.contains(this.biome) ? this.biome : known.getFirst();
                    Hands.type(screen, this.biome);
                    this.next(5);
                }
            }
            case DRAW + 8 -> {
                this.save("4-choosing");
                Hands.enter(screen);
                this.next(10);
            }
            case DRAW + 9 -> {
                String biome = ((TerraSketchUi) read(screen, "ui")).editor().sketch().strokes().getLast().shape().id();

                if (!this.biome.equals(biome)) {
                    throw new IllegalStateException("The biome is " + biome);
                }

                this.save("4-drawing");
                // Kept from before the search, to make sure that other seeds are read correctly.
                this.searched = (GeneratorTerrain) call(read(screen, "preview"), "terrain");

                if (EXPORT) {
                    // For developing the native search, which needs real formulas to be tested with.
                    try (OutputStream file = new GZIPOutputStream(Files.newOutputStream(this.minecraft.gameDirectory.toPath().resolve("smoketest/formulas.json.gz")))) {
                        file.write(this.searched.exportFormulas().toString().getBytes(StandardCharsets.UTF_8));
                    }

                    LOGGER.info("SMOKE TEST PASSED");
                    Runtime.getRuntime().halt(0);
                }

                LOGGER.info("SMOKE TEST: {} biomes, {} structures", this.searched.biomes().size(), this.searched.structures().size());
                Settings.setCutoff(100);
                click(screen, "find");
                this.next(20 * 30);
            }
            case DRAW + 10 -> {
                this.save("4-searching");
                SeedSearch search = (SeedSearch) read(screen, "search");
                LOGGER.info("SMOKE TEST: the threads search with {}", Thread.getAllStackTraces().entrySet().stream()
                        .filter(entry -> entry.getKey().getName().matches("TerraSketch (Seed|Graphics) Search.*"))
                        .map(entry -> entry.getValue().length == 0 ? "nothing" : entry.getValue()[0].toString()).toList());
                LOGGER.info("SMOKE TEST: search checks {} seeds per second", (long) (search.triedSeeds() / search.seconds()));
                click(screen, "stop");
                this.next(20);
            }
            case DRAW + 11 -> {
                TerraSketchUi ui = (TerraSketchUi) read(screen, "ui");

                if (ui.hasResult() && isFinished(screen)) {
                    this.save("5-found-seed");
                    LOGGER.info("SMOKE TEST: search result: {}", read(ui, "result"));
                    this.sketch = ui.editor().sketch();
                    this.seed = (long) read(screen, "seed");
                    click(screen, "3d");
                    this.next(60);
                }
            }
            case DRAW + 12 -> {
                if (isFinished(screen)) {
                    this.save("5-found-seed-3d");
                    this.next(0);
                    this.step = LEAVE;
                }
            }
            case OTHER_TYPE -> {
                if (screen instanceof TerraSketchScreen) {
                    WorldCreationUiState state = ((CreateWorldScreen) read(screen, "parent")).getUiState();
                    state.setWorldType(new WorldCreationUiState.WorldTypeEntry(state.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET)
                            .getOrThrow(ResourceKey.create(Registries.WORLD_PRESET, ResourceLocation.parse(TYPE)))));
                    screen.added();
                    this.next(0);
                }
            }
            case OTHER_TYPE + 1 -> {
                this.longestPause = 0L;
                this.next(0);
            }
            case OTHER_TYPE + 2 -> {
                if ((boolean) call(read(screen, "preview"), "isSettled") && store(screen).revision() > 0) {
                    LOGGER.info("SMOKE TEST: {} is settled, the longest pause was {} ms", TYPE, this.longestPause);
                    this.save("1-other-type");
                    click(screen, "3d");
                    this.next(20 * 40);
                }
            }
            case OTHER_TYPE + 3 -> {
                this.save("2-other-type-3d");
                LOGGER.info("SMOKE TEST: {} real chunks, the longest pause was {} ms", realChunks(screen), this.longestPause);

                if (this.longestPause > LONGEST_PAUSE) {
                    throw new IllegalStateException("The game stood still for " + this.longestPause + " ms");
                }

                LOGGER.info("SMOKE TEST PASSED");
                Runtime.getRuntime().halt(0);
            }
            case LEAVE -> {
                if (hit(screen, "use") == null) {
                    // Only shown while nothing is selected.
                    click(screen, "toolnull");
                    return;
                }

                click(screen, "use");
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
        int walls = 0;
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
                int height = level.getChunkSource().getGenerator().getFirstOccupiedHeight((chunkX << 4) + (column & 15),
                        (chunkZ << 4) + (column >> 4), Heightmap.Types.OCEAN_FLOOR_WG, level, level.getChunkSource().randomState());
                int expected = sampler.exact((chunkX << 4) + (column & 15), (chunkZ << 4) + (column >> 4));
                boolean equal = height == expected;

                // Walls between two waters are never higher than those.
                boolean wall = height > expected && height <= terrain.seaLevel() + 1;

                walls += wall ? 1 : 0;
                same += equal || wall ? 1 : 0;
                largest = wall ? largest : Math.max(largest, Math.abs(height - expected));
                total++;

                if (!structures && !wall && Math.max(height, expected) >= terrain.seaLevel()) {
                    land++;
                    sameLand += equal ? 1 : 0;
                }
            }
        }

        LOGGER.info("SMOKE TEST: {} of {} columns are right, on land {} of {}. The largest difference is {} blocks. {} of them are walls under water that the map leaves out. Structures changed the ground in {} chunks, which do not count as land",
                same, total, sameLand, land, largest, walls, changed);

        if (walls > total * MOST_WALLS) {
            throw new IllegalStateException(walls + " columns are too low");
        }

        return new Match((double) same / total, land == 0 ? 1.0 : (double) sameLand / land);
    }

    /** What the search says about a seed has to be true in the world that is created from it. */
    private void compareSearch(ServerLevel level) {
        SeedSearch.World world = this.searched.searchWorlds().open(this.seed);
        int biomes = 0;
        int modded = 0;
        int close = 0;
        int heights = 0;
        int land = 0;
        StringBuilder wrongHeights = new StringBuilder();
        Set<Integer> wrongChunks = new HashSet<>();

        int map = 0;
        int logged = 0;
        TerrainSampler sampler = GeneratorTerrain.of(level).openSampler();

        for (int i = 0; i < 225; i++) {
            // Nine places in each of 25 chunks, because the game also looks for structures all around every chunk.
            int chunk = i / 9;
            int chunkX = (chunk % 5 - 2) * 67;
            int chunkZ = (chunk / 5 - 2) * 61;
            int x = (chunkX << 4) + i % 3 * 4;
            int z = (chunkZ << 4) + i / 3 % 3 * 4;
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
            int height = world.height(x, z);
            close += Math.abs(world.roughHeight(x, z) - height) <= 20 ? 1 : 0;
            int real = level.getChunkSource().getGenerator().getFirstOccupiedHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, level.getChunkSource().randomState());

            // The floor of deep water can be further off, because the search leaves out flooded caves.
            if (Math.max(real, height) >= this.searched.seaLevel()) {
                land++;
                heights += Math.abs(real - height) <= 5 ? 1 : 0;

                if (Math.abs(real - height) > 5) {
                    wrongHeights.append(' ').append(height).append('/').append(real);
                    wrongChunks.add(chunk);
                }
            }
        }

        LOGGER.info("SMOKE TEST: {} of 225 biomes are right, on the map {}, and {} are from mods. {} estimated heights are close", biomes, map, modded, close);

        LOGGER.info("SMOKE TEST: {} of {} heights on land are right within 5 blocks, the others are in {} chunks:{}", heights, land, wrongChunks.size(), wrongHeights);

        // The opening of a single cave can be below all nine places in a chunk, so those count once.
        if (heights < land * 0.85 || wrongChunks.size() > 3) {
            throw new IllegalStateException("The search is wrong about heights");
        }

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
        this.lastStep = Util.getMillis();

        if (this.watchdog == null) {
            this.watchdog = new Thread(this::watch, "TerraSketch Watchdog");
            this.watchdog.setDaemon(true);
            this.watchdog.start();
        }
    }

    /** When a step takes far too long, the log should tell what everything was waiting for. */
    private void watch() {
        try {
            while (Util.getMillis() - this.lastStep < LONGEST_STEP) {
                Thread.sleep(1000L);
            }
        } catch (InterruptedException error) {
            return;
        }

        LOGGER.error("SMOKE TEST: step {} takes too long", this.step);

        try {
            Object preview = read(this.lastScreen, "preview");
            Object world = read(preview, "world");
            Object store = call(preview, "store");
            LOGGER.error("SMOKE TEST: tiles missing: {}, meshes missing: {}, chunks missing: {}, compared: {}", store != null && (boolean) call(store, "isBusy"),
                    call(call(preview, "renderer"), "isBusy"), world == null ? "no world" : call(world, "missing"), read(preview, "compared"));
        } catch (ReflectiveOperationException | RuntimeException error) {
            LOGGER.error("SMOKE TEST: this is not about the map", error);
        }

        Thread.getAllStackTraces().forEach((thread, stack) -> LOGGER.error("SMOKE TEST: {} is {}: {}", thread.getName(), thread.getState(),
                Arrays.stream(stack).limit(40).map(StackTraceElement::toString).collect(Collectors.joining(" < "))));
        Runtime.getRuntime().halt(1);
    }

    private static boolean isFinished(Screen screen) throws ReflectiveOperationException {
        Object preview = read(screen, "preview");

        if ((boolean) call(preview, "hasFailed")) {
            throw new IllegalStateException("The map reported an error");
        }

        return !(boolean) call(preview, "isBusy");
    }

    private static int realChunks(Screen screen) throws ReflectiveOperationException {
        return ((WorldRenderer) call(read(screen, "preview"), "renderer")).chunks();
    }

    /** They are drawn a moment after they were made. A slow computer needs longer for that, and the test has a time limit. */
    private static boolean hasRealChunks(Screen screen) throws ReflectiveOperationException {
        return realChunks(screen) >= 30;
    }

    private void checkRealChunks(Screen screen) throws ReflectiveOperationException {
        LOGGER.info("SMOKE TEST: {} real chunks are drawn", realChunks(screen));
    }

    private static boolean isMapFinished(Screen screen) throws ReflectiveOperationException {
        if ((boolean) call(read(screen, "preview"), "hasFailed")) {
            throw new IllegalStateException("The map reported an error");
        }

        return !store(screen).isBusy();
    }

    /** A place on the screen in GUI pixels, as parts of its size. */
    private static double[] place(Screen screen, double x, double y) {
        return new double[]{screen.width * x, screen.height * y};
    }

    /** Where something is that can be clicked, or null when it is not there. */
    private static double[] hit(Screen screen, Object id) throws ReflectiveOperationException {
        TerraSketchUi ui = (TerraSketchUi) read(screen, "ui");
        double scale = ui.scale() / Minecraft.getInstance().getWindow().getGuiScale();

        for (Object hit : (List<?>) read(ui, "hits")) {
            if (read(hit, "id").equals(id)) {
                return new double[]{((double) read(hit, "x") + (double) read(hit, "width") / 2.0) * scale,
                        ((double) read(hit, "y") + (double) read(hit, "height") / 2.0) * scale};
            }
        }

        return null;
    }

    private static void click(Screen screen, Object id) throws ReflectiveOperationException {
        double[] place = hit(screen, id);

        if (place == null) {
            throw new IllegalStateException("There is no " + id + " to click");
        }

        screen.mouseMoved(place[0], place[1]);
        Hands.press(screen, place[0], place[1]);
        Hands.release(screen, place[0], place[1]);
    }

    /** Clicks for every point, as parts of the screen. */
    private void draw(Screen screen, StrokeKind kind, double... places) throws ReflectiveOperationException {
        TerraSketchUi ui = (TerraSketchUi) read(screen, "ui");
        int before = ui.editor().sketch().strokes().size();
        click(screen, "tool" + kind);

        for (int i = 0; i < places.length; i += 2) {
            double[] place = place(screen, places[i], places[i + 1]);
            screen.mouseMoved(place[0], place[1]);
            Hands.press(screen, place[0], place[1]);
            Hands.release(screen, place[0], place[1]);
        }

        if (ui.editor().sketch().strokes().size() != before + 1 || ui.editor().sketch().strokes().getLast().points().size() != places.length / 2) {
            throw new IllegalStateException("The drawing is wrong: " + ui.editor().sketch());
        }
    }

    private static TileStore store(Screen screen) throws ReflectiveOperationException {
        return (TileStore) call(read(screen, "preview"), "store");
    }

    private static void pressFirst(Screen screen) {
        Hands.press((AbstractButton) screen.children().stream().filter(AbstractButton.class::isInstance).findFirst().orElseThrow());
    }

    private void save(String name) throws IOException {
        Path folder = this.minecraft.gameDirectory.toPath().resolve("smoketest");
        Files.createDirectories(folder);

        Hands.takeScreenshot(folder.resolve(name + ".png"));
    }

    private static void press(Screen screen, String key) {
        // Some buttons also show a value behind their name.
        String text = I18n.get(key, "").strip();

        for (var child : screen.children()) {
            if (child instanceof AbstractButton button && button.getMessage().getString().startsWith(text)) {
                Hands.press(button);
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
