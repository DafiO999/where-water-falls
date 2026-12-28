package wherewaterfalls;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import wherewaterfalls.client.ClientPlatform;

@Mod("where_water_falls")
public final class ForgeWaterfalls {
    public ForgeWaterfalls() {
        WaterfallPlatform.initialize(FMLJavaModLoadingContext.get().getModEventBus());
        WhereWaterFalls.initialize();
        if (FMLEnvironment.dist == Dist.CLIENT) ClientPlatform.start();
    }
}
