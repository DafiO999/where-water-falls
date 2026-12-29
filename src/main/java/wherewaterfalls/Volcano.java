package wherewaterfalls;

import net.minecraft.core.BlockPos;
import wherewaterfalls.CoralFalls.Land;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * One volcano, worked out from a mountain that is there for every column it touches: a crater sunk into the top with a lake
 * of lava, and streams that leave it where the rim is low and run down the slopes in falls and short reaches to pools.
 *
 * <p>All of its lava stands still in steps of two blocks or more, each held by the ground around it, and falls from one step
 * to the next. So the game finds every block of it in the state it would come to by itself.
 */
final class Volcano {
    /** What a column has no lava, and no limit for its ground, by. */
    static final int NONE = Integer.MIN_VALUE;
    /** The furthest any of it lies from the mountain's top. */
    static final int REACH = 240;
    /** How far the ground around a crater and around a stream is its rock at most. */
    private static final int CRATER_AROUND = 56;
    private static final int STREAM_AROUND = 40;
    /** How far around lava nothing grows, and how far the ground is shaped. */
    static final int BARE = 13;
    private static final int SHAPED = 20;
    /** How far any other water has to lie from the lava. */
    static final int CLEAR = 14;
    private static final int HELD = 8;
    /** How far from the top the crater may lie, and how far from the crater a stream may get. */
    private static final int NEAR_TOP = 40;
    private static final int LONGEST = 170;
    private static final int FURTHEST = 150;
    /** The deepest cut through the rim for a stream, the least it goes down in all, and the highest single fall. */
    private static final int NOTCH = 15;
    private static final int LEAST_DROP = 22;
    private static final int MAIN_DROP = 30;
    private static final int HIGHEST_FALL = 24;
    /** How much ground may be heaped up beside a stream, in blocks, so that no dam stands out from the slope. */
    private static final int HEAP = 170;

    private static final long EDGE_SALT = 1;
    private static final long WALL_SALT = 3;
    private static final long CRUST_SALT = 5;
    private static final long WIDTH_SALT = 6;
    private static final long LIP_SALT = 7;
    private static final long POOL_SALT = 8;
    private static final long SPREAD_SALT = 10;
    private static final long PATCH_SALT = 12;
    private static final long SNAG_SALT = 14;
    private static final long SHORE_SALT = 15;

    /** A fall of lava, the lake of the crater, or a place where the lava met water. */
    enum Vent { CRATER, FALL, STEAM }

    /** Where something smokes: its place, how wide it is and how high. */
    record Smoke(Vent vent, BlockPos pos, int wide, int high) {}

    /** A burnt tree. */
    record Snag(int x, int z, int tall, long roll) {}

    final long seed;
    /** The middle of the crater, and the surface of the lava in it. */
    final double x;
    final double z;
    final int lake;
    final int x0;
    final int z0;
    final int wide;
    final int deep;
    final int sea;
    /** The land before it was made. */
    final int[] natural;
    /** The surface of the lava in a column, or {@link #NONE}, and the solid block under it. */
    final int[] level;
    final int[] bed;
    /** The highest lava that falls into a column from beside it, or {@link #NONE}. */
    final int[] spill;
    /** How high the ground of any other column has to stand at least and may stand at most. */
    final int[] low;
    final int[] high;
    /** How far a column lies from the lava, and how much of a volcano its ground is, from 0 to 1. */
    final float[] off;
    final float[] heat;
    /** Whether its ground wears the rock of the volcano. */
    final boolean[] dark;
    /** The surface of natural water in a column, or {@link #NONE}, and whether lava cooled in it. */
    final int[] water;
    final boolean[] cooled;
    final List<Stream> streams = new ArrayList<>();
    final List<Smoke> smokes = new ArrayList<>();
    final List<Snag> snags = new ArrayList<>();
    final VolcanoRock rock;
    /** Why there can't be one here, or null. */
    String fault;

    private final double radius;
    private final double aspect;
    private final double cos;
    private final double sin;

    /** Tells whether something else, water above all, has a column or lies close under it. */
    interface Taken {
        boolean at(int x, int z);

        /** Whether something could be built close by. */
        boolean built(int x, int z);
    }

    private final Taken taken;

    /** Whether anything else lies within a distance of a place. */
    private boolean taken(double px, double pz, double reach) {
        if (taken.at((int) Math.floor(px), (int) Math.floor(pz))) return true;
        for (double out = reach; out > 3; out -= 7) {
            int around = (int) Math.max(8, out);
            for (int k = 0; k < around; k++) {
                double angle = 2 * Math.PI * k / around;
                if (taken.at((int) Math.floor(px + out * Math.cos(angle)), (int) Math.floor(pz + out * Math.sin(angle)))) return true;
            }
        }
        return false;
    }

    /** Heights between the columns every search shares, for looking over wide land. */
    private record Rough(WatercourseTerrain terrain) {
        private static final int STEP = 8;

