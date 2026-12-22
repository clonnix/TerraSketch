package io.github.clonnix.terrasketch.client.gui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.github.clonnix.terrasketch.core.view.Frame;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import org.joml.Matrix4f;

import java.util.Arrays;

/** Puts finished frames on the screen. Only used on the render thread. */
final class FrameTexture implements AutoCloseable {
    private DynamicTexture texture;
    private int[] shown;
    private int width;
    private int height;

    /** Only sends the rows that are different, because most changes are small. */
    void upload(Frame frame) {
        if (this.texture == null || this.width != frame.width() || this.height != frame.height()) {
            this.close();
            this.width = frame.width();
            this.height = frame.height();
            this.texture = new DynamicTexture(new NativeImage(this.width, this.height, true));
            this.shown = new int[this.width * this.height];
        }

        NativeImage image = this.texture.getPixels();

        if (image == null) {
            return;
        }

        int[] pixels = frame.pixels();
        int first = this.height;
        int last = -1;

        for (int y = 0; y < this.height; y++) {
            int from = y * this.width;
            int start = Arrays.mismatch(pixels, from, from + this.width, this.shown, from, from + this.width);

            if (start < 0) {
                continue;
            }

            first = Math.min(first, y);
            last = y;

            for (int x = start; x < this.width; x++) {
                int color = pixels[from + x];

                if (color != this.shown[from + x]) {
                    this.shown[from + x] = color;
                    // The game stores pixels with red and blue swapped.
                    image.setPixelRGBA(x, y, color & 0xFF00FF00 | (color & 0xFF) << 16 | color >> 16 & 0xFF);
                }
            }
        }

        if (last >= 0) {
            this.texture.bind();
            image.upload(0, 0, first, 0, first, this.width, last - first + 1, false, false);
        }
    }

    /** Fills a rectangle, given in GUI pixels. The size can have fractions, so every pixel of the frame gets one on the screen. */
    void draw(GuiGraphics graphics, float width, float height) {
        if (this.texture == null) {
            return;
        }

        graphics.flush();
        Matrix4f pose = graphics.pose().last().pose();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.setShaderTexture(0, this.texture.getId());
        BufferBuilder builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        builder.addVertex(pose, 0.0F, 0.0F, 0.0F).setUv(0.0F, 0.0F);
        builder.addVertex(pose, 0.0F, height, 0.0F).setUv(0.0F, 1.0F);
        builder.addVertex(pose, width, height, 0.0F).setUv(1.0F, 1.0F);
        builder.addVertex(pose, width, 0.0F, 0.0F).setUv(1.0F, 0.0F);
        BufferUploader.drawWithShader(builder.buildOrThrow());
        RenderSystem.disableBlend();
        RenderSystem.enableDepthTest();
    }

    @Override
    public void close() {
        if (this.texture != null) {
            this.texture.close();
            this.texture = null;
        }
    }
}
