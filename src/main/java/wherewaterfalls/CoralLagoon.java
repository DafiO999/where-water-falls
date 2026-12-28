package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.Int2ByteOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import wherewaterfalls.CoralFalls.Land;
import wherewaterfalls.CoralFalls.Site;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * One coral fall, worked out from the land for every column it touches: a brook that rises a little way behind the coast,
 * the edge it drops over, in one leap or over ledges, and the shallow lagoon below, open to the sea or behind a low bar.
 *
 * <p>All of its water stands still in steps of two blocks or more, each held by the ground around it, and falls from one
 * step to the next. So the game finds every block of it in the state it would come to by itself.
 */
final class CoralLagoon {
    /** What a column has no water, and no limit for its ground, by. */
    static final int NONE = Integer.MIN_VALUE;
    /** How far around its water the lagoon and the brook shape the ground. */
    static final int AROUND = 14;
    private static final int BESIDE = 8;
    /** How much further out than the lagoon itself the reef goes on down into the sea. */
    private static final double SLOPE = 1.65;
    /** How far below its surface the natural floor may lie on average that a lagoon is built on. */
    private static final double DEEPEST = 13;
    private static final int LEAST_LAGOON = 260;
    private static final int LEAST_SEA = 150;

    private static final long EDGE_SALT = 1;
    private static final long BED_SALT = 2;
    private static final long BAR_SALT = 3;
    private static final long LIP_SALT = 4;
    private static final long BOSS_SALT = 5;
    private static final long SHORE_SALT = 6;
    private static final long STEP_SALT = 7;

    final Site site;
    final long seed;
    /** What marks it among others in the debug commands. */
    final long key;
    final int x0;
    final int z0;
    final int wide;
    final int deep;
    /** The surface of the sea, which is also that of the lagoon. */
    final int sea;
    /** The land before it was made. */
    final int[] natural;
    /** The surface of the water it makes in a column, or {@link #NONE}, and the solid block under it. */
    final int[] level;
    final int[] bed;
    /** The highest water that falls into a column from beside it, or {@link #NONE}. */
    final int[] spill;
    /** How high the ground of any other column has to stand at least and may stand at most. */
    final int[] low;
    final int[] high;
    /** How far a dry column lies from its water. */
    final float[] off;
    /** How far a column lies from the lagoon itself. */
    final float[] shore;
    /** Dry columns of a bar in the sea, and how far a column lies from the foot of the fall. */
    final boolean[] bar;
    final float[] fall;
    /** What grows on the floor and stands in the water, by {@link #key(int, int)}. */
    final Int2ByteOpenHashMap reef = new Int2ByteOpenHashMap();
    /** How much each of the five corals has of it, adding up to one. */
    final double[] colours = new double[5];
    final boolean barred;
    /** The rock around it, and what kind of land it lies in. */
    final CoralRock look;
    final WatercourseTheme theme;
    /** How far out it reaches along the coast and across it, how far it runs behind the lip, and how many ledges it has. */
    final double along;
    final double across;
    int brook;
    final int ledges;
    int area;
    /** Where the fall lands, for its spray and sound, or null. */
    WaterfallEffects.Impact impact;
    /** Why it can't stand here, or null. */
    final String fault;

    private final double cos;
    private final double sin;
    private final double middleU;
    private final double middleV;
    /** How far the water runs over ledges before it lands, and half the width of the lip. */
    private final double run;
    private final double lipHalf;
    private final double[] stairs;
    private final int[] heights;

