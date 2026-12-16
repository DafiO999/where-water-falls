package wherewaterfalls.bundle;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.LoadingModList;

@Mod("where_water_falls")
public final class NeoForgeBundle {

    public NeoForgeBundle(IEventBus modBus, Dist dist) {
        String minecraft = LoadingModList.get().getModFileById("minecraft").getMods().stream()
                .filter(mod -> mod.getModId().equals("minecraft")).findFirst().orElseThrow()
                .getVersion().toString();
        Variant.construct("neoforge", minecraft, "NeoForgeWaterfalls",
                new Class<?>[]{IEventBus.class, Dist.class}, modBus, dist);
    }
}
