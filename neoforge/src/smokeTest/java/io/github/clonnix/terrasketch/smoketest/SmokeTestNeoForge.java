package io.github.clonnix.terrasketch.smoketest;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = "terrasketch_smoketest", dist = Dist.CLIENT)
public final class SmokeTestNeoForge {
    public SmokeTestNeoForge() {
        SmokeTest test = new SmokeTest();
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> test.tick());
    }
}
