package wherewaterfalls;

import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Gives every high fall water it can come from. Where one drop follows close behind another, the upper one moves back
 * up the course, so that level water lies between the two. Above the lip that water spreads into a pool, as wide and as
 * long as suits the width and height of the fall, but on each side only as far as the land there lies level with it.
 */
final class WatercourseHeads {
    private static final long SALT = 0x4865616473576174L;
    /** The lowest fall that needs water of its own above it. */
    private static final int HIGH = 5;
    /** The most level water a fall needs before it, on a brook and on a river, in path points. */
    private static final int BROOK_LEAD = 17;
    private static final int RIVER_LEAD = 26;
    /** How much deeper than the ground the channel may be cut for that. */
    private static final int BROOK_CUT = 9;
    private static final int RIVER_CUT = 13;
    /** The level water between two falls that follow each other down a steep slope, and how deep that may be cut. */
    private static final int LEAST_LEAD = 9;
    private static final int DEEPEST = 24;
    /** Drops at most this far apart become one step. */
    private static final int ONE = 3;
    /** Path points at the start of a course in which no drop is moved: they belong to its first water. */
    private static final int START = 7;
    /** Half the width of the widest pool. */
    private static final float BROOK_WIDEST = 9;
    private static final float RIVER_WIDEST = 15;
    /** The shortest stretch of level water that is worth widening. */
    private static final int SHORTEST = 5;
    /** Path points right by a lip over which the shores keep to its width, and over which they come loose. */
    private static final int CALM = 1;
    private static final float LOOSE = 3;
    /** How much a shore moves from one path point to the next at the most. */
    private static final float SPREAD = 0.9F;
    /** How far below and above the water the land beside it may lie. */
    private static final int LOWEST = 1;
    private static final int HIGHEST = 6;
    /** Path points from which on another stretch of the course counts as another bend, and the land left between them. */
    private static final int BEND = 20;
    private static final float APART = 6;

    private WatercourseHeads() {}

    /**
     * Moves drops that lie close above a high fall further up the course. Water is only ever lowered.
     *
     * @param ground the height of the land at each path point
     * @param from   the first path point past water the land already has
     */
    static void lead(int[] level, int[] ground, boolean river, int from, long seed) {
        int least = from + START;
        int i = level.length - 1;
        while (i > least) {
            if (level[i] >= level[i - 1]) {
                i--;
                continue;
            }
            // All drops that become one step with this one.
            int foot = level[i];
            int first = i;
            for (int j = i - 1; j > 0 && first - j <= ONE; j--) if (level[j] < level[j - 1]) first = j;
            int above = level[first - 1];
            int high = above - foot;
            i = first - 1;
            if (high < HIGH) continue;
            int before = i;
            while (before > 0 && level[before] >= level[before - 1]) before--;
            if (before <= least) continue;
            double wanted = 4 + 0.7 * high + 5 * unit(seed, first);
            // A low ledge above a fall looks like part of its water.
            if (level[before - 1] - above <= 2) wanted *= 0.6;
            int lead = (int) Math.min(river ? RIVER_LEAD : BROOK_LEAD, wanted);
            int cut = (river ? RIVER_CUT : BROOK_CUT) + Math.min(4, high / 5);
            int to = before;
            while (to > least && first - to < lead
                    && ground[to - 1] - above <= (first - to < LEAST_LEAD ? DEEPEST : cut)) to--;
            Arrays.fill(level, to, before, above);
            i = Math.max(to, 1);
        }
    }

    /** Half the width of a lip for each path point of level water before it, and what it may have at the least. */
    private static final float LIP_LEAD = 0.5F;
    private static final float LEAST_LIP = 1.5F;

    /** Draws the lips of high falls in where the land is too steep for enough water above them. */
    static List<Step> fit(List<Step> steps, float[] half) {
        List<Step> fitted = new ArrayList<>(steps);
        for (int k = 1; k < steps.size(); k++) {
            Step step = steps.get(k);
            Step before = steps.get(k - 1);
            if (step.drop() < HIGH || step.style() != Style.CURTAIN && step.style() != Style.VEIL) continue;
            float most = Math.max(half[step.index()] + 0.5F, LEAST_LIP + LIP_LEAD * (step.index() - before.index()));
            if (step.lip() > most) fitted.set(k, step.with(step.style(), most, step.radius(), step.recess()));
        }
        return fitted;
    }

