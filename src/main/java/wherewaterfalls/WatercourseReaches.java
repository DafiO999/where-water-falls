package wherewaterfalls;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Makes one stretch of a course unlike the next. Level water spreads into slow reaches and draws together into
 * narrows, seldom parting around a small island. In a bend the outer side is deep and washed out, and the inner one
 * shoals. Falls, their pools and both ends of a course keep the shape they are given elsewhere.
 */
final class WatercourseReaches {
    private static final long SALT = 0x5265616368576174L;
    /** The narrowest a channel gets, as half its width. */
    private static final float NARROWEST = 1.0F;
    /** Path points beside a drop where the water keeps its width, and over which it comes loose from it. */
    private static final int CALM = 3;
    private static final int EASE = 7;
    /** Path points an island keeps clear of drops and of either end of its course. */
    private static final int ISLAND_ROOM = 14;
    private static final int ISLAND_END = 28;
    /** Water on either side of an island, at the least. */
    private static final float ISLAND_CHANNEL = 1.9F;
    /** How sharply a course turns, in radians, where its bed leans the most. */
    private static final double SHARP = 0.8;

    private WatercourseReaches() {}

    /** An island in the middle of the water: an oval along the way the water runs, with a ragged edge. */
    record Island(double x, double z, double dx, double dz, double length, double width, long seed) {
        /** How far a column lies inside the island's edge, or 0 when it is no part of it. */
        double inside(int px, int pz) {
            double ox = px + 0.5 - x;
            double oz = pz + 0.5 - z;
            double along = ox * dx + oz * dz;
            double across = oz * dx - ox * dz;
            double out = Math.hypot(along / length, across / width) + 0.22 * WatercourseBanks.noise(seed, px / 2.2, pz / 2.2);
            return out >= 1 ? 0 : 0.2 + (1 - out) * width;
        }

        /** About how far a column in the water lies from the island. */
        double off(int px, int pz) {
            double ox = px + 0.5 - x;
            double oz = pz + 0.5 - z;
            return Math.max(0, Math.hypot((ox * dx + oz * dz) / length, (oz * dx - ox * dz) / width) - 1) * width;
        }
    }

    /**
     * Widens and narrows the water along a course, before its falls are shaped.
     *
     * @param from the first path point past the pool at the source
     * @return the islands in it
     */
    static List<Island> vary(float[] xs, float[] zs, int[] level, float[] half, int[] depth, int from, boolean river,
                             long seed) {
        int count = half.length;
        var random = new SplittableRandom(seed ^ SALT);
        double length = (river ? 17 : 9) * (0.8 + 0.8 * random.nextDouble());
        double wide = (river ? 1.8 : 0.9) + (river ? 2.2 : 1.6) * random.nextDouble();
        double narrow = 0.25 + 0.4 * random.nextDouble();
        int[] room = room(level);
        for (int i = from; i < count; i++) {
            double loose = Math.clamp(Math.min(room[i] - CALM, Math.min(i - from, count - 1 - i)) / (double) EASE, 0.0, 1.0);
            double swell = Math.clamp(1.6 * WatercourseBanks.noise(seed ^ SALT, i / length, 0), -1.0, 1.0);
            if (swell > 0) {
                half[i] += (float) (wide * swell * loose);
                // Slow water lies deeper.
                if (swell * loose > 0.6) depth[i]++;
            } else {
                half[i] = Math.max(Math.min(half[i], NARROWEST), half[i] * (float) (1 + narrow * swell * loose));
            }
        }
        return islands(xs, zs, half, room, from, river, random);
    }

    private static List<Island> islands(float[] xs, float[] zs, float[] half, int[] room, int from, boolean river,
                                        SplittableRandom random) {
        List<Island> islands = new ArrayList<>();
        int count = half.length;
        int spacing = river ? 170 : 110;
        for (int start = from; start < count; start += spacing) {
            boolean wanted = random.nextInt(100) < (river ? 60 : 35);
            int at = start + random.nextInt(spacing);
            double width = river ? 1.7 + 1.5 * random.nextDouble() : 1.1 + 0.7 * random.nextDouble();
            double length = width * (2 + 1.6 * random.nextDouble());
            long shape = random.nextLong();
            if (!wanted) continue;
            // The nearest place with room for it, among those of its own stretch.
            int best = -1;
            for (int i = Math.max(from + ISLAND_END, start); i < Math.min(count - ISLAND_END, start + spacing); i++) {
                if (room[i] >= ISLAND_ROOM + length && (best < 0 || Math.abs(i - at) < Math.abs(best - at))) best = i;
            }
            if (best < 0) continue;
            double dx = xs[best + 3] - xs[best - 3];
            double dz = zs[best + 3] - zs[best - 3];
            double way = Math.max(1.0E-3, Math.hypot(dx, dz));
            islands.add(new Island(xs[best], zs[best], dx / way, dz / way, length, width, shape));
            int reach = (int) Math.ceil(length) + 7;
            for (int i = Math.max(from, best - reach); i <= Math.min(count - 1, best + reach); i++) {
                double near = WatercourseBanks.fade(Math.clamp((reach - Math.abs(i - best)) / 7.0, 0.0, 1.0));
                float parted = (float) width + ISLAND_CHANNEL;
                if (half[i] < parted) half[i] += (float) ((parted - half[i]) * near);
            }
        }
        return List.copyOf(islands);
    }

    /** How many path points each one lies from the nearest drop. */
    private static int[] room(int[] level) {
        int count = level.length;
        int[] room = new int[count];
        int since = count;
        for (int i = 0; i < count; i++) {
            since = i > 0 && level[i] != level[i - 1] ? 0 : since + 1;
            room[i] = since;
        }
        since = count;
        for (int i = count - 1; i >= 0; i--) {
            room[i] = Math.min(room[i], since);
            since = i > 0 && level[i] != level[i - 1] ? 0 : since + 1;
        }
        return room;
    }

    /**
     * How sharply each path point bends, from -1 for the tightest bend to the left to 1 for one to the right, and 0 by
     * falls and in their pools.
     *
     * @param plain how deep the course is without its falls
     */
    static float[] lean(float[] xs, float[] zs, int[] level, int[] depth, int[] plain, boolean river) {
        int count = xs.length;
        int reach = river ? 9 : 5;
        int[] room = room(level);
        float[] lean = new float[count];
        for (int i = reach; i < count - reach; i++) {
            if (depth[i] != plain[i]) continue;
            double loose = Math.clamp(Math.min(room[i] - CALM, Math.min(i, count - 1 - i) - reach) / (double) EASE, 0.0, 1.0);
            if (loose <= 0) continue;
            double ax = xs[i] - xs[i - reach];
            double az = zs[i] - zs[i - reach];
            double bx = xs[i + reach] - xs[i];
            double bz = zs[i + reach] - zs[i];
            double turn = Math.atan2(ax * bz - az * bx, ax * bx + az * bz);
            lean[i] = (float) (loose * Math.clamp(turn / SHARP, -1.0, 1.0));
        }
        return lean;
    }

    /** Pushes the outer shore of each bend out and lets the inner one grow into the water. */
    static void shores(float[][] shore, float[] half, float[] lean, boolean river, float most) {
        float push = river ? 1.6F : 0.9F;
        for (int i = 0; i < lean.length; i++) {
            if (lean[i] == 0) continue;
            for (int side = 0; side < 2; side++) {
                // The right shore is the inner one where the course turns right.
                float out = push * (side == 0 ? -lean[i] : lean[i]);
                shore[side][i] = Math.clamp(shore[side][i] + out, Math.min(0, NARROWEST - half[i]), most);
            }
        }
    }
}
