package wherewaterfalls;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import wherewaterfalls.CoralFalls.Land;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Finds places in swamps and mangrove swamps where the land rises a little out of the standing water, for slow water that
 * spreads out in pools and slips from one down to the next over roots and mud. What a place becomes is worked out by
 * {@link WetlandSteps}.
 *
 * <p>The world is divided into squares that hold one at most. They rank below every other water of the mod: they are
 * planned after it and only where nothing else is, so no stream changes because of one.
 */
final class WetlandFalls {
    private static final long SALT = 0x5765746C616E6473L;
    static final int SQUARE = 256;
    /** The share of squares that are looked at. Only those with swamp that rises somewhere can hold a place. */
    static final double CHANCE = 0.9;
    /** Spacing of the first look at the climate, and of that at the height of the land. */
    private static final int CLIMATE = 48;
    private static final int COARSE = 8;
    /** How far from the edges of its square the foot of a place lies. */
    private static final int EDGE = 24;
    /** Places looked at closely in a square, and how far they lie apart. */
    private static final int TRIES = 7;
    private static final int APART = 28;
    /** How far from the standing water the land is followed up, in steps of the coarse look. */
    private static final int REACH = 6;
    /** The most the land may rise from one step to the next before it is a hillside and no longer a swamp. */
    private static final int STEEP = 4;
    /** Blocks kept between a place and any other water of the mod. */
    private static final int CLEAR = 4;
    /** Chunks kept around whatever the game may build there. */
    private static final int BUILT = 2;

    static final LongAdder SEARCHED = new LongAdder();
    static final LongAdder LOOKED = new LongAdder();
    static final LongAdder NANOS = new LongAdder();

    private final WatercourseTerrain.World world;
    private final Others others;
    private final WatercoursePlanner.Lru<Optional<WetlandSteps>> squares = new WatercoursePlanner.Lru<>(1024);

    /** Tells whether other water of the mod lies where a place would change the land. */
    interface Others {
        boolean clear(WatercourseTerrain terrain, WetlandSteps steps);
    }

    private static final double[] WIDTHS = {1, 0.68};

    /** What kind of swamp a place lies in. */
    enum Kind { SWAMP, MANGROVE }

    WetlandFalls(WatercourseTerrain.World world, Others others) {
        this.world = world;
        this.others = others;
    }

    static WetlandFalls of(ServerLevel level) {
        return Era.of(level).wetlands();
    }

    /** Makes the shared ones of an era. */
    static WetlandFalls shared(ServerLevel level, Era era) {
        return new WetlandFalls(WatercourseTerrain.World.of(level, era), others(era.rivers(), era.caves(), era.walls(), era.lagoons(), era));
    }

    /** The same with nothing planned yet, for checking that places don't depend on what was planned first. */
    static WetlandFalls detached(ServerLevel level) {
        return new WetlandFalls(WatercourseTerrain.World.of(level, Era.of(level)), others(WatercoursePlanner.detached(level),
                UndergroundPlanner.detached(level, true), WeepingWalls.detached(level), CoralFalls.detached(level), Era.of(level)));
    }

    private static Others others(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons, Era era) {
        return (terrain, steps) -> clear(planner, underground, walls, lagoons, era, terrain, steps);
    }

    /** The places that reach into a block area. Each lies wholly inside its square. */
    List<WetlandSteps> touching(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        if (world.site() != null) return world.site().places(WetlandSteps.class, one -> one.covers(minX, minZ, maxX, maxZ));
        List<WetlandSteps> found = new ArrayList<>(1);
        for (int x = Math.floorDiv(minX, SQUARE); x <= Math.floorDiv(maxX, SQUARE); x++) {
            for (int z = Math.floorDiv(minZ, SQUARE); z <= Math.floorDiv(maxZ, SQUARE); z++) {
                WetlandSteps steps = at(x, z);
                if (steps != null && steps.covers(minX, minZ, maxX, maxZ)) found.add(steps);
            }
        }
        return found;
    }

