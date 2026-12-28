package wherewaterfalls;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Reads the rivers and streams of finished land back from its blocks: where each one runs, how wide it is and how its
 * water steps down. It knows nothing of what made them, so it serves any mod's water, and the land's own.
 */
final class RiverReader {
    private RiverReader() {}

    static final int DRY = Integer.MIN_VALUE;

    /** Tips closer to a river already read than this many path points are its banks and bays, not streams. */
    private static final int MIN_LENGTH = 20;
    /** How far a river's path is followed out over the lower water it ends in. */
    private static final int MOUTH = 28;
    /** Columns either side that a path point is averaged over, to round the grid's corners. */
    private static final int SMOOTH = 3;
    /** A river that starts within this many columns of the edge of the land comes from beyond it. */
    private static final int EDGE = 2;

    /**
     * A square of finished land.
     *
     * @param water the surface of the open water of each column, or {@link #DRY}
     * @param ground the highest solid ground of each column, under any water
     * @param sea   the surface of the sea
     */
    record Land(int x0, int z0, int size, int[] water, int[] ground, int sea) {
        int at(int x, int z) {
            return (z - z0) * size + x - x0;
        }

        boolean holds(int x, int z) {
            return x >= x0 && x < x0 + size && z >= z0 && z < z0 + size;
        }

        int water(int x, int z) {
            return holds(x, z) ? water[at(x, z)] : DRY;
        }

        int ground(int x, int z) {
            return holds(x, z) ? ground[at(x, z)] : DRY;
        }
    }

    /**
     * A river from its upper end down, in points about a block apart.
     *
     * @param level the water surface at each point; never rises downstream
     * @param half  half the width of the water there
     * @param own   how many points belong to this river alone; past them it runs in the river it joins
     * @param risen whether it rises where it starts, rather than coming in over the edge of the land that was read
     */
    record Stem(float[] xs, float[] zs, int[] level, float[] half, int own, boolean risen) {
        int length() {
            return xs.length;
        }
    }

    static List<Stem> read(Land land) {
        int n = land.size;
        int[] water = land.water;
        float[] shore = shore(land);
        int[] label = new int[n * n];
        List<Stem> stems = new ArrayList<>();
        int next = 1;
        for (int start = 0; start < n * n; start++) {
            if (label[start] != 0 || water[start] == DRY || water[start] <= land.sea) continue;
            List<Integer> columns = flood(land, start, label, next++);
            if (columns.size() >= MIN_LENGTH) trace(land, columns, shore, stems);
        }
        return stems;
    }

    /** All the water above the sea that hangs together with a column. */
    private static List<Integer> flood(Land land, int start, int[] label, int mark) {
        int n = land.size;
        List<Integer> columns = new ArrayList<>();
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        label[start] = mark;
        queue.add(start);
        while (!queue.isEmpty()) {
            int at = queue.poll();
            columns.add(at);
            for (int side = 0; side < 8; side++) {
                int to = step(at, side, n);
                if (to < 0 || label[to] != 0 || land.water[to] == DRY || land.water[to] <= land.sea) continue;
                label[to] = mark;
                queue.add(to);
            }
        }
        return columns;
    }

    /** How far each water column is from the nearest dry one. */
    static float[] shore(Land land) {
        int n = land.size;
        float[] shore = new float[n * n];
        for (int i = 0; i < shore.length; i++) shore[i] = land.water[i] == DRY ? 0 : 1000;
        for (int pass = 0; pass < 2; pass++) {
            for (int k = 0; k < n * n; k++) {
                int i = pass == 0 ? k : n * n - 1 - k;
                if (shore[i] == 0) continue;
                for (int side = 0; side < 8; side++) {
                    int to = step(i, side, n);
                    if (to >= 0) shore[i] = Math.min(shore[i], shore[to] + (side < 4 ? 1.0F : 1.4142F));
                }
            }
        }
        return shore;
    }

    private static int step(int at, int side, int n) {
        int x = at % n + DX[side];
        int z = at / n + DZ[side];
        return x < 0 || x >= n || z < 0 || z >= n ? -1 : z * n + x;
    }

    private static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DZ = {0, 0, 1, -1, 1, -1, 1, -1};

