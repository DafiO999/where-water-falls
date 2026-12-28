package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.Int2ByteOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import wherewaterfalls.CoralFalls.Land;
import wherewaterfalls.WetlandFalls.Kind;
import wherewaterfalls.WetlandFalls.Site;

import java.util.Arrays;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * One fall in a swamp, worked out from the land for every column it touches: broad pools that follow the ground up from the
 * standing water, each held by roots and mud, with water slipping over the edge between them into the next. How many
 * pools there are and how high the steps between them is what the land gives, and nothing is ever raised for a fall.
 *
 * <p>Water stands still in every pool. A step of a single block would turn the water running down it into still water
 * wherever two blocks of the pool above meet over one of the pool below, so roots stand in all such corners.
 */
final class WetlandSteps {
    /** What a column has no water, and no limit for its ground, by. */
    static final int NONE = Integer.MIN_VALUE;
    /** The side of the land that is looked at, and how far ahead of the foot its middle lies. */
    private static final int WIDE = 100;
    private static final int AHEAD = 27;
    /** How far around the water the ground is shaped and dressed. */
    static final int AROUND = 8;
    /** The highest step. */
    static final int HIGHEST = 3;
    private static final int LONGEST = 76;

    private static final long EDGE_SALT = 1;
    private static final long LIP_SALT = 3;
    private static final long BANK_SALT = 5;
    private static final long ROOT_SALT = 7;
    private static final long ISLAND_SALT = 9;
    private static final long BED_SALT = 11;
    private static final long SHORE_SALT = 13;

    final Site site;
    final Kind kind;
    final long seed;
    /** What marks it among others in the debug commands. */
    final long key;
    final int x0;
    final int z0;
    /** The ground that is really changed or dressed. */
    int minX = Integer.MAX_VALUE;
    int minZ = Integer.MAX_VALUE;
    int maxX = Integer.MIN_VALUE;
    int maxZ = Integer.MIN_VALUE;
    /** The surface of the swamp's own water. */
    final int sea;
    /** The land before it was made, and the same smoothed out. */
    final int[] natural = new int[WIDE * WIDE];
    private final float[] smooth = new float[WIDE * WIDE];
    /** The surface of the water it makes in a column, or {@link #NONE}, and the solid block under it. */
    final int[] level = new int[WIDE * WIDE];
    final int[] bed = new int[WIDE * WIDE];
    /** Water that slips into a column from the pool beside it, or {@link #NONE}. */
    final int[] spill = new int[WIDE * WIDE];
    /** How high the ground of any other column has to stand at least and may stand at most. */
    final int[] low = new int[WIDE * WIDE];
    final int[] high = new int[WIDE * WIDE];
    /** Columns of a pool whose surface is a root, at the edge over the next pool. */
    final boolean[] root = new boolean[WIDE * WIDE];
    /** Banks of mud in and between the pools. */
    final boolean[] bank = new boolean[WIDE * WIDE];
    /** How far a dry column lies from the water, a wet one from dry ground, and any from the nearest step. */
    final float[] off = new float[WIDE * WIDE];
    final float[] in = new float[WIDE * WIDE];
    final float[] lip = new float[WIDE * WIDE];
    /** Roots, wood and plants, by {@link #key(int, int)}. */
    final Int2ByteOpenHashMap growth = new Int2ByteOpenHashMap();
    /** The surface of each pool, the lowest first, and how many columns of water it has. */
    int[] pools = new int[0];
    int[] areas = new int[0];
    int falling;
    /** Where water lands, for its sound and the frogs around it, or null. */
    WaterfallEffects.Impact impact;
    /** Why it can't be here, or null. */
    final String fault;

    private final double broad;

