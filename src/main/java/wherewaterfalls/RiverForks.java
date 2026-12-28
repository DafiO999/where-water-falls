package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.Watercourse.Outlet;
import wherewaterfalls.Watercourse.OutletType;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;

/**
 * Rivers and broad brooks whose water parts around a large island above a fall. Each arm goes down in its own way, and
 * they meet again below, now and then only a good way further on.
 *
 * <p>One arm is the river itself: it keeps its course, its levels, its source and its end, and only gets narrower beside
 * the island. The other is a course of its own that leaves the river where that runs level and finds its own way down the
 * land to it. Its water, its width and where it comes back are drawn; how far apart the two run, and so how large the
 * island is, is up to the land. Nothing is done to the island, which keeps its ground and its trees.
 *
 * <p>This is a last layer, after all courses, underground rivers, keyhole falls and {@link LostRivers}. It asks for those,
 * keeps clear of them, and none of them knows of it.
 */
final class RiverForks {
    private static final long SALT = 0x5269766572466F72L;
    /** Moves the cells of the second arms away from those of all other courses. */
    private static final int CELLS = 1 << 28;
    /** The least fall both arms have. */
    private static final int LEAST_FALL = 4;
    /** Half the width of water that can part, at least. */
    private static final float BROAD = 1.5F;
    /** Between the middles of the arms: how near they may come beside the fall, first and on a second try, how wide the island is at least, and at most. */
    private static final double NEAR = 30;
    private static final double SMALL = 24;
    private static final double WIDE = 30;
    private static final double FAR = 140;
    /** Other water and its banks stay so far from the second arm. */
    private static final int CLEAR = 14;
    /** Falls of a river that are tried. */
    private static final int TRIES = 8;
    private static final int AROUND = (int) FAR + 40;
    /** Points of the river: how far above its fall it parts at most, how much further than need be it may run before it can meet again, over how many it then does, and beside the island those that may still change. */
    private static final int ABOVE = 200;
    private static final int FURTHER = 170;
    private static final int MEETING = 180;
    private static final int BLEND = 40;
    /** How far past the cell of its brook a fork may go. */
    private static final int REACH = 256;
    /** Points of a river around one that didn't do, which aren't tried again. */
    private static final int AGAIN = 12;
    private static final int NONE = Integer.MIN_VALUE;

    private final WatercoursePlanner planner;
    private final WatercoursePlanner.Lru<Optional<Fork>> raws = new WatercoursePlanner.Lru<>(1024);
    private final WatercoursePlanner.Lru<List<int[]>> reaches = new WatercoursePlanner.Lru<>(1024);
    private final WatercoursePlanner.Lru<Optional<Fork>> settled = new WatercoursePlanner.Lru<>(1024);

    RiverForks(WatercoursePlanner planner) {
        this.planner = planner;
    }

    /**
     * What a course is told about the fork it belongs to.
     *
     * @param second whether it is the arm that leaves the river, or the river itself
     * @param from   where the river parts, and {@code to} where it is whole again, as points of its path
     * @param share  what is left of the river's width in between
     * @param half   half the width of the second arm
     * @param level  the level at which it leaves the river, over its first {@code hold} points
     */
    record Arm(boolean second, int from, int to, double share, float half, int level, int hold) {
        /** Keeps the second arm level until it is out of the river's banks. */
        void level(int[] ground) {
            if (second) for (int i = 0; i < Math.min(hold, ground.length); i++) ground[i] = Math.max(ground[i], level);
        }

        /** Leaves the river its share of the water beside the island. */
        void widths(float[] half) {
            if (second) return;
            for (int i = Math.max(0, from); i <= Math.min(to, half.length - 1); i++) {
                double t = Math.clamp(Math.min(i - from, to - i) / 16.0, 0, 1);
                half[i] *= (float) (1 - (1 - share) * t * t * (3 - 2 * t));
            }
        }

        /** The small islands of the river that lie outside of the stretch. */
        List<WatercourseReaches.Island> islands(List<WatercourseReaches.Island> all, float[] xs, float[] zs) {
            if (second) return all;
            return all.stream().filter(island -> {
                for (int i = Math.max(0, from); i <= Math.min(to, xs.length - 1); i++) {
                    if (Math.hypot(xs[i] - island.x(), zs[i] - island.z()) < 6) return false;
                }
                return true;
            }).toList();
        }
    }

