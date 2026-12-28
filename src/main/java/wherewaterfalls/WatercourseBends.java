package wherewaterfalls;

import wherewaterfalls.Watercourse.Node;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.LongPredicate;

/**
 * Bends a routed course. A route takes the cheapest way over a coarse lattice, so it crosses level land in ruled
 * lines. Here it gets long swings first and meanders on top of them, each bend of its own length and reach, and each
 * course of its own character. A bend is only made as wide as the land beside the route lies level with it, so water
 * winds over flat ground and runs straighter down steep slopes. The source and the outlet stay where they are, and the
 * first bend begins beyond the water at the source.
 *
 * <p>This is part of planning, not of shaping, so that courses that meet or pass each other do so where they really run.
 */
final class WatercourseBends {
    private static final long SALT = 0x42656E6473576174L;
    /** Distance between the points a course is bent by, and between the nodes of the bent course. */
    private static final double SPACING = 3;
    private static final int NODE = 2;
    /** Blocks at either end that keep to the route, and over which bends grow to their full reach. */
    private static final double END = 12;
    /** Blocks around the source that keep to the route, so the water a course starts from has the room it was given. */
    private static final double BROOK_HEAD = 24;
    private static final double RIVER_HEAD = 40;
    /** How often the lattice's corners are smoothed. */
    private static final int SMOOTHING = 14;
    private static final int RESMOOTHING = 5;
    /** How far below the water at the end of a bend its land may lie, so no trench is cut through the land beyond. */
    private static final int BELOW = 1;
    /** How deep a bend may cut into the land at any point, and on the whole, on a brook and on a river. */
    private static final int BROOK_CUT = 6;
    private static final double BROOK_MEAN_CUT = 2.5;
    private static final int RIVER_CUT = 10;
    private static final double RIVER_MEAN_CUT = 4;
    /** The share of its reach a bend is tried with, on either side of the route, until the land allows it. */
    private static final double[] SHARES = {1, -1, 0.7, -0.7, 0.45, -0.45, 0.25};
    /** How steeply a course falls, in blocks down for each one along, where its bends are half as wide as on level land. */
    private static final double STEEP = 0.9;
    /** The widest a bend may be for its length, so it stays a bend and never a loop. */
    private static final double ROUNDEST = 0.72;
    /** How often the finished line is smoothed, to round the joints between bends. */
    private static final int FINISHING = 3;

    /** Bends of one size: the least and most length of half a wave, how wide they swing for that, and at the most. */
    private record Size(double least, double most, double reach, double widest) {}

    private static final Size BROOK_SWING = new Size(48, 92, 0.48, 28);
    private static final Size BROOK_MEANDER = new Size(15, 31, 0.84, 17);
    private static final Size RIVER_SWING = new Size(95, 190, 0.42, 58);
    private static final Size RIVER_MEANDER = new Size(34, 66, 0.76, 34);

    private WatercourseBends() {}

    /** Points along a course, each with the water level the route gave it and the route's node it follows. */
    private record Line(double[] x, double[] z, int[] level, int[] node) {
        int size() {
            return x.length;
        }
    }

    /** A course once bent, and the node of the route each of its nodes follows. */
    record Bent(List<Node> nodes, int[] route) {}

    /**
     * @param allowed the lattice points a course may run over, or null for all; a bend keeps to the same bounds
     * @return null when the course has no room to bend, or its bends would cross other water
     */
    static Bent bend(List<Node> route, WatercourseTerrain terrain, long seed, boolean river, LongPredicate allowed) {
        // In a lake a course overflows from, the ground lies below the water.
        int from = 0;
        while (from < route.size() - 1 && route.get(from).ground() < route.get(from).level()) from++;
        if (from > 0) return null;
        Line line = line(route);
        if (line.size() * SPACING < 4 * END) return null;
        var random = new SplittableRandom(seed ^ SALT);
        // Some courses wind all the way and others hardly at all, and long swings and short bends don't go together.
        double swing = 0.45 + 0.75 * random.nextDouble();
        double meander = 0.7 + 0.45 * random.nextDouble();
        double length = 0.6 + 0.4 * random.nextDouble();
        line = bend(smooth(line, SMOOTHING), river ? RIVER_SWING : BROOK_SWING, swing, length, random, terrain, river, allowed);
        line = bend(smooth(line, RESMOOTHING), river ? RIVER_MEANDER : BROOK_MEANDER, meander, length, random, terrain, river, allowed);
        return nodes(route, smooth(line, FINISHING), terrain);
    }

