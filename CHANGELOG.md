# Changelog

## 0.1.0

- For Minecraft 1.21.1 on NeoForge, and for 26.2, 26.3 and 26.4 on Fabric
- Map of the terrain of any selected world type
- 3D view with real chunks close by, including trees, water and structures, and simplified terrain far away
- World types, customized worlds and data packs can be changed without leaving the map
- Try seeds and use the one you like for a new world
- Draw mountains, hills, land, sea, rivers, canyons, biomes and structures as points with lines between them
- Every point has its own height and strictness, and strict points rule worlds out
- Lines can count as a whole, so mountains also have to be there between the points
- A graph with the height along the line, and what the found world has there
- Search for a seed that is like the drawing, until it is as good as you want
- The search uses all threads of the processor and the graphics card
- The graphics card no longer waits for single heights, which makes large drawings a lot faster
- The graphics card looks at about twice as many seeds, because more of them fit in its fast memory, and slopes follow from one reading of a noise instead of three
- A sieve sorts out most seeds with a few very rough heights before the graphics card really looks at them. It learns how strict it can be for each drawing and terrain
- Heights are estimated with the part of a mod's formulas that says the most about the ground, which makes searching with JJThunder To The Max faster, and more than ten times faster on Minecraft 26.2
- Lithosphere is searched by the native code and the graphics card, too, which is more than ten times faster
- The islands of Tectonic 3.1 are searched by the native code and the graphics card, too
- Caves are only calculated for worlds that would be the new best one, so twice as many worlds get compared exactly
- A second, finer sieve looks at the ground again before the real look, and knows where in a seed the drawing could be. The search learns how strict both of them should be for each drawing and terrain
- The graphics card only calculates the parts of a noise that a drawing can touch. Most waves of terrain mods are so long that those are a few of its 65536 cells, so this is two to four times faster
- Tested with Still Life, which has the same heights as Lithosphere
- Searching with the graphics card is several times faster again with every terrain mod. Whatever shuffles the numbers of a noise also finishes the noise, most of the formulas became pictures that a card reads in one step, and the whole drawing became a few numbers for each place
- The first check of the graphics card collects seeds for a while before the next one starts, so the card has enough to do at once
- Learning which seeds are good takes a tenth of the time at most, and a hundredth later on
- The graphics card leaves out the last check before the real look when it is faster without it, which it measures itself
- Easy drawings are searched several times faster with JJThunder To The Max: when many seeds are perfect, the graphics card only passes on as many as the processor can compare
- Shuffling the noise needs up to half as much of the fast memory of a graphics card, so it works on more seeds at once
- The graphics card gets many more batches in advance, so it no longer waits for the game between two pictures
- A third sieve looks at every cell of the grid before the real look, so only seeds that are nearly certain get one
- Exact comparisons are about two to nine times faster with every terrain mod: noise stops as soon as it is certain whether a block is solid, places are prepared eight at a time, and the drawing is only moved where that can still make the world the best one
- Without a graphics card, up to twice as many seeds get checked
- The search is ready sooner with large terrain mods
- The game keeps running while slow terrain mods such as Sprez's Realistic Terrain Generator answer questions
- Heights above flooded caves at the coast are right more often
- Preview worlds that were left behind by a crash are deleted when the game starts
- The 3D view no longer waits forever for real chunks after moving away from them
