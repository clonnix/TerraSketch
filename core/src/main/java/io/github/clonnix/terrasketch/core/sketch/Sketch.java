package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayList;
import java.util.List;

/** Everything that was drawn on the map. */
public record Sketch(List<Stroke> strokes) {
    public static final Sketch EMPTY = new Sketch(List.of());

    public Sketch {
        strokes = List.copyOf(strokes);
    }

    public boolean isEmpty() {
        return this.strokes.isEmpty();
    }

    /** Without strokes that do not ask for anything, such as a biome that was not chosen yet. */
    public Sketch wishes() {
        return new Sketch(this.strokes.stream().filter(Sketch::isWish).toList());
    }

    public static boolean isWish(Stroke stroke) {
        return stroke.kind().hasHeights() || stroke.shape().id() != null;
    }

    public Sketch with(Stroke stroke) {
        List<Stroke> next = new ArrayList<>(this.strokes);
        next.add(stroke);
        return new Sketch(next);
    }

    public Sketch replaced(int index, Stroke stroke) {
        List<Stroke> next = new ArrayList<>(this.strokes);
        next.set(index, stroke);
        return new Sketch(next);
    }

    public Sketch without(int index) {
        List<Stroke> next = new ArrayList<>(this.strokes);
        next.remove(index);
        return new Sketch(next);
    }

    public Sketch moved(double x, double z) {
        return new Sketch(this.strokes.stream().map(stroke -> stroke.moved(x, z)).toList());
    }
}