    CoralLagoon(Land land, Site site, long seed) {
        this.site = site;
        this.seed = seed;
        key = WatercourseTerrain.key((int) Math.floor(site.x()), (int) Math.floor(site.z()));
        sea = land.terrain.seaLevel() - 1;
        cos = Math.cos(site.way());
        sin = Math.sin(site.way());
        var random = new SplittableRandom(seed);
        int drop = site.lip() - sea;
        double size = 0.65 * random.nextDouble() + 0.35 * random.nextDouble();
        // The sea has to be within reach.
        across = Math.min(27, Math.max(13 + 10 * size, (site.shore() + 14) / 2.0));
        along = Math.max(across * 0.95, 16 + 15 * (0.6 * size + 0.4 * random.nextDouble()));
        middleU = (random.nextDouble() - 0.5) * 0.7 * along;
        lipHalf = 1.4 + 0.9 * random.nextDouble() + Math.min(3.4, 0.16 * drop + 1.2) * Math.pow(random.nextDouble(), 1.4);
        barred = random.nextDouble() < 0.55;

        var biome = land.terrain.biome((int) Math.floor(site.x() - 8 * cos), site.lip() + 1, (int) Math.floor(site.z() - 8 * sin));
        look = new CoralRock(biome, sea, random.split());
        theme = WatercourseTheme.of(biome);

        // The ledges water runs over on its way down.
        int most = drop < 6 ? 0 : (int) (random.nextDouble() * (1.4 + drop / 5.0));
        List<Integer> levels = new ArrayList<>();
        List<Double> starts = new ArrayList<>();
        double out = 0;
        int last = site.lip();
        for (int i = 1; i <= Math.min(4, most); i++) {
            int at = site.lip() - (int) Math.round(drop * (i + 0.9 * (random.nextDouble() - 0.5)) / (Math.min(4, most) + 1));
            double broad = 1.7 + 2.4 * random.nextDouble();
            if (last - at < 2 || at - sea < 2) continue;
            levels.add(at);
            starts.add(out);
            out += broad;
            last = at;
        }
        ledges = levels.size();
        run = out;
        // The lagoon begins where the last ledge ends.
        middleV = across - 1.5 + 0.8 * run;
        stairs = starts.stream().mapToDouble(Double::doubleValue).toArray();
        heights = levels.stream().mapToInt(Integer::intValue).toArray();

        Brook way = brook(land, random.split());
        double minX = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (int k = 0; k < 48; k++) {
            double u = middleU + 1.3 * along * Math.cos(k * Math.PI / 24);
            double v = middleV + 1.3 * across * Math.sin(k * Math.PI / 24);
            double x = site.x() - sin * u + cos * v;
            double z = site.z() + cos * u + sin * v;
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
        }
        for (int k = 0; k < way.count; k++) {
            minX = Math.min(minX, way.x[k] - 6);
            maxX = Math.max(maxX, way.x[k] + 6);
            minZ = Math.min(minZ, way.z[k] - 6);
            maxZ = Math.max(maxZ, way.z[k] + 6);
        }
        x0 = (int) Math.floor(minX) - AROUND - 2;
        z0 = (int) Math.floor(minZ) - AROUND - 2;
        wide = (int) Math.ceil(maxX) + AROUND + 3 - x0;
        deep = (int) Math.ceil(maxZ) + AROUND + 3 - z0;
        int columns = wide * deep;
        natural = new int[columns];
        level = new int[columns];
        bed = new int[columns];
        spill = new int[columns];
        low = new int[columns];
        high = new int[columns];
        off = new float[columns];
        shore = new float[columns];
        fall = new float[columns];
        bar = new boolean[columns];
        Arrays.fill(level, NONE);
        Arrays.fill(spill, NONE);
        Arrays.fill(low, NONE);
        Arrays.fill(high, Integer.MAX_VALUE);
        Arrays.fill(off, 100);
        Arrays.fill(shore, 100);
        fault = make(land, way, random);
    }

    private String make(Land land, Brook way, SplittableRandom random) {
        if (way.count < 5) return "no brook";
        boolean[] hollow = read(land);
        float[] out = new float[level.length];
        run(way);
        ledge();
        lagoon(out);
        if (barred) bar(out, random.split());
        String broken = join();
        if (broken != null) return broken;
        floor(out, 2.5 + 1.7 * random.nextDouble());
        shores();
        slope(out);
        for (int c = 0; c < hollow.length; c++) if (hollow[c] && (changed(c) || off[c] < 3)) return "hollow";
        broken = wrong();
        if (broken != null) return broken;
        landing();
        CoralReef.grow(this, random.split());
        return null;
    }

    // --- the brook ---

