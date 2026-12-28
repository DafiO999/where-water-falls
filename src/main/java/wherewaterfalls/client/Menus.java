package wherewaterfalls.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;
import wherewaterfalls.SettingsAccess;
import wherewaterfalls.settings.Settings;
import wherewaterfalls.settings.SettingsMessage;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Where the menu is opened from, and what the server's answers do to it. */
final class Menus {
    private static final SystemToast.SystemToastId TOAST = new SystemToast.SystemToastId();
    private static final int WIDE = 204;
    /** What the game's own button is pressed with. */
    private static final MouseButtonInfo CLICK = new MouseButtonInfo(0, 0);

    private static WeakReference<Screen> creating = new WeakReference<>(null);
    private static WeakReference<SettingsScreen> open = new WeakReference<>(null);

    private Menus() {}

    /** Called once as the game starts. */
    static void start() {
        // Makes the default file, so that it can be found before there is a world. A server makes it with its world.
        SettingsAccess.defaults();
    }

    /** The settings, for the list of mods: those of the world one is in, or else of all new ones. */
    static Screen settings(Screen parent) {
        return new SettingsScreen(parent, Minecraft.getInstance().level != null ? SettingsScreen.Mode.WORLD : SettingsScreen.Mode.DEFAULTS);
    }

    /** Notes which settings screen the server's answers are for. */
    static void shown(SettingsScreen screen) {
        open = new WeakReference<>(screen);
    }

    // --- the server

    /** Tells the server what this player chose for themself. */
    static void tellOwn() {
        if (!ClientPlatform.canSend()) return;
        ClientPlatform.send(new SettingsMessage(SettingsMessage.Kind.OWN, false, SettingsAccess.own().all(SettingsAccess.OWN)));
    }

    static void receive(SettingsMessage message) {
        switch (message.kind()) {
            case WORLD -> {
                SettingsScreen screen = open.get();
                if (screen != null) screen.arrive(Settings.STANDARD.with(message.values()), message.may());
            }
            case LAND_CHANGED -> toast(Look.text("saved.land"));
            case CHANGED -> toast(Look.text("saved"));
            case REFUSED -> toast(Look.text("refused"));
            // Only a player says these.
            case OWN, ASK, CHANGE -> {}
        }
    }

    static void toast(Component text) {
        SystemToast.addOrUpdate(Minecraft.getInstance().gui.toastManager(), TOAST, Look.text("title"), text);
    }

    // --- buttons on the game's own screens

    /** Adds a way to the settings to the screens that need one. */
    static void onScreen(Screen screen, Consumer<AbstractWidget> adder) {
        if (screen instanceof TitleScreen || screen instanceof SelectWorldScreen) {
            // Whatever world was about to be created won't be.
            SettingsAccess.choose(null);
            creating = new WeakReference<>(null);
        } else if (screen.children().stream().anyMatch(child -> child instanceof Entrance)) {
            // Some screens keep what they have when one comes back to them.
            return;
        } else if (screen instanceof CreateWorldScreen) {
            if (creating.get() != screen) {
                creating = new WeakReference<>(screen);
                SettingsAccess.choose(null);
            }
            Entrance entrance = new Entrance(210, "button", () -> new SettingsScreen(screen, SettingsScreen.Mode.NEW), button -> placeInCreation(screen, button));
            adder.accept(entrance);
            askBeforeCreating(screen, entrance, adder);
        } else if (screen instanceof PauseScreen pause && pause.showsPauseMenu()) {
            adder.accept(new Entrance(WIDE, "button.pause", () -> new SettingsScreen(screen, SettingsScreen.Mode.WORLD), new Consumer<>() {
                private boolean done;

                @Override
                public void accept(Entrance button) {
                    // Other mods move this menu about as it opens, so this waits until it is first drawn.
                    if (!done) placeInPause(screen, button);
                    done = true;
                }
            }));
        }
    }

