package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Finds places in pale gardens where the ground drops far enough for a thin curtain of water over a still, dark pool. What a
 * place becomes is worked out by {@link PaleHollow}.
 *
 * <p>Hardly any brook runs through a pale garden, small as they are, so these falls have places of their own: at most one in
 * each square of the world, on a slope that is there already. They rank below every other water of the mod: they are planned
 * after it and only where nothing else is, so no stream changes because of one.
 */
final class PaleFalls {
    private static final long SALT = 0x50616C6546616C6CL;
    static final int SQUARE = 256;
    /** How far a place reaches from its lip at the most, and how far the lips of two of them lie apart. */
    static final int REACH = 72;
    private static final int APART = 150;
    /** The share of squares that are looked at, where there is a garden in them. */
    static final double CHANCE = 0.9;
    /** Spacing of the first look at the climate, of a closer one, and of that at the height of the land. */
    private static final int CLIMATE = 32;
    private static final int NEARER = 16;
    static final int COARSE = 8;
    /** The height at which the climate is asked for: any above ground will do. */
    private static final int ABOVE = 96;
    /** Slopes looked at closely in a square, and how far they lie apart. */
    private static final int TRIES = 12;
    private static final int SPREAD = 18;
    /** The least and the most a fall drops, and how far the pool may be sunk into ground that hardly falls. */
    static final int LEAST_DROP = 5;
    static final int MOST_DROP = 17;
    private static final int SUNK = 3;
    /** How much of a place has to lie in the garden. */
    private static final double SHARE = 0.82;
    /** How far other water has to stay away, and how many chunks buildings. */
    private static final int CLEAR = 6;
    private static final int BUILT = 3;

    /** Not in every version this is built for. */
    private static final ResourceKey<Biome> GARDEN = ResourceKey.create(Registries.BIOME, Identifier.withDefaultNamespace("pale_garden"));

    static final LongAdder SEARCHED = new LongAdder();
    static final LongAdder LOOKED = new LongAdder();
    static final LongAdder NANOS = new LongAdder();

    private final WatercourseTerrain.World world;
    private final Others others;
    private final WatercoursePlanner.Lru<Optional<PaleHollow>> found = new WatercoursePlanner.Lru<>(1024);
    private final WatercoursePlanner.Lru<Optional<PaleHollow>> squares = new WatercoursePlanner.Lru<>(1024);

    /** Tells whether other water of the mod lies where a place would change the land. */
    interface Others {
        boolean clear(WatercourseTerrain terrain, PaleHollow hollow);
    }

    PaleFalls(WatercourseTerrain.World world, Others others) {
        this.world = world;
        this.others = others;
    }

    static PaleFalls of(ServerLevel level) {
        return Era.of(level).hollows();
    }

    /** Makes the shared ones of an era. */
    static PaleFalls shared(ServerLevel level, Era era) {
        return new PaleFalls(WatercourseTerrain.World.of(level, era), others(era.rivers(), era.caves(), era.walls(), era.lagoons(), era));
    }

    /** The same with nothing planned yet, for checking that places don't depend on what was planned first. */
    static PaleFalls detached(ServerLevel level) {
        return new PaleFalls(WatercourseTerrain.World.of(level, Era.of(level)), others(WatercoursePlanner.detached(level),
                UndergroundPlanner.detached(level, true), WeepingWalls.detached(level), CoralFalls.detached(level), Era.of(level)));
    }

    static Others others(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons, Era era) {
        return (terrain, hollow) -> clear(planner, underground, walls, lagoons, era, terrain, hollow);
    }

