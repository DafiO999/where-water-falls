package wherewaterfalls;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import wherewaterfalls.CoralFalls.Land;
import wherewaterfalls.DryRivers.Spot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * One old river that has run dry, worked out from the land for every column it touches: a winding bed that begins somewhere
 * up the land, the lips it fell over with the empty pools below them, pools along the way, and the pan it ended in.
 *
 * <p>It follows the slope of the land and only ever cuts into it: nothing is heaped up. All of it is dry but for a puddle
 * now and then, which lies in a hollow of its own.
 */
final class DryRiver {
    static final int NONE = Integer.MIN_VALUE;
    /** How far from the bed its banks reach. */
    static final int AROUND = 17;
    /** How far its middle keeps from other water. */
    private static final int APART = 20;
    /** From how far out the banks close up to land that is higher still. */
    private static final double CLOSING = 10;
    /** The deepest a bed may be cut into land that rises before it, falls aside. */
    private static final double DEEPEST = 7;
    private static final int LEAST_LENGTH = 72;
    private static final int LEAST_BELOW = 30;
    /** The least and the most a river may have fallen at one lip to be worth it. */
    static final int LEAST_FALL = 5;
    private static final int MOST_FALL = 24;
    /** The thinnest rock left over a hollow. */
    private static final int ROOF = 2;

    private static final long EDGE_SALT = 1;
    private static final long BED_SALT = 5;
    private static final long LIP_SALT = 10;
    private static final long BANK_SALT = 15;
    private static final long POOL_SALT = 20;
    private static final long STREAK_SALT = 25;
    private static final long HOLLOW_SALT = 30;
    private static final long LAND_SALT = 35;
    /** From how far apart the kind of land is read. */
    private static final int CELL = 8;

    /** What the ground of a column is made of. */
    static final byte LAND = 0;
    static final byte LOOSE = 1;
    static final byte GRAVEL = 2;
    static final byte SILT = 3;
    static final byte MUD = 4;
    static final byte ROCK = 5;
    static final byte EARTH = 6;

    /**
     * A lip the river fell over.
     *
     * @param at    the last point of the course above it
     * @param above the height of the bed above it, and of that below
     * @param curve how far back into the rock its middle was worn
     * @param cave  how deep the hollow behind the curtain of water goes
     * @param wide  half the width of that hollow
     */
    record Lip(int at, double x, double z, double hx, double hz, int above, int below, double curve, double cave, double wide, boolean deep) {
        int drop() {
            return above - below;
        }
    }

    /**
     * An old pool.
     *
     * @param rim   how high its water stood
     * @param along half its length, and half its width
     * @param down  how deep it is
     * @param marks the heights at which water stood for long
     */
    record Pool(double x, double z, double hx, double hz, double along, double across, int rim, double down, int[] marks, Kind kind) {}

    enum Kind { SMALL, PLUNGE, PAN }

    final long seed;
    /** What marks it among others in the debug commands. */
    final long key;
    /** Its course, a block from point to point, and the height of its bed there. */
    final double[] xs;
    final double[] zs;
    final double[] hxs;
    final double[] hzs;
    final double[] bed;
    final double[] half;
    final double[] bend;
    int count;
    final List<Lip> lips = new ArrayList<>();
    final List<Pool> pools = new ArrayList<>();
    /** The highest of its lips, or null. */
    Lip main;
    int x0;
    int z0;
    int wide;
    int deep;
    /** The land before it was made. */
    int[] natural;
    /** How far a column lies from the bed, less than 0 in it. */
    float[] out;
    /** Where along the course a column lies, and how far to the side of it. */
    float[] flow;
    float[] side;
    /** How high its ground stands at most, or in the bed always. */
    int[] ground;
    byte[] made;
    /** Which pool a column belongs to, counted from 1, and how far from its middle it lies, up to 1 at its edge. */
    byte[] pool;
    float[] inner;
    /** The air of a hollow in the rock, from its lowest to its highest block. */
    int[] hollowFrom;
    int[] hollowTo;
    /** How far a column lies from the foot of the nearest fall. */
    float[] foot;
    /** The surface of a puddle, or {@link #NONE}. */
    int[] puddle;
    /** The rock around it, and what kind of land it lies in. */
    final DryRock look;
    /** The same for each kind of land it comes through, and which of them a column lies in. */
    private final DryRock[] looks = new DryRock[DryRock.Kind.values().length];
    private byte[] lands;
    /** How many blocks broke away beside its lips. */
    private int ledges;
    /** What lies and stands in it. */
    final DryRemains remains;
    /** Why it can't be here, or null. */
    final String fault;

    private final int[] bounds;
    private final Free free;
    private final double broad;
    private final double cut;

    /** Tells where no water of the mod runs. */
    interface Free {
        boolean at(int x, int z);
    }

