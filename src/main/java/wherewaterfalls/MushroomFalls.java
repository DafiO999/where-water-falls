package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.server.level.ServerLevel;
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
 * Finds places on mushroom islands for a brook that comes down one of their hills between giant mushrooms. What a place
 * becomes is worked out by {@link MushroomBrook}.
 *
 * <p>The world is divided into squares that hold one at most, whose main fall lies in the square. The brook may run on into the
 * next one, so of two that come close to each other only one stays. They rank below every other water of the mod.
 */
final class MushroomFalls {
    private static final long SALT = 0x4D757368726F6F6DL;
    static final int SQUARE = 512;
    /** How far from its main fall a place may reach, and how far apart two of them lie at least. */
    static final int REACH = 104;
    private static final int APART = 170;
    /** Spacing of the first look at the climate, and of that at the height of the land. */
    private static final int CLIMATE = 48;
    private static final int COARSE = 16;
    /** Hills that are followed down in a square, how far apart they lie, and ways that are worked out as a whole. */
    private static final int HILLS = 16;
    private static final int HILLS_APART = 24;
    private static final int TRIES = 12;
    /** How high over the sea a spring lies at least, and the least that a brook falls altogether and in its main step. */
    private static final int LEAST_HILL = 7;
    private static final int LEAST_HEIGHT = 5;
    private static final int LEAST_DROP = 3;
    /** Room between it and any other water of the mod. */
    private static final int CLEAR = 4;
    private static final int BUILT = 3;

    static final LongAdder SEARCHED = new LongAdder();
    static final LongAdder LOOKED = new LongAdder();
    static final LongAdder NANOS = new LongAdder();

    private final WatercourseTerrain.World world;
    private final Others others;
    private final WatercoursePlanner.Lru<Optional<MushroomBrook>> squares = new WatercoursePlanner.Lru<>(512);

    /** Tells whether other water of the mod lies where a brook would change the land. */
    interface Others {
        boolean clear(WatercourseTerrain terrain, MushroomBrook brook);

        /** The same for the bare way of a brook, before it is worked out. */
        default boolean passes(WatercourseTerrain terrain, MushroomCourse course) {
            return true;
        }
    }

    MushroomFalls(WatercourseTerrain.World world, Others others) {
        this.world = world;
        this.others = others;
    }

    static MushroomFalls of(ServerLevel level) {
        return Era.of(level).mushrooms();
    }

    /** Makes the shared ones of an era. */
    static MushroomFalls shared(ServerLevel level, Era era) {
        return new MushroomFalls(WatercourseTerrain.World.of(level, era), others(era.rivers(), era.caves(), era.walls(), era.lagoons(), era));
    }

    /** The same with nothing planned yet, for checking that places don't depend on what was planned first. */
    static MushroomFalls detached(ServerLevel level) {
        return new MushroomFalls(WatercourseTerrain.World.of(level, Era.of(level)), others(WatercoursePlanner.detached(level),
                UndergroundPlanner.detached(level, true), WeepingWalls.detached(level), CoralFalls.detached(level), Era.of(level)));
    }

    private static Others others(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons, Era era) {
        return new Others() {
            @Override
            public boolean clear(WatercourseTerrain terrain, MushroomBrook brook) {
                return MushroomFalls.clear(planner, underground, walls, lagoons, era, terrain, brook);
            }

            @Override
            public boolean passes(WatercourseTerrain terrain, MushroomCourse course) {
                return MushroomFalls.passes(planner, terrain, course);
            }
        };
    }

    /** The places that reach into a block area. */
    List<MushroomBrook> touching(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        if (world.site() != null) return world.site().places(MushroomBrook.class, one -> one.covers(minX, minZ, maxX, maxZ));
        List<MushroomBrook> found = List.of();
        for (int x = Math.floorDiv(minX - REACH, SQUARE); x <= Math.floorDiv(maxX + REACH, SQUARE); x++) {
            for (int z = Math.floorDiv(minZ - REACH, SQUARE); z <= Math.floorDiv(maxZ + REACH, SQUARE); z++) {
                MushroomBrook brook = at(x, z);
                if (brook == null || !brook.covers(minX, minZ, maxX, maxZ)) continue;
                if (found.isEmpty()) found = new ArrayList<>(2);
                found.add(brook);
            }
        }
        return found;
    }

