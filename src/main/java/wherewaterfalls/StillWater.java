package wherewaterfalls;

import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.Arrays;

/**
 * One body of still water that {@link RiverPonds} or {@link RiverMouths} lays beside a course, worked out once for every
 * column it reaches: its water with the depth in each column, the dry ground standing in it, and the shore around.
 *
 * <p>Its columns are laid over those of the courses. Water of a course always stays, and its banks only give way as far
 * as the still water needs.
 */
final class StillWater {
    /** What the water is a part of. */
    enum Form { LAKE, POND, OXBOW, MARSH, MOUTH }

    /** Land around the water, which is shaped as its shore. */
    static final byte SHORE = 0;
    static final byte WATER = 1;
    /** Water in which plants may stand close together, and which is mud below. */
    static final byte REEDS = 2;
    /** A narrow run from or to the course. */
    static final byte RUN = 3;
    /** Dry ground in the water: level with it, a block above it, or rising to its middle. */
    static final byte TUSSOCK = 4;
    static final byte ISLAND = 5;
    /** Sand or gravel laid down in a river's mouth. */
    static final byte BAR = 6;
    /** Water the land has by itself. */
    static final byte SEA = 7;

    /** How far around the water the ground is shaped. */
    static final int AROUND = 11;
    /** The square of how far from the water distances are told. */
    private static final int SHORES = (AROUND + 5) * (AROUND + 5);
    /** Distances are kept in parts of a block. */
    private static final double PARTS = 10;
    private static final long SHORE_SALT = 0x5374696C6C536872L;

    final Form form;
    final int x0;
    final int z0;
    final int width;
    final int length;
    /** The highest of its levels; the others are kept as how far they lie below. */
    final int level;
    final WatercourseTheme theme;
    /** The path point of the course it belongs to. */
    final int at;
    private final byte[] mark;
    private final byte[] depth;
    /** How far below {@link #level} the water in a column lies, or that nearest to it. */
    private final byte[] lower;
    /** How far a dry column lies from the water, and one with water from the shore. */
    private final byte[] away;
    /** How many columns of water there are, and where their middle lies. */
    final int area;
    final double middleX;
    final double middleZ;
    /** What it has besides plain water, for the debug command. */
    final String extra;

    private StillWater(Canvas canvas, Form form, WatercourseTheme theme, int at, String extra) {
        this.form = form;
        this.theme = theme;
        this.at = at;
        this.extra = extra;
        x0 = canvas.x0;
        z0 = canvas.z0;
        width = canvas.width;
        length = canvas.length;
        mark = canvas.mark;
        depth = canvas.depth;
        int size = width * length;
        int highest = Integer.MIN_VALUE;
        int count = 0;
        double sumX = 0;
        double sumZ = 0;
        for (int i = 0; i < size; i++) {
            if (!wet(mark[i])) continue;
            highest = Math.max(highest, canvas.level[i]);
            if (mark[i] == SEA || canvas.course[i]) continue;
            count++;
            sumX += x0 + i / length;
            sumZ += z0 + i % length;
        }
        level = highest;
        area = count;
        middleX = count == 0 ? x0 + width / 2.0 : sumX / count;
        middleZ = count == 0 ? z0 + length / 2.0 : sumZ / count;
        lower = new byte[size];
        away = new byte[size];
        int[] near = new int[size];
        // The land's own shores stay as they are, but how high a bar is follows from all water around it.
        float[] dry = distances(canvas, mark -> wet(mark) && mark != SEA, near, SHORES);
        int[] beside = near.clone();
        boolean sea = false;
        for (byte mark : canvas.mark) sea |= mark == SEA;
        if (sea) {
            float[] all = distances(canvas, StillWater::wet, beside, SHORES);
            for (int i = 0; i < size; i++) {
                if (mark[i] != BAR) continue;
                dry[i] = all[i];
                near[i] = beside[i];
            }
        }
        for (int i = 0; i < size; i++) {
            if (wet(mark[i])) lower[i] = (byte) (highest - canvas.level[i]);
            else if (near[i] >= 0) lower[i] = (byte) (highest - canvas.level[near[i]]);
            away[i] = (byte) Math.min(127, Math.round(PARTS * (dry[i] - 0.5)));
        }
        float[] in = distances(canvas, mark -> !wet(mark), near, Integer.MAX_VALUE);
        for (int i = 0; i < size; i++) {
            if (wet(mark[i])) away[i] = (byte) Math.min(127, Math.round(PARTS * (in[i] - 0.5)));
        }
    }

