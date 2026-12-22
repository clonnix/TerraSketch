package io.github.clonnix.terrasketch.client.gui;

import io.github.clonnix.terrasketch.client.Settings;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.sketch.StrokeKind;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** The tools and sliders next to the map. A small window at the largest scale has room for twelve rows. */
final class SketchPanel {
    static final int WIDTH = 100;

    private static final int ROW = 14;
    private static final int HEIGHT = 13;
    private static final int GAP = 2;
    private static final int WIDEST = 8000;

    private final SketchEditor editor;
    private final Map<StrokeKind, Button> tools = new EnumMap<>(StrokeKind.class);
    private final NumberSlider width;
    private final NumberSlider edge;
    private final NumberSlider low;
    private final NumberSlider high;
    private final Button biome;
    private final NumberSlider cutoff;
    private final Button undo;
    private final Button delete;
    private final Button search;

    SketchPanel(SketchEditor editor, int x, int y, int lowest, int highest, Consumer<AbstractWidget> widgets, Runnable onChoice, Runnable onSearch) {
        this.editor = editor;
        int half = (WIDTH - GAP) / 2;
        int row = y;
        int column = 0;

        for (StrokeKind kind : new StrokeKind[]{StrokeKind.MOUNTAINS, StrokeKind.HILLS, StrokeKind.LAND, StrokeKind.SEA,
                StrokeKind.RIVER, StrokeKind.CANYON, StrokeKind.BIOME, StrokeKind.STRUCTURE}) {
            Button button = Button.builder(Component.translatable("terrasketch.tool." + kind.name().toLowerCase(Locale.ROOT)), pressed -> {
                editor.choose(kind);
                this.refresh();
            }).bounds(x + column * (half + GAP), row, half, HEIGHT).build();
            this.tools.put(kind, button);
            widgets.accept(button);
            column++;

            if (column == 2) {
                column = 0;
                row += ROW;
            }
        }

        row += 2;

        this.width = new NumberSlider(x, row, WIDTH, HEIGHT, "terrasketch.slider.width", 4, WIDEST, true,
                value -> editor.changeShape(shape -> shape.withWidth(value)));
        this.edge = new NumberSlider(x, row + ROW, WIDTH, HEIGHT, "terrasketch.slider.edge", 4, WIDEST / 4, true,
                value -> editor.changeShape(shape -> shape.withEdge(value)));
        this.low = new NumberSlider(x, row + ROW * 2, WIDTH, HEIGHT, "terrasketch.slider.low", lowest, highest, false,
                value -> this.changeHeight(shape -> shape.withLow(value)));
        this.high = new NumberSlider(x, row + ROW * 3, WIDTH, HEIGHT, "terrasketch.slider.high", lowest, highest, false,
                value -> this.changeHeight(shape -> shape.withHigh(value)));
        widgets.accept(this.width);
        widgets.accept(this.edge);
        widgets.accept(this.low);
        widgets.accept(this.high);
        row += ROW * 4;

        this.biome = Button.builder(CommonComponents.EMPTY, pressed -> onChoice.run()).bounds(x, row, WIDTH, HEIGHT).build();
        widgets.accept(this.biome);
        row += ROW;

        this.undo = Button.builder(Component.translatable("terrasketch.button.undo"), pressed -> {
            editor.undo();
            this.refresh();
        }).bounds(x, row, half, HEIGHT).build();
        widgets.accept(this.undo);

        this.delete = Button.builder(CommonComponents.EMPTY, pressed -> {
            if (editor.hasSelection()) {
                editor.deleteSelected();
            } else {
                editor.clear();
            }

            this.refresh();
        }).bounds(x + half + GAP, row, half, HEIGHT).build();
        widgets.accept(this.delete);
        row += ROW + 2;

        this.cutoff = new NumberSlider(x, row, WIDTH, HEIGHT, "terrasketch.slider.cutoff", 50, 100, false, Settings::setCutoff);
        this.cutoff.show(Settings.cutoff());
        widgets.accept(this.cutoff);
        row += ROW;

        this.search = Button.builder(Component.translatable("terrasketch.button.search"), pressed -> onSearch.run())
                .bounds(x, row, WIDTH, HEIGHT).build();
        widgets.accept(this.search);
        this.refresh();
    }

    private void changeHeight(UnaryOperator<Stroke.Shape> change) {
        this.editor.changeShape(change);
        // The lowest height pushes the highest one along, and the other way around.
        this.low.show(this.editor.shape().low());
        this.high.show(this.editor.shape().high());
    }

    void showSearching(boolean searching) {
        this.search.setMessage(Component.translatable(searching ? "terrasketch.button.stop" : "terrasketch.button.search"));
    }

    /** Shows the settings of whatever is selected now. */
    void refresh() {
        StrokeKind kind = this.editor.kind();
        Stroke.Shape shape = this.editor.shape();
        this.tools.forEach((tool, button) -> button.active = tool != kind || this.editor.hasSelection());
        this.width.show((int) shape.width());
        this.edge.show((int) shape.edge());
        this.edge.active = kind.hasEdge();
        this.low.show(shape.low());
        this.low.active = kind.hasHeights();
        this.high.show(shape.high());
        this.high.active = kind.hasHeights();
        this.biome.setMessage(ChoiceScreen.name(kind, shape.id()));
        this.undo.active = this.editor.canUndo();
        this.delete.active = !this.editor.sketch().isEmpty();
        this.delete.setMessage(Component.translatable(this.editor.hasSelection() ? "terrasketch.button.delete" : "terrasketch.button.clear"));
        this.search.active = !this.editor.sketch().wishes().isEmpty();
    }
}
