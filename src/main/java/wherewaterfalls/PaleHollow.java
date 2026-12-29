package wherewaterfalls;

import wherewaterfalls.PaleFalls.Site;

import java.util.Arrays;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * One pale garden fall, worked out from the land for every column it touches: a brook that rises a little way behind an edge,
 * the thin curtain it drops in, rock that hangs over around it, and the still pool in the bay below.
 *
 * <p>All of its water stands still in steps of two blocks or more, each held by the ground around it, and falls from one step to
 * the next. So the game finds every block of it in the state it would come to by itself.
 */
final class PaleHollow {
    /** What a column has no water, no roof over it and no limit for its ground, by. */
    static final int NONE = Integer.MIN_VALUE;
    /** How far around its water a place shapes the ground, and dresses it. */
    static final int AROUND = 13;
    private static final int BESIDE = 7;
    private static final int LEAST_POOL = 55;
    /** The most columns that may have to be filled up to hold the pool, for each ten of its columns. */
    private static final double DAM = 1.2;

    private static final long EDGE_SALT = 1;
    private static final long LIP_SALT = 3;
    private static final long SHORE_SALT = 6;
    private static final long STEP_SALT = 7;
    private static final long UNDER_SALT = 8;
    private static final long STONE_SALT = 9;

    final Site site;
    final long seed;
    /** What marks it among others, and which of two that lie close to each other is made. */
    final long key;
    final long rank;
    final int x0;
    final int z0;
    final int wide;
    final int deep;
    /** The surface of the pool. */
    final int pool;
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
    /** The lowest and the highest block of air under rock that hangs over, or {@link #NONE}. */
    final int[] under;
    final int[] roof;
    /** The lowest and the highest block of a mossy stone that reaches out over the pool, or {@link #NONE}. */
    final int[] stone;
    final int[] stoneTop;
    /** How far a dry column lies from its water, and any from the pool itself and from the foot of the fall. */
    final float[] off;
    final float[] shore;
    final float[] fall;
    /** Half the length of the pool along the edge, and across. */
    final double along;
    final double across;
    int brook;
    int area;
    int curtain;
    int stones;
    /** Why it can't lie here, or null. */
    final String fault;

    final double cos;
    final double sin;
    private final double middleU;
    private final double middleV;
    /** Half the width of the lip. */
    final double lipHalf;
    private PaleGrove grove;

    /** Tells whether a place belongs to the garden. */
    interface Place {
        boolean in(int x, int y, int z);
    }

    PaleHollow(CoralFalls.Land land, Site site, long seed) {
        this.site = site;
        this.seed = seed;
        key = WatercourseTerrain.key((int) Math.floor(site.x()), (int) Math.floor(site.z()));
        rank = WatercoursePlanner.mix(seed, 1, 1) >>> 1;
        pool = site.pool();
        cos = Math.cos(site.way());
        sin = Math.sin(site.way());
        var random = new SplittableRandom(seed);
        int drop = site.drop();
        across = 0.5 * site.reach() * (0.9 + 0.25 * random.nextDouble());
        along = across * (0.95 + 0.65 * random.nextDouble());
        lipHalf = 2.5 + 1.6 * random.nextDouble() + 0.1 * drop * random.nextDouble();
        middleU = (random.nextDouble() - 0.5) * 0.8 * Math.max(0, along - lipHalf);
        middleV = across - 1;

        Brook way = brook(land, random.split());
        double minX = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (int k = 0; k < 24; k++) {
            double u = middleU + 1.35 * along * Math.cos(k * Math.PI / 12);
            double v = middleV + 1.35 * across * Math.sin(k * Math.PI / 12);
            minX = Math.min(minX, site.x() - sin * u + cos * v);
            maxX = Math.max(maxX, site.x() - sin * u + cos * v);
            minZ = Math.min(minZ, site.z() + cos * u + sin * v);
            maxZ = Math.max(maxZ, site.z() + cos * u + sin * v);
        }
        for (int k = 0; k < way.count; k++) {
            minX = Math.min(minX, way.x[k] - 5);
            maxX = Math.max(maxX, way.x[k] + 5);
            minZ = Math.min(minZ, way.z[k] - 5);
            maxZ = Math.max(maxZ, way.z[k] + 5);
        }
        x0 = (int) Math.floor(minX) - AROUND - 1;
        z0 = (int) Math.floor(minZ) - AROUND - 1;
        wide = (int) Math.ceil(maxX) + AROUND + 2 - x0;
        deep = (int) Math.ceil(maxZ) + AROUND + 2 - z0;
        int columns = wide * deep;
        natural = new int[columns];
        level = filled(columns, NONE);
        bed = new int[columns];
        spill = filled(columns, NONE);
        low = filled(columns, NONE);
        high = filled(columns, Integer.MAX_VALUE);
        under = filled(columns, NONE);
        roof = filled(columns, NONE);
        stone = filled(columns, NONE);
        stoneTop = filled(columns, NONE);
        off = new float[columns];
        shore = new float[columns];
        fall = new float[columns];
        Arrays.fill(off, 100);
        Arrays.fill(shore, 100);
        fault = make(land, way, random);
    }

