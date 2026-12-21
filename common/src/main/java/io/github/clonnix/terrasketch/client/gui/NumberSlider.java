package io.github.clonnix.terrasketch.client.gui;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.function.IntConsumer;

/** A slider for whole numbers. Large ranges can grow faster towards the end, so small numbers stay easy to pick. */
final class NumberSlider extends AbstractSliderButton {
    private final String key;
    private final int lowest;
    private final int highest;
    private final boolean growing;
    private final IntConsumer onChange;

    NumberSlider(int x, int y, int width, int height, String key, int lowest, int highest, boolean growing, IntConsumer onChange) {
        super(x, y, width, height, CommonComponents.EMPTY, 0.0);
        this.key = key;
        this.lowest = lowest;
        this.highest = highest;
        this.growing = growing;
        this.onChange = onChange;
        this.updateMessage();
    }

    /** Shows a number without telling anyone that it changed. */
    void show(int number) {
        double clamped = Math.clamp(number, this.lowest, this.highest);
        this.value = this.growing
                ? Math.log(clamped / this.lowest) / Math.log((double) this.highest / this.lowest)
                : (clamped - this.lowest) / (this.highest - this.lowest);
        this.updateMessage();
    }

    private int number() {
        return (int) Math.round(this.growing
                ? this.lowest * Math.pow((double) this.highest / this.lowest, this.value)
                : this.lowest + (this.highest - this.lowest) * this.value);
    }

    @Override
    protected void updateMessage() {
        this.setMessage(Component.translatable(this.key, this.number()));
    }

    @Override
    protected void applyValue() {
        this.onChange.accept(this.number());
    }
}
