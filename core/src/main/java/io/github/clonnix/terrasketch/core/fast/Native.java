package io.github.clonnix.terrasketch.core.fast;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.ref.Cleaner;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/** Everything that is written in Rust. The numbers that are passed around are pointers, which are zero after an error. */
final class Native {
    static final Cleaner CLEANER = Cleaner.create();
    /** Why it cannot be used, or null if it can. */
    static final String PROBLEM = load();

    private Native() {
    }

    private static String load() {
        String system = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String processor = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean arm = processor.equals("aarch64") || processor.equals("arm64");

        if (!arm && !processor.equals("amd64") && !processor.equals("x86_64")) {
            return "there is no version for " + processor;
        }

        if (!arm && !hasAvx2()) {
            return "this processor is too old";
        }

        String folder = (system.contains("win") ? "windows" : system.contains("mac") ? "macos" : "linux") + (arm ? "-arm64" : "-x64");
        String name = system.contains("win") ? "terrasketch.dll" : system.contains("mac") ? "libterrasketch.dylib" : "libterrasketch.so";

        try (InputStream file = Native.class.getResourceAsStream("/terrasketch/native/" + folder + "/" + name)) {
            if (file == null) {
                return "there is no version for " + folder;
            }

            Path target = Files.createTempDirectory("terrasketch-native").resolve(name);
            Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
            System.load(target.toAbsolutePath().toString());
            target.toFile().deleteOnExit();
            target.getParent().toFile().deleteOnExit();
            return null;
        } catch (IOException | LinkageError | SecurityException error) {
            return error.toString();
        }
    }

    /** Asks the virtual machine, because the library itself must not run without this. */
    private static boolean hasAvx2() {
        try {
            var machine = ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
            return Integer.parseInt(machine.getVMOption("UseAVX").getValue()) >= 2;
        } catch (RuntimeException | LinkageError error) {
            return false;
        }
    }

    static native long openGenerator(String json);

    static native int estimateError(long generator);

    static native void closeGenerator(long generator);

    static native long openWorld(long generator);

    static native void setSeed(long world, long seed);

    static native int height(long world, int x, int z);

    static native void prepare(long world, boolean surface, int group, int[] places);

    static native boolean hasSurface(long generator);

    static native int surface(long world, int x, int z);

    static native int estimate(long world, int x, int z);

    static native boolean hasClimate(long generator);

    static native void climate(long world, int x, int y, int z, float[] values);

    static native void closeWorld(long world);

    static native long openScout(long generator, int[] layout, int[] wholes, float[] parts);

    static native int look(long scout, long start, int count, float needed, boolean lenient, long[] found);

    static native void settle(long scout, long seed, int moveX, int moveZ, long[] found);

    static native float score(long scout, long seed, int moveX, int moveZ);

    static native String shaders(long scout);

    static native int[] sketchWords(long scout);

    static native int[] sieveWords(long scout, int sieve);

    static native float[] picture(long scout, int sieve, int picture);

    static native void seeds(long start, long[] seeds, int[] words);

    static native void closeScout(long scout);
}
