package io.github.clonnix.terrasketch.client.gui;

/** A rectangle on the screen, in GUI pixels. */
record Area(int x, int y, int width, int height) {
    boolean contains(double pointX, double pointY) {
        return pointX >= this.x && pointY >= this.y && pointX < this.x + this.width && pointY < this.y + this.height;
    }
}
