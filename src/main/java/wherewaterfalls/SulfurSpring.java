package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import wherewaterfalls.CoralFalls.Land;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * One sulfur spring, worked out from the land for every column it touches: a hot pool on a slope, and below it a fan of
 * pools like shells that lie over one another, each held by a crust it built itself and running over into the next.
 *
 * <p>How many pools there are, how wide and how high they lie follows from the slope: on gentle ground they are wide with
 * low steps, on a steep hillside small with falls between them. All of its water stands still or runs one step down, so the
 * game finds every block of it in the state it would come to by itself.
 */
final class SulfurSpring {
    /** What a column has no water, and no limit for its ground, by. */
    static final int NONE = Integer.MIN_VALUE;
    /** How far around its pools the ground is stained. */
    static final int AROUND = 22;
    /** How far around them it is shaped. */
    private static final int SHAPED = 9;
    /** How much a pool may be dug into the land above it, and stand out of the land below it. */
    private static final double DUG = 5.5;
    private static final double BUILT = 3.4;
    private static final int LEAST_WATER = 200;
    private static final int LEAST_POOLS = 5;
    /** Water that runs over a rim one block high: on the rim itself, and over the pool below. */
    static final byte RIM = 1;
    static final byte SHEET = 2;
    /** What a column belongs to that is no pool's: the land, or a geyser. */
    private static final short LAND = -1;
    private static final short GEYSER = -2;

    private static final long FAN_SALT = 1;
    private static final long EDGE_SALT = 2;
    private static final long BED_SALT = 3;
    private static final long SHORE_SALT = 4;
    private static final long STAIN_SALT = 5;
    private static final long GEYSER_SALT = 6;
    private static final long OPEN_SALT = 100;
    private static final long POOL_SALT = 1000;

    /**
     * Where one may be.
     *
     * @param x     the hottest pool
     * @param way   the way down the slope, in radians from +x towards +z
     * @param steep how much the land falls there, in blocks a block
     */
    record Site(double x, double z, double way, double steep) {}

    /**
     * A pool.
     *
     * @param level its surface
     * @param cool  how far it lies from the hottest one: 0 there, and about 1 at the end of the fan
     */
    record Pool(double x, double z, double radius, int level, double cool) {}

    final Site site;
    final long seed;
    /** What marks it among others in the debug commands. */
    final long key;
    int x0;
    int z0;
    int wide;
    int deep;
    /** The land before it was made. */
    int[] natural;
    /** The surface of the still water in a column, or {@link #NONE}, and the solid block under it. */
    int[] level;
    int[] bed;
    /** The highest water that falls into a column from beside it, or {@link #NONE}. */
    int[] spill;
    /** Where water runs over a rim one block high: {@link #RIM}, {@link #SHEET} or 0. */
    byte[] film;
    /** How high the ground of a dry column has to stand at least and may stand at most. */
    int[] low;
    int[] high;
    /** The pool of a column, water and rim, or one of the marks for what is none. */
    short[] of;
    /** How far a column lies from the nearest pool. */
    float[] off;
    /** How far the ground is from being hot: 0 at the source, over 1 where the land is as it was. */
    float[] stain;
    final List<Pool> pools = new ArrayList<>();
    /** Columns whose bed gives off gas, and those of the geysers. */
    final List<Integer> vents = new ArrayList<>();
    final List<Integer> geysers = new ArrayList<>();
    final SulfurSpringRock look;
    int area;
    /** Falls between pools of two blocks and more, by columns, and rims that water runs over. */
    int falling;
    int running;
    /** Why it can't be here, or null. */
    final String fault;

    private final double cos;
    private final double sin;
    private final double length;
    private final double broad;
    private final double ring;
    private final double cools;
    private int lowest = Integer.MAX_VALUE;
    private int highest = NONE;

