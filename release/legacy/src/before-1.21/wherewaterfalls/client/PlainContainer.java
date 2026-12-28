package wherewaterfalls.client;

import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.network.chat.Component;

/** Part of a screen that holds others, which the game itself only has in later versions. */
abstract class PlainContainer extends AbstractWidget implements ContainerEventHandler {
    private GuiEventListener focused;
    private boolean dragging;

    PlainContainer(int x, int y, int width, int height, Component name) {
        super(x, y, width, height, name);
    }

    @Override
    public final boolean isDragging() {
        return dragging;
    }

    @Override
    public final void setDragging(boolean dragging) {
        this.dragging = dragging;
    }

    @Override
    public GuiEventListener getFocused() {
        return focused;
    }

    @Override
    public void setFocused(GuiEventListener wanted) {
        if (focused != null) focused.setFocused(false);
        if (wanted != null) wanted.setFocused(true);
        focused = wanted;
    }

    @Override
    public ComponentPath nextFocusPath(FocusNavigationEvent event) {
        return ContainerEventHandler.super.nextFocusPath(event);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        return ContainerEventHandler.super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        return ContainerEventHandler.super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double movedX, double movedY) {
        return ContainerEventHandler.super.mouseDragged(mouseX, mouseY, button, movedX, movedY);
    }

    @Override
    public final boolean mouseScrolled(double mouseX, double mouseY, double up) {
        return mouseScrolled(mouseX, mouseY, 0, up);
    }

    public abstract boolean mouseScrolled(double mouseX, double mouseY, double sideways, double up);

    @Override
    public boolean isFocused() {
        return ContainerEventHandler.super.isFocused();
    }

    @Override
    public void setFocused(boolean focused) {
        ContainerEventHandler.super.setFocused(focused);
    }
}
