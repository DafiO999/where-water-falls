package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import wherewaterfalls.settings.Settings;

import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * The land of a world that is made with one choice of settings, and the planners that know its water. A world that never
 * had its settings changed has just one.
 *
 * <p>A chunk belongs to the era in which work on it began, and stays with it: it may be finished long after the settings
 * have changed. Where two eras meet, each closes its water off from the other, as from land older than the mod.
 */
final class Era {
    /** The number of the era a chunk belongs to. Those of the first one don't carry it, so that they stay as they always were. */
    private static final WaterfallPlatform.Attachment<Integer> NUMBER = WaterfallPlatform.attachment("settings_era", Codec.INT);

    /** All eras of a level. Those of the past are only kept while there is room, and made again when they are needed. */
    private static final class Eras {
        private final Map<Integer, SoftReference<Era>> past = new HashMap<>();
        private volatile Era now;
    }

    private static final Map<ServerLevel, Eras> LEVELS = new WeakHashMap<>();
    /** The era of the chunk a thread is working on. */
    private static final ThreadLocal<Era> WORK = new ThreadLocal<>();

    final int number;
    final Settings settings;
    /** Whether another mod draws the rivers of its land. */
    final boolean shared;
    /** The era whose land this one only adds falls to, or null for one that land is made in. */
    final Era land;
    /** The finished land it adds them to, or null while they are only looked for. */
    final OwnFalls.Site site;
    /** What is looked for again on finished land, or null. */
    final OwnFalls.Nearby nearby;
    private volatile Era own;
    private final WeakReference<ServerLevel> level;
    /** Whether any land was made in it since the game started. */
    private volatile boolean used;
    private volatile WatercoursePlanner rivers;
    private volatile UndergroundPlanner caves;
    private volatile WeepingWalls walls;
    private volatile CoralFalls lagoons;
    private volatile VolcanoFalls volcanoes;
    private volatile SulfurSprings sulfur;
    private volatile WetlandFalls wetlands;
    private volatile PaleFalls hollows;
    private volatile DryRivers dry;
    private volatile MushroomFalls mushrooms;

    private Era(ServerLevel level, int number, Settings settings, boolean shared) {
        this(level, number, settings, shared, null, null, null);
    }

    private Era(ServerLevel level, int number, Settings settings, boolean shared, Era land, OwnFalls.Site site, OwnFalls.Nearby nearby) {
        this.level = new WeakReference<>(level);
        this.number = number;
        this.settings = settings;
        this.shared = shared;
        this.land = land;
        this.site = site;
        this.nearby = nearby;
    }

    // --- the falls of its own that land with rivers of another mod gets

    /** Plans the places of the mod's own falls as if no other mod drew any water, but none of the rivers between them. */
    Era own() {
        Era known = own;
        if (known != null) return known;
        synchronized (this) {
            if (own == null) own = new Era(level.get(), number, OwnFalls.without(settings), false, this, null, null);
            return own;
        }
    }

    /** One that knows a piece of finished land as it is, and nothing but what is to be made there. */
    Era at(OwnFalls.Site site) {
        Era whole = land == null ? this : land;
        return new Era(level.get(), number, whole.own().settings, false, whole, site, null);
    }

    /** One that looks for a place again on finished land. */
    Era near(OwnFalls.Nearby nearby) {
        Era whole = land == null ? this : land;
        return new Era(level.get(), number, whole.own().settings, false, whole, null, nearby);
    }

