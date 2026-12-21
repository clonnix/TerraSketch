package io.github.clonnix.terrasketch.core.mesh;

/** Receives the rectangles of a mesh. */
@FunctionalInterface
public interface FaceSink {
    /**
     * One side of the box between two corners. X and Z are relative to the tile, Y is not.
     *
     * @param tint 0xRRGGBB, mixed with the texture
     */
    void face(Side side, Texture texture, int tint, float minX, float minY, float minZ, float maxX, float maxY, float maxZ);
}
