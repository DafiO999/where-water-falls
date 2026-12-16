package wherewaterfalls;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod("where_water_falls")
public final class ForgeWaterfalls {
    public ForgeWaterfalls() {
        WaterfallPlatform.initialize(FMLJavaModLoadingContext.get().getModEventBus());
        WhereWaterFalls.initialize();
    }
}
