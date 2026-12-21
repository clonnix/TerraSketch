# TerraSketch

See your Minecraft world before you create it. TerraSketch shows a map and a 3D view of the terrain that your selected
world type and installed mods will generate, for any seed.

For **Minecraft 1.21.1** on **NeoForge**. Client side only.

> Early version. Drawing a world and searching seeds for it are planned, but not in here yet.

## How to use it

Press **TerraSketch** on the main menu or on the create world screen.

| Where | Control | Does |
|---|---|---|
| Map | Drag, scroll | Move and zoom |
| Map | Click | Fly to that place |
| 3D view | Drag | Look around |
| 3D view | W A S D, Space, Shift | Fly |

**Use this seed** goes back to the create world screen with the seed filled in.

## Works with

Every build starts the real game with each of these, opens the map, creates the world and compares the two:
vanilla, Terralith, Tectonic, Lithosphere, JJThunder To The Max, Biomes O' Plenty and C2ME.

Known limits:

- Biomes that are added through TerraBlender, like those of Biomes O' Plenty, do not have their own colors yet.
- Trees, structures and caves are not shown.
- The sea floor can be a few blocks off next to flooded caves.
- Only the overworld is shown.

## Project layout

| Folder | What is in it |
|---|---|
| `core` | Terrain sampling, tiles and drawing. Plain Java without Minecraft, covered by unit tests. |
| `common` | Reads Minecraft's generators and shows the screen. Works without a mod loader. |
| `neoforge` | Connects `common` to NeoForge and builds the mod file. |
| `neoforge/src/smokeTest` | Plays through the mod in the real game. Never part of the released file. |
| `buildSrc` | Versions and build settings that all modules share. |

## Building

Needs Java 21.

```
./gradlew build
```

The mod ends up in `build/mods`. To start the game with the mod, run `./gradlew :neoforge:runClient`.