    /** Whether a chunk beside the one being made is finished, so that nothing may be carved in it ahead of time. */
    boolean closed(ChunkAccess chunk) {
        return strange(chunk) || (site != null ? site.finished(chunk) : chunk.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES));
    }

    static void register() {}

    // --- its planners

    WatercoursePlanner rivers() {
        WatercoursePlanner known = rivers;
        if (known != null) return known;
        synchronized (this) {
            if (rivers == null) rivers = WatercoursePlanner.shared(level.get(), this);
            return rivers;
        }
    }

    UndergroundPlanner caves() {
        // What lies below was made with the land.
        if (land != null) return land.caves();
        UndergroundPlanner known = caves;
        if (known != null) return known;
        synchronized (this) {
            if (caves == null) caves = UndergroundPlanner.shared(level.get(), this);
            return caves;
        }
    }

    WeepingWalls walls() {
        WeepingWalls known = walls;
        if (known != null) return known;
        synchronized (this) {
            if (walls == null) walls = WeepingWalls.shared(level.get(), this);
            return walls;
        }
    }

    CoralFalls lagoons() {
        CoralFalls known = lagoons;
        if (known != null) return known;
        synchronized (this) {
            if (lagoons == null) lagoons = CoralFalls.shared(level.get(), this);
            return lagoons;
        }
    }

    VolcanoFalls volcanoes() {
        VolcanoFalls known = volcanoes;
        if (known != null) return known;
        synchronized (this) {
            if (volcanoes == null) volcanoes = VolcanoFalls.shared(level.get(), this);
            return volcanoes;
        }
    }

    SulfurSprings sulfur() {
        SulfurSprings known = sulfur;
        if (known != null) return known;
        synchronized (this) {
            if (sulfur == null) sulfur = SulfurSprings.shared(level.get(), this);
            return sulfur;
        }
    }

    WetlandFalls wetlands() {
        WetlandFalls known = wetlands;
        if (known != null) return known;
        synchronized (this) {
            if (wetlands == null) wetlands = WetlandFalls.shared(level.get(), this);
            return wetlands;
        }
    }

    PaleFalls hollows() {
        PaleFalls known = hollows;
        if (known != null) return known;
        synchronized (this) {
            if (hollows == null) hollows = PaleFalls.shared(level.get(), this);
            return hollows;
        }
    }

    DryRivers dry() {
        DryRivers known = dry;
        if (known != null) return known;
        synchronized (this) {
            if (dry == null) dry = DryRivers.shared(level.get(), this);
            return dry;
        }
    }

    MushroomFalls mushrooms() {
        MushroomFalls known = mushrooms;
        if (known != null) return known;
        synchronized (this) {
            if (mushrooms == null) mushrooms = MushroomFalls.shared(level.get(), this);
            return mushrooms;
        }
    }

    // --- which one it is

    /** The era a thread works in, or else the present one. */
    static Era of(ServerLevel level) {
        Era work = WORK.get();
        return work != null && work.level.get() == level ? work : now(level);
    }

    static Era now(ServerLevel level) {
        Eras eras = eras(level);
        Era now = eras.now;
        return now != null ? now : settle(level, eras);
    }

    private static Eras eras(ServerLevel level) {
        synchronized (LEVELS) {
            return LEVELS.computeIfAbsent(level, key -> new Eras());
        }
    }

    /** Takes up the present settings of a world, as a whole. */
    private static Era settle(ServerLevel level, Eras eras) {
        WorldSettings world = WorldSettings.of(level.getServer());
        synchronized (eras) {
            Era now = eras.now;
            Settings settings = world.now();
            int number = world.land();
            if (now != null && now.number == number && now.settings.sameLand(settings)) return now;
            if (now != null) eras.past.put(now.number, new SoftReference<>(now));
            Era back = eras.past.containsKey(number) ? eras.past.get(number).get() : null;
            return eras.now = back != null && back.settings.sameLand(settings) ? back : new Era(level, number, settings, world.shared(number));
        }
    }

    /** Lets a level go on with settings that have changed. Whatever is being made at the moment is still made with the old ones. */
    static void change(ServerLevel level) {
        settle(level, eras(level));
    }

    private static Era at(ServerLevel level, int number) {
        Eras eras = eras(level);
        Era now = now(level);
        if (now.number == number) return now;
        synchronized (eras) {
            Era known = eras.past.containsKey(number) ? eras.past.get(number).get() : null;
            if (known == null) {
                WorldSettings world = WorldSettings.of(level.getServer());
                known = new Era(level, number, world.land(number), world.shared(number));
                eras.past.put(number, new SoftReference<>(known));
            }
            return known;
        }
    }

    /** The number of the era a chunk belongs to, or -1 for one that nothing was made in. */
    private static int number(ChunkAccess chunk) {
        Integer number = NUMBER.get(chunk);
        if (number != null) return number;
        return WatercourseFeature.begun(chunk) || UndergroundFeature.carved(chunk) || WeepingWallCarver.begun(chunk) || CoralCarver.begun(chunk)
                || VolcanoCarver.begun(chunk) || SulfurSpringCarver.begun(chunk) || WetlandCarver.begun(chunk) || PaleCarver.begun(chunk)
                || DryCarver.begun(chunk) || MushroomCarver.begun(chunk) ? 0 : -1;
    }

    // --- whose land it is

    /**
     * The kinds of falls that find places of their own beside the rivers, the first to choose first. Each keeps off the
     * land of those before it and is never asked by them, so none of them ever waits for another.
     */
    enum Rank { VOLCANO, SULFUR, WETLAND, DRY, PALE, MUSHROOM }

    private boolean has(Rank rank, int minX, int minZ, int maxX, int maxZ) {
        return switch (rank) {
            case VOLCANO -> volcanoes().covers(minX, minZ, maxX, maxZ);
            case SULFUR -> sulfur().covers(minX, minZ, maxX, maxZ);
            case WETLAND -> wetlands().covers(minX, minZ, maxX, maxZ);
            case DRY -> dry().covers(minX, minZ, maxX, maxZ);
            case PALE -> hollows().covers(minX, minZ, maxX, maxZ);
            case MUSHROOM -> mushrooms().covers(minX, minZ, maxX, maxZ);
        };
    }

    /** Whether a kind that chooses before this one has land in a block area. */
    boolean taken(Rank rank, int minX, int minZ, int maxX, int maxZ) {
        for (Rank other : Rank.values()) {
            if (other == rank) return false;
            if (has(other, minX, minZ, maxX, maxZ)) return true;
        }
        return false;
    }

    /** Whether any of them, but for the given one if there is one, has land in a block area. Never to be asked while planning. */
    boolean owned(Rank but, int minX, int minZ, int maxX, int maxZ) {
        for (Rank other : Rank.values()) {
            if (other != but && has(other, minX, minZ, maxX, maxZ)) return true;
        }
        return false;
    }

    // --- working on chunks

    /** Work on a chunk, all of it in the era the chunk belongs to. */
    static final class Work implements AutoCloseable {
        private final Era before = WORK.get();

        private Work(Era era) {
            WORK.set(era);
        }

        @Override
        public void close() {
            if (before == null) WORK.remove();
            else WORK.set(before);
        }
    }

    /** Begins to make a chunk, or goes on with it. */
    static Work make(ServerLevel level, ChunkAccess chunk) {
        int number = number(chunk);
        if (number >= 0) return new Work(at(level, number));
        Era era = now(level);
        // The settings may change at this very moment.
        while (!era.used && !WorldSettings.of(level.getServer()).use(era.number, era.settings)) era = settle(level, eras(level));
        era.used = true;
        era.claim(chunk);
        return new Work(era);
    }

    /** Begins to finish a chunk that is there. */
    static Work finish(ServerLevel level, ChunkAccess chunk) {
        return new Work(of(level, chunk));
    }

    /** Begins work in an era that is known already. */
    static Work in(Era era) {
        return new Work(era);
    }

    /** The era of a chunk that is there. */
    static Era of(ServerLevel level, ChunkAccess chunk) {
        return at(level, Math.max(0, number(chunk)));
    }

    /** Notes that a chunk belongs to this era. */
    void claim(ChunkAccess chunk) {
        if (number > 0) NUMBER.set(chunk, number);
    }

    /** Whether a chunk belongs to another era than this one. One that nothing was made in belongs to none. */
    boolean strange(ChunkAccess chunk) {
        int other = number(chunk);
        return other >= 0 && other != number;
    }

    private static final int[][] SIDES = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};

    /**
     * The sides on which a complete chunk ends against another era, one bit for each. The water of a cave may have been
     * carved before that land was there, and has to be closed off from it now. Courses above ground claim the chunks they
     * run on into, so they never end like that.
     */
    int seams(ServerLevel level, ChunkPos chunk) {
        int seams = 0;
        // The usual world has only one.
        if (WorldSettings.of(level.getServer()).land() == 0) return seams;
        for (int i = 0; i < SIDES.length; i++) {
            ChunkAccess neighbour = level.getChunkSource().getChunkNow(chunk.x() + SIDES[i][0], chunk.z() + SIDES[i][1]);
            if (neighbour != null && strange(neighbour)) seams |= 1 << i;
        }
        return seams;
    }

    /** Whether a column of a chunk with such sides is the last one before one of them. */
    static boolean last(int seams, int dx, int dz) {
        return seams != 0 && ((seams & 1) != 0 && dx == 0 || (seams & 2) != 0 && dx == 15 || (seams & 4) != 0 && dz == 0 || (seams & 8) != 0 && dz == 15);
    }

    /** The era a thread works in, or null. */
    static Era work() {
        return WORK.get();
    }
}