    /** The way of the brook from the lip back to where it rises. */
    private static final class Brook {
        final double[] x = new double[96];
        final double[] z = new double[96];
        final int[] level = new int[96];
        final double[] half = new double[96];
        int count;
    }

    private Brook brook(Land land, SplittableRandom random) {
        var brook = new Brook();
        double x = site.x() - 0.5 * cos;
        double z = site.z() - 0.5 * sin;
        double back = site.way() + Math.PI;
        double heading = back;
        int at = site.lip();
        int wanted = 12 + (int) (50 * Math.pow(random.nextDouble(), 1.2));
        double narrow = 0.9 + 0.8 * random.nextDouble();
        long bend = random.nextLong();
        int since = 0;
        for (int k = 0; k < wanted; k++) {
            brook.x[k] = x;
            brook.z[k] = z;
            brook.level[k] = at;
            brook.half[k] = narrow + 0.45 * WatercourseBanks.noise(bend + 1, k / 5.0, 0.5) + Math.max(0, lipHalf - narrow) * Math.exp(-k * k / 26.0);
            brook.count = k + 1;
            since++;
            // It bends on its own, and keeps to land that is about as high as it is.
            double lean = 2.6 * WatercourseBanks.noise(bend, k / 8.0, 0.5);
            double least = Double.MAX_VALUE;
            double turn = 0;
            for (int t = -2; t <= 2; t++) {
                double angle = heading + 0.17 * t;
                double ground = land.at(x + 5 * Math.cos(angle), z + 5 * Math.sin(angle)) - at - 1.2;
                double away = Math.IEEEremainder(angle - back, 2 * Math.PI);
                double cost = (ground < 0 ? -1.6 * ground : 0.45 * ground) + 0.45 * Math.abs(t - lean) + 0.55 * away * away;
                if (cost >= least) continue;
                least = cost;
                turn = 0.17 * t;
            }
            heading += turn;
            x += Math.cos(heading);
            z += Math.sin(heading);
            double lowest = Double.MAX_VALUE;
            double ahead = Double.MAX_VALUE;
            for (int side = -1; side <= 1; side++) {
                double dx = -2.5 * side * Math.sin(heading);
                double dz = 2.5 * side * Math.cos(heading);
                lowest = Math.min(lowest, land.at(x + dx, z + dz));
                for (int far = 1; far <= 5; far += 2) {
                    ahead = Math.min(ahead, land.at(x + dx + far * Math.cos(heading), z + dz + far * Math.sin(heading)));
                }
            }
            if (lowest < at - 0.4 || lowest > at + 9) break;
            int rise = (int) Math.floor(ahead) - at;
            if (k < 4 || since < 6 || rise < 2) continue;
            at += Math.min(rise, 2 + random.nextInt(3));
            since = 0;
        }
        // The water rises in a small pool.
        int last = brook.count - 1;
        double pool = 2.4 + 2.6 * random.nextDouble();
        for (; pool > 1.8; pool -= 0.4) {
            boolean held = true;
            for (int k = 0; k < 8; k++) {
                held &= land.at(brook.x[last] + (pool + 1) * Math.cos(k * Math.PI / 4), brook.z[last] + (pool + 1) * Math.sin(k * Math.PI / 4))
                        >= brook.level[last] - 0.6;
            }
            if (held) break;
        }
        brook.half[last] = Math.max(brook.half[last], pool);
        this.brook = brook.count;
        return brook;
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

    /**
     * Whether a slab with water in the bed of a column would make water beside it still: that of a fall of two blocks, right
     * over the ledge it lands on, where the bed of another column is beside it too.
     */
    boolean joins(int c) {
        int y = bed[c];
        for (int[] side : CoralFalls.SIDES) {
            int n = beside(c, side);
            if (n < 0 || !wet(n) || level[n] != y - 1 || spill[n] < y) continue;
            int sources = 0;
            for (int[] other : CoralFalls.SIDES) {
                int m = beside(n, other);
                if (m >= 0 && wet(m) && bed[m] <= y && level[m] > y) sources++;
            }
            if (sources > 1) return true;
        }
        return false;
    }

    static int key(int c, int y) {
        return c << 9 | y + 128;
    }

    boolean wet(int c) {
        return level[c] != NONE;
    }

    /** Whether a column is under the sea by itself. */
    boolean sea(int c) {
        return natural[c] < sea;
    }

    /** Whether water stands in a column at the height of the sea, the lagoon's or the land's own. */
    boolean open(int c) {
        return level[c] == sea || level[c] == NONE && !bar[c] && sea(c);
    }

    /** The ground it leaves a column with, or its bed. */
    int ground(int c) {
        return wet(c) ? bed[c] : Math.max(low[c], Math.min(natural[c], high[c]));
    }

    /** Whether it makes anything of a column. */
    boolean changed(int c) {
        return wet(c) || low[c] > natural[c] || high[c] < natural[c] || bar[c];
    }

    /** How much ground it heaps up over the sea and the land, its bar aside. */
    int heaped() {
        int heaped = 0;
        for (int c = 0; c < level.length; c++) if (!wet(c) && !bar[c]) heaped += Math.max(0, ground(c) - Math.max(natural[c], sea));
        return heaped;
    }

    /** Whether a column it changes lies beside one that it leaves alone. */
    boolean edge(int c) {
        for (int[] side : CoralFalls.SIDES) {
            int n = beside(c, side);
            if (n < 0 || !changed(n)) return true;
        }
        return false;
    }

    /** The lowest block of a column that it may change. */
    int lowest(int c) {
        return Math.min(natural[c], ground(c)) - 3;
    }

    /** The heights between which all of its water lies. */
    int bottom() {
        return sea - 9;
    }

    int top() {
        return topmost;
    }

    private int topmost;

    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return x0 <= maxX && minX < x0 + wide && z0 <= maxZ && minZ < z0 + deep;
    }