    SulfurSpring(Land land, Site site, long seed) {
        this.site = site;
        this.seed = seed;
        key = WatercourseTerrain.key((int) Math.floor(site.x), (int) Math.floor(site.z));
        cos = Math.cos(site.way);
        sin = Math.sin(site.way);
        var random = new SplittableRandom(seed);
        double size = 0.6 * random.nextDouble() + 0.4 * random.nextDouble();
        length = 20 + 28 * size;
        broad = length * (0.42 + 0.26 * random.nextDouble());
        ring = 9 + 6 * random.nextDouble();
        cools = 0.17 + 0.2 * random.nextDouble();
        look = new SulfurSpringRock(land.terrain, site, random.split());
        fault = make(land, size, random);
    }

    private String make(Land land, double size, SplittableRandom random) {
        spread(land, size, random);
        if (pools.size() < LEAST_POOLS) return "few pools";
        frame(land);
        while (true) {
            share();
            rims();
            int odd = tower();
            if (odd < 0) break;
            pools.remove(odd);
            if (pools.size() < LEAST_POOLS) return "few pools";
            Arrays.fill(of, LAND);
            Arrays.fill(level, NONE);
        }
        overflow(random.split(), 0.4 + 0.45 * random.nextDouble());
        floor(2.4 + 1.6 * random.nextDouble());
        shape();
        distance();
        String hollow = hollow(land);
        if (hollow != null) return hollow;
        geysers(random.split());
        stains();
        vents(random.split());
        return wrong(land.terrain.seaLevel());
    }

    // --- the pools ---

    /** How far out in the fan below the source a place lies: 0 in its middle, 1 at its edge. */
    private double fan(double u, double v) {
        double across = broad * (0.5 + 0.75 * Math.clamp(v / length, 0, 1));
        return Math.hypot(u / across, (v - 0.42 * length) / (0.62 * length)) * (1 + 0.24 * noise(FAN_SALT, u / 11, v / 11));
    }

    /** Lays pools over the slope as close as they fit, wide where it is gentle and small where it is steep. */
    private void spread(Land land, double size, SplittableRandom random) {
        double step = 1.05 + 0.75 * random.nextDouble();
        double widest = 5.4 + 3.2 * random.nextDouble();
        double close = 0.74 + 0.12 * random.nextDouble();
        // Where the land hardly falls, what the water leaves behind has raised it.
        double raised = Math.max(0, 2.9 - 9.5 * site.steep) * (0.75 + 0.4 * random.nextDouble());
        int most = 12 + (int) (30 * size);
        for (int k = 0; k < 1500 && pools.size() < most; k++) {
            double u = k == 0 ? 0 : (2 * random.nextDouble() - 1) * broad * 1.3;
            double v = k == 0 ? 0 : (1.2 * random.nextDouble() - 0.08) * length;
            double wish = random.nextDouble();
            double thin = random.nextDouble();
            double m = k == 0 ? 0 : fan(u, v);
            if (m > 1.08 || thin < 0.75 * (m - 0.55)) continue;
            double x = site.x - sin * u + cos * v;
            double z = site.z + cos * u + sin * v;
            double falls = Math.max(0.04, 0.6 * (land.at(x - 6 * cos, z - 6 * sin) - land.at(x + 6 * cos, z + 6 * sin)) / 12 + 0.4 * site.steep);
            double radius = Math.clamp(step / falls, 2.3, widest) * (k == 0 ? 1.12 : (0.6 + 0.62 * wish) * (1 - 0.22 * m * m));
            radius = Math.max(radius, k == 0 ? 3.2 : 2.3);
            double cool = Math.hypot(0.8 * u, v) / length;
            Pool pool = null;
            for (int smaller = 0; smaller < 4 && pool == null && radius >= 2.2; smaller++, radius *= 0.82) {
                pool = pool(land, x, z, radius, cool, raised);
            }
            if (pool == null) {
                if (k == 0) return;
                continue;
            }
            boolean free = true;
            for (Pool other : pools) {
                // The source stays whole, and nothing lies above it.
                double down = cos * (other.x - x) + sin * (other.z - z);
                double aside = -sin * (other.x - x) + cos * (other.z - z);
                // Down the slope they overlap more than side by side, and lie like shells.
                if (Math.hypot(aside, 1.28 * down) < close * (other.radius + pool.radius) || other.cool == 0 && pool.level >= other.level) free = false;
            }
            if (free) pools.add(pool);
        }
    }