    static boolean wet(byte mark) {
        return mark == WATER || mark == REEDS || mark == RUN || mark == SEA;
    }

    private interface Marks {
        boolean wanted(byte mark);
    }

    /** How far each column lies from the nearest one with such a mark, and which that is. */
    private static float[] distances(Canvas canvas, Marks marks, int[] near, int most) {
        int w = canvas.width;
        int l = canvas.length;
        int[] far = new int[w * l];
        Arrays.fill(far, Integer.MAX_VALUE);
        Arrays.fill(near, -1);
        for (int i = 0; i < far.length; i++) {
            if (!marks.wanted(canvas.mark[i])) continue;
            far[i] = 0;
            near[i] = i;
        }
        // Each column asks those beside it for the nearest they know, in both directions. The second time around the
        // distances to the column found are true ones nearly everywhere.
        for (int pass = 0; pass < 4; pass++) {
            int step = (pass & 1) == 0 ? -1 : 1;
            for (int row = 0; row < w; row++) {
                int a = step < 0 ? row : w - 1 - row;
                int before = a + step >= 0 && a + step < w ? (a + step) * l : -1;
                for (int column = 0; column < l; column++) {
                    int b = step < 0 ? column : l - 1 - column;
                    int i = a * l + b;
                    if (far[i] == 0) continue;
                    // The three behind it in the row before, and the one before it in its own.
                    for (int side = -1; side <= 2; side++) {
                        int nb = side < 2 ? b + side : b + step;
                        if (side < 2 && before < 0 || nb < 0 || nb >= l) continue;
                        int from = near[side < 2 ? before + nb : a * l + nb];
                        if (from < 0) continue;
                        int da = a - from / l;
                        int db = b - from % l;
                        int d = da * da + db * db;
                        // Nothing asks what lies farther from the water than its shore reaches.
                        if (d > most) continue;
                        if (d < far[i] || d == far[i] && canvas.level[from] > canvas.level[near[i]]) {
                            far[i] = d;
                            near[i] = from;
                        }
                    }
                }
            }
        }
        float[] away = new float[far.length];
        for (int i = 0; i < far.length; i++) away[i] = far[i] == Integer.MAX_VALUE ? 1000 : (float) Math.sqrt(far[i]);
        return away;
    }

    /** The land a body of water is drawn on before it is finished. */
    static final class Canvas {
        final int x0;
        final int z0;
        final int width;
        final int length;
        final byte[] mark;
        final byte[] depth;
        final int[] level;
        /** Columns that hold the course's own water. */
        final boolean[] course;

        Canvas(double minX, double minZ, double maxX, double maxZ) {
            x0 = (int) Math.floor(minX) - AROUND - 2;
            z0 = (int) Math.floor(minZ) - AROUND - 2;
            width = (int) Math.ceil(maxX) + AROUND + 3 - x0;
            length = (int) Math.ceil(maxZ) + AROUND + 3 - z0;
            mark = new byte[width * length];
            depth = new byte[width * length];
            level = new int[width * length];
            course = new boolean[width * length];
        }

        /** The index of a column with room for a shore around it, or -1. */
        int at(int x, int z) {
            int a = x - x0;
            int b = z - z0;
            return a < AROUND + 1 || b < AROUND + 1 || a >= width - AROUND - 1 || b >= length - AROUND - 1 ? -1 : a * length + b;
        }