    boolean within(int x, int z, int size) {
        return x0 >= x && z0 >= z && x0 + wide <= x + size && z0 + deep <= z + size;
    }

    double u(int c) {
        return -sin * (x0 + c / deep + 0.5 - site.x()) + cos * (z0 + c % deep + 0.5 - site.z());
    }

    double v(int c) {
        return cos * (x0 + c / deep + 0.5 - site.x()) + sin * (z0 + c % deep + 0.5 - site.z());
    }

    private double noise(long salt, int c, double scale) {
        return WatercourseBanks.noise(seed + salt, (x0 + c / deep) / scale, (z0 + c % deep) / scale);
    }

    private boolean[] read(Land land) {
        boolean[] hollow = new boolean[natural.length];
        for (int c = 0; c < natural.length; c++) {
            int x = x0 + c / deep;
            int z = z0 + c % deep;
            natural[c] = (int) Math.round(land.at(x, z));
            // Ground below the sea without the sea over it would let the lagoon run out.
            if (((x | z) & 3) == 0 && natural[c] < sea && !land.sea(x, z)) spread(c, 4, (n, away) -> hollow[n] = true);
        }
        return hollow;
    }

    // --- its water ---

    /** Lays the brook up to the lip. */
    private void run(Brook brook) {
        double[] nearest = new double[level.length];
        for (int k = 0; k < brook.count; k++) {
            int reach = (int) Math.ceil(brook.half[k]) + 1;
            int bx = (int) Math.floor(brook.x[k]);
            int bz = (int) Math.floor(brook.z[k]);
            for (int x = bx - reach; x <= bx + reach; x++) {
                for (int z = bz - reach; z <= bz + reach; z++) {
                    int c = index(x, z);
                    if (c < 0 || past(c) >= 0) continue;
                    double in = Math.hypot(x + 0.5 - brook.x[k], z + 0.5 - brook.z[k]) - brook.half[k] + 0.4 * noise(EDGE_SALT, c, 2.7);
                    if (in >= 0 || level[c] != NONE && in >= nearest[c]) continue;
                    nearest[c] = in;
                    level[c] = brook.level[k];
                }
            }
            topmost = Math.max(topmost, brook.level[k]);
        }
    }

