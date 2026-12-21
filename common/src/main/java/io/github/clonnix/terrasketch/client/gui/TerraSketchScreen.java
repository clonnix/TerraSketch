package io.github.clonnix.terrasketch.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.ScreenButtons;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.core.view.Frame;
import io.github.clonnix.terrasketch.core.view.FrameLoop;
import io.github.clonnix.terrasketch.core.view.MapRenderer;
import io.github.clonnix.terrasketch.core.view.MapView;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.PresetEditor;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.levelgen.WorldOptions;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Shows the world that is about to be created: a map on the left, a view to fly through on the right. */
public final class TerraSketchScreen extends Screen {
    private static final int MARGIN = 6;
    private static final int TOP = 30;
    private static final int BOTTOM = 32;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int LABEL_BACKGROUND = 0xB0101A1E;
    private static final int EYE = 0xFFF2672A;

    /** Map pixels per screen pixel. Half is sharp enough and four times less work. */
    private static final double MAP_SHARPNESS = 0.5;
    private static final int MIN_CHUNK_RADIUS = 4;
    private static final int MAX_CHUNK_RADIUS = 12;
    /** Single blocks cannot be seen from higher than this, so fewer real chunks are made there. */
    private static final double HIGH = 350.0;
    private static final long MAP_INTERVAL = 500L;

    private final CreateWorldScreen parent;
    private final FrameTexture mapTexture = new FrameTexture("map");
    private final FrameLoop mapLoop = new FrameLoop("TerraSketch Map", TerraSketchScreen::logError);
    private final WorldPreview preview;

    /** What the world was opened with, to notice when the player changed something on another screen. */
    private WorldCreationContext shownSettings;
    private Layout layout = Layout.BOTH;
    private boolean leaving;
    private long seed;
    private MapView view = new MapView(0.0, 0.0, 16.0);
    private Camera camera;

    private Area mapArea = new Area(0, 0, 1, 1);
    private Area worldArea = new Area(0, 0, 1, 1);
    private EditBox seedBox;
    private boolean updatingSeed;

    private boolean mapChanged = true;
    private int mapRevision = -1;
    private long lastMap;
    private long lastRender;

    private Area dragged;
    private boolean moved;

    public TerraSketchScreen(CreateWorldScreen parent) {
        super(Component.translatable("terrasketch.title"));
        this.parent = parent;
        this.preview = new WorldPreview(parent);
        this.seed = parent.getUiState().getSettings().options().seed();
        this.preview.open(this.seed);
        this.shownSettings = parent.getUiState().getSettings();
    }

    @Override
    protected void init() {
        if (this.leaving) {
            return;
        }

        this.placePanels();
        this.addTopButtons();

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
    }

    private void placePanels() {
        int panelHeight = this.height - TOP - BOTTOM;
        int fullWidth = this.width - MARGIN * 2;
        int halfWidth = (fullWidth - MARGIN) / 2;
        Area full = new Area(MARGIN, TOP, fullWidth, panelHeight);
        Area hidden = new Area(0, 0, 0, 0);

        switch (this.layout) {
            case BOTH -> {
                this.mapArea = new Area(MARGIN, TOP, halfWidth, panelHeight);
                this.worldArea = new Area(MARGIN * 2 + halfWidth, TOP, halfWidth, panelHeight);
            }
            case MAP -> {
                this.mapArea = full;
                this.worldArea = hidden;
            }
            case WORLD -> {
                this.mapArea = hidden;
                this.worldArea = full;
            }
        }

        this.mapChanged = true;
    }

    private void addTopButtons() {
        int width = (this.width - MARGIN * 5) / 4;
        WorldCreationUiState state = this.parent.getUiState();

        this.addRenderableWidget(Button.builder(Component.translatable("terrasketch.button.type", state.getWorldType().describePreset()),
                        button -> this.nextWorldType())
                .bounds(MARGIN, 5, width, 20).build());

        Button customize = this.addRenderableWidget(Button.builder(Component.translatable("selectWorld.customizeType"),
                        button -> this.customize())
                .bounds(MARGIN * 2 + width, 5, width, 20).build());
        customize.active = state.getPresetEditor() != null;

        this.addRenderableWidget(Button.builder(Component.translatable("selectWorld.dataPacks"), button -> this.chooseDataPacks())
                .bounds(MARGIN * 3 + width * 2, 5, width, 20).build());
        this.addRenderableWidget(Button.builder(Component.translatable("terrasketch.button.layout", this.layout.title()), button -> {
            this.layout = this.layout.next();
            this.rebuildWidgets();
        }).bounds(MARGIN * 4 + width * 3, 5, width, 20).build());
    }

