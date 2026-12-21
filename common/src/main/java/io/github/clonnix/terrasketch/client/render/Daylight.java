package io.github.clonnix.terrasketch.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.DynamicTexture;

/** The light of a clear day. The game only has a light texture while a world is open. */
final class Daylight implements AutoCloseable {
    private static final int LEVELS = 16;

    private final DynamicTexture texture = new DynamicTexture(new NativeImage(LEVELS, LEVELS, false));

    Daylight() {
        NativeImage image = this.texture.getPixels();

        for (int sky = 0; sky < LEVELS; sky++) {
            for (int block = 0; block < LEVELS; block++) {
                float day = brightness(sky);
                float torch = brightness(block) * 1.4F;
                int red = color(torch + day);
                int green = color(torch * ((torch * 0.6F + 0.4F) * 0.6F + 0.4F) + day);
                int blue = color(torch * (torch * torch * 0.6F + 0.4F) + day);
                image.setPixelRGBA(block, sky, 0xFF000000 | blue << 16 | green << 8 | red);
            }
        }

        this.texture.upload();
        this.texture.setFilter(true, false);
    }

    int texture() {
        return this.texture.getId();
    }

    private static float brightness(int level) {
        float part = level / 15.0F;
        return part / (4.0F - 3.0F * part);
    }

    /** The game's own curve, with the brightness option in the middle. */
    private static int color(float value) {
        float clamped = Math.clamp(value * 0.96F + 0.03F, 0.0F, 1.0F);
        float inverse = 1.0F - clamped;
        float bright = 1.0F - inverse * inverse * inverse * inverse;
        return (int) (Math.clamp((clamped + bright) / 2.0F * 0.96F + 0.03F, 0.0F, 1.0F) * 255.0F);
    }

    @Override
    public void close() {
        this.texture.close();
    }
}
