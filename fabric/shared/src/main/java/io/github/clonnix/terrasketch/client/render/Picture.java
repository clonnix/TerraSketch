package io.github.clonnix.terrasketch.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.nio.ByteBuffer;

/** A texture of this mod, which can be filled, drawn into and shown on the screen. */
public final class Picture implements AutoCloseable {
    private final int width;
    private final int height;
    private final GpuTexture texture;
    private final GpuTextureView view;

    public Picture(String name, int width, int height) {
        this(name, width, height, GpuFormat.RGBA8_UNORM);
    }

    Picture(String name, int width, int height, GpuFormat format) {
        this.width = width;
        this.height = height;
        this.texture = RenderSystem.getDevice().createTexture("TerraSketch " + name,
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT, format, width, height, 1, 1);
        this.view = RenderSystem.getDevice().createTextureView(this.texture);
    }

    public int width() {
        return this.width;
    }

    public int height() {
        return this.height;
    }

    GpuTextureView view() {
        return this.view;
    }

    /** Replaces whole rows. The pixels have red in their lowest byte. */
    public void write(ByteBuffer pixels, int firstRow, int rows) {
        RenderSystem.getDevice().createCommandEncoder().writeToTexture(this.texture, pixels, 0, 0, 0, firstRow, this.width, rows);
    }

    /** Shows it on the screen. The place is in pixels of the interface and can have fractions. */
    public void show(GuiGraphicsExtractor graphics, float x, float y, float width, float height, boolean upsideDown) {
        float scale = Minecraft.getInstance().getWindow().getGuiScale();
        graphics.pose().pushMatrix().scale(1.0F / scale);
        int left = Math.round(x * scale);
        int top = Math.round(y * scale);
        graphics.blit(this.view, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST),
                left, top, left + Math.round(width * scale), top + Math.round(height * scale),
                0.0F, 1.0F, upsideDown ? 1.0F : 0.0F, upsideDown ? 0.0F : 1.0F);
        graphics.pose().popMatrix();
    }

    @Override
    public void close() {
        this.view.close();
        this.texture.close();
    }
}
