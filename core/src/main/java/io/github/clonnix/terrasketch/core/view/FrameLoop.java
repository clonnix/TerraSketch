package io.github.clonnix.terrasketch.core.view;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Draws frames on its own thread, so the game keeps running smoothly while a picture is being made. */
public final class FrameLoop implements AutoCloseable {
    private final ExecutorService thread;
    private final Consumer<Throwable> onError;
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile Frame ready;

    public FrameLoop(String name, Consumer<Throwable> onError) {
        this.onError = onError;
        this.thread = Executors.newSingleThreadExecutor(task -> {
            Thread worker = new Thread(task, name);
            worker.setDaemon(true);
            return worker;
        });
    }

    /** Starts a frame unless one is still being drawn. Returns whether it was started. */
    public boolean tryRender(Supplier<Frame> renderer) {
        if (this.thread.isShutdown() || !this.busy.compareAndSet(false, true)) {
            return false;
        }

        this.thread.execute(() -> {
            try {
                this.ready = renderer.get();
            } catch (Throwable error) {
                this.onError.accept(error);
            } finally {
                this.busy.set(false);
            }
        });
        return true;
    }

    /** The newest finished frame, or null if it was already taken. */
    public Frame take() {
        Frame frame = this.ready;
        this.ready = null;
        return frame;
    }

    @Override
    public void close() {
        this.thread.shutdown();
    }
}
