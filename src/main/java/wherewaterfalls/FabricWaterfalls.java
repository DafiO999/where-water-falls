package wherewaterfalls;

import net.fabricmc.api.ModInitializer;

public final class FabricWaterfalls implements ModInitializer {
    @Override
    public void onInitialize() {
        WhereWaterFalls.initialize();
    }
}
