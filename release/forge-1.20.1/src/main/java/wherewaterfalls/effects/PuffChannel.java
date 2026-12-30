package wherewaterfalls.effects;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/** The way particles go to a player's game. One of its own, as an earlier version of the mod knows only the one for settings. */
public final class PuffChannel {
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(new ResourceLocation("where_water_falls", "puffs"),
            () -> "1", version -> true, version -> true);

    private PuffChannel() {}
}