    /** @param width how broad it is of what it would like to be */
    WetlandSteps(Land land, Site site, long seed, double width) {
        this.site = site;
        this.seed = seed;
        kind = site.kind();
        key = WatercourseTerrain.key(site.x(), site.z());
        sea = land.terrain.seaLevel() - 1;
        x0 = site.x() + (int) Math.round(AHEAD * Math.cos(site.way())) - WIDE / 2;
        z0 = site.z() + (int) Math.round(AHEAD * Math.sin(site.way())) - WIDE / 2;
        var random = new SplittableRandom(seed);
        broad = width * (6.6 + 5.6 * random.nextDouble());
        Arrays.fill(level, NONE);
        Arrays.fill(spill, NONE);
        Arrays.fill(low, NONE);
        Arrays.fill(high, Integer.MAX_VALUE);
        Arrays.fill(off, 100);
        Arrays.fill(in, 100);
        Arrays.fill(lip, 100);
        fault = make(land, random);
    }

    private String make(Land land, SplittableRandom random) {
        read(land);
        Way way = way(land, random.split());
        if (way.count < 12) return "short";
        if (!steps(way, random.split())) return "flat";
        lay(way);
        trim();
        open();
        trim();
        islands();
        trim();
        String broken = join();
        if (broken != null) return broken;
        banks();
        trim();
        broken = join();
        if (broken != null) return broken;
        lips();
        depths();
        shores();
        broken = wrong();
        if (broken != null) return broken;
        for (int c = 0; c < level.length; c++) {
            if (natural[c] < sea && (changed(c) || off[c] < 3) && !water(land, c)) return "hollow";
        }
        if (strays(land)) return "elsewhere";
        bounds();
        landing();
        WetlandGrowth.grow(this, random.split());
        return null;
    }

    // --- the land ---

    private void read(Land land) {
        double[] rough = new double[natural.length];
        for (int c = 0; c < natural.length; c++) {
            double here = land.at(x0 + c / WIDE, z0 + c % WIDE);
            natural[c] = (int) Math.round(here);
            rough[c] = Math.clamp(here, sea - 3, sea + 14);
        }
        // Averaged along one side and then along the other, twice.
        double[] other = new double[rough.length];
        for (int pass = 0; pass < 2; pass++) {
            average(rough, other, WIDE, 1);
            average(other, rough, 1, WIDE);
        }
        for (int c = 0; c < rough.length; c++) smooth[c] = (float) rough[c];
    }

    private static void average(double[] from, double[] to, int next, int line) {
        int around = 3;
        for (int l = 0; l < WIDE; l++) {
            for (int i = 0; i < WIDE; i++) {
                double sum = 0;
                int count = 0;
                for (int k = Math.max(0, i - around); k <= Math.min(WIDE - 1, i + around); k++) {
                    sum += from[l * line + k * next];
                    count++;
                }
                to[l * line + i * next] = sum / count;
            }
        }
    }

    private double smooth(double x, double z) {
        int a = Math.clamp((int) Math.floor(x) - x0, 0, WIDE - 1);
        int b = Math.clamp((int) Math.floor(z) - z0, 0, WIDE - 1);
        return smooth[a * WIDE + b];
    }

    /** Whether ground under the height of the swamp's water really has that water over it. */
    private boolean water(Land land, int c) {
        return land.sea(x0 + c / WIDE, z0 + c % WIDE) || natural[c] == sea - 1;
    }

    /** Whether more than a little of its water lies outside the swamp, where water has another color. */
    private boolean strays(Land land) {
        int seen = 0;
        int out = 0;
        for (int c = 0; c < level.length; c++) {
            if (!wet(c) || (x(c) & 3) != 0 || (z(c) & 3) != 0) continue;
            seen++;
            if (WetlandFalls.kind(land.terrain.biome(x(c), sea, z(c))) != kind) out++;
        }
        return out > 0.05 * seen;
    }

    // --- the way up ---

    /** The way from the standing water up to where the water comes from. */
    private static final class Way {
        final double[] x = new double[LONGEST];
        final double[] z = new double[LONGEST];
        final double[] ground = new double[LONGEST];
        final int[] level = new int[LONGEST];
        final double[] half = new double[LONGEST];
        int count;
    }

