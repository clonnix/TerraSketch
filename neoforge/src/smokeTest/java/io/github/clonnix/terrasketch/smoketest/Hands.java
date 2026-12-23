package io.github.clonnix.terrasketch.smoketest;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.Screen;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Path;

/** Does what a player would do, in the way that this version of the game wants it. */
final class Hands {
    private Hands() {
    }

    /** The screen that is open, or null. */
    static Screen screen() {
        return Minecraft.getInstance().screen;
    }

    /** Whether the game is still starting. */
    static boolean isLoading() {
        return Minecraft.getInstance().getOverlay() != null;
    }

    static void press(Screen screen, double x, double y) {
        screen.mouseClicked(x, y, 0);
    }

    static void drag(Screen screen, double x, double y, double moveX, double moveY) {
        screen.mouseDragged(x, y, 0, moveX, moveY);
    }

    static void release(Screen screen, double x, double y) {
        screen.mouseReleased(x, y, 0);
    }

    static void press(AbstractButton button) {
        button.onPress();
    }

    static void backspace(Screen screen) {
        screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0);
    }

    static void enter(Screen screen) {
        screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
    }

    static void type(Screen screen, String text) {
        text.chars().forEach(letter -> screen.charTyped((char) letter, 0));
    }

    static void takeScreenshot(Path file) throws IOException {
        try (NativeImage image = Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget())) {
            image.writeToFile(file);
        }
    }
}