    /** Whether a place reaches into a block area. */
    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return !touching(minX, minZ, maxX, maxZ).isEmpty();
    }

    /** The place of a square, or null. */
    WetlandSteps at(int squareX, int squareZ) {
        return squares.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            var random = new SplittableRandom(WatercoursePlanner.mix(world.seed() ^ SALT, squareX, squareZ));
            // The same draw for every setting, so whatever is left of them stays where it was.
            if (random.nextDouble() >= CHANCE * world.settings().common(Setting.WETLAND, Setting.WETLAND_COMMON)) return Optional.empty();
            long start = System.nanoTime();
            SEARCHED.increment();
            Optional<WetlandSteps> found = Optional.ofNullable(find(squareX, squareZ));
            NANOS.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** The kind of swamp of a biome, or null for any other land. */
    static Kind kind(Holder<Biome> biome) {
        return WaterfallBiomes.swamp(biome) ? Kind.SWAMP : biome.is(Biomes.MANGROVE_SWAMP) ? Kind.MANGROVE : null;
    }

    /**
     * Where the land begins to rise out of the standing water.
     *
     * @param way the way up, in radians from +x towards +z
     */
    record Site(int x, int z, double way, Kind kind, double worth) {}

    private WetlandSteps find(int squareX, int squareZ) {
        int x0 = squareX * SQUARE;
        int z0 = squareZ * SQUARE;
        var terrain = new WatercourseTerrain(world);
        int sea = world.seaLevel() - 1;
        boolean swamp = false;
        for (int x = CLIMATE / 2; x < SQUARE && !swamp; x += CLIMATE) {
            for (int z = CLIMATE / 2; z < SQUARE && !swamp; z += CLIMATE) swamp = kind(terrain.biome(x0 + x, sea, z0 + z)) != null;
        }
        if (!swamp) return null;
        LOOKED.increment();
        var land = new Land(terrain);
        for (Site site : sites(terrain, x0, z0, sea)) {
            if (!Lands.has(terrain, site.x, site.z) || terrain.nearVillage(site.x, site.z) || terrain.nearBuilding(site.x, site.z, BUILT)
                    || terrain.nearBuilding(site.x + (int) (32 * Math.cos(site.way)), site.z + (int) (32 * Math.sin(site.way)), BUILT)) continue;
            // Where a broad one would need raised ground, a narrower one may lie in the land as it is.
            for (double width : WIDTHS) {
                var steps = new WetlandSteps(land, site, WatercoursePlanner.mix(world.seed() ^ SALT + 1, site.x, site.z), width);
                if (steps.fault == null && steps.within(x0, z0, SQUARE)) {
                    if (others.clear(terrain, steps)) return steps;
                    break;
                }
                if ("flat".equals(steps.fault) || "short".equals(steps.fault)) break;
            }
        }
        return null;
    }

    /** The edges of the standing water in a square behind which the land rises, the best first. */
    private List<Site> sites(WatercourseTerrain terrain, int x0, int z0, int sea) {
        int count = SQUARE / COARSE + 1;
        int[][] high = new int[count][count];
        for (int i = 0; i < count; i++) for (int j = 0; j < count; j++) high[i][j] = terrain.floor(x0 + i * COARSE, z0 + j * COARSE);
        List<Site> found = new ArrayList<>();
        int edge = EDGE / COARSE;
        for (int i = edge; i < count - edge; i++) {
            for (int j = edge; j < count - edge; j++) {
                if (high[i][j] > sea || high[i][j] < sea - 4) continue;
                int x = x0 + i * COARSE;
                int z = z0 + j * COARSE;
                Site best = null;
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dz == 0) continue;
                        double worth = worth(high, i, j, dx, dz, sea);
                        if (worth <= 0 || best != null && worth <= best.worth) continue;
                        best = new Site(x, z, Math.atan2(dz, dx), null, worth);
                    }
                }
                if (best == null) continue;
                Kind kind = kind(terrain.biome(x, sea, z));
                Kind above = kind(terrain.biome(x + (int) (20 * Math.cos(best.way)), sea, z + (int) (20 * Math.sin(best.way))));
                if (kind == null || above == null) continue;
                double luck = (WatercoursePlanner.mix(world.seed() ^ SALT + 2, x, z) >>> 11) * 0x1.0p-53;
                found.add(new Site(x, z, best.way, above, best.worth + 3.5 * luck));
            }
        }
        found.sort(Comparator.comparingDouble((Site site) -> -site.worth).thenComparingInt(Site::x).thenComparingInt(Site::z));
        List<Site> kept = new ArrayList<>();
        for (Site site : found) {
            if (kept.size() == TRIES) break;
            if (kept.stream().noneMatch(other -> Math.hypot(other.x - site.x, other.z - site.z) < APART)) kept.add(site);
        }
        return kept;
    }

    /** How well the land rises one way from an edge of the water: far up is good, and so is soon, but no hillside. */
    private static double worth(int[][] high, int i, int j, int dx, int dz, int sea) {
        double along = Math.hypot(dx, dz);
        int last = sea;
        double best = 0;
        for (int k = 1; k * along <= REACH; k++) {
            int a = i + k * dx;
            int b = j + k * dz;
            if (a < 0 || b < 0 || a >= high.length || b >= high.length) break;
            int here = high[a][b];
            if (here < last - 1 || here - last > STEEP) break;
            // The sides count too, so that a narrow ridge isn't taken for broad land.
            int c = Math.min(high[Math.clamp(a - dz, 0, high.length - 1)][Math.clamp(b + dx, 0, high.length - 1)],
                    high[Math.clamp(a + dz, 0, high.length - 1)][Math.clamp(b - dx, 0, high.length - 1)]);
            int rise = Math.min(here, Math.max(c + 1, sea)) - sea;
            if (rise >= 1) best = Math.max(best, 1.3 * Math.min(rise, 6) - 0.35 * k * along + 1.5);
            last = Math.max(last, here);
        }
        return best;
    }

    // --- other water ---

    /** Whether no other water of the mod, above ground or below it, comes near a place. */
    private static boolean clear(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons, Era era,
                                 WatercourseTerrain terrain, WetlandSteps steps) {
        if (!planner.allows(steps)) return false;
        int x0 = steps.minX;
        int z0 = steps.minZ;
        int x1 = steps.maxX;
        int z1 = steps.maxZ;
        if (era.taken(Era.Rank.WETLAND, x0 - CLEAR, z0 - CLEAR, x1 + CLEAR, z1 + CLEAR)) return false;
        if (walls.covers(x0, z0, x1, z1) || !lagoons.touching(x0 - CLEAR, z0 - CLEAR, x1 + CLEAR, z1 + CLEAR).isEmpty()) return false;
        List<WatercourseShape> shapes = planner.shapesTouching(x0 - CLEAR, z0 - CLEAR, x1 + CLEAR, z1 + CLEAR);
        if (!shapes.isEmpty()) {
            for (int x = x0 - CLEAR; x <= x1 + CLEAR; x += 2) {
                for (int z = z0 - CLEAR; z <= z1 + CLEAR; z += 2) {
                    if (steps.near(x, z, CLEAR) && WatercourseFeature.classify(shapes, terrain, x, z).kind() != WatercourseFeature.Kind.NONE) return false;
                }
            }
        }
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
                UndergroundRiver river = underground.at(cx << 4, cz << 4).orElse(null);
                int[][] tops = river == null ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int c = steps.index((cx << 4) + (i >> 4), (cz << 4) + (i & 15));
                    if (c >= 0 && steps.changed(c) && tops[i >> 4][i & 15] > steps.lowest(c) - 8) return false;
                }
            }
        }
        return true;
    }
}
