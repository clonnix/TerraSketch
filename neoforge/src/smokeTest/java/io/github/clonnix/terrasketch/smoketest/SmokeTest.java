package io.github.clonnix.terrasketch.smoketest;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import io.github.clonnix.terrasketch.client.gui.TerraSketchScreen;
import io.github.clonnix.terrasketch.core.terrain.HeightSampler;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.worldgen.GeneratorTerrain;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;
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
    private static final double REQUIRED_MATCH = 0.99;

    private final Minecraft minecraft = Minecraft.getInstance();
    private WorldCreationContext context;
    private CompletableFuture<Double> comparison;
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
                    this.context = ((CreateWorldScreen) read(screen, "parent")).getUiState().getSettings();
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
                    TileStore store = (TileStore) read(screen, "store");
                    int ground = store.groundHeight((int) camera.x(), (int) camera.z(), 62);
                    write(screen, "camera", new Camera(camera.x(), Math.max(62, ground) + 14.0, camera.z(), 0.7, 0.0));
                    write(screen, "worldChanged", true);
                    this.next(40);
                }
            }
            case 4 -> {
                if (isFinished(screen)) {
                    this.save("2-close");
                    press(screen, "terrasketch.button.use");
                    this.next(5);
                }
            }
            case 5 -> {
                String seed = ((CreateWorldScreen) screen).getUiState().getSeed();

                if (!seed.equals(Long.toString(SEED))) {
                    throw new IllegalStateException("The create world screen has seed " + seed);
                }

                this.save("3-create-world");
                press(screen, "selectWorld.create");
                this.next(20);
            }
            case 6 -> {
                if (screen instanceof ConfirmScreen) {
                    // Terrain mods with a taller world make the game ask whether experimental settings are fine.
                    ((AbstractButton) screen.children().stream().filter(AbstractButton.class::isInstance).findFirst().orElseThrow()).onPress();
                    this.wait = 20;
                    return;
                }

                if (this.minecraft.level != null && this.minecraft.player != null && this.minecraft.getSingleplayerServer() != null) {
                    ServerLevel level = this.minecraft.getSingleplayerServer().overworld();
                    this.comparison = this.minecraft.getSingleplayerServer().submit(() -> this.compare(level));
                    this.next(0);
                }
            }
            case 7 -> {
                if (this.comparison.isDone()) {
                    double match = this.comparison.get();

                    if (match < REQUIRED_MATCH) {
                        throw new IllegalStateException("Only " + match + " of the map matches the world");
                    }

                    LOGGER.info("SMOKE TEST PASSED");
                    Runtime.getRuntime().halt(0);
                }
            }
            default -> throw new IllegalStateException();
        }
    }

    /** The part of all columns where the map and the generated blocks have exactly the same height. */
    private double compare(ServerLevel level) {
        GeneratorTerrain terrain = GeneratorTerrain.open(this.context, LevelStem.OVERWORLD, SEED);
        HeightSampler sampler = new HeightSampler(terrain, terrain.openSampler());
        int same = 0;
        int total = 0;
        int largest = 0;

        for (int i = 0; i < CHUNKS * CHUNKS; i++) {
            // Spread out, and stopped before trees and caves are added.
            int chunkX = FAR_CHUNK + (i % CHUNKS) * 37;
            int chunkZ = -FAR_CHUNK + (i / CHUNKS) * 41;
            ChunkAccess chunk = level.getChunk(chunkX, chunkZ, ChunkStatus.NOISE);

            for (int column = 0; column < 256; column++) {
                int height = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, column & 15, column >> 4);
                int difference = Math.abs(height - sampler.exact((chunkX << 4) + (column & 15), (chunkZ << 4) + (column >> 4)));
                same += difference == 0 ? 1 : 0;
                largest = Math.max(largest, difference);
                total++;
            }
        }

        LOGGER.info("SMOKE TEST: {} of {} columns are exactly right, the largest difference is {} blocks", same, total, largest);
        return (double) same / total;
    }

    private void next(int ticks) {
        LOGGER.info("SMOKE TEST: step {} done", this.step);
        this.step++;
        this.wait = ticks;
    }

    private static boolean isFinished(Screen screen) throws ReflectiveOperationException {
        if ((boolean) read(screen, "failed")) {
            throw new IllegalStateException("The map reported an error");
        }

        return !((TileStore) read(screen, "store")).isBusy();
    }

    private void save(String name) throws IOException {
        Path folder = this.minecraft.gameDirectory.toPath().resolve("smoketest");
        Files.createDirectories(folder);

        try (NativeImage image = Screenshot.takeScreenshot(this.minecraft.getMainRenderTarget())) {
            image.writeToFile(folder.resolve(name + ".png"));
        }
    }

    private static void press(Screen screen, String key) {
        String text = I18n.get(key);

        for (var child : screen.children()) {
            if (child instanceof AbstractButton button && button.getMessage().getString().equals(text)) {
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

    private static void write(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
