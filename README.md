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

## Project layout

| Folder | What is in it |
|---|---|
| `core` | Terrain sampling, tiles and drawing. Plain Java without Minecraft, covered by unit tests. |
| `common` | Reads Minecraft's generators and shows the screen. Works without a mod loader. |
| `neoforge` | Connects `common` to NeoForge and builds the mod file. |
| `buildSrc` | Versions and build settings that all modules share. |

## Building

Needs Java 21.

```
./gradlew build
```

The mod ends up in `build/mods`. To start the game with the mod, run `./gradlew :neoforge:runClient`.
