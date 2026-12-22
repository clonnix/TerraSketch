package io.github.clonnix.terrasketch.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.ScreenButtons;
import io.github.clonnix.terrasketch.client.Settings;
import io.github.clonnix.terrasketch.client.graphics.GraphicsCard;
import io.github.clonnix.terrasketch.core.sketch.RecentSpeed;
import io.github.clonnix.terrasketch.core.sketch.RoughLayout;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.sketch.StrokeKind;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.ui.Host;
import io.github.clonnix.terrasketch.core.ui.TerraSketchUi;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.core.view.Frame;
import io.github.clonnix.terrasketch.core.view.FrameLoop;
import io.github.clonnix.terrasketch.core.view.MapRenderer;
import io.github.clonnix.terrasketch.core.view.MapView;
import io.github.clonnix.terrasketch.worldgen.GeneratorTerrain;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.PresetEditor;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.WorldOptions;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;

/** Shows the world that is about to be created as a map or in 3D, with everything to draw and search on top of it. */
public final class TerraSketchScreen extends Screen {
    private static final int TEXT = 0xFFFFFFFF;

    /** Map pixels per screen pixel. Half is sharp enough and four times less work. */
    private static final double MAP_SHARPNESS = 0.5;
    private static final int MIN_CHUNK_RADIUS = 4;
    private static final int MAX_CHUNK_RADIUS = 12;
    /** Single blocks cannot be seen from higher than this, so fewer real chunks are made there. */
    private static final double HIGH = 350.0;
    private static final long MAP_INTERVAL = 500L;
    private static final long PROGRESS_INTERVAL = 250L;

    /** Drawings survive going back to the create world screen. */
    private static final Map<CreateWorldScreen, Sketch> DRAFTS = new WeakHashMap<>();

    private final CreateWorldScreen parent;
    private final TerraSketchUi ui;
    private final FrameTexture mapTexture = new FrameTexture();
    private final FrameTexture drawingTexture = new FrameTexture();
    private final FrameTexture panelTexture = new FrameTexture();
    private final FrameLoop mapLoop = new FrameLoop("TerraSketch Map", TerraSketchScreen::logError);
    private final WorldPreview preview;

    /** What the world was opened with, to notice when the player changed something on another screen. */
    private WorldCreationContext shownSettings;
    /** The drawing that the last search belongs to. */
    private Sketch shownSketch;
    private SeedSearch search;
    private RecentSpeed speed;
    private boolean searchWanted;
    private CompletableFuture<TerraSketchUi.Result> finishing;
    private String notice = "";
    private long lastProgress;
    private boolean leaving;
    private long seed;
    private Camera camera;

    private MapView shownView;
    private int mapRevision = -1;
    private long lastMap;
    private long lastRender;

    public TerraSketchScreen(CreateWorldScreen parent) {
        super(Component.translatable("terrasketch.title"));
        this.parent = parent;
        this.preview = new WorldPreview(parent);
        this.seed = parent.getUiState().getSettings().options().seed();
        this.ui = new TerraSketchUi(new Game(), DRAFTS.getOrDefault(parent, Sketch.EMPTY));
        this.shownSketch = this.ui.editor().sketch();
        this.preview.open(this.seed);
        this.shownSettings = parent.getUiState().getSettings();
    }

    // The world

    private void openWorld() {
        this.shownSettings = this.parent.getUiState().getSettings();
        this.stopSearch();
        this.shownSketch = this.ui.editor().sketch();
        this.preview.open(this.seed);
        this.shownView = null;
        this.ui.repaint();
    }

    private void showSeed(long seed) {
        this.seed = seed;
        this.openWorld();
    }

    /** Opens the world again if anything that shapes it was changed. */
    private void followSettings() {
        if (this.parent.getUiState().getSettings() != this.shownSettings) {
            this.ui.clearResult();
            this.openWorld();
        }
    }

    /** Called when this screen is shown, also after another one was in between. */
    @Override
    public void added() {
        this.followSettings();
    }

    private static void logError(Throwable error) {
        TerraSketch.LOGGER.error("Could not show the terrain", error);
    }

    // The search

    private void startSearch() {
        this.searchWanted = false;
        GraphicsCard.prepare();
        GeneratorTerrain terrain = this.preview.terrain();
        // Learning what heights look like takes a moment, so the first worker does it instead of the game.
        this.speed = new RecentSpeed();
        this.search = new SeedSearch(this.ui.editor().sketch().wishes(), terrain.seaLevel(), Settings.cutoff() / 100.0,
                new SearchedWorlds(terrain), Runtime.getRuntime().availableProcessors(), TerraSketchScreen::logError);
    }

