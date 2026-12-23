package io.github.clonnix.terrasketch.client.gui;

import io.github.clonnix.terrasketch.client.render.Picture;
import io.github.clonnix.terrasketch.core.view.Frame;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Puts finished frames on the screen. Only used on the render thread. */
final class FrameTexture implements AutoCloseable {
    private Picture picture;
    private int[] shown;

    /** Only sends the rows that are different, because most changes are small. */
    void upload(Frame frame) {
        int width = frame.width();
        int height = frame.height();
        int[] pixels = frame.pixels();
        int first = 0;
        int last = height - 1;

        if (this.picture == null || this.picture.width() != width || this.picture.height() != height) {
            this.close();
            this.picture = new Picture("interface", width, height);
        } else {
            int difference = Arrays.mismatch(pixels, this.shown);

            if (difference < 0) {
                return;
            }

            first = difference / width;

            while (Arrays.equals(pixels, last * width, (last + 1) * width, this.shown, last * width, (last + 1) * width)) {
                last--;
            }
        }

        this.shown = pixels.clone();
        ByteBuffer bytes = MemoryUtil.memAlloc((last - first + 1) * width * Integer.BYTES);

        for (int i = first * width; i < (last + 1) * width; i++) {
            // The graphics card wants red and blue swapped.
            int color = pixels[i];
            bytes.putInt(color & 0xFF00FF00 | (color & 0xFF) << 16 | color >> 16 & 0xFF);
        }

        this.picture.write(bytes.flip(), first, last - first + 1);
        MemoryUtil.memFree(bytes);
    }

    /** Fills a rectangle, given in GUI pixels. The size can have fractions, so every pixel of the frame gets one on the screen. */
    void draw(GuiGraphicsExtractor graphics, float width, float height) {
        if (this.picture != null) {
            this.picture.show(graphics, 0.0F, 0.0F, width, height, false);
        }
    }

    @Override
    public void close() {
        if (this.picture != null) {
            this.picture.close();
            this.picture = null;
        }
    }
}