        double at(double x, double z) {
            int a = Math.floorDiv((int) Math.floor(x), STEP) * STEP;
            int b = Math.floorDiv((int) Math.floor(z), STEP) * STEP;
            double s = (x - a) / STEP;
            double t = (z - b) / STEP;
            double north = terrain.floor(a, b) * (1 - s) + terrain.floor(a + STEP, b) * s;
            double south = terrain.floor(a, b + STEP) * (1 - s) + terrain.floor(a + STEP, b + STEP) * s;
            return north * (1 - t) + south * t;
        }

        boolean wet(double x, double z) {
            return terrain.water(Math.floorDiv((int) Math.floor(x) + STEP / 2, STEP) * STEP, Math.floorDiv((int) Math.floor(z) + STEP / 2, STEP) * STEP);
        }
    }

    /** The way of the lava down a slope, one point for each block. */
    static final class Stream {
        final double[] x = new double[LONGEST];
        final double[] z = new double[LONGEST];
        final int[] level = new int[LONGEST];
        final double[] half = new double[LONGEST];
        int count;
        double way;
        /** Whether it ends at natural water. */
        boolean meets;
        double poolX;
        double poolZ;
        double pool;
        int end;
        double worth;
        int falls;
        int highest;
    }

    Volcano(WatercourseTerrain terrain, int topX, int topZ, long seed, Taken taken) {
        this.seed = seed;
        this.taken = taken;
        sea = terrain.seaLevel() - 1;
        var random = new SplittableRandom(seed);
        var rough = new Rough(terrain);
        double size = 8 + 11 * (0.6 * random.nextDouble() + 0.4 * random.nextDouble());
        aspect = 1 + 0.55 * random.nextDouble() * random.nextDouble();
        double sink = 2.5 + 4 * random.nextDouble();
        rock = new VolcanoRock(random.split());
        double[] best = null;
        for (double share = 1; best == null && size * share >= 7; share -= 0.18) best = crater(rough, topX, topZ, size * share);
        x = best == null ? topX : best[0];
        z = best == null ? topZ : best[1];
        radius = best == null ? 0 : best[2];
        cos = best == null ? 1 : Math.cos(best[3]);
        sin = best == null ? 0 : Math.sin(best[3]);
        lake = best == null ? 0 : (int) Math.floor(best[4] - sink);
        String broken = best == null ? "no crater" : null;
        if (broken == null) broken = streams(rough, new Land(terrain), random.split());
        double minX = x - 1.4 * radius * aspect - CRATER_AROUND;
        double maxX = x + 1.4 * radius * aspect + CRATER_AROUND;
        double minZ = z - 1.4 * radius * aspect - CRATER_AROUND;
        double maxZ = z + 1.4 * radius * aspect + CRATER_AROUND;
        for (Stream stream : streams) {
            for (int k = 0; k <= stream.count; k++) {
                double at = k == stream.count ? stream.poolX : stream.x[k];
                double to = k == stream.count ? stream.poolZ : stream.z[k];
                double more = STREAM_AROUND + (k == stream.count ? 1.4 * stream.pool : 4);
                minX = Math.min(minX, at - more);
                maxX = Math.max(maxX, at + more);
                minZ = Math.min(minZ, to - more);
                maxZ = Math.max(maxZ, to + more);
            }
        }
        x0 = (int) Math.floor(minX);
        z0 = (int) Math.floor(minZ);
        wide = broken == null ? (int) Math.ceil(maxX) + 1 - x0 : 0;
        deep = broken == null ? (int) Math.ceil(maxZ) + 1 - z0 : 1;
        int columns = wide * deep;
        natural = new int[columns];
        level = new int[columns];
        bed = new int[columns];
        spill = new int[columns];
        low = new int[columns];
        high = new int[columns];
        off = new float[columns];
        heat = new float[columns];
        dark = new boolean[columns];
        water = new int[columns];
        cooled = new boolean[columns];
        if (broken == null && !within(topX, topZ)) broken = "too far";
        if (broken == null) broken = make(new Land(terrain), random);
        fault = broken;
    }

    private boolean within(int topX, int topZ) {
        return x0 >= topX - REACH && z0 >= topZ - REACH && x0 + wide <= topX + REACH && z0 + deep <= topZ + REACH;
    }

    // --- the crater ---

    /** The best place for a crater of a size near a top: its middle, radius, turn and the lowest of its rim. Null where none fits. */
    private double[] crater(Rough land, int topX, int topZ, double radius) {
        List<double[]> found = new ArrayList<>();
        int turns = aspect < 1.1 ? 1 : 4;
        for (int dx = -NEAR_TOP; dx <= NEAR_TOP; dx += 8) {
            for (int dz = -NEAR_TOP; dz <= NEAR_TOP; dz += 8) {
                for (int t = 0; t < turns; t++) {
                    double turn = t * Math.PI / turns;
                    double low = Double.MAX_VALUE;
                    double mean = 0;
                    double inside = 0;
                    for (int k = 0; k < 16; k++) {
                        double u = (radius * aspect + 3) * Math.cos(k * Math.PI / 8);
                        double v = (radius + 3) * Math.sin(k * Math.PI / 8);
                        double px = topX + dx + Math.cos(turn) * u - Math.sin(turn) * v;
                        double pz = topZ + dz + Math.sin(turn) * u + Math.cos(turn) * v;
                        double rim = land.at(px, pz);
                        low = Math.min(low, rim);
                        mean += rim / 16;
                        inside += land.at((px + topX + dx) / 2, (pz + topZ + dz) / 2) / 16;
                    }
                    double cut = Math.max(0, inside - low);
                    if (mean - low > 13 || cut > 17) continue;
                    double worth = low - 0.8 * (mean - low) - 0.7 * cut;
                    found.add(new double[]{topX + dx, topZ + dz, radius, turn, low, worth});
                }
            }
        }
        // The first that nothing else is close to, but none far from the best.
        found.sort((a, b) -> Double.compare(b[5], a[5]));
        for (double[] place : found) {
            if (place[5] < found.getFirst()[5] - 25) break;
            if (!taken(place[0], place[1], radius * aspect + CLEAR) && !taken.built((int) place[0], (int) place[1])) return place;
        }
        return null;
    }

