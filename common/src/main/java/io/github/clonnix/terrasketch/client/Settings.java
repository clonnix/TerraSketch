package io.github.clonnix.terrasketch.client;

import io.github.clonnix.terrasketch.TerraSketch;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** What the player chose before, kept in the config folder. */
public final class Settings {
    private static final String CUTOFF = "seed_search_cutoff_percent";
    private static final int USUAL_CUTOFF = 80;

    private static int cutoff = load();

    private Settings() {
    }

    /** A seed search ends by itself once a world is at least this much like the drawing, in percent. */
    public static int cutoff() {
        return cutoff;
    }

    public static void setCutoff(int percent) {
        cutoff = percent;
    }

    private static Path file() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve(TerraSketch.MOD_ID + ".properties");
    }

    private static int load() {
        if (Files.exists(file())) {
            try (Reader reader = Files.newBufferedReader(file())) {
                Properties properties = new Properties();
                properties.load(reader);
                return Math.clamp(Integer.parseInt(properties.getProperty(CUTOFF, "" + USUAL_CUTOFF).strip()), 1, 100);
            } catch (IOException | IllegalArgumentException error) {
                TerraSketch.LOGGER.warn("Could not read the settings", error);
            }
        }

        return USUAL_CUTOFF;
    }

    public static void save() {
        try {
            Files.createDirectories(file().getParent());

            try (Writer writer = Files.newBufferedWriter(file())) {
                Properties properties = new Properties();
                properties.setProperty(CUTOFF, Integer.toString(cutoff));
                properties.store(writer, "TerraSketch. The cutoff is from 1 to 100, and 100 only stops at a perfect match.");
            }
        } catch (IOException error) {
            TerraSketch.LOGGER.warn("Could not save the settings", error);
        }
    }
}