    private Pool pool(Land land, double x, double z, double radius, double cool, double raised) {
        double sum = 2 * land.at(x, z);
        double least = Double.MAX_VALUE;
        double most = -Double.MAX_VALUE;
        for (int k = 0; k < 8; k++) {
            double c = Math.cos(k * Math.PI / 4) * radius;
            double s = Math.sin(k * Math.PI / 4) * radius;
            sum += land.at(x + 0.55 * c, z + 0.55 * s);
            double edge = land.at(x + c, z + s);
            least = Math.min(least, edge);
            most = Math.max(most, edge);
        }
        int at = (int) Math.round(sum / 10 + raised * Math.max(0, 1 - cool));
        if (most - at > DUG || at - least > BUILT || at <= land.terrain.seaLevel()) return null;
        return new Pool(x, z, radius, at, cool);
    }

    // --- columns ---

    /** Makes room for all pools and what lies around them, and reads the land there. */
    private void frame(Land land) {
        double minX = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (Pool pool : pools) {
            minX = Math.min(minX, pool.x - 1.25 * pool.radius);
            maxX = Math.max(maxX, pool.x + 1.25 * pool.radius);
            minZ = Math.min(minZ, pool.z - 1.25 * pool.radius);
            maxZ = Math.max(maxZ, pool.z + 1.25 * pool.radius);
        }
        x0 = (int) Math.floor(minX) - AROUND - 1;
        z0 = (int) Math.floor(minZ) - AROUND - 1;
        wide = (int) Math.ceil(maxX) + AROUND + 2 - x0;
        deep = (int) Math.ceil(maxZ) + AROUND + 2 - z0;
        int columns = wide * deep;
        natural = new int[columns];
        level = new int[columns];
        bed = new int[columns];
        spill = new int[columns];
        film = new byte[columns];
        low = new int[columns];
        high = new int[columns];
        of = new short[columns];
        off = new float[columns];
        stain = new float[columns];
        Arrays.fill(level, NONE);
        Arrays.fill(spill, NONE);
        Arrays.fill(low, NONE);
        Arrays.fill(high, Integer.MAX_VALUE);
        Arrays.fill(of, LAND);
        Arrays.fill(off, 100);
        for (int c = 0; c < columns; c++) natural[c] = (int) Math.round(land.at(x(c), z(c)));
    }

    int x(int c) {
        return x0 + c / deep;
    }

    int z(int c) {
        return z0 + c % deep;
    }

    int index(int x, int z) {
        int a = x - x0;
        int b = z - z0;
        return a < 0 || b < 0 || a >= wide || b >= deep ? -1 : a * deep + b;
    }

    int beside(int c, int[] side) {
        return index(x(c) + side[0], z(c) + side[1]);
    }

    boolean wet(int c) {
        return level[c] != NONE;
    }

    /** The surface of the pool a column belongs to, whether it is water there or rim. */
    private int surface(int c) {
        return pools.get(of[c]).level;
    }

    /** The highest water of a column, running or still, or {@link #NONE}. */
    int top(int c) {
        if (film[c] == RIM) return low[c] + 1;
        return Math.max(film[c] == SHEET ? level[c] + 1 : level[c], spill[c]);
    }

    /** The ground it leaves a column with, or its bed. */
    int ground(int c) {
        return wet(c) ? bed[c] : Math.max(low[c], Math.min(natural[c], high[c]));
    }

    /** Whether it moves the ground of a column or lays water there. */
    boolean changed(int c) {
        return wet(c) || of[c] != LAND || low[c] > natural[c] || high[c] < natural[c];
    }

