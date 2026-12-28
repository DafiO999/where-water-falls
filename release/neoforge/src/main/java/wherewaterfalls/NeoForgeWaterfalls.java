package wherewaterfalls;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import wherewaterfalls.client.ClientPlatform;

@Mod("where_water_falls")
public final class NeoForgeWaterfalls {
    public NeoForgeWaterfalls(IEventBus bus, Dist dist) {
        WaterfallPlatform.initialize(bus);
        WhereWaterFalls.initialize();
        if (dist == Dist.CLIENT) ClientPlatform.start(bus);
    }
}