    private void updateSearch() {
        if (this.searchWanted && this.preview.isSettled()) {
            this.startSearch();
        }

        if (this.finishing != null) {
            if (this.finishing.isDone()) {
                this.showResult();
            }
        } else if (this.search != null) {
            if (this.search.isDone()) {
                this.finishSearch();
            } else if (Util.getMillis() - this.lastProgress > PROGRESS_INTERVAL) {
                this.lastProgress = Util.getMillis();
                SeedSearch.Match best = this.search.best();
                long seeds = this.search.triedSeeds();
                this.ui.showProgress(new TerraSketchUi.Progress(seeds, this.speed.add(seeds, this.search.seconds()), this.search.bulkState(),
                        best == null ? -1 : TerraSketchUi.percent(best.score()), best != null && best.complete()));
            }
        }
    }

    /** Stops searching, and looks up what the best world has at every point. */
    private void finishSearch() {
        SeedSearch search = this.search;
        SeedSearch.Match best = search.best();
        search.close();

        if (best == null) {
            // Stopped before the first seed was done, or something went wrong.
            this.stopSearch();
            this.notice = I18n.get("terrasketch.result.none");
            return;
        }

        this.finishing = CompletableFuture.supplyAsync(() -> new TerraSketchUi.Result(best, search.triedSeeds(), search.report(best)), Util.backgroundExecutor());
    }

    /** Goes to the best world that was found, and moves the drawing to the place where it fits. */
    private void showResult() {
        CompletableFuture<TerraSketchUi.Result> finished = this.finishing;
        this.stopSearch();
        TerraSketchUi.Result result;

        try {
            result = finished.join();
        } catch (RuntimeException error) {
            logError(error);
            this.notice = I18n.get("terrasketch.error");
            return;
        }

        SeedSearch.Match match = result.match();
        MapView view = this.ui.view();
        this.ui.editor().move(match.moveX(), match.moveZ());
        this.ui.setView(new MapView(view.centerX() + match.moveX(), view.centerZ() + match.moveZ(), view.blocksPerPixel()));
        this.camera = this.cameraFor(this.ui.editor().sketch());
        this.showSeed(match.seed());
        this.ui.showResult(result);
    }

    /** Where everything that was drawn can be seen from. */
    private Camera cameraFor(Sketch sketch) {
        List<Stroke.Point> points = sketch.strokes().stream().flatMap(stroke -> stroke.points().stream()).toList();
        double lowX = points.stream().mapToDouble(Stroke.Point::x).min().orElse(0.0);
        double highX = points.stream().mapToDouble(Stroke.Point::x).max().orElse(0.0);
        double highZ = points.stream().mapToDouble(Stroke.Point::z).max().orElse(0.0);
        double height = points.stream().mapToDouble(Stroke.Point::height).max().orElse(80.0);
        double away = Math.max(500.0, (highX - lowX) * 0.45);
        return new Camera((lowX + highX) / 2.0, height + 60.0 + away * 0.08, highZ + away, 0.0, -0.14);
    }

    private void stopSearch() {
        this.searchWanted = false;
        this.finishing = null;

        if (this.search != null) {
            this.search.close();
            this.search = null;
        }

        this.ui.stopShowingSearch();
    }

    /** A search for the old drawing is worth nothing once the drawing changed. */
    private void followSketch() {
        if (!this.isDragging() && !this.ui.editor().sketch().equals(this.shownSketch)) {
            this.stopSearch();
            this.ui.clearResult();
            this.notice = "";
            this.shownSketch = this.ui.editor().sketch();
        }
    }