    private Way way(Land land, SplittableRandom random) {
        var way = new Way();
        double x = site.x() + 0.5;
        double z = site.z() + 0.5;
        double heading = site.way();
        int wanted = 34 + random.nextInt(LONGEST - 34);
        long bend = random.nextLong();
        double top = 0;
        for (int k = 0; k < wanted; k++) {
            double here = smooth(x, z);
            if (k > 10 && here < top - 0.8 || here > sea + 10) break;
            top = Math.max(top, here);
            // It ends some way before the edge of the swamp, where the water takes another color.
            if (WetlandFalls.kind(land.terrain.biome((int) Math.floor(x + 5 * Math.cos(heading)), sea, (int) Math.floor(z + 5 * Math.sin(heading)))) == null) break;
            way.x[k] = x;
            way.z[k] = z;
            way.ground[k] = here;
            way.count = k + 1;
            // It turns to where the land rises gently, and bends a little by itself.
            double lean = 2.2 * WatercourseBanks.noise(bend, k / 9.0, 0.5);
            double least = Double.MAX_VALUE;
            double turn = 0;
            for (int t = -2; t <= 2; t++) {
                double angle = heading + 0.16 * t;
                double gain = Math.clamp(smooth(x + 7 * Math.cos(angle), z + 7 * Math.sin(angle)) - here, -2, 1.6);
                double aside = Math.IEEEremainder(angle - site.way(), 2 * Math.PI);
                double cost = -1.2 * gain + 0.3 * Math.abs(t - lean) + 0.4 * aside * aside;
                if (cost >= least) continue;
                least = cost;
                turn = 0.16 * t;
            }
            heading += turn;
            // A hillside is where the water comes out of the ground.
            if (smooth(x + 4 * Math.cos(heading), z + 4 * Math.sin(heading)) - here > 3) break;
            x += Math.cos(heading);
            z += Math.sin(heading);
        }
        return way;
    }

    /** Divides the way into pools, each as high as the ground ahead of it allows, and returns whether there is a step at all. */
    private boolean steps(Way way, SplittableRandom random) {
        int last = way.count - 1;
        double[] ahead = new double[way.count];
        for (int k = last; k >= 0; k--) ahead[k] = k == last ? way.ground[k] : Math.min(ahead[k + 1], way.ground[k]);
        int at = sea;
        int since = 0;
        int least = 2;
        int want = want(random);
        int[] found = new int[16];
        int count = 1;
        found[0] = sea;
        for (int k = 0; k <= last; k++) {
            int up = (int) Math.floor(ahead[Math.min(last, k + 1)] + 0.35) - at;
            // The highest that is still to come.
            int left = (int) Math.floor(ahead[last] + 0.35) - at;
            if (since >= least && up >= 1 && k <= last - 4 && count < found.length && up >= Math.min(want, left)) {
                at += Math.min(up, want);
                found[count++] = at;
                since = 0;
                least = 5 + random.nextInt(7);
                want = want(random);
            }
            since++;
            way.level[k] = at;
        }
        if (count < 2) return false;
        pools = Arrays.copyOf(found, count);
        areas = new int[count];
        // Water spreads out in a pool and draws together a little where it slips on.
        long uneven = random.nextLong();
        for (int k = 0; k <= last; k++) {
            int from = k;
            int to = k;
            while (from > 0 && way.level[from - 1] == way.level[k]) from--;
            while (to < last && way.level[to + 1] == way.level[k]) to++;
            double middle = Math.sin(Math.PI * (k - from + 0.5) / (to - from + 1));
            way.half[k] = broad * (0.78 + 0.42 * middle + 0.28 * WatercourseBanks.noise(uneven, k / 9.0, 0.5));
            if (way.level[k] == sea) way.half[k] *= 1.15;
        }
        return true;
    }

    private static int want(SplittableRandom random) {
        double draw = random.nextDouble();
        return draw < 0.22 ? 1 : draw < 0.7 ? 2 : HIGHEST;
    }

    // --- columns ---

    int index(int x, int z) {
        int a = x - x0;
        int b = z - z0;
        return a < 0 || b < 0 || a >= WIDE || b >= WIDE ? -1 : a * WIDE + b;
    }

    int x(int c) {
        return x0 + c / WIDE;
    }

    int z(int c) {
        return z0 + c % WIDE;
    }

    int beside(int c, int[] side) {
        return index(x(c) + side[0], z(c) + side[1]);
    }