    /** The places that reach into a block area. */
    List<PaleHollow> touching(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared() || !PaleRock.known()) return List.of();
        if (world.site() != null) return world.site().places(PaleHollow.class, one -> one.covers(minX, minZ, maxX, maxZ));
        List<PaleHollow> all = new ArrayList<>(1);
        for (int x = Math.floorDiv(minX - REACH, SQUARE); x <= Math.floorDiv(maxX + REACH, SQUARE); x++) {
            for (int z = Math.floorDiv(minZ - REACH, SQUARE); z <= Math.floorDiv(maxZ + REACH, SQUARE); z++) {
                PaleHollow hollow = at(x, z);
                if (hollow != null && hollow.covers(minX, minZ, maxX, maxZ)) all.add(hollow);
            }
        }
        return all;
    }

    /** Whether a place lies anywhere in a block area, for shapes that rank below. */
    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return !touching(minX, minZ, maxX, maxZ).isEmpty();
    }

    /** Whether a place is in the waters of a pale garden fall, where nothing lives. */
    static boolean silent(ServerLevel level, BlockPos pos) {
        return garden(level.getBiome(pos)) && (of(level).covers(pos.getX(), pos.getZ(), pos.getX(), pos.getZ()) || OwnFalls.stands(level, pos, "pale"));
    }

    /** The place of a square, or null. Of two close to each other only one is made, whichever of them is asked for first. */
    PaleHollow at(int squareX, int squareZ) {
        return squares.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            PaleHollow own = first(squareX, squareZ);
            if (own == null) return Optional.empty();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    // A square that lies too far off as a whole needn't be searched.
                    if (dx == 0 && dz == 0 || Math.hypot(off(own.site.x(), squareX + dx), off(own.site.z(), squareZ + dz)) >= APART) continue;
                    PaleHollow other = first(squareX + dx, squareZ + dz);
                    if (other == null || Math.hypot(other.site.x() - own.site.x(), other.site.z() - own.site.z()) >= APART) continue;
                    if (other.rank > own.rank || other.rank == own.rank && other.key > own.key) return Optional.empty();
                }
            }
            return Optional.of(own);
        }).orElse(null);
    }

    /** How far a square lies from a place, along one axis. */
    private static double off(double at, int square) {
        return Math.max(0, Math.max(square * (double) SQUARE - at, at - (square + 1) * (double) SQUARE));
    }

    /** The best place of a square, whatever lies in the squares around it. */
    private PaleHollow first(int squareX, int squareZ) {
        return found.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            var random = new SplittableRandom(WatercoursePlanner.mix(world.seed() ^ SALT, squareX, squareZ));
            // The same draw for every setting, so whatever is left of them stays where it was.
            if (random.nextDouble() >= CHANCE * world.settings().common(Setting.PALE, Setting.PALE_COMMON)) return Optional.empty();
            long start = System.nanoTime();
            SEARCHED.increment();
            Optional<PaleHollow> best = Optional.ofNullable(find(squareX, squareZ));
            NANOS.add(System.nanoTime() - start);
            return best;
        }).orElse(null);
    }

    static boolean garden(Holder<Biome> biome) {
        return biome.is(GARDEN);
    }

    private static boolean garden(WatercourseTerrain terrain, int x, int z) {
        return garden(terrain.biome(x, ABOVE, z));
    }

    // --- finding a slope ---

    /**
     * An edge that water can drop over.
     *
     * @param x    the middle of the lip
     * @param way  the way the water runs, in radians from +x towards +z
     * @param lip  the surface of the water on it, and {@code pool} that of the still water below
     * @param reach how far the pool reaches out from the lip
     */
    record Site(double x, double z, double way, int lip, int pool, double reach) {
        int drop() {
            return lip - pool;
        }
    }

    /** A place on a slope, and the way down there. */
    private record Spot(int x, int z, double way, double worth) {}

    private PaleHollow find(int squareX, int squareZ) {
        int x0 = squareX * SQUARE;
        int z0 = squareZ * SQUARE;
        var terrain = new WatercourseTerrain(world);
        boolean any = false;
        for (int i = CLIMATE / 2; i < SQUARE && !any; i += CLIMATE) {
            for (int j = CLIMATE / 2; j < SQUARE && !any; j += CLIMATE) any = garden(terrain, x0 + i, z0 + j);
        }
        if (!any) return null;
        LOOKED.increment();
        var ground = new CoralFalls.Land(terrain);
        List<PaleFalls.Site> tried = new ArrayList<>();
        for (Spot spot : spots(terrain, x0, z0)) {
            Site site = site(ground, spot);
            if (site == null || tried.stream().anyMatch(other -> Math.hypot(other.x - site.x, other.z - site.z) < 6)) continue;
            tried.add(site);
            int x = (int) Math.floor(site.x);
            int z = (int) Math.floor(site.z);
            if (Math.floorDiv(x, SQUARE) != squareX || Math.floorDiv(z, SQUARE) != squareZ) continue;
            if (!Lands.has(terrain, x, z) || terrain.nearVillage(x, z) || terrain.nearBuilding(x, z, BUILT)) continue;
            var hollow = new PaleHollow(ground, site, WatercoursePlanner.mix(world.seed() ^ SALT + 1, x, z));
            if (hollow.fault != null || hollow.share(garden(terrain)) < SHARE) continue;
            if (others.clear(terrain, hollow)) return hollow;
        }
        return null;
    }

    private static boolean inside(WatercourseTerrain terrain, int x, int z) {
        if (!garden(terrain, x, z)) return false;
        int out = 0;
        for (int[] side : SIDES) if (!garden(terrain, x + 14 * side[0], z + 14 * side[1])) out++;
        return out < 2;
    }

    private static PaleHollow.Place garden(WatercourseTerrain terrain) {
        return (x, y, z) -> garden(terrain.biome(x, y, z));
    }

    private static final int WAYS = 8;

    /** Slopes in the garden of a square from widely spaced heights, the best first. */
    private List<Spot> spots(WatercourseTerrain terrain, int x0, int z0) {
        List<Spot> all = new ArrayList<>();
        for (int a = 0; a < SQUARE; a += NEARER) {
            for (int b = 0; b < SQUARE; b += NEARER) {
                // Its edges are left out, as a place reaches out to all sides.
                if (!inside(terrain, x0 + a + NEARER / 2, z0 + b + NEARER / 2)) continue;
                for (int i = 0; i < NEARER; i += COARSE) for (int j = 0; j < NEARER; j += COARSE) {
                    int x = x0 + a + i;
                    int z = z0 + b + j;
                    int here = terrain.floor(x, z);
                    double most = 0;
                    double way = 0;
                    for (int k = 0; k < WAYS; k++) {
                        int dx = (int) Math.round(Math.cos(k * Math.PI / 4));
                        int dz = (int) Math.round(Math.sin(k * Math.PI / 4));
                        // Two steps of eight blocks, or one and a half of eleven.
                        int out = 2;
                        int down = here - terrain.floor(x + out * COARSE * dx, z + out * COARSE * dz);
                        if (down < 2) continue;
                        int behind = terrain.floor(x - COARSE * dx, z - COARSE * dz) - here;
                        int further = terrain.floor(x - 2 * COARSE * dx, z - 2 * COARSE * dz) - here;
                        int on = terrain.floor(x + 3 * COARSE * dx, z + 3 * COARSE * dz) - (here - down);
                        // Even ground behind for the brook, and at the foot for the pool.
                        double worth = 1.1 * Math.min(down, 13) - (dx != 0 && dz != 0 ? 1 : 0) - 0.9 * Math.abs(Math.min(0, behind)) - 0.9 * Math.abs(Math.min(0, further))
                                - 0.3 * Math.max(0, behind - 2) - 0.8 * Math.max(0, -on - 1);
                        if (worth <= most) continue;
                        most = worth;
                        way = k * Math.PI / 4;
                    }
                    if (most > 0) all.add(new Spot(x, z, way, most + 4 * ((WatercoursePlanner.mix(world.seed() ^ SALT + 2, x, z) >>> 11) * 0x1.0p-53)));
                }
            }
        }
        all.sort(Comparator.comparingDouble((Spot spot) -> -spot.worth).thenComparingInt(Spot::x).thenComparingInt(Spot::z));
        List<Spot> kept = new ArrayList<>();
        for (Spot spot : all) {
            if (kept.size() == TRIES) break;
            if (kept.stream().noneMatch(other -> Math.hypot(other.x - spot.x, other.z - spot.z) < SPREAD)) kept.add(spot);
        }
        return kept;
    }

    /** Moves an edge about on its slope to where the least land has to go for it, or null where it drops too little. */
    private static Site site(CoralFalls.Land land, Spot spot) {
        Site best = null;
        double most = 0;
        for (int turn = -2; turn <= 2; turn++) {
            double way = spot.way + turn * Math.PI / 12;
            double cos = Math.cos(way);
            double sin = Math.sin(way);
            for (int shift = -8; shift <= 12; shift += 2) {
                double x = spot.x + shift * cos;
                double z = spot.z + shift * sin;
                double low = Double.MAX_VALUE;
                for (int back = 1; back <= 9; back += 4) {
                    for (int side = -1; side <= 1; side++) low = Math.min(low, land.at(x - back * cos - 3.5 * side * sin, z - back * sin + 3.5 * side * cos));
                }
                int lip = (int) Math.floor(low);
                double here = land.at(x, z);
                if (here - lip > 4) continue;
                for (int reach = 9; reach <= 15; reach += 3) {
                    // The pool lies as low as the lowest ground around it, but for a dip that is easily filled.
                    double least = Double.MAX_VALUE;
                    double second = Double.MAX_VALUE;
                    double highest = -Double.MAX_VALUE;
                    for (int k = -4; k <= 4; k++) {
                        double angle = way + k * Math.PI / 7;
                        double ground = land.at(x + 0.5 * reach * cos + (0.5 * reach + 2.5) * Math.cos(angle), z + 0.5 * reach * sin + (0.5 * reach + 2.5) * Math.sin(angle));
                        if (ground < least) {
                            second = least;
                            least = ground;
                        } else second = Math.min(second, ground);
                        if (Math.abs(k) < 2) highest = Math.max(highest, ground);
                    }
                    int pool = (int) Math.floor(Math.min(second, least + 1));
                    int sunk = Math.max(0, Math.min(SUNK, LEAST_DROP + 1 - (lip - pool)));
                    pool -= sunk;
                    int drop = lip - pool;
                    if (drop < LEAST_DROP || drop > MOST_DROP) continue;
                    double worth = 8 + Math.min(drop, 12) - 1.2 * sunk - 0.35 * Math.max(0, here - lip) - 0.5 * Math.max(0, highest - pool - 2) - 0.12 * Math.abs(shift)
                            - 0.3 * Math.abs(turn) + 0.15 * reach;
                    if (worth <= most) continue;
                    most = worth;
                    best = new Site(x, z, way, lip, pool, reach);
                }
            }
        }
        return best;
    }

    // --- other water ---

    /** Whether no other water of the mod, above ground or below it, comes near a place. */
    private static boolean clear(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons, Era era, WatercourseTerrain terrain,
                                 PaleHollow hollow) {
        if (!planner.allows(hollow)) return false;
        int x1 = hollow.x0 + hollow.wide - 1;
        int z1 = hollow.z0 + hollow.deep - 1;
        if (era.taken(Era.Rank.PALE, hollow.x0 - CLEAR, hollow.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR)) return false;
        if (walls.covers(hollow.x0, hollow.z0, x1, z1) || !lagoons.touching(hollow.x0, hollow.z0, x1, z1).isEmpty()) return false;
        List<WatercourseShape> shapes = planner.shapesTouching(hollow.x0 - CLEAR, hollow.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR);
        if (!shapes.isEmpty()) {
            for (int c = 0; c < hollow.level.length; c++) {
                if (!hollow.changed(c)) continue;
                int x = hollow.x0 + c / hollow.deep;
                int z = hollow.z0 + c % hollow.deep;
                // Every third column is near enough to each of them.
                if (!hollow.edge(c) && (Math.floorMod(x, 3) != 0 || Math.floorMod(z, 3) != 0)) continue;
                for (int[] side : NEAR) {
                    if (WatercourseFeature.classify(shapes, terrain, x + side[0], z + side[1]).kind() != WatercourseFeature.Kind.NONE) return false;
                }
            }
        }
        for (int cx = hollow.x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = hollow.z0 >> 4; cz <= z1 >> 4; cz++) {
                UndergroundRiver river = underground.at(cx << 4, cz << 4).orElse(null);
                int[][] tops = river == null ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int c = hollow.index((cx << 4) + (i >> 4), (cz << 4) + (i & 15));
                    if (c >= 0 && hollow.changed(c) && tops[i >> 4][i & 15] > hollow.lowest(c) - 8) return false;
                }
            }
        }
        return true;
    }

    private static final int[][] NEAR = {{0, 0}, {CLEAR, 0}, {-CLEAR, 0}, {0, CLEAR}, {0, -CLEAR}};
    static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
}
