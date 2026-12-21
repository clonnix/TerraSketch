package io.github.clonnix.terrasketch.neoforge;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.ScreenButtons;
import io.github.clonnix.terrasketch.preview.PreviewWorld;
import io.github.clonnix.terrasketch.sketch.SketchedWorlds;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.LevelEvent;

@Mod(value = TerraSketch.MOD_ID, dist = Dist.CLIENT)
public final class TerraSketchNeoForge {
    public TerraSketchNeoForge() {
        NeoForge.EVENT_BUS.addListener(TerraSketchNeoForge::onScreenOpened);
        NeoForge.EVENT_BUS.addListener(TerraSketchNeoForge::onScreenRender);
        NeoForge.EVENT_BUS.addListener(TerraSketchNeoForge::onSpawnChosen);
        NeoForge.EVENT_BUS.addListener(TerraSketchNeoForge::onLevelLoaded);
        Util.ioPool().execute(PreviewWorld::deleteLeftovers);
    }

    private static void onScreenOpened(ScreenEvent.Init.Post event) {
        ScreenButtons.onScreenOpened(event.getScreen(), event::addListener);
    }

    private static void onScreenRender(ScreenEvent.Render.Pre event) {
        ScreenButtons.onScreenRender(event.getScreen());
    }

    /** In a new world this is the first moment that the level exists, and right after it chunks are made. */
    private static void onSpawnChosen(LevelEvent.CreateSpawnPosition event) {
        if (event.getLevel() instanceof ServerLevel level) {
            SketchedWorlds.onLevelOpened(level);
            BlockPos spawn = SketchedWorlds.findSpawn(level);

            if (spawn != null) {
                event.getSettings().setSpawn(spawn, 0.0F);
                event.setCanceled(true);
            }
        }
    }

    private static void onLevelLoaded(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level) {
            SketchedWorlds.onLevelOpened(level);
        }
    }
}
