package wherewaterfalls.client;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.Identifier;

/** Draws pictures the way this version of the game wants it. */
final class Painter {
    private Painter() {}

    static void sprite(GuiGraphics game, Identifier sprite, int x, int y, int width, int height, int colour) {
        tint(game, colour);
        game.blitSprite(sprite, x, y, width, height);
        game.setColor(1, 1, 1, 1);
    }

    static void picture(GuiGraphics game, Identifier picture, int x, int y, float u, float v, int width, int height,
                        int partWidth, int partHeight, int pictureWidth, int pictureHeight, int colour) {
        tint(game, colour);
        game.blit(picture, x, y, width, height, u, v, partWidth, partHeight, pictureWidth, pictureHeight);
        game.setColor(1, 1, 1, 1);
    }

    private static void tint(GuiGraphics game, int colour) {
        RenderSystem.enableBlend();
        game.setColor((colour >> 16 & 255) / 255F, (colour >> 8 & 255) / 255F, (colour & 255) / 255F, (colour >>> 24) / 255F);
    }
}
