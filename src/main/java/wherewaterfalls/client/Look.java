package wherewaterfalls.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import wherewaterfalls.settings.Page;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Subject;

import java.util.HashMap;
import java.util.Map;

/** The colours, pictures and words that all parts of the menu share. */
final class Look {
    static final int WHITE = 0xFFFFFFFF;
    static final int SOFT = 0xFFB8C0C8;
    static final int DIM = 0xFF7C848C;
    /** For what differs from the way the mod makes it by itself. */
    static final int CHANGED = 0xFFFFD877;
    static final int NOTE = 0xFF9FD4F5;

    static final int ICON = 24;
    static final int PICTURE_WIDTH = 80;
    static final int PICTURE_HEIGHT = 45;

    private static final Map<Identifier, Boolean> FOUND = new HashMap<>();

    private Look() {}

    static MutableComponent text(String key, Object... arguments) {
        return Component.translatable("where_water_falls.menu." + key, arguments);
    }

    static Component name(Subject subject) {
        return Component.translatable(subject.text());
    }

    static Component hint(String key) {
        return Component.translatable(key + ".hint");
    }

    static Component value(Setting setting, int value) {
        return switch (setting.unit) {
            case SWITCH -> text(value != 0 ? "on" : "off");
            case PERCENT -> value == 0 ? text("none") : text("percent", value);
            case BLOCKS -> text("blocks", value);
        };
    }

    static Identifier sprite(String path) {
        return Identifier.fromNamespaceAndPath("where_water_falls", path);
    }

    static Identifier icon(Page page) {
        return sprite("page/" + (page == null ? "presets" : page.id));
    }

    static Identifier icon(Subject subject) {
        return sprite((subject.page == Page.OWN ? "effects" : subject.page.id) + "/" + subject.id);
    }

    static void icon(GuiGraphicsExtractor graphics, Identifier icon, int x, int y, boolean bright) {
        graphics.blitSprite(RenderPipelines.GUI_TEXTURED, icon, x, y, ICON, ICON, bright ? WHITE : 0xFF707070);
    }

    /** A picture from the game of what a card is about, or its icon where there is none. */
    static void picture(GuiGraphicsExtractor graphics, Subject subject, int x, int y, boolean bright) {
        graphics.fill(x - 1, y - 1, x + PICTURE_WIDTH + 1, y + PICTURE_HEIGHT + 1, 0xFF0A0D12);
        Identifier picture = sprite("textures/gui/preview/" + (subject.page == Page.OWN ? "effects" : subject.page.id) + "_" + subject.id + ".png");
        if (FOUND.computeIfAbsent(picture, id -> Minecraft.getInstance().getResourceManager().getResource(id).isPresent())) {
            graphics.blit(RenderPipelines.GUI_TEXTURED, picture, x, y, 0, 0, PICTURE_WIDTH, PICTURE_HEIGHT, 160, 90, 160, 90, bright ? WHITE : 0xFF4A4A4A);
        } else {
            graphics.fillGradient(x, y, x + PICTURE_WIDTH, y + PICTURE_HEIGHT, 0xFF24466B, 0xFF10202F);
            icon(graphics, icon(subject), x + (PICTURE_WIDTH - ICON) / 2, y + (PICTURE_HEIGHT - ICON) / 2, bright);
        }
    }
}