    /** Splits a body of water into rivers: the longest way to its lowest point first, then what joins it. */
    private static void trace(Land land, List<Integer> columns, float[] shore, List<Stem> stems) {
        int n = land.size;
        int root = columns.getFirst();
        for (int at : columns) {
            if (rank(land, at, shore) < rank(land, root, shore)) root = at;
        }
        // Ways to the lowest point that keep to the middle of the water and don't climb.
        float[] cost = new float[n * n];
        int[] down = new int[n * n];
        Arrays.fill(cost, Float.MAX_VALUE);
        Arrays.fill(down, -1);
        record Way(int at, float cost) {}
        PriorityQueue<Way> open = new PriorityQueue<>((a, b) -> Float.compare(a.cost, b.cost));
        cost[root] = 0;
        open.add(new Way(root, 0));
        List<Integer> reached = new ArrayList<>();
        while (!open.isEmpty()) {
            Way way = open.poll();
            if (way.cost > cost[way.at]) continue;
            reached.add(way.at);
            for (int side = 0; side < 8; side++) {
                int to = step(way.at, side, n);
                if (to < 0 || land.water[to] == DRY || land.water[to] <= land.sea) continue;
                float length = side < 4 ? 1.0F : 1.4142F;
                float more = way.cost + length * (1 + 4 / (shore[to] * shore[to]))
                        + 6 * Math.max(0, land.water[way.at] - land.water[to]);
                if (more >= cost[to]) continue;
                cost[to] = more;
                down[to] = way.at;
                open.add(new Way(to, more));
            }
        }
        boolean[] taken = new boolean[n * n];
        for (int k = reached.size() - 1; k >= 0; k--) {
            int tip = reached.get(k);
            if (taken[tip]) continue;
            List<Integer> path = new ArrayList<>();
            int own = -1;
            for (int at = tip; at >= 0; at = down[at]) {
                if (own < 0 && taken[at]) own = path.size();
                path.add(at);
            }
            if (own < 0) own = path.size();
            for (int i = 0; i < own; i++) cover(path.get(i), shore, taken, n);
            if (own < MIN_LENGTH) continue;
            if (own == path.size()) mouth(land, path, shore);
            Stem stem = stem(land, path, own, shore);
            if (stem != null) stems.add(stem);
        }
    }

    /** Orders columns by how likely water leaves there: the lowest first, the widest of those. */
    private static float rank(Land land, int at, float[] shore) {
        return land.water[at] * 1000.0F - Math.min(shore[at], 50);
    }

    private static void cover(int at, float[] shore, boolean[] taken, int n) {
        int reach = (int) Math.ceil(shore[at]) + 2;
        for (int dz = -reach; dz <= reach; dz++) {
            for (int dx = -reach; dx <= reach; dx++) {
                int x = at % n + dx;
                int z = at / n + dz;
                if (x >= 0 && x < n && z >= 0 && z < n && dx * dx + dz * dz <= reach * reach) taken[z * n + x] = true;
            }
        }
    }

    /** Follows a river out into the middle of the sea or lake it ends in. */
    private static void mouth(Land land, List<Integer> path, float[] shore) {
        int n = land.size;
        java.util.Set<Integer> seen = new java.util.HashSet<>(path);
        for (int i = 0; i < MOUTH; i++) {
            int at = path.getLast();
            int best = -1;
            float most = -1;
            int back = path.get(Math.max(0, path.size() - 8));
            for (int side = 0; side < 8; side++) {
                int to = step(at, side, n);
                if (to < 0 || land.water[to] == DRY || land.water[to] > land.water[at] || !seen.add(to)) continue;
                // Out from the shore, and on in the way the river was going.
                float ahead = (float) Math.hypot(to % n - back % n, to / n - back / n);
                float worth = Math.min(shore[to], 6) + ahead;
                if (worth > most) {
                    most = worth;
                    best = to;
                }
            }
            if (best < 0) return;
            path.add(best);
        }
    }

    /** Rounds a path off, puts its points a block apart, and reads the water along it. */
    static Stem stem(Land land, List<Integer> path, int own, float[] shore) {
        int n = land.size;
        int count = path.size();
        double[] px = new double[count];
        double[] pz = new double[count];
        for (int i = 0; i < count; i++) {
            int reach = Math.min(SMOOTH, Math.min(i, count - 1 - i));
            for (int j = i - reach; j <= i + reach; j++) {
                px[i] += path.get(j) % n + 0.5;
                pz[i] += path.get(j) / n + 0.5;
            }
            px[i] = px[i] / (2 * reach + 1) + land.x0;
            pz[i] = pz[i] / (2 * reach + 1) + land.z0;
        }
        List<double[]> points = new ArrayList<>();
        List<Integer> from = new ArrayList<>();
        points.add(new double[]{px[0], pz[0]});
        from.add(0);
        double left = 1;
        for (int i = 0; i + 1 < count; i++) {
            double length = Math.hypot(px[i + 1] - px[i], pz[i + 1] - pz[i]);
            double t = left;
            for (; t <= length; t += 1) {
                double f = t / length;
                points.add(new double[]{px[i] + (px[i + 1] - px[i]) * f, pz[i] + (pz[i + 1] - pz[i]) * f});
                from.add(f < 0.5 ? i : i + 1);
            }
            left = t - length;
        }
        int size = points.size();
        if (size < MIN_LENGTH) return null;
        float[] xs = new float[size];
        float[] zs = new float[size];
        int[] level = new int[size];
        float[] half = new float[size];
        int ownPoints = 0;
        for (int i = 0; i < size; i++) {
            int at = path.get(from.get(i));
            xs[i] = (float) points.get(i)[0];
            zs[i] = (float) points.get(i)[1];
            level[i] = i == 0 ? land.water[at] : Math.min(level[i - 1], land.water[at]);
            half[i] = shore[at];
            if (from.get(i) < own) ownPoints = i + 1;
        }
        int tipX = path.getFirst() % n;
        int tipZ = path.getFirst() / n;
        boolean risen = Math.min(Math.min(tipX, tipZ), Math.min(n - 1 - tipX, n - 1 - tipZ)) > EDGE;
        return new Stem(xs, zs, level, half, ownPoints, risen);
    }
}