        byte markAt(int x, int z) {
            int i = at(x, z);
            return i < 0 ? SHORE : mark[i];
        }

        void water(int x, int z, int level, byte mark) {
            int i = at(x, z);
            if (i < 0) return;
            this.mark[i] = mark;
            this.level[i] = level;
        }

        void dry(int x, int z, byte mark) {
            int i = at(x, z);
            if (i >= 0) this.mark[i] = mark;
        }

        /** Gives every column of water a depth by how far it lies from the shore. */
        void deepen(double most, long seed) {
            float[] in = distances(this, mark -> !wet(mark), new int[mark.length], Integer.MAX_VALUE);
            for (int i = 0; i < mark.length; i++) {
                if (!wet(mark[i])) continue;
                int x = x0 + i / length;
                int z = z0 + i % length;
                double off = in[i] - 0.5 + 0.9 * WatercourseBanks.noise(seed ^ SHORE_SALT, x / 5.5, z / 5.5);
                // A flat shelf along the shore, then a slope that flattens out again.
                double down = 1 + (off < 1.4 ? 0 : Math.min(1.1, 0.75 * (off - 1.4) + 0.35)) + Math.max(0, off - 4) * 0.33;
                if (mark[i] == REEDS || mark[i] == RUN) down = Math.min(down, off > 1.6 ? 2 : 1);
                depth[i] = (byte) Math.clamp((int) Math.floor(down), 1, Math.max(1, (int) most));
            }
        }

        /** Turns small waters that nothing joins to the others back into ground of a kind. */
        void drop(int fewest, byte to) {
            boolean[] seen = new boolean[mark.length];
            int[] group = new int[mark.length];
            for (int start = 0; start < mark.length; start++) {
                if (seen[start] || !wet(mark[start])) continue;
                int count = 0;
                boolean kept = false;
                group[count++] = start;
                seen[start] = true;
                for (int g = 0; g < count; g++) {
                    kept |= course[group[g]] || mark[group[g]] == SEA;
                    int a = group[g] / length;
                    int b = group[g] % length;
                    for (int side = 0; side < 4; side++) {
                        int na = a + (side == 0 ? 1 : side == 1 ? -1 : 0);
                        int nb = b + (side == 2 ? 1 : side == 3 ? -1 : 0);
                        if (na < 0 || nb < 0 || na >= width || nb >= length) continue;
                        int n = na * length + nb;
                        if (seen[n] || !wet(mark[n])) continue;
                        seen[n] = true;
                        group[count++] = n;
                    }
                }
                if (kept || count >= fewest) continue;
                for (int g = 0; g < count; g++) mark[group[g]] = to;
            }
        }

        StillWater finish(Form form, WatercourseTheme theme, int at, String extra) {
            return new StillWater(this, form, theme, at, extra);
        }
    }

    // --- what it makes of a column ---

    private int index(int x, int z) {
        int a = x - x0;
        int b = z - z0;
        return a < 0 || b < 0 || a >= width || b >= length ? -1 : a * length + b;
    }

    boolean touches(int minX, int minZ, int maxX, int maxZ) {
        return x0 <= maxX && minX < x0 + width && z0 <= maxZ && minZ < z0 + length;
    }

    /** What a column is to it. */
    byte mark(int x, int z) {
        int i = index(x, z);
        return i < 0 ? SHORE : mark[i];
    }

    /** How far a dry column lies from the water, and one with water from the shore. */
    double away(int x, int z) {
        int i = index(x, z);
        return i < 0 ? Double.MAX_VALUE : away[i] / PARTS;
    }

    /** The surface of the water in a column, or of that nearest to it. */
    int level(int x, int z) {
        int i = index(x, z);
        return i < 0 ? level : level - lower[i];
    }

    int depth(int x, int z) {
        int i = index(x, z);
        return i < 0 ? 0 : depth[i];
    }

