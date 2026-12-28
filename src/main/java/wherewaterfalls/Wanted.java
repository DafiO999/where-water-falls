package wherewaterfalls;

import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

/** Makes something in the land rarer. Each place is drawn by itself, so whatever is left stays just where it was. */
final class Wanted {
    private static final long SALT = 0x57616E746564L;

    private Wanted() {}

    /**
     * Whether something that would be at a place is still wanted there.
     *
     * @param on     its switch
     * @param common how common it is; above 100 percent it is always wanted, and whoever draws it has to do the rest
     */
    static boolean at(Settings settings, Setting on, Setting common, long seed, int x, int z) {
        return settings.on(on) && at(settings, common, seed, x, z);
    }

    static boolean at(Settings settings, Setting common, long seed, int x, int z) {
        double share = settings.share(common);
        // The name and not the number of the setting, so that others may be added before it.
        return share >= 1 || (WatercoursePlanner.mix(seed ^ SALT ^ common.key().hashCode() * 0x9E3779B97F4A7C15L, x, z) >>> 11) * 0x1.0p-53 < share;
    }
}
