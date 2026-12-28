package wherewaterfalls.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

/** The game's own part of a screen that holds others, with the scrolling it only learned in 1.21.4. */
abstract class AbstractContainerWidget extends net.minecraft.client.gui.components.AbstractContainerWidget {
    private static final int BAR = 6;

    private double scrolled;
    private boolean pulled;

    AbstractContainerWidget(int x, int y, int width, int height, Component name) {
        super(x, y, width, height, name);
    }

    protected abstract int contentHeight();

    protected abstract double scrollRate();

    public double scrollAmount() {
        return scrolled;
    }

    public void setScrollAmount(double amount) {
        scrolled = Mth.clamp(amount, 0, most());
    }

    private int most() {
        return Math.max(0, contentHeight() - height);
    }

    private int handle() {
        return Mth.clamp(height * height / Math.max(1, contentHeight()), 32, height - 8);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double sideways, double up) {
        if (!visible) return false;
        setScrollAmount(scrolled - up * scrollRate());
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        pulled = button == 0 && most() > 0 && isMouseOver(mouseX, mouseY) && mouseX >= getRight() - BAR;
        return super.mouseClicked(mouseX, mouseY, button) || pulled;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        pulled = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double movedX, double movedY) {
        if (!pulled) return super.mouseDragged(mouseX, mouseY, button, movedX, movedY);
        if (mouseY < getY()) setScrollAmount(0);
        else if (mouseY > getBottom()) setScrollAmount(most());
        else setScrollAmount(scrolled + movedY * Math.max(1, most() / (double) (height - handle())));
        return true;
    }

    protected void renderScrollbar(GuiGraphics game) {
        if (most() == 0) return;
        GuiGraphicsExtractor graphics = new GuiGraphicsExtractor(game);
        int x = getRight() - BAR;
        graphics.blitSprite(Identifier.withDefaultNamespace("widget/scroller_background"), x, getY(), BAR, height);
        graphics.blitSprite(Identifier.withDefaultNamespace("widget/scroller"), x, getY() + (int) scrolled * (height - handle()) / most(), BAR, handle());
    }
}
