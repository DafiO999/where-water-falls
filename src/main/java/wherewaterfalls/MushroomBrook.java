package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.CoralFalls.Land;

import java.util.Arrays;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * One mushroom fall, worked out from the land for every column it touches: a brook that comes down a hill of the island over
 * soft, rounded steps and through pools, and the giant mushrooms and shelves that {@link MushroomGiants} grows beside it.
 *
 * <p>All of its water stands still in steps of two blocks or more, each held by the ground around it, and falls from one step
 * to the next. So the game finds every block of it in the state it would come to by itself.
 */
final class MushroomBrook {
    /** What a column has no water, and no limit for its ground, by. */
    static final int NONE = Integer.MIN_VALUE;
    /** How far from its water the brook shapes the ground, and how much further its mushrooms may reach. */
    private static final int BESIDE = 9;
    private static final int MARGIN = 14;
    /** Ground raised by more than this counts as a dam, and how many such columns and blocks of raised ground there may be. */
    private static final int RAISED = 2;
    private static final int DAMS = 5;

    private static final long EDGE_SALT = 1;
    private static final long LIP_SALT = 2;
    private static final long SHORE_SALT = 3;
    private static final long BED_SALT = 4;

    final MushroomCourse course;
    final long seed;
    final int x0;
    final int z0;
    final int wide;
    final int deep;
    /** The surface of the sea. */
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
    /** Columns whose ground is set to the block, as something stands on it or grows out of it. */
    final boolean[] firm;
    /** Everything that grows there, and the water that runs off a cap. */
    final Long2ObjectLinkedOpenHashMap<BlockState> grown = new Long2ObjectLinkedOpenHashMap<>();
    /** Columns something grows in or over. */
    final boolean[] shaded;
    /** How much of what grows is red, the rest is brown. */
    final double red;
    /** Whether its steps are of earth, or of rock. */
    final boolean earthen;
    /** The foot of the main fall. */
    final double fallX;
    final double fallZ;
    int giants;
    int shelves;
    int lights;
    /** Where water runs off a cap, or null. */
    BlockPos spout;
    WaterfallEffects.Impact impact;
    /** Why it can't stand here, or null. */
    final String fault;

    /** The point of the way next to each column, and how far away it is. */
    private final int[] nearest;
    private final float[] away;

    MushroomBrook(Land land, MushroomCourse course, long seed) {
        this.course = course;
        this.seed = seed;
        sea = land.terrain.seaLevel() - 1;
        fallX = course.x[course.main];
        fallZ = course.z[course.main];
        var random = new SplittableRandom(seed);
        // Most places lean clearly to one of the two.
        double lean = random.nextDouble();
        red = lean < 0.5 ? 0.42 * Math.pow(2 * lean, 1.3) : 1 - 0.42 * Math.pow(2 - 2 * lean, 1.3);
        earthen = random.nextDouble() < 0.55;
        double minX = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (int k = 0; k < course.count; k++) {
            minX = Math.min(minX, course.x[k] - 3);
            maxX = Math.max(maxX, course.x[k] + 3);
            minZ = Math.min(minZ, course.z[k] - 3);
            maxZ = Math.max(maxZ, course.z[k] + 3);
        }
        for (var pool : course.pools) {
            minX = Math.min(minX, course.x[pool.at()] - pool.radius());
            maxX = Math.max(maxX, course.x[pool.at()] + pool.radius());
            minZ = Math.min(minZ, course.z[pool.at()] - pool.radius());
            maxZ = Math.max(maxZ, course.z[pool.at()] + pool.radius());
        }
        x0 = (int) Math.floor(minX) - MARGIN;
        z0 = (int) Math.floor(minZ) - MARGIN;
        wide = (int) Math.ceil(maxX) + MARGIN + 1 - x0;
        deep = (int) Math.ceil(maxZ) + MARGIN + 1 - z0;
        int columns = wide * deep;
        natural = new int[columns];
        level = new int[columns];
        bed = new int[columns];
        spill = new int[columns];
        low = new int[columns];
        high = new int[columns];
        off = new float[columns];
        firm = new boolean[columns];
        shaded = new boolean[columns];
        nearest = new int[columns];
        away = new float[columns];
        Arrays.fill(level, NONE);
        Arrays.fill(spill, NONE);
        Arrays.fill(low, NONE);
        Arrays.fill(high, Integer.MAX_VALUE);
        Arrays.fill(off, 100);
        Arrays.fill(away, 100);
        fault = make(land, random);
    }

