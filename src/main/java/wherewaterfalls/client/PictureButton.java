package wherewaterfalls.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** An ordinary button with a small picture, and with its name beside it where there is room for one. */
class PictureButton extends AbstractButton {
    private final Identifier picture;
    private final int size;
    private final Runnable action;

    PictureButton(int width, Component name, Identifier picture, int size, Runnable action) {
        super(0, 0, width, 20, name);
        this.picture = picture;
        this.size = size;
        this.action = action;
    }

    @Override
    public void onPress(InputWithModifiers input) {
        action.run();
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        extractDefaultSprite(graphics);
        int y = getY() + (height - size) / 2;
        int colour = active ? Look.WHITE : 0x60FFFFFF;
        if (width <= 20) {
            graphics.blitSprite(RenderPipelines.GUI_TEXTURED, picture, getX() + (width - size) / 2, y, size, size, colour);
            return;
        }
        int text = net.minecraft.client.Minecraft.getInstance().font.width(getMessage());
        int all = Math.min(width - 6, size + 4 + text);
        int x = getX() + (width - all) / 2;
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, picture, x, y, size, size, colour);
        SettingsScreen.line(graphics, this, getMessage(), x + size + 4, getRight() - 3, getY(), getBottom(), active ? Look.WHITE : Look.DIM);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