    /** Whether a place reaches into a block area. */
    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return !touching(minX, minZ, maxX, maxZ).isEmpty();
    }

    /** The place of a square, or null where it has none or has to give way to that of the next. */
    MushroomBrook at(int squareX, int squareZ) {
        MushroomBrook own = alone(squareX, squareZ);
        if (own == null) return null;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                MushroomBrook other = dx == 0 && dz == 0 ? null : alone(squareX + dx, squareZ + dz);
                if (other == null || Long.compareUnsigned(other.seed, own.seed) > 0) continue;
                if (Math.hypot(other.fallX - own.fallX, other.fallZ - own.fallZ) < APART
                        || other.covers(own.x0 - CLEAR, own.z0 - CLEAR, own.x0 + own.wide + CLEAR, own.z0 + own.deep + CLEAR)) return null;
            }
        }
        return own;
    }

    /** The place a square would have if there were no others beside it. */
    private MushroomBrook alone(int squareX, int squareZ) {
        return squares.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            var random = new SplittableRandom(WatercoursePlanner.mix(world.seed() ^ SALT, squareX, squareZ));
            // Every island with room for one has it, unless fewer are wanted.
            if (random.nextDouble() >= world.settings().common(Setting.MUSHROOM, Setting.MUSHROOM_COMMON)) return Optional.empty();
            long start = System.nanoTime();
            SEARCHED.increment();
            Optional<MushroomBrook> found = Optional.ofNullable(find(squareX, squareZ, random));
            NANOS.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    private boolean mushrooms(WatercourseTerrain terrain, double x, double z) {
        return terrain.biome((int) Math.floor(x), world.seaLevel() - 1, (int) Math.floor(z)).is(Biomes.MUSHROOM_FIELDS);
    }

    // --- finding a hill ---

    private record Hill(int x, int z, double worth) {}

    private MushroomBrook find(int squareX, int squareZ, SplittableRandom random) {
        int x0 = squareX * SQUARE;
        int z0 = squareZ * SQUARE;
        var terrain = new WatercourseTerrain(world);
        List<int[]> island = new ArrayList<>();
        for (int i = CLIMATE / 2; i < SQUARE; i += CLIMATE) {
            for (int j = CLIMATE / 2; j < SQUARE; j += CLIMATE) if (mushrooms(terrain, x0 + i, z0 + j)) island.add(new int[]{x0 + i, z0 + j});
        }
        if (island.isEmpty()) return null;
        LOOKED.increment();
        int sea = world.seaLevel() - 1;
        var land = new Land(terrain);
        List<MushroomCourse> courses = new ArrayList<>();
        for (Hill hill : hills(terrain, island, sea)) {
            for (int turn = -1; turn <= 1; turn++) {
                var course = MushroomCourse.down(land, hill.x, hill.z, 0.8 * turn, sea, random.split());
                if (course.worth < 0 || course.drop < LEAST_DROP || course.height() < LEAST_HEIGHT) continue;
                double fx = course.x[course.main];
                double fz = course.z[course.main];
                if (Math.floorDiv((int) Math.floor(fx), SQUARE) != squareX || Math.floorDiv((int) Math.floor(fz), SQUARE) != squareZ) continue;
                if (!mushrooms(terrain, fx, fz) || !mushrooms(terrain, course.x[0], course.z[0])) continue;
                course.worth += 4 * random.nextDouble();
                courses.add(course);
            }
        }
        courses.sort(Comparator.comparingDouble((MushroomCourse course) -> -course.worth).thenComparingDouble(course -> course.x[0]).thenComparingDouble(course -> course.z[0]));
        int tries = 0;
        for (MushroomCourse course : courses) {
            if (tries == TRIES) break;
            // Where a river runs already the next best way is looked at instead.
            if (!others.passes(terrain, course)) continue;
            tries++;
            int x = (int) Math.floor(course.x[course.main]);
            int z = (int) Math.floor(course.z[course.main]);
            if (!Lands.has(terrain, x, z) || terrain.nearVillage(x, z) || terrain.nearBuilding(x, z, BUILT)) continue;
            var brook = new MushroomBrook(land, course, WatercoursePlanner.mix(world.seed() ^ SALT + 1, x, z));
            if (brook.fault == null && brook.within(REACH) && others.clear(terrain, brook)) return brook;
        }
        return null;
    }

    /** High places of an island with low land not far from them, the best first. */
    private List<Hill> hills(WatercourseTerrain terrain, List<int[]> island, int sea) {
        // All of them lie on one lattice, so each height is read once.
        var known = new Long2IntOpenHashMap();
        java.util.function.IntBinaryOperator heights = (x, z) -> known.computeIfAbsent(WatercourseTerrain.key(x, z), key -> terrain.about(x, z) - sea);
        List<Hill> found = new ArrayList<>();
        for (int[] part : island) {
            for (int i = -CLIMATE / 2; i < CLIMATE / 2; i += COARSE) {
                for (int j = -CLIMATE / 2; j < CLIMATE / 2; j += COARSE) {
                    int x = part[0] + i;
                    int z = part[1] + j;
                    int high = heights.applyAsInt(x, z);
                    if (high < LEAST_HILL) continue;
                    int low = high;
                    for (int dx = -3; dx <= 3; dx++) {
                        for (int dz = -3; dz <= 3; dz++) {
                            if (Math.max(Math.abs(dx), Math.abs(dz)) > 1) low = Math.min(low, heights.applyAsInt(x + dx * COARSE, z + dz * COARSE));
                        }
                    }
                    found.add(new Hill(x, z, high - Math.max(0, low) + 0.3 * high));
                }
            }
        }
        found.sort(Comparator.comparingDouble((Hill hill) -> -hill.worth).thenComparingInt(Hill::x).thenComparingInt(Hill::z));
        List<Hill> kept = new ArrayList<>();
        for (Hill hill : found) {
            if (kept.size() == HILLS) break;
            if (kept.stream().noneMatch(other -> Math.hypot(other.x - hill.x, other.z - hill.z) < HILLS_APART)) kept.add(hill);
        }
        return kept;
    }

    // --- other water ---

    /** Whether the way of a brook crosses no river of the mod. */
    private static boolean passes(WatercoursePlanner planner, WatercourseTerrain terrain, MushroomCourse course) {
        double minX = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (int k = 0; k < course.count; k++) {
            minX = Math.min(minX, course.x[k]);
            minZ = Math.min(minZ, course.z[k]);
            maxX = Math.max(maxX, course.x[k]);
            maxZ = Math.max(maxZ, course.z[k]);
        }
        List<WatercourseShape> shapes = planner.shapesTouching((int) minX - 8, (int) minZ - 8, (int) maxX + 8, (int) maxZ + 8);
        if (shapes.isEmpty()) return true;
        for (int k = 0; k < course.count; k += 3) {
            for (int[] side : NEAR) {
                if (WatercourseFeature.classify(shapes, terrain, (int) Math.floor(course.x[k]) + side[0], (int) Math.floor(course.z[k]) + side[1]).kind()
                        != WatercourseFeature.Kind.NONE) return false;
            }
        }
        return true;
    }

    /** Whether no other water of the mod, above ground or below it, comes near a place. */
    private static boolean clear(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons, Era era,
                                 WatercourseTerrain terrain, MushroomBrook brook) {
        if (!planner.allows(brook)) return false;
        int x1 = brook.x0 + brook.wide - 1;
        int z1 = brook.z0 + brook.deep - 1;
        if (era.taken(Era.Rank.MUSHROOM, brook.x0 - CLEAR, brook.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR)) return false;
        if (walls.covers(brook.x0, brook.z0, x1, z1) || !lagoons.touching(brook.x0, brook.z0, x1, z1).isEmpty()) return false;
        List<WatercourseShape> shapes = planner.shapesTouching(brook.x0 - CLEAR, brook.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR);
        if (!shapes.isEmpty()) {
            for (int c = 0; c < brook.level.length; c++) {
                if (!brook.touched(c)) continue;
                int x = brook.x0 + c / brook.deep;
                int z = brook.z0 + c % brook.deep;
                for (int[] side : NEAR) {
                    if (WatercourseFeature.classify(shapes, terrain, x + side[0], z + side[1]).kind() != WatercourseFeature.Kind.NONE) return false;
                }
            }
        }
        for (int cx = brook.x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = brook.z0 >> 4; cz <= z1 >> 4; cz++) {
                UndergroundRiver river = underground.at(cx << 4, cz << 4).orElse(null);
                int[][] tops = river == null ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int c = brook.index((cx << 4) + (i >> 4), (cz << 4) + (i & 15));
                    if (c >= 0 && brook.touched(c) && tops[i >> 4][i & 15] > brook.ground(c) - 11) return false;
                }
            }
        }
        return true;
    }

    private static final int[][] NEAR = {{0, 0}, {CLEAR, 0}, {-CLEAR, 0}, {0, CLEAR}, {0, -CLEAR}};
}
