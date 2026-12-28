package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.WatercoursePlanner.Raw;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongPredicate;

/**
 * Leads one of two watercourses that run near each other over into the other, so that they become one network. Courses
 * that come close enough to touch always join; these lie further apart, and only some of them do, because hills or
 * other water lie between most.
 *
 * <p>A course leaves its bed part way down and follows the land to the other like any routed water. It keeps clear of
 * every other course as those were first routed, and gives up nothing another course counts on: what flows into it does
 * so above the place where it turns off. That is why no other plan changes because of it.
 */
final class CourseLinks {
    /** How far from its bed a brook and a river may be led to another. */
    private static final int BROOK_REACH = 240;
    private static final int RIVER_REACH = 400;
    /** How much further than that a way over may be, for going around what lies between. */
    private static final double STRAY = 1.15;
    /** Blocks a course runs before it may turn off, and the least of its way it gives up, so none turns at its goal. */
    private static final int HEAD = 28;
    private static final int TAIL = 24;
    /** Blocks at the lower end of a course where no other flows in, because it meets its own outlet there. */
    private static final int MOUTH = 14;
    /** Lattice steps kept to every other course, and blocks kept to their sources, whose water spreads around them. */
    private static final int CLEAR = 5;
    private static final int BROOK_SOURCE = 48;
    private static final int RIVER_SOURCE = 104;
    /** Blocks between a course and its own bed further up, once it is as far as that from where it turned off. */
    private static final int OWN = 22;
    /** How sharply the water may turn at either end of the way over, as the cosine of the angle. */
    private static final double SHARPEST = -0.5;

    /** How often another place to turn off is tried, and how many blocks from the last. */
    private static final int TRIES = 2;
    private static final int APART = 20;

    private CourseLinks() {}

    /** What the land and the planner say about a way over. */
    interface Country {
        /** Whether nothing but other courses forbids a course to run here. */
        boolean clear(int x, int z);

        /** Where another course flows into this one, or null where it doesn't. */
        Node inflow(Raw course);

        /** Another course as it runs in the end, or null where there is none or none may flow into it. */
        Raw runs(Raw course);

        /** Whether enough of a course is left when it is led over. */
        boolean lasts(Link link);

        /** The cheapest way from any of the goal's starts to where it is met, or null. */
        List<Node> way(LongPredicate allowed, Goal goal);

        /** For the debug command: the way there would be if one of the limits were wider, or null; and why there is none. */
        default List<Node> wider(LongPredicate allowed, Goal goal, int limit) {
            return null;
        }

        default void refuse(String why) {}

        default String closed(List<Raw> within) {
            return "";
        }

        default boolean explains() {
            return false;
        }

        /** The same way with bends in it, or null where it has no room for any. */
        List<Node> bent(List<Node> way, LongPredicate allowed);
    }

    interface Meeting {
        boolean at(int x, int z, int level);
    }

    /** Where a way over may begin, and where it ends. */
    record Goal(List<Node> starts, Meeting met) {}

    /**
     * A way over from one course to another.
     *
     * @param raw  the course as it runs now, down to beside the other
     * @param from the first of its nodes that belong to the way over
     * @param to   the course it flows into, at that one's node {@code node}
     */
    record Link(Raw raw, int from, Raw to, int node) {
        /** Whether the way over comes near that of another course. */
        boolean meets(Link other) {
            if (other == null || other.raw.cell.equals(to.cell) || !raw.near(other.raw, CLEAR)) return false;
            int within = (CLEAR + 1) * WatercoursePlanner.STEP;
            for (Node a : way()) {
                for (Node b : other.way()) {
                    if (Math.abs(a.x() - b.x()) < within && Math.abs(a.z() - b.z()) < within) return true;
                }
            }
            return false;
        }

        List<Node> way() {
            return raw.nodes.subList(from, raw.nodes.size());
        }

        /** Whether a course could have a way over of its own that comes near this one. */
        boolean mayMeet(Raw other) {
            double reach = reach(other) * STRAY + (CLEAR + 4) * 1.5 * WatercoursePlanner.STEP;
            for (Node node : way()) if (other.comes(node.x(), node.z(), reach)) return true;
            return false;
        }
    }

    private static int reach(Raw raw) {
        return raw.cell.region() ? RIVER_REACH : BROOK_REACH;
    }