    private String make(Land land, SplittableRandom random) {
        boolean[] hollow = read(land);
        water();
        dry();
        beds();
        shores();
        for (int c = 0; c < hollow.length; c++) if (hollow[c] && (changed(c) || off[c] < 3)) return "hollow";
        String broken = wrong();
        if (broken != null) return broken;
        landing();
        MushroomGiants.grow(this, random.split());
        return giants < 3 ? "bare" : null;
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

    /** Whether a column is under the sea and nothing is made of it. */
    boolean open(int c) {
        return level[c] == NONE && natural[c] < sea && low[c] < sea;
    }

    /** The ground it leaves a column with, or its bed. */
    int ground(int c) {
        return wet(c) ? bed[c] : Math.max(low[c], Math.min(natural[c], high[c]));
    }

    /** Whether it makes anything of the ground of a column. */
    boolean changed(int c) {
        return wet(c) || firm[c] || low[c] > natural[c] || high[c] < natural[c];
    }

    /** Whether a column is changed, or has to hold water beside it. */
    boolean touched(int c) {
        return changed(c) || off[c] < 1.5F;
    }

    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return x0 <= maxX && minX < x0 + wide && z0 <= maxZ && minZ < z0 + deep;
    }

    /** Whether all of it lies within a distance of its main fall. */
    boolean within(int reach) {
        return x0 >= fallX - reach && z0 >= fallZ - reach && x0 + wide <= fallX + reach && z0 + deep <= fallZ + reach;
    }

    /** The heights between which all of its water lies, but for what runs off a cap. */
    int top() {
        return course.level[0];
    }

    int bottom() {
        return course.level[course.count - 1] - 5;
    }

    private double noise(long salt, int c, double scale) {
        return WatercourseBanks.noise(seed + salt, x(c) / scale, z(c) / scale);
    }