    /** One of them: the river as it was, as it is beside the island, and the second arm. */
    static final class Fork {
        final WatercourseShape old;
        final WatercourseShape main;
        final WatercourseShape arm;
        final int from;
        final int to;
        /** The tallest falls of the two arms. */
        final Step mainFall;
        final Step armFall;
        final double width;
        /** What it changes, seen from above; outside of it the river is as it was. */
        final int minX, minZ, maxX, maxZ;

        private Fork(WatercourseShape old, WatercourseShape main, WatercourseShape arm, int from, int to, Step mainFall, Step armFall, double width) {
            this.old = old;
            this.main = main;
            // The still water along the river lies as it did; what would be in the way of the arms is left out of it.
            main.ponds = old.ponds;
            this.arm = arm;
            this.from = from;
            this.to = to;
            this.mainFall = mainFall;
            this.armFall = armFall;
            this.width = width;
            int[] box = box(main, from - BLEND, to + BLEND, 24);
            minX = Math.min(arm.minX, box[0]);
            minZ = Math.min(arm.minZ, box[1]);
            maxX = Math.max(arm.maxX, box[2]);
            maxZ = Math.max(arm.maxZ, box[3]);
        }

        boolean meets(int x0, int z0, int x1, int z1) {
            return minX <= x1 && x0 <= maxX && minZ <= z1 && z0 <= maxZ;
        }

        /** Whether nothing of the river changed away from the fork, and all of the fork lies where it is looked for. */
        private boolean local(int[] box) {
            if (minX < box[0] || minZ < box[1] || maxX > box[2] || maxZ > box[3]) return false;
            for (int i = 0; i < main.count; i++) {
                if (i >= from - BLEND && i <= to + BLEND) continue;
                if (main.half[i] != old.half[i] || main.depth[i] != old.depth[i]) return false;
            }
            return outside(main.steps).equals(outside(old.steps));
        }

        private List<Step> outside(List<Step> steps) {
            return steps.stream().filter(step -> step.index() < from - BLEND || step.index() > to + BLEND).toList();
        }

        static boolean same(Fork a, Fork b) {
            if (a == null || b == null) return a == b;
            return a.from == b.from && a.to == b.to && same(a.main, b.main) && same(a.arm, b.arm);
        }

        private static boolean same(WatercourseShape a, WatercourseShape b) {
            return Arrays.equals(a.xs, b.xs) && Arrays.equals(a.zs, b.zs) && Arrays.equals(a.level, b.level)
                    && Arrays.equals(a.half, b.half) && Arrays.equals(a.depth, b.depth) && a.steps.equals(b.steps);
        }

        String describe(WatercourseTerrain terrain) {
            int middle = (from + to) / 2;
            double mx = 0;
            double mz = 0;
            for (int i = 0; i < arm.count; i++) {
                mx += arm.xs[i] / arm.count;
                mz += arm.zs[i] / arm.count;
            }
            mx = (mx + main.xs[middle]) / 2;
            mz = (mz + main.zs[middle]) / 2;
            int high = main.level[from];
            return String.format(Locale.ROOT, "Fork at %.0f %.0f (%s, %s): island %.0f long and %.0f wide, water %d to %d; river %.1f wide, of it %.1f here with a %s of %d,"
                            + " other arm %.1f wide and %d long with a %s of %d, falls %.0f apart%n  above /tp @s %.0f %d %.0f 0 90  river's fall /tp @s %s  other fall /tp @s %s",
                    mx, mz, main.river ? "river" : "brook", main.theme[middle].name().toLowerCase(Locale.ROOT),
                    Math.hypot(main.xs[from] - main.xs[to], main.zs[from] - main.zs[to]), width, high, main.level[to],
                    2 * old.half[from], 2 * main.half[middle], mainFall.style().name().toLowerCase(Locale.ROOT), mainFall.drop(),
                    2 * middle(arm.half), arm.count, armFall.style().name().toLowerCase(Locale.ROOT), armFall.drop(),
                    Math.hypot(main.xs[mainFall.index()] - arm.xs[armFall.index()], main.zs[mainFall.index()] - arm.zs[armFall.index()]),
                    mx, high + 75 + (to - from) / 4, mz, view(terrain, main, mainFall), view(terrain, arm, armFall));
        }

