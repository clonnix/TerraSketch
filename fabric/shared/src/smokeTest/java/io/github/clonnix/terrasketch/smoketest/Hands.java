package io.github.clonnix.terrasketch.smoketest;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;

/** Does what a player would do, in the way that this version of the game wants it. */
final class Hands {
    private Hands() {
    }

    /** The screen that is open, or null. */
    static Screen screen() {
        return Minecraft.getInstance().gui.screen();
    }

    /** Whether the game is still starting. */
    static boolean isLoading() {
        return Minecraft.getInstance().gui.overlay() != null;
    }

    private static MouseButtonEvent left(double x, double y) {
        return new MouseButtonEvent(x, y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0));
    }

    static void press(Screen screen, double x, double y) {
        screen.mouseClicked(left(x, y), false);
    }

    static void drag(Screen screen, double x, double y, double moveX, double moveY) {
        screen.mouseDragged(left(x, y), moveX, moveY);
    }

    static void release(Screen screen, double x, double y) {
        screen.mouseReleased(left(x, y));
    }

    static void press(AbstractButton button) {
        button.onPress(new KeyEvent(InputConstants.KEY_RETURN, 0, 0));
    }

    static void backspace(Screen screen) {
        screen.keyPressed(new KeyEvent(InputConstants.KEY_BACKSPACE, 0, 0));
    }

    static void enter(Screen screen) {
        screen.keyPressed(new KeyEvent(InputConstants.KEY_RETURN, 0, 0));
    }

    static void type(Screen screen, String text) {
        text.chars().forEach(letter -> screen.charTyped(new CharacterEvent(letter)));
    }

    /** The graphics card sends it back a little later. */
    static void takeScreenshot(Path file) {
        Screenshot.takeScreenshot(Minecraft.getInstance().gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                image.writeToFile(file);
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        });
    }
}