    /** How far out a place lies in the crater's lake, whose edge is at 1. */
    private double lake(double px, double pz) {
        double dx = px - x;
        double dz = pz - z;
        double m = Math.hypot((cos * dx + sin * dz) / (radius * aspect), (cos * dz - sin * dx) / radius);
        return m * (1 + 0.2 * WatercourseBanks.noise(seed + EDGE_SALT, px / 11, pz / 11) + 0.1 * WatercourseBanks.noise(seed + EDGE_SALT + 1, px / 4.5, pz / 4.5));
    }

    // --- the streams ---

    /** Looks for ways down in all directions and takes the best of them, as many as the land and the draw allow. */
    private String streams(Rough rough, Land land, SplittableRandom random) {
        double roll = random.nextDouble();
        int wanted = roll < 0.3 ? 1 : roll < 0.68 ? 2 : roll < 0.92 ? 3 : 4;
        double start = random.nextDouble();
        List<Stream> ways = new ArrayList<>();
        for (int k = 0; k < 20; k++) {
            Stream stream = trace(rough, (k + start) * Math.PI / 10, random.split());
            if (stream != null) ways.add(stream);
        }
        ways.sort((a, b) -> a.worth != b.worth ? Double.compare(b.worth, a.worth) : Double.compare(a.way, b.way));
        for (Stream way : ways) {
            if (streams.size() == wanted) break;
            boolean apart = true;
            for (Stream other : streams) apart &= apart(way, other);
            for (int k = 10; k < way.count + 6 && apart; k += 6) apart = !taken(way.x[Math.min(k, way.count - 1)], way.z[Math.min(k, way.count - 1)], CLEAR + 4);
            var steps = random.split();
            if (apart && settle(way, land, steps) && !taken.built((int) way.poolX, (int) way.poolZ)
                    && !taken.built((int) way.x[way.count / 2], (int) way.z[way.count / 2]) && !taken(way.poolX, way.poolZ, way.pool + CLEAR)) streams.add(way);
        }
        if (streams.isEmpty()) return ways.isEmpty() ? "no way down" : "no free way down";
        return lake - streams.getFirst().end < MAIN_DROP ? "low" : null;
    }

    private static boolean apart(Stream a, Stream b) {
        if (Math.abs(Math.IEEEremainder(a.way - b.way, 2 * Math.PI)) < 0.8) return false;
        for (int i = 14; i < a.count; i += 3) {
            for (int j = 14; j < b.count; j += 3) if (Math.hypot(a.x[i] - b.x[j], a.z[i] - b.z[j]) < 26) return false;
        }
        return true;
    }

    /** Follows the slope down from the edge of the lake. Null where there is no good way. */
    private Stream trace(Rough land, double way, SplittableRandom random) {
        double out = 0;
        while (lake(x + out * Math.cos(way), z + out * Math.sin(way)) < 1 && out < 60) out += 0.5;
        var stream = new Stream();
        stream.way = way;
        double px = x + (out - 2) * Math.cos(way);
        double pz = z + (out - 2) * Math.sin(way);
        double heading = way;
        long bend = random.nextLong();
        double lowest = Double.MAX_VALUE;
        int at = 0;
        double notch = 0;
        for (int k = 0; k < LONGEST; k++) {
            double ground = land.at(px, pz);
            if (k < 24) notch = Math.max(notch, ground - lake);
            if (notch > NOTCH) return null;
            if (ground < lowest - 0.4) {
                lowest = ground;
                at = k;
            }
            // Over a hump or on level land it comes to rest.
            if (k > 20 && (ground > lowest + 3 || k - at > 13)) break;
            if (Math.hypot(px - x, pz - z) > FURTHEST) break;
            stream.x[k] = px;
            stream.z[k] = pz;
            stream.count = k + 1;
            if (k > 10) {
                boolean wet = false;
                for (int side = -1; side <= 1; side++) wet |= land.wet(px + 12 * Math.cos(heading + 0.5 * side), pz + 12 * Math.sin(heading + 0.5 * side));
                if (wet) {
                    stream.meets = true;
                    break;
                }
            }
            double lean = 3 * WatercourseBanks.noise(bend, k / 11.0, 0.5);
            double least = Double.MAX_VALUE;
            double turn = 0;
            double outward = Math.atan2(pz - z, px - x);
            for (int t = -3; t <= 3; t++) {
                double angle = heading + 0.13 * t;
                double ahead = 0.4 * land.at(px + 4 * Math.cos(angle), pz + 4 * Math.sin(angle)) + 0.6 * land.at(px + 10 * Math.cos(angle), pz + 10 * Math.sin(angle));
                double away = Math.IEEEremainder(angle - outward, 2 * Math.PI);
                if (taken.at((int) Math.floor(px + 16 * Math.cos(angle)), (int) Math.floor(pz + 16 * Math.sin(angle)))) ahead += 25;
                double cost = (k < 12 ? 0.3 : 1) * ahead + 0.35 * Math.abs(t - lean) + 0.9 * away * away;
                if (cost >= least) continue;
                least = cost;
                turn = 0.13 * t;
            }
            heading += turn;
            px += Math.cos(heading);
            pz += Math.sin(heading);
        }
        if (!stream.meets) stream.count = Math.min(stream.count, at + 3);
        double drop = lake - lowest;
        if (stream.count < 24 || drop < LEAST_DROP) return null;
        stream.worth = drop + 0.12 * stream.count - 1.3 * Math.max(0, notch - 4) + (stream.meets ? 14 : 0) + 16 * random.nextDouble();
        return stream;
    }

