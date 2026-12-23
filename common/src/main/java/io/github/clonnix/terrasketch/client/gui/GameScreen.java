package io.github.clonnix.terrasketch.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.clonnix.terrasketch.core.ui.TerraSketchUi;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Everything about a screen that is different in other versions of the game. */
abstract class GameScreen extends Screen {
    GameScreen(Component title) {
        super(title);
    }

    protected abstract void draw(GuiGraphics graphics);

    protected abstract void pressed(double mouseX, double mouseY, int button);

    protected abstract void dragged(double mouseX, double mouseY, double dragX, double dragY);

    protected abstract void released(double mouseX, double mouseY, int button);

    protected abstract boolean typed(char letter);

    /** @param key null for keys without any meaning in here */
    protected abstract boolean pressed(TerraSketchUi.Key key);

    /** Some systems need to know when a player types text. This one does not. */
    protected void setTyping(boolean typing) {
    }

    protected static boolean isControlDown() {
        return hasControlDown();
    }

    protected static boolean isShiftDown() {
        return hasShiftDown();
    }

    protected static boolean isAltDown() {
        return hasAltDown();
    }

    protected double forward() {
        return this.held(GLFW.GLFW_KEY_W) - this.held(GLFW.GLFW_KEY_S);
    }

    protected double sideways() {
        return this.held(GLFW.GLFW_KEY_D) - this.held(GLFW.GLFW_KEY_A);
    }

    protected double upward() {
        return this.held(GLFW.GLFW_KEY_SPACE) - this.held(GLFW.GLFW_KEY_LEFT_SHIFT);
    }

    private int held(int key) {
        return InputConstants.isKeyDown(this.minecraft.getWindow().getWindow(), key) ? 1 : 0;
    }

    protected void drawMessage(GuiGraphics graphics, Component message) {
        graphics.drawCenteredString(this.font, message, this.width / 2, this.height / 2, 0xFFFFFFFF);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.draw(graphics);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        this.pressed(mouseX, mouseY, button);
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        this.dragged(mouseX, mouseY, dragX, dragY);
        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        this.released(mouseX, mouseY, button);
        return true;
    }

    @Override
    public boolean charTyped(char letter, int modifiers) {
        return this.typed(letter);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        TerraSketchUi.Key key = switch (keyCode) {
            case GLFW.GLFW_KEY_BACKSPACE -> TerraSketchUi.Key.BACKSPACE;
            case GLFW.GLFW_KEY_DELETE -> TerraSketchUi.Key.DELETE;
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> TerraSketchUi.Key.ENTER;
            case GLFW.GLFW_KEY_ESCAPE -> TerraSketchUi.Key.ESCAPE;
            case GLFW.GLFW_KEY_V -> TerraSketchUi.Key.V;
            case GLFW.GLFW_KEY_Y -> TerraSketchUi.Key.Y;
            case GLFW.GLFW_KEY_Z -> TerraSketchUi.Key.Z;
            default -> null;
        };
        return this.pressed(key) || super.keyPressed(keyCode, scanCode, modifiers);
    }
}
