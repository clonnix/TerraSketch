package io.github.clonnix.terrasketch.client.gui;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.core.view.Frame;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/** Puts finished frames on the screen. Only used on the render thread. */
final class FrameTexture implements AutoCloseable {
    private final ResourceLocation id;
    private DynamicTexture texture;
    private int width;
    private int height;

    FrameTexture(String name) {
        this.id = TerraSketch.id("dynamic/" + name);
    }

    void upload(Frame frame) {
        if (this.texture == null || this.width != frame.width() || this.height != frame.height()) {
            this.width = frame.width();
            this.height = frame.height();
            this.texture = new DynamicTexture(new NativeImage(this.width, this.height, false));
            Minecraft.getInstance().getTextureManager().register(this.id, this.texture);
        }

        NativeImage image = this.texture.getPixels();

        if (image == null) {
            return;
        }

        int[] pixels = frame.pixels();

        for (int i = 0; i < pixels.length; i++) {
            int color = pixels[i];
            // The game stores pixels with red and blue swapped.
            int swapped = color & 0xFF00FF00 | (color & 0xFF) << 16 | color >> 16 & 0xFF;
            image.setPixelRGBA(i % this.width, i / this.width, swapped);
        }

        this.texture.upload();
    }

    void draw(GuiGraphics graphics, Area area) {
        if (this.texture != null) {
            graphics.blit(this.id, area.x(), area.y(), area.width(), area.height(), 0.0F, 0.0F,
                    this.width, this.height, this.width, this.height);
        }
    }

    @Override
    public void close() {
        if (this.texture != null) {
            Minecraft.getInstance().getTextureManager().release(this.id);
            this.texture = null;
        }
    }
}