    /** How far above the water ground so far away may stand: a gentle slope that gets steeper further out. */
    static double rise(double away) {
        return 0.35 + 0.45 * away + 0.06 * away * away;
    }

    /** How far below it the ground may lie before it is built up. */
    static double fall(double away) {
        double off = Math.max(0, away - 1.4);
        return 0.5 * off + 0.075 * off * off;
    }

    /** What becomes of a column, given what the courses make of it. */
    Column column(int x, int z, Column under, long course, long seed) {
        int i = index(x, z);
        if (i < 0) return under;
        int water = level - lower[i];
        byte mark = this.mark[i];
        if (wet(mark)) {
            if (under.kind() == Kind.WATER && under.level() == water && !under.recessed() && !under.shaft() && !under.cove()
                    && !under.hole() && under.face() == null && under.bed() > water - depth[i] && under.course() == course) {
                // The bed of a course goes down into the lake around it.
                return new Column(Kind.WATER, water, water - depth[i], under.excess(), under.ease(), under.foot(), under.stand(),
                        under.top(), under.sheer(), under.roof(), under.under(), under.floor(), under.theme(), under.wide(),
                        under.course(), null);
            }
            if (under.wet()) return under;
            if (mark == SEA) {
                if (!edge(i)) return under;
                return new Column(Kind.OUTLET, water, water - 1, 0, 0, water, water, 0, Integer.MIN_VALUE, 0, 0, theme, true, course);
            }
            return Column.water(water, water - depth[i], theme, false, course);
        }
        if (under.wet()) return under;
        double off = away[i] / PARTS;
        if (mark != SHORE) {
            double up = mark == TUSSOCK ? 0 : mark == BAR ? Math.min(1, 0.4 * off)
                    : Math.min(2.4, 0.3 + 0.5 * off + 0.5 * WatercourseBanks.noise(seed ^ SHORE_SALT + 2, x / 4.0, z / 4.0));
            return Column.bank(water, Math.max(0.5, off), HorseshoeLakes.ISLAND, water, water + Math.max(0, up), 0, theme, course);
        }
        if (off >= AROUND) return under;
        // The shore is steeper in some places and flatter in others.
        double wide = off * (1 + 0.28 * WatercourseBanks.noise(seed ^ SHORE_SALT + 1, x / 10.0, z / 10.0));
        double low = water - fall(wide);
        double high = water + rise(wide);
        if (under.kind() == Kind.NONE) {
            return Column.bank(water, Math.max(0.5, off), WatercourseBanks.ease(off, AROUND), water, low, 0, theme, course)
                    .between(low, high);
        }
        if (HorseshoeLakes.island(under) || under.sheer() > 0) return under;
        double stand = Math.max(low, under.stand());
        double top = Math.max(stand, Math.min(high, under.filled() ? Double.MAX_VALUE : under.top()));
        boolean nearer = off < under.excess();
        double excess = Math.max(0.5, Math.min(off, under.excess()));
        return Column.bank(nearer ? water : under.level(), excess, WatercourseBanks.ease(excess, AROUND),
                nearer ? water : under.foot(), stand, 0, nearer ? theme : under.theme(), under.course()).between(stand, top);
    }

    /** Whether a column of the land's own water lies right beside anything else. */
    private boolean edge(int i) {
        int a = i / length;
        int b = i % length;
        for (int na = Math.max(0, a - 1); na <= Math.min(width - 1, a + 1); na++) {
            for (int nb = Math.max(0, b - 1); nb <= Math.min(length - 1, b + 1); nb++) {
                if (mark[na * length + nb] != SEA) return true;
            }
        }
        return false;
    }

    static boolean same(StillWater a, StillWater b) {
        return a.form == b.form && a.level == b.level && a.x0 == b.x0 && a.z0 == b.z0 && a.width == b.width
                && Arrays.equals(a.mark, b.mark) && Arrays.equals(a.depth, b.depth) && Arrays.equals(a.lower, b.lower);
    }
}