    private static Line line(List<Node> route) {
        double[] x = new double[route.size()];
        double[] z = new double[route.size()];
        int[] level = new int[route.size()];
        int[] node = new int[route.size()];
        for (int i = 0; i < route.size(); i++) {
            x[i] = route.get(i).x();
            z[i] = route.get(i).z();
            level[i] = route.get(i).level();
            node[i] = i;
        }
        return resample(new Line(x, z, level, node));
    }

    /** The same line with its points evenly apart, both ends kept. Between two points the upper one's level holds. */
    private static Line resample(Line line) {
        int size = line.size();
        double[] along = new double[size];
        for (int i = 1; i < size; i++) {
            along[i] = along[i - 1] + Math.hypot(line.x[i] - line.x[i - 1], line.z[i] - line.z[i - 1]);
        }
        int count = Math.max(2, (int) Math.round(along[size - 1] / SPACING) + 1);
        double[] x = new double[count];
        double[] z = new double[count];
        int[] level = new int[count];
        int[] node = new int[count];
        int at = 0;
        for (int i = 0; i < count; i++) {
            double way = along[size - 1] * i / (count - 1);
            while (at < size - 2 && along[at + 1] <= way) at++;
            double part = Math.clamp((way - along[at]) / Math.max(1.0E-6, along[at + 1] - along[at]), 0.0, 1.0);
            int nearest = part >= 1 ? at + 1 : at;
            x[i] = line.x[at] + (line.x[at + 1] - line.x[at]) * part;
            z[i] = line.z[at] + (line.z[at + 1] - line.z[at]) * part;
            level[i] = line.level[nearest];
            node[i] = line.node[nearest];
        }
        return new Line(x, z, level, node);
    }

    /** Rounds a line's corners, with both ends in place. */
    private static Line smooth(Line line, int passes) {
        double[] x = line.x.clone();
        double[] z = line.z.clone();
        for (int pass = 0; pass < passes; pass++) {
            double beforeX = x[0];
            double beforeZ = z[0];
            for (int i = 1; i < x.length - 1; i++) {
                double hereX = x[i];
                double hereZ = z[i];
                x[i] = (beforeX + 2 * hereX + x[i + 1]) / 4;
                z[i] = (beforeZ + 2 * hereZ + z[i + 1]) / 4;
                beforeX = hereX;
                beforeZ = hereZ;
            }
        }
        return new Line(x, z, line.level, line.node);
    }

    /** Swings a line to one side and the other, bend after bend, each as wide as the land lets it. */
    private static Line bend(Line line, Size size, double strength, double length, SplittableRandom random,
                             WatercourseTerrain terrain, boolean river, LongPredicate allowed) {
        int count = line.size();
        double[] x = line.x.clone();
        double[] z = line.z.clone();
        int last = count - 1 - (int) (END / SPACING);
        int start = (int) ((river ? RIVER_HEAD : BROOK_HEAD) / SPACING);
        double side = random.nextBoolean() ? 1 : -1;
        while (start < last) {
            // Every draw is made for every bend, so what the land refuses here changes nothing further down.
            double half = (size.least + (size.most - size.least) * random.nextDouble()) * length;
            double wide = (0.65 + 0.7 * random.nextDouble()) * strength;
            double lean = 0.7 + 0.6 * random.nextDouble();
            double round = 0.1 + 0.22 * random.nextDouble();
            boolean calm = random.nextInt(8) == 0;
            int points = Math.max(4, (int) Math.round(half / SPACING));
            // What is left at the end joins the last bend, or makes one of its own.
            if (last - start - points < points / 2) points = last - start;
            int end = start + points;
            if (points >= 4) {
                double run = points * SPACING;
                double fall = (line.level[start] - line.level[end]) / run / STEEP;
                double reach = Math.min(Math.min(size.widest, ROUNDEST * run), size.reach * run * wide * (calm ? 0.25 : 1)) / (1 + fall * fall);
                for (double share : SHARES) {
                    double off = reach * share * side;
                    if (Math.abs(off) < 1) continue;
                    if (!swing(line, x, z, start, end, off, lean, round, terrain, river, allowed)) continue;
                    if (share < 0) side = -side;
                    break;
                }
            }
            side = -side;
            start = end;
        }
        return resample(new Line(x, z, line.level, line.node));
    }

