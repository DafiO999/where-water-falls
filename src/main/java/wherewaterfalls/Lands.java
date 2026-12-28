package wherewaterfalls;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

/** The kinds of land that water may begin in. Rivers run on through all others. */
final class Lands {
    private static final Setting[] ALL = {Setting.MEADOWS, Setting.MOUNTAINS, Setting.SNOW, Setting.JUNGLE, Setting.SAVANNA, Setting.BADLANDS,
            Setting.DESERT, Setting.ROCKY};

    private Lands() {}

    /** Whether no kind of land is left out, so that none has to be looked at. */
    static boolean all(Settings settings) {
        for (Setting land : ALL) if (!settings.on(land)) return false;
        return true;
    }

    static boolean has(WatercourseTerrain terrain, int x, int z) {
        return all(terrain.settings()) || has(terrain.settings(), terrain.biome(x, terrain.surface(x, z), z));
    }

    static boolean has(Settings settings, Holder<Biome> biome) {
        return settings.on(switch (WatercourseTheme.of(biome)) {
            case ALPINE -> Setting.MOUNTAINS;
            case GLACIER -> Setting.SNOW;
            case CLOUD_FOREST -> Setting.JUNGLE;
            case SAVANNA -> Setting.SAVANNA;
            case SANDSTONE -> Setting.BADLANDS;
            case OASIS -> Setting.DESERT;
            case BASALT -> Setting.ROCKY;
            case TEMPERATE, COASTAL, CAVERN, TRAVERTINE, HOT_SPRING, CHERRY -> Setting.MEADOWS;
        });
    }
}