    /**
     * Widens the level water above high falls.
     *
     * @param shore how far the water reaches beyond its usual width on the right and left of each path point
     * @param source the water the course starts from, or null
     * @param from  the first path point past water the land already has
     */
    static void spread(List<Step> steps, float[] xs, float[] zs, int[] level, float[] half, int[] depth, float[][] shore,
                       SourceWater source, WatercourseTerrain terrain, boolean river, int from, long seed) {
        for (int k = 0; k < steps.size(); k++) {
            Step step = steps.get(k);
            if (step.drop() < HIGH || step.style() == Style.CHASM || step.style() == Style.BOWL) continue;
            int back = CALM + (step.style() == Style.HORSESHOE ? step.radius() + step.recess() : step.recess());
            int last = Math.min(step.index() - 1 - back, level.length - 1);
            int first = Math.max(from, k == 0 ? 0 : steps.get(k - 1).index() + 2);
            if (last - first < SHORTEST - 1) continue;
            double much = unit(seed + 1, step.index());
            float wide = (float) Math.min(river ? RIVER_WIDEST : BROOK_WIDEST,
                    step.lip() * (0.95 + 0.45 * much) + 0.12 * step.drop() + 1);
            float length = (float) (wide * (1.5 + 0.7 * unit(seed + 2, step.index())) + 0.3 * step.drop());
            int start = Math.max(first, (int) (last - length));
            float[] reach = new float[last - start + 1];
            for (int side = 0; side < 2; side++) {
                for (int j = 0; j < reach.length; j += 2) {
                    int i = start + j;
                    double loose = Math.min(1, (last - i + 1) / LOOSE);
                    double fade = WatercourseBanks.fade(Math.clamp((length - (last - i)) / (0.45 * length), 0.0, 1.0));
                    double bays = 1 + 0.35 * WatercourseBanks.noise(seed + 3 + side, i / 6.0, 0.5);
                    double wanted = wide * loose * fade * bays;
                    if (source != null && level[i] < source.level) wanted = Math.min(wanted, source.room(xs[i], zs[i]));
                    float room = room(xs, zs, level, half, i, side, (float) wanted - half[i], terrain);
                    reach[j] = room;
                    if (j + 1 < reach.length) reach[j + 1] = room;
                }
                for (int j = 1; j < reach.length; j++) reach[j] = Math.min(reach[j], reach[j - 1] + SPREAD);
                for (int j = reach.length - 2; j >= 0; j--) reach[j] = Math.min(reach[j], reach[j + 1] + SPREAD);
                for (int j = 0; j < reach.length; j++) {
                    int i = start + j;
                    if (reach[j] <= shore[side][i]) continue;
                    shore[side][i] = reach[j];
                    if (reach[j] > 2 && last - i > 2) depth[i] = Math.max(depth[i], 3);
                }
            }
        }
    }

    /** How much further the water can reach on one side of a path point before the land falls away or stands too high. */
    private static float room(float[] xs, float[] zs, int[] level, float[] half, int i, int side, float wanted,
                              WatercourseTerrain terrain) {
        if (wanted <= 0.5F) return 0;
        // Another bend of the same course at another height keeps its own banks.
        for (int j = 0; j < xs.length; j += 2) {
            if (Math.abs(j - i) < BEND || level[j] == level[i]) continue;
            wanted = Math.min(wanted, (float) Math.hypot(xs[j] - xs[i], zs[j] - zs[i]) - half[j] - half[i] - APART);
        }
        int a = Math.max(0, i - 4);
        int b = Math.min(xs.length - 1, i + 4);
        double dx = xs[b] - xs[a];
        double dz = zs[b] - zs[a];
        double way = Math.max(1.0E-3, Math.hypot(dx, dz)) * (side == 0 ? 1 : -1);
        float most = 0;
        // Outwards from the channel, so nothing on the way there stands in the water or lies below it.
        for (float out = Math.min(1.5F, wanted); wanted > 0.5F; out = Math.min(out + 1.5F, wanted)) {
            double far = half[i] + out + 1;
            int floor = terrain.floor((int) Math.floor(xs[i] - dz / way * far), (int) Math.floor(zs[i] + dx / way * far));
            if (floor < level[i] - LOWEST || floor > level[i] + HIGHEST) break;
            most = out;
            if (out >= wanted) break;
        }
        return most;
    }

    /** A number from 0 to 1 that belongs to one place of a course. */
    private static double unit(long seed, int at) {
        return (WatercoursePlanner.mix(seed ^ SALT, at, 7) >>> 11) * 0x1.0p-53;
    }
}
