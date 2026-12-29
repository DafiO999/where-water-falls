package wherewaterfalls;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;
import wherewaterfalls.settings.SettingsFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Predicate;

/**
 * The settings of one world, and those its land was made with so far.
 *
 * <p>Every world keeps its own beside its other data. A new one starts from what was chosen while it was created, or from
 * the default file. A dedicated server always goes by its default file, so that is the one place its admins look after.
 *
 * <p>Land that is there stays as it is when the settings change, but some of the work on it is still to come: a chunk is
 * finished only once those around it are there. So all the settings any land was made with are kept, by number, and
 * each chunk is finished with its own. See {@link Era}. The same goes for whether another mod draws the rivers of a land.
 */
final class WorldSettings {
    /** What a world and the default file hold: everything but what each player chooses for themself. */
    static final Predicate<Setting> WORLD = setting -> setting.scope != Setting.Scope.OWN;
    private static final Predicate<Setting> LAND = setting -> setting.scope == Setting.Scope.LAND;

    private static final String DEFAULT_ABOUT = """
            Where Water Falls
            Every new world starts with these settings. A server uses them for its world all the time.
            In a single player world, change them from the pause menu instead: each world keeps settings of its own.
            Only land that nobody has visited yet follows a change, and rivers may end where old and new land meet.
            After a change on a running server, use /wwf config reload.""";
    private static final String WORLD_ABOUT = """
            Where Water Falls
            The settings of this world. They are easier to change in the game, from the pause menu.
            Only land that nobody has visited yet follows a change, and rivers may end where old and new land meet.
            On a server, the file in the server's config folder is used instead.""";
    private static final String LAND_ABOUT = """
            Where Water Falls
            Part of this world's land was made with these settings, and it is finished with them when someone comes back to it.
            Please leave this file as it is.""";

    private static final Map<MinecraftServer, WorldSettings> WORLDS = new WeakHashMap<>();
    /** What was chosen for the world that is about to be created, or null. */
    private static volatile Settings chosen;

    /** The settings a land was made with, and whether its rivers are those of another mod. See {@link StreamsCompat}. */
    private record Land(Settings settings, boolean shared) {
        boolean same(Settings other, boolean shared) {
            return this.shared == shared && settings.sameLand(other);
        }
    }

    private final Path data;
    private final Path folder;
    private final boolean dedicated;
    private final List<Land> lands = new ArrayList<>();
    private volatile Settings now;
    private volatile int land;
    /** Whether any land was made with the present ones. */
    private volatile boolean used;

    private WorldSettings(MinecraftServer server) {
        data = server.getWorldPath(LevelResource.ROOT).resolve("data");
        folder = data.resolve(WhereWaterFalls.MOD_ID);
        dedicated = server.isDedicatedServer();
        // Asked first of all, as the mod leaves this file in every world it has planned.
        boolean known = Files.isRegularFile(data.resolve(StreamsCompat.FILE));
        int count = 0;
        while (Files.exists(file(count))) count++;
        boolean[] shared = StreamsCompat.read(data, Math.max(1, count));
        // One that can't be told is taken to be as the game is now.
        if (shared == null) Arrays.fill(shared = new boolean[Math.max(1, count)], StreamsCompat.here());
        Path own = own();
        Settings before = SettingsFile.read(own, WORLD_ABOUT, WORLD);
        for (int i = 0; i < count; i++) {
            Settings one = SettingsFile.read(file(i), LAND_ABOUT, LAND);
            // The numbers of the others must stay as they are.
            if (one == null) SettingsFile.write(file(i), LAND_ABOUT, one = Settings.STANDARD, LAND);
            lands.add(new Land(one, shared[i]));
        }
        // Land from before there were settings is as the mod makes it by itself.
        if (known && lands.isEmpty()) keep(new Land(Settings.STANDARD, shared[0]));
        // Where a file got lost, the world goes on with what it had last.
        Settings last = before != null ? before : known ? lands.getLast().settings : null;
        Settings wanted = dedicated ? standardOr(last) : last != null ? last : chosen != null ? chosen : standard();
        chosen = null;
        now = wanted;
        used = true;
        settle(wanted);
        // The file may have got lost.
        if (!known) remember();
        SettingsFile.write(own, WORLD_ABOUT, wanted, WORLD);
    }

