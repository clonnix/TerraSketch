package io.github.clonnix.terrasketch.client.gui;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Lets the player pick one of the biomes that the world can have. */
final class BiomeScreen extends Screen {
    private final Screen parent;
    private final List<String> biomes;
    private final Consumer<String> onChosen;
    private EditBox search;
    private BiomeList list;

    /** @param onChosen gets the id of a biome, or null to let the world decide */
    BiomeScreen(Screen parent, List<String> biomes, Consumer<String> onChosen) {
        super(Component.translatable("terrasketch.biome.title"));
        this.parent = parent;
        this.biomes = biomes;
        this.onChosen = onChosen;
    }

    static Component name(String biome) {
        return biome == null ? Component.translatable("terrasketch.biome.any")
                : Component.translatable(Util.makeDescriptionId("biome", ResourceLocation.parse(biome)));
    }

    @Override
    protected void init() {
        this.search = new EditBox(this.font, this.width / 2 - 100, 22, 200, 18, Component.translatable("terrasketch.biome.search"));
        this.search.setHint(Component.translatable("terrasketch.biome.search"));
        this.search.setResponder(text -> this.fill());
        this.addRenderableWidget(this.search);
        this.list = this.addRenderableWidget(new BiomeList(this.minecraft, this.width, this.height - 80, 46));
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose())
                .bounds(this.width / 2 - 100, this.height - 27, 200, 20).build());
        this.fill();
        this.setInitialFocus(this.search);
    }

    private void fill() {
        String wanted = this.search.getValue().toLowerCase(Locale.ROOT);
        this.list.clearAll();

        if (wanted.isEmpty()) {
            this.list.add(null);
        }

        for (String biome : this.biomes) {
            if (biome.contains(wanted) || name(biome).getString().toLowerCase(Locale.ROOT).contains(wanted)) {
                this.list.add(biome);
            }
        }

        this.list.setScrollAmount(0.0);
    }

    private void choose(String biome) {
        this.onChosen.accept(biome);
        this.onClose();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, 8, 0xFFFFFFFF);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    private final class BiomeList extends ObjectSelectionList<BiomeEntry> {
        private BiomeList(Minecraft minecraft, int width, int height, int y) {
            super(minecraft, width, height, y, 14);
        }

        private void clearAll() {
            this.clearEntries();
        }

        private void add(String biome) {
            this.addEntry(new BiomeEntry(biome));
        }
    }

    private final class BiomeEntry extends ObjectSelectionList.Entry<BiomeEntry> {
        private final String biome;
        private final Component name;

        private BiomeEntry(String biome) {
            this.biome = biome;
            this.name = name(biome);
        }

        @Override
        public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY,
                           boolean hovered, float partialTick) {
            graphics.drawString(BiomeScreen.this.font, this.name, left + 4, top + 1, hovered ? 0xFFFFFFA0 : 0xFFFFFFFF);

            if (this.biome != null && !this.biome.startsWith("minecraft:")) {
                String mod = this.biome.substring(0, this.biome.indexOf(':'));
                graphics.drawString(BiomeScreen.this.font, mod, left + width - 6 - BiomeScreen.this.font.width(mod), top + 1, 0xFF909090);
            }
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            BiomeScreen.this.choose(this.biome);
            return true;
        }

        @Override
        public Component getNarration() {
            return this.name;
        }
    }
}
