package io.github.clonnix.terrasketch.core.view;

/** A finished picture, as 0xAARRGGBB from the top left. */
public record Frame(int[] pixels, int width, int height) {
}
