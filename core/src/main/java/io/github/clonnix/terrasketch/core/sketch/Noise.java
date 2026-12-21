package io.github.clonnix.terrasketch.core.sketch;

/** Smooth random numbers that only depend on a seed and a place. */
final class Noise {
    private static final double[] GRADIENT_X = new double[16];
    private static final double[] GRADIENT_Z = new double[16];

    static {
        for (int i = 0; i < 16; i++) {
            GRADIENT_X[i] = StrictMath.cos(i * Math.PI / 8.0 + 0.2);
            GRADIENT_Z[i] = StrictMath.sin(i * Math.PI / 8.0 + 0.2);
        }
    }

    private Noise() {
    }

    /** Roughly from -1 to 1. */
    static double at(int seed, double x, double z) {
        int cellX = (int) Math.floor(x);
        int cellZ = (int) Math.floor(z);
        double partX = x - cellX;
        double partZ = z - cellZ;
        double blendX = fade(partX);
        double blendZ = fade(partZ);
        double north = lerp(slope(seed, cellX, cellZ, partX, partZ), slope(seed, cellX + 1, cellZ, partX - 1.0, partZ), blendX);
        double south = lerp(slope(seed, cellX, cellZ + 1, partX, partZ - 1.0), slope(seed, cellX + 1, cellZ + 1, partX - 1.0, partZ - 1.0), blendX);
        return lerp(north, south, blendZ) * 1.5;
    }

    /** Sharp crests that branch, from 0 to 1. Each finer layer is strongest on the crest of the one before. */
    static double ridges(int seed, double x, double z) {
        return ridges(seed, x, z, 6);
    }

    /** @param layers how many ever finer layers; each one is about half as wide as the one before */
    static double ridges(int seed, double x, double z, int layers) {
        double sum = 0.0;
        double strength = 0.5;
        double weight = 1.0;
        double frequency = 1.0;

        for (int layer = 0; layer < layers; layer++) {
            double crest = 1.0 - Math.abs(at(seed + layer * 1013, x * frequency, z * frequency));
            crest *= crest * weight;
            sum += crest * strength;
            weight = Math.clamp(crest * 1.8, 0.0, 1.0);
            strength *= 0.5;
            frequency *= 2.07;
        }

        return Math.clamp(sum * 1.18, 0.0, 1.0);
    }

    private static double slope(int seed, int cellX, int cellZ, double x, double z) {
        int hash = cellX * 0x27D4EB2D ^ cellZ * 0x165667B1 ^ seed;
        hash = (hash ^ hash >>> 15) * 0x85EBCA6B;
        hash = (hash ^ hash >>> 13) * 0xC2B2AE35;
        hash = (hash ^ hash >>> 16) >>> 28;
        return GRADIENT_X[hash] * x + GRADIENT_Z[hash] * z;
    }

    private static double fade(double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    static double lerp(double from, double to, double amount) {
        return from + (to - from) * amount;
    }

    /** Goes from 0 at the first value to 1 at the second one, without a kink at either end. */
    static double smooth(double from, double to, double value) {
        double t = Math.clamp((value - from) / (to - from), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }
}