    /** Whether it makes anything of a column, if only its colour. */
    boolean touched(int c) {
        return changed(c) || stain[c] < SulfurSpringRock.LAST;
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
        return Math.min(natural[c], ground(c)) - 4;
    }

    /** The heights between which all of its water lies. */
    int bottom() {
        return lowest;
    }

    int top() {
        return highest;
    }

    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return x0 <= maxX && minX < x0 + wide && z0 <= maxZ && minZ < z0 + deep;
    }

    boolean within(int x, int z, int size) {
        return x0 >= x && z0 >= z && x0 + wide <= x + size && z0 + deep <= z + size;
    }

    double u(int c) {
        return -sin * (x(c) + 0.5 - site.x) + cos * (z(c) + 0.5 - site.z);
    }

    double v(int c) {
        return cos * (x(c) + 0.5 - site.x) + sin * (z(c) + 0.5 - site.z);
    }

    private double noise(long salt, double x, double z) {
        return WatercourseBanks.noise(seed + salt, x, z);
    }

    double noise(long salt, int c, double scale) {
        return WatercourseBanks.noise(seed + salt, x(c) / scale, z(c) / scale);
    }

    // --- water ---

    /** Gives every column to the highest pool that reaches it, so that the lower ones lie under its edge like shells. */
    private void share() {
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < pools.size(); i++) order.add(i);
        order.sort((a, b) -> pools.get(a).level != pools.get(b).level ? pools.get(b).level - pools.get(a).level : a - b);
        for (int i : order) {
            Pool pool = pools.get(i);
            int reach = (int) Math.ceil(1.25 * pool.radius);
            for (int x = (int) pool.x - reach; x <= pool.x + reach; x++) {
                for (int z = (int) pool.z - reach; z <= pool.z + reach; z++) {
                    int c = index(x, z);
                    if (c < 0 || of[c] != LAND) continue;
                    double dx = x + 0.5 - pool.x;
                    double dz = z + 0.5 - pool.z;
                    double away = Math.hypot(dx, dz);
                    double uneven = away < 0.8 ? 0 : noise(POOL_SALT + i, dx / away * 1.7 + 9, dz / away * 1.7 + 9);
                    if (away / pool.radius * (1 + 0.17 * uneven) + 0.09 * noise(EDGE_SALT, c, 2.8) < 1) of[c] = (short) i;
                }
            }
        }
    }

    /** Whether two pools of one height run together instead of being parted by a rim. */
    private boolean joined(int a, int b) {
        return (WatercoursePlanner.mix(seed + POOL_SALT, Math.min(a, b), Math.max(a, b)) >>> 1) % 100 < 50;
    }

    /** Stands a rim wherever a pool has lower ground or a lower pool beside it, and fills the rest of it with water. */
    private void rims() {
        for (int c = 0; c < level.length; c++) {
            if (of[c] < 0) continue;
            int at = surface(c);
            boolean rim = false;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (of[n] == LAND) rim |= natural[n] < at;
                else if (of[n] != of[c]) rim |= surface(n) < at || surface(n) == at && of[c] < of[n] && !joined(of[c], of[n]);
            }
            if (!rim) level[c] = at;
        }
        // What is left of a pool under the edges of others may be too little to be one.
        boolean[] seen = new boolean[level.length];
        int[] queue = new int[level.length];
        for (int c = 0; c < level.length; c++) {
            if (!wet(c) || seen[c]) continue;
            int count = flood(c, seen, queue);
            if (count < 7) for (int i = 0; i < count; i++) level[queue[i]] = NONE;
        }
    }

    /** The pool that stands out most as a little water on a high block, or -1. The source always stays. */
    private int tower() {
        int[] water = new int[pools.size()];
        int[] drop = new int[pools.size()];
        for (int c = 0; c < level.length; c++) {
            if (of[c] < 0) continue;
            if (wet(c)) {
                water[of[c]]++;
                continue;
            }
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                drop[of[c]] = Math.max(drop[of[c]], surface(c) - (of[n] == LAND ? natural[n] : surface(n)));
            }
        }
        int odd = -1;
        double most = 0;
        for (int i = 1; i < water.length; i++) {
            double out = water[i] == 0 ? 9 : drop[i] - 1.6 - water[i] / 9.0;
            if (out <= most) continue;
            most = out;
            odd = i;
        }
        return odd;
    }

    /** Finds all still water that hangs together with a column. */
    private int flood(int c, boolean[] seen, int[] queue) {
        int count = 1;
        queue[0] = c;
        seen[c] = true;
        for (int i = 0; i < count; i++) {
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(queue[i], side);
                if (n < 0 || seen[n] || level[n] != level[c]) continue;
                seen[n] = true;
                queue[count++] = n;
            }
        }
        return count;
    }

    /** Opens the rims in some places, so that water runs over into the pools below. */
    private void overflow(SplittableRandom random, double share) {
        // Falls first: they stand in the way of rims that water only runs over.
        for (boolean falls : new boolean[]{true, false}) {
            for (int i = 0; i < pools.size(); i++) {
                double much = 0.42 - share - 0.25 * (random.nextDouble() - 0.5);
                int best = -1;
                double most = -9;
                boolean any = false;
                for (int c = 0; c < level.length; c++) {
                    if (of[c] != i || wet(c) || !opens(c, falls)) continue;
                    double worth = noise(OPEN_SALT + i, c, 3.1);
                    if (worth > most) {
                        most = worth;
                        best = c;
                    }
                    if (worth > much) {
                        open(c, falls);
                        any = true;
                    }
                }
                if (!any && best >= 0) open(best, falls);
            }
        }
    }

    /** Whether water on this rim would run into lower pools beside it, all of them deep enough below it or all one step, and nowhere else. */
    private boolean opens(int c, boolean falls) {
        int at = surface(c);
        int fed = 0;
        int lower = 0;
        for (int[] side : CoralFalls.SIDES) {
            int n = beside(c, side);
            if (of[n] == LAND) {
                if (natural[n] < at) return false;
                continue;
            }
            int there = surface(n);
            if (wet(n) && there == at) fed++;
            if (there >= at) continue;
            if (!wet(n) || falls != at - there >= 2) return false;
            lower++;
        }
        return lower > 0 && (falls ? fed > 0 : fed == 1);
    }

    private void open(int c, boolean falls) {
        int at = surface(c);
        if (falls) level[c] = at;
        else film[c] = RIM;
        for (int[] side : CoralFalls.SIDES) {
            int n = beside(c, side);
            if (of[n] == LAND || surface(n) >= at) continue;
            if (falls) spill[n] = Math.max(spill[n], at);
            else if (spill[n] == NONE) film[n] = SHEET;
        }
        if (falls) falling++;
        else running++;
    }

    /** Works out how deep the water stands everywhere. */
    private void floor(double most) {
        float[] in = new float[level.length];
        for (int c = 0; c < in.length; c++) in[c] = wet(c) ? 50 : 0;
        for (int c = deep + 1; c < in.length; c++) if (in[c] > 0) in[c] = nearer(in, c, -1, -deep, -deep - 1, -deep + 1);
        for (int c = in.length - deep - 2; c >= 0; c--) if (in[c] > 0) in[c] = nearer(in, c, 1, deep, deep + 1, deep - 1);
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            area++;
            boolean lip = false;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                lip |= wet(n) && level[n] < level[c];
            }
            Pool pool = pools.get(of[c]);
            double down = 0.85 + Math.min(pool.cool == 0 ? most : 0.55 * most, 0.52 * (in[c] - 0.6)) + 0.45 * noise(BED_SALT, c, 3.6);
            bed[c] = level[c] - (lip ? 1 : (int) Math.clamp(Math.round(down), 1, 4));
            lowest = Math.min(lowest, bed[c]);
            highest = Math.max(highest, top(c));
        }
    }

    private static float nearer(float[] in, int c, int beside, int row, int a, int b) {
        return Math.min(in[c], Math.min(Math.min(in[c + beside], in[c + row]) + 1, Math.min(in[c + a], in[c + b]) + 1.41F));
    }

    // --- the ground around it ---

    private interface Reached {
        void at(int column, double dx, double dz, double away);
    }

    /** Tells of every column of the land within a distance of one. */
    private void around(int c, int reach, Reached reached) {
        int a = c / deep;
        int b = c % deep;
        for (int i = Math.max(0, a - reach); i <= Math.min(wide - 1, a + reach); i++) {
            for (int j = Math.max(0, b - reach); j <= Math.min(deep - 1, b + reach); j++) {
                int n = i * deep + j;
                if (of[n] != LAND) continue;
                double away = Math.sqrt((i - a) * (i - a) + (j - b) * (j - b));
                if (away <= reach) reached.at(n, i - a, j - b, away);
            }
        }
    }

    private boolean atEdge(int c) {
        for (int[] side : CoralFalls.SIDES) if (of[beside(c, side)] == LAND) return true;
        return false;
    }

    /** Lets the ground fall away from the pools in small steps below them, and rise from them above. */
    private void shape() {
        for (int c = 0; c < level.length; c++) {
            if (of[c] < 0) continue;
            int at = surface(c);
            if (!wet(c)) low[c] = high[c] = film[c] == RIM ? at - 1 : at;
            if (!atEdge(c)) continue;
            around(c, SHAPED, (n, dx, dz, away) -> {
                double past = away - 1;
                double uneven = noise(SHORE_SALT, n, 4.2);
                low[n] = Math.max(low[n], at - (int) Math.max(0, Math.round(0.35 + 0.8 * past + 0.06 * past * past + 0.8 * uneven)));
                high[n] = Math.min(high[n], at + (int) Math.max(0, Math.round(0.3 + (0.62 * past + 0.09 * past * past) * (1 + 0.4 * noise(SHORE_SALT + 1, n, 6)))));
            });
        }
        // Whatever stands beside water holds it.
        for (int c = 0; c < level.length; c++) {
            if (!wet(c) && film[c] != RIM) continue;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (of[n] == LAND) low[n] = Math.max(low[n], surface(c));
            }
        }
        for (int c = 0; c < level.length; c++) if (high[c] < low[c]) high[c] = low[c];
        // No single blocks stick out of the ground there, and no single ones are missing.
        for (int c = 0; c < level.length; c++) {
            if (wet(c) || film[c] != 0 || low[c] == NONE) continue;
            int least = Integer.MAX_VALUE;
            int most = NONE;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (n < 0) continue;
                int there = wet(n) ? level[n] : ground(n);
                least = Math.min(least, there);
                most = Math.max(most, there);
            }
            if (ground(c) < least) low[c] = high[c] = least;
            else if (of[c] == LAND && ground(c) > most && low[c] <= most) high[c] = most;
        }
    }

    /** Measures how far everything lies from the pools; what ran out of them reaches further down the slope. */
    private void distance() {
        double drawn = Math.clamp(0.25 + site.steep, 0.3, 0.6);
        for (int c = 0; c < level.length; c++) {
            if (of[c] < 0) continue;
            off[c] = 0;
            int at = c;
            if (atEdge(c)) around(c, AROUND, (n, dx, dz, away) -> {
                double along = cos * dx + sin * dz;
                double aside = -sin * dx + cos * dz;
                if (along > 0) along *= 1 - drawn;
                // The colours don't climb cliffs.
                int up = ground(n) - surface(at);
                off[n] = Math.min(off[n], (float) Math.sqrt(along * along + aside * aside + (up > 0 ? 0.8 : 0.1) * up * up));
            });
        }
    }

    /** Whether water of the land or a hollow lies where this one would be, or it would heap up ground on a cliff. */
    private String hollow(Land land) {
        int heaped = 0;
        for (int c = 0; c < level.length; c++) {
            if (!changed(c)) continue;
            if ((x(c) & 3) == 0 && (z(c) & 3) == 0 && land.terrain.water(x(c), z(c))) return "water";
            int more = (wet(c) ? level[c] : ground(c)) - natural[c];
            if (more > 6) return "cliff";
            heaped += Math.max(0, more - 1);
        }
        return heaped > 60 + 0.8 * area ? "heaped" : null;
    }

    /** Puts a geyser or two on low mounds beside the hotter pools of some springs. */
    private void geysers(SplittableRandom random) {
        double draw = random.nextDouble();
        int wanted = draw < 0.45 ? 0 : draw < 0.85 ? 1 : 2;
        for (int k = 0; k < wanted; k++) {
            int best = -1;
            double most = 0;
            for (int c = 0; c < level.length; c++) {
                if (of[c] != LAND || off[c] < 4 || off[c] > 9 || changed(c)) continue;
                double hot = Math.hypot(u(c), v(c)) / length;
                if (hot > 0.75) continue;
                double worth = 1 + noise(GEYSER_SALT + k, c, 5) - 0.6 * hot;
                if (worth <= most || !even(c)) continue;
                most = worth;
                best = c;
            }
            if (best < 0) return;
            int c = best;
            int at = natural[c] + 1;
            around(c, 5, (n, dx, dz, away) -> {
                int stands = at - (int) Math.max(0, Math.round(0.95 * (away - 1.45) + 0.4 * noise(SHORE_SALT, n, 3)));
                low[n] = Math.max(low[n], away < 1.5 ? at : stands);
                high[n] = Math.max(low[n], away < 1.5 ? at : high[n]);
                off[n] = Math.min(off[n], (float) (0.8 * away));
            });
            off[c] = 0;
            of[c] = GEYSER;
            level[c] = at;
            bed[c] = at - 2;
            lowest = Math.min(lowest, bed[c]);
            highest = Math.max(highest, at);
            geysers.add(c);
        }
    }

    /** Whether the ground around a column is nearly flat and none of a geyser's. */
    private boolean even(int c) {
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                int n = index(x(c) + dx, z(c) + dz);
                if (n < 0 || of[n] != LAND || Math.abs(natural[n] - natural[c]) > 1 || changed(n)) return false;
            }
        }
        return true;
    }

    /** Works out where the ground still is as hot as at the source, and where it has cooled down. */
    private void stains() {
        for (int c = 0; c < level.length; c++) {
            if (off[c] > AROUND) {
                stain[c] = 9;
                continue;
            }
            double cool = Math.min(1.15, Math.hypot(0.8 * u(c), Math.max(v(c), -0.6 * v(c))) / length);
            stain[c] = (float) (cools * cool + 0.95 * off[c] / ring + (0.17 * noise(STAIN_SALT, c, 9) + 0.07 * noise(STAIN_SALT + 1, c, 3.4))
                    * Math.min(1, 0.45 + off[c] / 5));
        }
    }

    /** Gas rises in the middle of the hottest pool, and in some springs of another hot one, away from where one would walk. */
    private void vents(SplittableRandom random) {
        boolean second = random.nextDouble() < 0.4;
        for (int i = 0; i < pools.size() && vents.size() < (second ? 2 : 1); i++) {
            if (pools.get(i).cool > 0.55) continue;
            int best = -1;
            double most = 2.2;
            for (int c = 0; c < level.length; c++) {
                if (of[c] != i || !wet(c)) continue;
                double in = inside(c);
                if (in <= most) continue;
                most = in;
                best = c;
            }
            if (best >= 0) vents.add(best);
        }
    }

    /** How far a column lies inside its water. */
    private double inside(int c) {
        for (double away = 1; away < 9; away += 0.5) {
            for (int k = 0; k < 16; k++) {
                int n = index((int) Math.floor(x(c) + 0.5 + away * Math.cos(k * Math.PI / 8)), (int) Math.floor(z(c) + 0.5 + away * Math.sin(k * Math.PI / 8)));
                if (n < 0 || level[n] != level[c]) return away;
            }
        }
        return 9;
    }

    /** What is wrong with the water, or null. */
    private String wrong(int sea) {
        if (area < LEAST_WATER) return "small";
        if (falling + running < 3) return "dry";
        for (int c = 0; c < level.length; c++) {
            if (!wet(c) && film[c] == 0) continue;
            int a = c / deep;
            int b = c % deep;
            if (a < 2 || b < 2 || a >= wide - 2 || b >= deep - 2) return "outside";
            if (natural[c] <= sea) return "low";
            if (of[c] == GEYSER) {
                for (int[] side : CoralFalls.SIDES) if (ground(beside(c, side)) < level[c]) return "not held by a geyser";
                continue;
            }
            int at = surface(c);
            int sources = 0;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (film[n] == RIM && surface(n) == at) continue;
                if (wet(n)) {
                    if (level[n] == at) sources++;
                    else if (level[n] == at - 1 && film[c] != RIM) return "one step";
                    else if (level[n] < at - 1 && (film[c] == RIM || bed[c] != at - 1)) return "deep lip";
                } else if (ground(n) < at && film[n] != RIM) return "not held";
                else if (film[n] == RIM && surface(n) < at) return "over a rim";
            }
            if (film[c] == RIM && sources != 1) return "rim fills";
        }
        return null;
    }

    // --- telling about it ---

    String describe() {
        int least = pools.stream().mapToInt(Pool::level).min().orElse(0);
        return String.format(Locale.ROOT, "sulfur spring at %.0f %d %.0f: %d pools over %d blocks of height, %d water, %d falling, %d running over, %d geysers, slope %.2f, %s",
                site.x, pools.getFirst().level, site.z, pools.size(), pools.getFirst().level - least, area, falling, running, geysers.size(), site.steep,
                look.describe());
    }

    /** Where to stand to see it: a position, yaw and pitch. From below, from both sides, from above, and from the ground. */
    String view(int which) {
        double turn = which == 1 ? 0.95 : which == 2 ? -0.95 : 0;
        double mid = 0.42 * length;
        int least = pools.stream().mapToInt(Pool::level).min().orElse(0);
        int first = pools.getFirst().level;
        double x;
        double z;
        double y;
        double aimX = site.x + cos * mid;
        double aimZ = site.z + sin * mid;
        double aimY = (first + least) / 2.0;
        if (which == 4) {
            // Beside the lowest pools, looking up.
            x = site.x + cos * (length + 6);
            z = site.z + sin * (length + 6);
            int c = index((int) Math.floor(x), (int) Math.floor(z));
            y = Math.max(c < 0 ? least : wet(c) ? level[c] : ground(c), least - 4) + 3;
        } else {
            double away = which == 3 ? 6 : 0.6 * length + 12;
            x = aimX + Math.cos(site.way + turn) * away;
            z = aimZ + Math.sin(site.way + turn) * away;
            y = which == 3 ? first + 34 : first + 9;
        }
        double yaw = Math.toDegrees(Math.atan2(-(aimX - x), aimZ - z));
        double pitch = Math.toDegrees(Math.atan2(y + 1.6 - aimY, Math.hypot(aimX - x, aimZ - z)));
        return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", x, y, z, yaw, pitch);
    }

    /** How many views {@link #view} knows. */
    static final int VIEWS = 5;

    static boolean same(SulfurSpring a, SulfurSpring b) {
        return a == b || a != null && b != null && a.x0 == b.x0 && a.z0 == b.z0 && a.deep == b.deep && Arrays.equals(a.level, b.level)
                && Arrays.equals(a.bed, b.bed) && Arrays.equals(a.low, b.low) && Arrays.equals(a.high, b.high) && Arrays.equals(a.film, b.film)
                && Arrays.equals(a.stain, b.stain) && a.vents.equals(b.vents) && a.geysers.equals(b.geysers);
    }
}