    /** How far from a course the others have to be known that a way over from it could come near. */
    static int around(Raw raw) {
        return (int) (reach(raw) * STRAY) + RIVER_SOURCE;
    }

    /** A course that may be flowed into, and the first and last of its nodes where that may be. */
    private record Target(Raw to, int low, int high) {
        /** The node where water at a place and level flows in, or -1. */
        int node(int x, int z, int level) {
            int j = to.touching(x, z, beside(to));
            return j >= low && j <= high && to.nodes.get(j).level() <= level ? j : -1;
        }
    }

    /** Lattice steps from a course within which water flows into it. */
    private static int beside(Raw to) {
        return to.cell.region() ? 2 : 1;
    }

    /**
     * @param joined  the first node of the course that no other counts on
     * @param others  every course that may come near, as first routed
     * @param targets the courses this one may flow into, brooks and rivers
     */
    static Link find(Raw raw, int joined, List<Raw> others, List<Raw> targets, Country country) {
        // What flows into this course counts on its bed as far down as that.
        int first = Math.max(joined, after(raw, HEAD));
        for (Raw other : others) {
            if (!other.near(raw, 4)) continue;
            int beside = -1;
            for (Node node : other.nodes) beside = Math.max(beside, raw.touching(node.x(), node.z(), 4));
            if (beside + 3 <= first) continue;
            // One that comes near without flowing in gives way to this course whether that turns off or not.
            Node in = country.inflow(other);
            if (in != null) first = Math.max(first, raw.touching(in.x(), in.z(), 1) + 3);
        }
        int last = before(raw, TAIL);
        if (first > last) {
            country.refuse("too little of its bed is free to leave from");
            return null;
        }
        List<Node> bed = raw.nodes.subList(first, last + 1);
        List<Target> goals = new ArrayList<>();
        for (Raw target : targets) {
            if (!near(bed, target.nodes, reach(raw))) continue;
            Raw to = country.runs(target);
            if (to == null) continue;
            int low = lowest(to);
            int high = before(to, MOUTH);
            if (low <= high && near(bed, to.nodes.subList(low, high + 1), reach(raw))) goals.add(new Target(to, low, high));
        }
        if (goals.isEmpty()) {
            List<Raw> within = targets.stream().filter(target -> near(bed, target.nodes, reach(raw))).toList();
            country.refuse(within.isEmpty() ? "none lies lower within reach" : "those within reach take no water in: " + country.closed(within));
            return null;
        }

        List<Raw> near = new ArrayList<>();
        for (List<Raw> some : List.of(others, targets)) {
            for (Raw other : some) {
                if (goals.stream().noneMatch(goal -> goal.to.cell.equals(other.cell)) && other.near(raw, around(raw) / WatercoursePlanner.STEP)) {
                    near.add(other);
                }
            }
        }
        Long2BooleanOpenHashMap known = new Long2BooleanOpenHashMap();
        LongPredicate allowed = key -> {
            if (known.containsKey(key)) return known.get(key);
            boolean free = free((int) (key >> 32), (int) key, raw, bed, near, goals, country);
            known.put(key, free);
            return free;
        };
        List<Node> starts = new ArrayList<>();
        for (Node node : bed) starts.add(new Node(snap(node.x()), snap(node.z()), node.ground(), node.level()));
        Meeting met = (x, z, level) -> goals.stream().anyMatch(goal -> goal.node(x, z, level) >= 0);
        boolean[] closed = new boolean[starts.size()];
        for (int attempt = 0; attempt < TRIES; attempt++) {
            List<Node> open = new ArrayList<>();
            for (int i = 0; i < closed.length; i++) if (!closed[i]) open.add(starts.get(i));
            List<Node> way = open.isEmpty() ? null : country.way(allowed, new Goal(open, met));
            if (way == null) {
                if (country.explains()) country.refuse(attempt > 0 ? "every way over turns back or is too short" : why(allowed, open, raw, bed, goals, met, country));
                return null;
            }
            Node start = way.getFirst();
            int from = 0;
            while (closed[from] || !starts.get(from).equals(start)) from++;
            List<Node> bent = country.bent(way, allowed);
            Link link = bent == null ? null : link(raw, first + from, bent, goals);
            if (link == null || !country.lasts(link)) link = link(raw, first + from, way, goals);
            if (link != null && country.lasts(link)) return link;
            // Water that would turn back on itself or run too short a way may do better from another part of the bed.
            for (int i = 0; i < closed.length; i++) {
                closed[i] |= Math.hypot(starts.get(i).x() - start.x(), starts.get(i).z() - start.z()) < APART;
            }
        }
        country.refuse("every way over turns back or is too short");
        return null;
    }