    DryRiver(Land land, Spot spot, long seed, int[] bounds, Free free) {
        this.seed = seed;
        this.free = free;
        this.bounds = bounds;
        key = WatercourseTerrain.key(spot.x(), spot.z());
        var random = new SplittableRandom(seed);
        broad = 2.5 + 1.9 * random.nextDouble();
        cut = 2.0 + 1.3 * random.nextDouble();
        List<double[]> down = trace(land, spot.x(), spot.z(), spot.way(), 70 + random.nextInt(130), true, random.split());
        int higher = 45 + random.nextInt(95);
        // Without a way down there is no need to look for where it came from.
        List<double[]> up = down.size() < LEAST_BELOW ? List.of(down.getFirst()) : trace(land, spot.x(), spot.z(), spot.way() + Math.PI, higher, false, random.split());
        count = up.size() + down.size() - 1;
        xs = new double[count];
        zs = new double[count];
        for (int k = 0; k < count; k++) {
            double[] at = k < up.size() ? up.get(up.size() - 1 - k) : down.get(k - up.size() + 1);
            xs[k] = at[0];
            zs[k] = at[1];
        }
        hxs = new double[count];
        hzs = new double[count];
        bed = new double[count];
        half = new double[count];
        bend = new double[count];
        Holder<Biome> biome = land.terrain.biome(spot.x(), land.terrain.floor(spot.x(), spot.z()), spot.z());
        DryRock.Kind kind = DryRock.kind(biome);
        var rocks = random.split();
        for (int i = 0; i < looks.length; i++) looks[i] = new DryRock(DryRock.Kind.values()[i], rocks.split());
        look = looks[(kind == null ? DryRock.Kind.SAVANNA : kind).ordinal()];
        remains = new DryRemains(this);
        fault = make(land, random);
    }

    private String make(Land land, SplittableRandom random) {
        if (count < LEAST_LENGTH) return "short";
        smooth();
        String broken = profile(land, random.split());
        if (broken != null) return broken;
        lips(random.split());
        if (main == null) return "no fall";
        if (!end(land)) return "no end";
        pools(land, random.split());
        grid();
        read(land);
        broken = lay(land);
        if (broken != null) return broken;
        hollows();
        calm();
        cover();
        broken = wrong();
        if (broken != null) return broken;
        remains.lay(random.split());
        return null;
    }

    // --- the course ---

    /** Follows the land up or down from a place, winding as rivers do. */
    private List<double[]> trace(Land land, double x, double z, double way, int wanted, boolean down, SplittableRandom random) {
        long bends = random.nextLong();
        double winding = 3.4 + 2.4 * random.nextDouble();
        double length = 13 + 9 * random.nextDouble();
        List<double[]> points = new ArrayList<>();
        double heading = way;
        double height = land.at(x, z);
        double mark = height;
        int marked = 0;
        for (int k = 0; k < wanted; k++) {
            points.add(new double[]{x, z});
            double lean = winding * WatercourseBanks.noise(bends, k / length, 0.5) * Math.min(1, k / 12.0);
            double least = Double.MAX_VALUE;
            double turn = 0;
            for (int t = -3; t <= 3; t++) {
                double angle = heading + 0.055 * t;
                double near = land.at(x + 6 * Math.cos(angle), z + 6 * Math.sin(angle)) - height;
                double far = land.at(x + 14 * Math.cos(angle), z + 14 * Math.sin(angle)) - height;
                double rise = 0.5 * near + 0.5 * far;
                double away = Math.IEEEremainder(angle - way, 2 * Math.PI);
                double cost = (down ? Math.clamp(rise, -9, 9) : rise < 0 ? -1.5 * rise : 0.4 * rise) + 0.9 * Math.abs(t - lean) + 0.3 * away * away;
                // It keeps away from the sea, and from land that isn't dry.
                double aheadX = x + 24 * Math.cos(angle);
                double aheadZ = z + 24 * Math.sin(angle);
                if (land.at(aheadX, aheadZ) < land.terrain.seaLevel() + 1) cost += 3;
                if (!DryRivers.dry(land.terrain.biome((int) aheadX, (int) height, (int) aheadZ))) cost += 2;
                for (int s = -1; s <= 1; s++) {
                    if (!free.at((int) (aheadX - APART * s * Math.sin(angle)), (int) (aheadZ + APART * s * Math.cos(angle)))) cost += s == 0 ? 4 : 1.5;
                }
                double ax = x + 12 * Math.cos(angle);
                double az = z + 12 * Math.sin(angle);
                for (int old = 0; old < k - 22; old += 3) {
                    double apart = Math.hypot(points.get(old)[0] - ax, points.get(old)[1] - az);
                    if (apart < 30) cost += 0.7 * (1 - apart / 30);
                }
                if (cost >= least) continue;
                least = cost;
                turn = 0.055 * t;
            }
            heading += turn;
            x += Math.cos(heading);
            z += Math.sin(heading);
            height = land.at(x, z);
            if (x < bounds[0] + 32 || z < bounds[1] + 32 || x > bounds[0] + bounds[2] - 32 || z > bounds[1] + bounds[2] - 32) break;
            if (k % 6 == 0 && !clear(land, x + 14 * Math.cos(heading), z + 14 * Math.sin(heading))) break;
            if (down ? height < mark - 0.5 : height > mark + 0.5) {
                mark = height;
                marked = k + 1;
            }
            // It ends where the land turns the other way for good.
            if (down ? height > mark + 5 : height < mark - 6) break;
            if (down && k - marked > 60) break;
        }
        while (points.size() > Math.max(1, marked + (down ? 34 : 14))) points.removeLast();
        return points;
    }

    /** Whether a place lies in dry land, well over the sea and with no water of the land's own about. */
    private boolean clear(Land land, double x, double z) {
        for (int k = 0; k < 5; k++) {
            int a = Math.floorDiv((int) x + (k == 1 ? 12 : k == 2 ? -12 : 0), 8) * 8;
            int b = Math.floorDiv((int) z + (k == 3 ? 12 : k == 4 ? -12 : 0), 8) * 8;
            int floor = land.terrain.floor(a, b);
            if (!free.at(k == 1 ? a + 8 : k == 2 ? a - 8 : a, k == 3 ? b + 8 : k == 4 ? b - 8 : b) || floor < land.terrain.seaLevel() - (k == 0 ? 0 : 1) || land.terrain.surface(a, b) > floor) return false;
            if (k == 0 && !DryRivers.passes(land.terrain.biome(a, floor, b))) return false;
        }
        return true;
    }

