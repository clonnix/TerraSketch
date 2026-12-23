package io.github.clonnix.terrasketch.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.clonnix.terrasketch.core.ui.TerraSketchUi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** Everything about a screen that is different in other versions of the game. */
abstract class GameScreen extends BaseScreen {
    private boolean typing;

    GameScreen(Component title) {
        super(title);
    }

    protected abstract void pressed(double mouseX, double mouseY, int button);

    protected abstract void dragged(double mouseX, double mouseY, double dragX, double dragY);

    protected abstract void released(double mouseX, double mouseY, int button);

    protected abstract boolean typed(char letter);

    /** @param key null for keys without any meaning in here */
    protected abstract boolean pressed(TerraSketchUi.Key key);

    /** The game only gets letters from the system while it says that somebody types. */
    protected void setTyping(boolean typing) {
        if (this.typing != typing) {
            this.typing = typing;
            this.minecraft.onTextInputFocusChange(this, typing);
        }
    }

    @Override
    public void removed() {
        this.setTyping(false);
        super.removed();
    }

    protected static boolean isControlDown() {
        return Minecraft.getInstance().hasControlDown();
    }

    protected static boolean isShiftDown() {
        return Minecraft.getInstance().hasShiftDown();
    }

    protected static boolean isAltDown() {
        return Minecraft.getInstance().hasAltDown();
    }

    protected double forward() {
        return this.held(InputConstants.KEY_W) - this.held(InputConstants.KEY_S);
    }

    protected double sideways() {
        return this.held(InputConstants.KEY_D) - this.held(InputConstants.KEY_A);
    }

    protected double upward() {
        return this.held(InputConstants.KEY_SPACE) - this.held(InputConstants.KEY_LSHIFT);
    }

    private int held(int key) {
        return isHeld(key) ? 1 : 0;
    }

    protected void drawMessage(GuiGraphicsExtractor graphics, Component message) {
        graphics.centeredText(this.font, message, this.width / 2, this.height / 2, 0xFFFFFFFF);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean isDouble) {
        this.pressed(event.x(), event.y(), button(event));
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        this.dragged(event.x(), event.y(), dragX, dragY);
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        this.released(event.x(), event.y(), button(event));
        return true;
    }

    /** Counted from the left one, like the rest of this mod does. */
    private static int button(MouseButtonEvent event) {
        int button = event.button();
        return button == InputConstants.MOUSE_BUTTON_LEFT ? 0 : button == InputConstants.MOUSE_BUTTON_RIGHT ? 1 : button == InputConstants.MOUSE_BUTTON_MIDDLE ? 2 : 3;
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        boolean used = false;

        for (char letter : Character.toChars(event.codepoint())) {
            used |= this.typed(letter);
        }

        return used;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        TerraSketchUi.Key key = switch (event.key()) {
            case InputConstants.KEY_BACKSPACE -> TerraSketchUi.Key.BACKSPACE;
            case InputConstants.KEY_DELETE -> TerraSketchUi.Key.DELETE;
            case InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> TerraSketchUi.Key.ENTER;
            case InputConstants.KEY_ESCAPE -> TerraSketchUi.Key.ESCAPE;
            case InputConstants.KEY_V -> TerraSketchUi.Key.V;
            case InputConstants.KEY_Y -> TerraSketchUi.Key.Y;
            case InputConstants.KEY_Z -> TerraSketchUi.Key.Z;
            default -> null;
        };
        return this.pressed(key) || super.keyPressed(event);
    }
}
