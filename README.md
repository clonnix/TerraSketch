# TerraSketch

See your Minecraft world before you create it. TerraSketch shows a map and a 3D view of the world that your selected
world type, settings, data packs and installed mods will generate, for any seed.

Close to you, the 3D view shows the real world: the same blocks, trees, water and structures that you get when you
create it. Behind that, it shows simplified terrain up to 12000 blocks away.

For **Minecraft 1.21.1** on **NeoForge**. Client side only.

You can also draw mountains, hills, land, sea, rivers, canyons, biomes and structures on the map. TerraSketch then tries
seeds until it finds a world that is enough like your drawing.

**TerraSketch never changes a world.** It only finds a seed. Worlds that you create with it are completely normal, and
you can remove the mod afterwards.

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

## Drawing

Press **Draw** and pick a tool. Drag over the map to draw a line, or click for a single spot. Click on a line to select it.

| Control | Does |
|---|---|
| Width | How wide it is: the whole range, the water of a river, or the floor of a canyon |
| Edge | How wide river banks and canyon walls are |
| Lowest, Highest | The heights: lowest and highest peak, floor and rim of a canyon, or the bottom of water |
| Biome, Structure | Every biome and structure of the game, your mods and your data packs |
| Shift and scroll on a selected line | Makes the line wider or narrower at that place only |
| Right-drag, right-click | Moves the map, flies there |
| Delete, Ctrl+Z | Deletes the selected line, undoes the last change |
| Stop at | How much alike a world has to be, from 50% to 100% |
| Find a seed | Tries seeds until one is good enough, or until you stop it and take the best one so far |

The search also looks around in every world, so the drawing moves to the place where it fits best. That can be a few
thousand blocks from the middle of the world, and the map takes you there.

A match of 100% means that every place that is checked is as you drew it: heights, widths, biomes and structures. The
more you draw, the rarer that is. A drawing with many details may never reach it, because no such seed exists.

## Works with

Every build starts the real game with each of these, opens the map, creates the world and compares the two:
vanilla, Terralith, Tectonic, Lithosphere, JJThunder To The Max, Biomes O' Plenty and C2ME. It also does so with a
dozen world generation mods at once, and with a changed world type, a customized world and a data pack. For most of them it also lets
the search pick a seed, and checks that its heights, biomes and structures are really there.

Known limits:

- Biomes and structures of mods can only be searched once the hidden world has started, so the search waits for that.
- Strongholds cannot be searched, because the game places those in rings.
- Superflat worlds cannot be searched, because every seed looks the same.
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
