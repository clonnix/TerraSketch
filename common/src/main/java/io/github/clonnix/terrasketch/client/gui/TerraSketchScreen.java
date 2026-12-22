package io.github.clonnix.terrasketch.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.ScreenButtons;
import io.github.clonnix.terrasketch.client.Settings;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.StrokeKind;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.core.view.Frame;
import io.github.clonnix.terrasketch.core.view.FrameLoop;
import io.github.clonnix.terrasketch.core.view.MapRenderer;
import io.github.clonnix.terrasketch.core.view.MapView;
import io.github.clonnix.terrasketch.worldgen.GeneratorTerrain;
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
import java.util.Map;
import java.util.WeakHashMap;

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

    /** Drawings survive going back to the create world screen. */
    private static final Map<CreateWorldScreen, Sketch> DRAFTS = new WeakHashMap<>();

    private final CreateWorldScreen parent;
    private final FrameTexture mapTexture = new FrameTexture("map");
    private final FrameLoop mapLoop = new FrameLoop("TerraSketch Map", TerraSketchScreen::logError);
    private final WorldPreview preview;

    /** What the world was opened with, to notice when the player changed something on another screen. */
    private WorldCreationContext shownSettings;
    private final SketchEditor editor;
    private SketchPanel panel;
    private boolean drawing;
    /** The drawing that the last search belongs to. */
    private Sketch shownSketch;
    private SeedSearch search;
    private boolean searchWanted;
    private Component searchResult;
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
    private int dragButton;
    private boolean moved;

    public TerraSketchScreen(CreateWorldScreen parent) {
        super(Component.translatable("terrasketch.title"));
        this.parent = parent;
        this.preview = new WorldPreview(parent);
        this.seed = parent.getUiState().getSettings().options().seed();
        this.editor = new SketchEditor(DRAFTS.getOrDefault(parent, Sketch.EMPTY));
        this.shownSketch = this.editor.sketch();
        this.preview.open(this.seed);
        this.shownSettings = parent.getUiState().getSettings();
    }

    @Override
    protected void init() {
        if (this.leaving) {
            return;
        }

        GeneratorTerrain terrain = this.preview.terrain();
        this.drawing &= terrain != null && terrain.canBeSearched();
        this.placePanels();
        this.addTopButtons();
        this.panel = null;

        if (this.drawing) {
            this.editor.startWith(terrain::typicalLandHeight);
            this.panel = new SketchPanel(this.editor, MARGIN, TOP, terrain.minY() + 8, terrain.maxHeight(),
                    this::addRenderableWidget, this::chooseId, this::toggleSearch);
            this.panel.showSearching(this.search != null || this.searchWanted);
        }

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
        int left = this.drawing ? MARGIN * 2 + SketchPanel.WIDTH : MARGIN;
        int fullWidth = this.width - left - MARGIN;
        int halfWidth = (fullWidth - MARGIN) / 2;
        Area full = new Area(left, TOP, fullWidth, panelHeight);
        Area hidden = new Area(0, 0, 0, 0);

        switch (this.layout) {
            case BOTH -> {
                this.mapArea = new Area(left, TOP, halfWidth, panelHeight);
                this.worldArea = new Area(left + MARGIN + halfWidth, TOP, halfWidth, panelHeight);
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
        int space = this.width - MARGIN * 6;
        int small = space * 17 / 100;
        int large = space - small * 4;
        int x = MARGIN;
        WorldCreationUiState state = this.parent.getUiState();

        this.addRenderableWidget(Button.builder(Component.translatable("terrasketch.button.type", state.getWorldType().describePreset()),
                button -> this.nextWorldType()).bounds(x, 5, large, 20).build());
        x += large + MARGIN;

        Button customize = this.addRenderableWidget(Button.builder(Component.translatable("selectWorld.customizeType"),
                button -> this.customize()).bounds(x, 5, small, 20).build());
        customize.active = state.getPresetEditor() != null;
        x += small + MARGIN;

        this.addRenderableWidget(Button.builder(Component.translatable("selectWorld.dataPacks"),
                button -> this.chooseDataPacks()).bounds(x, 5, small, 20).build());
        x += small + MARGIN;

        this.addRenderableWidget(Button.builder(Component.translatable("terrasketch.button.layout", this.layout.title()), button -> {
            this.layout = this.layout.next();
            this.rebuildWidgets();
        }).bounds(x, 5, small, 20).build());
        x += small + MARGIN;

        Button draw = this.addRenderableWidget(Button.builder(
                Component.translatable(this.drawing ? "terrasketch.button.done" : "terrasketch.button.draw"), button -> {
                    this.drawing = !this.drawing;

                    if (this.drawing && this.layout == Layout.WORLD) {
                        this.layout = Layout.BOTH;
                    }

                    this.rebuildWidgets();
                }).bounds(x, 5, small, 20).build());
        draw.active = this.preview.terrain() != null && this.preview.terrain().canBeSearched();
    }

    /** Mods add biomes and structures while a world starts, so the list is only complete after that. */
    private void chooseId() {
        if (!this.preview.isSettled()) {
            return;
        }

        StrokeKind kind = this.editor.kind();
        GeneratorTerrain terrain = this.preview.terrain();
        this.minecraft.setScreen(new ChoiceScreen(this, kind, kind == StrokeKind.STRUCTURE ? terrain.structures() : terrain.biomes(), id -> {
            this.editor.changeShape(shape -> shape.withId(id));
            this.editor.endShapeChange();
        }));
    }

    private void toggleSearch() {
        if (this.search != null) {
            this.finishSearch();
        } else if (this.searchWanted) {
            this.stopSearch();
        } else {
            this.searchResult = null;
            this.searchWanted = true;
            this.panel.showSearching(true);
        }
    }

    private void startSearch() {
        this.searchWanted = false;
        GeneratorTerrain terrain = this.preview.terrain();
        // Learning what heights look like takes a moment, so the first worker does it instead of the game.
        this.search = new SeedSearch(this.editor.sketch().wishes(), terrain.seaLevel(), Settings.cutoff() / 100.0,
                seed -> terrain.searchWorlds().open(seed),
                Math.max(1, Runtime.getRuntime().availableProcessors() - 1), TerraSketchScreen::logError);
    }

    private void updateSearch() {
        if (this.searchWanted && this.preview.isSettled()) {
            this.startSearch();
        } else if (this.search != null && this.search.isDone()) {
            this.finishSearch();
        }
    }

    /** Goes to the best world that was found, and moves the drawing to the place where it fits. */
    private void finishSearch() {
        SeedSearch.Match best = this.search.best();
        int seeds = this.search.triedSeeds();
        this.stopSearch();

        if (best == null) {
            // Stopped before the first seed was done, or something went wrong.
            this.searchResult = Component.translatable("terrasketch.search.nothing");
            return;
        }

        this.editor.move(best.moveX(), best.moveZ());
        this.view = new MapView(this.view.centerX() + best.moveX(), this.view.centerZ() + best.moveZ(), this.view.blocksPerPixel());
        this.camera = this.camera.withPosition(this.camera.x() + best.moveX(), this.heightAbove(this.editor.sketch()), this.camera.z() + best.moveZ());
        this.showSeed(best.seed());
        this.searchResult = Component.translatable("terrasketch.search.result", percent(best), seeds);
    }

    /** Rounded down, so only a perfect match is called 100%. */
    private static int percent(SeedSearch.Match match) {
        return match == null ? 0 : (int) (match.score() * 100.0 + 1.0e-6);
    }

    /** High enough to see everything that was drawn. */
    private double heightAbove(Sketch sketch) {
        return sketch.strokes().stream().mapToInt(stroke -> stroke.shape().high()).max().orElse(0) + 40.0;
    }

    private void stopSearch() {
        this.searchWanted = false;

        if (this.search != null) {
            this.search.close();
            this.search = null;
        }

        if (this.panel != null) {
            this.panel.showSearching(false);
        }
    }

    /** A search for the old drawing is worth nothing once the drawing changed. */
    private void followSketch() {
        if (!this.isDragging() && this.dragged == null && !this.editor.sketch().equals(this.shownSketch)) {
            this.stopSearch();
            this.searchResult = null;
            this.shownSketch = this.editor.sketch();
        }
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
        this.stopSearch();
        this.shownSketch = this.editor.sketch();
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

        this.updateSearch();
        this.followSketch();
        store = this.preview.store();

        if (store == null) {
            return;
        }

        this.fly();
        this.preview.update(this.camera, this.chunkRadius(this.camera.y() - this.groundBelow(this.camera)));
        store = this.preview.store();

        if (store == null) {
            return;
        }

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
        this.editor.draw(graphics, this.view, this.mapArea);
        this.drawEye(graphics);
    }

    private void drawWorld(GuiGraphics graphics) {
        if (this.worldArea.width() == 0) {
            return;
        }

        double scale = this.minecraft.getWindow().getGuiScale();
        int ground = this.groundBelow(this.camera);
        this.preview.render(this.camera, ground,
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
        Component mapText = Component.translatable(this.drawing ? "terrasketch.map.draw" : "terrasketch.map.help");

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

        if (this.search != null) {
            SeedSearch.Match best = this.search.best();
            this.drawLabel(graphics, Component.translatable("terrasketch.search.running", this.search.triedSeeds(),
                    percent(best), Settings.cutoff()), this.mapArea, true);
        } else if (this.searchWanted) {
            this.drawLabel(graphics, Component.translatable("terrasketch.search.waiting"), this.mapArea, true);
        } else if (this.searchResult != null) {
            this.drawLabel(graphics, this.searchResult, this.mapArea, true);
        }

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

    private double mapX(double mouseX) {
        return this.view.blockX(mouseX - this.mapArea.x(), this.mapArea.width());
    }

    private double mapZ(double mouseY) {
        return this.view.blockZ(mouseY - this.mapArea.y(), this.mapArea.height());
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.canUsePanels() && this.dragged == null) {
            this.dragged = this.mapArea.contains(mouseX, mouseY) ? this.mapArea
                    : this.worldArea.contains(mouseX, mouseY) ? this.worldArea : null;
            this.dragButton = button;
            this.moved = false;

            if (this.dragged != null) {
                this.setFocused(null);

                if (this.isDrawingLine()) {
                    this.editor.startLine(this.mapX(mouseX), this.mapZ(mouseY));
                }

                return true;
            }
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    /** The left button draws while the tools are open, and every other button still moves the map. */
    private boolean isDrawingLine() {
        return this.drawing && this.dragged == this.mapArea && this.dragButton == InputConstants.MOUSE_BUTTON_LEFT;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.dragged == null) {
            return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        }

        this.moved |= Math.abs(dragX) + Math.abs(dragY) > 0.5;

        if (this.isDrawingLine()) {
            this.editor.continueLine(this.mapX(mouseX), this.mapZ(mouseY), this.view.blocksPerPixel());
        } else if (this.dragged == this.mapArea) {
            this.view = this.view.moved(dragX, dragY);
            this.mapChanged = true;
        } else {
            this.camera = this.camera.turned(-dragX * 0.006, dragY * 0.006);
        }

        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        this.editor.endShapeChange();

        if (this.dragged == null || button != this.dragButton) {
            boolean handled = super.mouseReleased(mouseX, mouseY, button);
            this.refreshPanel();
            return handled;
        }

        if (this.isDrawingLine()) {
            this.editor.endLine(this.view.blocksPerPixel());
            this.refreshPanel();
        } else if (this.dragged == this.mapArea && !this.moved && this.canUsePanels()) {
            double above = this.camera.y() - this.groundBelow(this.camera);
            Camera target = this.camera.withPosition(this.mapX(mouseX), this.camera.y(), this.mapZ(mouseY));
            this.camera = target.withPosition(target.x(), this.groundBelow(target) + above, target.z());
        }

        this.dragged = null;
        return true;
    }

    private void refreshPanel() {
        if (this.panel != null) {
            this.panel.refresh();
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (this.drawing && this.editor.hasSelection() && hasShiftDown() && this.mapArea.contains(mouseX, mouseY)) {
            // Minecraft turns scrolling sideways on some systems while Shift is held.
            this.editor.widen(this.mapX(mouseX), this.mapZ(mouseY), Math.pow(1.15, scrollY + scrollX));
            return true;
        }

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

        if (this.drawing && !this.seedBox.isFocused()) {
            if (keyCode == GLFW.GLFW_KEY_DELETE || keyCode == GLFW.GLFW_KEY_BACKSPACE) {
                this.editor.deleteSelected();
                this.refreshPanel();
                return true;
            }

            if (keyCode == GLFW.GLFW_KEY_Z && hasControlDown()) {
                this.editor.undo();
                this.refreshPanel();
                return true;
            }
        }

        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        if (!this.leaving) {
            this.leaving = true;
            this.stopSearch();
            DRAFTS.put(this.parent, this.editor.sketch());
            Settings.save();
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