    /** How far a column lies before the lip, whose line is uneven. */
    private double past(int c) {
        double u = u(c);
        return v(c) + 1.5 * noise(LIP_SALT, c, 3.3) + 0.5 * noise(LIP_SALT + 20, c, 1.7) + 0.03 * u * u * noise(LIP_SALT + 21, 0, 1);
    }

    /** Half the width of the water at a distance before the lip. */
    private double broad(int c, double past) {
        return lipHalf + 0.3 * Math.max(0, past) + 0.9 * noise(LIP_SALT + 22, c, 3.9);
    }

    /** How broad the rock beside the falling water is at a distance before the lip. */
    private double shoulder(int c, double past) {
        int at = site.lip();
        if (past >= 0) for (int i = 0; i < stairs.length; i++) if (past >= stairs[i]) at = heights[i];
        return 2.4 + Math.min(5, 0.5 * (at - sea)) + 1.8 * noise(LIP_SALT + 23, c, 6);
    }

    /** Lays the lip and the ledges below it, with rocks that stand in the way of the water. */
    private void ledge() {
        for (int c = 0; c < level.length; c++) {
            double past = past(c);
            if (past < -2.5 || past >= run) continue;
            double aside = Math.abs(u(c)) - broad(c, past);
            if (aside >= 0) continue;
            int at = site.lip();
            if (past >= 0) for (int i = 0; i < stairs.length; i++) if (past >= stairs[i]) at = heights[i];
            boolean rock = lipHalf > 1.9 && past > -1.3 && aside < -0.4 && noise(BOSS_SALT, c, 2.3) > 0.5;
            level[c] = rock ? NONE : at;
        }
    }

    /** Lays the lagoon, whose outline gives way to high land. */
    private void lagoon(float[] out) {
        double footX = site.x() + cos * (run + 1.5);
        double footZ = site.z() + sin * (run + 1.5);
        for (int c = 0; c < level.length; c++) {
            double u = u(c);
            double v = v(c);
            double m = Math.hypot((u - middleU) / along, (v - middleV) / across);
            m *= 1 + 0.24 * noise(EDGE_SALT + 30, c, 14) + 0.11 * noise(EDGE_SALT + 31, c, 5.5);
            double past = past(c);
            double land = Math.max(0, natural[c] - sea - 2);
            // Right before the fall there is always water.
            double before = Math.max(0, Math.abs(u) - lipHalf - 2);
            m += 0.05 * land * Math.min(1, before / 7);
            // It keeps to the shallow part of the sea.
            m += Math.min(0.55, 0.045 * Math.max(0, sea - 8 - natural[c]));
            boolean basin = past >= run && past < run + 5 + 0.5 * lipHalf && Math.abs(u) < broad(c, past) + 1.2;
            // Rock flanks the fall, broader the higher it stands over the lagoon.
            double beside = Math.abs(u) - broad(c, past);
            if (!basin && beside < shoulder(c, past) && past < run + 1.5 - 0.4 * Math.max(0, beside)) m = Math.max(m, 1.01);
            out[c] = (float) (basin ? Math.min(m, 0.6) : m);
            fall[c] = (float) Math.hypot(x0 + c / deep + 0.5 - footX, z0 + c % deep + 0.5 - footZ);
            if (level[c] == NONE && out[c] < 1) level[c] = sea;
        }
    }

    /** Raises a bar of sand along the seaward side, with a way or two through it. */
    private void bar(float[] out, SplittableRandom random) {
        double[] gaps = {(random.nextDouble() - 0.5) * 1.7, random.nextDouble() < 0.45 ? (random.nextDouble() - 0.5) * 2.6 : 9};
        double broad = 2.2 + 1.8 * random.nextDouble();
        double high = 0.9 + 0.7 * random.nextDouble();
        for (int c = 0; c < level.length; c++) {
            if (!sea(c) || out[c] < 0.8 || out[c] > 1.3 || natural[c] < sea - 10 || fall[c] < 11) continue;
            double du = u(c) - middleU;
            double dv = v(c) - middleV;
            if (dv < -0.35 * across) continue;
            double angle = Math.atan2(du / along, dv / across);
            double beside = Math.min(Math.abs(angle - gaps[0]), Math.abs(angle - gaps[1])) * Math.hypot(du, dv) - broad;
            double across = (out[c] - 1.02) / 0.15;
            double up = high - 1.5 * across * across + 1.25 * noise(BAR_SALT, c, 6.5) + 0.5 * noise(BAR_SALT + 1, c, 3) - Math.max(0, 1.6 - 0.5 * beside);
            if (up < 0) continue;
            level[c] = NONE;
            bar[c] = true;
            low[c] = high(up);
            this.high[c] = low[c];
        }
    }

