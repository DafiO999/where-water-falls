package wherewaterfalls;

import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import org.slf4j.Logger;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;
import wherewaterfalls.settings.SettingsMessage;
import wherewaterfalls.settings.SettingsMessage.Kind;

/**
 * The server's side of the settings menu. A player's own game decides nothing here: it asks, and the server looks up who is
 * asking. In single player the menu goes the same way, so there is only one.
 */
final class SettingsTalk {
    private static final Logger LOGGER = LogUtils.getLogger();

    private SettingsTalk() {}

    static void register() {
        WaterfallPlatform.registerMessages(SettingsTalk::receive);
        // Reads the settings, or makes their file, even where no land and no animal has asked for them yet.
        WaterfallPlatform.afterLevelTick(level -> WorldSettings.of(level.getServer()));
    }

    /** Whether a player looks after this world: the one it belongs to, and admins of a server. */
    static boolean may(ServerPlayer player) {
        MinecraftServer server = player.level().getServer();
        return server.isSingleplayerOwner(player.nameAndId()) || player.permissions().hasPermission(Permissions.COMMANDS_ADMIN);
    }

    private static void receive(ServerPlayer player, SettingsMessage message) {
        MinecraftServer server = player.level().getServer();
        switch (message.kind()) {
            case OWN -> {
                Settings own = Settings.STANDARD;
                for (var one : message.values().entrySet()) {
                    if (one.getKey().scope == Setting.Scope.OWN) own = own.with(one.getKey(), one.getValue());
                }
                Senses.choose(player, own);
            }
            case ASK -> tell(player);
            case CHANGE -> {
                if (!may(player)) {
                    LOGGER.warn("{} asked for other waterfall settings, but doesn't look after this server", player.getPlainTextName());
                    WaterfallPlatform.send(player, new SettingsMessage(Kind.REFUSED));
                    tell(player);
                    return;
                }
                Settings wanted = WorldSettings.of(server).now();
                for (var one : message.values().entrySet()) {
                    if (WorldSettings.WORLD.test(one.getKey())) wanted = wanted.with(one.getKey(), one.getValue());
                }
                boolean land = change(server, wanted);
                LOGGER.info("{} changed the waterfall settings of this world", player.getPlainTextName());
                WaterfallPlatform.send(player, new SettingsMessage(land ? Kind.LAND_CHANGED : Kind.CHANGED));
            }
            // Only a server says these.
            case WORLD, LAND_CHANGED, CHANGED, REFUSED -> {}
        }
    }

    /** Gives a world other settings, from now on and as a whole. Returns whether new land will be different. */
    static boolean change(MinecraftServer server, Settings settings) {
        WorldSettings world = WorldSettings.of(server);
        if (settings.equals(world.now())) return false;
        boolean land = world.change(settings);
        if (land) for (ServerLevel level : server.getAllLevels()) Era.change(level);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) tell(player);
        return land;
    }

    /** Tells a player the settings of the world, if they have the mod. */
    private static void tell(ServerPlayer player) {
        Settings now = WorldSettings.of(player.level().getServer()).now();
        WaterfallPlatform.send(player, new SettingsMessage(Kind.WORLD, may(player), now.all(WorldSettings.WORLD)));
    }
}