    /** Has the game's button that creates the world show the settings first, by standing one in its place that does. */
    private static void askBeforeCreating(Screen screen, Entrance entrance, Consumer<AbstractWidget> adder) {
        Component name = Component.translatable("selectWorld.create");
        for (var child : screen.children()) {
            if (!(child instanceof Button creates) || !creates.getMessage().equals(name)) continue;
            Button asks = Button.builder(name, pressed -> Minecraft.getInstance().gui.setScreen(
                    new SettingsScreen(screen, SettingsScreen.Mode.NEW, () -> creates.onPress(CLICK)))).build();
            asks.setTabOrderGroup(1);
            entrance.creates = creates;
            entrance.asks = asks;
            entrance.standIn();
            adder.accept(asks);
            return;
        }
    }

    /**
     * Called before a screen is told of a key. The game creates a world when Enter is pressed and nothing else on the screen
     * wants it, and that has to show the settings first too. Returns whether the key has been dealt with.
     */
    static boolean onKey(Screen screen, KeyEvent key) {
        if (!(screen instanceof CreateWorldScreen) || !key.isConfirmation()) return false;
        for (var child : screen.children()) {
            if (!(child instanceof Entrance entrance) || entrance.asks == null) continue;
            var focused = screen.getFocused();
            if ((focused == null || !focused.keyPressed(key)) && entrance.asks.active) entrance.asks.onPress(key);
            return true;
        }
        return false;
    }

    /** Called just before a screen is drawn, when all else on it has its place. */
    static void beforeDrawing(Screen screen) {
        for (var child : screen.children()) {
            if (child instanceof Entrance button) {
                button.place.accept(button);
                button.standIn();
                return;
            }
        }
    }

    /** All that can be seen on a screen, but the button itself. */
    private static List<AbstractWidget> others(Screen screen, AbstractWidget button) {
        List<AbstractWidget> found = new ArrayList<>();
        for (var child : screen.children()) {
            if (child instanceof AbstractWidget widget && widget != button && widget.visible) found.add(widget);
        }
        return found;
    }

    /** Below everything else on the page about the world, which is the one that asks for a seed. */
    private static void placeInCreation(Screen screen, Entrance button) {
        Component seed = Component.translatable("selectWorld.enterSeed");
        List<AbstractWidget> others = others(screen, button);
        boolean right = others.stream().anyMatch(widget -> widget instanceof EditBox && widget.getMessage().equals(seed));
        button.visible = right;
        if (!right) return;
        int end = screen.height - 36;
        int bottom = 0;
        for (AbstractWidget widget : others) if (widget.getBottom() <= end) bottom = Math.max(bottom, widget.getBottom());
        button.setX((screen.width - button.getWidth()) / 2);
        button.setY(Math.min(bottom + 8, end - 20));
    }

    /** In a row of its own above the options, with all below it moved down. Where the window is too low, a small one at the side. */
    private static void placeInPause(Screen screen, Entrance button) {
        Component options = Component.translatable("menu.options");
        button.visible = true;
        List<AbstractWidget> others = others(screen, button);
        AbstractWidget row = others.stream().filter(widget -> widget.getMessage().equals(options)).findFirst().orElse(null);
        int bottom = others.stream().mapToInt(AbstractWidget::getBottom).max().orElse(0);
        if (row == null || bottom + 24 > screen.height - 2) {
            button.setWidth(20);
            button.setX(screen.width - 26);
            button.setY(6);
            return;
        }
        int y = row.getY();
        for (AbstractWidget widget : others) if (widget.getY() >= y) widget.setY(widget.getY() + 24);
        button.setX((screen.width - WIDE) / 2);
        button.setY(y);
    }

    /** The button that leads to the settings. */
    private static final class Entrance extends PictureButton {
        private final Consumer<Entrance> place;
        /** The game's button that creates the world, and the one that stands in its place. */
        private Button creates;
        private Button asks;

        Entrance(int width, String text, Supplier<Screen> screen, Consumer<Entrance> place) {
            super(width, Look.text(text), Look.sprite("menu/button"), 16, () -> Minecraft.getInstance().gui.setScreen(screen.get()));
            this.place = place;
            setTooltip(Tooltip.create(Look.text(text + ".hint")));
            // Until it has its place.
            visible = false;
        }

        private void standIn() {
            if (asks == null) return;
            creates.visible = false;
            asks.active = creates.active;
            asks.setRectangle(creates.getWidth(), creates.getHeight(), creates.getX(), creates.getY());
        }
    }
}
