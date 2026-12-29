package wherewaterfalls.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.ModLoadingContext;
import wherewaterfalls.settings.SettingsChannel;
import wherewaterfalls.effects.PuffMessage;
import wherewaterfalls.settings.SettingsMessage;

/** What the menu needs of the mod loader. */
public final class ClientPlatform {
    private ClientPlatform() {}

    /** Called for a client only, as a server has none of these classes. */
    public static void start() {
        Menus.start();
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) FallFoam.tick();
        });
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> Menus.tellOwn());
        MinecraftForge.EVENT_BUS.addListener((ScreenEvent.Init.Post event) -> Menus.onScreen(event.getScreen(), (AbstractWidget widget) -> event.addListener(widget)));
        MinecraftForge.EVENT_BUS.addListener((ScreenEvent.Render.Pre event) -> Menus.beforeDrawing(event.getScreen()));
        MinecraftForge.EVENT_BUS.addListener((ScreenEvent.KeyPressed.Pre event) -> {
            if (Menus.onKey(event.getScreen(), event.getKeyCode(), event.getScanCode(), event.getModifiers())) event.setCanceled(true);
        });
        ModLoadingContext.get().registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory((minecraft, parent) -> Menus.settings(parent)));
    }

    public static void receive(SettingsMessage message) {
        Menus.receive(message);
    }

    public static void receive(PuffMessage message) {
        FallFoam.receive(message);
    }

    /** Whether there is a server that knows about settings. */
    static boolean canSend() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && SettingsChannel.CHANNEL.isRemotePresent(connection.getConnection());
    }

    static void send(SettingsMessage message) {
        SettingsChannel.CHANNEL.sendToServer(message);
    }
}
