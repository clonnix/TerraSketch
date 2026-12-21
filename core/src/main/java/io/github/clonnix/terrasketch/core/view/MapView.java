package io.github.clonnix.terrasketch.core.view;

/** Which part of the world the map shows. */
public record MapView(double centerX, double centerZ, double blocksPerPixel) {
    public static final double MIN_BLOCKS_PER_PIXEL = 0.25;
    public static final double MAX_BLOCKS_PER_PIXEL = 512.0;

    public double blockX(double pixelX, double width) {
        return this.centerX + (pixelX - width / 2.0) * this.blocksPerPixel;
    }

    public double blockZ(double pixelY, double height) {
        return this.centerZ + (pixelY - height / 2.0) * this.blocksPerPixel;
    }

    public double pixelX(double blockX, double width) {
        return (blockX - this.centerX) / this.blocksPerPixel + width / 2.0;
    }

    public double pixelY(double blockZ, double height) {
        return (blockZ - this.centerZ) / this.blocksPerPixel + height / 2.0;
    }

    public MapView moved(double pixelsX, double pixelsY) {
        return new MapView(this.centerX - pixelsX * this.blocksPerPixel, this.centerZ - pixelsY * this.blocksPerPixel, this.blocksPerPixel);
    }

    /** Zooms while the block under the given pixel stays where it is. */
    public MapView zoomed(double factor, double pixelX, double pixelY, double width, double height) {
        double next = Math.clamp(this.blocksPerPixel * factor, MIN_BLOCKS_PER_PIXEL, MAX_BLOCKS_PER_PIXEL);
        double x = this.blockX(pixelX, width);
        double z = this.blockZ(pixelY, height);
        return new MapView(x - (pixelX - width / 2.0) * next, z - (pixelY - height / 2.0) * next, next);
    }
}
