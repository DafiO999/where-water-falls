package wherewaterfalls.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import wherewaterfalls.settings.Setting;

/** A slider for one setting, which moves in the setting's own steps. A small mark shows where it stands by itself. */
final class Dial extends AbstractSliderButton {
    private static final int HANDLE = 8;

    private final SettingsScreen screen;
    private final Setting setting;

    Dial(SettingsScreen screen, Setting setting, int width) {
        super(0, 0, width, 20, CommonComponents.EMPTY, 0);
        this.screen = screen;
        this.setting = setting;
        setTooltip(Tooltip.create(Look.hint(setting.text()).copy().append("\n").append(Look.text("changed.hint", Look.value(setting, setting.standard)))));
        refresh();
    }

    void refresh() {
        value = place(screen.value(setting));
        active = screen.works(setting);
        updateMessage();
    }

    private double place(int value) {
        return (value - setting.least) / (double) (setting.most - setting.least);
    }

    private int chosen() {
        return setting.allowed(setting.least + setting.step * Math.round(value * (setting.most - setting.least) / setting.step));
    }

    @Override
    protected void updateMessage() {
        setMessage(Look.text("value", Component.translatable(setting.text()), Look.value(setting, screen.value(setting))));
    }

    @Override
    protected void applyValue() {
        if (screen.locked(setting)) value = place(screen.value(setting));
        else {
            int chosen = chosen();
            value = place(chosen);
            if (chosen != screen.value(setting)) screen.set(setting, chosen);
        }
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (canChangeValue && (event.isLeft() || event.isRight())) {
            setValue(place(setting.allowed(screen.value(setting) + (event.isLeft() ? -setting.step : setting.step))));
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    protected MutableComponent createNarrationMessage() {
        return Component.translatable("gui.narrate.slider", Component.empty().append(Look.name(setting.subject)).append(", ").append(getMessage()));
    }

    @Override
    public void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractWidgetRenderState(graphics, mouseX, mouseY, a);
        int mark = getX() + HANDLE / 2 + (int) (place(setting.standard) * (width - HANDLE));
        graphics.fill(mark - 1, getBottom() - 3, mark + 1, getBottom() - 1, active ? Look.CHANGED : Look.DIM);
        if (screen.locked(setting)) graphics.fill(getX(), getY(), getRight(), getBottom(), 0x60000000);
    }
}
