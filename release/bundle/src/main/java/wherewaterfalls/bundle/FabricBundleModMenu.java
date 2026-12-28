package wherewaterfalls.bundle;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/** Loaded only by Mod Menu itself. */
public final class FabricBundleModMenu implements ModMenuApi {

    @Override
    @SuppressWarnings("rawtypes") // Its type names a class of the game, which every version calls something else.
    public ConfigScreenFactory getModConfigScreenFactory() {
        return ((ModMenuApi) FabricBundle.construct("client.ModMenuEntry")).getModConfigScreenFactory();
    }

}
