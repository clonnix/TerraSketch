package io.github.clonnix.terrasketch.worldgen;

/** Gives a number for every block of a world. */
@FunctionalInterface
interface PointFormula {
    double at(int x, int y, int z);
}