    // Drawing the screen

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, this.height, 0xFF15191A);

        if (this.leaving) {
            this.leave(graphics);
            return;
        }

        Window window = this.minecraft.getWindow();
        this.ui.resize(window.getWidth(), window.getHeight());

        if (this.preview.store() != null) {
            this.renderWorld(graphics, window);
        } else {
            this.ui.showInfo("", I18n.get("terrasketch.error"));
        }

        Frame[] frames = this.ui.paint();

        if (frames[0] != null) {
            this.drawingTexture.upload(frames[0]);
        }

        if (frames[1] != null) {
            this.panelTexture.upload(frames[1]);
        }

        this.drawingTexture.draw(graphics, this.pixelWidth(window), this.pixelHeight(window));
        this.panelTexture.draw(graphics, this.pixelWidth(window), this.pixelHeight(window));
    }

    private float pixelWidth(Window window) {
        return (float) (window.getWidth() / window.getGuiScale());
    }

    private float pixelHeight(Window window) {
        return (float) (window.getHeight() / window.getGuiScale());
    }

    private void renderWorld(GuiGraphics graphics, Window window) {
        TileStore store = this.preview.store();

        if (this.camera == null) {
            this.camera = new Camera(0.0, store.terrain().seaLevel() + 110.0, 0.0, 0.0, -0.25);
        }

        Integer landHeight = this.ui.editor().isStarted() ? null : this.preview.landHeight();

        if (landHeight != null) {
            this.ui.editor().startWith(landHeight);
        }

        this.followSketch();
        this.updateSearch();

        if (this.preview.store() == null) {
            return;
        }

        this.fly();
        this.preview.update(this.camera, this.chunkRadius(this.camera.y() - this.groundBelow(this.camera)));
        store = this.preview.store();

        if (store == null) {
            return;
        }

        if (this.ui.isFlying()) {
            this.preview.render(this.camera, this.groundBelow(this.camera), window.getWidth(), window.getHeight());
            this.preview.renderer().blit(graphics, 0.0F, 0.0F, this.pixelWidth(window), this.pixelHeight(window));
        } else {
            this.renderMap(store, window);
            this.mapTexture.draw(graphics, this.pixelWidth(window), this.pixelHeight(window));
            this.ui.showCamera(this.camera.x(), this.camera.z(), this.camera.yaw());
            double[] small = this.ui.smallView();

            if (small != null) {
                double scale = this.ui.scale();
                double gui = scale / window.getGuiScale();
                this.preview.render(this.camera, this.groundBelow(this.camera), (int) Math.round(small[2] * scale), (int) Math.round(small[3] * scale));
                this.preview.renderer().blit(graphics, (float) (small[0] * gui), (float) (small[1] * gui), (float) (small[2] * gui), (float) (small[3] * gui));
            }
        }

        this.showInfo(store);
    }

    private void renderMap(TileStore store, Window window) {
        int revision = store.revision();
        boolean waiting = store.isBusy() && Util.getMillis() - this.lastMap > MAP_INTERVAL;
        MapView view = this.ui.view();

        if (!view.equals(this.shownView) || this.mapRevision != revision || waiting) {
            int width = Math.max(1, (int) (window.getWidth() * MAP_SHARPNESS));
            int height = Math.max(1, (int) (window.getHeight() * MAP_SHARPNESS));
            MapView scaled = new MapView(view.centerX(), view.centerZ(), view.blocksPerPixel() / this.ui.scale() / MAP_SHARPNESS);

            if (this.mapLoop.tryRender(() -> MapRenderer.render(store, scaled, width, height))) {
                this.shownView = view;
                this.mapRevision = revision;
                this.lastMap = Util.getMillis();
            }
        }

        Frame map = this.mapLoop.take();

        if (map != null) {
            this.mapTexture.upload(map);
        }
    }

    private void showInfo(TileStore store) {
        String info;

        if (this.ui.isFlying()) {
            info = this.ui.isOverPanel() ? I18n.get("terrasketch.view.info", (int) Math.floor(this.camera.x()), (int) Math.floor(this.camera.y()), (int) Math.floor(this.camera.z()))
                    : I18n.get("terrasketch.view.help");
        } else if (this.ui.isOverPanel()) {
            info = I18n.get("terrasketch.map.help");
        } else {
            int x = (int) Math.floor(this.ui.blockX());
            int z = (int) Math.floor(this.ui.blockZ());
            int height = store.groundHeight(x, z, Integer.MIN_VALUE);
            info = I18n.get("terrasketch.map.info", x, z, height == Integer.MIN_VALUE ? "?" : height);
        }

        boolean busy = this.ui.isFlying() ? this.preview.isBusy() : store.isBusy();
        this.ui.showInfo(info, this.preview.hasFailed() ? I18n.get("terrasketch.error") : !this.notice.isEmpty() ? this.notice : busy ? I18n.get("terrasketch.loading") : "");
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
        Camera next = this.camera;

        if (!this.ui.isTyping() && !hasControlDown()) {
            double speed = (12.0 + Math.max(0.0, this.camera.y() - this.groundBelow(this.camera)) * 1.5) * seconds;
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

    // Input

    private double pixels(double gui) {
        return gui * this.minecraft.getWindow().getGuiScale();
    }

    private boolean isUsable() {
        return !this.leaving && this.ui.width() > 0.0;
    }

    @Override
    public void mouseMoved(double mouseX, double mouseY) {
        if (this.isUsable() && !this.isDragging()) {
            this.ui.mouseMoved(this.pixels(mouseX), this.pixels(mouseY));
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.isUsable()) {
            this.setDragging(true);
            this.ui.mousePressed(this.pixels(mouseX), this.pixels(mouseY), button);
        }

        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.isUsable() && !this.ui.mouseDragged(this.pixels(mouseX), this.pixels(mouseY)) && this.ui.isFlying() && this.camera != null) {
            this.camera = this.camera.turned(-dragX * 0.006, dragY * 0.006);
        }

        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        this.setDragging(false);

        if (this.isUsable() && this.ui.mouseReleased(this.pixels(mouseX), this.pixels(mouseY), button) && this.camera != null && this.preview.store() != null) {
            double above = this.camera.y() - this.groundBelow(this.camera);
            Camera target = this.camera.withPosition(this.ui.blockX(), this.camera.y(), this.ui.blockZ());
            this.camera = target.withPosition(target.x(), this.groundBelow(target) + above, target.z());
        }

        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        // Minecraft turns scrolling sideways on some systems while Shift is held.
        return this.isUsable() && this.ui.mouseScrolled(scrollY + (hasShiftDown() ? scrollX : 0.0), hasShiftDown());
    }

    @Override
    public boolean charTyped(char letter, int modifiers) {
        return this.isUsable() && this.ui.charTyped(letter);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        TerraSketchUi.Key key = switch (keyCode) {
            case GLFW.GLFW_KEY_BACKSPACE -> TerraSketchUi.Key.BACKSPACE;
            case GLFW.GLFW_KEY_DELETE -> TerraSketchUi.Key.DELETE;
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> TerraSketchUi.Key.ENTER;
            case GLFW.GLFW_KEY_ESCAPE -> TerraSketchUi.Key.ESCAPE;
            case GLFW.GLFW_KEY_V -> TerraSketchUi.Key.V;
            case GLFW.GLFW_KEY_Y -> TerraSketchUi.Key.Y;
            case GLFW.GLFW_KEY_Z -> TerraSketchUi.Key.Z;
            default -> null;
        };

        if (this.isUsable() && (key != null && this.ui.keyPressed(key, hasControlDown()) || this.ui.isTyping())) {
            return true;
        }

        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        if (!this.leaving) {
            this.leaving = true;
            this.stopSearch();
            DRAFTS.put(this.parent, this.ui.editor().sketch());
            Settings.save();
            this.preview.close();
            this.mapLoop.close();
            this.mapTexture.close();
            this.drawingTexture.close();
            this.panelTexture.close();
            this.ui.close();
        }
    }

    /** Only opens the generator once the search asks for it. */
    private record SearchedWorlds(GeneratorTerrain terrain) implements SeedSearch.Worlds {
        @Override
        public SeedSearch.World open(long seed) {
            return this.terrain.searchWorlds().open(seed);
        }

        @Override
        public SeedSearch.Scout openScout(RoughLayout layout) {
            return this.terrain.searchWorlds().openScout(layout);
        }

        @Override
        public SeedSearch.BulkScout openBulkScout(RoughLayout layout) {
            return GraphicsCard.openScout(this.terrain.fastGenerator(), layout);
        }
    }

    /** What the buttons of the screen do. */
    private final class Game implements Host {
        @Override
        public String text(String key, Object... values) {
            return I18n.get("terrasketch." + key, values);
        }

        @Override
        public String worldType() {
            return TerraSketchScreen.this.parent.getUiState().getWorldType().describePreset().getString();
        }

        @Override
        public void nextWorldType() {
            WorldCreationUiState state = TerraSketchScreen.this.parent.getUiState();
            // Holding Alt also offers rare types, like on the create world screen.
            List<WorldCreationUiState.WorldTypeEntry> types = new ArrayList<>(hasAltDown() ? state.getAltPresetList() : state.getNormalPresetList());

            if (!types.isEmpty()) {
                state.setWorldType(types.get((types.indexOf(state.getWorldType()) + 1) % types.size()));
                TerraSketchScreen.this.followSettings();
            }
        }

        @Override
        public boolean canCustomize() {
            return TerraSketchScreen.this.parent.getUiState().getPresetEditor() != null;
        }

        /** Opens the game's own screen for the world type, and comes back here afterwards. */
        @Override
        public void customize() {
            CreateWorldScreen parent = TerraSketchScreen.this.parent;
            PresetEditor editor = parent.getUiState().getPresetEditor();

            if (editor != null) {
                ScreenButtons.returnTo(TerraSketchScreen.this);
                TerraSketchScreen.this.minecraft.setScreen(editor.createEditScreen(parent, parent.getUiState().getSettings()));
            }
        }

        @Override
        public void chooseDataPacks() {
            CreateWorldScreen parent = TerraSketchScreen.this.parent;
            ScreenButtons.returnTo(TerraSketchScreen.this);
            parent.openDataPackSelectionScreen(parent.getUiState().getSettings().dataConfiguration());
        }

        @Override
        public void back() {
            TerraSketchScreen.this.onClose();
        }

        private GeneratorTerrain terrain() {
            return TerraSketchScreen.this.preview.terrain();
        }

        @Override
        public boolean canSearch() {
            return this.terrain() != null && this.terrain().canBeSearched();
        }

        @Override
        public int lowest() {
            return this.terrain() == null ? -56 : this.terrain().minY() + 8;
        }

        @Override
        public int highest() {
            return this.terrain() == null ? 304 : this.terrain().maxHeight();
        }

        @Override
        public int seaLevel() {
            return this.terrain() == null ? 63 : this.terrain().seaLevel();
        }

        /** Mods add biomes and structures while a world starts, so the list is only complete after that. */
        @Override
        public List<String> choices(StrokeKind kind) {
            return !TerraSketchScreen.this.preview.isSettled() ? List.of() : kind == StrokeKind.STRUCTURE ? this.terrain().structures() : this.terrain().biomes();
        }

        @Override
        public String choiceName(StrokeKind kind, String id) {
            if (id == null) {
                return this.text(kind.hasHeights() ? "choice.any" : "choice.none");
            }

            ResourceLocation location = ResourceLocation.parse(id);
            String key = Util.makeDescriptionId("biome", location);

            if (kind != StrokeKind.STRUCTURE && I18n.exists(key)) {
                return I18n.get(key);
            }

            // The game has no names for structures, so this makes one out of the id.
            String words = location.getPath().replace('_', ' ').replace('/', ' ');
            return words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1);
        }

        @Override
        public long seed() {
            return TerraSketchScreen.this.seed;
        }

        @Override
        public void showSeed(String text) {
            TerraSketchScreen.this.ui.clearResult();
            TerraSketchScreen.this.showSeed(WorldOptions.parseSeed(text).orElse(TerraSketchScreen.this.seed));
        }

        @Override
        public void showRandomSeed() {
            TerraSketchScreen.this.ui.clearResult();
            TerraSketchScreen.this.showSeed(WorldOptions.randomSeed());
        }

        @Override
        public void useSeed() {
            TerraSketchScreen.this.parent.getUiState().setSeed(Long.toString(TerraSketchScreen.this.seed));
            TerraSketchScreen.this.onClose();
        }

        @Override
        public void startSearch() {
            TerraSketchScreen.this.stopSearch();
            TerraSketchScreen.this.notice = "";
            TerraSketchScreen.this.searchWanted = true;
            TerraSketchScreen.this.ui.showWaiting();
        }

        @Override
        public void stopSearch() {
            if (TerraSketchScreen.this.search != null && TerraSketchScreen.this.finishing == null) {
                TerraSketchScreen.this.finishSearch();
            } else if (TerraSketchScreen.this.searchWanted) {
                TerraSketchScreen.this.stopSearch();
            }
        }

        @Override
        public int cutoff() {
            return Settings.cutoff();
        }

        @Override
        public void setCutoff(int percent) {
            Settings.setCutoff(percent);
        }

        @Override
        public int graphics() {
            return GraphicsCard.isUsable() ? Settings.graphics() : -1;
        }

        @Override
        public void setGraphics(int percent) {
            Settings.setGraphics(percent);
        }

        @Override
        public void copy(String text) {
            TerraSketchScreen.this.minecraft.keyboardHandler.setClipboard(text);
        }

        @Override
        public String paste() {
            return TerraSketchScreen.this.minecraft.keyboardHandler.getClipboard();
        }
    }
}
