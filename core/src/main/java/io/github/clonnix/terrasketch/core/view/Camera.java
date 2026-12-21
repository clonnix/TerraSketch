package io.github.clonnix.terrasketch.core.view;

/**
 * The eye of the 3D view.
 *
 * @param yaw   direction in radians; zero looks north, positive turns right
 * @param pitch how far the horizon is moved down, as a part of the picture height; positive looks up
 */
public record Camera(double x, double y, double z, double yaw, double pitch) {
    private static final double MAX_PITCH = 0.9;

    public Camera turned(double yaw, double pitch) {
        return new Camera(this.x, this.y, this.z, this.yaw + yaw, Math.clamp(this.pitch + pitch, -MAX_PITCH, MAX_PITCH));
    }

    public Camera moved(double forward, double right, double up) {
        double sin = Math.sin(this.yaw);
        double cos = Math.cos(this.yaw);
        return new Camera(this.x + sin * forward + cos * right, this.y + up, this.z - cos * forward + sin * right, this.yaw, this.pitch);
    }

    public Camera withPosition(double x, double y, double z) {
        return new Camera(x, y, z, this.yaw, this.pitch);
    }
}
