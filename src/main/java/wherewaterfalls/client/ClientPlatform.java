package wherewaterfalls.client;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import wherewaterfalls.effects.PuffMessage;
import wherewaterfalls.settings.SettingsMessage;

/** What the menu needs of the mod loader. */
final class ClientPlatform {
    private ClientPlatform() {}

    static void start() {
        Menus.start();
        ClientPlayNetworking.registerGlobalReceiver(SettingsMessage.TYPE, (message, context) -> Menus.receive(message));
        ClientPlayNetworking.registerGlobalReceiver(PuffMessage.TYPE, (message, context) -> FallFoam.receive(message));
        ClientTickEvents.END_CLIENT_TICK.register(minecraft -> FallFoam.tick());
        ClientPlayConnectionEvents.JOIN.register((listener, sender, minecraft) -> Menus.tellOwn());
        ScreenEvents.AFTER_INIT.register((minecraft, screen, width, height) -> {
            Menus.onScreen(screen, Screens.getWidgets(screen)::add);
            ScreenEvents.beforeExtract(screen).register((drawn, graphics, mouseX, mouseY, a) -> Menus.beforeDrawing(drawn));
            ScreenKeyboardEvents.allowKeyPress(screen).register((shown, key) -> !Menus.onKey(shown, key));
        });
    }

    /** Whether there is a server that knows about settings. */
    static boolean canSend() {
        return Minecraft.getInstance().getConnection() != null && ClientPlayNetworking.canSend(SettingsMessage.TYPE);
    }

    static void send(SettingsMessage message) {
        ClientPlayNetworking.send(message);
    }
}