    static WorldSettings of(MinecraftServer server) {
        synchronized (WORLDS) {
            return WORLDS.computeIfAbsent(server, WorldSettings::new);
        }
    }

    // --- the default file

    static Path defaults() {
        return WaterfallPlatform.configFolder().resolve(WhereWaterFalls.MOD_ID + ".toml");
    }

    /** What new worlds start with, read anew. Makes the file where there is none. */
    static Settings standard() {
        return standardOr(null);
    }

    private static Settings standardOr(Settings otherwise) {
        Settings read = SettingsFile.read(defaults(), DEFAULT_ABOUT, WORLD);
        if (read != null) return read;
        if (otherwise == null) otherwise = Settings.STANDARD;
        standard(otherwise);
        return otherwise;
    }

    static boolean standard(Settings settings) {
        return SettingsFile.write(defaults(), DEFAULT_ABOUT, settings, WORLD);
    }

    /** Sets what the next new world starts with, or null for the default file. */
    static void choose(Settings settings) {
        chosen = settings;
    }

    static Settings chosen() {
        return chosen;
    }

    // --- this world

    Settings now() {
        return now;
    }

    /** The number of the settings new land is made with. */
    int land() {
        return land;
    }

    /** The settings land with a number was made with. */
    synchronized Settings land(int number) {
        return number >= 0 && number < lands.size() ? lands.get(number).settings : now;
    }

    /** Whether another mod draws the rivers of the land with a number. */
    synchronized boolean shared(int number) {
        return number >= 0 && number < lands.size() ? lands.get(number).shared : StreamsCompat.here();
    }

    /** Notes that land is made with some settings, so they have to be kept. False where they have been replaced already. */
    synchronized boolean use(int number, Settings settings) {
        if (number != land) return number < lands.size() && lands.get(number).settings.sameLand(settings);
        if (!lands.get(number).settings.sameLand(settings)) return false;
        used = true;
        return true;
    }

    /** Changes the settings. Returns whether new land will be different. */
    synchronized boolean change(Settings settings) {
        boolean different = !settings.sameLand(now);
        now = settings;
        if (different) settle(settings);
        SettingsFile.write(own(), WORLD_ABOUT, settings, WORLD);
        if (dedicated) standard(settings);
        return different;
    }

    /** Reads the file of this world again, after someone changed it by hand. Null where there is none. */
    SettingsFile.Read reread() {
        SettingsFile.Read read = dedicated ? SettingsFile.check(defaults(), DEFAULT_ABOUT, WORLD) : SettingsFile.check(own(), WORLD_ABOUT, WORLD);
        if (read == null) {
            if (dedicated) standard(now);
            else SettingsFile.write(own(), WORLD_ABOUT, now, WORLD);
        }
        return read;
    }

    private Path own() {
        return folder.resolve("settings.toml");
    }

    /** Finds the number of the settings land is made with from now on, or gives them one. */
    private void settle(Settings settings) {
        boolean shared = StreamsCompat.here();
        for (int i = 0; i < lands.size(); i++) {
            if (!lands.get(i).same(settings, shared)) continue;
            // Going back to earlier settings goes on with the land made with those.
            land = i;
            used = true;
            return;
        }
        if (!used && land == lands.size() - 1) lands.remove(land);
        land = lands.size();
        used = false;
        keep(new Land(settings, shared));
    }

    private void keep(Land land) {
        lands.add(land);
        SettingsFile.write(file(lands.size() - 1), LAND_ABOUT, land.settings, LAND);
        remember();
    }

    /** Notes which lands have rivers of another mod. */
    private void remember() {
        boolean[] shared = new boolean[lands.size()];
        for (int i = 0; i < shared.length; i++) shared[i] = lands.get(i).shared;
        StreamsCompat.write(data, shared);
    }

    private Path file(int number) {
        return folder.resolve("land-" + number + ".toml");
    }
}