    private boolean[] read(Land land) {
        boolean[] hollow = new boolean[natural.length];
        for (int c = 0; c < natural.length; c++) {
            natural[c] = (int) Math.round(land.at(x(c), z(c)));
            // Ground below the sea without the sea over it would let the water run out.
            if (((x(c) | z(c)) & 3) == 0 && natural[c] < sea && !land.sea(x(c), z(c))) spread(c, 4, (n, far) -> hollow[n] = true);
        }
        return hollow;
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
                float far = (float) Math.sqrt((i - a) * (i - a) + (j - b) * (j - b));
                if (far <= reach) reached.at(i * deep + j, far);
            }
        }
    }

    // --- its water ---

    /** How far along the way a column lies, with the lips of the steps rounded and uneven. */
    private double along(int c) {
        int k = nearest[c];
        double angle = Math.atan2(course.z[Math.min(course.count - 1, k + 2)] - course.z[Math.max(0, k - 2)],
                course.x[Math.min(course.count - 1, k + 2)] - course.x[Math.max(0, k - 2)]);
        double aside = -Math.sin(angle) * (x(c) + 0.5 - course.x[k]) + Math.cos(angle) * (z(c) + 0.5 - course.z[k]);
        // Some lips bulge out over the fall, others are worn back in the middle.
        double bow = 0.9 * WatercourseBanks.noise(seed + LIP_SALT, 0.5 + stepOf(k), 0.5) - 0.2;
        return k + bow * (1.6 - 0.34 * Math.min(9, aside * aside)) + 0.9 * noise(LIP_SALT + 1, c, 2.6);
    }

    /** The number of the step a point of the way lies next to the lip of. */
    private int stepOf(int k) {
        int best = 0;
        for (int i = Math.max(1, k - 5); i <= Math.min(course.count - 1, k + 5); i++) {
            if (course.level[i] != course.level[i - 1] && (best == 0 || Math.abs(i - k) < Math.abs(best - k))) best = i;
        }
        return best;
    }

    private void water() {
        for (int k = 0; k < course.count; k++) {
            int c = index((int) Math.floor(course.x[k]), (int) Math.floor(course.z[k]));
            int point = k;
            spread(c, 11, (n, far) -> {
                float exact = (float) Math.hypot(x(n) + 0.5 - course.x[point], z(n) + 0.5 - course.z[point]);
                if (exact >= away[n]) return;
                away[n] = exact;
                nearest[n] = point;
            });
        }
        for (int c = 0; c < level.length; c++) {
            if (away[c] > 11) continue;
            int k = nearest[c];
            // The brook ends where its way does.
            if (k == course.count - 1 && !course.sea && away[c] > 2) continue;
            double along = Math.clamp(along(c), 0, course.count - 1.0);
            if (away[c] + 0.4 * noise(EDGE_SALT, c, 2.7) < course.half[k]) level[c] = course.level[(int) Math.round(along)];
        }
        for (var pool : course.pools) {
            double px = course.x[pool.at()];
            double pz = course.z[pool.at()];
            int middle = index((int) Math.floor(px), (int) Math.floor(pz));
            int water = course.level[pool.from()];
            double turn = Math.PI * noise(EDGE_SALT + 1, middle, 1.7);
            double stretch = 1 + 0.28 * noise(EDGE_SALT + 2, middle, 1.7);
            spread(middle, (int) Math.ceil(1.4 * pool.radius()) + 1, (n, far) -> {
                if (wet(n) || away[n] > 11) return;
                double dx = x(n) + 0.5 - px;
                double dz = z(n) + 0.5 - pz;
                double u = (dx * Math.cos(turn) + dz * Math.sin(turn)) * stretch;
                double v = (dz * Math.cos(turn) - dx * Math.sin(turn)) / stretch;
                double m = Math.hypot(u, v) / pool.radius() * (1 + 0.17 * noise(EDGE_SALT + 3, n, 6) + 0.09 * noise(EDGE_SALT + 4, n, 2.8));
                // It gives way to land that is too low to hold it, and to high land.
                m += 0.3 * Math.max(0, water - natural[n]) + 0.05 * Math.max(0, natural[n] - water - 3);
                double along = along(n);
                if (m < 1 && along >= pool.from() - 0.5 && along < pool.to() - 0.5) level[n] = water;
            });
        }
    }

    /** Dries up water that hangs together with no other, and what stands over the sea or land that can't hold it. */
    private void dry() {
        for (int c = 0; c < level.length; c++) if (wet(c) && level[c] == sea && natural[c] < sea) level[c] = NONE;
        boolean[] seen = new boolean[level.length];
        int[] queue = new int[level.length];
        int count = 1;
        int start = index((int) Math.floor(course.x[1]), (int) Math.floor(course.z[1]));
        queue[0] = start;
        seen[start] = true;
        for (int i = 0; i < count; i++) {
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(queue[i], side);
                if (n < 0 || seen[n] || !wet(n)) continue;
                seen[n] = true;
                queue[count++] = n;
            }
        }
        for (int c = 0; c < level.length; c++) if (!seen[c]) level[c] = NONE;
    }

    /** Works out how deep the water stands everywhere: one block at a lip, and most in the middle of a pool below a fall. */
    private void beds() {
        float[] in = new float[level.length];
        Arrays.fill(in, 9);
        for (int c = 0; c < level.length; c++) {
            if (wet(c)) continue;
            spread(c, 5, (n, far) -> in[n] = Math.min(in[n], far));
        }
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            boolean lip = false;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (n < 0 || !wet(n)) continue;
                lip |= level[n] < level[c];
                if (level[n] > level[c]) spill[c] = Math.max(spill[c], level[n]);
            }
            double down = lip ? 1 : 1 + 0.62 * (in[c] - 0.9) + 0.6 * noise(BED_SALT, c, 4);
            double fall = Math.hypot(x(c) + 0.5 - fallX, z(c) + 0.5 - fallZ);
            if (!lip) down += 1.2 * Math.exp(-fall * fall / 26) * Math.min(1, in[c] / 2.5);
            bed[c] = level[c] - (int) Math.clamp(Math.round(down), 1, 4);
        }
    }

    /** Shapes the ground around the water: held beside it, and rising from it in a soft bowl. */
    private void shores() {
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) continue;
            boolean shore = false;
            for (int i = -1; i <= 1 && !shore; i++) for (int j = -1; j <= 1; j++) shore |= !wet(index(x(c) + i, z(c) + j));
            if (!shore) continue;
            int at = level[c];
            spread(c, BESIDE, (n, far) -> {
                off[n] = Math.min(off[n], far);
                if (wet(n)) return;
                double past = Math.max(0, far - 1.5);
                double falls = (0.8 * past + 0.22 * past * past) * (1 + 0.4 * noise(SHORE_SALT, n, 6));
                // The sea needs nothing to hold it.
                if (at > sea || natural[n] >= sea) low[n] = Math.max(low[n], at - (int) Math.floor(past == 0 ? 0 : 0.5 + falls));
                double rises = (0.62 * past + 0.1 * past * past) * (1 + 0.4 * noise(SHORE_SALT + 1, n, 7));
                high[n] = Math.min(high[n], at + (int) Math.round(0.35 + rises));
            });
        }
        for (int c = 0; c < level.length; c++) if (high[c] < low[c]) high[c] = low[c];
    }

    /** What is wrong with the water, or null. */
    private String wrong() {
        int dams = 0;
        int raised = 0;
        int falling = 0;
        for (int c = 0; c < level.length; c++) {
            if (!wet(c)) {
                int up = ground(c) - Math.max(natural[c], sea);
                if (up > 0) raised += up;
                if (up > RAISED) dams++;
                continue;
            }
            if (spill[c] != NONE) falling++;
            for (int[] side : CoralFalls.SIDES) {
                int n = beside(c, side);
                if (wet(n)) {
                    if (level[n] == level[c] - 1) return "one step";
                    if (level[n] < level[c] && bed[c] != level[c] - 1) return "deep lip";
                } else if (level[c] != sea) {
                    if (open(n)) return "open";
                    if (ground(n) < level[c]) return "not held";
                } else if (!open(n) && ground(n) < sea) return "not held by the shore";
            }
        }
        if (dams > DAMS) return "dam " + dams;
        if (raised > 30 + 1.2 * course.count) return "heaped " + raised;
        int foot = index((int) Math.floor(fallX), (int) Math.floor(fallZ));
        boolean lands = false;
        for (int i = -3; i <= 3; i++) for (int j = -3; j <= 3; j++) {
            int n = index(x(foot) + i, z(foot) + j);
            lands |= wet(n) && spill[n] - level[n] == course.drop;
        }
        return !lands || falling < 3 ? "dry" : null;
    }

    /** Finds the middle of where the water of the main fall lands. */
    private void landing() {
        int best = -1;
        int broad = 0;
        double least = Double.MAX_VALUE;
        for (int c = 0; c < level.length; c++) {
            if (!wet(c) || spill[c] == NONE || spill[c] - level[c] < course.drop) continue;
            broad++;
            double far = Math.hypot(x(c) + 0.5 - fallX, z(c) + 0.5 - fallZ);
            if (far >= least) continue;
            least = far;
            best = c;
        }
        double dx = course.x[Math.min(course.count - 1, course.main + 3)] - course.x[course.main - 1];
        double dz = course.z[Math.min(course.count - 1, course.main + 3)] - course.z[course.main - 1];
        Direction way = Math.abs(dx) > Math.abs(dz) ? dx > 0 ? Direction.EAST : Direction.WEST : dz > 0 ? Direction.SOUTH : Direction.NORTH;
        impact = new WaterfallEffects.Impact(new BlockPos(x(best), level[best] + 1, z(best)), Math.clamp(broad, 1, 13), course.drop, way);
    }

    // --- telling about it ---

    String describe() {
        return String.format(Locale.ROOT, "mushroom fall at %.0f %d %.0f: %d high in %d steps, the main one %d, brook %d long to %s, %d giants, %d shelves, %d lights, %.0f %% red, %s%s",
                fallX, course.level[course.main], fallZ, course.height(), course.steps, course.drop, course.count, course.sea ? "the sea" : "a pool", giants, shelves,
                lights, 100 * red, earthen ? "earth" : "rock", spout == null ? "" : ", water off a cap at " + spout.toShortString());
    }

    /** Where to stand to see it: a position, yaw and pitch. */
    String view(int which) {
        int k = course.main;
        int to = Math.min(course.count - 1, k + 10);
        double way = Math.atan2(course.z[to] - course.z[k], course.x[to] - course.x[k]) + switch (which) {
            case 1 -> 0.9;
            case 2 -> -0.9;
            default -> 0;
        };
        double far = which == 3 ? 34 : which == 0 ? 21 : 19;
        double x = fallX + far * Math.cos(way);
        double z = fallZ + far * Math.sin(way);
        double y = course.level[k] + (which == 3 ? 26 : 9);
        double yaw = Math.toDegrees(Math.atan2(-(fallX - x), fallZ - z));
        double pitch = Math.toDegrees(Math.atan2(y + 1.6 - course.level[k] - 0.6 * course.drop, far));
        return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", x, y, z, yaw, pitch);
    }

    static boolean same(MushroomBrook a, MushroomBrook b) {
        return a == b || a != null && b != null && a.x0 == b.x0 && a.z0 == b.z0 && a.deep == b.deep && a.course.same(b.course) && Arrays.equals(a.level, b.level)
                && Arrays.equals(a.bed, b.bed) && Arrays.equals(a.low, b.low) && Arrays.equals(a.high, b.high) && a.grown.equals(b.grown);
    }
}
