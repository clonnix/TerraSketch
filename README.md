# TerraSketch

See your Minecraft world before you create it. TerraSketch shows a map and a 3D view of the world that your selected
world type, settings, data packs and installed mods will generate, for any seed.

Close to you, the 3D view shows the real world: the same blocks, trees, water and structures that you get when you
create it. Behind that, it shows simplified terrain up to 12000 blocks away.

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
| Top buttons | Type, Customize, Data Packs | Change the world, with the game's own screens |
| Top buttons | View | Show the map, the 3D view, or both |

Real blocks reach as far as the render distance in your video settings, from 4 up to 12 chunks. Until they are ready,
you see the simplified terrain.

**Use this seed** goes back to the create world screen with the seed filled in.

## Works with

Every build starts the real game with each of these, opens the map, creates the world and compares the two:
vanilla, Terralith, Tectonic, Lithosphere, JJThunder To The Max, Biomes O' Plenty and C2ME. It also does so with a
dozen world generation mods at once, and with a changed world type, a customized world and a data pack.

Known limits:

- Biomes that are added through TerraBlender, like those of Biomes O' Plenty, do not have their own colors yet.
- Trees far away are not at their exact places, and structures and caves far away are not shown.
- Chests, beds, signs and other blocks with special models are left out, and so are animals and monsters.
- The ground is not adjusted for villages and other structures until you are close to them.
- The sea floor can be a few blocks off next to flooded caves.
- Only the overworld is shown.

## Project layout

| Folder | What is in it |
|---|---|
| `core` | Terrain sampling, tiles and drawing. Plain Java without Minecraft, covered by unit tests. |
| `common` | Reads Minecraft's generators, runs the hidden world that real blocks come from, and shows the screen. Works without a mod loader. |
| `neoforge` | Connects `common` to NeoForge and builds the mod file. |
| `neoforge/src/smokeTest` | Plays through the mod in the real game. Never part of the released file. |
| `buildSrc` | Versions and build settings that all modules share. |

## Building

Needs Java 21.

```
./gradlew build
```

The mod ends up in `build/mods`. To start the game with the mod, run `./gradlew :neoforge:runClient`.
