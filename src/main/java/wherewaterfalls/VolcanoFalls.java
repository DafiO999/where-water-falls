package wherewaterfalls;

import net.minecraft.server.level.ServerLevel;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Finds the few mountains that are volcanoes, with a lake of lava in the top and falls of lava down their slopes. What a
 * mountain becomes is worked out by {@link Volcano}.
 *
 * <p>The world is divided into large squares that hold one at most. Finding the mountain of a square takes little; the rest
 * is only worked out once land near it is made. Volcanoes rank below all water of the mod: where any comes near one, there
 * is none, so no stream changes because of them.
 */
final class VolcanoFalls {
    private static final long SALT = 0x566F6C63616E6F21L;
    /** Size of the squares, and how far from their edges a top has to lie so that all of its volcano lies inside. */
    static final int SQUARE = 2048;
    private static final int EDGE = 256;
    /** The share of squares whose highest land is looked at. */
    static final double CHANCE = 0.35;
    /** Spacing of the first look at the land, and how close the top is found then. */
    private static final int COARSE = 64;
    private static final int FINE = 16;
    /** How high over the sea a mountain has to rise, and over the land around it on average and at the lowest side. */
    private static final int HIGH = 62;
    private static final int RELIEF = 48;
    private static final int STEEPEST = 72;
    private static final int AROUND = 112;
    /** Chunks kept between the lava and whatever the game may build there. */
    private static final int BUILT = 2;

    static final LongAdder SEARCHED = new LongAdder();
    static final LongAdder FOUND = new LongAdder();
    static final LongAdder NANOS = new LongAdder();
    static final LongAdder MADE = new LongAdder();
    /** How often there was a mountain but no volcano, and why. */
    static final Map<String, LongAdder> FAULTS = new ConcurrentHashMap<>();
    static final LongAdder MADE_NANOS = new LongAdder();

    private final WatercourseTerrain.World world;
    private final Others others;
    private final WatercoursePlanner.Lru<Optional<Peak>> peaks = new WatercoursePlanner.Lru<>(512);
    private final WatercoursePlanner.Lru<Optional<Volcano>> squares = new WatercoursePlanner.Lru<>(24);

    /** The top of a mountain that may be a volcano. */
    record Peak(int x, int z, int high) {}

    /** Tells what else has the place of a volcano, or null, and takes its rock off what lies near other water. */
    interface Others {
        String taker(WatercourseTerrain terrain, Volcano volcano);

        /** The same for single columns, before it is known how the lava runs. */
        Volcano.Taken taken(WatercourseTerrain terrain);
    }

    /** How often a mountain is tried anew. */
    private static final int TRIES = 5;

    VolcanoFalls(WatercourseTerrain.World world, Others others) {
        this.world = world;
        this.others = others;
    }

    static VolcanoFalls of(ServerLevel level) {
        return Era.of(level).volcanoes();
    }

    /** Makes the shared ones of an era. */
    static VolcanoFalls shared(ServerLevel level, Era era) {
        return new VolcanoFalls(WatercourseTerrain.World.of(level, era), others(era.rivers(), era.caves(), era.walls(), era.lagoons()));
    }

    /** The same with nothing planned yet, for checking that volcanoes don't depend on what was planned first. */
    static VolcanoFalls detached(ServerLevel level) {
        return new VolcanoFalls(WatercourseTerrain.World.of(level, Era.of(level)), others(WatercoursePlanner.detached(level),
                UndergroundPlanner.detached(level, true), WeepingWalls.detached(level), CoralFalls.detached(level)));
    }

    private static Others others(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons) {
        return new Others() {
            @Override
            public String taker(WatercourseTerrain terrain, Volcano volcano) {
                return VolcanoFalls.taker(planner, underground, walls, lagoons, terrain, volcano);
            }

            @Override
            public Volcano.Taken taken(WatercourseTerrain terrain) {
                return new Tiles(planner, underground, terrain);
            }
        };
    }

    /** The volcanoes that reach into a block area. Each lies wholly inside its square. */
    List<Volcano> touching(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        if (world.site() != null) return world.site().places(Volcano.class, one -> one.covers(minX, minZ, maxX, maxZ));
        List<Volcano> found = new ArrayList<>(1);
        for (int x = Math.floorDiv(minX, SQUARE); x <= Math.floorDiv(maxX, SQUARE); x++) {
            for (int z = Math.floorDiv(minZ, SQUARE); z <= Math.floorDiv(maxZ, SQUARE); z++) {
                Peak peak = peak(x, z);
                if (peak == null || peak.x + Volcano.REACH < minX || peak.x - Volcano.REACH > maxX || peak.z + Volcano.REACH < minZ
                        || peak.z - Volcano.REACH > maxZ) continue;
                Volcano volcano = at(x, z);
                if (volcano != null && volcano.covers(minX, minZ, maxX, maxZ)) found.add(volcano);
            }
        }
        return found;
    }