    private void nextWorldType() {
        WorldCreationUiState state = this.parent.getUiState();
        List<WorldCreationUiState.WorldTypeEntry> types = new ArrayList<>(state.getNormalPresetList());

        // Holding Alt also offers rare types, like on the create world screen.
        if (hasAltDown()) {
            types = new ArrayList<>(state.getAltPresetList());
        }

        if (!types.isEmpty()) {
            state.setWorldType(types.get((types.indexOf(state.getWorldType()) + 1) % types.size()));
            this.followSettings();
            this.rebuildWidgets();
        }
    }

    /** Opens the game's own screen for the world type, and comes back here afterwards. */
    private void customize() {
        PresetEditor editor = this.parent.getUiState().getPresetEditor();

        if (editor != null) {
            ScreenButtons.returnTo(this);
            this.minecraft.setScreen(editor.createEditScreen(this.parent, this.parent.getUiState().getSettings()));
        }
    }

    private void chooseDataPacks() {
        ScreenButtons.returnTo(this);
        this.parent.openDataPackSelectionScreen(this.parent.getUiState().getSettings().dataConfiguration());
    }

    /** Opens the world again if anything that shapes it was changed. */
    private void followSettings() {
        WorldCreationContext settings = this.parent.getUiState().getSettings();

        if (settings != this.shownSettings) {
            this.openWorld();
        }
    }

    /** Called when this screen is shown, also after another one was in between. */
    @Override
    public void added() {
        this.followSettings();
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
        this.shownSettings = this.parent.getUiState().getSettings();
        this.preview.open(this.seed);
        this.mapChanged = true;
    }

    private static void logError(Throwable error) {
        TerraSketch.LOGGER.error("Could not show the terrain", error);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        if (this.leaving) {
            this.leave(graphics);
            return;
        }

        TileStore store = this.preview.store();

        if (store == null) {
            graphics.drawCenteredString(this.font, Component.translatable("terrasketch.error"), this.width / 2, this.height / 2, TEXT);
            return;
        }

        if (this.camera == null) {
            this.camera = new Camera(0.0, store.terrain().seaLevel() + 110.0, 0.0, 0.0, -0.25);
        }

        this.fly();
        this.drawMap(store, graphics);
        this.drawWorld(graphics);
        this.drawLabels(graphics, mouseX, mouseY);
    }

    private void drawMap(TileStore store, GuiGraphics graphics) {
        if (this.mapArea.width() == 0) {
            return;
        }

        double scale = this.minecraft.getWindow().getGuiScale() * MAP_SHARPNESS;
        int revision = store.revision();
        boolean waiting = store.isBusy() && Util.getMillis() - this.lastMap > MAP_INTERVAL;

        if (this.mapChanged || this.mapRevision != revision || waiting) {
            int width = Math.max(1, (int) (this.mapArea.width() * scale));
            int height = Math.max(1, (int) (this.mapArea.height() * scale));
            MapView view = new MapView(this.view.centerX(), this.view.centerZ(), this.view.blocksPerPixel() / scale);

            if (this.mapLoop.tryRender(() -> MapRenderer.render(store, view, width, height))) {
                this.mapChanged = false;
                this.mapRevision = revision;
                this.lastMap = Util.getMillis();
            }
        }

        Frame map = this.mapLoop.take();

        if (map != null) {
            this.mapTexture.upload(map);
        }

        this.mapTexture.draw(graphics, this.mapArea);
        this.drawEye(graphics);
    }

    private void drawWorld(GuiGraphics graphics) {
        if (this.worldArea.width() == 0) {
            return;
        }

        double scale = this.minecraft.getWindow().getGuiScale();
        int ground = this.groundBelow(this.camera);
        this.preview.render(this.camera, ground, this.chunkRadius(this.camera.y() - ground),
                (int) (this.worldArea.width() * scale), (int) (this.worldArea.height() * scale));
        this.preview.renderer().blit(graphics, this.worldArea.x(), this.worldArea.y(), this.worldArea.width(), this.worldArea.height());
    }

