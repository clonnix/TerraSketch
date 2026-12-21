package io.github.clonnix.terrasketch.client.render;

import io.github.clonnix.terrasketch.core.mesh.Texture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Function;

/** Where the textures of distant terrain are, so resource packs change distant terrain too. */
final class Sprites {
    /** Positions are written as whole numbers, which is exact because the sides of an atlas are powers of two. */
    private static final float SCALE = 32768.0F;

    private final Map<Texture, Sprite> sprites = new EnumMap<>(Texture.class);

    Sprites() {
        Function<ResourceLocation, TextureAtlasSprite> atlas = Minecraft.getInstance().getTextureAtlas(TextureAtlas.LOCATION_BLOCKS);

        for (Texture texture : Texture.values()) {
            TextureAtlasSprite sprite = atlas.apply(ResourceLocation.withDefaultNamespace("block/" + name(texture)));
            int width = Math.round((sprite.getU1() - sprite.getU0()) * SCALE);
            int height = Math.round((sprite.getV1() - sprite.getV0()) * SCALE);
            this.sprites.put(texture, new Sprite(Math.round(sprite.getU0() * SCALE), Math.round(sprite.getV0() * SCALE),
                    log2(width) << 4 | log2(height)));
        }
    }

    Sprite get(Texture texture) {
        return this.sprites.get(texture);
    }

    private static int log2(int value) {
        return 31 - Integer.numberOfLeadingZeros(value);
    }

    private static String name(Texture texture) {
        return switch (texture) {
            case GRASS_TOP -> "grass_block_top";
            case GRASS_SIDE -> "grass_block_side";
            case DIRT -> "dirt";
            case SAND -> "sand";
            case SNOW -> "snow";
            case STONE -> "stone";
            case TERRACOTTA -> "terracotta";
            case WATER -> "water_still";
            case LEAVES -> "oak_leaves";
            case CONIFER_LEAVES -> "spruce_leaves";
        };
    }

    /** @param size the powers of two of the width and height, in four bits each */
    record Sprite(int u, int v, int size) {
    }
}
