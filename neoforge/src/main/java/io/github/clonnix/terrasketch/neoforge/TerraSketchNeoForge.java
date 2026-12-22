package io.github.clonnix.terrasketch.neoforge;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.ScreenButtons;
import io.github.clonnix.terrasketch.preview.PreviewWorld;
import net.minecraft.Util;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = TerraSketch.MOD_ID, dist = Dist.CLIENT)
public final class TerraSketchNeoForge {
    public TerraSketchNeoForge() {
        NeoForge.EVENT_BUS.addListener(TerraSketchNeoForge::onScreenOpened);
        NeoForge.EVENT_BUS.addListener(TerraSketchNeoForge::onScreenRender);
        Util.ioPool().execute(PreviewWorld::deleteLeftovers);
    }

    private static void onScreenOpened(ScreenEvent.Init.Post event) {
        ScreenButtons.onScreenOpened(event.getScreen(), event::addListener);
    }

    private static void onScreenRender(ScreenEvent.Render.Pre event) {
        ScreenButtons.onScreenRender(event.getScreen());
    }
}