    /**
     * Moves the points of one bend aside, or leaves them all where they are and returns false when the land there
     * lies too high or too low, holds water, or belongs to another part of the course.
     *
     * @param lean  above or below 1 for a bend that is widest early or late
     * @param round how far the bend bulges beyond its ends, as the bends of slow water do
     */
    private static boolean swing(Line line, double[] x, double[] z, int start, int end, double off, double lean,
                                 double round, WatercourseTerrain terrain, boolean river, LongPredicate allowed) {
        double[] movedX = new double[end - start];
        double[] movedZ = new double[end - start];
        double apart = river ? 26 : 15;
        double head = river ? RIVER_HEAD : BROOK_HEAD;
        for (int i = start + 1; i < end; i++) {
            double t = Math.pow((double) (i - start) / (end - start), lean);
            int a = Math.max(0, i - 3);
            int b = Math.min(line.size() - 1, i + 3);
            double dx = line.x[b] - line.x[a];
            double dz = line.z[b] - line.z[a];
            double way = Math.max(1.0E-3, Math.hypot(dx, dz));
            double aside = off * Math.sin(Math.PI * t) / way;
            double back = -Math.abs(off) * round * Math.sin(2 * Math.PI * t) / way;
            double px = line.x[i] - dz * aside + dx * back;
            double pz = line.z[i] + dx * aside + dz * back;
            double away = Math.hypot(px - line.x[0], pz - line.z[0]);
            if (away < head && away < Math.hypot(line.x[i] - line.x[0], line.z[i] - line.z[0])) return false;
            movedX[i - start] = px;
            movedZ[i - start] = pz;
            // Two parts of the course need room for a bank between them.
            for (int j = 0; j < line.size(); j++) {
                if (j >= start - 2 * apart / SPACING && j <= end + 2 * apart / SPACING) continue;
                if (Math.abs(x[j] - px) < apart && Math.abs(z[j] - pz) < apart) return false;
            }
        }
        if (pinches(x, z, movedX, movedZ, start, end, river ? RIVER_NECK : BROOK_NECK)) return false;
        // The widest part is the likeliest to be refused, so it is looked at first.
        int middle = (start + end) / 2;
        int lowest = line.level[end] - BELOW;
        int deepest = river ? RIVER_CUT : BROOK_CUT;
        for (int i : new int[]{middle, (start + middle) / 2, (middle + end) / 2}) {
            int floor = floor(movedX[i - start], movedZ[i - start], terrain, allowed);
            if (floor < lowest || floor > line.level[start] + deepest) return false;
        }
        // Then the water is let down through the bend: it follows the ground and never climbs.
        int water = line.level[start];
        int cut = 0;
        int looks = 0;
        for (int i = start + 1; i < end; i++) {
            if (i % NODE != 0) continue;
            int floor = floor(movedX[i - start], movedZ[i - start], terrain, allowed);
            if (floor < lowest || floor > water + deepest) return false;
            water = Math.min(water, floor);
            cut += floor - water;
            looks++;
        }
        if (cut > looks * (river ? RIVER_MEAN_CUT : BROOK_MEAN_CUT)) return false;
        for (int i = start + 1; i < end; i++) {
            x[i] = movedX[i - start];
            z[i] = movedZ[i - start];
        }
        return true;
    }

    /** The least land between two turns of a brook and of a river, from the middle of one to the middle of the other. */
    private static final double BROOK_NECK = 11;
    private static final double RIVER_NECK = 20;
    /** How much longer the way round than the neck itself is where a turn begins to close on itself. */
    private static final double ROUND = 1.7;

