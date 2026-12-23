package io.github.clonnix.terrasketch.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.preview.BuiltChunk;
import io.github.clonnix.terrasketch.preview.PreviewWorld;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.level.ChunkPos;
import org.joml.Matrix4f;

/**
 * Draws the world into a picture of its own: real chunks around the eye and simplified terrain behind them. The
 * picture is only drawn again when something changed.
 */
public final class WorldRenderer implements AutoCloseable {
    private static final double VIEW_DISTANCE = 12000.0;
    private static final float FIELD_OF_VIEW = (float) Math.toRadians(70.0);
    private static final int SKY = 0x78A7FF;
    private static final int HORIZON = 0xC0D8FF;
    /** Seen below the horizon through water, where the sea is too deep or too far away to see its ground. */
    private static final int DEEP = 0x080E1E;
    private static final int CHUNK_UPLOADS_PER_FRAME = 4;

    private final DistantTerrain distant = new DistantTerrain();
    private final NearChunks near = new NearChunks();
    private final ChunkMask mask = new ChunkMask();
    private Picture colors;
    private Picture depth;
    private Camera lastCamera;
    private ChunkPos maskCenter;
    private boolean maskChanged;
    private boolean changed = true;

    /** Removes everything that was drawn before, for another world. */
    public void clearChunks() {
        this.near.clear();
        this.maskChanged = true;
    }

    /** To be called for chunks that the preview world let go. */
    public void removeChunk(ChunkPos pos) {
        this.maskChanged |= this.near.remove(pos);
    }

    /** How many real chunks can be seen. */
    public int chunks() {
        return this.near.size();
    }

    public boolean isBusy() {
        return this.distant.isBusy();
    }

    /**
     * Draws the picture if needed.
     *
     * @param world where real chunks come from, or null while there is none
     */
    public void render(TileStore store, PreviewWorld world, Camera camera, double groundHeight, int width, int height) {
        this.changed |= this.distant.update(store, camera, VIEW_DISTANCE);
        this.changed |= !camera.equals(this.lastCamera);
        this.lastCamera = camera;
        this.takeChunks(world);
        this.updateMask(camera);

        if (this.colors == null || this.colors.width() != width || this.colors.height() != height) {
            this.closePictures();
            this.colors = new Picture("3D view", width, height);
            this.depth = new Picture("3D view depth", width, height, GpuFormat.D32_FLOAT);
            this.changed = true;
        }

        if (this.changed) {
            this.changed = false;
            this.draw(camera, groundHeight);
        }
    }

    private void takeChunks(PreviewWorld world) {
        for (int i = 0; world != null && i < CHUNK_UPLOADS_PER_FRAME; i++) {
            BuiltChunk chunk = world.poll();

            if (chunk == null) {
                return;
            }

            this.near.add(chunk);
            this.maskChanged = true;
        }
    }

    private void updateMask(Camera camera) {
        ChunkPos center = new ChunkPos((int) Math.floor(camera.x()) >> 4, (int) Math.floor(camera.z()) >> 4);

        if (this.maskChanged || !center.equals(this.maskCenter)) {
            this.mask.update(center, this.near.positions());
            this.maskCenter = center;
            this.maskChanged = false;
            this.changed = true;
        }
    }

    private void draw(Camera camera, double groundHeight) {
        // Distant terrain needs a near plane that is as far away as possible, or it starts to flicker.
        float nearPlane = (float) Math.clamp((camera.y() - groundHeight) * 0.05, 0.1, 3.0);
        // The planes are swapped, see Pipelines.
        Matrix4f transform = new Matrix4f().setPerspective(FIELD_OF_VIEW, (float) this.colors.width() / this.colors.height(),
                (float) VIEW_DISTANCE * 1.5F, nearPlane, RenderSystem.getDevice().getDeviceInfo().isZZeroToOne());
        transform.rotateX((float) -camera.pitch()).rotateY((float) camera.yaw());

        Drawing drawing = new Drawing(transform, HORIZON, (float) VIEW_DISTANCE * 0.15F, (float) VIEW_DISTANCE);

        try (Vertices vertices = new Vertices(16 * 16 * Vertices.VERTEX_SIZE)) {
            addSky(vertices, camera);

            try (Mesh sky = new Mesh("TerraSketch sky", vertices)) {
                drawing.add(Pipelines.SKY, sky);
                this.distant.draw(drawing, camera, this.mask);
                this.near.draw(drawing, camera);
                drawing.draw(this.colors, this.depth, DEEP, this.mask.picture());
            }
        }
    }

    /** Pale at the horizon and blue above, like in the game. */
    private static void addSky(Vertices vertices, Camera camera) {
        // Terrain ends a little below the horizon when the eye is high up, and the haze has to reach that far.
        float end = (float) (-Math.max(0.0, camera.y() + 64.0) / VIEW_DISTANCE * 100.0) - 0.5F;
        int sides = 16;

        for (int i = 0; i < sides; i++) {
            float x1 = (float) Math.cos(i * Math.TAU / sides) * 100.0F;
            float z1 = (float) Math.sin(i * Math.TAU / sides) * 100.0F;
            float x2 = (float) Math.cos((i + 1) * Math.TAU / sides) * 100.0F;
            float z2 = (float) Math.sin((i + 1) * Math.TAU / sides) * 100.0F;
            addBand(vertices, x1, z1, x2, z2, end - 2.0F, DEEP, end, HORIZON);
            addBand(vertices, x1, z1, x2, z2, end, HORIZON, 0.0F, HORIZON);
            addBand(vertices, x1, z1, x2, z2, 0.0F, HORIZON, 45.0F, SKY);
            vertices.add(x1, 45.0F, z1, swapped(SKY), 0.0F, 0.0F);
            vertices.add(x2, 45.0F, z2, swapped(SKY), 0.0F, 0.0F);
            vertices.add(0.0F, 45.0F, 0.0F, swapped(SKY), 0.0F, 0.0F);
            vertices.add(0.0F, 45.0F, 0.0F, swapped(SKY), 0.0F, 0.0F);
        }
    }

    private static void addBand(Vertices vertices, float x1, float z1, float x2, float z2, float bottom, int bottomColor, float top, int topColor) {
        vertices.add(x1, bottom, z1, swapped(bottomColor), 0.0F, 0.0F);
        vertices.add(x2, bottom, z2, swapped(bottomColor), 0.0F, 0.0F);
        vertices.add(x2, top, z2, swapped(topColor), 0.0F, 0.0F);
        vertices.add(x1, top, z1, swapped(topColor), 0.0F, 0.0F);
    }

    /** With red in the lowest byte. */
    private static int swapped(int color) {
        return 0xFF000000 | (color & 0xFF) << 16 | color & 0xFF00 | color >> 16 & 0xFF;
    }

    /** Puts the picture on the screen, in GUI pixels. */
    public void blit(GuiGraphicsExtractor graphics, float x, float y, float width, float height) {
        if (this.colors != null) {
            this.colors.show(graphics, x, y, width, height, true);
        }
    }

    private void closePictures() {
        if (this.colors != null) {
            this.colors.close();
            this.depth.close();
            this.colors = null;
        }
    }

    @Override
    public void close() {
        this.distant.close();
        this.near.close();
        this.mask.close();
        this.closePictures();
    }
}
