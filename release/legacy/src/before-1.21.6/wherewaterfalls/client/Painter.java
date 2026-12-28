package wherewaterfalls.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.Identifier;

/** Draws pictures the way this version of the game wants it. */
final class Painter {
    private Painter() {}

    static void sprite(GuiGraphics game, Identifier sprite, int x, int y, int width, int height, int colour) {
        game.blitSprite(RenderType::guiTextured, sprite, x, y, width, height, colour);
    }

    static void picture(GuiGraphics game, Identifier picture, int x, int y, float u, float v, int width, int height,
                        int partWidth, int partHeight, int pictureWidth, int pictureHeight, int colour) {
        game.blit(RenderType::guiTextured, picture, x, y, u, v, width, height, partWidth, partHeight, pictureWidth, pictureHeight, colour);
    }
}