    /** For the debug command: what lies between a course and those it might flow into. */
    private static String why(LongPredicate allowed, List<Node> starts, Raw raw, List<Node> bed, List<Target> goals, Meeting met, Country country) {
        Goal goal = new Goal(starts, met);
        String[] limits = {"the search gave up", "a hill up to 14 high", "a hill up to 24 high", "water of the land", "a longer way", "all of these"};
        for (int i = 0; i < limits.length; i++) if (country.wider(allowed, goal, i) != null) return "in between: " + limits[i];
        LongPredicate alone = key -> free((int) (key >> 32), (int) key, raw, bed, List.of(), goals, country);
        for (int i = -1; i < limits.length; i++) if (country.wider(alone, goal, i) != null) return "in between: other courses" + (i < 0 ? "" : " and " + limits[i]);
        return "in between: the land, a big fall or the edge of its land";
    }

    private static int snap(int value) {
        return Math.floorDiv(value + WatercoursePlanner.STEP / 2, WatercoursePlanner.STEP) * WatercoursePlanner.STEP;
    }

    /** Whether water could run down from a bed to some part of a course within reach. */
    private static boolean near(List<Node> bed, List<Node> to, int reach) {
        for (Node a : bed) {
            for (Node b : to) if (a.level() >= b.level() && Math.hypot(a.x() - b.x(), a.z() - b.z()) <= reach) return true;
        }
        return false;
    }

    /** Whether a course may be led over to a place at all, by how far that lies from its bed. */
    static boolean mayReach(Raw raw, Node to) {
        return near(raw.nodes, List.of(to), reach(raw) + 1);
    }

    /** The first node of a course at least so many blocks along. */
    private static int after(Raw raw, double blocks) {
        double along = 0;
        for (int i = 1; i < raw.nodes.size(); i++) {
            along += Math.hypot(raw.nodes.get(i).x() - raw.nodes.get(i - 1).x(), raw.nodes.get(i).z() - raw.nodes.get(i - 1).z());
            if (along >= blocks) return i;
        }
        return raw.nodes.size();
    }

    /** The last node of a course at least so many blocks before its end. */
    private static int before(Raw raw, double blocks) {
        Node last = raw.nodes.getLast();
        int i = raw.nodes.size() - 1;
        while (i > 0 && Math.hypot(raw.nodes.get(i).x() - last.x(), raw.nodes.get(i).z() - last.z()) < blocks) i--;
        return i;
    }

    /** The first node of a course clear of the water it starts from. */
    private static int lowest(Raw to) {
        for (int j = 0; j < to.nodes.size(); j++) {
            if (!source(to, to.nodes.get(j).x(), to.nodes.get(j).z())) return j;
        }
        return to.nodes.size();
    }

    /** Whether a place lies where the water spreads that a course starts from. */
    private static boolean source(Raw course, int x, int z) {
        return Math.hypot(course.source.x() - x, course.source.z() - z) < (course.cell.region() ? RIVER_SOURCE : BROOK_SOURCE);
    }

    private static Link link(Raw raw, int from, List<Node> way, List<Target> goals) {
        if (way.size() < 4) return null;
        Node end = way.getLast();
        Target goal = null;
        int node = -1;
        for (Target one : goals) {
            int at = one.node(end.x(), end.z(), end.level());
            if (at < 0) continue;
            goal = one;
            node = at;
            break;
        }
        if (goal == null) return null;
        // The first of the way over lies beside the node it stands for, up to half a lattice step off.
        if (sharp(raw, from, way.getFirst(), way.get(Math.min(way.size() - 1, 3)))
                || sharp(goal.to, node, way.get(Math.max(0, way.size() - 4)), end)) return null;
        for (Node one : way) {
            double away = Math.hypot(one.x() - way.getFirst().x(), one.z() - way.getFirst().z());
            for (int i = 0; i < from; i++) {
                double gap = Math.hypot(one.x() - raw.nodes.get(i).x(), one.z() - raw.nodes.get(i).z());
                if (gap < OWN && gap < 0.7 * away) return null;
            }
        }
        List<Node> nodes = new ArrayList<>(raw.nodes.subList(0, from));
        nodes.addAll(way);
        return new Link(new Raw(raw.cell, raw.source, nodes, Watercourse.OutletType.TRIBUTARY,
                goal.to.nodes.get(node).level()), from, goal.to, node);
    }

