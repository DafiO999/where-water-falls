package wherewaterfalls.settings;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/** The way settings go between a player's game and a server. */
public final class SettingsChannel {
    /** Any version, or none at all, so that players without the mod can join and players with it can go anywhere. */
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(new ResourceLocation("where_water_falls", "settings"),
            () -> "1", version -> true, version -> true);

    private SettingsChannel() {}
}
