package io.github.clonnix.terrasketch.client.graphics;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.Settings;
import io.github.clonnix.terrasketch.core.fast.FastGenerator;
import io.github.clonnix.terrasketch.core.sketch.RoughLayout;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import net.minecraft.Util;
import org.lwjgl.glfw.GLFW;

/** A second, hidden connection to the graphics card, so that searching never gets in the way of what the game draws. */
public final class GraphicsCard {
    /** Computers without a graphics card can pretend to have one, which would only take time from the processor. */
    static final boolean ALLOW_SLOW = Boolean.getBoolean("terrasketch.allowSlowGraphics");

    private static long window;
    private static boolean prepared;
    private static volatile boolean usable = true;

    private GraphicsCard() {
    }

    /** Whether it can be used, as far as anyone knows. */
    public static boolean isUsable() {
        return usable;
    }

    /** Has to be called by the render thread before a search starts, because only that one may open windows. */
    public static void prepare() {
        if (prepared || Settings.graphics() == 0) {
            return;
        }

        prepared = true;

        // Apple stopped at a version that cannot calculate anything.
        if (Util.getPlatform() != Util.OS.OSX) {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_FOCUSED, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            window = GLFW.glfwCreateWindow(16, 16, "TerraSketch", 0L, 0L);
            GLFW.glfwDefaultWindowHints();
        }

        if (window == 0L) {
            TerraSketch.LOGGER.info("The graphics card cannot help with searching, so only the processor does");
            usable = false;
        } else {
            // Leaving the game during a search is not a crash. This does not run when a driver ends the game.
            Runtime.getRuntime().addShutdownHook(new Thread(() -> Settings.setSearching(false), "TerraSketch Shutdown"));
        }
    }

    /** For the thread that will use it. Returns null when only the processor can search. */
    public static SeedSearch.BulkScout openScout(FastGenerator generator, RoughLayout layout) {
        if (generator == null || window == 0L || !usable || Settings.graphics() == 0) {
            return null;
        }

        try {
            return new GraphicsScout(generator, layout);
        } catch (SlowCardException error) {
            usable = false;
            TerraSketch.LOGGER.info("The graphics card does not help with searching: {}", error.getMessage());
        } catch (UnsupportedOperationException error) {
            TerraSketch.LOGGER.info("The graphics card cannot search this terrain: {}", error.getMessage());
        }

        return null;
    }

    /** Connects the current thread, which only one can be at a time. */
    static void makeCurrent() {
        GLFW.glfwMakeContextCurrent(window);
    }

    static boolean isCurrent() {
        return GLFW.glfwGetCurrentContext() != 0L;
    }

    static void leave() {
        GLFW.glfwMakeContextCurrent(0L);
    }

    static final class SlowCardException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SlowCardException(String name) {
            super(name + " is not a real one");
        }
    }
}