    /** Whether a moved bend closes on itself or on the bend before it, so the water would cut through its neck. */
    private static boolean pinches(double[] x, double[] z, double[] movedX, double[] movedZ, int start, int end, double neck) {
        double[] wholeX = x.clone();
        double[] wholeZ = z.clone();
        System.arraycopy(movedX, 1, wholeX, start + 1, end - start - 1);
        System.arraycopy(movedZ, 1, wholeZ, start + 1, end - start - 1);
        double[] along = new double[x.length];
        for (int i = 1; i < x.length; i++) {
            along[i] = along[i - 1] + Math.hypot(wholeX[i] - wholeX[i - 1], wholeZ[i] - wholeZ[i - 1]);
        }
        for (int i = start + 1; i < end; i++) {
            for (int j = 0; j < x.length; j++) {
                if (Math.abs(along[i] - along[j]) < neck * ROUND) continue;
                if (Math.hypot(wholeX[i] - wholeX[j], wholeZ[i] - wholeZ[j]) < neck) return true;
            }
        }
        return false;
    }

    /**
     * About how high the ground lies at a point a bend may move to, or {@link Integer#MIN_VALUE} where a course may
     * not run. It is taken from the lattice points around, which the route's search has mostly read already: reading
     * the ground anew for every bend that is tried would take far longer than the rest of this. The finished course
     * is read exactly.
     */
    private static int floor(double px, double pz, WatercourseTerrain terrain, LongPredicate allowed) {
        int step = WatercoursePlanner.STEP;
        int x = (int) Math.round(px);
        int z = (int) Math.round(pz);
        if (allowed != null && !allowed.test(WatercourseTerrain.key(x, z))) return Integer.MIN_VALUE;
        int x0 = Math.floorDiv(x, step) * step;
        int z0 = Math.floorDiv(z, step) * step;
        int nearX = x - x0 < step / 2 ? x0 : x0 + step;
        int nearZ = z - z0 < step / 2 ? z0 : z0 + step;
        if (terrain.water(nearX, nearZ) || !clear(terrain, nearX, nearZ, terrain.floor(nearX, nearZ))) return Integer.MIN_VALUE;
        double tx = (px - x0) / step;
        double tz = (pz - z0) / step;
        double north = terrain.floor(x0, z0) * (1 - tx) + terrain.floor(x0 + step, z0) * tx;
        double south = terrain.floor(x0, z0 + step) * (1 - tx) + terrain.floor(x0 + step, z0 + step) * tx;
        return (int) Math.round(north * (1 - tz) + south * tz);
    }

    private static boolean clear(WatercourseTerrain terrain, int x, int z, int floor) {
        return !terrain.nearVillage(x, z)
                && !WaterfallBiomes.floating(terrain.biome(x, floor, z));
    }

    /** Nodes before the last that may lie in the water a course ends in. */
    private static final int SHORE = 4;

    private static Bent nodes(List<Node> route, Line line, WatercourseTerrain terrain) {
        List<Node> nodes = new ArrayList<>();
        int steps = Math.max(1, (line.size() - 1) / NODE);
        var origin = new it.unimi.dsi.fastutil.ints.IntArrayList();
        origin.add(0);
        nodes.add(route.getFirst());
        int level = route.getFirst().level();
        for (int n = 1; n < steps; n++) {
            int i = n * NODE;
            int x = (int) Math.round(line.x[i]);
            int z = (int) Math.round(line.z[i]);
            int ground = terrain.floor(x, z);
            // Land well above the sea seldom holds water, and looking for it takes as long as reading the ground.
            boolean look = n % 2 == 0 || ground < terrain.seaLevel() + 4;
            if (look && terrain.water(x, z) || !clear(terrain, x, z, ground)) {
                // The first water of its outlet can reach a little further out than the last node on land.
                if (n >= steps - SHORE && terrain.water(x, z)) continue;
                return null;
            }
            level = Math.min(level, ground);
            nodes.add(new Node(x, z, ground, level));
            origin.add(line.node[i]);
        }
        Node last = route.getLast();
        // Land that lies lower than the water the course ends in would leave it running uphill.
        if (last.level() > level) return null;
        nodes.add(last);
        origin.add(route.size() - 1);
        return new Bent(nodes, origin.toIntArray());
    }
}
