package wherewaterfalls.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** A question in the middle of the screen, which the game itself only has in later versions. */
final class PopupScreen extends Screen {
    private static final int EDGE = 16;
    private static final int ROW = 24;

    private record Answer(Component text, Consumer<PopupScreen> action) {}

    static final class Builder {
        private final Screen behind;
        private final Component title;
        private final List<Answer> answers = new ArrayList<>();
        private Component message = Component.empty();
        private int width = 250;

        Builder(Screen behind, Component title) {
            this.behind = behind;
            this.title = title;
        }

        Builder setWidth(int width) {
            this.width = width;
            return this;
        }

        Builder setMessage(Component message) {
            this.message = message;
            return this;
        }

        Builder addButton(Component text, Consumer<PopupScreen> action) {
            answers.add(new Answer(text, action));
            return this;
        }

        PopupScreen build() {
            return new PopupScreen(this);
        }
    }

    private final Builder asked;
    private List<FormattedCharSequence> lines = List.of();
    private int left;
    private int top;
    private int high;

    private PopupScreen(Builder asked) {
        super(asked.title);
        this.asked = asked;
    }

    @Override
    protected void init() {
        lines = font.split(asked.message, asked.width - 2 * EDGE);
        high = EDGE + 2 * font.lineHeight + lines.size() * (font.lineHeight + 1) + 12 + asked.answers.size() * ROW - 4 + EDGE;
        left = (width - asked.width) / 2;
        top = (height - high) / 2;
        int y = top + high - EDGE + 4 - asked.answers.size() * ROW;
        for (Answer answer : asked.answers) {
            addRenderableWidget(Button.builder(answer.text, button -> answer.action.accept(this))
                    .bounds(left + EDGE, y, asked.width - 2 * EDGE, 20).build());
            y += ROW;
        }
    }

    @Override
    public void render(GuiGraphics game, int mouseX, int mouseY, float a) {
        asked.behind.render(game, -1, -1, a);
        game.flush();
        game.pose().pushPose();
        // Before what is behind, whose pictures and words lie at different depths.
        game.pose().translate(0, 0, 400);
        game.fill(0, 0, width, height, 0xA0000000);
        new GuiGraphicsExtractor(game).blitSprite(Look.sprite("menu/card"), left, top, asked.width, high);
        game.drawCenteredString(font, title, width / 2, top + EDGE, Look.WHITE);
        int y = top + EDGE + 2 * font.lineHeight;
        for (FormattedCharSequence line : lines) {
            game.drawCenteredString(font, line, width / 2, y, Look.WHITE);
            y += font.lineHeight + 1;
        }
        super.render(game, mouseX, mouseY, a);
        game.pose().popPose();
    }

    @Override
    public void resize(net.minecraft.client.Minecraft minecraft, int width, int height) {
        asked.behind.resize(minecraft, width, height);
        super.resize(minecraft, width, height);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(asked.behind);
    }
}
