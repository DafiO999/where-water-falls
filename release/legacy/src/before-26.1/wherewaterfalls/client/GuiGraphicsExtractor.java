package wherewaterfalls.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;

/** What the menu draws with, by the names 26.1 gave it, on the drawing object of older versions. */
final class GuiGraphicsExtractor {
    private final GuiGraphics game;

    GuiGraphicsExtractor(GuiGraphics game) {
        this.game = game;
    }

    void fill(int left, int top, int right, int bottom, int colour) {
        game.fill(left, top, right, bottom, colour);
    }

    void fillGradient(int left, int top, int right, int bottom, int from, int to) {
        game.fillGradient(left, top, right, bottom, from, to);
    }

    void outline(int x, int y, int width, int height, int colour) {
        fill(x, y, x + width, y + 1, colour);
        fill(x, y + height - 1, x + width, y + height, colour);
        fill(x, y + 1, x + 1, y + height - 1, colour);
        fill(x + width - 1, y + 1, x + width, y + height - 1, colour);
    }

    void enableScissor(int left, int top, int right, int bottom) {
        game.enableScissor(left, top, right, bottom);
    }

    void disableScissor() {
        game.disableScissor();
    }

    void text(Font font, Component text, int x, int y, int colour) {
        game.drawString(font, text, x, y, colour);
    }

    void text(Font font, FormattedCharSequence text, int x, int y, int colour) {
        game.drawString(font, text, x, y, colour);
    }

    void textWithWordWrap(Font font, Component text, int x, int y, int width, int colour) {
        for (FormattedCharSequence line : font.split(text, width)) {
            text(font, line, x, y, colour);
            y += font.lineHeight;
        }
    }

    /** A line of text, which moves to and fro where it has no room. */
    void scrolling(Component text, int middle, int left, int right, int top, int bottom) {
        Font font = Minecraft.getInstance().font;
        int y = (top + bottom - font.lineHeight) / 2 + 1;
        int more = font.width(text) - (right - left);
        if (more <= 0) {
            text(font, text, left, y, Look.WHITE);
            return;
        }
        double around = System.nanoTime() / 1e9 * 2 * Math.PI / Math.max(more * 0.5, 3);
        double moved = Math.sin(Math.PI / 2 * Math.cos(around)) / 2 + 0.5;
        enableScissor(left, top, right, bottom);
        text(font, text, left - (int) (moved * more), y, Look.WHITE);
        disableScissor();
    }

    void blitSprite(Identifier sprite, int x, int y, int width, int height) {
        blitSprite(sprite, x, y, width, height, Look.WHITE);
    }

    void blitSprite(Identifier sprite, int x, int y, int width, int height, int colour) {
        Painter.sprite(game, sprite, x, y, width, height, colour);
    }

    /** Part of a picture, at the size it has. */
    void blit(Identifier picture, int x, int y, float u, float v, int width, int height, int pictureWidth, int pictureHeight) {
        Painter.picture(game, picture, x, y, u, v, width, height, width, height, pictureWidth, pictureHeight, Look.WHITE);
    }

    void blit(Identifier picture, int x, int y, float u, float v, int width, int height, int partWidth, int partHeight,
              int pictureWidth, int pictureHeight, int colour) {
        Painter.picture(game, picture, x, y, u, v, width, height, partWidth, partHeight, pictureWidth, pictureHeight, colour);
    }

    /** The plate of an ordinary button. */
    void button(AbstractWidget button) {
        blitSprite(Identifier.withDefaultNamespace("widget/button" + (!button.active ? "_disabled" : button.isHoveredOrFocused() ? "_highlighted" : "")),
                button.getX(), button.getY(), button.getWidth(), button.getHeight());
    }
}
