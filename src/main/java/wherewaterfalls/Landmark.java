package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongFunction;

/**
 * One of the falls that are worth a journey, wherever it was planned: what kind it is, where it lies, and by which blocks it is
 * known to be there. The plans alone don't tell that, as land may be older than the mod, and where another mod draws the rivers
 * some of the falls find no room.
 */
final class Landmark {
    /** The kinds of them, each with how far from its middle it is still the same fall. */
    enum Kind {
        COLOSSAL(96), HORSESHOE(80), TIERED(80), CIRCLE(72), RING(72), SPIRAL(56), TWIN(72), KEYHOLE(40), WEEPING(40), VOLCANO(64), SULFUR(40),
        WETLAND(56), PALE(40), DRY(48), MUSHROOM(56), CORAL(56);

        final int reach;

        Kind(int reach) {
            this.reach = reach;
        }

        String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Kind of(String id) {
            for (Kind kind : values()) if (kind.id().equals(id)) return kind;
            return null;
        }

        /** Whether the land notes where its water comes down. The others have little of it, or none. */
        boolean falls() {
            return switch (this) {
                case WEEPING, VOLCANO, SULFUR, PALE, DRY -> false;
                default -> true;
            };
        }

        /** Whether the settings of some land have any of it. */
        boolean on(wherewaterfalls.settings.Settings settings) {
            return settings.on(switch (this) {
                case COLOSSAL -> wherewaterfalls.settings.Setting.COLOSSAL;
                case HORSESHOE -> wherewaterfalls.settings.Setting.HORSESHOE;
                case TIERED -> wherewaterfalls.settings.Setting.TIERED;
                case CIRCLE -> wherewaterfalls.settings.Setting.CIRCLE;
                case RING -> wherewaterfalls.settings.Setting.RING;
                case SPIRAL -> wherewaterfalls.settings.Setting.SPIRAL;
                case TWIN -> wherewaterfalls.settings.Setting.TWIN;
                case KEYHOLE -> wherewaterfalls.settings.Setting.KEYHOLE;
                case WEEPING -> wherewaterfalls.settings.Setting.WEEPING;
                case VOLCANO -> wherewaterfalls.settings.Setting.VOLCANO;
                case SULFUR -> wherewaterfalls.settings.Setting.SULFUR_SPRINGS;
                case WETLAND -> wherewaterfalls.settings.Setting.WETLAND;
                case PALE -> wherewaterfalls.settings.Setting.PALE;
                case DRY -> wherewaterfalls.settings.Setting.DRY;
                case MUSHROOM -> wherewaterfalls.settings.Setting.MUSHROOM;
                case CORAL -> wherewaterfalls.settings.Setting.CORAL;
            });
        }

        /** Whether this version of the game has the land it lies in. */
        boolean known() {
            return this != PALE || wherewaterfalls.settings.Subject.PALE.known();
        }
    }

    /** What is known of a fall: whether it stands, can't any more, or is still to be made with its land. */
    enum State { THERE, MISSING, TO_COME }

