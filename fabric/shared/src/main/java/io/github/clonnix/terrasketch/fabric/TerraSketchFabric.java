package io.github.clonnix.terrasketch.fabric;

import io.github.clonnix.terrasketch.client.ScreenButtons;
import io.github.clonnix.terrasketch.preview.PreviewWorld;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.util.Util;

public final class TerraSketchFabric implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ScreenEvents.AFTER_INIT.register((minecraft, screen, width, height) -> {
            ScreenButtons.onScreenOpened(screen, Screens.getWidgets(screen)::add);
            ScreenEvents.beforeTick(screen).register(ScreenButtons::onScreenRender);
        });
        Util.ioPool().execute(PreviewWorld::deleteLeftovers);
    }
}
