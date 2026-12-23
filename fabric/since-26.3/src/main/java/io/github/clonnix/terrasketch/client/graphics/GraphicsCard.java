package io.github.clonnix.terrasketch.client.graphics;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.client.Settings;
import io.github.clonnix.terrasketch.core.fast.FastGenerator;
import io.github.clonnix.terrasketch.core.sketch.RoughLayout;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import net.minecraft.util.Util;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_EventFilter;

/**
 * A second, hidden connection to the graphics card, so that searching never gets in the way of what the game draws. It
 * always uses OpenGL, also when the game itself draws with Vulkan.
 */
public final class GraphicsCard {
    /** Computers without a graphics card can pretend to have one, which would only take time from the processor. */
    static final boolean ALLOW_SLOW = Boolean.getBoolean("terrasketch.allowSlowGraphics");

    private static long window;
    private static long context;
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
            open();
        }

        if (context == 0L) {
            TerraSketch.LOGGER.info("The graphics card cannot help with searching, so only the processor does");
            usable = false;
        } else {
            // Leaving the game during a search is not a crash. This does not run when a driver ends the game.
            Runtime.getRuntime().addShutdownHook(new Thread(() -> Settings.setSearching(false), "TerraSketch Shutdown"));
        }
    }

    private static void open() {
        long gameWindow = SDLVideo.SDL_GL_GetCurrentWindow();
        long gameContext = SDLVideo.SDL_GL_GetCurrentContext();
        SDLVideo.SDL_GL_ResetAttributes();
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MAJOR_VERSION, 4);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MINOR_VERSION, 3);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_PROFILE_MASK, SDLVideo.SDL_GL_CONTEXT_PROFILE_CORE);
        window = SDLVideo.SDL_CreateWindow("TerraSketch", 16, 16, SDLVideo.SDL_WINDOW_OPENGL | SDLVideo.SDL_WINDOW_HIDDEN);

        if (window != 0L) {
            context = SDLVideo.SDL_GL_CreateContext(window);
        }

        if (context == 0L) {
            TerraSketch.LOGGER.info("There is no OpenGL 4.3: {}", SDLError.SDL_GetError());
        }

        // The new context is used by this thread right away, and the game still needs its own one.
        SDLVideo.SDL_GL_MakeCurrent(gameWindow, gameContext);
        SDLVideo.SDL_GL_ResetAttributes();
        forgetEvents();
    }

    /** The game thinks that every event is about its own window, and would take over the size of this one. */
    private static void forgetEvents() {
        if (window == 0L) {
            return;
        }

        int id = SDLVideo.SDL_GetWindowID(window);
        SDLEvents.SDL_PumpEvents();

        try (SDL_EventFilter filter = SDL_EventFilter.create((data, address) -> {
            SDL_Event event = SDL_Event.create(address);
            int type = event.type();
            return type < SDLEvents.SDL_EVENT_WINDOW_FIRST || type > SDLEvents.SDL_EVENT_WINDOW_LAST || event.window().windowID() != id;
        })) {
            SDLEvents.SDL_FilterEvents(filter, 0L);
        }
    }

    /** For the thread that will use it. Returns null when only the processor can search. */
    public static SeedSearch.BulkScout openScout(FastGenerator generator, RoughLayout layout) {
        if (generator == null || context == 0L || !usable || Settings.graphics() == 0) {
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
        SDLVideo.SDL_GL_MakeCurrent(window, context);
    }

    static boolean isCurrent() {
        return SDLVideo.SDL_GL_GetCurrentContext() != 0L;
    }

    static void leave() {
        SDLVideo.SDL_GL_MakeCurrent(0L, 0L);
    }

    static final class SlowCardException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SlowCardException(String name) {
            super(name + " is not a real one");
        }
    }
}
