package io.github.clonnix.terrasketch.client;

import io.github.clonnix.terrasketch.client.gui.TerraSketchScreen;
import io.github.clonnix.terrasketch.sketch.SketchedWorlds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;

/** Adds the buttons that lead to the map. The mod loader calls this for every screen that opens. */
public final class ScreenButtons {
    private static final int WIDTH = 90;
    private static final int HEIGHT = 20;

    private static Button createWorldButton;
    private static boolean openWhenReady;
    private static Screen returnTo;

    private ScreenButtons() {
    }

    public static void onScreenOpened(Screen screen, Consumer<AbstractWidget> widgets) {
        if (screen instanceof TitleScreen title) {
            SketchedWorlds.forget();
            widgets.accept(button(screen.width - WIDTH - 4, 4, () -> openFromTitle(title)));
        } else if (screen instanceof CreateWorldScreen createWorld) {
            createWorldButton = button(0, 0, () -> open(createWorld));
            placeCreateWorldButton(screen);
            widgets.accept(createWorldButton);

            if (openWhenReady) {
                openWhenReady = false;
                // Screens cannot be replaced while they are still being opened.
                Minecraft.getInstance().tell(() -> open(createWorld));
            }
        }
    }

    /** Shows a screen again as soon as the player is back on the create world screen. */
    public static void returnTo(Screen screen) {
        returnTo = screen;
    }

    /** The create world screen moves its own widgets on a resize instead of opening again. */
    public static void onScreenRender(Screen screen) {
        if (screen instanceof CreateWorldScreen && returnTo != null) {
            Screen next = returnTo;
            returnTo = null;
            Minecraft.getInstance().tell(() -> Minecraft.getInstance().setScreen(next));
        } else if (screen instanceof TitleScreen && returnTo != null) {
            // The player left the create world screen instead of coming back.
            returnTo.onClose();
            returnTo = null;
        }

        if (screen instanceof CreateWorldScreen && createWorldButton != null) {
            placeCreateWorldButton(screen);
        }
    }

    private static void placeCreateWorldButton(Screen screen) {
        createWorldButton.setPosition(screen.width - WIDTH - 4, screen.height - 60);
    }

    /** Only the create world screen loads the world generation of installed mods, so the map opens on top of it. */
    private static void openFromTitle(TitleScreen title) {
        openWhenReady = true;
        CreateWorldScreen.openFresh(Minecraft.getInstance(), title);
    }

    private static void open(CreateWorldScreen screen) {
        Minecraft.getInstance().setScreen(new TerraSketchScreen(screen));
    }

    private static Button button(int x, int y, Runnable action) {
        return Button.builder(Component.translatable("terrasketch.button.open"), button -> action.run())
                .bounds(x, y, WIDTH, HEIGHT)
                .build();
    }
}
