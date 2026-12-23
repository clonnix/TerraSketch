package io.github.clonnix.terrasketch.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** What even the versions of the game that are close to each other do not have in common. */
abstract class BaseScreen extends Screen {
    BaseScreen(Component title) {
        super(title);
    }

    protected abstract void draw(GuiGraphicsExtractor graphics);

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        this.draw(graphics);
    }

    static boolean isHeld(int key) {
        return InputConstants.isKeyDown(Minecraft.getInstance().getWindow(), key);
    }
}