    private void smooth() {
        for (int pass = 0; pass < 3; pass++) {
            for (int k = 1; k < count - 1; k++) {
                xs[k] = 0.25 * xs[k - 1] + 0.5 * xs[k] + 0.25 * xs[k + 1];
                zs[k] = 0.25 * zs[k - 1] + 0.5 * zs[k] + 0.25 * zs[k + 1];
            }
        }
        for (int k = 0; k < count; k++) {
            int from = Math.max(0, k - 2);
            int to = Math.min(count - 1, k + 2);
            double dx = xs[to] - xs[from];
            double dz = zs[to] - zs[from];
            double length = Math.max(1e-6, Math.hypot(dx, dz));
            hxs[k] = dx / length;
            hzs[k] = dz / length;
        }
        for (int k = 0; k < count; k++) {
            int from = Math.max(0, k - 5);
            int to = Math.min(count - 1, k + 5);
            // To the right when more than 0, as is the side of a column.
            bend[k] = (hxs[from] * hzs[to] - hzs[from] * hxs[to]) / Math.max(1, to - from);
        }
    }

    // --- its height ---

    /** Lets the bed come down with the land, never up again, and gathers what is steep into falls. */
    private String profile(Land land, SplittableRandom random) {
        double[] low = new double[count];
        for (int k = 0; k < count; k++) {
            low[k] = Double.MAX_VALUE;
            for (int s = -1; s <= 1; s++) low[k] = Math.min(low[k], land.at(xs[k] - 4 * s * hzs[k], zs[k] + 4 * s * hxs[k]));
        }
        double run = Double.MAX_VALUE;
        for (int k = 0; k < count; k++) {
            double here = 0;
            int parts = 0;
            for (int n = Math.max(0, k - 2); n <= Math.min(count - 1, k + 2); n++, parts++) here += low[n];
            run = Math.min(run, here / parts);
            if (here / parts - run > DEEPEST) {
                if (k < LEAST_LENGTH + 10) return "rises";
                count = k - 8;
                break;
            }
            bed[k] = run - cut * (0.25 + 0.75 * WatercourseBanks.fade(Math.min(1, k / 22.0)));
        }
        for (int k = 0; k < count; k++) {
            half[k] = broad * (0.45 + 0.55 * WatercourseBanks.fade(Math.min(1, k / 26.0))) + 0.9 * WatercourseBanks.noise(seed + EDGE_SALT, k / 11.0, 0.5);
        }
        double least = LEAST_FALL - 1.2;
        for (int k = 14; k < count - 24; k++) {
            if (bed[k] - bed[k + 16] < least) continue;
            int from = k;
            while (from < k + 9 && bed[from] - bed[from + 2] < 0.7) from++;
            int to = from + 1;
            while (to < count - 12 && to - from < 24 && bed[from] - bed[to + 1] < MOST_FALL && (bed[to] - bed[to + 3] > 0.6 || to - from < 3)) to++;
            int above = (int) Math.round(bed[from]);
            int below = (int) Math.round(bed[to]);
            if (above - below < LEAST_FALL - 1) continue;
            if (above - below > MOST_FALL) return "too high";
            for (int n = from; n >= 0 && bed[n] < above; n--) bed[n] = above;
            for (int n = from + 1; n <= to; n++) bed[n] = below;
            for (int n = to + 1; n < count && bed[n] > below; n++) bed[n] = below;
            int drop = above - below;
            boolean cave = drop >= 7 && random.nextDouble() < 0.4;
            double under = Math.min(4.5, 0.6 + 0.24 * drop) + 0.8 * random.nextDouble();
            lips.add(new Lip(from, xs[from], zs[from], hxs[from], hzs[from], above, below, 1.5 + 0.12 * drop + 2.5 * random.nextDouble(),
                    cave ? under + 4.5 + 4.5 * random.nextDouble() : under, half[from] * (cave ? 0.75 : 1.05) + (cave ? 1.6 : 0.4), cave));
            k = to + 10;
        }
        return null;
    }

    private void lips(SplittableRandom random) {
        for (Lip lip : lips) if (main == null || lip.drop() > main.drop()) main = lip;
        if (main != null && main.drop() < LEAST_FALL) main = null;
        for (Lip lip : lips) {
            // Over the lip the river spread out a little.
            for (int k = Math.max(0, lip.at - 7); k <= lip.at; k++) half[k] += 0.9 * (1 - (lip.at - k) / 7.0);
        }
    }

    // --- its pools ---

    /** How large a pan fits into the land at the end of the course, or 0. */
    private double room(Land land, int at, double most) {
        int rim = (int) Math.round(bed[Math.max(0, at - 2)]);
        for (; most > 4.5; most -= 1) {
            boolean fits = true;
            for (int k = 0; k < 12 && fits; k++) {
                double there = land.at(xs[at] + (most + 2) * Math.cos(k * Math.PI / 6), zs[at] + (most + 2) * Math.sin(k * Math.PI / 6));
                fits = there >= rim - 0.4 && there <= rim + 8.5;
            }
            // Nor may the river come by a second time.
            for (int k = 0; k < at - 1.6 * most - 8 && fits; k += 3) fits = Math.hypot(xs[k] - xs[at], zs[k] - zs[at]) > most + half[k] + 5;
            if (fits) return most;
        }
        return 0;
    }

