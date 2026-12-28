package wherewaterfalls.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import wherewaterfalls.settings.Page;

import java.time.Duration;

/** One page in the list at the side: its icon, and its name where the window is wide enough. */
final class PageTab extends AbstractButton {
    static final int HEIGHT = 26;

    private final SettingsScreen screen;
    private final Page page;
    private final boolean named;

    PageTab(SettingsScreen screen, Page page, int width, boolean named) {
        super(0, 0, width, HEIGHT, SettingsScreen.name(page));
        this.screen = screen;
        this.page = page;
        this.named = named;
        Component hint = SettingsScreen.hint(page);
        setTooltip(Tooltip.create(named ? hint : Component.empty().append(getMessage()).append("\n").append(hint), hint));
        // Not at once, or it would lie over the page one goes to.
        setTooltipDelay(Duration.ofMillis(named ? 700 : 100));
    }

    @Override
    public void onPress(InputWithModifiers input) {
        screen.turnTo(page);
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        boolean chosen = screen.shows(page);
        if (chosen) {
            graphics.fill(getX(), getY() + 1, getRight(), getBottom() - 1, 0x8036648C);
            graphics.fill(getX(), getY() + 1, getX() + 2, getBottom() - 1, Look.NOTE);
        } else if (isHoveredOrFocused()) {
            graphics.fill(getX(), getY() + 1, getRight(), getBottom() - 1, 0x40FFFFFF);
        }
        if (isFocused()) graphics.outline(getX(), getY() + 1, width, height - 2, Look.WHITE);
        Look.icon(graphics, Look.icon(page), getX() + 4, getY() + 1, true);
        boolean changed = screen.changed(page);
        if (named) {
            SettingsScreen.line(graphics, this, getMessage(), getX() + 32, getRight() - 3, getY(), getBottom(),
                    changed ? Look.CHANGED : chosen ? Look.WHITE : Look.SOFT);
        } else if (changed) {
            graphics.fill(getRight() - 5, getY() + 4, getRight() - 2, getY() + 7, Look.CHANGED);
        }
    }

    @Override
    protected MutableComponent createNarrationMessage() {
        return Look.text("page.narration", getMessage());
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
        if (screen.shows(page)) output.add(NarratedElementType.POSITION, Component.translatable("narrator.select", getMessage()));
    }
}