        private static float middle(float[] half) {
            float[] sorted = half.clone();
            Arrays.sort(sorted);
            return sorted[sorted.length / 2];
        }

        /** A place downstream of a fall to see it from. */
        private static String view(WatercourseTerrain terrain, WatercourseShape shape, Step fall) {
            int at = Math.min(shape.count - 1, fall.index() + 14 + fall.drop());
            double x = shape.xs[at];
            double z = shape.zs[at];
            double y = Math.max(shape.level[at] + 5, terrain.floor((int) Math.floor(x), (int) Math.floor(z)) + 3);
            double dx = shape.xs[fall.index()] - x;
            double dz = shape.zs[fall.index()] - z;
            double dy = (fall.above() + fall.below()) / 2.0 - y - 1.6;
            return String.format(Locale.ROOT, "%.1f %.0f %.1f %.0f %.0f", x, y, z, Math.toDegrees(Math.atan2(-dx, dz)), -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz))));
        }
    }

    // --- what the others ask ---

    /** Those whose second arm may reach into a block area, or whose river does beside the island. */
    List<Fork> touching(int minX, int minZ, int maxX, int maxZ) {
        if (planner.shared()) return List.of();
        List<Fork> found = new ArrayList<>();
        for (Cell cell : cells(minX - AROUND, minZ - AROUND, maxX + AROUND, maxZ + AROUND)) {
            // Only near a fall that comes into question; a river is long, and what lies along it takes long to plan.
            if (!mayReach(cell, minX, minZ, maxX, maxZ)) continue;
            Fork fork = of(cell).orElse(null);
            if (fork != null && fork.meets(minX, minZ, maxX, maxZ)) found.add(fork);
        }
        return found;
    }

    /** The cells whose rivers and brooks may reach into a block area. */
    private static List<Cell> cells(int minX, int minZ, int maxX, int maxZ) {
        List<Cell> cells = new ArrayList<>(WatercoursePlanner.regionsTouching(minX, minZ, maxX, maxZ));
        // Long rivers have lakes along them and stay whole.
        cells.removeIf(LongRivers::is);
        int past = REACH - AROUND;
        Cell low = WatercoursePlanner.cellAt(minX - past, minZ - past);
        Cell high = WatercoursePlanner.cellAt(maxX + past, maxZ + past);
        for (int x = low.x(); x <= high.x(); x++) for (int z = low.z(); z <= high.z(); z++) cells.add(new Cell(x, z));
        return cells;
    }

    /** Puts both arms of each river that parts in place of the river. */
    List<WatercourseShape> among(List<WatercourseShape> shapes, int minX, int minZ, int maxX, int maxZ) {
        for (Fork fork : touching(minX, minZ, maxX, maxZ)) {
            shapes.replaceAll(shape -> shape.course.cell().equals(fork.old.course.cell()) ? fork.main : shape);
            if (fork.arm.intersects(minX, minZ, maxX, maxZ)) shapes.add(fork.arm);
        }
        return shapes;
    }

    private long priority(Cell cell) {
        return WatercoursePlanner.mix(planner.terrain().seed() ^ SALT ^ cell.salt(), cell.x(), cell.z());
    }

    /** The fork of a cell's river or brook; of two in each other's way the one that ranks higher stays. */
    Optional<Fork> of(Cell cell) {
        return settled.get(cell.key(), () -> {
            Fork own = raw(cell).orElse(null);
            if (own == null) return Optional.empty();
            WatercourseShape arm = own.arm;
            for (Cell other : cells(arm.minX - AROUND, arm.minZ - AROUND, arm.maxX + AROUND, arm.maxZ + AROUND)) {
                if (other.equals(cell) || priority(other) > priority(cell)
                        || !mayReach(other, arm.minX, arm.minZ, arm.maxX, arm.maxZ)) continue;
                Fork near = raw(other).orElse(null);
                if (near != null && near.arm.intersects(arm.minX, arm.minZ, arm.maxX, arm.maxZ)) return Optional.empty();
            }
            return Optional.of(own);
        });
    }

    private Optional<Fork> raw(Cell cell) {
        return raws.get(cell.key(), () -> {
            if (!planner.wanted(Setting.FORKS, Setting.FORKS_COMMON, cell.x(), cell.z())) return Optional.empty();
            WatercourseShape river = planner.shape(cell).orElse(null);
            if (river == null) return Optional.empty();
            long start = System.nanoTime();
            Fork fork = search(cell, river);
            WatercoursePlanner.Stats.FORKS.add(System.nanoTime() - start);
            return Optional.ofNullable(fork);
        });
    }

    // --- the search ---

    /** The falls of the river of a cell that it may part around, in the order they are tried. */
    private List<Step> falls(Cell cell, WatercourseShape river) {
        // Beside water that runs around or along a cliff there is no place for a second arm.
        if (river.cliff != null || river.twin != null || river.spiral != null || river.colossal != null || river.circle != null) return List.of();
        if (!cell.region() && past(cell, river)) return List.of();
        List<Step> falls = new ArrayList<>();
        for (Step step : river.steps) {
            if (step.drop() >= LEAST_FALL && step.bowl() == null && step.form() == null && step.index() > 36 && step.index() < river.count - 44
                    && river.half[Math.max(0, step.index() - 30)] >= BROAD) falls.add(step);
        }
        // Which of its falls comes first is drawn, so forks don't gather at the tallest.
        var random = new SplittableRandom(priority(cell));
        Map<Step, Double> order = new HashMap<>();
        for (Step step : falls) order.put(step, random.nextDouble() / step.drop());
        falls.sort(Comparator.comparingDouble(order::get));
        return List.copyOf(falls.subList(0, Math.min(TRIES, falls.size())));
    }

    /** Whether a fork on the river of a cell could reach into an area. */
    private boolean mayReach(Cell cell, int minX, int minZ, int maxX, int maxZ) {
        return reaches.get(cell.key(), () -> {
            WatercourseShape river = planner.shape(cell).orElse(null);
            return river == null ? List.of() : falls(cell, river).stream().map(fall -> reach(river, fall)).toList();
        }).stream().anyMatch(box -> box[0] <= maxX && minX <= box[2] && box[1] <= maxZ && minZ <= box[3]);
    }

    /** Where a fork around a fall may lie at most. */
    private static int[] reach(WatercourseShape river, Step fall) {
        return box(river, fall.index() - ABOVE - BLEND, fall.index() + 26 + FURTHER + MEETING + BLEND, AROUND);
    }

    private static int[] box(WatercourseShape river, int from, int to, int around) {
        int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (int i = Math.max(0, from); i <= Math.min(river.count - 1, to); i++) {
            box[0] = Math.min(box[0], (int) Math.floor(river.xs[i]) - around);
            box[1] = Math.min(box[1], (int) Math.floor(river.zs[i]) - around);
            box[2] = Math.max(box[2], (int) Math.ceil(river.xs[i]) + around);
            box[3] = Math.max(box[3], (int) Math.ceil(river.zs[i]) + around);
        }
        return box;
    }

    private Fork search(Cell cell, WatercourseShape river) {
        var random = new SplittableRandom(priority(cell) ^ SALT);
        for (Step fall : falls(cell, river)) {
            Fork fork = part(cell, river, fall, planner.terrain(), random.split(), NONE, NONE, List.of());
            if (fork != null && fork.local(reach(river, fall))) return fork;
        }
        return null;
    }

    private static boolean calm(int[] level, int from, int to) {
        if (from < 0 || to >= level.length) return false;
        return level[from] == level[to];
    }

    private record Beside(double away, int point) {}

    /**
     * @param notFrom a point of the river around which the arm doesn't leave it, or {@link #NONE}
     * @param notTo   the same for where it comes back
     * @param others  courses nearby that are known to be in the way
     */
    private Fork part(Cell cell, WatercourseShape river, Step fall, WatercourseTerrain terrain, SplittableRandom random, int notFrom, int notTo, List<WatercourseShape> others) {
        int[] level = river.level;
        // Most come together soon below the falls, some a good way further on.
        int below = fall.index() + 26 + (int) (Math.clamp(river.count - 80 - fall.index(), 0, FURTHER) * Math.pow(random.nextDouble(), 2.2));
        int last = Math.min(river.count - 16, below + MEETING);
        List<Node> starts = new ArrayList<>();
        int first = Integer.MAX_VALUE;
        int end = 0;
        for (int i = Math.max(26, fall.index() - ABOVE); i <= fall.index() - 14; i += 4) {
            if (Math.abs(i - (long) notFrom) <= AGAIN || !calm(level, i - 3, i + 6) || river.half[i] < BROAD || level[i] - level[Math.min(last, below)] < LEAST_FALL) continue;
            int x = snap(river.xs[i]);
            int z = snap(river.zs[i]);
            starts.add(new Node(x, z, terrain.floor(x, z), level[i]));
            first = Math.min(first, i);
            end = i;
        }
        if (starts.isEmpty() || last <= below) return null;
        int x0 = (int) river.xs[fall.index()] - 420;
        int z0 = (int) river.zs[fall.index()] - 420;
        List<Integer> path = new ArrayList<>();
        for (int i = 0; i < river.count; i += 3) if (Math.abs(river.xs[i] - x0 - 420) < 420 && Math.abs(river.zs[i] - z0 - 420) < 420) path.add(i);
        Map<Long, Beside> known = new HashMap<>();
        java.util.function.BiFunction<Integer, Integer, Beside> beside = (x, z) -> known.computeIfAbsent(WatercourseTerrain.key(x, z), key -> {
            double nearest = Double.MAX_VALUE;
            int point = 0;
            for (int i : path) {
                double away = Math.hypot(river.xs[i] - x, river.zs[i] - z);
                if (away >= nearest) continue;
                nearest = away;
                point = i;
            }
            return new Beside(nearest, point);
        });
        int from = first;
        int until = end;
        List<Node> way = null;
        // Where the land has no room for as large an island as was drawn, a smaller one may do.
        double drawn = NEAR + 26 * Math.pow(random.nextDouble(), 1.5);
        for (double near : new double[]{drawn, SMALL}) {
            if (way != null) break;
            way = planner.armWay(terrain, cell, starts, (x, z, water) -> {
                Beside at = beside.apply(x, z);
                return at.away <= 9 && at.point >= below && at.point <= last && Math.abs(at.point - (long) notTo) > AGAIN && level[at.point] <= water && calm(level, at.point - 3, at.point + 3);
            }, key -> {
                int x = (int) (key >> 32);
                int z = (int) key;
                Beside at = beside.apply(x, z);
                if (at.away > FAR) return false;
                if (at.away < near && !(at.point >= from - 4 && at.point <= until + 14 && terrain.floor(x, z) >= level[at.point])
                        && !(at.point >= below - 6 && at.point <= last + 6)) return false;
                for (WatercourseShape other : others) {
                    WatercourseShape.Probe probe = other.nearest(x, z);
                    if (probe != null && probe.inside() < CLEAR + 4) return false;
                }
                return true;
            });
        }
        if (way == null || way.size() < 8) return null;
        double wide = 0;
        for (Node node : way) wide = Math.max(wide, beside.apply(node.x(), node.z()).away);
        if (wide < WIDE) return null;
        int a = beside.apply(way.getFirst().x(), way.getFirst().z()).point;
        int b = beside.apply(way.getLast().x(), way.getLast().z()).point;
        if (b - a < 44) return null;
        // An arm that would run against the river leaves or joins it somewhere else, if there is a place.
        boolean leaving = back(river, a, way.getFirst(), way.get(3));
        if (leaving || back(river, b, way.get(way.size() - 4), way.getLast())) {
            return notFrom != NONE || notTo != NONE ? null : part(cell, river, fall, terrain, random, leaving ? a : NONE, leaving ? NONE : b, others);
        }
        if (river.slide != null && river.slide.to > a - 24 && river.slide.from < b + 24 || near(river, way, a, b)) return null;
        // What else runs here takes long to plan, so it is asked only once there is a way.
        List<WatercourseShape> courses = beside(cell, way);
        for (Node node : way) {
            for (WatercourseShape one : courses) {
                WatercourseShape.Probe probe = one.nearest(node.x(), node.z());
                if (probe != null && probe.inside() < CLEAR + 4) return others.isEmpty() ? part(cell, river, fall, terrain, random, notFrom, notTo, courses) : null;
            }
        }
        // Water parts by width: twice the water needs about half as much width again.
        double part = 0.3 + 0.27 * random.nextDouble();
        float half = (float) Math.max(river.river ? 2.0 : 1.5, river.half[a] * Math.pow(part, 0.6));
        double share = Math.max(Math.pow(1 - part, 0.6), Math.min(1, 1.6 / river.half[a]));
        WatercourseShape main = planner.remade(cell, new Arm(false, a + 4, b - 4, share, half, level[a], 0));
        if (main == null || !Arrays.equals(main.xs, river.xs) || !Arrays.equals(main.zs, river.zs) || !Arrays.equals(main.level, level)) return null;
        Step mainFall = tallest(main, a, b);
        if (mainFall == null) return null;
        // The river's own fall and that of the other arm are not of one kind, where the land leaves a choice.
        Style[] styles = {Style.CURTAIN, Style.HORSESHOE, Style.FAN, Style.VEIL};
        Style other = styles[random.nextInt(styles.length)];
        if (other == mainFall.style()) other = styles[(Arrays.asList(styles).indexOf(other) + 1 + random.nextInt(styles.length - 1)) % styles.length];
        int hold = (int) Math.ceil(1.5 * (river.half[a] + half + 5));
        Cell own = new Cell(cell.x() + CELLS, cell.z() + CELLS, cell.region());
        Node to = way.getLast();
        Watercourse course = new Watercourse(own, new Watercourse.Source(Watercourse.SourceType.SPRING, way.getFirst().x(), level[a], way.getFirst().z()),
                List.copyOf(way), WatercoursePlanner.segments(way), new Outlet(OutletType.TRIBUTARY, to.x(), to.level(), to.z(), cell));
        WatercourseShape arm = WatercourseShape.build(course, terrain, Math.min(to.level(), main.levelAt(to.x(), to.z())), main,
                new WatercourseShape.Sketch(null, other, null, null, null, new Arm(true, 0, 0, share, half, level[a], hold)), null);
        if (arm == null || !cell.region() && past(cell, arm)) return null;
        for (int i = 0; i < arm.count; i++) {
            double away = away(river, path, arm.xs[i], arm.zs[i]);
            if (away > river.half[a] + arm.half[i] + 5) break;
            if (arm.level[i] != level[a]) return null;
        }
        Step armFall = tallest(arm, 0, arm.count - 1);
        if (armFall == null || armFall.drop() < LEAST_FALL) return null;
        if (armFall.style() == mainFall.style() && Math.abs(armFall.drop() - mainFall.drop()) < 3 && Math.abs(armFall.lip() - mainFall.lip()) < 2) return null;
        for (WatercourseShape one : courses) {
            for (int i = 0; i < arm.count; i += 3) {
                WatercourseShape.Probe probe = one.nearest((int) Math.floor(arm.xs[i]), (int) Math.floor(arm.zs[i]));
                if (probe != null && probe.inside() < CLEAR) return null;
            }
        }
        if (!cell.region() && planner.lost.of(cell).isPresent()) return null;
        // The river itself only got narrower.
        UndergroundPlanner caverns = planner.caverns();
        if (caverns == null || !caverns.clear(arm, terrain)) return null;
        for (WatercourseShape hole : planner.keyholesTouching(arm.minX, arm.minZ, arm.maxX, arm.maxZ)) {
            for (int i = 0; i < arm.count; i += 3) {
                WatercourseShape.Probe probe = hole.nearest((int) Math.floor(arm.xs[i]), (int) Math.floor(arm.zs[i]));
                if (probe != null && probe.inside() < CLEAR + 6) return null;
            }
        }
        if (!planner.lost.touching(arm.minX - 8, arm.minZ - 8, arm.maxX + 8, arm.maxZ + 8).isEmpty()) return null;
        return new Fork(river, main, arm, a, b, mainFall, armFall, wide);
    }

    /** Whether a shape goes further past the cell of its brook than is looked for forks. */
    private static boolean past(Cell cell, WatercourseShape shape) {
        int x = cell.x() * WatercoursePlanner.CELL;
        int z = cell.z() * WatercoursePlanner.CELL;
        return shape.minX < x - REACH || shape.minZ < z - REACH || shape.maxX > x + WatercoursePlanner.CELL + REACH || shape.maxZ > z + WatercoursePlanner.CELL + REACH;
    }

    /** The other courses along a way. */
    private List<WatercourseShape> beside(Cell cell, List<Node> way) {
        int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        for (Node node : way) {
            x0 = Math.min(x0, node.x());
            z0 = Math.min(z0, node.z());
            x1 = Math.max(x1, node.x());
            z1 = Math.max(z1, node.z());
        }
        List<WatercourseShape> found = new ArrayList<>(planner.coursesTouching(x0 - 24, z0 - 24, x1 + 24, z1 + 24));
        found.removeIf(other -> other.course.cell().equals(cell));
        return found;
    }

    /** Whether the island would lie beside the great fall of a river. */
    private static boolean near(WatercourseShape river, List<Node> way, int from, int to) {
        if (river.great == null && river.tiered == null) return false;
        int x0 = (river.great != null ? river.great.minX : river.tiered.minX) - CLEAR;
        int z0 = (river.great != null ? river.great.minZ : river.tiered.minZ) - CLEAR;
        int x1 = (river.great != null ? river.great.maxX : river.tiered.maxX) + CLEAR;
        int z1 = (river.great != null ? river.great.maxZ : river.tiered.maxZ) + CLEAR;
        for (Node node : way) if (node.x() >= x0 && node.x() <= x1 && node.z() >= z0 && node.z() <= z1) return true;
        for (int i = from; i <= to; i++) if (river.xs[i] >= x0 && river.xs[i] <= x1 && river.zs[i] >= z0 && river.zs[i] <= z1) return true;
        return false;
    }

    private static int snap(double value) {
        return Math.floorDiv((int) Math.floor(value) + WatercoursePlanner.STEP / 2, WatercoursePlanner.STEP) * WatercoursePlanner.STEP;
    }

    private static double away(WatercourseShape river, List<Integer> path, double x, double z) {
        double nearest = Double.MAX_VALUE;
        for (int i : path) nearest = Math.min(nearest, Math.hypot(river.xs[i] - x, river.zs[i] - z));
        return nearest;
    }

    /** Whether water between two places runs against the way the river takes at a point. */
    private static boolean back(WatercourseShape river, int point, Node from, Node to) {
        int a = Math.max(0, point - 10);
        int b = Math.min(river.count - 1, point + 10);
        double x = river.xs[b] - river.xs[a];
        double z = river.zs[b] - river.zs[a];
        double dx = to.x() - from.x();
        double dz = to.z() - from.z();
        return x * dx + z * dz < -0.25 * Math.hypot(x, z) * Math.hypot(dx, dz);
    }

    private static Step tallest(WatercourseShape shape, int from, int to) {
        Step best = null;
        for (Step step : shape.steps) {
            if (step.index() > from && step.index() < to && (best == null || step.drop() > best.drop())) best = step;
        }
        return best;
    }

    // --- for the debug commands ---

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("forks").executes(context -> list(context.getSource(), 2048))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))));
    }

    /** The rivers that part within a square around the player, nearest first, each with places to see it from. */
    private static int list(CommandSourceStack source, int radius) {
        RiverForks forks = WatercoursePlanner.of(source.getLevel()).forks;
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        long start = System.nanoTime();
        List<Fork> found = forks.within(x, z, radius);
        for (Fork fork : found) reply(source, fork.describe(forks.planner.terrain()));
        reply(source, String.format(Locale.ROOT, "%d forks within %d blocks (%d ms)", found.size(), radius, (System.nanoTime() - start) / 1_000_000));
        return found.size();
    }

    List<Fork> within(int x, int z, int radius) {
        return cells(x - radius, z - radius, x + radius, z + radius).parallelStream().map(this::of).flatMap(Optional::stream)
                .filter(fork -> Math.abs(fork.main.xs[fork.from] - x) <= radius && Math.abs(fork.main.zs[fork.from] - z) <= radius)
                .sorted(Comparator.comparingDouble(fork -> Math.hypot(fork.main.xs[fork.from] - x, fork.main.zs[fork.from] - z))).toList();
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
