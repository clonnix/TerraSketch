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
    private static final String GRAPHICS = "graphics_card_percent";
    private static final int USUAL_GRAPHICS = 100;
    /** Only in the file while the graphics card is searching, so it is still there after a crash. */
    private static final String SEARCHING = "graphics_card_is_searching";

    private static int cutoff = USUAL_CUTOFF;
    private static volatile int graphics = USUAL_GRAPHICS;
    private static boolean searching;

    static {
        load();
    }

    private Settings() {
    }

    /** A seed search ends by itself once a world is at least this much like the drawing, in percent. */
    public static int cutoff() {
        return cutoff;
    }

    public static void setCutoff(int percent) {
        cutoff = percent;
    }

    /** How much of the time a seed search may use the graphics card, in percent. */
    public static int graphics() {
        return graphics;
    }

    public static void setGraphics(int percent) {
        graphics = percent;
    }

    /** Some drivers crash when they have to calculate. The next start then leaves the graphics card alone. */
    public static synchronized void setSearching(boolean value) {
        searching = value;
        save();
    }

    private static Path file() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve(TerraSketch.MOD_ID + ".properties");
    }

    private static void load() {
        if (Files.exists(file())) {
            try (Reader reader = Files.newBufferedReader(file())) {
                Properties properties = new Properties();
                properties.load(reader);
                cutoff = Math.clamp(Integer.parseInt(properties.getProperty(CUTOFF, "" + USUAL_CUTOFF).strip()), 1, 100);
                graphics = Math.clamp(Integer.parseInt(properties.getProperty(GRAPHICS, "" + USUAL_GRAPHICS).strip()), 0, 100);

                if (Boolean.parseBoolean(properties.getProperty(SEARCHING))) {
                    graphics = 0;
                    TerraSketch.LOGGER.warn("The game stopped while the graphics card was searching, so it is turned off for searching. The slider turns it on again");
                }
            } catch (IOException | IllegalArgumentException error) {
                TerraSketch.LOGGER.warn("Could not read the settings", error);
            }
        }
    }

    public static synchronized void save() {
        try {
            Files.createDirectories(file().getParent());

            try (Writer writer = Files.newBufferedWriter(file())) {
                Properties properties = new Properties();
                properties.setProperty(CUTOFF, Integer.toString(cutoff));
                properties.setProperty(GRAPHICS, Integer.toString(graphics));

                if (searching) {
                    properties.setProperty(SEARCHING, "true");
                }

                properties.store(writer, "TerraSketch. The cutoff is from 1 to 100, and 100 only stops at a perfect match. The graphics card is not used at 0.");
            }
        } catch (IOException error) {
            TerraSketch.LOGGER.warn("Could not save the settings", error);
        }
    }
}