    private static int[] filled(int count, int with) {
        int[] all = new int[count];
        Arrays.fill(all, with);
        return all;
    }

    private String make(CoralFalls.Land land, Brook way, SplittableRandom random) {
        if (way.count < 5) return "no brook";
        if (Math.max(Math.abs(x0 - site.x()), Math.abs(z0 - site.z())) > PaleFalls.REACH
                || Math.max(x0 + wide - site.x(), z0 + deep - site.z()) > PaleFalls.REACH) return "far";
        boolean[] lake = read(land);
        run(way);
        lip();
        lie();
        String broken = join();
        if (broken != null) return broken;
        stones(random.split());
        floor(2.6 + 1.6 * random.nextDouble());
        shores();
        for (int c = 0; c < lake.length; c++) if (lake[c] && (changed(c) || off[c] < 4)) return "other water";
        broken = wrong();
        if (broken != null) return broken;
        hollow(1.0 + 1.3 * random.nextDouble());
        return null;
    }

    // --- the brook ---

    /** The way of the brook from the lip back to where it rises. */
    private static final class Brook {
        final double[] x = new double[64];
        final double[] z = new double[64];
        final int[] level = new int[64];
        final double[] half = new double[64];
        int count;
    }

    private Brook brook(CoralFalls.Land land, SplittableRandom random) {
        var brook = new Brook();
        double x = site.x() - 0.5 * cos;
        double z = site.z() - 0.5 * sin;
        double back = site.way() + Math.PI;
        double heading = back;
        int at = site.lip();
        int wanted = 9 + (int) (27 * random.nextDouble());
        double narrow = 0.9 + 0.5 * random.nextDouble();
        long bend = random.nextLong();
        int since = 0;
        for (int k = 0; k < wanted; k++) {
            brook.x[k] = x;
            brook.z[k] = z;
            brook.level[k] = at;
            brook.half[k] = narrow + 0.35 * WatercourseBanks.noise(bend + 1, k / 5.0, 0.5) + Math.max(0, lipHalf - narrow) * Math.exp(-k * k / 20.0);
            brook.count = k + 1;
            since++;
            // It bends on its own, and keeps to land that is about as high as it is.
            double lean = 2.6 * WatercourseBanks.noise(bend, k / 7.0, 0.5);
            double least = Double.MAX_VALUE;
            double turn = 0;
            for (int t = -2; t <= 2; t++) {
                double angle = heading + 0.17 * t;
                double ground = land.at(x + 5 * Math.cos(angle), z + 5 * Math.sin(angle)) - at - 1;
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
            if (lowest < at - 0.4 || lowest > at + 7) break;
            int rise = (int) Math.floor(ahead) - at;
            if (k < 4 || since < 5 || rise < 2) continue;
            at += Math.min(rise, 2 + random.nextInt(2));
            since = 0;
        }
        // The water rises in a small pool.
        int last = brook.count - 1;
        double head = 2 + 1.8 * random.nextDouble();
        for (; head > 1.6; head -= 0.4) {
            boolean held = true;
            for (int k = 0; k < 8; k++) {
                held &= land.at(brook.x[last] + (head + 1) * Math.cos(k * Math.PI / 4), brook.z[last] + (head + 1) * Math.sin(k * Math.PI / 4))
                        >= brook.level[last] - 0.6;
            }
            if (held) break;
        }
        brook.half[last] = Math.max(brook.half[last], head);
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

    int x(int c) {
        return x0 + c / deep;
    }

    int z(int c) {
        return z0 + c % deep;
    }

    boolean wet(int c) {
        return level[c] != NONE;
    }

    /** The ground it leaves a column with, or its bed. */
    int ground(int c) {
        return wet(c) ? bed[c] : Math.max(low[c], Math.min(natural[c], high[c]));
    }

    /** Whether it makes anything of a column. */
    boolean changed(int c) {
        return wet(c) || low[c] > natural[c] || high[c] < natural[c] || under[c] != NONE;
    }

    /** Whether a column it changes lies beside one that it leaves alone. */
    boolean edge(int c) {
        for (int[] side : PaleFalls.SIDES) {
            int n = beside(c, side);
            if (n < 0 || !changed(n)) return true;
        }
        return false;
    }

    /** The lowest block of a column that it may change. */
    int lowest(int c) {
        return Math.min(Math.min(natural[c], ground(c)), under[c] == NONE ? Integer.MAX_VALUE : under[c]) - 3;
    }

    /** The heights between which all of its water lies. */
    int bottom() {
        return pool - 6;
    }

    int top() {
        return topmost;
    }

    private int topmost;

    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return x0 <= maxX && minX < x0 + wide && z0 <= maxZ && minZ < z0 + deep;
    }

    /** How much of it lies in a kind of land, from 0 to 1. */
    double share(Place place) {
        int in = 0;
        int all = 0;
        for (int c = 0; c < level.length; c++) {
            if ((x(c) & 3) != 0 || (z(c) & 3) != 0 || off[c] > 8) continue;
            all++;
            if (place.in(x(c), wet(c) ? level[c] : ground(c), z(c))) in++;
            // Outside the garden the water is as blue as anywhere.
            else if (wet(c) || shore[c] < 4) return 0;
        }
        return all == 0 ? 0 : (double) in / all;
    }

    double u(int c) {
        return -sin * (x(c) + 0.5 - site.x()) + cos * (z(c) + 0.5 - site.z());
    }

    double v(int c) {
        return cos * (x(c) + 0.5 - site.x()) + sin * (z(c) + 0.5 - site.z());
    }

    double noise(long salt, int c, double scale) {
        return WatercourseBanks.noise(seed + salt, x(c) / scale, z(c) / scale);
    }

    /** The trees, the moss that hangs, and the wood that lies there. */
    synchronized PaleGrove grove() {
        if (grove == null) grove = new PaleGrove(this);
        return grove;
    }

    /** Reads the land, and tells where other water stands in it. */
    private boolean[] read(CoralFalls.Land land) {
        boolean[] lake = new boolean[natural.length];
        for (int c = 0; c < natural.length; c++) {
            natural[c] = (int) Math.round(land.at(x(c), z(c)));
            if (((x(c) | z(c)) & 3) == 0 && land.terrain.water(x(c), z(c))) spread(c, 4, (n, away) -> lake[n] = true);
        }
        return lake;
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
                    double in = Math.hypot(x + 0.5 - brook.x[k], z + 0.5 - brook.z[k]) - brook.half[k] + 0.35 * noise(EDGE_SALT, c, 2.7);
                    if (in >= 0 || level[c] != NONE && in >= nearest[c]) continue;
                    nearest[c] = in;
                    level[c] = brook.level[k];
                }
            }
            topmost = Math.max(topmost, brook.level[k]);
        }
    }

    /** How far a column lies before the lip, whose line wavers a little. */
    double past(int c) {
        return v(c) + 0.9 * noise(LIP_SALT, c, 5.5) + 0.35 * noise(LIP_SALT + 1, c, 2.1);
    }

    /** Lays the lip, all of it as high as the brook, so that the water goes over in one even sheet. */
    private void lip() {
        for (int c = 0; c < level.length; c++) {
            double past = past(c);
            if (past < -1.9 || past >= 0 || Math.abs(u(c)) >= lipHalf + 0.4 * noise(LIP_SALT + 2, c, 3)) continue;
            level[c] = site.lip();
        }
    }

    /** Lays the pool, whose outline gives way to low land, which couldn't hold it, and to the foot of the slope. */
    private void lie() {
        double footX = site.x() + cos;
        double footZ = site.z() + sin;
        for (int c = 0; c < level.length; c++) {
            double u = u(c);
            double v = v(c);
            double past = past(c);
            fall[c] = (float) Math.hypot(x(c) + 0.5 - footX, z(c) + 0.5 - footZ);
            if (past < 0 || level[c] != NONE) continue;
            double m = Math.hypot((u - middleU) / along, (v - middleV) / across);
            m *= 1 + 0.22 * noise(EDGE_SALT + 30, c, 9) + 0.12 * noise(EDGE_SALT + 31, c, 4);
            boolean basin = past < 4 && Math.abs(u) < lipHalf + 1.3 + 0.2 * past;
            // The rock on both sides of the fall stands a little further out than its lip.
            double beside = Math.abs(u) - lipHalf;
            if (!basin && beside > 0 && past < 1.4 + 1.2 * noise(EDGE_SALT + 32, c, 3.4)) m = Math.max(m, 1.01);
            if (!basin) m += 0.16 * Math.max(0, pool - natural[c]) + 0.02 * Math.max(0, natural[c] - pool - 3);
            if (basin || m < 1) level[c] = pool;
        }
    }

    /** Dries up water that has no way to the foot of the fall, and tells what is wrong when too little is left. */
    private String join() {
        int foot = -1;
        for (int c = 0; c < level.length; c++) if (level[c] == pool && past(c) >= 0 && (foot < 0 || fall[c] < fall[foot])) foot = c;
        if (foot < 0) return "no pool";
        boolean[] seen = new boolean[level.length];
        int[] queue = new int[level.length];
        int count = 1;
        queue[0] = foot;
        seen[foot] = true;
        for (int i = 0; i < count; i++) {
            for (int[] side : PaleFalls.SIDES) {
                int n = beside(queue[i], side);
                if (n < 0 || seen[n] || level[n] != pool || past(n) < 0) continue;
                seen[n] = true;
                queue[count++] = n;
            }
        }
        for (int c = 0; c < level.length; c++) if (level[c] == pool && past(c) >= 0 && !seen[c]) level[c] = NONE;
        area = count;
        return area < LEAST_POOL ? "small" : null;
    }

    /**
     * Sets a few mossy stones into the lip that reach out over the pool, further than the water falls. The water parts around them
     * and runs down behind what hangs from them.
     */
    private void stones(SplittableRandom random) {
        int wanted = (int) (0.45 + (0.55 * lipHalf - 0.3) * random.nextDouble());
        double[] at = new double[wanted];
        for (int i = 0; i < wanted; i++) {
            at[i] = 2 * lipHalf * ((i + 0.25 + 0.5 * random.nextDouble()) / wanted) - lipHalf;
            double far = 1.5 + 1.3 * random.nextDouble();
            double broad = 0.5 + 0.25 * random.nextDouble();
            double head = 0.9 + 0.7 * random.nextDouble();
            double lean = 0.5 * (random.nextDouble() - 0.5);
            boolean high = random.nextDouble() < 0.5;
            boolean rooted = false;
            for (int pass = 0; pass < 2; pass++) {
                for (int c = 0; c < level.length; c++) {
                    double past = past(c);
                    if (past < -1.3 || past >= far) continue;
                    double aside = Math.abs(u(c) - at[i] - lean * past);
                    if (past < 0) {
                        // Its root in the lip, which stays dry.
                        if (pass == 1 || aside >= broad || level[c] != site.lip()) continue;
                        level[c] = NONE;
                        low[c] = site.lip() + (high && past < -0.3 ? 1 : 0);
                        this.high[c] = low[c];
                        rooted = true;
                        continue;
                    }
                    if (level[c] != pool || pass == 0) continue;
                    boolean out = past >= 1;
                    if (aside >= (out ? head : broad)) continue;
                    // Its head may only spread where no water comes down.
                    if (aside >= broad && lands(c)) continue;
                    stone[c] = out ? site.lip() : site.lip() - 1;
                    stoneTop[c] = site.lip();
                }
            }
            if (rooted) stones++;
        }
        // Whatever doesn't hang together with a root goes again.
        boolean[] held = new boolean[level.length];
        for (int round = 0; round < 4; round++) {
            for (int c = 0; c < level.length; c++) {
                if (stone[c] == NONE || held[c]) continue;
                for (int[] side : PaleFalls.SIDES) {
                    int n = beside(c, side);
                    held[c] |= n >= 0 && (held[n] || !wet(n) && low[n] >= site.lip() && past(n) < 0);
                }
            }
        }
        for (int c = 0; c < level.length; c++) {
            if (stone[c] == NONE || held[c]) continue;
            stone[c] = NONE;
            stoneTop[c] = NONE;
        }
    }

    /** Whether water comes down into a column of the pool. */
    private boolean lands(int c) {
        for (int[] side : PaleFalls.SIDES) {
            int n = beside(c, side);
            if (n >= 0 && wet(n) && level[n] > level[c]) return true;
        }
        return false;
    }

    /** Works out how deep the water stands everywhere. */
    private void floor(double most) {
        float[] in = new float[level.length];
        Arrays.fill(in, 20);
        for (int c = 0; c < level.length; c++) {
            if (wet(c)) continue;
            boolean shore = false;
            for (int[] side : PaleFalls.SIDES) {
                int n = beside(c, side);
                shore |= n >= 0 && wet(n);
            }
            if (shore) spread(c, 8, (n, away) -> in[n] = Math.min(in[n], away));
        }
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            double shore = in[c] - 0.9;
            if (level[c] != pool || past(c) < 0) {
                boolean lip = false;
                for (int[] side : PaleFalls.SIDES) {
                    int n = beside(c, side);
                    lip |= n >= 0 && wet(n) && level[n] < level[c];
                }
                bed[c] = level[c] - (lip || shore < 0.9 ? 1 : 2);
                continue;
            }
            double down = 1 + Math.clamp(0.85 * (shore + 0.4), 0, most) + 0.8 * noise(EDGE_SALT + 40, c, 5) * Math.min(1, shore / 2);
            down += 0.8 * Math.exp(-fall[c] * fall[c] / 14);
            bed[c] = pool - Math.clamp(Math.round(down), 1, 5);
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
                if (n >= 0 && !wet(n)) return true;
            }
        }
        return false;
    }

    /** Shapes the ground around the water: held beside it, and rising from it as steeply as the land there does. */
    private void shores() {
        for (int c = 0; c < level.length; c++) {
            if (!wet(c) || !shore(c)) continue;
            int at = level[c];
            if (at == pool && past(c) >= 0) {
                spread(c, AROUND, (n, away) -> {
                    shore[n] = Math.min(shore[n], away);
                    off[n] = Math.min(off[n], away);
                });
                continue;
            }
            spread(c, BESIDE, (n, away) -> {
                off[n] = Math.min(off[n], away);
                if (wet(n) || stone(n)) return;
                double past = Math.max(0, away - 1.5);
                double uneven = 1 + 0.35 * noise(SHORE_SALT, n, 6);
                low[n] = Math.max(low[n], at - (int) Math.floor(past == 0 ? 0 : 0.5 + (0.5 * past + 0.11 * past * past) * uneven));
                high[n] = Math.min(high[n], at + (int) Math.round(0.6 + (0.65 * past + 0.1 * past * past) * uneven));
            });
        }
        for (int c = 0; c < level.length; c++) {
            if (wet(c) || stone(c) || shore[c] >= AROUND) continue;
            if (shore[c] < 1.5) low[c] = Math.max(low[c], pool);
            // The land rises gently from the open side of the pool, and steeply where the water comes down.
            double steep = WatercourseBanks.fade(Math.clamp((natural[c] - pool - 5) / 9.0, 0, 1));
            steep = Math.max(steep, Math.clamp(1.75 - fall[c] / (4.5 + lipHalf), 0, 1) * Math.clamp((natural[c] - pool) / 3.0, 0, 1));
            double away = Math.max(0, shore[c] - 1 + (1.7 * noise(SHORE_SALT + 1, c, 7) + 0.35 * noise(SHORE_SALT + 2, c, 3.5)) * Math.min(1, shore[c] / 2));
            double up = (0.38 + 2.9 * steep * steep) * away + (0.045 + 0.1 * steep) * away * away;
            double step = 3 + 1.1 * noise(STEP_SALT, c, 13);
            double part = (up + 1.3 * noise(STEP_SALT + 1, c, 7)) / step;
            double ledge = step * (Math.floor(part) + WatercourseBanks.fade(Math.clamp((part - Math.floor(part) - 0.45) / 0.55, 0, 1)));
            up = Math.max(0, up + 0.7 * steep * (ledge - up));
            // Right beside the fall the rock stands as it was.
            if (steep > 0.9 && fall[c] < lipHalf + 3.5) up = Math.max(up, natural[c] - pool);
            high[c] = Math.min(high[c], pool + (int) Math.round(up + 0.3));
        }
        for (int c = 0; c < level.length; c++) if (high[c] < low[c]) high[c] = low[c];
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            for (int[] side : PaleFalls.SIDES) {
                int n = beside(c, side);
                if (n < 0 || !wet(n) || level[n] <= level[c] || stone[c] != NONE && stoneTop[c] >= level[n]) continue;
                spill[c] = Math.max(spill[c], level[n]);
            }
            if (spill[c] == site.lip()) curtain++;
        }
    }

    /** Whether a dry column is the root of a stone in the lip. */
    private boolean stone(int c) {
        return !wet(c) && low[c] == high[c] && low[c] >= site.lip() && past(c) < 0 && past(c) >= -1.3 && Math.abs(u(c)) < lipHalf + 1;
    }

    /** What is wrong with the water, or null. */
    private String wrong() {
        int dam = 0;
        int heaped = 0;
        int brookDam = 0;
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) {
                if (low[c] > natural[c] && low[c] > pool) heaped += low[c] - natural[c];
                continue;
            }
            int a = c / deep;
            int b = c % deep;
            if (a < 2 || b < 2 || a >= wide - 2 || b >= deep - 2) return "outside";
            for (int[] side : PaleFalls.SIDES) {
                int n = beside(c, side);
                if (wet(n)) {
                    if (level[n] == level[c] - 1) return "one step";
                    if (level[n] < level[c] && bed[c] != level[c] - 1) return "deep lip";
                } else {
                    if (ground(n) < level[c]) return "not held";
                    if (ground(n) - natural[n] > 1) {
                        if (level[c] == pool) dam += ground(n) - natural[n] - 1;
                        else brookDam++;
                    }
                }
            }
        }
        if (dam > DAM * area / 10) return "dam " + dam;
        if (brookDam > 5 + 0.15 * brook) return "brook dam " + brookDam;
        if (heaped > 40 + 5 * site.drop()) return "heaped " + heaped;
        return curtain < 4 ? "dry" : null;
    }

    /**
     * Washes the rock out under the edge, so that it hangs over around the pool and moss can hang from it. A hollow has its floor at the
     * water, is deepest in the middle of its height, and leaves the rock that holds the water above whole.
     */
    private void hollow(double most) {
        // From the water outwards, so that none is shut in.
        Integer[] order = java.util.stream.IntStream.range(0, level.length)
                .filter(c -> shore[c] < 5 && (!wet(c) || level[c] != pool)).boxed().toArray(Integer[]::new);
        Arrays.sort(order, java.util.Comparator.comparingDouble((Integer c) -> shore[c]).thenComparingInt(c -> c));
        for (int c : order) {
            int top = wet(c) ? bed[c] - 2 : ground(c) - 2;
            for (int[] side : PaleFalls.SIDES) {
                int n = beside(c, side);
                if (n >= 0 && wet(n) && level[n] > pool) top = Math.min(top, bed[n] - 2);
            }
            int bottom = pool + 1;
            if (top - bottom < 1) continue;
            double deepest = most * (0.75 + 0.75 * noise(UNDER_SALT, c, 6.5)) + 1.6 * Math.clamp(1.6 - fall[c] / (lipHalf + 2.5), 0, 1);
            double into = shore[c] - 0.75 + 0.25 * noise(UNDER_SALT + 1, c, 2.2);
            int from = NONE;
            int to = NONE;
            for (int y = bottom; y <= top; y++) {
                double t = (y - pool + 0.4) / (top - pool + 1.2);
                if (deepest * Math.pow(Math.sin(Math.PI * Math.pow(t, 0.85)), 0.6) <= into) {
                    if (from != NONE) break;
                    continue;
                }
                if (from == NONE) from = y;
                to = y;
            }
            if (from == NONE || to - from < 1) continue;
            boolean open = false;
            for (int[] side : PaleFalls.SIDES) {
                int n = beside(c, side);
                if (n < 0) continue;
                if (wet(n) && level[n] == pool && past(n) >= 0) open = true;
                else if (under[n] != NONE && under[n] < to && roof[n] > from) open = true;
            }
            if (!open) continue;
            under[c] = from;
            roof[c] = to;
        }
    }

    // --- telling about it ---

    String describe() {
        return String.format(Locale.ROOT, "pale garden fall at %.0f %d %.0f: %d high, curtain of %d, %d stones, brook %d long, pool of %d",
                site.x(), site.lip(), site.z(), site.drop(), curtain, stones, brook, area);
    }

    /** Where to stand to see all of it: a position, yaw and pitch. */
    String view(int which) {
        double turn = which == 1 ? 0.75 : which == 2 ? -0.75 : 0;
        double away = which == 3 ? middleV + across + 14 : middleV + across - (which == 0 ? 0.5 : 2.5);
        double angle = site.way() + turn;
        double x = site.x() + Math.cos(angle) * away;
        double z = site.z() + Math.sin(angle) * away;
        double y = which == 3 ? site.lip() + 9 : pool + 1.5;
        double yaw = Math.toDegrees(Math.atan2(-(site.x() - x), site.z() - z));
        double pitch = Math.toDegrees(Math.atan2(y + 1.6 - pool - (which == 3 ? 0.5 : 0.55) * site.drop(), away));
        return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", x, y, z, yaw, pitch);
    }

    static boolean same(PaleHollow a, PaleHollow b) {
        return a == b || a != null && b != null && a.x0 == b.x0 && a.z0 == b.z0 && a.deep == b.deep && Arrays.equals(a.level, b.level)
                && Arrays.equals(a.bed, b.bed) && Arrays.equals(a.low, b.low) && Arrays.equals(a.high, b.high) && Arrays.equals(a.under, b.under)
                && Arrays.equals(a.roof, b.roof) && Arrays.equals(a.stone, b.stone) && a.grove().blocks.equals(b.grove().blocks);
    }
}