    /** Lays the steps of a stream: reaches that the ground holds, with falls between them, and the pool at its end. */
    private boolean settle(Stream stream, Land land, SplittableRandom random) {
        double narrow = 1.1 + 0.9 * random.nextDouble();
        long widths = random.nextLong();
        int count = stream.count;
        double[] ground = new double[count];
        for (int k = 0; k < count; k++) {
            stream.half[k] = narrow + 0.55 * WatercourseBanks.noise(widths, k / 7.0, 0.5);
            int next = Math.min(count - 1, k + 1);
            int last = Math.max(0, k - 1);
            double heading = Math.atan2(stream.z[next] - stream.z[last], stream.x[next] - stream.x[last]);
            ground[k] = Double.MAX_VALUE;
            for (int side = -1; side <= 1; side++) {
                double aside = side * (stream.half[k] + 2.5);
                ground[k] = Math.min(ground[k], land.at(stream.x[k] - aside * Math.sin(heading), stream.z[k] + aside * Math.cos(heading)));
            }
        }
        int at = lake;
        int since = 0;
        for (int k = 0; k < count; k++) {
            boolean falls = k > 4 && k < count - 1 && ground[k] < at - 0.3;
            if (falls) {
                // The next reach begins where the ground further down holds it, so its fall stands in a notch of the slope.
                int reach = 5 + (int) (10 * Math.pow(random.nextDouble(), 1.3));
                int to = at;
                for (int j = k; j < Math.min(count, k + reach); j++) {
                    int held = (int) Math.floor(ground[j]);
                    if (at - held > HIGHEST_FALL && j > k + 2) break;
                    to = Math.min(to, held);
                }
                to = Math.min(to, at - 2);
                if (at - to > HIGHEST_FALL + 8) return false;
                // Small steps right after one another look like stairs.
                if (at - to == 2 && since < 4 && k + 4 < count) to--;
                stream.falls++;
                stream.highest = Math.max(stream.highest, at - to);
                for (int j = k; j < Math.min(count, k + 3); j++) stream.half[j] += Math.min(1.3, 0.12 * (at - to));
                at = to;
                since = 0;
            }
            since++;
            if (ground[k] - at > NOTCH + HIGHEST_FALL) return false;
            stream.level[k] = at;
        }
        double heading = Math.atan2(stream.z[count - 1] - stream.z[count - 4], stream.x[count - 1] - stream.x[count - 4]);
        double pool = 4.5 + 7 * random.nextDouble();
        if (stream.meets) pool = Math.min(pool, 5.5);
        for (; ; pool -= 1.2) {
            if (pool < 3) return false;
            stream.poolX = stream.x[count - 1] + 0.75 * pool * Math.cos(heading);
            stream.poolZ = stream.z[count - 1] + 0.75 * pool * Math.sin(heading);
            double least = Double.MAX_VALUE;
            for (int k = 0; k < 24; k++) {
                double far = (k % 3 + 1) / 3.0 * (1.15 * pool + 1.5);
                least = Math.min(least, land.at(stream.poolX + far * Math.cos(k * Math.PI / 12), stream.poolZ + far * Math.sin(k * Math.PI / 12)));
            }
            int to = (int) Math.floor(least);
            if (stream.meets) to = Math.max(to, sea + 1);
            if (at - to == 1) to = at - 2;
            to = Math.min(to, at);
            if (at - to > 14) continue;
            stream.pool = pool;
            stream.end = to;
            double dam = 0;
            for (int k = 0; k < 24; k++) {
                double far = pool + (k % 2 == 0 ? 3.5 : 6.5);
                dam += 0.25 * pool * Math.max(0, to - dip(far - pool - 1.5) - 1 - land.at(stream.poolX + far * Math.cos(k * Math.PI / 12), stream.poolZ + far * Math.sin(k * Math.PI / 12)));
            }
            for (int k = 6; k < count - 3; k += 2) {
                double angle = Math.atan2(stream.z[k + 2] - stream.z[k - 2], stream.x[k + 2] - stream.x[k - 2]);
                for (int side = -1; side <= 1; side += 2) {
                    for (double out = 3.5; out < 8; out += 3) {
                        double aside = side * (stream.half[k] + out);
                        dam += 6 * Math.max(0, stream.level[k] - dip(out - 1.5) - 1 - land.at(stream.x[k] - aside * Math.sin(angle), stream.z[k] + aside * Math.cos(angle)));
                    }
                }
            }
            return dam < HEAP;
        }
    }

