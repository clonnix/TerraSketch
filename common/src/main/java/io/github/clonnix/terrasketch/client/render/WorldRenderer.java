package io.github.clonnix.terrasketch.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.preview.BuiltChunk;
import io.github.clonnix.terrasketch.preview.PreviewWorld;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.level.ChunkPos;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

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

    private RenderTarget target;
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

        if (this.target == null || this.target.width != width || this.target.height != height) {
            if (this.target != null) {
                this.target.destroyBuffers();
            }

            this.target = new TextureTarget(width, height, true, Minecraft.ON_OSX);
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
        Matrix4f projection = new Matrix4f().setPerspective(FIELD_OF_VIEW, (float) this.target.width / this.target.height,
                nearPlane, (float) VIEW_DISTANCE * 1.5F);
        Matrix4f view = new Matrix4f().rotationX((float) -camera.pitch()).rotateY((float) camera.yaw());

        RenderSystem.backupProjectionMatrix();
        RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN);
        this.target.setClearColor(red(DEEP), green(DEEP), blue(DEEP), 1.0F);
        this.target.clear(Minecraft.ON_OSX);
        this.target.bindWrite(true);

        RenderSystem.disableBlend();
        this.drawSky(view, camera);

        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.setShaderFogColor(red(HORIZON), green(HORIZON), blue(HORIZON), 1.0F);
        RenderSystem.setShaderFogStart((float) VIEW_DISTANCE * 0.15F);
        RenderSystem.setShaderFogEnd((float) VIEW_DISTANCE);
        this.distant.draw(camera, view, projection, this.mask);
        this.near.draw(camera, view, projection);

        // Some blocks leave holes in the alpha channel, and the menu must not shine through those.
        RenderSystem.colorMask(false, false, false, true);
        RenderSystem.clearColor(0.0F, 0.0F, 0.0F, 1.0F);
        RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT, Minecraft.ON_OSX);
        RenderSystem.colorMask(true, true, true, true);

        // The menu is drawn without any fog.
        RenderSystem.setShaderFogStart(Float.MAX_VALUE);
        RenderSystem.setShaderFogEnd(Float.MAX_VALUE);
        RenderSystem.setShaderFogColor(0.0F, 0.0F, 0.0F, 0.0F);
        RenderSystem.restoreProjectionMatrix();
        Minecraft.getInstance().getMainRenderTarget().bindWrite(true);
    }

    /** Pale at the horizon and blue above, like in the game. */
    private void drawSky(Matrix4f view, Camera camera) {
        // Terrain ends a little below the horizon when the eye is high up, and the haze has to reach that far.
        float end = (float) (-Math.max(0.0, camera.y() + 64.0) / VIEW_DISTANCE * 100.0) - 0.5F;
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.getModelViewStack().pushMatrix().identity();
        RenderSystem.applyModelViewMatrix();
        BufferBuilder builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        int sides = 16;

        for (int i = 0; i < sides; i++) {
            float x1 = (float) Math.cos(i * Math.TAU / sides) * 100.0F;
            float z1 = (float) Math.sin(i * Math.TAU / sides) * 100.0F;
            float x2 = (float) Math.cos((i + 1) * Math.TAU / sides) * 100.0F;
            float z2 = (float) Math.sin((i + 1) * Math.TAU / sides) * 100.0F;
            builder.addVertex(view, x1, 0.0F, z1).setColor(0xFF000000 | HORIZON);
            builder.addVertex(view, x2, 0.0F, z2).setColor(0xFF000000 | HORIZON);
            builder.addVertex(view, x2, end, z2).setColor(0xFF000000 | HORIZON);
            builder.addVertex(view, x1, end, z1).setColor(0xFF000000 | HORIZON);
            builder.addVertex(view, x1, end, z1).setColor(0xFF000000 | HORIZON);
            builder.addVertex(view, x2, end, z2).setColor(0xFF000000 | HORIZON);
            builder.addVertex(view, x2, end - 2.0F, z2).setColor(0xFF000000 | DEEP);
            builder.addVertex(view, x1, end - 2.0F, z1).setColor(0xFF000000 | DEEP);
            builder.addVertex(view, x1, 0.0F, z1).setColor(0xFF000000 | HORIZON);
            builder.addVertex(view, x2, 0.0F, z2).setColor(0xFF000000 | HORIZON);
            builder.addVertex(view, x2, 45.0F, z2).setColor(0xFF000000 | SKY);
            builder.addVertex(view, x1, 45.0F, z1).setColor(0xFF000000 | SKY);
            builder.addVertex(view, x1, 45.0F, z1).setColor(0xFF000000 | SKY);
            builder.addVertex(view, x2, 45.0F, z2).setColor(0xFF000000 | SKY);
            builder.addVertex(view, 0.0F, 45.0F, 0.0F).setColor(0xFF000000 | SKY);
            builder.addVertex(view, 0.0F, 45.0F, 0.0F).setColor(0xFF000000 | SKY);
        }

        BufferUploader.drawWithShader(builder.buildOrThrow());
        RenderSystem.getModelViewStack().popMatrix();
        RenderSystem.applyModelViewMatrix();
    }

    /** Puts the picture on the screen, in GUI pixels. */
    public void blit(GuiGraphics graphics, float x, float y, float width, float height) {
        if (this.target == null) {
            return;
        }

        graphics.flush();
        Matrix4f pose = graphics.pose().last().pose();
        RenderSystem.disableBlend();
        RenderSystem.disableDepthTest();
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.setShaderTexture(0, this.target.getColorTextureId());
        BufferBuilder builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        builder.addVertex(pose, x, y, 0.0F).setUv(0.0F, 1.0F);
        builder.addVertex(pose, x, y + height, 0.0F).setUv(0.0F, 0.0F);
        builder.addVertex(pose, x + width, y + height, 0.0F).setUv(1.0F, 0.0F);
        builder.addVertex(pose, x + width, y, 0.0F).setUv(1.0F, 1.0F);
        BufferUploader.drawWithShader(builder.buildOrThrow());
        RenderSystem.enableDepthTest();
    }

    private static float red(int color) {
        return (color >> 16 & 0xFF) / 255.0F;
    }

    private static float green(int color) {
        return (color >> 8 & 0xFF) / 255.0F;
    }

    private static float blue(int color) {
        return (color & 0xFF) / 255.0F;
    }

    @Override
    public void close() {
        this.distant.close();
        this.near.close();
        this.mask.close();

        if (this.target != null) {
            this.target.destroyBuffers();
        }
    }
}