    /** Whether any reaches into a block area. */
    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return !touching(minX, minZ, maxX, maxZ).isEmpty();
    }

    /** The mountain of a square, or null. */
    Peak peak(int squareX, int squareZ) {
        return peaks.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            var random = new SplittableRandom(WatercoursePlanner.mix(world.seed() ^ SALT, squareX, squareZ));
            // The same draw for every setting, so whatever is left of them stays where it was.
            if (random.nextDouble() >= CHANCE * world.settings().common(Setting.VOLCANO, Setting.VOLCANO_COMMON)) return Optional.empty();
            long start = System.nanoTime();
            SEARCHED.increment();
            Optional<Peak> found = Optional.ofNullable(find(squareX, squareZ, random));
            if (found.isPresent()) FOUND.increment();
            NANOS.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** The volcano of a square, or null. */
    Volcano at(int squareX, int squareZ) {
        Peak peak = peak(squareX, squareZ);
        if (peak == null) return null;
        return squares.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            MADE.increment();
            Volcano volcano = make(peak);
            MADE_NANOS.add(System.nanoTime() - start);
            if (volcano.fault == null) return Optional.of(volcano);
            FAULTS.computeIfAbsent(volcano.fault, key -> new LongAdder()).increment();
            return Optional.empty();
        }).orElse(null);
    }

    /** Works out the volcano of a mountain, which tells itself why there is none. */
    Volcano make(Peak peak) {
        var terrain = new WatercourseTerrain(world);
        Volcano.Taken taken = others.taken(terrain);
        Volcano volcano = null;
        // Another crater and other streams may suit the mountain where the first ones didn't.
        for (int turn = 0; turn < TRIES; turn++) {
            volcano = new Volcano(terrain, peak.x, peak.z, WatercoursePlanner.mix(world.seed() ^ SALT + 1 + turn, peak.x, peak.z), taken);
            if (volcano.fault != null) continue;
            String taker = others.taker(terrain, volcano);
            if (taker == null) break;
            volcano.give(taker);
        }
        return volcano;
    }

    /** Whether a village or anything else could be built close to a place, or it has none of the lands that were chosen. */
    private static boolean built(WatercourseTerrain terrain, int x, int z) {
        return !Lands.has(terrain, x, z) || terrain.nearVillage(x, z) || terrain.nearBuilding(x, z, BUILT)
                || WaterfallBiomes.floating(terrain.biome(x, terrain.floor(x & ~7, z & ~7), z));
    }

    /** Looks for the mountain of a square that stands out most. */
    private Peak find(int squareX, int squareZ, SplittableRandom random) {
        var terrain = new WatercourseTerrain(world);
        int x0 = squareX * SQUARE + EDGE;
        int z0 = squareZ * SQUARE + EDGE;
        int count = (SQUARE - 2 * EDGE) / COARSE + 1;
        int least = world.seaLevel() + HIGH;
        int[][] high = new int[count][count];
        for (int i = 0; i < count; i++) for (int j = 0; j < count; j++) high[i][j] = terrain.about(x0 + i * COARSE, z0 + j * COARSE);
        Peak best = null;
        double most = 0;
        for (int i = 0; i < count; i++) {
            for (int j = 0; j < count; j++) {
                double part = random.nextDouble();
                if (high[i][j] < least - 18 || !top(high, i, j)) continue;
                Peak peak = climb(terrain, x0 + i * COARSE, z0 + j * COARSE, high[i][j]);
                if (peak.high < least || peak.x < x0 || peak.z < z0 || peak.x > x0 + SQUARE - 2 * EDGE || peak.z > z0 + SQUARE - 2 * EDGE) continue;
                double mean = 0;
                double steepest = 0;
                for (int k = 0; k < 16; k++) {
                    int drop = peak.high - terrain.about(peak.x + (int) (AROUND * Math.cos(k * Math.PI / 8)), peak.z + (int) (AROUND * Math.sin(k * Math.PI / 8)));
                    mean += drop / 16.0;
                    steepest = Math.max(steepest, drop);
                }
                if (mean < RELIEF || steepest < STEEPEST) continue;
                double worth = mean + 0.5 * steepest + 20 * part;
                if (worth <= most) continue;
                most = worth;
                best = peak;
            }
        }
        return best;
    }

    private static boolean top(int[][] high, int i, int j) {
        for (int a = Math.max(0, i - 1); a <= Math.min(high.length - 1, i + 1); a++) {
            for (int b = Math.max(0, j - 1); b <= Math.min(high.length - 1, j + 1); b++) if (high[a][b] > high[i][j]) return false;
        }
        return true;
    }

    /** Goes uphill from a place to the top. */
    private static Peak climb(WatercourseTerrain terrain, int x, int z, int high) {
        for (int steps = 0; steps < 8; steps++) {
            int fromX = x;
            int fromZ = z;
            for (int dx = -FINE; dx <= FINE; dx += FINE) {
                for (int dz = -FINE; dz <= FINE; dz += FINE) {
                    int at = terrain.about(fromX + dx, fromZ + dz);
                    if (at <= high) continue;
                    high = at;
                    x = fromX + dx;
                    z = fromZ + dz;
                }
            }
            if (x == fromX && z == fromZ) break;
        }
        return new Peak(x, z, high);
    }

    // --- other water ---

    /** Asks what lies in a column for a tile of the map at a time, so that no more is planned than is looked at. */
    private static final class Tiles implements Volcano.Taken {
        private static final int TILE = 48;
        /** How far under the ground a cave may begin that a stream could cut into. */
        private static final int UNDER = 30;
        private final WatercoursePlanner planner;
        private final UndergroundPlanner underground;
        private final WatercourseTerrain terrain;
        private final Map<Long, List<WatercourseShape>> shapes = new HashMap<>();
        private final Map<Long, Optional<int[][]>> tops = new HashMap<>();
        private final Map<Long, Boolean> known = new HashMap<>();

        Tiles(WatercoursePlanner planner, UndergroundPlanner underground, WatercourseTerrain terrain) {
            this.planner = planner;
            this.underground = underground;
            this.terrain = terrain;
        }

        /** Every second column is near enough to each of them. */
        @Override
        public boolean at(int x, int z) {
            return known.computeIfAbsent(WatercourseTerrain.key(x >> 1, z >> 1), key -> look(x & ~1, z & ~1));
        }

        @Override
        public boolean built(int x, int z) {
            return VolcanoFalls.built(terrain, x, z);
        }

        private boolean look(int x, int z) {
            int a = Math.floorDiv(x, TILE);
            int b = Math.floorDiv(z, TILE);
            long tile = WatercourseTerrain.key(a, b);
            List<WatercourseShape> near = shapes.get(tile);
            if (near == null) shapes.put(tile, near = planner.shapesTouching(a * TILE, b * TILE, a * TILE + TILE - 1, b * TILE + TILE - 1));
            if (!near.isEmpty() && WatercourseFeature.classify(near, terrain, x, z).kind() != WatercourseFeature.Kind.NONE) return true;
            long chunk = WatercourseTerrain.key(x >> 4, z >> 4);
            Optional<int[][]> caves = tops.get(chunk);
            if (caves == null) {
                caves = underground.at(x >> 4 << 4, z >> 4 << 4).map(river -> UndergroundFeature.tops(river, x >> 4 << 4, z >> 4 << 4));
                tops.put(chunk, caves);
            }
            return caves.isPresent() && caves.get()[x & 15][z & 15] > terrain.floor(x & ~7, z & ~7) - UNDER;
        }
    }

    /** What other water of the mod, above ground or below it, comes near the lava, or null. Rock further out gives way to it. */
    private static String taker(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons,
                                WatercourseTerrain terrain, Volcano volcano) {
        int x1 = volcano.x0 + volcano.wide - 1;
        int z1 = volcano.z0 + volcano.deep - 1;
        if (!lagoons.touching(volcano.x0, volcano.z0, x1, z1).isEmpty()) return "a lagoon";
        for (int cx = volcano.x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = volcano.z0 >> 4; cz <= z1 >> 4; cz++) {
                if (!near(volcano, cx, cz)) continue;
                if (walls.covers(cx << 4, cz << 4, (cx << 4) + 15, (cz << 4) + 15)) return "a wall";
                UndergroundRiver river = underground.at(cx << 4, cz << 4).orElse(null);
                int[][] tops = river == null ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int c = volcano.index((cx << 4) + (i >> 4), (cz << 4) + (i & 15));
                    if (c >= 0 && volcano.off[c] < Volcano.CLEAR && tops[i >> 4][i & 15] > volcano.ground(c) - 9) return "a cave";
                }
            }
        }
        List<WatercourseShape> shapes = planner.shapesTouching(volcano.x0, volcano.z0, x1, z1);
        if (shapes.isEmpty()) return null;
        boolean[] taken = new boolean[volcano.level.length];
        boolean any = false;
        for (int c = 0; c < taken.length; c++) {
            if (!volcano.touched(c)) continue;
            if (WatercourseFeature.classify(shapes, terrain, volcano.x0 + c / volcano.deep, volcano.z0 + c % volcano.deep).kind() == WatercourseFeature.Kind.NONE) continue;
            if (volcano.off[c] < Volcano.CLEAR || volcano.shaped(c)) return "a river";
            taken[c] = any = true;
        }
        if (any) volcano.leave(taken);
        return null;
    }

    /** Whether lava lies in or close to a chunk. */
    private static boolean near(Volcano volcano, int cx, int cz) {
        for (int dx = 0; dx < 16; dx += 5) {
            for (int dz = 0; dz < 16; dz += 5) {
                int c = volcano.index((cx << 4) + dx, (cz << 4) + dz);
                if (c >= 0 && volcano.off[c] < Volcano.CLEAR + 4) return true;
            }
        }
        return false;
    }
}
