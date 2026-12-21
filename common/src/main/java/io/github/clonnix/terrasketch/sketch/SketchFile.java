package io.github.clonnix.terrasketch.sketch;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import io.github.clonnix.terrasketch.core.sketch.Sketch;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Saves a drawing next to the world that was made from it. The world needs it for every new chunk. */
final class SketchFile {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int FORMAT = 1;

    private SketchFile() {
    }

    static void write(Path file, Sketch sketch) throws IOException {
        Files.writeString(file, GSON.toJson(new Content(FORMAT, sketch)));
    }

    static Sketch read(Path file) throws IOException {
        try {
            Content content = GSON.fromJson(Files.readString(file), Content.class);

            if (content == null || content.sketch == null || content.format != FORMAT) {
                throw new IOException("This drawing was made by another version of TerraSketch");
            }

            return content.sketch;
        } catch (JsonParseException error) {
            throw new IOException("The drawing is damaged", error);
        }
    }

    private record Content(int format, Sketch sketch) {
    }
}