    static int key(int c, int y) {
        return c << 9 | y + 128;
    }

    int columns() {
        return level.length;
    }

    boolean wet(int c) {
        return level[c] != NONE;
    }

    /** The ground it leaves a column with, or its bed. */
    int ground(int c) {
        return wet(c) ? bed[c] : Math.max(low[c], Math.min(natural[c], high[c]));
    }

    /** Whether it makes anything of the ground of a column. */
    boolean changed(int c) {
        return wet(c) || low[c] > natural[c] || high[c] < natural[c] || bank[c];
    }

    /** Whether anything is done in a column at all. */
    boolean touched(int c) {
        return changed(c) || off[c] <= AROUND;
    }

    int lowest(int c) {
        return Math.min(natural[c], ground(c)) - 3;
    }

    int top() {
        return pools[pools.length - 1];
    }

    boolean covers(int fromX, int fromZ, int toX, int toZ) {
        return minX <= toX && fromX <= maxX && minZ <= toZ && fromZ <= maxZ;
    }

    boolean within(int x, int z, int size) {
        return minX >= x && minZ >= z && maxX < x + size && maxZ < z + size;
    }

    /** Whether a changed column lies within some blocks of a place. */
    boolean near(int x, int z, int reach) {
        for (int dx = -reach; dx <= reach; dx += 2) {
            for (int dz = -reach; dz <= reach; dz += 2) {
                int c = index(x + dx, z + dz);
                if (c >= 0 && changed(c)) return true;
            }
        }
        return false;
    }

    double noise(long salt, int c, double scale) {
        return WatercourseBanks.noise(seed + salt, x(c) / scale, z(c) / scale);
    }

    /** Noise of two sizes, whose hills are uneven patches about so many blocks across. */
    double patches(long salt, int c, double size) {
        return 0.68 * noise(salt, c, size) + 0.32 * noise(salt + 100, c, size * 0.45);
    }

    private interface Reached {
        void at(int column, float away);
    }

    /** Tells of every column within a distance of one. */
    private void spread(int c, int reach, Reached reached) {
        int a = c / WIDE;
        int b = c % WIDE;
        for (int i = Math.max(0, a - reach); i <= Math.min(WIDE - 1, a + reach); i++) {
            for (int j = Math.max(0, b - reach); j <= Math.min(WIDE - 1, b + reach); j++) {
                float away = (float) Math.sqrt((i - a) * (i - a) + (j - b) * (j - b));
                if (away <= reach) reached.at(i * WIDE + j, away);
            }
        }
    }

    // --- the pools ---

    /** Lays the pools along the way. Their edges follow the land: water stands further up where it is low. */
    private void lay(Way way) {
        for (int c = 0; c < level.length; c++) {
            int a = c / WIDE;
            int b = c % WIDE;
            if (a < 3 || b < 3 || a >= WIDE - 3 || b >= WIDE - 3) continue;
            double x = x(c) + 0.5;
            double z = z(c) + 0.5;
            double least = Double.MAX_VALUE;
            int k = 0;
            for (int i = 0; i < way.count; i++) {
                double far = (way.x[i] - x) * (way.x[i] - x) + (way.z[i] - z) * (way.z[i] - z);
                if (far >= least) continue;
                least = far;
                k = i;
            }
            double away = Math.sqrt(least);
            if (away > 2.2 * broad + 4) continue;
            double shift = 3.4 * Math.clamp(smooth[c] - way.ground[k], -1.8, 1.8) + 1.9 * noise(LIP_SALT, c, 4.6) + 0.8 * noise(LIP_SALT + 1, c, 2.1);
            int at = way.level[Math.clamp(Math.round(k + shift), 0, way.count - 1)];
            double out = away / way.half[k] * (1 + 0.26 * noise(EDGE_SALT, c, 11) + 0.15 * noise(EDGE_SALT + 1, c, 4.7));
            // It keeps to ground about as high as it is.
            out += 0.14 * Math.max(0, natural[c] - at - 1) + 0.34 * Math.max(0, at - natural[c]);
            if (out < 1 && natural[c] - at <= 5) level[c] = at;
        }
    }

