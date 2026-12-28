package wherewaterfalls.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import wherewaterfalls.settings.Setting;

import java.time.Duration;

/** A check box with a name, and for the switch of a card its icon as well. All of it can be clicked. */
final class Tick extends AbstractButton {
    static final int BOX = 17;

    private final SettingsScreen screen;
    private final Setting setting;
    private final boolean main;

    Tick(SettingsScreen screen, Setting setting, int width) {
        super(0, 0, width, setting.part.isEmpty() ? Look.ICON : 20, Component.translatable(setting.part.isEmpty() ? setting.subject.text() : setting.text()));
        this.screen = screen;
        this.setting = setting;
        main = setting.part.isEmpty();
        setTooltip(Tooltip.create(Look.hint(setting.text()), Component.empty()));
        setTooltipDelay(Duration.ofMillis(500));
    }

    void refresh() {
        active = screen.works(setting);
    }

    @Override
    public void onPress(InputWithModifiers input) {
        if (!screen.locked(setting)) screen.set(setting, screen.value(setting) != 0 ? 0 : 1);
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        boolean on = screen.value(setting) != 0;
        boolean bright = isHoveredOrFocused() && active;
        Identifier box = Identifier.withDefaultNamespace("widget/checkbox" + (on ? "_selected" : "") + (bright ? "_highlighted" : ""));
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, box, getX(), getY() + (height - BOX) / 2, BOX, BOX,
                active && !screen.locked(setting) ? Look.WHITE : 0xFF8A8A8A);
        int left = getX() + BOX + 4;
        if (main) {
            Look.icon(graphics, Look.icon(setting.subject), left, getY(), on);
            left += Look.ICON + 4;
        }
        int colour = !active ? Look.DIM : screen.changed(setting) ? Look.CHANGED : on || !main ? Look.WHITE : Look.SOFT;
        SettingsScreen.line(graphics, this, getMessage(), left, getRight(), getY(), getBottom(), colour);
    }

    @Override
    protected MutableComponent createNarrationMessage() {
        MutableComponent name = Component.empty().append(Look.name(setting.subject));
        if (!main) name.append(", ").append(Component.translatable(setting.text()));
        return Component.translatable("gui.narrate.checkbox", Look.text("value", name, Look.value(setting, screen.value(setting))));
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, createNarrationMessage());
        output.add(NarratedElementType.HINT, Look.hint(main ? setting.subject.text() : setting.text()));
        if (active && !screen.locked(setting)) {
            output.add(NarratedElementType.USAGE, Component.translatable("narration.checkbox.usage." + (isFocused() ? "focused" : "hovered")
                    + (screen.value(setting) != 0 ? ".uncheck" : ".check")));
        }
    }
}