    private static double nearest(List<Node> nodes, int x, int z) {
        double nearest = Double.MAX_VALUE;
        for (Node node : nodes) nearest = Math.min(nearest, Math.hypot(node.x() - x, node.z() - z));
        return nearest;
    }

    /** Whether water between two places turns back on itself against the way a course runs at a node. */
    private static boolean sharp(Raw course, int node, Node from, Node to) {
        Node a = course.nodes.get(Math.max(0, node - 2));
        Node b = course.nodes.get(Math.min(course.nodes.size() - 1, node + 2));
        double x = b.x() - a.x(), z = b.z() - a.z(), dx = to.x() - from.x(), dz = to.z() - from.z();
        return x * dx + z * dz < SHARPEST * Math.hypot(x, z) * Math.hypot(dx, dz);
    }

    private static boolean free(int x, int z, Raw raw, List<Node> bed, List<Raw> near, List<Target> goals, Country country) {
        // Shapes are looked for no further from a source than a brook can run.
        if (!raw.cell.region() && Math.hypot(x - raw.source.x(), z - raw.source.z()) > WatercoursePlanner.MAX_LENGTH) return false;
        if (source(raw, x, z) && Math.hypot(x - raw.source.x(), z - raw.source.z()) < HEAD) return false;
        // A way over that strays further than this from the line between the two is longer than any that is wanted.
        double left = reach(raw) * STRAY - nearest(bed, x, z);
        if (left < 0 || goals.stream().noneMatch(goal -> nearest(goal.to.nodes.subList(goal.low, goal.high + 1), x, z) <= left)) return false;
        for (Target goal : goals) {
            // Where another course can't be joined, it can't be crossed either.
            int j = goal.to.touching(x, z, beside(goal.to));
            if (j >= 0 && (j < goal.low || j > goal.high) || source(goal.to, x, z)) return false;
        }
        for (Raw other : near) {
            if (other.touching(x, z, other.cell.region() ? CLEAR + 1 : CLEAR) >= 0 || source(other, x, z)) return false;
        }
        return country.clear(x, z);
    }

    private static final long HANGS = 0x48616E67696E6756L;
    /** Of the courses that flow into another, the share that comes down a small fall right where they meet. */
    private static final double HANGING = 0.3;
    /** Path points between such a fall and the middle of a brook, and of a river. */
    private static final int LIP = 9;
    private static final int RIVER_LIP = 13;
    /** The highest and the lowest it is. */
    private static final int MOST_HANG = 4;
    private static final int LEAST_HANG = 2;
    /** How far back the mouth of a course that flows into another opens, and how much wider it gets for each point. */
    private static final int OPENS = 14;
    private static final float OPENING = 0.22F;

    /** Lets a course come down the last blocks of its way only where it meets the one it flows into, where the land allows it. */
    static void hang(int[] level, int[] ground, Watercourse.Cell into, long seed) {
        var random = new java.util.SplittableRandom(seed ^ HANGS);
        if (random.nextDouble() >= HANGING) return;
        int outlet = level[level.length - 1];
        int lip = level.length - (into != null && into.region() ? RIVER_LIP : LIP);
        int last = level.length - 1;
        while (last > 0 && level[last - 1] == outlet) last--;
        // Only a course that has come down to the water it joins some way before it has anything to hold back.
        if (last < 1 || lip - last < 6) return;
        int water = Math.min(level[last - 1], outlet + LEAST_HANG + random.nextInt(MOST_HANG - LEAST_HANG + 1));
        for (int i = last; i < lip; i++) water = Math.min(water, ground[i]);
        if (water < outlet + LEAST_HANG) return;
        java.util.Arrays.fill(level, last, lip, water);
    }

    /** Widens the mouth of a course towards the one it flows into, as far back as its water is level with that. */
    static void open(int[] level, float[] half, boolean[] slot) {
        int count = level.length;
        for (int i = count - 1; i >= Math.max(0, count - OPENS); i--) {
            if (level[i] != level[count - 1] || slot[i]) return;
            half[i] += OPENING * (OPENS - (count - 1 - i));
        }
    }
}