    /** Lets a pool run over into the swamp's own water wherever it lies right beside it, instead of holding it with a dam. */
    private void open() {
        float[] beside = new float[level.length];
        Arrays.fill(beside, 100);
        for (int c = 0; c < level.length; c++) {
            if (!wet(c) || level[c] == sea || level[c] > sea + HIGHEST) continue;
            boolean shore = false;
            for (int[] side : CoralFalls.SIDES) shore |= !wet(beside(c, side));
            if (!shore) continue;
            spread(c, 5, (n, away) -> beside[n] = Math.min(beside[n], away));
        }
        for (int c = 0; c < level.length; c++) {
            int a = c / WIDE;
            int b = c % WIDE;
            if (wet(c) || natural[c] > sea || a < 3 || b < 3 || a >= WIDE - 3 || b >= WIDE - 3) continue;
            if (beside[c] < 2.6 + 1.3 * noise(EDGE_SALT + 2, c, 4)) level[c] = sea;
        }
    }

    /** Takes away what is too narrow to be a pool, and closes single gaps. */
    private void trim() {
        for (int pass = 0; pass < 4; pass++) {
            boolean calm = true;
            for (int c = WIDE; c < level.length - WIDE; c++) {
                int wet = 0;
                int same = 0;
                int lowest = Integer.MAX_VALUE;
                int highest = NONE;
                for (int[] side : CoralFalls.SIDES) {
                    int n = beside(c, side);
                    if (n < 0 || !wet(n)) continue;
                    wet++;
                    if (level[n] == level[c]) same++;
                    lowest = Math.min(lowest, level[n]);
                    highest = Math.max(highest, level[n]);
                }
                if (wet(c)) {
                    if (wet >= 2 && same >= 1 && level[c] - lowest <= HIGHEST) {
                        // A single tongue of one pool in another.
                        if (same == 1 && wet == 4 && lowest < level[c]) level[c] = lowest;
                        else continue;
                    } else level[c] = NONE;
                    calm = false;
                } else if (wet == 4 && lowest == highest && !bank[c]) {
                    level[c] = lowest;
                    calm = false;
                }
            }
            if (calm) break;
        }
    }

    /** Leaves low islands in broad water. */
    private void islands() {
        distances();
        for (int c = 0; c < level.length; c++) {
            if (!wet(c) || in[c] < 2.6 || lip[c] < 2.5) continue;
            if (patches(ISLAND_SALT, c, 6.5) < 0.47 - 0.03 * Math.min(4, in[c] - 2.6)) continue;
            bank[c] = true;
        }
        for (int c = 0; c < level.length; c++) if (bank[c]) dry(c, 1);
    }

    /** Turns a column of a pool into a bank just over its water. */
    private void dry(int c, int over) {
        int at = level[c];
        level[c] = NONE;
        bank[c] = true;
        low[c] = at;
        high[c] = at + over;
    }

