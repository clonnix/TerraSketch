package io.github.clonnix.terrasketch.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.core.view.Frame;
import io.github.clonnix.terrasketch.core.view.FrameLoop;
import io.github.clonnix.terrasketch.core.view.MapRenderer;
import io.github.clonnix.terrasketch.core.view.MapView;
import io.github.clonnix.terrasketch.core.view.PerspectiveRenderer;
import io.github.clonnix.terrasketch.worldgen.GeneratorTerrain;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldOptions;
import org.lwjgl.glfw.GLFW;

/** Shows the world that is about to be created: a map on the left, a view to fly through on the right. */
public final class TerraSketchScreen extends Screen {
    private static final int MARGIN = 6;
    private static final int TOP = 20;
    private static final int BOTTOM = 32;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int LABEL_BACKGROUND = 0xB0101A1E;
    private static final int EYE = 0xFFF2672A;

    private static final int DETAIL_RADIUS = 160;
    private static final int VIEW_DISTANCE = 12000;
    /** Frame pixels per screen pixel. Half is sharp enough and four times less work. */
    private static final double SHARPNESS = 0.5;

    private final CreateWorldScreen parent;
    private final FrameTexture mapTexture = new FrameTexture("map");
    private final FrameTexture worldTexture = new FrameTexture("world");
    private final FrameLoop mapLoop = new FrameLoop("TerraSketch Map", TerraSketchScreen::logError);
    private final FrameLoop worldLoop = new FrameLoop("TerraSketch View", TerraSketchScreen::logError);

    private TileStore store;
    private volatile boolean failed;
    private long seed;
    private MapView view = new MapView(0.0, 0.0, 16.0);
    private Camera camera;

    private Area mapArea = new Area(0, 0, 1, 1);
    private Area worldArea = new Area(0, 0, 1, 1);
    private EditBox seedBox;
    private boolean updatingSeed;

    private boolean mapChanged = true;
    private boolean worldChanged = true;
    private int mapRevision = -1;
    private int worldRevision = -1;
    private long lastRender;

    private Area dragged;
    private boolean moved;

    public TerraSketchScreen(CreateWorldScreen parent) {
        super(Component.translatable("terrasketch.title"));
        this.parent = parent;
        this.seed = parent.getUiState().getSettings().options().seed();
    }

