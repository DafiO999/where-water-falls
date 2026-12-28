package wherewaterfalls;

import wherewaterfalls.WatercourseShape.Step;

/**
 * The lie of the bed under a course, column by column. Like a river of the game's own it goes down from the shore in a
 * short, even slope to a broad and mostly level bed. That changes only softly and over long ways: it lies a little deeper
 * in a channel that keeps to the outside of bends, and where falls wash out the ground they land on. How deep a stretch
 * is on the whole comes from the course, and the soft changes from noise over the land, so columns agree in whatever
 * order they are asked.
 */
final class WatercourseFloor {
    private static final long SALT = 0x466C6F6F72426564L;
    /** Path points over which one depth goes over into the next. */
    private static final int EASE = 5;
    /** How far apart the soft rises and hollows of a bed lie. Closer together they would cover it in little steps. */
    private static final double SOFT = 19;

    private final long seed;
    private final boolean river;
    /** How deep the course is on the whole at each path point. */
    private final float[] deep;
    /** How sharply it bends there; see {@link WatercourseReaches#lean}. */
    private final float[] lean;

    /** The same floor for a course some of whose stretches were laid anew. */
    WatercourseFloor with(int[] level, int[] depth, float[] lean) {
        return new WatercourseFloor(seed ^ SALT, 0, river, level, depth, lean);
    }

    float[] lean() {
        return lean.clone();
    }

    /** @param course a number of the course's own, so the channels of two courses wander differently */
    WatercourseFloor(long seed, long course, boolean river, int[] level, int[] depth, float[] lean) {
        this.seed = seed ^ SALT ^ course * 0x9E3779B97F4A7C15L;
        this.river = river;
        this.lean = lean;
        int count = depth.length;
        deep = new float[count];
        for (int i = 0; i < count; i++) {
            float sum = 0;
            int near = 0;
            for (int j = Math.max(0, i - EASE); j <= Math.min(count - 1, i + EASE); j++) {
                // Water at another level is another pool.
                if (level[j] != level[i]) continue;
                sum += depth[j];
                near++;
            }
            deep[i] = sum / near;
        }
    }

    /**
     * How deep the water of a column is.
     *
     * @param index  the path point nearest to it
     * @param right  how far to the right of the path it lies
     * @param half   half the width of the water there
     * @param shore  how far it lies from the shore
     * @param island how far it lies from an island, or more than that matters
     * @param fall   the fall whose pool this is, or null
     */
    int depth(int index, int x, int z, double right, double half, double shore, double island, Step fall) {
        double most = deep[index];
        double past = fall == null ? 0 : fall.past(x, z);
        // A horseshoe's pool reaches back above its lip, beside path points of the water above.
        if (fall != null && index < fall.index()) most = Math.max(most, fall.plunge() * 0.8);
        // Broad water is never as shallow all over as a brook.
        double top = Math.max(most, Math.min(1.3 + 0.3 * half, river ? 4.2 : 3.6));
        double wander = half * 0.55 * Math.clamp(1.7 * WatercourseBanks.noise(seed, index / (7 + 2 * half), 0.5), -1.0, 1.0);
        double channel = Math.clamp(wander - 0.5 * half * lean[index], -0.65 * half, 0.65 * half);
        double middle = WatercourseBanks.fade(Math.clamp(1.15 - Math.abs(right - channel) / (0.6 * half + 1.2), 0.0, 1.0));
        double deepness = top * (0.8 + 0.2 * middle) + Math.min(0.7, 0.25 * top) * soft(seed + 2, x, z);
        // Narrow water has no room for broad shallows.
        double slope = (river ? 1.0 : 0.85) + 0.25 * soft(seed + 4, x, z) + 0.4 * Math.max(0, 3 - half);
        double shallows = 0.7 + slope * shore;
        if (fall != null) {
            // Under a fall the ground is washed out, the wider the higher it is.
            double reach = Math.min(3 + 0.45 * fall.drop(), river ? 12 : 9);
            double washed = (fall.plunge() + 0.4) * (1 - WatercourseBanks.fade(Math.clamp((past - 1.5) / reach, 0.0, 1.0)));
            deepness = Math.max(deepness, washed);
            shallows = Math.max(shallows, Math.min(washed, 0.7 + 1.2 * shore));
        }
        double least = Math.min(shallows, 0.9 + 0.9 * island);
        return Math.clamp((int) Math.floor(Math.min(deepness, least) + 0.5), 1, (int) Math.ceil(top) + 1);
    }

    /** The soft rises and hollows of a broad bed, from -1 to 1. */
    static double soft(long seed, int x, int z) {
        // Turned and bent, or the edges between two depths would run straight along the grid of the noise.
        double bentX = x + 5 * WatercourseBanks.noise(seed + 101, x / 11.0, z / 11.0);
        double bentZ = z + 5 * WatercourseBanks.noise(seed + 102, x / 11.0, z / 11.0);
        return WatercourseBanks.noise(seed, (0.8 * bentX + 0.6 * bentZ) / SOFT, (0.8 * bentZ - 0.6 * bentX) / SOFT);
    }

    /** A column of still water without the single block its bed stands above, or lies below, that of all four beside it. */
    static WatercourseFeature.Column even(WatercourseFeature.Column[][] raw, int rx, int rz) {
        var column = raw[rx][rz];
        if (column.recessed() || column.shaft()) return column;
        int lowest = Integer.MAX_VALUE;
        int highest = Integer.MIN_VALUE;
        for (int side = 0; side < 4; side++) {
            var beside = raw[rx + (side == 0 ? 1 : side == 1 ? -1 : 0)][rz + (side == 2 ? 1 : side == 3 ? -1 : 0)];
            if (beside.kind() != WatercourseFeature.Kind.WATER || beside.level() != column.level() || beside.recessed()
                    || beside.shaft()) return column;
            lowest = Math.min(lowest, beside.bed());
            highest = Math.max(highest, beside.bed());
        }
        int bed = Math.clamp(column.bed(), lowest, highest);
        return bed == column.bed() ? column : new WatercourseFeature.Column(column.kind(), column.level(), bed, column.excess(),
                column.ease(), column.foot(), column.stand(), column.top(), column.sheer(), column.roof(),
                column.under(), column.floor(), column.theme(), column.wide(), column.course(), column.face());
    }

    /** Whether another floor of the same course came out the same, for the debug command. */
    static boolean same(WatercourseFloor a, WatercourseFloor b) {
        if (a == null || b == null) return a == b;
        return a.seed == b.seed && a.river == b.river && java.util.Arrays.equals(a.deep, b.deep)
                && java.util.Arrays.equals(a.lean, b.lean);
    }
}