    /** How far ground that holds lava falls away at a distance from it. */
    private static double dip(double past) {
        return 0.85 * past + 0.17 * past * past;
    }

    // --- columns ---

    int index(int x, int z) {
        int a = x - x0;
        int b = z - z0;
        return a < 0 || b < 0 || a >= wide || b >= deep ? -1 : a * deep + b;
    }

    int beside(int c, int[] side) {
        return index(x0 + c / deep + side[0], z0 + c % deep + side[1]);
    }

    boolean wet(int c) {
        return level[c] != NONE;
    }

    /** The ground it leaves a column with, or its bed. */
    int ground(int c) {
        return wet(c) ? bed[c] : Math.max(low[c], Math.min(natural[c], high[c]));
    }

    /** Whether the land of a column is cut or built up. */
    boolean shaped(int c) {
        return wet(c) || low[c] > natural[c] || high[c] < natural[c];
    }

    /** Whether it makes anything of a column, or has to hold lava beside it. */
    boolean touched(int c) {
        return shaped(c) || dark[c] || off[c] < 1.5F;
    }

    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return x0 <= maxX && minX < x0 + wide && z0 <= maxZ && minZ < z0 + deep;
    }

    private double noise(long salt, int c, double scale) {
        return WatercourseBanks.noise(seed + salt, (x0 + c / deep) / scale, (z0 + c % deep) / scale);
    }

    private String make(Land land, SplittableRandom random) {
        Arrays.fill(level, NONE);
        Arrays.fill(spill, NONE);
        Arrays.fill(low, NONE);
        Arrays.fill(high, Integer.MAX_VALUE);
        Arrays.fill(water, NONE);
        for (int c = 0; c < natural.length; c++) {
            int px = x0 + c / deep;
            int pz = z0 + c % deep;
            natural[c] = (int) Math.round(land.at(px, pz));
            int a = Math.floorDiv(px + 2, 4) * 4;
            int b = Math.floorDiv(pz + 2, 4) * 4;
            if (land.terrain.water(a, b)) water[c] = land.terrain.surface(a, b);
        }
        fill();
        String broken = null;
        for (int c = 0; c < level.length && broken == null; c++) if (wet(c) && water[c] != NONE) broken = "in water";
        if (broken != null) return broken;
        distances();
        floor();
        ground();
        broken = wrong();
        if (broken != null) return broken;
        spread();
        smokes(random.split());
        snags();
        return null;
    }

    /** Lays the lake, the streams and their pools. */
    private void fill() {
        for (int c = 0; c < level.length; c++) {
            double px = x0 + c / deep + 0.5;
            double pz = z0 + c % deep + 0.5;
            if (Math.abs(px - x) > 50 || Math.abs(pz - z) > 50) continue;
            double m = lake(px, pz);
            // The crust that floats on it here and there.
            if (m < 1 && !(m < 0.78 && noise(CRUST_SALT, c, 5) > 0.5 && noise(CRUST_SALT + 1, c, 2.6) > -0.3)) level[c] = lake;
        }
        for (Stream stream : streams) {
            double[] nearest = new double[level.length];
            boolean[] own = new boolean[level.length];
            for (int k = 0; k < stream.count; k++) {
                int reach = (int) Math.ceil(stream.half[k]) + 2;
                int bx = (int) Math.floor(stream.x[k]);
                int bz = (int) Math.floor(stream.z[k]);
                for (int px = bx - reach; px <= bx + reach; px++) {
                    for (int pz = bz - reach; pz <= bz + reach; pz++) {
                        int c = index(px, pz);
                        if (c < 0) continue;
                        double away = Math.hypot(px + 0.5 - stream.x[k], pz + 0.5 - stream.z[k]);
                        if (away >= stream.half[k] + 0.45 * noise(WIDTH_SALT, c, 2.8) || own[c] && away >= nearest[c]) continue;
                        if (!own[c] && level[c] != NONE) continue;
                        own[c] = true;
                        nearest[c] = away;
                        // The edges of falls are uneven.
                        int at = (int) Math.clamp(Math.round(k + 1.6 * noise(LIP_SALT, c, 2.6)), 0, stream.count - 1);
                        level[c] = stream.level[at];
                    }
                }
            }
            int reach = (int) Math.ceil(stream.pool * 1.4);
            for (int px = (int) stream.poolX - reach; px <= stream.poolX + reach; px++) {
                for (int pz = (int) stream.poolZ - reach; pz <= stream.poolZ + reach; pz++) {
                    int c = index(px, pz);
                    if (c < 0 || level[c] != NONE || water[c] != NONE) continue;
                    double m = Math.hypot(px + 0.5 - stream.poolX, pz + 0.5 - stream.poolZ) / stream.pool;
                    m *= 1 + 0.28 * noise(POOL_SALT, c, 7) + 0.12 * noise(POOL_SALT + 1, c, 3);
                    // It keeps off high land, and off low land it would have to be dammed on.
                    m += 0.04 * Math.max(0, natural[c] - stream.end - 5) + 0.2 * Math.max(0, stream.end - natural[c]);
                    if (m < 1) level[c] = stream.end;
                }
            }
        }
        // No blocks of rock that stand alone in a stream, and no lava that touches the rest by a corner only.
        for (int c = 0; c < level.length; c++) {
            if (level[c] != NONE) continue;
            int around = 0;
            int least = Integer.MAX_VALUE;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (n < 0 || !wet(n)) continue;
                around++;
                least = Math.min(least, level[n]);
            }
            if (around == 4 && least < lake) level[c] = least;
        }
    }

    /** How far each column lies from the lava, passed on from one to the next. */
    private void distances() {
        measure(off, c -> wet(c));
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (n >= 0 && wet(n) && level[n] > level[c]) spill[c] = Math.max(spill[c], level[n]);
            }
        }
    }

    private interface Which {
        boolean is(int column);
    }

    /** Finds how far each column lies from the nearest of some, close to exactly. */
    private void measure(float[] away, Which which) {
        int[] from = new int[away.length];
        for (int c = 0; c < away.length; c++) {
            from[c] = which.is(c) ? c : -1;
            away[c] = from[c] < 0 ? 1000 : 0;
        }
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < wide; i++) {
                for (int j = 0; j < deep; j++) {
                    int a = pass == 0 ? i : wide - 1 - i;
                    int b = pass == 0 ? j : deep - 1 - j;
                    for (int di = -1; di <= 0; di++) for (int dj = -1; dj <= 1; dj++) if (di < 0 || dj < 0) pass(away, from, a, b, pass == 0 ? di : -di, pass == 0 ? dj : -dj);
                }
                for (int j = deep - 1; j >= 0; j--) pass(away, from, pass == 0 ? i : wide - 1 - i, pass == 0 ? j : deep - 1 - j, 0, pass == 0 ? 1 : -1);
            }
        }
    }

    private void pass(float[] away, int[] from, int a, int b, int da, int db) {
        if (a + da < 0 || b + db < 0 || a + da >= wide || b + db >= deep) return;
        int source = from[(a + da) * deep + b + db];
        if (source < 0) return;
        float distance = (float) Math.hypot(a - source / deep, b - source % deep);
        int c = a * deep + b;
        if (distance >= away[c]) return;
        away[c] = distance;
        from[c] = source;
    }

    /** Works out how deep the lava stands. */
    private void floor() {
        float[] in = new float[level.length];
        measure(in, c -> !wet(c));
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            boolean lip = false;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                lip |= n >= 0 && wet(n) && level[n] < level[c];
            }
            bed[c] = level[c] - (lip || in[c] < 1.5 ? 1 : in[c] < 3 ? 2 : in[c] < 5 ? 3 : 4);
        }
    }

    /** Shapes the ground around the lava: held beside it, gentle along the streams and in steep ledges around the crater. */
    private void ground() {
        float[] uneven = new float[level.length];
        float[] steep = new float[level.length];
        float[] ledges = new float[level.length];
        for (int c = 0; c < level.length; c++) {
            if (off[c] > SHAPED) continue;
            uneven[c] = (float) noise(WALL_SALT, c, 7);
            steep[c] = (float) noise(WALL_SALT + 1, c, 21);
            ledges[c] = (float) noise(WALL_SALT + 2, c, 10);
        }
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            boolean shore = false;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                shore |= n < 0 || !wet(n) || level[n] != level[c];
            }
            if (!shore) continue;
            int at = level[c];
            boolean crater = at == lake;
            int a = c / deep;
            int b = c % deep;
            for (int i = Math.max(0, a - SHAPED); i <= Math.min(wide - 1, a + SHAPED); i++) {
                for (int j = Math.max(0, b - SHAPED); j <= Math.min(deep - 1, b + SHAPED); j++) {
                    int n = i * deep + j;
                    double away = Math.sqrt((i - a) * (i - a) + (j - b) * (j - b));
                    if (away > SHAPED || wet(n)) continue;
                    double past = Math.max(0, away - 1.5);
                    if (away <= HELD) {
                        double falls = dip(past) * (1 + 0.45 * uneven[n]);
                        low[n] = Math.max(low[n], at - (int) Math.floor(past == 0 ? 0 : 0.5 + falls));
                    }
                    double up;
                    if (crater) {
                        up = Math.clamp(1.15 + 1.1 * steep[n], 0.6, 2.2) * past + 0.05 * past * past;
                        double step = 4.2 + 1.4 * steep[n];
                        double part = (up + 1.6 * ledges[n]) / step;
                        double ledge = step * (Math.floor(part) + WatercourseBanks.fade(Math.clamp((part - Math.floor(part) - 0.4) / 0.6, 0, 1)));
                        up += 0.7 * (ledge - up) * Math.min(1, past / 3);
                    } else up = (0.6 * past + 0.09 * past * past) * (1 + 0.45 * uneven[n] + 0.25 * steep[n]);
                    high[n] = Math.min(high[n], at + (int) Math.round(0.3 + Math.max(0, up)));
                }
            }
        }
        for (int c = 0; c < level.length; c++) {
            if (!wet(c) && level[c] == NONE && lake(x0 + c / deep + 0.5, z0 + c % deep + 0.5) < 0.8 && Math.abs(x0 + c / deep - x) < 40 && Math.abs(z0 + c % deep - z) < 40) {
                // Crust lies flat on the lake.
                low[c] = lake;
                high[c] = lake + (noise(CRUST_SALT, c, 5) > 0.72 ? 1 : 0);
            }
            if (high[c] < low[c]) high[c] = low[c];
        }
    }

    /** What is wrong with the lava, or null. */
    private String wrong() {
        int falling = 0;
        int dam = 0;
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) {
                if (off[c] < SHAPED && low[c] > natural[c] + 1) dam += low[c] - natural[c] - 1;
                continue;
            }
            int a = c / deep;
            int b = c % deep;
            if (a < 2 || b < 2 || a >= wide - 2 || b >= deep - 2) return "outside";
            if (spill[c] != NONE) falling++;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (wet(n)) {
                    if (Math.abs(level[n] - level[c]) == 1) return "one step";
                    if (level[n] < level[c] && bed[c] != level[c] - 1) return "deep lip";
                } else if (ground(n) < level[c]) return "not held";
            }
        }
        if (dam > 110 + 220 * streams.size()) return "heaped";
        return falling < 8 ? "still" : null;
    }

    /** Works out how far the rock of the volcano reaches, and where lava met water. */
    private void spread() {
        float[] far = new float[level.length];
        measure(far, c -> level[c] == lake);
        for (int c = 0; c < level.length; c++) {
            if (off[c] >= CRATER_AROUND && far[c] >= CRATER_AROUND) continue;
            double broad = noise(SPREAD_SALT, c, 34);
            double along = 1 - off[c] / (27 + 13 * broad);
            double around = 1 - far[c] / (42 + 14 * broad);
            heat[c] = (float) Math.clamp(Math.max(along, around), 0, 1);
            if (water[c] != NONE) {
                // It ran on into the water until it had cooled.
                double tongue = 7.5 + 3.5 * noise(SHORE_SALT, c, 5);
                if (off[c] < tongue) {
                    cooled[c] = true;
                    low[c] = Math.max(low[c], water[c] + (off[c] < tongue - 2.5 && noise(SHORE_SALT + 1, c, 3.4) > -0.1 ? 1 : 0));
                    high[c] = Math.max(low[c], high[c]);
                }
                dark[c] = cooled[c];
                continue;
            }
            double patch = 0.65 * noise(PATCH_SALT, c, 15) + 0.35 * noise(PATCH_SALT + 1, c, 5.5);
            dark[c] = off[c] < BARE + 1.5 * patch || shaped(c) || heat[c] > Math.max(0.04, 0.2 - 0.42 * patch);
        }
    }

    /** Gives its place up to something else. */
    void give(String to) {
        fault = "taken by " + to;
    }

    /** Takes its rock off land that something else needs, but for what holds the lava. */
    void leave(boolean[] taken) {
        float[] away = new float[level.length];
        measure(away, c -> taken[c]);
        for (int c = 0; c < level.length; c++) {
            if (away[c] > 7) continue;
            heat[c] *= Math.max(0, (away[c] - 1) / 6);
            if (away[c] < 1 || !shaped(c) && off[c] >= BARE + 2 && heat[c] < 0.12 + 0.2 * noise(PATCH_SALT + 1, c, 5.5)) dark[c] = false;
        }
        snags.removeIf(snag -> away[index(snag.x, snag.z)] < 6);
    }

    /** Finds where it smokes: over the crater, at the foot of each fall, and where lava met water. */
    private void smokes(SplittableRandom random) {
        smokes.add(new Smoke(Vent.CRATER, new BlockPos((int) Math.floor(x), lake + 1, (int) Math.floor(z)), (int) Math.round(radius), 0));
        boolean[] seen = new boolean[level.length];
        int[] queue = new int[level.length];
        for (int first = 0; first < level.length; first++) {
            if (seen[first] || spill[first] == NONE) continue;
            int count = 1;
            queue[0] = first;
            seen[first] = true;
            long sumX = 0;
            long sumZ = 0;
            for (int i = 0; i < count; i++) {
                sumX += queue[i] / deep;
                sumZ += queue[i] % deep;
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        int n = beside(queue[i], new int[]{dx, dz});
                        if (n < 0 || seen[n] || spill[n] == NONE || level[n] != level[first]) continue;
                        seen[n] = true;
                        queue[count++] = n;
                    }
                }
            }
            int best = first;
            double least = Double.MAX_VALUE;
            for (int i = 0; i < count; i++) {
                double away = Math.hypot(queue[i] / deep - (double) sumX / count, queue[i] % deep - (double) sumZ / count);
                if (away >= least) continue;
                least = away;
                best = queue[i];
            }
            int drop = spill[best] - level[best];
            if (drop >= 3) smokes.add(new Smoke(Vent.FALL, new BlockPos(x0 + best / deep, level[best] + 1, z0 + best % deep), Math.min(13, count), drop));
        }
        for (int c = 0; c < level.length; c++) {
            if (!cooled[c]) continue;
            boolean edge = false;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                edge |= n >= 0 && water[n] != NONE && !cooled[n];
            }
            if (edge && random.nextInt(5) == 0) smokes.add(new Smoke(Vent.STEAM, new BlockPos(x0 + c / deep, water[c] + 1, z0 + c % deep), 2, 0));
        }
    }

    private static final int SNAGS = 9;

    /** Picks places for burnt trees beyond the bare ground. */
    private void snags() {
        for (int i = Math.floorDiv(x0, SNAGS); i <= Math.floorDiv(x0 + wide, SNAGS); i++) {
            for (int j = Math.floorDiv(z0, SNAGS); j <= Math.floorDiv(z0 + deep, SNAGS); j++) {
                long roll = WatercoursePlanner.mix(seed + SNAG_SALT, i, j);
                int px = i * SNAGS + (int) ((roll >>> 8) % SNAGS & 15);
                int pz = j * SNAGS + (int) ((roll >>> 16 & 255) % SNAGS);
                int c = index(px, pz);
                if (c < 0 || !dark[c] || cooled[c] || shaped(c) || off[c] < BARE + 2) continue;
                // They stand in groups, where a wood was.
                double group = WatercourseBanks.noise(seed + SNAG_SALT + 1, px / 24.0, pz / 24.0);
                if (((roll >>> 24 & 255) / 255.0) > 0.35 + 0.9 * group) continue;
                boolean even = true;
                for (int[] side : CoralFalls.SIDES) {
                    int n = beside(c, side);
                    even &= n >= 0 && Math.abs(ground(n) - ground(c)) <= 1;
                }
                if (even) snags.add(new Snag(px, pz, 3 + (int) ((roll >>> 32 & 255) % 5), roll));
            }
        }
    }

    // --- telling about it ---

    int bottom() {
        int least = lake;
        for (Stream stream : streams) least = Math.min(least, stream.end);
        return least - 5;
    }

    int area() {
        int area = 0;
        for (int c = 0; c < level.length; c++) if (wet(c)) area++;
        return area;
    }

    String describe() {
        var text = new StringBuilder(String.format(Locale.ROOT, "volcano at %.0f %d %.0f: crater of %.0f by %.0f, %d of lava", x, lake, z,
                2 * radius * aspect, 2 * radius, area()));
        for (Stream stream : streams) {
            text.append(String.format(Locale.ROOT, "; stream %d long, %d down in %d falls, highest %d, %s", stream.count, lake - stream.end,
                    stream.falls, Math.max(stream.highest, stream.level[stream.count - 1] - stream.end), stream.meets ? "to water" : "to a pool"));
        }
        return text.append(", ").append(snags.size()).append(" burnt trees").toString();
    }

    /** Where to stand to see it: a position, yaw and pitch. */
    String view(int which) {
        Stream stream = streams.get(which >= 3 ? Math.min(streams.size() - 1, which - 3) : 0);
        double ex = stream.poolX - x;
        double ez = stream.poolZ - z;
        double far = Math.max(20, Math.hypot(ex, ez));
        double way = Math.atan2(ez, ex);
        double px;
        double pz;
        double py;
        double aimX = x + 0.45 * ex;
        double aimZ = z + 0.45 * ez;
        double aimY = 0.5 * (lake + stream.end);
        if (which == 1) {
            px = x + 34 * Math.cos(way + 2.4);
            pz = z + 34 * Math.sin(way + 2.4);
            py = lake + 34;
            aimX = x + 0.15 * ex;
            aimZ = z + 0.15 * ez;
            aimY = lake - 6;
        } else {
            double turn = which == 2 ? 0.9 : which == 0 ? -0.35 : 0;
            px = x + (far + (which >= 3 ? 26 : 55)) * Math.cos(way + turn);
            pz = z + (far + (which >= 3 ? 26 : 55)) * Math.sin(way + turn);
            py = which >= 3 ? stream.end + 14 : Math.max(stream.end + 40, lake - 5);
            if (which >= 3) {
                aimX = x + 0.7 * ex;
                aimZ = z + 0.7 * ez;
            }
        }
        double yaw = Math.toDegrees(Math.atan2(-(aimX - px), aimZ - pz));
        double pitch = Math.toDegrees(Math.atan2(py + 1.6 - aimY, Math.hypot(aimX - px, aimZ - pz)));
        return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", px, py, pz, yaw, pitch);
    }

    static boolean same(Volcano a, Volcano b) {
        return a == b || a != null && b != null && a.x0 == b.x0 && a.z0 == b.z0 && a.deep == b.deep && Arrays.equals(a.level, b.level) && Arrays.equals(a.bed, b.bed)
                && Arrays.equals(a.low, b.low) && Arrays.equals(a.high, b.high) && Arrays.equals(a.dark, b.dark) && Arrays.equals(a.heat, b.heat) && a.snags.equals(b.snags)
                && a.smokes.equals(b.smokes);
    }
}
