package wherewaterfalls;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Finds places on warm coasts where the land ends in an edge, for a brook that drops over it into a lagoon with living
 * coral. What a place becomes is worked out by {@link CoralLagoon}.
 *
 * <p>The world is divided into squares that hold one at most. They rank below every other water of the mod: they are
 * planned after it and only where nothing else is, so no stream changes because of one.
 */
final class CoralFalls {
    private static final long SALT = 0x436F72616C46616CL;
    /** Size of the squares, and how far from their edges a fall stays, so that its lagoon and brook lie inside. */
    static final int SQUARE = 512;
    private static final int EDGE = 88;
    /** The share of squares that are looked at. Most of them lie nowhere near a warm coast. */
    static final double CHANCE = 0.9;
    /** Spacing of the first look at the climate, and of that at the height of the land. */
    private static final int CLIMATE = 48;
    private static final int COARSE = 16;
    /** Places looked at closely in a square, and how far they lie apart. */
    private static final int TRIES = 7;
    private static final int APART = 40;
    /** The least and the most a fall drops, and how much further the land may rise over its lip. */
    static final int LEAST_DROP = 4;
    private static final int MOST_DROP = 25;
    private static final int CUT = 4;
    /** How far behind the shore its lip may lie. */
    private static final int NEAREST = 5;
    private static final int FURTHEST = 34;
    /** Columns kept between a lagoon and any other water of the mod. */
    private static final int CLEAR = 4;
    /** Chunks kept around whatever the game may build there. */
    private static final int BUILT = 3;

    static final LongAdder SEARCHED = new LongAdder();
    static final LongAdder LOOKED = new LongAdder();
    static final LongAdder NANOS = new LongAdder();

    private final WatercourseTerrain.World world;
    private final Others others;
    private final WatercoursePlanner.Lru<Optional<CoralLagoon>> squares = new WatercoursePlanner.Lru<>(512);

    /** Tells whether other water of the mod lies where a lagoon would change the land. */
    interface Others {
        boolean clear(WatercourseTerrain terrain, CoralLagoon lagoon);
    }

    CoralFalls(WatercourseTerrain.World world, Others others) {
        this.world = world;
        this.others = others;
    }

    static CoralFalls of(ServerLevel level) {
        return Era.of(level).lagoons();
    }

    /** Makes the shared ones of an era. */
    static CoralFalls shared(ServerLevel level, Era era) {
        return new CoralFalls(WatercourseTerrain.World.of(level, era), others(era.rivers(), era.caves(), era.walls()));
    }

    /** The same with nothing planned yet, for checking that lagoons don't depend on what was planned first. */
    static CoralFalls detached(ServerLevel level) {
        return new CoralFalls(WatercourseTerrain.World.of(level, Era.of(level)), others(WatercoursePlanner.detached(level),
                UndergroundPlanner.detached(level, true), WeepingWalls.detached(level)));
    }

    private static Others others(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls) {
        return (terrain, lagoon) -> clear(planner, underground, walls, terrain, lagoon);
    }

    /** The lagoons that reach into a block area. Each lies wholly inside its square. */
    List<CoralLagoon> touching(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        if (world.site() != null) return world.site().places(CoralLagoon.class, one -> one.covers(minX, minZ, maxX, maxZ));
        List<CoralLagoon> found = new ArrayList<>(1);
        for (int x = Math.floorDiv(minX, SQUARE); x <= Math.floorDiv(maxX, SQUARE); x++) {
            for (int z = Math.floorDiv(minZ, SQUARE); z <= Math.floorDiv(maxZ, SQUARE); z++) {
                CoralLagoon lagoon = at(x, z);
                if (lagoon != null && lagoon.covers(minX, minZ, maxX, maxZ)) found.add(lagoon);
            }
        }
        return found;
    }

