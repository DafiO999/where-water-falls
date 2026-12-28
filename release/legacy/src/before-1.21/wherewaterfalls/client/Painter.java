package wherewaterfalls.client;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.Identifier;

/** Draws pictures for 1.20.1, which has the parts of its own menus on a few large pictures and knows nothing of stretching ours. */
final class Painter {
    private static final Identifier WIDGETS = Identifier.withDefaultNamespace("textures/gui/widgets.png");
    private static final Identifier CHECKBOX = Identifier.withDefaultNamespace("textures/gui/checkbox.png");
    /** Size of the pictures of our own that are stretched, and how much of it is their edge. */
    private static final int PLATE = 12;
    private static final int EDGE = 2;

    private Painter() {}

    static void sprite(GuiGraphics game, Identifier sprite, int x, int y, int width, int height, int colour) {
        String path = sprite.getPath();
        tint(game, colour);
        if (path.startsWith("widget/button")) {
            int row = path.endsWith("_disabled") ? 0 : path.endsWith("_highlighted") ? 2 : 1;
            game.blitNineSliced(WIDGETS, x, y, width, height, 20, 4, 200, 20, 0, 46 + row * 20);
        } else if (path.startsWith("widget/checkbox")) {
            game.blit(CHECKBOX, x, y, width, height, path.contains("_highlighted") ? 20 : 0, path.contains("_selected") ? 20 : 0, 20, 20, 64, 64);
        } else if (path.startsWith("widget/scroller")) {
            boolean handle = !path.endsWith("_background");
            game.fill(x, y, x + width, y + height, handle ? 0xFF808080 : 0xFF000000);
            if (handle) game.fill(x, y, x + width - 1, y + height - 1, 0xFFC0C0C0);
        } else {
            Identifier picture = Identifier.fromNamespaceAndPath(sprite.getNamespace(), "textures/gui/sprites/" + path + ".png");
            if (path.startsWith("menu/card")) plate(game, picture, x, y, width, height);
            else game.blit(picture, x, y, width, height, 0, 0, 1, 1, 1, 1);
        }
        game.setColor(1, 1, 1, 1);
    }

    /** A picture whose edge keeps its size while the rest fills any place. */
    private static void plate(GuiGraphics game, Identifier picture, int x, int y, int width, int height) {
        int[] acrossFrom = {x, x + EDGE, x + width - EDGE};
        int[] downFrom = {y, y + EDGE, y + height - EDGE};
        int[] across = {EDGE, width - 2 * EDGE, EDGE};
        int[] down = {EDGE, height - 2 * EDGE, EDGE};
        int[] from = {0, EDGE, PLATE - EDGE};
        int[] part = {EDGE, PLATE - 2 * EDGE, EDGE};
        for (int column = 0; column < 3; column++) {
            for (int row = 0; row < 3; row++) {
                game.blit(picture, acrossFrom[column], downFrom[row], across[column], down[row], from[column], from[row],
                        part[column], part[row], PLATE, PLATE);
            }
        }
    }

    static void picture(GuiGraphics game, Identifier picture, int x, int y, float u, float v, int width, int height,
                        int partWidth, int partHeight, int pictureWidth, int pictureHeight, int colour) {
        // It had no lines of its own for screens inside a world.
        if (picture.getPath().contains("inworld_")) {
            picture = Identifier.fromNamespaceAndPath(picture.getNamespace(), picture.getPath().replace("inworld_", ""));
        }
        tint(game, colour);
        game.blit(picture, x, y, width, height, u, v, partWidth, partHeight, pictureWidth, pictureHeight);
        game.setColor(1, 1, 1, 1);
    }

    private static void tint(GuiGraphics game, int colour) {
        RenderSystem.enableBlend();
        game.setColor((colour >> 16 & 255) / 255F, (colour >> 8 & 255) / 255F, (colour & 255) / 255F, (colour >>> 24) / 255F);
    }
}
