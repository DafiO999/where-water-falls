package wherewaterfalls.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractContainerWidget;
import net.minecraft.client.gui.components.AbstractScrollArea;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.ScreenDirection;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.CommonComponents;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** A part of the menu that scrolls: things to click, and what is drawn around them, each at a height of its own. */
final class Shelf extends AbstractContainerWidget {
    /** Draws something, given how high the top of all of it stands at the moment. */
    interface Paint {
        void draw(GuiGraphicsExtractor graphics, int top);
    }

    private record Drawn(int from, int to, Paint paint) {}

    /** Room to the right that the scroll bar takes. */
    static final int BAR = 10;

    private final List<AbstractWidget> children = new ArrayList<>();
    private final List<Integer> heights = new ArrayList<>();
    private final List<Drawn> drawn = new ArrayList<>();
    private int content;

    Shelf(int x, int y, int width, int height) {
        super(x, y, width, height, CommonComponents.EMPTY, AbstractScrollArea.defaultSettings(16));
    }

    void clear() {
        setFocused(null);
        children.clear();
        heights.clear();
        drawn.clear();
        content = 0;
    }

    /** Adds something to click, at a place within all of it. */
    <T extends AbstractWidget> T add(T widget, int x, int y) {
        widget.setX(getX() + x);
        children.add(widget);
        heights.add(y);
        content = Math.max(content, y + widget.getHeight());
        place();
        return widget;
    }

    void paint(int from, int to, Paint paint) {
        drawn.add(new Drawn(from, to, paint));
        content = Math.max(content, to);
    }

    private int top() {
        return getY() - (int) scrollAmount();
    }

    private void place() {
        for (int i = 0; i < children.size(); i++) children.get(i).setY(top() + heights.get(i));
    }

    @Override
    public void setScrollAmount(double amount) {
        super.setScrollAmount(amount);
        place();
    }

    /** Scrolls just far enough that a part of it can be seen. */
    void reveal(int from, int to) {
        if (from < scrollAmount()) setScrollAmount(from);
        else if (to > scrollAmount() + getHeight()) setScrollAmount(to - getHeight());
    }

    @Override
    protected int contentHeight() {
        return content;
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        graphics.enableScissor(getX(), getY(), getRight(), getBottom());
        int top = top();
        for (Drawn one : drawn) {
            if (top + one.to >= getY() && top + one.from <= getBottom()) one.paint.draw(graphics, top);
        }
        for (AbstractWidget child : children) {
            if (child.getBottom() >= getY() && child.getY() <= getBottom()) child.extractRenderState(graphics, mouseX, mouseY, a);
        }
        graphics.disableScissor();
        extractScrollbar(graphics, mouseX, mouseY);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {}

    @Override
    public ScreenRectangle getBorderForArrowNavigation(ScreenDirection opposite) {
        GuiEventListener focused = getFocused();
        return focused != null ? focused.getBorderForArrowNavigation(opposite) : getRectangle().getBorder(opposite);
    }

    @Override
    public void setFocused(GuiEventListener focused) {
        super.setFocused(focused);
        if (focused == null || !Minecraft.getInstance().getLastInputType().isKeyboard()) return;
        ScreenRectangle place = focused.getRectangle();
        // With some room, so that one can see that it goes on.
        reveal(place.top() - top() - 24, place.bottom() - top() + 24);
    }

    @Override
    public List<? extends GuiEventListener> children() {
        return children;
    }

    @Override
    public Collection<? extends NarratableEntry> getNarratables() {
        return children;
    }
}
