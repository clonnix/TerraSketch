package io.github.clonnix.terrasketch.smoketest;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;

public final class SmokeTestFabric implements ClientModInitializer {
    private SmokeTest test;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(minecraft -> {
            if (this.test == null) {
                this.test = new SmokeTest();
            }

            this.test.tick();
        });
    }
}