    /** The lagoon of a square, or null. */
    CoralLagoon at(int squareX, int squareZ) {
        return squares.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            var random = new SplittableRandom(WatercoursePlanner.mix(world.seed() ^ SALT, squareX, squareZ));
            // The same draw for every setting, so whatever is left of them stays where it was.
            if (random.nextDouble() >= CHANCE * world.settings().common(Setting.CORAL, Setting.CORAL_COMMON)) return Optional.empty();
            long start = System.nanoTime();
            SEARCHED.increment();
            Optional<CoralLagoon> found = Optional.ofNullable(find(squareX, squareZ));
            NANOS.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** Whether living coral would feel at home in the sea of a biome. */
    static boolean warm(Holder<Biome> biome) {
        return biome.is(Biomes.WARM_OCEAN) || biome.is(Biomes.LUKEWARM_OCEAN) || biome.is(Biomes.DEEP_LUKEWARM_OCEAN);
    }

    // --- reading the land ---

    /** Heights of the land from every fourth block, which is how the game lays its noise out, and even in between. */
    static final class Land {
        private static final int EVERY = 4;
        final WatercourseTerrain terrain;

        Land(WatercourseTerrain terrain) {
            this.terrain = terrain;
        }

        double at(double x, double z) {
            int a = Math.floorDiv((int) Math.floor(x), EVERY) * EVERY;
            int b = Math.floorDiv((int) Math.floor(z), EVERY) * EVERY;
            double s = (x - a) / EVERY;
            double t = (z - b) / EVERY;
            double north = terrain.floor(a, b) * (1 - s) + terrain.floor(a + EVERY, b) * s;
            double south = terrain.floor(a, b + EVERY) * (1 - s) + terrain.floor(a + EVERY, b + EVERY) * s;
            return north * (1 - t) + south * t;
        }

        /** Whether a place lies under the sea, and not under a lake or in a dry hollow. */
        boolean sea(double x, double z) {
            int a = Math.floorDiv((int) Math.floor(x), EVERY) * EVERY;
            int b = Math.floorDiv((int) Math.floor(z), EVERY) * EVERY;
            return terrain.floor(a, b) < terrain.seaLevel() - 1 && terrain.surface(a, b) == terrain.seaLevel() - 1;
        }
    }

    // --- finding an edge ---

    /** A place just off a steep piece of coast. */
    private record Spot(int x, int z, double worth) {}

    /**
     * An edge that water can drop over.
     *
     * @param x     the middle of the lip
     * @param way   the way out to the sea, in radians from +x towards +z
     * @param lip   the surface of the water on it
     * @param shore how far before it the sea begins
     */
    record Site(double x, double z, double way, int lip, int shore) {}

    private CoralLagoon find(int squareX, int squareZ) {
        int size = SQUARE - 2 * EDGE;
        int x0 = squareX * SQUARE + EDGE;
        int z0 = squareZ * SQUARE + EDGE;
        var terrain = new WatercourseTerrain(world);
        int sea = world.seaLevel() - 1;
        boolean warm = false;
        boolean land = false;
        for (int i = 0; i <= size / CLIMATE; i++) {
            for (int j = 0; j <= size / CLIMATE; j++) {
                var biome = terrain.biome(x0 + i * CLIMATE, sea, z0 + j * CLIMATE);
                if (warm(biome)) warm = true;
                else if (!biome.is(BiomeTags.IS_OCEAN)) land = true;
            }
        }
        if (!warm || !land) return null;
        LOOKED.increment();
        var ground = new Land(terrain);
        List<Site> kept = new ArrayList<>();
        for (Spot spot : spots(terrain, x0, z0, size, sea)) {
            Site site = site(ground, spot, sea);
            if (site == null || kept.stream().anyMatch(other -> Math.hypot(other.x - site.x, other.z - site.z) < APART / 2.0)) continue;
            kept.add(site);
            int x = (int) Math.floor(site.x);
            int z = (int) Math.floor(site.z);
            if (x < x0 || z < z0 || x > x0 + size || z > z0 + size) continue;
            if (!Lands.has(terrain, x, z) || terrain.nearVillage(x, z) || WaterfallBiomes.floating(terrain.biome(x, site.lip, z))) continue;
            if (terrain.nearBuilding(x, z, BUILT) || terrain.nearBuilding(x + (int) (30 * Math.cos(site.way)),
                    z + (int) (30 * Math.sin(site.way)), BUILT)) continue;
            var lagoon = new CoralLagoon(ground, site, WatercoursePlanner.mix(world.seed() ^ SALT + 1, x, z));
            if (lagoon.fault != null || !lagoon.within(squareX * SQUARE, squareZ * SQUARE, SQUARE)) continue;
            if (others.clear(terrain, lagoon)) return lagoon;
        }
        return null;
    }

    /** Steep pieces of the coast of a square from widely spaced heights, the best first. */
    private List<Spot> spots(WatercourseTerrain terrain, int x0, int z0, int size, int sea) {
        int around = 2;
        int count = size / COARSE + 1 + 2 * around;
        int[][] high = new int[count][count];
        for (int i = 0; i < count; i++) {
            for (int j = 0; j < count; j++) high[i][j] = terrain.about(x0 + (i - around) * COARSE, z0 + (j - around) * COARSE);
        }
        List<Spot> found = new ArrayList<>();
        for (int i = around; i < count - around; i++) {
            for (int j = around; j < count - around; j++) {
                if (high[i][j] >= sea) continue;
                double best = 0;
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dz == 0 || high[i - dx][j - dz] >= sea || high[i - 2 * dx][j - 2 * dz] >= sea) continue;
                        int near = high[i + dx][j + dz] - sea;
                        int far = high[i + 2 * dx][j + 2 * dz] - sea;
                        if (Math.max(near, far) < LEAST_DROP) continue;
                        // Cliffs first, but not only the highest of them, and no sea that is deep right away.
                        double worth = Math.min(Math.max(near, far), 18) + 0.5 * Math.clamp(near, -4, 12)
                                - 0.3 * Math.max(0, sea - 9 - high[i - dx][j - dz]) - 0.4 * Math.max(0, sea - 9 - high[i][j]);
                        best = Math.max(best, worth);
                    }
                }
                if (best <= 0) continue;
                int x = x0 + (i - around) * COARSE;
                int z = z0 + (j - around) * COARSE;
                if (!warm(terrain.biome(x, sea, z)) && !offWarmSea(terrain, x, z, sea)) continue;
                found.add(new Spot(x, z, best + 9 * ((WatercoursePlanner.mix(world.seed() ^ SALT + 2, x, z) >>> 11) * 0x1.0p-53)));
            }
        }
        found.sort(Comparator.comparingDouble((Spot spot) -> -spot.worth).thenComparingInt(Spot::x).thenComparingInt(Spot::z));
        List<Spot> kept = new ArrayList<>();
        for (Spot spot : found) {
            if (kept.size() == TRIES) break;
            if (kept.stream().noneMatch(other -> Math.hypot(other.x - spot.x, other.z - spot.z) < APART)) kept.add(spot);
        }
        return kept;
    }

    /** Whether the sea before a beach is a warm one. The biome of the beach reaches out into it. */
    private static boolean offWarmSea(WatercourseTerrain terrain, int x, int z, int sea) {
        for (int k = 0; k < 8; k++) {
            if (warm(terrain.biome(x + (int) (32 * Math.cos(k * Math.PI / 4)), sea, z + (int) (32 * Math.sin(k * Math.PI / 4))))) return true;
        }
        return false;
    }

    /** Looks for the edge behind a piece of coast, or null where there is none. */
    private Site site(Land land, Spot spot, int sea) {
        double sumX = 0;
        double sumZ = 0;
        for (int far = 10; far <= 40; far += 10) {
            for (int k = 0; k < 16; k++) {
                double dx = Math.cos(k * Math.PI / 8);
                double dz = Math.sin(k * Math.PI / 8);
                double rise = Math.clamp(land.at(spot.x + far * dx, spot.z + far * dz) - sea, -6, 14);
                sumX += rise * dx;
                sumZ += rise * dz;
            }
        }
        double strong = Math.hypot(sumX, sumZ);
        if (strong < 30) return null;
        double inX = sumX / strong;
        double inZ = sumZ / strong;
        double way = Math.atan2(-inZ, -inX);
        int open = 0;
        for (int far = 30; far <= 54; far += 24) {
            for (int side = -1; side <= 1; side++) {
                double angle = way + 0.5 * side;
                if (land.at(spot.x + far * Math.cos(angle), spot.z + far * Math.sin(angle)) < sea - 0.5) open++;
            }
        }
        if (open < 5) return null;
        int shore = 0;
        while (shore <= 36 && (land.at(spot.x + shore * inX, spot.z + shore * inZ) < sea + 0.5
                || land.at(spot.x + (shore + 4) * inX, spot.z + (shore + 4) * inZ) < sea + 0.5)) shore++;
        if (shore > 36) return null;
        Site best = null;
        double most = 0;
        for (int back = NEAREST; back <= FURTHEST; back++) {
            double low = Double.MAX_VALUE;
            for (int row = 0; row <= 8; row += 4) {
                for (int side = -1; side <= 1; side++) {
                    low = Math.min(low, land.at(spot.x + (shore + back + row) * inX - 4 * side * inZ, spot.z + (shore + back + row) * inZ + 4 * side * inX));
                }
            }
            double here = land.at(spot.x + (shore + back) * inX, spot.z + (shore + back) * inZ);
            int lip = Math.min((int) Math.floor(low), sea + MOST_DROP);
            if (lip - sea < LEAST_DROP || here - lip > CUT) continue;
            double before = land.at(spot.x + (shore + back - 6) * inX, spot.z + (shore + back - 6) * inZ);
            // The less land has to go for the lagoon, the better.
            double worth = 10 + Math.min(lip - sea, 20) - 0.45 * (back - NEAREST) + 0.6 * Math.min(10, here - before);
            if (worth <= most) continue;
            most = worth;
            best = new Site(spot.x + (shore + back) * inX, spot.z + (shore + back) * inZ, way, lip, back);
        }
        return best;
    }

    // --- other water ---

    /** Whether no other water of the mod, above ground or below it, comes near a lagoon. */
    private static boolean clear(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, WatercourseTerrain terrain,
                                 CoralLagoon lagoon) {
        if (!planner.allows(lagoon)) return false;
        int x1 = lagoon.x0 + lagoon.wide - 1;
        int z1 = lagoon.z0 + lagoon.deep - 1;
        if (walls.covers(lagoon.x0, lagoon.z0, x1, z1)) return false;
        List<WatercourseShape> shapes = planner.shapesTouching(lagoon.x0 - CLEAR, lagoon.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR);
        if (!shapes.isEmpty()) {
            for (int c = 0; c < lagoon.level.length; c++) {
                if (!lagoon.changed(c)) continue;
                int x = lagoon.x0 + c / lagoon.deep;
                int z = lagoon.z0 + c % lagoon.deep;
                // Every third column is near enough to each of them.
                if (Math.floorMod(x, 3) != 0 && !lagoon.edge(c) || Math.floorMod(z, 3) != 0 && !lagoon.edge(c)) continue;
                for (int[] side : NEAR) {
                    if (WatercourseFeature.classify(shapes, terrain, x + side[0], z + side[1]).kind() != WatercourseFeature.Kind.NONE) return false;
                }
            }
        }
        for (int cx = lagoon.x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = lagoon.z0 >> 4; cz <= z1 >> 4; cz++) {
                UndergroundRiver river = underground.at(cx << 4, cz << 4).orElse(null);
                int[][] tops = river == null ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int c = lagoon.index((cx << 4) + (i >> 4), (cz << 4) + (i & 15));
                    if (c >= 0 && lagoon.changed(c) && tops[i >> 4][i & 15] > lagoon.lowest(c) - 8) return false;
                }
            }
        }
        return true;
    }

    private static final int[][] NEAR = {{0, 0}, {CLEAR, 0}, {-CLEAR, 0}, {0, CLEAR}, {0, -CLEAR}};
    static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
}