    private int high(double up) {
        return up > 1.05 ? sea + 1 : sea;
    }

    /** Dries up water that has no way to the sea, and tells what is wrong when that is all of it. */
    private String join() {
        int foot = -1;
        for (int c = 0; c < level.length; c++) if (level[c] == sea && (foot < 0 || fall[c] < fall[foot])) foot = c;
        if (foot < 0) return "no lagoon";
        boolean[] seen = new boolean[level.length];
        int[] queue = new int[level.length];
        int count = 1;
        queue[0] = foot;
        seen[foot] = true;
        int outside = 0;
        double depth = 0;
        int under = 0;
        boolean far = false;
        for (int i = 0; i < count; i++) {
            int c = queue[i];
            if (level[c] == sea) {
                area++;
                if (sea(c)) {
                    depth += sea - natural[c];
                    under++;
                }
            } else outside++;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (n < 0) far = true;
                else if (!seen[n] && open(n)) {
                    seen[n] = true;
                    queue[count++] = n;
                }
            }
        }
        for (int c = 0; c < level.length; c++) if (level[c] == sea && !seen[c]) level[c] = NONE;
        if (area < LEAST_LAGOON) return "small";
        if (outside < LEAST_SEA || !far) return "closed";
        if (under > 0 && depth / under > DEEPEST) return "deep";
        return null;
    }

    /** Works out how deep the water stands everywhere. */
    private void floor(float[] out, double most) {
        float[] in = new float[level.length];
        Arrays.fill(in, 20);
        for (int c = 0; c < level.length; c++) {
            if (wet(c) || open(c)) continue;
            boolean shore = false;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                shore |= n >= 0 && (wet(n) || open(n));
            }
            if (shore) spread(c, 10, (n, away) -> in[n] = Math.min(in[n], away));
        }
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            double shore = in[c] - 0.9;
            if (level[c] != sea) {
                boolean lip = false;
                for (int[] side : CoralFalls.SIDES) {
                    int n = beside(c, side);
                    lip |= n >= 0 && wet(n) && level[n] < level[c];
                }
                bed[c] = level[c] - (lip || shore < 0.9 ? 1 : shore < 2.2 ? 2 : 3);
                continue;
            }
            double down = 1 + Math.clamp(0.7 * (shore + 0.3), 0, most) + 0.9 * noise(BED_SALT, c, 6) * Math.min(1, shore / 3)
                    + 0.5 * noise(BED_SALT + 1, c, 2.8) * Math.min(1, shore / 3);
            down += 1.8 * Math.exp(-fall[c] * fall[c] / 20) * Math.min(1, 0.4 + shore / 2);
            // Towards the open sea the floor goes over into the one that is there.
            double open = WatercourseBanks.fade(Math.clamp((out[c] - 0.82) / 0.2, 0, 1));
            if (sea(c) && !barred) down += open * (Math.clamp(sea - natural[c], 1, down + 2) - down);
            bed[c] = sea - Math.clamp(Math.round(down), 1, 7);
        }
    }

    private interface Reached {
        void at(int column, float away);
    }

    /** Tells of every column within a distance of one. */
    private void spread(int c, int reach, Reached reached) {
        int a = c / deep;
        int b = c % deep;
        for (int i = Math.max(0, a - reach); i <= Math.min(wide - 1, a + reach); i++) {
            for (int j = Math.max(0, b - reach); j <= Math.min(deep - 1, b + reach); j++) {
                float away = (float) Math.sqrt((i - a) * (i - a) + (j - b) * (j - b));
                if (away <= reach) reached.at(i * deep + j, away);
            }
        }
    }

    /** Whether water in a column has dry ground beside it. */
    private boolean shore(int c) {
        for (int i = -1; i <= 1; i++) {
            for (int j = -1; j <= 1; j++) {
                int n = beside(c, new int[]{i, j});
                if (n >= 0 && !wet(n) && !open(n)) return true;
            }
        }
        return false;
    }

    /** Shapes the ground around the water: held beside it, and rising from it as steeply as the land there does. */
    private void shores() {
        float[] lagoon = shore;
        for (int c = 0; c < level.length; c++) {
            if (!wet(c) || !shore(c)) continue;
            int at = level[c];
            if (at == sea) {
                spread(c, AROUND, (n, away) -> {
                    lagoon[n] = Math.min(lagoon[n], away);
                    off[n] = Math.min(off[n], away);
                });
                continue;
            }
            spread(c, BESIDE, (n, away) -> {
                off[n] = Math.min(off[n], away);
                if (wet(n) || bar[n]) return;
                double past = Math.max(0, away - 1.5);
                double uneven = 1 + 0.35 * noise(SHORE_SALT, n, 6);
                double falls = (0.5 * past + 0.11 * past * past) * (1 + 0.6 * noise(SHORE_SALT + 3, n, 6));
                low[n] = Math.max(low[n], at - (int) Math.floor(past == 0 ? 0 : 0.5 + falls));
                high[n] = Math.min(high[n], at + (int) Math.round(0.4 + (0.55 * past + 0.09 * past * past) * uneven));
            });
        }
        for (int c = 0; c < level.length; c++) {
            if (wet(c) || bar[c] || lagoon[c] >= AROUND || open(c)) continue;
            low[c] = Math.max(low[c], lagoon[c] < 1.5 ? sea : NONE);
            // Low land runs out in a beach, and a cliff stays one, in ledges.
            double steep = WatercourseBanks.fade(Math.clamp((natural[c] - sea - 4) / 13.0, 0, 1));
            steep = Math.max(steep, 0.85 * Math.clamp(1.6 - fall[c] / 11, 0, 1) * Math.clamp((natural[c] - sea) / 5.0, 0, 1));
            double away = Math.max(0, lagoon[c] - 1 + (2.1 * noise(SHORE_SALT + 1, c, 8) + 0.35 * noise(SHORE_SALT + 2, c, 4.5)) * Math.min(1, lagoon[c] / 2));
            double up = (0.36 + 2.1 * steep) * away + (0.035 + 0.06 * steep) * away * away;
            double step = 3.4 + 1.3 * noise(STEP_SALT, c, 17);
            double part = (up + 1.5 * noise(STEP_SALT + 1, c, 9)) / step;
            double ledge = step * (Math.floor(part) + WatercourseBanks.fade(Math.clamp((part - Math.floor(part) - 0.45) / 0.55, 0, 1)));
            up = Math.max(0, up + 0.8 * steep * (ledge - up));
            high[c] = Math.min(high[c], sea + (int) Math.round(up + 0.3));
        }
        for (int c = 0; c < level.length; c++) if (high[c] < low[c]) high[c] = low[c];
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (n >= 0 && wet(n) && level[n] > level[c]) spill[c] = Math.max(spill[c], level[n]);
            }
        }
    }

    /** Lets the reef run out into the sea in a slope instead of a wall. */
    private void slope(float[] out) {
        for (int c = 0; c < level.length; c++) {
            if (wet(c) || bar[c] || !sea(c) || out[c] >= SLOPE) continue;
            double down = 3 + (out[c] - 1) * across * 0.95 + 1.1 * noise(BED_SALT, c, 6);
            // Beside a bar it begins right under the water.
            if (barred) down = Math.min(down, 1.5 + Math.max(0, out[c] - 1.12) * across * 1.2 + 0.8 * noise(BED_SALT, c, 6));
            int to = sea - (int) Math.round(Math.max(1, down));
            if (to > natural[c]) low[c] = Math.max(low[c], to);
        }
    }

    /** What is wrong with the water, or null. */
    private String wrong() {
        int dam = 0;
        int falling = 0;
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            int a = c / deep;
            int b = c % deep;
            if (a < 2 || b < 2 || a >= wide - 2 || b >= deep - 2) return "outside";
            if (spill[c] != NONE) falling++;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (wet(n)) {
                    if (level[n] == level[c] - 1) return "one step";
                    if (level[n] < level[c] && bed[c] != level[c] - 1) return "deep lip";
                } else if (level[c] != sea) {
                    if (open(n)) return "open";
                    if (ground(n) < level[c]) return "not held";
                    if (level[c] >= site.lip() && ground(n) - natural[n] > 2) dam++;
                } else if (!open(n) && ground(n) < sea) return "not held by the shore";
            }
        }
        if (dam > 5 + 0.12 * brook) return "dam " + dam;
        if (heaped() > 60 + 5 * (site.lip() - sea)) return "heaped";
        return falling < 3 ? "dry" : null;
    }

    /** Finds the middle of where the water lands. */
    private void landing() {
        int best = -1;
        int first = Integer.MAX_VALUE;
        double from = 0;
        double to = 0;
        for (int c = 0; c < level.length; c++) {
            if (level[c] != sea || spill[c] == NONE) continue;
            from = Math.min(from, u(c));
            to = Math.max(to, u(c));
            if (spill[c] - sea >= 3 && (best < 0 || fall[c] < fall[best])) best = c;
        }
        if (best < 0) return;
        Direction way = Math.abs(cos) > Math.abs(sin) ? cos > 0 ? Direction.EAST : Direction.WEST : sin > 0 ? Direction.SOUTH : Direction.NORTH;
        impact = new WaterfallEffects.Impact(new BlockPos(x0 + best / deep, sea + 1, z0 + best % deep),
                (int) Math.clamp(Math.round(to - from), 1, 13), site.lip() - sea, way);
    }

    // --- telling about it ---

    String describe() {
        return String.format(Locale.ROOT, "coral fall at %.0f %d %.0f: %d high, %d ledges, lip %.0f wide, brook %d long, %s lagoon of %d, %d of coral, mostly %s",
                site.x(), site.lip(), site.z(), site.lip() - sea, ledges, 2 * lipHalf, brook, barred ? "barred" : "open", area, CoralReef.living(this),
                CoralReef.NAMES[CoralReef.most(colours)]);
    }

    /** Where to stand to see all of it: a position, yaw and pitch. */
    String view(int which) {
        double turn = which == 1 ? 0.75 : which == 2 ? -0.75 : 0;
        int drop = site.lip() - sea;
        double away = which == 3 ? 4 : middleV + across * (which == 0 ? 0.95 : 0.8) + Math.max(0, drop - 9);
        double angle = site.way() + turn;
        double x = site.x() + Math.cos(angle) * away;
        double z = site.z() + Math.sin(angle) * away;
        double y = which == 3 ? sea + 42 : Math.max(sea + 13, site.lip() + 5);
        double aimX = site.x() + cos * middleV * (which == 3 ? 1 : 0.45);
        double aimZ = site.z() + sin * middleV * (which == 3 ? 1 : 0.45);
        double yaw = Math.toDegrees(Math.atan2(-(aimX - x), aimZ - z));
        double pitch = Math.toDegrees(Math.atan2(y + 1.6 - sea - 1 - (which == 3 ? 0 : 0.45 * drop), Math.hypot(aimX - x, aimZ - z)));
        return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", x, y, z, yaw, pitch);
    }

    static boolean same(CoralLagoon a, CoralLagoon b) {
        return a == b || a != null && b != null && a.x0 == b.x0 && a.z0 == b.z0 && a.deep == b.deep && Arrays.equals(a.level, b.level)
                && Arrays.equals(a.bed, b.bed) && Arrays.equals(a.low, b.low) && Arrays.equals(a.high, b.high) && a.reef.equals(b.reef);
    }
}