    /** Lets the river end where the land lies level enough for the pan it ran out in. */
    private boolean end(Land land) {
        for (int k = count - 1; k >= Math.max(LEAST_LENGTH, main.at + 24); k -= 3) {
            boolean lip = false;
            for (Lip other : lips) lip |= k > other.at - 16 && k < other.at + 22;
            if (lip || room(land, k, 7.5) == 0) continue;
            count = k + 1;
            lips.removeIf(other -> other.at >= count);
            return true;
        }
        return false;
    }

    private void pools(Land land, SplittableRandom random) {
        for (Lip lip : lips) {
            double around = Math.min(10.5, 3.4 + 0.33 * lip.drop() + 1.8 * random.nextDouble());
            double down = Math.min(5, 1.6 + 0.13 * lip.drop() + 1.3 * random.nextDouble());
            pools.add(pool(lip.x + lip.hx * (0.74 * around), lip.z + lip.hz * (0.74 * around), lip.hx, lip.hz, around,
                    around * (0.95 + 0.4 * random.nextDouble()), lip.below, down, Kind.PLUNGE, random));
        }
        // Where the river ended.
        int last = count - 1;
        double most = 8.5 + 7 * random.nextDouble();
        int rim = (int) Math.round(bed[Math.max(0, last - 2)]);
        double x = xs[last];
        double z = zs[last];
        most = room(land, last, most);
        pools.add(pool(x, z, hxs[last], hzs[last], most, most * (0.75 + 0.35 * random.nextDouble()), rim, 1.6 + 1.7 * random.nextDouble(), Kind.PAN, random));
        // And here and there between, mostly where it bends.
        int k = 16 + random.nextInt(14);
        while (k < count - 20) {
            int at = k;
            for (int n = k; n < Math.min(count - 20, k + 12); n++) if (Math.abs(bend[n]) > Math.abs(bend[at])) at = n;
            double along = 4.2 + 3.6 * random.nextDouble();
            double across = half[at] + 0.6 + 2.2 * random.nextDouble();
            double off = Math.signum(bend[at]) * -Math.min(1.8, 26 * Math.abs(bend[at]));
            double px = xs[at] - hzs[at] * off;
            double pz = zs[at] + hxs[at] * off;
            boolean free = true;
            for (Pool other : pools) free &= Math.hypot(other.x - px, other.z - pz) > Math.max(other.along, other.across) + along + 4;
            int end = Math.min(count - 1, at + (int) Math.ceil(along));
            for (Lip lip : lips) free &= end < lip.at - 5 || at > lip.at;
            if (free && bed[Math.max(0, at - (int) along)] - bed[end] < 2.6) {
                pools.add(pool(px, pz, hxs[at], hzs[at], along, across, (int) Math.floor(bed[end] + 0.3), 1.3 + 1.4 * random.nextDouble(), Kind.SMALL, random));
            }
            k = at + 17 + random.nextInt(26);
        }
    }

    private static Pool pool(double x, double z, double hx, double hz, double along, double across, int rim, double down, Kind kind, SplittableRandom random) {
        int first = rim - (random.nextDouble() < 0.6 ? 0 : 1);
        int[] marks = down > 2.4 ? new int[]{first, first - 2} : new int[]{first};
        return new Pool(x, z, hx, hz, along, across, rim, down, marks, kind);
    }

    // --- columns ---

    private void grid() {
        double minX = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (int k = 0; k < count; k++) {
            minX = Math.min(minX, xs[k] - half[k]);
            maxX = Math.max(maxX, xs[k] + half[k]);
            minZ = Math.min(minZ, zs[k] - half[k]);
            maxZ = Math.max(maxZ, zs[k] + half[k]);
        }
        for (Pool pool : pools) {
            double most = 1.25 * Math.max(pool.along, pool.across);
            minX = Math.min(minX, pool.x - most);
            maxX = Math.max(maxX, pool.x + most);
            minZ = Math.min(minZ, pool.z - most);
            maxZ = Math.max(maxZ, pool.z + most);
        }
        x0 = (int) Math.floor(minX) - AROUND - 2;
        z0 = (int) Math.floor(minZ) - AROUND - 2;
        wide = (int) Math.ceil(maxX) + AROUND + 3 - x0;
        deep = (int) Math.ceil(maxZ) + AROUND + 3 - z0;
        int columns = wide * deep;
        natural = new int[columns];
        out = new float[columns];
        flow = new float[columns];
        side = new float[columns];
        ground = new int[columns];
        made = new byte[columns];
        pool = new byte[columns];
        inner = new float[columns];
        hollowFrom = new int[columns];
        hollowTo = new int[columns];
        foot = new float[columns];
        puddle = new int[columns];
        Arrays.fill(out, 100);
        Arrays.fill(foot, 100);
        Arrays.fill(inner, 100);
        Arrays.fill(hollowFrom, NONE);
        Arrays.fill(hollowTo, NONE);
        Arrays.fill(puddle, NONE);
    }

    int index(int x, int z) {
        int a = x - x0;
        int b = z - z0;
        return a < 0 || b < 0 || a >= wide || b >= deep ? -1 : a * deep + b;
    }

    /** What the ground and the rock of a column are made of. */
    DryRock look(int c) {
        return looks[lands[c]];
    }

    int beside(int c, int dx, int dz) {
        return index(x0 + c / deep + dx, z0 + c % deep + dz);
    }