    /** Lets banks of mud reach into the edges between the pools. */
    private void banks() {
        distances();
        boolean[] mud = new boolean[level.length];
        for (int c = 0; c < level.length; c++) {
            if (!wet(c) || lip[c] > 2.3) continue;
            // Towards the sides more of the edge is mud, so the water gathers in the middle.
            mud[c] = patches(BANK_SALT, c, 6) > 0.26 + 0.07 * Math.min(5, in[c]);
        }
        int[] up = new int[level.length];
        for (int c = 0; c < level.length; c++) {
            if (!mud[c]) continue;
            up[c] = level[c];
            // The mud between two pools stands as high as the water it holds.
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (wet(n)) up[c] = Math.max(up[c], level[n]);
            }
        }
        for (int c = 0; c < level.length; c++) {
            if (!mud[c]) continue;
            level[c] = up[c];
            dry(c, noise(BANK_SALT + 7, c, 3.5) > 0.35 ? 1 : 0);
        }
    }

    /** How far every column of a pool lies from dry ground and from the nearest step. */
    private void distances() {
        Arrays.fill(in, 100);
        Arrays.fill(lip, 100);
        for (int c = 0; c < level.length; c++) {
            boolean shore = false;
            boolean step = false;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (n < 0) continue;
                if (wet(c) && wet(n) && level[n] != level[c]) step = true;
                if (!wet(c) && wet(n)) shore = true;
            }
            if (shore) spread(c, 7, (n, away) -> in[n] = Math.min(in[n], away));
            if (step) spread(c, 9, (n, away) -> lip[n] = Math.min(lip[n], away));
        }
    }

    /** Keeps the water that hangs together with that at the foot, and tells what is wrong when too little is left. */
    private String join() {
        int foot = -1;
        double nearest = Double.MAX_VALUE;
        for (int c = 0; c < level.length; c++) {
            if (level[c] != sea) continue;
            double far = Math.hypot(x(c) - site.x(), z(c) - site.z());
            if (far >= nearest) continue;
            nearest = far;
            foot = c;
        }
        if (foot < 0) return "no foot";
        boolean[] seen = new boolean[level.length];
        int[] queue = new int[level.length];
        int count = 1;
        queue[0] = foot;
        seen[foot] = true;
        for (int i = 0; i < count; i++) {
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(queue[i], side);
                if (n < 0 || seen[n] || !wet(n)) continue;
                seen[n] = true;
                queue[count++] = n;
            }
        }
        Arrays.fill(areas, 0);
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            if (!seen[c]) level[c] = NONE;
            else for (int i = 0; i < pools.length; i++) if (pools[i] == level[c]) areas[i]++;
        }
        // Banks of water that is gone go too.
        boolean[] kept = new boolean[level.length];
        for (int c = 0; c < level.length; c++) if (wet(c)) spread(c, 3, (n, away) -> kept[n] = true);
        for (int c = 0; c < level.length; c++) {
            if (!bank[c] || kept[c]) continue;
            bank[c] = false;
            low[c] = NONE;
            high[c] = Integer.MAX_VALUE;
        }
        int held = 0;
        for (int i = 1; i < areas.length; i++) held += areas[i];
        return areas[0] < 30 ? "no water at the foot" : areas[1] < 25 || held < 60 ? "small" : null;
    }

    // --- the edges between them ---

    /** Whether a height over a pool is above all ground beside it, where vines hang from trees and not from a bank. */
    boolean beyond(int c, int y) {
        for (int[] side : CoralFalls.SIDES) {
            int n = beside(c, side);
            if (n >= 0 && y <= Math.max(ground(n), level[n])) return false;
        }
        return true;
    }

    /** Whether the water of a column is what runs over an edge beside it. */
    boolean feeds(int c) {
        for (int[] side : CoralFalls.SIDES) {
            int n = beside(c, side);
            if (n >= 0 && wet(n) && spills(c, n)) return true;
        }
        return false;
    }

    /** Whether water stands at the edge of a pool, over a lower one, with no root in its way. */
    private boolean spills(int from, int to) {
        return from >= 0 && wet(from) && !root[from] && level[from] > level[to];
    }

    /** Sets roots along the edges, in groups, and wherever water would stand still that is meant to run. */
    private void lips() {
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            boolean edge = false;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                edge |= wet(n) && level[n] < level[c];
            }
            root[c] = edge && patches(ROOT_SALT, c, 4.4) > 0.24;
        }
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            while (true) {
                int over = 0;
                int most = -1;
                double rooted = -9;
                for (int[] side : CoralFalls.SIDES) {
                    int n = beside(c, side);
                    if (!spills(n, c) || level[n] != level[c] + 1) continue;
                    over++;
                    // The one that spoils the most other places too goes first.
                    double worth = 2 * corners(n) + patches(ROOT_SALT, n, 4.4);
                    if (worth <= rooted) continue;
                    rooted = worth;
                    most = n;
                }
                if (over < 2) break;
                root[most] = true;
            }
        }
        // Water that lands on a root runs off it to all sides, so what would fall on one is held as well.
        for (boolean calm = false; !calm; ) {
            calm = true;
            for (int c = 0; c < level.length; c++) {
                if (!root[c]) continue;
                for (int[] side : CoralFalls.SIDES) {
                    int n = beside(c, side);
                    if (!spills(n, c)) continue;
                    root[n] = true;
                    calm = false;
                }
            }
        }
        falling = 0;
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            spill[c] = NONE;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (spills(n, c)) spill[c] = Math.max(spill[c], level[n]);
            }
            if (spill[c] != NONE) falling++;
        }
    }

    /** How many columns below an edge get water from two sides, this one among them. */
    private int corners(int c) {
        int corners = 0;
        for (int[] side : CoralFalls.SIDES) {
            int n = beside(c, side);
            if (n < 0 || !spills(c, n) || level[n] != level[c] - 1) continue;
            int over = 0;
            for (int[] other : CoralFalls.SIDES) {
                int m = beside(n, other);
                if (spills(m, n) && level[m] == level[n] + 1) over++;
            }
            if (over > 1) corners++;
        }
        return corners;
    }

    /** Works out how deep the water stands: shallow everywhere, and only a block over the edges. */
    private void depths() {
        distances();
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            boolean edge = false;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                edge |= wet(n) && level[n] < level[c];
            }
            double down = 1 + 0.42 * Math.max(0, in[c] - 1.2) + 0.7 * noise(BED_SALT, c, 5) * Math.min(1, in[c] / 3);
            if (level[c] == sea) down += 0.5;
            int deep = edge ? 1 : Math.clamp(Math.round(down), 1, level[c] == sea ? 4 : 3);
            bed[c] = level[c] - deep;
            // The swamp's own water stays as deep as it is.
            if (level[c] == sea && natural[c] < bed[c]) bed[c] = natural[c];
        }
    }

    // --- the ground around them ---

    private void shores() {
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            boolean shore = false;
            for (int i = -1; i <= 1; i++) {
                for (int j = -1; j <= 1; j++) {
                    int n = index(x(c) + i, z(c) + j);
                    shore |= n >= 0 && !wet(n);
                }
            }
            if (!shore) continue;
            int at = level[c];
            spread(c, AROUND, (n, away) -> {
                off[n] = Math.min(off[n], away);
                if (wet(n)) return;
                if (bank[n]) {
                    if (away < 1.5) low[n] = Math.max(low[n], at);
                    return;
                }
                double past = Math.max(0, away - 1.5);
                double uneven = 1 + 0.4 * noise(SHORE_SALT, n, 6);
                // The swamp's own water beside its lowest pool is left alone.
                if (at > sea) low[n] = Math.max(low[n], at - (int) Math.floor(past == 0 ? 0 : 0.5 + (0.42 * past + 0.07 * past * past) * uneven));
                else if (away < 1.5) low[n] = Math.max(low[n], sea);
                high[n] = Math.min(high[n], at + (int) Math.round(0.3 + (0.42 * past + 0.075 * past * past) * uneven));
            });
        }
        for (int c = 0; c < level.length; c++) if (high[c] < low[c]) high[c] = low[c];
    }

    /** How much ground it heaps up over the land. */
    int heaped() {
        int heaped = 0;
        for (int c = 0; c < level.length; c++) if (!wet(c)) heaped += Math.max(0, ground(c) - Math.max(natural[c], sea));
        return heaped;
    }

    /** What is wrong with the water, or null. */
    private String wrong() {
        int held = 0;
        int dam = 0;
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            int over = 0;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (n < 0) return "outside";
                if (wet(n)) {
                    if (level[n] < level[c] && bed[c] != level[c] - 1) return "deep edge";
                    if (level[c] - level[n] > HIGHEST) return "high step";
                    if (spills(n, c) && level[n] == level[c] + 1) over++;
                } else {
                    if (ground(n) < level[c]) return "not held";
                    if (level[c] == sea) continue;
                    held++;
                    if (ground(n) - Math.max(natural[n], sea) > 1) dam++;
                }
            }
            if (over > 1) return "corner";
        }
        if (dam > 4 + 0.08 * held) return "dam";
        if (heaped() > 24 + 0.28 * held) return "heaped";
        return falling < 9 ? "dry" : null;
    }

    private void bounds() {
        for (int c = 0; c < level.length; c++) {
            if (!touched(c)) continue;
            minX = Math.min(minX, x(c));
            maxX = Math.max(maxX, x(c));
            minZ = Math.min(minZ, z(c));
            maxZ = Math.max(maxZ, z(c));
        }
    }

    /** Finds the middle of the highest step for its sound and its frogs. */
    private void landing() {
        int best = -1;
        int most = 0;
        for (int c = 0; c < level.length; c++) {
            if (spill[c] == NONE) continue;
            int beside = 0;
            for (int i = -3; i <= 3; i++) {
                for (int j = -3; j <= 3; j++) {
                    int n = index(x(c) + i, z(c) + j);
                    if (n >= 0 && spill[n] == spill[c]) beside++;
                }
            }
            int worth = 8 * (spill[c] - level[c]) + beside;
            if (worth <= most) continue;
            most = worth;
            best = c;
        }
        if (best < 0) return;
        Direction way = Direction.NORTH;
        for (int[] side : CoralFalls.SIDES) {
            if (spills(beside(best, side), best)) way = Direction.getApproximateNearest(-side[0], 0, -side[1]);
        }
        impact = new WaterfallEffects.Impact(new BlockPos(x(best), level[best] + 1, z(best)), Math.min(5, 1 + most % 8), spill[best] - level[best], way);
    }

    // --- telling about it ---

    String describe() {
        StringBuilder heights = new StringBuilder();
        for (int i = pools.length - 1; i > 0; i--) heights.append(i < pools.length - 1 ? "+" : "").append(pools[i] - pools[i - 1]);
        int water = 0;
        for (int area : areas) water += area;
        return String.format(Locale.ROOT, "%s fall at %d %d %d: %s high, %d blocks of water, %d of them falling", kind == Kind.MANGROVE ? "mangrove" : "swamp",
                site.x(), top(), site.z(), heights, water, falling);
    }

    /** Where to stand to see all of it: a position, yaw and pitch. */
    String view(int which) {
        double aimX = impact.base().getX() + 0.5;
        double aimZ = impact.base().getZ() + 0.5;
        int at = level[index(impact.base().getX(), impact.base().getZ())];
        double away = which == 3 ? 3 : which == 4 ? 6 : 11;
        // Where one sees the step over open water.
        double best = 0;
        double most = -1;
        for (int i = 0; i < 24; i++) {
            double angle = i * Math.PI / 12;
            double open = 0;
            for (double far = 1; far <= away; far++) {
                int c = index((int) Math.floor(aimX + far * Math.cos(angle)), (int) Math.floor(aimZ + far * Math.sin(angle)));
                if (c < 0 || Math.max(ground(c), level[c]) > at || spill[c] != NONE) continue;
                open += wet(c) ? 1 : 0.6;
                for (int y = at + 1; y <= at + 4; y++) if (growth.get(key(c, y)) != 0) open -= far > away - 2 ? 3 : 0.7;
            }
            if (open <= most) continue;
            most = open;
            best = angle;
        }
        double angle = best + (which == 1 ? 0.6 : which == 2 ? -0.6 : 0);
        double x = aimX + Math.cos(angle) * away;
        double z = aimZ + Math.sin(angle) * away;
        double y = which == 3 ? at + 34 : which == 4 ? at + 1 : at + 2;
        double yaw = Math.toDegrees(Math.atan2(-(aimX - x), aimZ - z));
        double pitch = Math.toDegrees(Math.atan2(y + 0.6 - at, Math.hypot(aimX - x, aimZ - z)));
        return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", x, y, z, yaw, pitch);
    }

    static boolean same(WetlandSteps a, WetlandSteps b) {
        return a == b || a != null && b != null && a.x0 == b.x0 && a.z0 == b.z0 && a.kind == b.kind && Arrays.equals(a.level, b.level)
                && Arrays.equals(a.bed, b.bed) && Arrays.equals(a.low, b.low) && Arrays.equals(a.high, b.high) && Arrays.equals(a.root, b.root)
                && a.growth.equals(b.growth);
    }
}