    /** Heights in a column between which there is water or lava, or where there is none, bare ground. */
    private record Sign(int x, int z, int low, int high, boolean wet) {
        boolean holds(ChunkAccess chunk) {
            if (!wet) {
                int ground = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x & 15, z & 15);
                return ground >= low && ground <= high;
            }
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, high, z);
            for (; pos.getY() >= low; pos.move(0, -1, 0)) if (!chunk.getFluidState(pos).isEmpty()) return true;
            return false;
        }
    }

    /** How many signs are taken of each, and which share of those in the land looked at has to hold. */
    private static final int SIGNS = 24;
    private static final double ENOUGH = 0.6;
    /** How far around the middle of a big fall its water is looked at. */
    private static final int AROUND = 28;

    final Kind kind;
    final int x;
    final int z;
    private final Object thing;
    private final WatercoursePlanner planner;
    /** Whether another mod draws the rivers, so that its place is only found once the land is there. */
    private final boolean shared;
    private volatile List<Sign> signs;
    private volatile OwnFalls.Place place;

    private Landmark(Kind kind, double x, double z, Object thing, WatercoursePlanner planner, boolean shared) {
        this.kind = kind;
        this.x = (int) Math.floor(x);
        this.z = (int) Math.floor(z);
        this.thing = thing;
        this.planner = planner;
        this.shared = shared;
    }

    static boolean big(Object thing) {
        return thing instanceof ColossalFalls.Fall || thing instanceof HorseshoeLakes.Lake || thing instanceof TieredFalls.Falls
                || thing instanceof CircleFalls.Circle || thing instanceof SpiralFalls.Spiral || thing instanceof TwinFalls.Pair;
    }

    double from(double x, double z) {
        return Math.hypot(this.x + 0.5 - x, this.z + 0.5 - z);
    }

    /** A number of its own, which stays the same as long as its land does. */
    long key(long salt) {
        return WatercoursePlanner.mix(planner.terrain().seed() ^ salt, x, z);
    }

    // --- looking for them ---

    /** All whose middle lies in a block area. Takes a while in land that wasn't planned yet, so never on the server's own thread. */
    static List<Landmark> in(Era land, int minX, int minZ, int maxX, int maxZ) {
        List<Landmark> found = new ArrayList<>();
        for (Kind kind : Kind.values()) {
            found.addAll(in(land, kind, minX, minZ, maxX, maxZ));
        }
        return found;
    }

    /** Those of one kind. */
    static List<Landmark> in(Era land, Kind kind, int minX, int minZ, int maxX, int maxZ) {
        if (!kind.on(land.settings)) return List.of();
        Era era = land.shared ? land.own() : land;
        WatercoursePlanner planner = era.rivers();
        List<?> things = switch (kind) {
            case COLOSSAL -> planner.colossals(minX, minZ, maxX, maxZ);
            case HORSESHOE -> planner.greatFalls(minX, minZ, maxX, maxZ);
            case RING -> planner.rings(minX, minZ, maxX, maxZ);
            case TIERED -> planner.tieredFalls(minX, minZ, maxX, maxZ);
            case CIRCLE -> planner.circles(minX, minZ, maxX, maxZ);
            case SPIRAL -> planner.spirals(minX, minZ, maxX, maxZ);
            case TWIN -> planner.twins(minX, minZ, maxX, maxZ);
            case KEYHOLE -> planner.keyholesTouching(minX, minZ, maxX, maxZ);
            case WEEPING -> era.walls().touching(minX, minZ, maxX, maxZ);
            case VOLCANO -> era.volcanoes().touching(minX, minZ, maxX, maxZ);
            case SULFUR -> era.sulfur().touching(minX, minZ, maxX, maxZ);
            case WETLAND -> era.wetlands().touching(minX, minZ, maxX, maxZ);
            case PALE -> era.hollows().touching(minX, minZ, maxX, maxZ);
            case DRY -> era.dry().touching(minX, minZ, maxX, maxZ);
            case MUSHROOM -> era.mushrooms().touching(minX, minZ, maxX, maxZ);
            case CORAL -> era.lagoons().touching(minX, minZ, maxX, maxZ);
        };
        List<Landmark> found = new ArrayList<>();
        for (Object thing : things) {
            double[] at = middle(thing);
            if (at[0] < minX || at[0] > maxX || at[1] < minZ || at[1] > maxZ) continue;
            Landmark one = new Landmark(kind, at[0], at[1], thing, planner, land.shared);
            if (found.stream().noneMatch(other -> other.x == one.x && other.z == one.z)) found.add(one);
        }
        return found;
    }

    /** Where the water of a fall comes down, or the middle of a place without one big fall. */
    private static double[] middle(Object thing) {
        if (thing instanceof ColossalFalls.Fall one) return new double[]{one.site.x(), one.site.z()};
        if (thing instanceof HorseshoeLakes.Lake one) return new double[]{one.site.x(), one.site.z()};
        if (thing instanceof TieredFalls.Falls one) return new double[]{one.site.x(), one.site.z()};
        if (thing instanceof CircleFalls.Circle one) return new double[]{one.site.x(), one.site.z()};
        if (thing instanceof SpiralFalls.Spiral one) return new double[]{one.site.x(), one.site.z()};
        if (thing instanceof TwinFalls.Pair one) return new double[]{one.x, one.z};
        if (thing instanceof WatercourseShape one) return new double[]{one.keyhole.site.x(), one.keyhole.site.z()};
        if (thing instanceof WeepingWalls.Wall one) return new double[]{one.centerX(), one.centerZ()};
        if (thing instanceof Volcano one) return new double[]{one.x, one.z};
        if (thing instanceof SulfurSpring one) return new double[]{one.site.x(), one.site.z()};
        if (thing instanceof WetlandSteps one) return new double[]{one.site.x(), one.site.z()};
        if (thing instanceof PaleHollow one) return new double[]{one.site.x(), one.site.z()};
        if (thing instanceof DryRiver one) return new double[]{one.main.x(), one.main.z()};
        if (thing instanceof MushroomBrook one) return new double[]{one.fallX, one.fallZ};
        CoralLagoon one = (CoralLagoon) thing;
        return new double[]{one.site.x(), one.site.z()};
    }

    // --- whether it is there ---

    /** Works out what its presence is told by, which takes a while as well. */
    Landmark prepare() {
        if (shared) {
            if (place == null) place = OwnFalls.of(planner, thing);
        } else if (signs == null) signs = signs();
        return this;
    }

    private List<Sign> signs() {
        List<Sign> all = new ArrayList<>();
        if (big(thing)) {
            List<WatercourseShape> shapes = new ArrayList<>();
            for (var cell : FallSpots.cells(thing)) planner.shape(cell).ifPresent(shapes::add);
            // Some have a hole or an island where their river would run, so what counts is the water that was planned.
            var columns = WatercourseFeature.columns(shapes, planner.terrain(), x - AROUND, z - AROUND, 2 * AROUND, 2 * AROUND);
            for (int dx = 0; dx < 2 * AROUND; dx++) {
                for (int dz = 0; dz < 2 * AROUND; dz++) {
                    var column = columns[dx][dz];
                    if (column != null && column.kind() == WatercourseFeature.Kind.WATER) {
                        all.add(new Sign(x - AROUND + dx, z - AROUND + dz, column.level() - 1, column.level(), true));
                    }
                }
            }
        } else if (thing instanceof WatercourseShape shape) along(shape, all);
        else if (thing instanceof Volcano one) cells(all, one.x0, one.z0, one.deep, one.level);
        else if (thing instanceof SulfurSpring one) {
            for (SulfurSpring.Pool pool : one.pools) all.add(new Sign((int) Math.floor(pool.x()), (int) Math.floor(pool.z()), pool.level() - 1, pool.level(), true));
        } else if (thing instanceof WetlandSteps one) cells(all, one.x0, one.z0, (int) Math.sqrt(one.level.length), one.level);
        else if (thing instanceof PaleHollow one) cells(all, one.x0, one.z0, one.deep, one.level);
        else if (thing instanceof MushroomBrook one) cells(all, one.x0, one.z0, one.deep, one.level);
        else if (thing instanceof CoralLagoon one) {
            // The sea is there without it.
            int[] above = one.level.clone();
            for (int c = 0; c < above.length; c++) if (above[c] <= one.sea) above[c] = CoralLagoon.NONE;
            cells(all, one.x0, one.z0, one.deep, above);
        } else if (thing instanceof WeepingWalls.Wall one) {
            for (int c = 0; c < one.wet.length; c++) if (one.wet[c]) all.add(new Sign(one.x0 + c / one.deep, one.z0 + c % one.deep, one.base() - 2, one.top() + 1, true));
        } else if (thing instanceof DryRiver one) {
            for (int i = 0; i < one.xs.length; i++) {
                int bed = (int) Math.round(one.bed[i]);
                all.add(new Sign((int) Math.floor(one.xs[i]), (int) Math.floor(one.zs[i]), bed - 3, bed + 3, false));
            }
        }
        all.removeIf(sign -> from(sign.x, sign.z) > kind.reach);
        if (all.size() <= SIGNS) return List.copyOf(all);
        List<Sign> some = new ArrayList<>();
        for (int i = 0; i < SIGNS; i++) some.add(all.get(i * all.size() / SIGNS));
        return List.copyOf(some);
    }

    private static void along(WatercourseShape shape, List<Sign> all) {
        for (int i = 0; i < shape.count; i++) {
            all.add(new Sign((int) Math.floor(shape.xs[i]), (int) Math.floor(shape.zs[i]), shape.level[i] - 1, shape.level[i], true));
        }
    }

    private static void cells(List<Sign> all, int x0, int z0, int deep, int[] level) {
        for (int c = 0; c < level.length; c++) {
            if (level[c] != Integer.MIN_VALUE) all.add(new Sign(x0 + c / deep, z0 + c % deep, level[c] - 1, level[c], true));
        }
    }

    /** What can be told from the land around that is loaded, on the server's own thread. It has to be {@link #prepare}d. */
    State state(ServerLevel level) {
        return state((long key) -> level.getChunkSource().getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key)));
    }

    /** The same for land nobody is near, for which a chunk is read from what was saved. Land that was never made is not made for it. */
    State look(ServerLevel level) {
        State near = state(level);
        if (near == State.THERE) return near;
        Map<Long, Integer> counts = new HashMap<>();
        if (shared) {
            if (place == null) return State.MISSING;
            counts.put(ChunkPos.pack(place.middleX() >> 4, place.middleZ() >> 4), 1);
        } else for (Sign sign : signs) counts.merge(ChunkPos.pack(sign.x >> 4, sign.z >> 4), 1, Integer::sum);
        if (counts.isEmpty()) return State.MISSING;
        long most = counts.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow().getKey();
        ChunkAccess chunk = level.getChunkSource().getChunk(ChunkPos.getX(most), ChunkPos.getZ(most), ChunkStatus.EMPTY, true);
        if (chunk == null || !chunk.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES)) return State.TO_COME;
        return state((long key) -> key == most ? chunk : level.getChunkSource().getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key)));
    }

    private State state(LongFunction<ChunkAccess> land) {
        if (shared) {
            if (place == null) return State.MISSING;
            ChunkAccess chunk = land.apply(ChunkPos.pack(place.middleX() >> 4, place.middleZ() >> 4));
            if (chunk == null) return State.TO_COME;
            int[] at = OwnFalls.middle(chunk, place);
            ChunkAccess there = land.apply(ChunkPos.pack(at[0] >> 4, at[1] >> 4));
            if (there == null || place.name().equals(OwnFalls.kind(there))) return State.THERE;
            return SharedLand.waiting(chunk) ? State.TO_COME : State.MISSING;
        }
        int seen = 0;
        int held = 0;
        for (Sign sign : signs) {
            ChunkAccess chunk = land.apply(ChunkPos.pack(sign.x >> 4, sign.z >> 4));
            if (chunk == null) continue;
            seen++;
            if (sign.holds(chunk)) held++;
        }
        return signs.isEmpty() ? State.MISSING : seen == 0 ? State.TO_COME : held >= ENOUGH * seen ? State.THERE : State.MISSING;
    }

    /** What its signs say, for the debug commands. */
    String signs(ServerLevel level) {
        if (signs == null) return "";
        StringBuilder text = new StringBuilder();
        for (Sign sign : signs) {
            ChunkAccess chunk = level.getChunkSource().getChunkNow(sign.x >> 4, sign.z >> 4);
            text.append(' ').append(sign.x).append(' ').append(sign.low).append(' ').append(sign.z).append(chunk == null ? "?" : sign.holds(chunk) ? "+" : "-");
        }
        return text.toString();
    }

    /** Where it really is, as far as the land there is loaded: it may have moved to where it has room. */
    BlockPos at(ServerLevel level) {
        int[] at = {x, z};
        if (shared && place != null) {
            int[] now = SharedLand.middle(level, place);
            if (now[0] != place.middleX() || now[1] != place.middleZ()) at = now;
        }
        return new BlockPos(at[0], level.getSeaLevel(), at[1]);
    }
}
