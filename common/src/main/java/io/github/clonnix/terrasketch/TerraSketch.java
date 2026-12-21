package io.github.clonnix.terrasketch;

import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class TerraSketch {
    public static final String MOD_ID = "terrasketch";
    public static final Logger LOGGER = LoggerFactory.getLogger("TerraSketch");

    private TerraSketch() {
    }

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
    }
}