    /** Whether it makes anything of a column. */
    boolean touched(int c) {
        return out[c] < 1.5F || ground[c] < natural[c] || hollowFrom[c] != NONE;
    }

    boolean inBed(int c) {
        return out[c] < 0;
    }

    int lowest(int c) {
        return Math.min(natural[c], hollowFrom[c] != NONE ? hollowFrom[c] : ground[c]) - 4;
    }

    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return x0 <= maxX && minX < x0 + wide && z0 <= maxZ && minZ < z0 + deep;
    }

    /** Whether any column of a chunk lies near its bed. */
    boolean near(int cx, int cz) {
        for (int x = 0; x < 16; x += 3) {
            for (int z = 0; z < 16; z += 3) {
                int c = index(cx + x, cz + z);
                if (c >= 0 && out[c] <= AROUND) return true;
            }
        }
        return false;
    }

    double noise(long salt, int c, double scale) {
        return WatercourseBanks.noise(seed + salt, (x0 + c / deep) / scale, (z0 + c % deep) / scale);
    }

    private void read(Land land) {
        // Which point of the course is nearest to each column.
        for (int c = 0; c < out.length; c++) flow[c] = -1;
        for (int k = 0; k < count; k++) {
            int reach = (int) Math.ceil(half[k]) + AROUND + 1;
            int bx = (int) Math.floor(xs[k]);
            int bz = (int) Math.floor(zs[k]);
            for (int x = bx - reach; x <= bx + reach; x++) {
                for (int z = bz - reach; z <= bz + reach; z++) {
                    int c = index(x, z);
                    if (c < 0) continue;
                    double dx = x + 0.5 - xs[k];
                    double dz = z + 0.5 - zs[k];
                    float away = (float) (Math.hypot(dx, dz) - half[k]);
                    if (away >= out[c]) continue;
                    out[c] = away;
                    flow[c] = k;
                    side[c] = (float) (-dx * hzs[k] + dz * hxs[k]);
                }
            }
        }
        for (int c = 0; c < out.length; c++) natural[c] = (int) Math.round(land.at(x0 + c / deep, z0 + c % deep));
        // It takes the colours of the land it comes through, with an uneven edge between them.
        int cells = deep / CELL + 3;
        byte[] kinds = new byte[(wide / CELL + 3) * cells];
        lands = new byte[out.length];
        for (int c = 0; c < out.length; c++) {
            lands[c] = (byte) look.kind.ordinal();
            if (out[c] > AROUND) continue;
            int a = Math.clamp((int) Math.round((c / deep + 4 * noise(LAND_SALT, c, 6)) / CELL), 0, wide / CELL + 1);
            int b = Math.clamp((int) Math.round((c % deep + 4 * noise(LAND_SALT + 1, c, 6)) / CELL), 0, deep / CELL + 1);
            int at = a * cells + b;
            if (kinds[at] == 0) {
                DryRock.Kind kind = DryRock.kind(land.terrain.biome(x0 + a * CELL, natural[c], z0 + b * CELL));
                kinds[at] = (byte) (1 + (kind == null ? look.kind : kind).ordinal());
            }
            lands[c] = (byte) (kinds[at] - 1);
        }
    }

    /** How far a column lies before the uneven line of a lip. */
    private double past(Lip lip, int c) {
        double dx = x0 + c / deep + 0.5 - lip.x;
        double dz = z0 + c % deep + 0.5 - lip.z;
        double v = dx * lip.hx + dz * lip.hz;
        double u = -dx * lip.hz + dz * lip.hx;
        double wing = Math.min(1, Math.abs(u) / (1.5 + half[lip.at]));
        return v + lip.curve * (1 - wing * wing) + 2.1 * noise(LIP_SALT, c, 5.6) + 0.3 * noise(LIP_SALT + 1, c, 2.6) - 0.5;
    }

    // --- its ground ---

    /** Works out how high every column stands. */
    private String lay(Land land) {
        int sea = land.terrain.seaLevel();
        for (int c = 0; c < out.length; c++) {
            ground[c] = natural[c];
            if (flow[c] < 0) continue;
            int k = (int) flow[c];
            Lip front = null;
            double before = 0;
            Lip over = null;
            double behind = 0;
            // Which side of each lip it lies on is told by the line of the lip alone.
            for (Lip lip : lips) {
                if (Math.abs(k - lip.at) > 22) continue;
                double past = past(lip, c);
                k = past < 0 ? Math.min(k, lip.at) : Math.max(k, Math.min(count - 1, lip.at + 1));
                double dx = x0 + c / deep + 0.5 - lip.x - 2 * lip.hx;
                double dz = z0 + c % deep + 0.5 - lip.z - 2 * lip.hz;
                if (past < 0) {
                    if (over == null || past > behind) {
                        over = lip;
                        behind = past;
                    }
                    continue;
                }
                if (front == null || past < before) {
                    front = lip;
                    before = past;
                }
                foot[c] = Math.min(foot[c], (float) Math.hypot(dx, dz));
            }
            double base = bed[k];
            double off = out[c] + 0.8 * noise(EDGE_SALT + 1, c, 6) + 0.35 * noise(EDGE_SALT + 2, c, 2.6);
            double floor = base;
            for (int p = 0; p < pools.size(); p++) {
                Pool pool = pools.get(p);
                double dx = x0 + c / deep + 0.5 - pool.x;
                double dz = z0 + c % deep + 0.5 - pool.z;
                if (Math.abs(dx) > 28 || Math.abs(dz) > 28) continue;
                if (pool.kind == Kind.PLUNGE && past(lips.get(p), c) < 0) continue;
                double v = (dx * pool.hx + dz * pool.hz) / pool.along;
                double u = (-dx * pool.hz + dz * pool.hx) / pool.across;
                double m = Math.hypot(u, v) * (1 + 0.2 * noise(POOL_SALT, c, 7) + 0.1 * noise(POOL_SALT + 1, c, 3.2));
                double beyond = (m - 1) * Math.min(pool.along, pool.across);
                off = Math.min(off, beyond);
                if (m < inner[c]) {
                    inner[c] = (float) m;
                    if (beyond < 3.5) this.pool[c] = (byte) (p + 1);
                }
                if (m < 1) floor = Math.min(floor, pool.rim - pool.down * Math.pow(1 - m * m, 0.7) - 0.3 + 0.4 * noise(BED_SALT + 3, c, 3.5) * (1 - m));
            }
            out[c] = (float) off;
            if (off > AROUND) continue;
            if (off < 0) ground[c] = Math.min(natural[c], (int) Math.round(floor + across(c, k, floor < base - 0.5)));
            else ground[c] = Math.min(natural[c], (int) Math.round(Math.max(base + bank(c, k, off), front == null ? base : front.below + shoulder(front, c, before, off))));
            if (front == null && over != null) {
                int left = broken(over, c, -behind);
                ledges += ground[c] - left;
                ground[c] = left;
            }
            if (off < 6 && natural[c] < sea) return "low";
        }
        return null;
    }

    /** How much higher or lower than its height the bed is across its width: a channel that wanders, and bars. */
    private double across(int c, int k, boolean pool) {
        double small = 0.45 * noise(BED_SALT, c, 4.2);
        if (pool) return small;
        double middle = half[k] * (Math.clamp(-26 * bend[k], -0.45, 0.45) + 0.3 * WatercourseBanks.noise(seed + BED_SALT + 1, k / 10.0, 0.5));
        double away = Math.abs(side[c] - middle) / (0.7 * half[k] + 0.6);
        double channel = -1.25 * WatercourseBanks.fade(Math.clamp(1 - away, 0, 1));
        double bar = 1.5 * Math.max(0, WatercourseBanks.noise(seed + BED_SALT + 2, k / 7.5, side[c] / 3.2) - 0.22) * Math.clamp(away, 0, 1);
        return channel + bar + small;
    }

    /** How high the edge of a high wall still stands to both sides of the lip, where pieces of it broke away. */
    private int broken(Lip lip, int c, double back) {
        double tall = ground[c] - lip.below;
        if (tall < 7) return ground[c];
        double dx = x0 + c / deep + 0.5 - lip.x;
        double dz = z0 + c % deep + 0.5 - lip.z;
        double aside = Math.abs(-dx * lip.hz + dz * lip.hx) - 0.55 * half[lip.at];
        double width = (0.9 + 0.17 * tall) * (0.55 + 1.5 * noise(LIP_SALT + 2, c, 4.8)) * Math.clamp(aside / 1.5, 0, 1);
        if (back >= width) return ground[c];
        double left = 0.34 + 0.5 * back / width + 0.3 * noise(LIP_SALT + 3, c, 3.7);
        return Math.min(ground[c], lip.below + Math.max(3, (int) Math.round(tall * Math.clamp(left, 0.2, 0.9))));
    }

    /** How high the rock beside a fall stands before the line of its lip: it broke away in ledges, less and less of it to the front. */
    private double shoulder(Lip lip, int c, double past, double off) {
        // Where a hill stands beside the lip, the wall is as high as that.
        double tall = Math.max(lip.drop(), natural[c] - lip.below);
        double reach = Math.min(13, 2.2 + 0.46 * tall) * (1 + 0.6 * noise(BANK_SALT + 4, c, 7.5));
        double left = 1 - past / reach;
        if (left <= 0) return 0;
        double high = tall * left * Math.clamp(off / (2.6 + 0.12 * tall), 0, 1) + 1.3 * noise(BANK_SALT + 5, c, 4.4);
        double step = 2.6 + 0.9 * noise(BANK_SALT + 6, c, 13);
        return Math.min(tall - 0.5, step * Math.floor(high / step) + 0.6 * noise(BANK_SALT + 7, c, 3));
    }

    /** How high the bank stands over the bed so far away from it. */
    private double bank(int c, int k, double off) {
        int drop = 0;
        for (Lip lip : lips) if (k > lip.at && k - lip.at < 30) drop = Math.max(drop, lip.drop());
        double near = drop == 0 ? 0 : Math.clamp(1.6 - foot[c] / (4.5 + 0.8 * drop), 0, 1) * Math.min(1, drop / 7.0);
        // The river wore the outside of its bends, and laid its bars on the inside.
        double outside = Math.clamp(-22 * bend[k] * Math.signum(side[c]), -0.7, 1);
        double cutIn = Math.clamp((natural[c] - bed[k] - 5) / 9.0, 0, 1);
        double steep = Math.max(0.62 + 0.55 * outside + 0.9 * cutIn, 2.7 * near);
        double away = Math.max(0, off + (1.5 * noise(BANK_SALT, c, 8) + 0.5 * noise(BANK_SALT + 1, c, 3.6)) * Math.min(1, off / 2.5));
        double up = steep * away + 0.05 * away * away;
        // Steep rock stands in ledges.
        double step = 3.2 + 1.2 * noise(BANK_SALT + 2, c, 17);
        double part = (up + 1.4 * noise(BANK_SALT + 3, c, 8)) / step;
        double ledge = step * (Math.floor(part) + WatercourseBanks.fade(Math.clamp((part - Math.floor(part) - 0.5) / 0.5, 0, 1)));
        up = Math.max(0, up + 0.75 * near * (ledge - up));
        double last = Math.max(0, off - CLOSING);
        return 0.7 + up + 0.45 * last * last;
    }

    /** Hollows the rock out under the lips, and behind some of them a cave. */
    private void hollows() {
        for (Lip lip : lips) {
            if (lip.drop() < LEAST_FALL) continue;
            Pool pool = pools.get(lips.indexOf(lip));
            for (int c = 0; c < out.length; c++) {
                if (flow[c] < 0 || Math.abs(flow[c] - lip.at) > 26) continue;
                double past = past(lip, c);
                if (past >= 0 || past < -lip.cave - 2) continue;
                double dx = x0 + c / deep + 0.5 - lip.x;
                double dz = z0 + c % deep + 0.5 - lip.z;
                double u = -dx * lip.hz + dz * lip.hx;
                double in = -past / lip.cave;
                // A cave turns a little to one side as it goes in.
                if (lip.deep) u += 2.2 * in * in * Math.signum(noise(HOLLOW_SALT + 2, 0, 1));
                double m = Math.hypot(u / lip.wide, in) + 0.15 * noise(HOLLOW_SALT, c, 4.4);
                if (m >= 1) continue;
                double open = Math.sqrt(1 - m * m);
                int from = lip.below + (int) Math.round(Math.max(0, 1.6 * in + 0.7 * noise(HOLLOW_SALT + 1, c, 2.8)));
                double tall = Math.min(lip.drop() - 1.5, lip.deep ? 3.4 + 0.16 * lip.drop() : 0.62 * lip.drop());
                int to = Math.min(ground[c] - ROOF - (in > 0.5 ? 1 : 0), lip.below + (int) Math.round(0.6 + tall * (0.35 + 0.65 * open)));
                // The mouth reaches down to the pool.
                if (in < 0.35) from = Math.min(from, Math.max(pool.rim, lip.below));
                if (to - from < 1) continue;
                hollowFrom[c] = from + 1;
                hollowTo[c] = to;
            }
        }
        // Its roof is one piece: no post stands in it, and nothing juts out of it by more than a block or so.
        for (int pass = 0; pass < 2; pass++) {
            int[] from = hollowFrom.clone();
            int[] to = hollowTo.clone();
            for (int c = 0; c < out.length; c++) {
                int beside = 0;
                int low = 0;
                int high = 0;
                for (int[] s : CoralFalls.SIDES) {
                    int n = beside(c, s[0], s[1]);
                    if (n < 0 || from[n] == NONE) continue;
                    beside++;
                    low += from[n];
                    high += to[n];
                }
                boolean own = from[c] != NONE;
                if (beside == 0 || !own && beside < 3) continue;
                low = (int) Math.round(own ? (2.0 * from[c] + low) / (2 + beside) : low / (double) beside);
                high = Math.min(ground[c] - ROOF, (int) Math.round(own ? (2.0 * to[c] + high) / (2 + beside) : high / (double) beside));
                if (high - low < 1) {
                    if (!own) continue;
                    low = high = NONE;
                }
                hollowFrom[c] = low;
                hollowTo[c] = high;
            }
        }
        // Holes of one column would look like a mistake.
        for (int c = 0; c < out.length; c++) {
            if (hollowFrom[c] == NONE) continue;
            int open = 0;
            for (int[] s : CoralFalls.SIDES) {
                int n = beside(c, s[0], s[1]);
                if (n >= 0 && (hollowFrom[n] != NONE && hollowTo[n] > hollowFrom[c] || ground[n] <= hollowFrom[c])) open++;
            }
            if (open == 0) hollowFrom[c] = hollowTo[c] = NONE;
        }
    }

    /** Takes single blocks and single holes out of the bed and its banks. */
    private void calm() {
        for (int pass = 0; pass < 2; pass++) {
            int[] now = ground.clone();
            for (int c = 0; c < out.length; c++) {
                if (out[c] > AROUND || ground[c] >= natural[c] && out[c] >= 0) continue;
                int low = Integer.MAX_VALUE;
                int high = Integer.MIN_VALUE;
                for (int[] s : CoralFalls.SIDES) {
                    int n = beside(c, s[0], s[1]);
                    if (n < 0) continue;
                    low = Math.min(low, now[n]);
                    high = Math.max(high, now[n]);
                }
                if (now[c] < low) ground[c] = Math.min(natural[c], low);
                else if (now[c] > high) ground[c] = high;
            }
        }
    }

    /** Decides what the ground is made of. */
    private void cover() {
        for (int c = 0; c < out.length; c++) {
            if (out[c] > AROUND || flow[c] < 0) continue;
            int k = (int) flow[c];
            double streak = WatercourseBanks.noise(seed + STREAK_SALT, k / 9.0, side[c] / 1.9) + 0.35 * noise(STREAK_SALT + 1, c, 2.4);
            if (out[c] >= 0) {
                if (out[c] < 1.6 + 1.2 * noise(STREAK_SALT + 2, c, 5) && ground[c] < natural[c]) made[c] = streak > 0.35 ? GRAVEL : EARTH;
                continue;
            }
            Lip over = null;
            for (Lip lip : lips) if (past(lip, c) < 0 && past(lip, c) > -5.5 + 1.8 * noise(STREAK_SALT + 3, c, 3) && Math.abs(k - lip.at) < 14) over = lip;
            Pool pool = this.pool[c] == 0 || inner[c] >= 1 ? null : pools.get(this.pool[c] - 1);
            if (over != null) made[c] = ROCK;
            else if (pool != null) {
                double wet = 1 - inner[c] + 0.12 * noise(STREAK_SALT + 4, c, 4);
                double dried = pool.kind == Kind.PAN ? 0.16 : pool.kind == Kind.PLUNGE ? 0.42 : 0.3;
                made[c] = wet > dried ? MUD : wet > dried - 0.14 ? SILT : streak > 0.1 ? GRAVEL : LOOSE;
            } else made[c] = streak > 0.22 ? GRAVEL : streak < -0.42 ? SILT : LOOSE;
        }
    }

    /** What is wrong with it, or null. */
    private String wrong() {
        int bedded = 0;
        int open = 0;
        int cutAway = 0;
        for (int c = 0; c < out.length; c++) {
            int a = c / deep;
            int b = c % deep;
            if (touched(c) && (a < 2 || b < 2 || a >= wide - 2 || b >= deep - 2)) return "outside";
            cutAway += Math.max(0, natural[c] - ground[c]);
            if (out[c] >= 0) continue;
            bedded++;
            // Land that falls away beside it would leave half a bed.
            if (natural[c] < bed[(int) flow[c]] - 1.2) open++;
        }
        if (open > 0.07 * bedded) return "open side";
        if (x0 < bounds[0] || z0 < bounds[1] || x0 + wide > bounds[0] + bounds[2] || z0 + deep > bounds[1] + bounds[2]) return "over the square";
        // What broke off the walls beside a lip doesn't make it a worse place.
        return cutAway - ledges > 7.5 * bedded + 4500 ? "much cut" : null;
    }

    // --- telling about it ---

    double fallen() {
        return bed[0] - bed[count - 1];
    }

    String describe() {
        int caves = 0;
        for (Lip lip : lips) if (lip.deep) caves++;
        return String.format(Locale.ROOT, "dry river at %.0f %d %.0f: %d long, comes down %.0f, %d falls, the highest %d, %d pools, %d caves, %s, %s",
                main.x, main.above, main.z, count, fallen(), lips.size(), main.drop(), pools.size(), caves, look.name(), remains.describe());
    }

    /** Where to stand to see it: 0 the fall from its pool, 1 and 2 from its sides, 3 from above, 4 along the bed, 5 the pan, 6 the cave. */
    String view(int which) {
        double drop = main.drop();
        double fx = main.x + 3 * main.hx;
        double fz = main.z + 3 * main.hz;
        if (which == 3) return look(fx + 26 * main.hx + 10 * main.hz, main.above + 38, fz + 26 * main.hz - 10 * main.hx, fx, main.below, fz);
        if (which == 1 || which == 2) {
            double turn = which == 1 ? 0.7 : -0.7;
            double wx = main.hx * Math.cos(turn) - main.hz * Math.sin(turn);
            double wz = main.hz * Math.cos(turn) + main.hx * Math.sin(turn);
            double away = 17 + 0.9 * drop;
            return look(fx + away * wx, main.above + 7, fz + away * wz, fx, main.below + 0.3 * drop, fz);
        }
        if (which == 4) {
            int at = Math.min(count - 1, main.at + 30);
            int to = Math.min(count - 1, at + 26);
            if (to - at < 12) {
                at = Math.max(0, main.at - 34);
                to = Math.max(0, main.at - 8);
            }
            return look(xs[at], bed[at] + 3.2, zs[at], xs[to], bed[to] + 0.5, zs[to]);
        }
        if (which == 5) {
            Pool pan = pools.get(lips.size());
            return look(pan.x - pan.hx * (pan.along + 5), pan.rim + 9, pan.z - pan.hz * (pan.along + 5), pan.x + 2 * pan.hx, pan.rim - 2, pan.z + 2 * pan.hz);
        }
        if (which == 6) {
            Lip lip = main;
            for (Lip other : lips) if (other.deep && !lip.deep) lip = other;
            return look(lip.x + 6 * lip.hx, lip.below + 1.6, lip.z + 6 * lip.hz, lip.x - 4 * lip.hx, lip.below + 2.4, lip.z - 4 * lip.hz);
        }
        double away = pools.get(lips.indexOf(main)).along * 1.6 + 3;
        return look(main.x + away * main.hx, main.below + 2.5 + 0.2 * drop, main.z + away * main.hz, main.x, main.below + 0.5 * drop, main.z);
    }

    private static String look(double x, double y, double z, double atX, double atY, double atZ) {
        return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", x, y, z, Math.toDegrees(Math.atan2(-(atX - x), atZ - z)),
                Math.toDegrees(Math.atan2(y + 1.6 - atY, Math.hypot(atX - x, atZ - z))));
    }

    static boolean same(DryRiver a, DryRiver b) {
        return a == b || a != null && b != null && a.x0 == b.x0 && a.z0 == b.z0 && a.deep == b.deep && Arrays.equals(a.ground, b.ground)
                && Arrays.equals(a.made, b.made) && Arrays.equals(a.lands, b.lands) && Arrays.equals(a.hollowFrom, b.hollowFrom) && Arrays.equals(a.hollowTo, b.hollowTo)
                && Arrays.equals(a.puddle, b.puddle) && a.remains.same(b.remains);
    }
}
