package wherewaterfalls.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModLoadingContext;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.client.network.event.RegisterClientPayloadHandlersEvent;
import net.neoforged.neoforge.common.NeoForge;
import wherewaterfalls.effects.PuffMessage;
import wherewaterfalls.settings.SettingsMessage;

/** What the menu needs of the mod loader. */
public final class ClientPlatform {
    private ClientPlatform() {}

    /** Called for a client only, as a server has none of these classes. */
    public static void start(IEventBus modBus) {
        Menus.start();
        modBus.addListener((RegisterClientPayloadHandlersEvent event) -> event.register(SettingsMessage.TYPE, (message, context) -> Menus.receive(message)));
        modBus.addListener((RegisterClientPayloadHandlersEvent event) -> event.register(PuffMessage.TYPE, (message, context) -> FallFoam.receive(message)));
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> FallFoam.tick());
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> Menus.tellOwn());
        NeoForge.EVENT_BUS.addListener((ScreenEvent.Init.Post event) -> Menus.onScreen(event.getScreen(), (AbstractWidget widget) -> event.addListener(widget)));
        NeoForge.EVENT_BUS.addListener((ScreenEvent.Render.Pre event) -> Menus.beforeDrawing(event.getScreen()));
        NeoForge.EVENT_BUS.addListener((ScreenEvent.KeyPressed.Pre event) -> {
            if (Menus.onKey(event.getScreen(), event.getKeyEvent())) event.setCanceled(true);
        });
        ModLoadingContext.get().getActiveContainer().registerExtensionPoint(IConfigScreenFactory.class, (container, parent) -> Menus.settings(parent));
    }

    /** Whether there is a server that knows about settings. */
    static boolean canSend() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.hasChannel(SettingsMessage.TYPE);
    }

    static void send(SettingsMessage message) {
        ClientPacketDistributor.sendToServer(message);
    }
}
