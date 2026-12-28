package wherewaterfalls.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;

import java.util.function.BooleanSupplier;

/** A ready-made choice. All of the card is a button, and the one in use is marked. */
final class PresetCard extends AbstractButton {
    private final Font font;
    private final Identifier icon;
    private final Component hint;
    private final BooleanSupplier chosen;
    private final boolean locked;
    private final Runnable action;

    PresetCard(Font font, int width, int height, String id, Component name, Component hint, BooleanSupplier chosen, boolean locked, Runnable action) {
        super(0, 0, width, height, name);
        this.font = font;
        this.icon = Look.sprite("preset/" + id);
        this.hint = hint;
        this.chosen = chosen;
        this.locked = locked;
        this.action = action;
    }

    static int height(Font font, int width, Component hint) {
        return Math.max(Look.ICON + 12, 22 + font.wordWrapHeight(hint, width - 48));
    }

    @Override
    public void onPress(InputWithModifiers input) {
        if (!locked) action.run();
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        boolean used = chosen.getAsBoolean();
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, Look.sprite(used ? "menu/card_chosen" : "menu/card"), getX(), getY(), width, height);
        if (isHoveredOrFocused() && !locked) graphics.outline(getX(), getY(), width, height, Look.WHITE);
        Look.icon(graphics, icon, getX() + 8, getY() + 6, !locked || used);
        SettingsScreen.line(graphics, this, getMessage(), getX() + 40, getRight() - 6, getY() + 5, getY() + 16, locked && !used ? Look.SOFT : Look.WHITE);
        graphics.textWithWordWrap(font, hint, getX() + 40, getY() + 17, width - 48, Look.SOFT);
    }

    @Override
    protected MutableComponent createNarrationMessage() {
        return super.createNarrationMessage();
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
        output.add(NarratedElementType.HINT, hint);
        if (chosen.getAsBoolean()) output.add(NarratedElementType.POSITION, Component.translatable("narrator.select", getMessage()));
    }
}
