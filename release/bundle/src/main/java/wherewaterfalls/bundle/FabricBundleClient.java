package wherewaterfalls.bundle;

import net.fabricmc.api.ClientModInitializer;

public final class FabricBundleClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        ((ClientModInitializer) FabricBundle.construct("client.FabricMenus")).onInitializeClient();
    }

}