    /** Follows the render distance option, within what is reasonable for a world that is thrown away. */
    private int chunkRadius(double aboveGround) {
        return aboveGround > HIGH ? MIN_CHUNK_RADIUS / 2
                : Math.clamp(this.minecraft.options.renderDistance().get(), MIN_CHUNK_RADIUS, MAX_CHUNK_RADIUS);
    }

    /** The hidden world has to be gone before the player can create a real one. */
    private void leave(GuiGraphics graphics) {
        if (this.preview.isStopped()) {
            this.minecraft.setScreen(this.parent);
        } else {
            graphics.drawCenteredString(this.font, Component.translatable("terrasketch.closing"), this.width / 2, this.height / 2, TEXT);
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
        }
    }

    private int groundBelow(Camera camera) {
        TileStore store = this.preview.store();
        int surface = store.terrain().seaLevel() - 1;
        return Math.max(surface, store.groundHeight((int) Math.floor(camera.x()), (int) Math.floor(camera.z()), surface));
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
            int height = this.preview.store().groundHeight(x, z, Integer.MIN_VALUE);
            mapText = Component.translatable("terrasketch.map.info", x, z, height == Integer.MIN_VALUE ? "?" : height);
        }

        Component worldText = this.worldArea.contains(mouseX, mouseY)
                ? Component.translatable("terrasketch.view.help")
                : Component.translatable("terrasketch.view.info", (int) Math.floor(this.camera.x()),
                        (int) Math.floor(this.camera.y()), (int) Math.floor(this.camera.z()));

        this.drawLabel(graphics, mapText, this.mapArea, false);
        this.drawLabel(graphics, worldText, this.worldArea, false);

        if (this.preview.hasFailed()) {
            this.drawLabel(graphics, Component.translatable("terrasketch.error"), this.mapArea, true);
        } else if (this.preview.isBusy()) {
            this.drawLabel(graphics, Component.translatable("terrasketch.loading"), this.worldArea, true);
        }
    }

    private void drawLabel(GuiGraphics graphics, Component text, Area area, boolean top) {
        if (area.width() == 0) {
            return;
        }

        int y = top ? area.y() + 4 : area.y() + area.height() - 16;
        int width = Math.min(area.width() - 8, this.font.width(text) + 8);
        graphics.fill(area.x() + 4, y, area.x() + 4 + width, y + 12, LABEL_BACKGROUND);
        graphics.enableScissor(area.x() + 4, y, area.x() + 4 + width, y + 12);
        graphics.drawString(this.font, text, area.x() + 8, y + 2, TEXT);
        graphics.disableScissor();
    }

    private boolean canUsePanels() {
        return !this.leaving && this.preview.store() != null && this.camera != null;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.canUsePanels() && button == InputConstants.MOUSE_BUTTON_LEFT) {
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
            this.camera = this.camera.turned(-dragX * 0.006, dragY * 0.006);
        }

        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (this.dragged == null) {
            return super.mouseReleased(mouseX, mouseY, button);
        }

        if (this.dragged == this.mapArea && !this.moved && this.canUsePanels()) {
            double above = this.camera.y() - this.groundBelow(this.camera);
            Camera target = this.camera.withPosition(
                    this.view.blockX(mouseX - this.mapArea.x(), this.mapArea.width()), this.camera.y(),
                    this.view.blockZ(mouseY - this.mapArea.y(), this.mapArea.height()));
            this.camera = target.withPosition(target.x(), this.groundBelow(target) + above, target.z());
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
        if (!this.leaving) {
            this.leaving = true;
            this.clearWidgets();
            this.preview.close();
            this.mapLoop.close();
            this.mapTexture.close();
        }
    }

    /** Which panels are shown. */
    private enum Layout {
        BOTH,
        MAP,
        WORLD;

        private Layout next() {
            return values()[(this.ordinal() + 1) % values().length];
        }

        private Component title() {
            return Component.translatable("terrasketch.layout." + this.name().toLowerCase(Locale.ROOT));
        }
    }
}
