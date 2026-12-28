package wherewaterfalls;

import net.minecraft.server.level.ServerLevel;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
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
    static final double CHANCE = 0.42;
    /** Spacing of the first look at the land, and how close the top is found then. */
    private static final int COARSE = 64;
    private static final int FINE = 16;
    /** How high over the sea a mountain has to rise, and over the land around it on average and at the lowest side. */
    private static final int HIGH = 62;
    private static final int RELIEF = 48;
    private static final int STEEPEST = 72;
    private static final int AROUND = 112;
    /** How far any other water of the mod has to lie from the lava, and what is built from the crater and the pools. */
    private static final int CLEAR = 14;
    private static final int BUILT = 3;

    static final LongAdder SEARCHED = new LongAdder();
    static final LongAdder FOUND = new LongAdder();
    static final LongAdder NANOS = new LongAdder();
    static final LongAdder MADE = new LongAdder();
    static final LongAdder MADE_NANOS = new LongAdder();

    private final WatercourseTerrain.World world;
    private final Others others;
    private final WatercoursePlanner.Lru<Optional<Peak>> peaks = new WatercoursePlanner.Lru<>(512);
    private final WatercoursePlanner.Lru<Optional<Volcano>> squares = new WatercoursePlanner.Lru<>(24);

    /** The top of a mountain that may be a volcano. */
    record Peak(int x, int z, int high) {}

    /** Tells whether a volcano has its place for itself, and takes it off what lies near other water. */
    interface Others {
        boolean clear(WatercourseTerrain terrain, Volcano volcano);
    }

    VolcanoFalls(WatercourseTerrain.World world, Others others) {
        this.world = world;
        this.others = others;
    }

    static VolcanoFalls of(ServerLevel level) {
        return Era.of(level).volcanoes();
    }

    /** Makes the shared ones of an era. */
    static VolcanoFalls shared(ServerLevel level, Era era) {
        return new VolcanoFalls(WatercourseTerrain.World.of(level, era.settings), others(era.rivers(), era.caves(), era.walls(), era.lagoons()));
    }

    /** The same with nothing planned yet, for checking that volcanoes don't depend on what was planned first. */
    static VolcanoFalls detached(ServerLevel level) {
        return new VolcanoFalls(WatercourseTerrain.World.of(level, Era.of(level).settings), others(WatercoursePlanner.detached(level),
                UndergroundPlanner.detached(level, true), WeepingWalls.detached(level), CoralFalls.detached(level)));
    }

    private static Others others(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons) {
        return (terrain, volcano) -> clear(planner, underground, walls, lagoons, terrain, volcano);
    }

    /** The volcanoes that reach into a block area. Each lies wholly inside its square. */
    List<Volcano> touching(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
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
            return volcano.fault == null ? Optional.of(volcano) : Optional.empty();
        }).orElse(null);
    }

    /** Works out the volcano of a mountain, which tells itself why there is none. */
    Volcano make(Peak peak) {
        var terrain = new WatercourseTerrain(world);
        long seed = WatercoursePlanner.mix(world.seed() ^ SALT + 1, peak.x, peak.z);
        var volcano = new Volcano(terrain, peak.x, peak.z, seed);
        if (volcano.fault == null && (built(terrain, volcano) || !others.clear(terrain, volcano))) volcano.give();
        return volcano;
    }

    /** Whether a village or anything else that is built could stand there. */
    private static boolean built(WatercourseTerrain terrain, Volcano volcano) {
        List<double[]> places = new ArrayList<>();
        places.add(new double[]{volcano.x, volcano.z});
        for (Volcano.Stream stream : volcano.streams) {
            places.add(new double[]{stream.poolX, stream.poolZ});
            places.add(new double[]{stream.x[stream.count / 2], stream.z[stream.count / 2]});
        }
        for (double[] place : places) {
            int x = (int) Math.floor(place[0]);
            int z = (int) Math.floor(place[1]);
            if (!Lands.has(terrain, x, z) || terrain.nearVillage(x, z) || terrain.nearBuilding(x, z, BUILT)
                    || WaterfallBiomes.floating(terrain.biome(x, terrain.floor(x, z), z))) return true;
        }
        return false;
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

    /** Whether no other water of the mod, above ground or below it, comes near the lava. Rock further out gives way to it. */
    private static boolean clear(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons,
                                 WatercourseTerrain terrain, Volcano volcano) {
        int x1 = volcano.x0 + volcano.wide - 1;
        int z1 = volcano.z0 + volcano.deep - 1;
        if (!lagoons.touching(volcano.x0, volcano.z0, x1, z1).isEmpty()) return false;
        for (int cx = volcano.x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = volcano.z0 >> 4; cz <= z1 >> 4; cz++) {
                if (!near(volcano, cx, cz)) continue;
                if (walls.covers(cx << 4, cz << 4, (cx << 4) + 15, (cz << 4) + 15)) return false;
                UndergroundRiver river = underground.at(cx << 4, cz << 4).orElse(null);
                int[][] tops = river == null ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int c = volcano.index((cx << 4) + (i >> 4), (cz << 4) + (i & 15));
                    if (c >= 0 && volcano.off[c] < CLEAR && tops[i >> 4][i & 15] > volcano.ground(c) - 9) return false;
                }
            }
        }
        List<WatercourseShape> shapes = planner.shapesTouching(volcano.x0, volcano.z0, x1, z1);
        if (shapes.isEmpty()) return true;
        boolean[] taken = new boolean[volcano.level.length];
        boolean any = false;
        for (int c = 0; c < taken.length; c++) {
            if (!volcano.touched(c)) continue;
            if (WatercourseFeature.classify(shapes, terrain, volcano.x0 + c / volcano.deep, volcano.z0 + c % volcano.deep).kind() == WatercourseFeature.Kind.NONE) continue;
            if (volcano.off[c] < CLEAR || volcano.shaped(c)) return false;
            taken[c] = any = true;
        }
        if (any) volcano.leave(taken);
        return true;
    }

    /** Whether lava lies in or close to a chunk. */
    private static boolean near(Volcano volcano, int cx, int cz) {
        for (int dx = 0; dx < 16; dx += 5) {
            for (int dz = 0; dz < 16; dz += 5) {
                int c = volcano.index((cx << 4) + dx, (cz << 4) + dz);
                if (c >= 0 && volcano.off[c] < CLEAR + 4) return true;
            }
        }
        return false;
    }
}
