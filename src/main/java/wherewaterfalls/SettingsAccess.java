package wherewaterfalls;

import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;
import wherewaterfalls.settings.SettingsFile;

import java.nio.file.Path;
import java.util.function.Predicate;

/** What the menu needs of the settings files on this computer. Those of a world it only knows from the server. */
public final class SettingsAccess {
    /** The settings of a world, and those of the default file. */
    public static final Predicate<Setting> WORLD = WorldSettings.WORLD;
    /** What each player chooses for themself. */
    public static final Predicate<Setting> OWN = setting -> setting.scope == Setting.Scope.OWN;

    private static final String OWN_ABOUT = """
            Where Water Falls
            What only you hear and see at the falls, in every world and on every server. It is easier to change in the game.""";

    private static Settings own;

    private SettingsAccess() {}

    /** What new worlds start with. */
    public static Settings defaults() {
        return WorldSettings.standard();
    }

    public static boolean setDefaults(Settings settings) {
        return WorldSettings.standard(settings);
    }

    /** What was chosen for the world that is about to be created, or null while nothing was. */
    public static Settings chosen() {
        return WorldSettings.chosen();
    }

    public static void choose(Settings settings) {
        WorldSettings.choose(settings);
    }

    /** What the player chose for themself. */
    public static synchronized Settings own() {
        if (own == null) {
            own = SettingsFile.read(ownFile(), OWN_ABOUT, OWN);
            if (own == null) own = Settings.STANDARD;
        }
        return own;
    }

    public static synchronized boolean setOwn(Settings settings) {
        own = settings;
        return SettingsFile.write(ownFile(), OWN_ABOUT, settings, OWN);
    }

    private static Path ownFile() {
        return WaterfallPlatform.configFolder().resolve(WhereWaterFalls.MOD_ID + "-mine.toml");
    }
}
