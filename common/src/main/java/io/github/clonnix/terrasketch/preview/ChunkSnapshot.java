package io.github.clonnix.terrasketch.preview;

import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;

/** A copy of the blocks, biomes and light of a chunk, which can be read from any thread. */
final class ChunkSnapshot {
    private final ChunkPos pos;
    private final int minSection;
    private final PalettedContainer<BlockState>[] blocks;
    private final PalettedContainerRO<Holder<Biome>>[] biomes;
    private final DataLayer[] skyLight;
    private final DataLayer[] blockLight;
    private final int lowestSurface;
    private final int highestBlock;

    /** Must be called on the thread of the server that owns the chunk. */
    @SuppressWarnings("unchecked")
    ChunkSnapshot(ChunkAccess chunk, LevelLightEngine light) {
        LevelChunkSection[] sections = chunk.getSections();
        this.pos = chunk.getPos();
        this.minSection = chunk.getMinSection();
        this.blocks = new PalettedContainer[sections.length];
        this.biomes = new PalettedContainerRO[sections.length];
        this.skyLight = new DataLayer[sections.length];
        this.blockLight = new DataLayer[sections.length];

        for (int i = 0; i < sections.length; i++) {
            SectionPos section = SectionPos.of(this.pos, this.minSection + i);
            this.blocks[i] = sections[i].hasOnlyAir() ? null : sections[i].getStates().copy();
            this.biomes[i] = sections[i].getBiomes();
            this.skyLight[i] = copy(light.getLayerListener(LightLayer.SKY).getDataLayerData(section));
            this.blockLight[i] = copy(light.getLayerListener(LightLayer.BLOCK).getDataLayerData(section));
        }

        int lowest = Integer.MAX_VALUE;
        int highest = Integer.MIN_VALUE;

        for (int i = 0; i < 256; i++) {
            lowest = Math.min(lowest, chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, i & 15, i >> 4));
            highest = Math.max(highest, chunk.getHeight(Heightmap.Types.WORLD_SURFACE, i & 15, i >> 4));
        }

        this.lowestSurface = lowest;
        this.highestBlock = highest;
    }

    private static DataLayer copy(DataLayer layer) {
        return layer == null ? null : layer.copy();
    }

    ChunkPos pos() {
        return this.pos;
    }

    int lowestSurface() {
        return this.lowestSurface;
    }

    int highestBlock() {
        return this.highestBlock;
    }

    BlockState block(int x, int y, int z) {
        int index = (y >> 4) - this.minSection;

        if (index < 0 || index >= this.blocks.length || this.blocks[index] == null) {
            return Blocks.AIR.defaultBlockState();
        }

        return this.blocks[index].get(x & 15, y & 15, z & 15);
    }

    Holder<Biome> biome(int x, int y, int z) {
        int index = Math.clamp((y >> 4) - this.minSection, 0, this.biomes.length - 1);
        return this.biomes[index].get(x >> 2 & 3, y >> 2 & 3, z >> 2 & 3);
    }

    int light(LightLayer layer, int x, int y, int z) {
        int index = (y >> 4) - this.minSection;

        if (layer == LightLayer.BLOCK) {
            return index < 0 || index >= this.blockLight.length || this.blockLight[index] == null
                    ? 0 : this.blockLight[index].get(x & 15, y & 15, z & 15);
        }

        // The game leaves out sections without any shadow. Their light comes from the next one above.
        for (int i = Math.max(0, index); i < this.skyLight.length; i++) {
            if (this.skyLight[i] != null) {
                return this.skyLight[i].get(x & 15, i == index ? y & 15 : 0, z & 15);
            }
        }

        return 15;
    }
}
