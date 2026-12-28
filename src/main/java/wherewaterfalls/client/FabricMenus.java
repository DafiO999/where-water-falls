package wherewaterfalls.client;

import net.fabricmc.api.ClientModInitializer;

public final class FabricMenus implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientPlatform.start();
    }
}
