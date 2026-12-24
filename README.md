# TerraSketch

See your Minecraft world before you create it. TerraSketch shows a map and a 3D view of the world that your selected
world type, settings, data packs and installed mods will generate, for any seed.

Close to you, the 3D view shows the real world: the same blocks, trees, water and structures that you get when you
create it. Behind that, it shows simplified terrain up to 12000 blocks away.

Client side only. There is a file for each version of the game:

| Minecraft | Mod loader | File |
|---|---|---|
| 1.21.1 | NeoForge | `terrasketch-neoforge` |
| 26.2, 26.3 or 26.4 | Fabric, with [Fabric API](https://modrinth.com/mod/fabric-api) | `terrasketch-fabric` with the same version in its name |

You can also draw mountains, hills, land, sea, rivers, canyons, biomes and structures on the map. TerraSketch then tries
seeds until it finds a world that is enough like your drawing.

**TerraSketch never changes a world.** It only finds a seed. Worlds that you create with it are completely normal, and
you can remove the mod afterwards.

## How to use it

Press **TerraSketch** on the main menu or on the create world screen.

| Where | Control | Does |
|---|---|---|
| Map | Right-drag, scroll | Move and zoom |
| Map, with **Select** | Click on an empty place | Moves the eye of the 3D view there |
| 3D | Drag | Look around |
| Both | W A S D, Space, Shift | Fly |
| Top | World type, Customize, Data packs | Change the world, with the game's own screens |
| Top | Map, 3D | Choose what fills the screen |

Real blocks reach as far as the render distance in your video settings, from 4 up to 12 chunks. Until they are ready,
you see the simplified terrain.

**Use this seed** goes back to the create world screen with the seed filled in.

## Drawing

Pick a tool on the left and click on the map to place points. Lines connect them. A right-click ends the line, and you
can also hold the button and draw. Click a point to change it, or drag it somewhere else.

| Control | Does |
|---|---|
| Height | How high the ground is at this point, or the bottom of water. Also by dragging the point in the graph below the map |
| Maybe, Close, Strict, Exact | How sure it has to be that this point is in the world, see below |
| Height may be off by, Place may be off by | How much room for error the point has |
| Line between the points: Loose, Counts, Strict | Whether everything between the points has to be there too, see below |
| Width, banks, walls, depth, steepness | The shape of the whole line |
| Biome, Structure | Every biome and structure of the game, your mods and your data packs |
| Shift and scroll | Makes the line wider or narrower at the selected point only |
| Delete, Ctrl+Z, Ctrl+Y | Deletes the selected point, undoes and redoes |
| Stop searching at | How much alike a world has to be, from 50% to 100% |
| Graphics card | How much of the time a search uses the graphics card. Turn it down when the game stutters while searching |

Every point has its own strictness:

- **Maybe** is nice to have and hardly counts.
- **Close** counts, but a world can still miss it.
- **Strict** skips every world that misses it.
- **Exact** does the same, with almost no room for error.

Every line has a setting for what is between its points:

- **Loose** mostly looks at the points. The line is dashed on the map.
- **Counts** checks the whole line every 80 blocks or so, and wants it as high as the line between the points.
- **Strict** does the same, and skips every world where more than a tenth of the line is missing.

Every strict point makes a matching world much rarer. When none has all of them, you get to see the closest one, and
which points are off.

The search also looks around in every world, so the drawing moves to the place where it fits best. That can be a few
thousand blocks from the middle of the world, and the map takes you there.

A match of 100% means that every place that is checked is as you drew it: heights, widths, biomes and structures. The
more you draw, the rarer that is. A drawing with many details may never reach it, because no such seed exists.

## How it searches

- The formulas of your terrain are given to a search engine written in Rust, which uses all threads of the processor.
- The graphics card takes the first look: it checks thousands of seeds at once and only passes on the promising ones.
  This needs OpenGL 4.3, so it does not work on a Mac.
- Both are first compared with the game itself. If they do not get the same heights, they are not used.
- Mods calculate the height of the ground in many different ways. TerraSketch tries every single part of their formulas, and
  uses the one that tells the most about it.
- For the first look, TerraSketch measures how much every layer of noise changes the ground, and leaves out the ones that
  hardly do. That works for every terrain mod. The worlds that are left are compared with the exact heights.
- Terrain with formulas that they do not know is searched with the game's own code. That is slower.

## Works with

Every build starts the real game with each of these, opens the map, creates the world and compares the two. On 1.21.1:
vanilla, Terralith, Tectonic, Lithosphere, Still Life, JJThunder To The Max, Biomes O' Plenty and C2ME. It also does so
with a dozen world generation mods at once, and with a changed world type, a customized world and a data pack. For most of
them it also lets the search pick a seed, and checks that its heights, biomes and structures are really there.

On Fabric, the same is done with vanilla, C2ME, Biomes O' Plenty, Terralith, Tectonic and JJThunder To The Max, as far as
those exist: there is no Terralith or Tectonic for 26.4 yet, and JJThunder only goes up to 26.2. The 3D view is
checked with OpenGL and with Vulkan.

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
| `native` | The fast part of the seed search, in Rust, and the programs for the graphics card. |
| `neoforge` | Connects `common` to NeoForge and builds the mod file. |
| `fabric` | The same for Fabric. Takes the files of `common` that still work in new versions, and has its own ones for what changed. |
| `fabric/shared` | For all Fabric versions, next to `until-26.3`, `since-26.3` and one folder for each version. |
| `neoforge/src/smokeTest` | Plays through the mod in the real game. Never part of the released file. |
| `buildSrc` | Versions and build settings that all modules share. |

## Building

Needs Java 25 and 21, and Rust for the fast search. The mod also works without the second part, but searches a lot slower.
The folder is `windows-x64`, `linux-x64`, `macos-arm64` or `macos-x64`.

```
cd native
cargo build --release
mkdir -p libs/terrasketch/native/linux-x64
cp target/release/libterrasketch.so libs/terrasketch/native/linux-x64/
cd ..
./gradlew build
```

The mods end up in `build/mods`. Add `-Pminecraft=26.2` to only build one version, which is a lot faster. To start the
game with the mod, run `./gradlew :neoforge:runClient` or `./gradlew :fabric:26.2:runClient`.

Some ideas for the search come from other seed finders, all with the MIT License:
[Cubiomes](https://github.com/Cubitect/cubiomes) by Cubitect (noise at a single height),
[MountainRangeFinder](https://github.com/Daveofthecave/MountainRangeFinder) by Daveofthecave (the largest noise first) and
[JUNO](https://github.com/xu-shawn/JUNO-Project) by Justin Parker (no small shifts on the graphics card).

The noise of Lithosphere and some other mods is a translation of [FastNoiseLite](https://github.com/Auburn/FastNoiseLite) by
Jordan Peck and contributors (MIT License).

The screen uses the font Hanken Grotesk (SIL Open Font License) and icons from Lucide (ISC License). Their licenses are
in the mod file.
