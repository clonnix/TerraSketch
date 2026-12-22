package io.github.clonnix.terrasketch.client.gui;

import io.github.clonnix.terrasketch.core.sketch.StrokeKind;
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

/** Lets the player pick one of the biomes or structures that the world can have. */
final class ChoiceScreen extends Screen {
    private final Screen parent;
    private final StrokeKind kind;
    private final List<String> choices;
    private final Consumer<String> onChosen;
    private EditBox search;
    private ChoiceList list;

    /** @param onChosen gets the id of a biome, or null to let the world decide */
    ChoiceScreen(Screen parent, StrokeKind kind, List<String> choices, Consumer<String> onChosen) {
        super(Component.translatable(kind == StrokeKind.STRUCTURE ? "terrasketch.structure.title" : "terrasketch.biome.title"));
        this.kind = kind;
        this.parent = parent;
        this.choices = choices;
        this.onChosen = onChosen;
    }

    static Component name(StrokeKind kind, String id) {
        if (kind != StrokeKind.STRUCTURE) {
            return id == null ? Component.translatable(kind == StrokeKind.BIOME ? "terrasketch.biome.title" : "terrasketch.biome.any")
                    : Component.translatable(Util.makeDescriptionId("biome", ResourceLocation.parse(id)));
        }

        if (id == null) {
            return Component.translatable("terrasketch.structure.title");
        }

        // The game has no names for structures, so this makes one out of the id.
        String words = ResourceLocation.parse(id).getPath().replace('_', ' ').replace('/', ' ');
        return Component.literal(words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1));
    }

    @Override
    protected void init() {
        this.search = new EditBox(this.font, this.width / 2 - 100, 22, 200, 18, Component.translatable("terrasketch.biome.search"));
        this.search.setHint(Component.translatable("terrasketch.biome.search"));
        this.search.setResponder(text -> this.fill());
        this.addRenderableWidget(this.search);
        this.list = this.addRenderableWidget(new ChoiceList(this.minecraft, this.width, this.height - 80, 46));
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose())
                .bounds(this.width / 2 - 100, this.height - 27, 200, 20).build());
        this.fill();
        this.setInitialFocus(this.search);
    }

    private void fill() {
        String wanted = this.search.getValue().toLowerCase(Locale.ROOT);
        this.list.clearAll();

        if (wanted.isEmpty() && this.kind != StrokeKind.STRUCTURE) {
            this.list.add(null);
        }

        for (String id : this.choices) {
            if (id.contains(wanted) || name(this.kind, id).getString().toLowerCase(Locale.ROOT).contains(wanted)) {
                this.list.add(id);
            }
        }

        this.list.setScrollAmount(0.0);
    }

    private void choose(String id) {
        this.onChosen.accept(id);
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

    private final class ChoiceList extends ObjectSelectionList<ChoiceEntry> {
        private ChoiceList(Minecraft minecraft, int width, int height, int y) {
            super(minecraft, width, height, y, 14);
        }

        private void clearAll() {
            this.clearEntries();
        }

        private void add(String id) {
            this.addEntry(new ChoiceEntry(id));
        }
    }

    private final class ChoiceEntry extends ObjectSelectionList.Entry<ChoiceEntry> {
        private final String id;
        private final Component name;

        private ChoiceEntry(String id) {
            this.id = id;
            this.name = name(ChoiceScreen.this.kind, id);
        }

        @Override
        public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY,
                           boolean hovered, float partialTick) {
            graphics.drawString(ChoiceScreen.this.font, this.name, left + 4, top + 1, hovered ? 0xFFFFFFA0 : 0xFFFFFFFF);

            if (this.id != null && !this.id.startsWith("minecraft:")) {
                String mod = this.id.substring(0, this.id.indexOf(':'));
                graphics.drawString(ChoiceScreen.this.font, mod, left + width - 6 - ChoiceScreen.this.font.width(mod), top + 1, 0xFF909090);
            }
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            ChoiceScreen.this.choose(this.id);
            return true;
        }

        @Override
        public Component getNarration() {
            return this.name;
        }
    }
}