    @Override
    protected void init() {
        int panelWidth = (this.width - MARGIN * 3) / 2;
        int panelHeight = this.height - TOP - BOTTOM;
        this.mapArea = new Area(MARGIN, TOP, panelWidth, panelHeight);
        this.worldArea = new Area(MARGIN * 2 + panelWidth, TOP, panelWidth, panelHeight);

        int y = this.height - BOTTOM + 6;
        int buttonWidth = Math.min(100, (this.width - MARGIN * 5) / 4);

        this.seedBox = new EditBox(this.font, MARGIN, y, buttonWidth + 30, 20, Component.translatable("terrasketch.seed"));
        this.seedBox.setMaxLength(64);
        this.seedBox.setValue(Long.toString(this.seed));
        this.seedBox.setResponder(this::onSeedTyped);
        this.addRenderableWidget(this.seedBox);

        this.addRenderableWidget(Button.builder(Component.translatable("terrasketch.button.random"),
                        button -> this.showSeed(WorldOptions.randomSeed()))
                .bounds(MARGIN * 2 + buttonWidth + 30, y, buttonWidth - 15, 20).build());
        this.addRenderableWidget(Button.builder(Component.translatable("terrasketch.button.use"), button -> this.useSeed())
                .bounds(this.width - (MARGIN + buttonWidth) * 2 + 15, y, buttonWidth, 20).build());
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, button -> this.onClose())
                .bounds(this.width - MARGIN - buttonWidth + 15, y, buttonWidth - 15, 20).build());

        if (this.store == null && !this.failed) {
            this.openWorld();
        }

        this.mapChanged = true;
        this.worldChanged = true;
    }

    private void onSeedTyped(String text) {
        if (!this.updatingSeed) {
            long typed = WorldOptions.parseSeed(text).orElse(this.seed);

            if (typed != this.seed) {
                this.seed = typed;
                this.openWorld();
            }
        }
    }

    private void showSeed(long seed) {
        this.seed = seed;
        this.updatingSeed = true;
        this.seedBox.setValue(Long.toString(seed));
        this.updatingSeed = false;
        this.openWorld();
    }

    private void useSeed() {
        this.parent.getUiState().setSeed(Long.toString(this.seed));
        this.onClose();
    }

    private void openWorld() {
        this.closeWorld();
        this.failed = false;

        try {
            GeneratorTerrain terrain = GeneratorTerrain.open(this.parent.getUiState().getSettings(), LevelStem.OVERWORLD, this.seed);
            int threads = Math.max(1, Runtime.getRuntime().availableProcessors() - 2);
            this.store = new TileStore(terrain, threads, this::onTerrainError);

            if (this.camera == null) {
                this.camera = new Camera(0.0, terrain.seaLevel() + 150.0, 0.0, 0.0, 0.0);
            }
        } catch (RuntimeException error) {
            this.onTerrainError(error);
        }

        this.mapChanged = true;
        this.worldChanged = true;
    }

    private void closeWorld() {
        if (this.store != null) {
            this.store.close();
            this.store = null;
        }
    }

    private void onTerrainError(Throwable error) {
        if (!this.failed) {
            this.failed = true;
            logError(error);
        }
    }

    private static void logError(Throwable error) {
        TerraSketch.LOGGER.error("Could not show the terrain", error);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, 6, TEXT);

        if (this.store == null) {
            graphics.drawCenteredString(this.font, Component.translatable("terrasketch.error"), this.width / 2, this.height / 2, TEXT);
            return;
        }

        this.fly();
        this.startFrames();

        Frame map = this.mapLoop.take();

        if (map != null) {
            this.mapTexture.upload(map);
        }

        Frame world = this.worldLoop.take();

        if (world != null) {
            this.worldTexture.upload(world);
        }

        this.mapTexture.draw(graphics, this.mapArea);
        this.worldTexture.draw(graphics, this.worldArea);
        this.drawEye(graphics);
        this.drawLabels(graphics, mouseX, mouseY);
    }

    private void startFrames() {
        TileStore store = this.store;
        double scale = this.minecraft.getWindow().getGuiScale() * SHARPNESS;
        int revision = store.revision();

        if (this.mapChanged || this.mapRevision != revision) {
            int width = Math.max(1, (int) (this.mapArea.width() * scale));
            int height = Math.max(1, (int) (this.mapArea.height() * scale));
            MapView view = new MapView(this.view.centerX(), this.view.centerZ(), this.view.blocksPerPixel() / scale);

            if (this.mapLoop.tryRender(() -> MapRenderer.render(store, view, width, height))) {
                this.mapChanged = false;
                this.mapRevision = revision;
            }
        }

        if (this.worldChanged || this.worldRevision != revision) {
            int width = Math.max(1, (int) (this.worldArea.width() * scale));
            int height = Math.max(1, (int) (this.worldArea.height() * scale));
            Camera camera = this.camera;

            if (this.worldLoop.tryRender(() -> PerspectiveRenderer.render(store, camera, width, height, DETAIL_RADIUS, VIEW_DISTANCE))) {
                this.worldChanged = false;
                this.worldRevision = revision;
            }
        }
    }

    /** Moves the eye while keys are held. Flying is slower close to the ground. */
    private void fly() {
        long now = Util.getMillis();
        double seconds = Math.min(0.1, (now - this.lastRender) / 1000.0);
        this.lastRender = now;

        int ground = this.groundBelow(this.camera);
        Camera next = this.camera;

        if (!this.seedBox.isFocused()) {
            double speed = (12.0 + Math.max(0.0, this.camera.y() - ground) * 1.5) * seconds;
            next = next.moved(
                    (this.axis(GLFW.GLFW_KEY_W) - this.axis(GLFW.GLFW_KEY_S)) * speed,
                    (this.axis(GLFW.GLFW_KEY_D) - this.axis(GLFW.GLFW_KEY_A)) * speed,
                    (this.axis(GLFW.GLFW_KEY_SPACE) - this.axis(GLFW.GLFW_KEY_LEFT_SHIFT)) * speed);
        }

        double lowest = this.groundBelow(next) + 2.7;

        if (next.y() < lowest) {
            next = next.withPosition(next.x(), lowest, next.z());
        }

        if (!next.equals(this.camera)) {
            this.camera = next;
            this.worldChanged = true;
        }
    }

    private int groundBelow(Camera camera) {
        int surface = this.store.terrain().seaLevel() - 1;
        return Math.max(surface, this.store.groundHeight((int) Math.floor(camera.x()), (int) Math.floor(camera.z()), surface));
    }

    private int axis(int key) {
        return InputConstants.isKeyDown(this.minecraft.getWindow().getWindow(), key) ? 1 : 0;
    }

    private void drawEye(GuiGraphics graphics) {
        double x = this.mapArea.x() + this.view.pixelX(this.camera.x(), this.mapArea.width());
        double y = this.mapArea.y() + this.view.pixelY(this.camera.z(), this.mapArea.height());

        if (!this.mapArea.contains(x, y)) {
            return;
        }

        graphics.enableScissor(this.mapArea.x(), this.mapArea.y(),
                this.mapArea.x() + this.mapArea.width(), this.mapArea.y() + this.mapArea.height());

        for (int i = 4; i <= 12; i += 2) {
            int dotX = (int) (x + Math.sin(this.camera.yaw()) * i);
            int dotY = (int) (y - Math.cos(this.camera.yaw()) * i);
            graphics.fill(dotX, dotY, dotX + 1, dotY + 1, TEXT);
        }

        graphics.fill((int) x - 3, (int) y - 3, (int) x + 3, (int) y + 3, TEXT);
        graphics.fill((int) x - 2, (int) y - 2, (int) x + 2, (int) y + 2, EYE);
        graphics.disableScissor();
    }

    private void drawLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        Component mapText = Component.translatable("terrasketch.map.help");

        if (this.mapArea.contains(mouseX, mouseY)) {
            int x = (int) Math.floor(this.view.blockX(mouseX - this.mapArea.x(), this.mapArea.width()));
            int z = (int) Math.floor(this.view.blockZ(mouseY - this.mapArea.y(), this.mapArea.height()));
            int height = this.store.groundHeight(x, z, Integer.MIN_VALUE);
            mapText = Component.translatable("terrasketch.map.info", x, z, height == Integer.MIN_VALUE ? "?" : height);
        }

        Component worldText = this.worldArea.contains(mouseX, mouseY)
                ? Component.translatable("terrasketch.view.help")
                : Component.translatable("terrasketch.view.info", (int) Math.floor(this.camera.x()),
                        (int) Math.floor(this.camera.y()), (int) Math.floor(this.camera.z()));

        this.drawLabel(graphics, mapText, this.mapArea, false);
        this.drawLabel(graphics, worldText, this.worldArea, false);

        if (this.failed) {
            this.drawLabel(graphics, Component.translatable("terrasketch.error"), this.mapArea, true);
        } else if (this.store.isBusy()) {
            this.drawLabel(graphics, Component.translatable("terrasketch.loading"), this.mapArea, true);
        }
    }

    private void drawLabel(GuiGraphics graphics, Component text, Area area, boolean top) {
        int y = top ? area.y() + 4 : area.y() + area.height() - 16;
        int width = Math.min(area.width() - 8, this.font.width(text) + 8);
        graphics.fill(area.x() + 4, y, area.x() + 4 + width, y + 12, LABEL_BACKGROUND);
        graphics.enableScissor(area.x() + 4, y, area.x() + 4 + width, y + 12);
        graphics.drawString(this.font, text, area.x() + 8, y + 2, TEXT);
        graphics.disableScissor();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.store != null && button == InputConstants.MOUSE_BUTTON_LEFT) {
            this.dragged = this.mapArea.contains(mouseX, mouseY) ? this.mapArea
                    : this.worldArea.contains(mouseX, mouseY) ? this.worldArea : null;
            this.moved = false;

            if (this.dragged != null) {
                this.setFocused(null);
                return true;
            }
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.dragged == null) {
            return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        }

        this.moved |= Math.abs(dragX) + Math.abs(dragY) > 0.5;

        if (this.dragged == this.mapArea) {
            this.view = this.view.moved(dragX, dragY);
            this.mapChanged = true;
        } else {
            this.camera = this.camera.turned(-dragX * 0.006, dragY / this.worldArea.height());
            this.worldChanged = true;
        }

        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (this.dragged == null) {
            return super.mouseReleased(mouseX, mouseY, button);
        }

        if (this.dragged == this.mapArea && !this.moved && this.store != null) {
            double above = this.camera.y() - this.groundBelow(this.camera);
            Camera target = this.camera.withPosition(
                    this.view.blockX(mouseX - this.mapArea.x(), this.mapArea.width()), this.camera.y(),
                    this.view.blockZ(mouseY - this.mapArea.y(), this.mapArea.height()));
            this.camera = target.withPosition(target.x(), this.groundBelow(target) + above, target.z());
            this.worldChanged = true;
        }

        this.dragged = null;
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (this.mapArea.contains(mouseX, mouseY)) {
            this.view = this.view.zoomed(Math.pow(0.8, scrollY), mouseX - this.mapArea.x(), mouseY - this.mapArea.y(),
                    this.mapArea.width(), this.mapArea.height());
            this.mapChanged = true;
            return true;
        }

        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // Space flies up here, so it must not press a button that was clicked before.
        if (keyCode == GLFW.GLFW_KEY_SPACE && !this.seedBox.isFocused()) {
            return true;
        }

        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    @Override
    public void removed() {
        this.closeWorld();
        this.mapLoop.close();
        this.worldLoop.close();
        this.mapTexture.close();
        this.worldTexture.close();
    }
}
