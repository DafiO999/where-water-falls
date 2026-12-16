package wherewaterfalls.bundle;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

public final class FabricBundle implements ModInitializer {

    private static Object construct(String implementation) {
        String minecraft = FabricLoader.getInstance().getModContainer("minecraft").orElseThrow()
                .getMetadata().getVersion().getFriendlyString();
        return Variant.construct("fabric", minecraft, implementation, new Class<?>[0]);
    }

    @Override
    public void onInitialize() {
        ((ModInitializer) construct("FabricWaterfalls")).onInitialize();
    }

}
