package io.github.clonnix.terrasketch.client.render;

/** The light of a clear day. The game itself only has that while a world is open. */
public final class Daylight {
    /** Sixteen levels of light with sixteen steps between them, for the light of torches and the sky. */
    private static final int STEPS = 241;
    private static final int[] COLORS = new int[STEPS * STEPS];

    static {
        for (int sky = 0; sky < STEPS; sky++) {
            for (int block = 0; block < STEPS; block++) {
                float day = brightness(sky);
                float torch = brightness(block) * 1.4F;
                int red = color(torch + day);
                int green = color(torch * ((torch * 0.6F + 0.4F) * 0.6F + 0.4F) + day);
                int blue = color(torch * (torch * torch * 0.6F + 0.4F) + day);
                COLORS[sky * STEPS + block] = blue << 16 | green << 8 | red;
            }
        }
    }

    private Daylight() {
    }

    private static float brightness(int step) {
        float part = step / (STEPS - 1.0F);
        return part / (4.0F - 3.0F * part);
    }

    /** The game's own curve, with the brightness option in the middle. */
    private static int color(float value) {
        float clamped = Math.clamp(value * 0.96F + 0.03F, 0.0F, 1.0F);
        float inverse = 1.0F - clamped;
        float bright = 1.0F - inverse * inverse * inverse * inverse;
        return (int) (Math.clamp((clamped + bright) / 2.0F * 0.96F + 0.03F, 0.0F, 1.0F) * 255.0F);
    }

    /**
     * How a color looks in some light.
     *
     * @param color transparency, red, green and blue, from the highest to the lowest bits
     * @param light the way the game writes it, with the light of torches in the lower half and the sky in the upper half
     * @return with red in the lowest byte
     */
    public static int shine(int color, int light) {
        int lit = COLORS[Math.min(light >> 16 & 0xFF, STEPS - 1) * STEPS + Math.min(light & 0xFF, STEPS - 1)];
        return color & 0xFF000000 | part(color, lit >> 16) << 16 | part(color >> 8, lit >> 8) << 8 | part(color >> 16, lit);
    }

    private static int part(int color, int light) {
        return (color & 0xFF) * (light & 0xFF) / 255;
    }
}
