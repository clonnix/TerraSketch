package io.github.clonnix.terrasketch.core.ui;

import io.github.clonnix.terrasketch.core.sketch.StrokeKind;

import java.util.List;

/** What the screen needs from the game around it. */
public interface Host {
    /** Translates a text. The keys have no "terrasketch." in front. */
    String text(String key, Object... values);

    String worldType();

    void nextWorldType();

    boolean canCustomize();

    void customize();

    void chooseDataPacks();

    void back();

    /** Whether seeds of this world type can be compared with a drawing. */
    boolean canSearch();

    int lowest();

    int highest();

    int seaLevel();

    /** All biomes, or all structures. Empty as long as they are not known. */
    List<String> choices(StrokeKind kind);

    String choiceName(StrokeKind kind, String id);

    long seed();

    /** @param text a number, or any words like in the seed box of the game */
    void showSeed(String text);

    void showRandomSeed();

    void useSeed();

    void startSearch();

    void stopSearch();

    int cutoff();

    void setCutoff(int percent);

    /** How much of the graphics card a search uses in percent, or -1 if it cannot be used at all. */
    int graphics();

    void setGraphics(int percent);

    void copy(String text);

    String paste();
}
