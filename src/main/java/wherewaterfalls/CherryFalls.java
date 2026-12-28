package wherewaterfalls;

import net.minecraft.world.level.biome.Biomes;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Brooks that come down through cherry groves in low, soft steps, each into a still, clear pool. Where an ordinary brook
 * gathers its drops into a few falls with gorges below them, this one follows the hillside: how long each pool is, how far
 * the water drops out of it and how wide it lies on either side come from the land there.
 *
 * <p>Such a stretch takes the place of a brook that is there already, between two points where its water stands as high as
 * before. It is laid after every other course, so nothing else in the land has to know of it: the brook above and below the
 * grove, what flows into it and the caves under it stay where they were.
 */
final class CherryFalls {
    private static final long SALT = 0x4368657272794661L;
    private static final long SHELF_SALT = 0x4368657272795368L;
    /** The shortest and the longest stretch, in path points. */
    private static final int LEAST = 17;
    private static final int LONGEST = 240;
    /** Path points at the head and the foot of a brook that stay, and at the foot of one that drains into a cave. */
    private static final int HEAD = 8;
    private static final int FOOT = WatercourseShape.END_WINDOW + 6;
    private static final int SINK_FOOT = 14;
    /** How far to either side of the water the grove has to reach, and how often it is looked for along the brook. */
    private static final int BESIDE = 6;
    private static final int EVERY = 4;
    private static final int TONGUE = 13;
    /** How far from its banks other water has to stay, and other still water. */
    private static final double APART = 11;
    private static final int STILL_APART = 10;
    /** How far an end may move into the grove to where the old water lies better in the land. */
    private static final int LEEWAY = 90;
    private static final int LEEWAY_STEP = 2;
    /** The shortest and the longest pool, in path points, and the length below which pools look cramped. */
    private static final int SHORT = 5;
    private static final int LONG = 30;
    private static final int ROOMY = 10;
    /** The highest step, and how much deeper than the old water the new may lie: caves below are planned for that one. */
    private static final int HIGHEST = 14;
    private static final int DEEPER = 3;
    /** How high the last step may be, where the brook leaves the grove over a fall as it did before. */
    private static final int FAREWELL = 26;
    /** Cuts deeper than this cost no more. */
    private static final int DEEP = 6;
    /** What it costs to part two pools by no more than a neck in the water between them. */
    private static final double NECK = 1.2;
    /** Path points around a bowl and a slide that belong to it. */
    private static final int BOWL_ABOVE = 14;
    private static final int BOWL_BELOW = 22;
    private static final int SLIDE_AROUND = 2;
    /** What a stretch may cost for each of its points, see {@link #lay}. */
    private static final double DEAREST = 1.0;
    /** The most a pool reaches out to a side, and how much further to one than to the other. */
    private static final double WIDEST = 7.2;
    private static final double LOPSIDED = 3.4;
    private static final double SIDE = 4.5;

    private final WatercoursePlanner planner;
    private final WatercoursePlanner.Lru<List<Brook>> brooks = new WatercoursePlanner.Lru<>(1024);
    static final WatercoursePlanner.Stats STATS = new WatercoursePlanner.Stats();

    CherryFalls(WatercoursePlanner planner) {
        this.planner = planner;
    }

    /**
     * One still pool.
     *
     * @param from  its first path point, and {@code to} the first of the next
     * @param level its water
     * @param right how far it reaches to the right of the path at the most, and {@code left} to the left
     */
    record Pool(int from, int to, int level, double right, double left) {
        int length() {
            return to - from;
        }
    }

    /**
     * A stretch of a brook as it is laid anew. The arrays begin at its first path point.
     *
     * @param to    the first point after it
     * @param shore how much further than {@code half} the water reaches to the right and to the left
     */
    record Lay(int from, int to, int[] level, float[] half, int[] depth, float[][] shore, List<Step> steps, List<Pool> pools) {}

    /** A brook with such stretches: as it was and as it is. */
    static final class Brook {
        final WatercourseShape old;
        final WatercourseShape now;
        final List<Lay> lays;

        private Brook(WatercourseShape old, List<Lay> lays) {
            this.old = old;
            this.lays = lays;
            now = old.laid(lays);
            now.cherry = this;
        }

        /** Whether a course is the one this takes the place of. It may have been planned anew since. */
        boolean stood(WatercourseShape shape) {
            return shape.count == old.count && shape.xs[0] == old.xs[0] && shape.zs[0] == old.zs[0];
        }

        /** Whether a place lies so close to a stretch that what stood there with the old brook goes with it. */
        boolean near(int x, int z, double reach) {
            for (Lay lay : lays) {
                for (int i = lay.from; i < lay.to; i += 2) if (Math.hypot(old.xs[i] - x, old.zs[i] - z) < reach) return true;
            }
            return false;
        }

        Lay at(int index) {
            for (Lay lay : lays) if (index >= lay.from && index < lay.to) return lay;
            return null;
        }

        /**
         * Whether a column in the water is a flat ledge that ends right at the surface: moss and stones at the still ends of the
         * pools, never by a lip or in the way of the water.
         *
         * @param inside how far it lies from the shore, below 0
         */
        boolean shelf(int index, int x, int z, double inside) {
            Lay lay = at(index);
            if (lay == null || inside < -4 || Math.min(index - lay.from, lay.to - 1 - index) < 3) return false;
            if (Math.hypot(now.xs[index] - x - 0.5, now.zs[index] - z - 0.5) < 2.1) return false;
            for (Step step : lay.steps) {
                int way = index - step.index();
                if (way > -4 && way < 3 + step.drop()) return false;
                if (Math.abs(step.past(x, z)) < 3 && Math.abs(step.across(x, z)) < step.lip() + 3) return false;
            }
            long seed = now.course.cell().key() ^ SHELF_SALT;
            double flat = WatercourseBanks.noise(seed, x / 4.6, z / 4.6) + 0.35 * WatercourseBanks.noise(seed + 1, x / 1.9, z / 1.9);
            return flat > -0.02 - 0.17 * inside;
        }

        static boolean same(Brook a, Brook b) {
            if (a == null || b == null) return a == b;
            WatercourseShape x = a.now;
            WatercourseShape y = b.now;
            return Arrays.equals(x.xs, y.xs) && Arrays.equals(x.zs, y.zs) && Arrays.equals(x.level, y.level) && Arrays.equals(x.half, y.half)
                    && Arrays.equals(x.depth, y.depth) && x.steps.equals(y.steps) && WatercourseFloor.same(x.floor, y.floor);
        }
    }

    // --- what the others ask ---

    /** Puts the brooks with such stretches in place of those that were there. */
    List<WatercourseShape> among(List<WatercourseShape> shapes) {
        shapes.replaceAll(shape -> {
            if (!fits(shape)) return shape;
            for (Brook brook : of(shape.course.cell())) if (brook.stood(shape)) return brook.now;
            return shape;
        });
        return shapes;
    }

    /** Whether a course is a plain brook. */
    private static boolean fits(WatercourseShape shape) {
        return !shape.river && !shape.reworked() && !shape.alone && shape.sea == null && shape.great == null && shape.cliff == null
                && shape.twin == null && shape.tiered == null && shape.spiral == null && shape.colossal == null && shape.circle == null
                && shape.keyhole == null && shape.swallow == null && shape.lakes.isEmpty() && shape.cherry == null;
    }

    /** The brook of a cell where it has such stretches: none, one, or both parts of one that gets lost in between. */
    List<Brook> of(Cell cell) {
        if (planner.shared() || cell.region()) return List.of();
        return brooks.get(cell.key(), () -> {
            if (!planner.settings().on(Setting.CHERRY)) return List.of();
            WatercourseShape old = planner.shape(cell).orElse(null);
            // Where the brook itself comes near no grove none of its parts does.
            if (old == null || !fits(old) || grove(planner.terrain(), old) == null) return List.of();
            List<Brook> found = new ArrayList<>();
            for (WatercourseShape part : parts(cell, old)) {
                Brook brook = search(cell, part);
                if (brook != null) found.add(brook);
            }
            return List.copyOf(found);
        });
    }

    /** What is there of a brook in the end. */
    private List<WatercourseShape> parts(Cell cell, WatercourseShape brook) {
        RiverForks.Fork fork = planner.forks.of(cell).orElse(null);
        if (fork != null) return List.of(fork.main);
        LostRivers.Lost lost = planner.lost.of(cell).orElse(null);
        return lost == null ? List.of(brook) : List.of(lost.upper, lost.lower);
    }

    // --- the search ---

    /** Where a brook runs through a grove that lies on both sides of it, or null where it doesn't at all. */
    static boolean[] grove(WatercourseTerrain terrain, WatercourseShape shape) {
        boolean[] grove = null;
        for (int i = 0; i < shape.count; i += EVERY) {
            if (!cherry(terrain, shape, i, 0)) continue;
            if (!cherry(terrain, shape, i, BESIDE) || !cherry(terrain, shape, i, -BESIDE)) continue;
            if (grove == null) grove = new boolean[shape.count];
            Arrays.fill(grove, i, Math.min(shape.count, i + EVERY), true);
        }
        // The edge of a biome is ragged, and a tongue of other land across the brook doesn't end the grove.
        for (int i = 0, last = -1; grove != null && i < grove.length; i++) {
            if (!grove[i]) continue;
            if (last >= 0 && i - last > 1 && i - last <= TONGUE) Arrays.fill(grove, last, i, true);
            last = i;
        }
        return grove;
    }

    private static boolean cherry(WatercourseTerrain terrain, WatercourseShape shape, int index, double right) {
        double[] at = beside(shape, index, right);
        return terrain.biome((int) Math.floor(at[0]), shape.level[index] + 4, (int) Math.floor(at[1])).is(Biomes.CHERRY_GROVE);
    }

    /** A place so far to the right of a path point. */
    static double[] beside(WatercourseShape shape, int index, double right) {
        int a = Math.max(0, index - 3);
        int b = Math.min(shape.count - 1, index + 3);
        double dx = shape.xs[b] - shape.xs[a];
        double dz = shape.zs[b] - shape.zs[a];
        double length = Math.max(1.0E-3, Math.hypot(dx, dz));
        return new double[]{shape.xs[index] - dz / length * right, shape.zs[index] + dx / length * right};
    }

    private Brook search(Cell cell, WatercourseShape old) {
        WatercourseTerrain terrain = planner.terrain();
        boolean[] free = grove(terrain, old);
        if (free == null || runs(old, free).isEmpty()) return null;
        var random = new SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ SALT, cell.x(), cell.z()));
        if (!planner.wanted(Setting.CHERRY, Setting.CHERRY_COMMON, cell.x(), cell.z())) return null;
        clear(terrain, old, free, new int[5]);
        // What lies around is planned by now, and the time that takes is not that of the pools.
        long start = System.nanoTime();
        List<Lay> lays = new ArrayList<>();
        for (int[] run : runs(old, free)) {
            Lay lay = lay(terrain, old, run[0], run[1], random.split());
            if (lay != null) lays.add(lay);
        }
        STATS.add(System.nanoTime() - start);
        return lays.isEmpty() ? null : new Brook(old, List.copyOf(lays));
    }

    /** What keeps a brook in a grove as it is, for the debug command. */
    String why(WatercourseShape old) {
        if (!fits(old)) return "a fall of another kind: " + (old.great != null ? "horseshoe" : old.cliff != null ? "cliff" : old.twin != null ? "twin" : old.tiered != null ? "tiered"
                : old.spiral != null ? "spiral" : old.colossal != null ? "colossal" : old.circle != null ? "circle" : old.keyhole != null ? "keyhole" : old.swallow != null ? "swallow" : "lakes");
        Cell cell = old.course.cell();
        StringBuilder text = new StringBuilder();
        for (WatercourseShape part : parts(cell, old)) text.append(part == old ? "" : " part:").append(whyNot(part));
        return text.toString();
    }

    private String whyNot(WatercourseShape old) {
        boolean[] free = grove(planner.terrain(), old);
        if (free == null) return "no grove";
        if (runs(old, free).isEmpty()) {
            int first = 0;
            while (!free[first]) first++;
            return "too short a way through it, from " + first + " of " + old.count + (old.sink != null ? " to a sinkhole" : "");
        }
        int[] blocked = new int[5];
        clear(planner.terrain(), old, free, blocked);
        List<int[]> runs = runs(old, free);
        if (runs.isEmpty()) return "in the way: " + blocked[0] + " own falls, " + blocked[1] + " slide, " + blocked[2] + " hot spring, " + blocked[3] + " other courses, " + blocked[4] + " still water";
        StringBuilder text = new StringBuilder("no room for steps in");
        for (int[] run : runs) {
            text.append(String.format(java.util.Locale.ROOT, " %d points from %d to %d", run[1] - run[0], old.level[run[0]], old.level[run[1] - 1]));
            int[] ground = WatercourseShape.settle(Arrays.copyOfRange(old.xs, run[0], run[1]), Arrays.copyOfRange(old.zs, run[0], run[1]), planner.terrain(), 0, SIDE);
            text.append(" water");
            for (int i = run[0]; i < run[1]; i += 3) text.append(' ').append(old.level[i]);
            text.append(" ground");
            for (int i = 0; i < ground.length; i += 3) text.append(' ').append(ground[i]);
            text.append(" lips ");
            for (int i = run[0]; i < run[1]; i++) text.append(crosses(old, i) ? 'x' : '.');
            text.append(" ends ");
            for (int i = run[0]; i < run[1]; i++) text.append(joins(old, i, true) ? joins(old, i, false) ? 'b' : 'f' : joins(old, i, false) ? 't' : '.');
        }
        return text.toString();
    }

    /** The stretches of free points long enough. */
    private static List<int[]> runs(WatercourseShape old, boolean[] free) {
        List<int[]> runs = new ArrayList<>();
        int end = old.count - (old.sink != null ? SINK_FOOT : FOOT);
        for (int i = HEAD; i < end; i++) {
            if (!free[i]) continue;
            int from = i;
            while (i < end && free[i] && i - from < LONGEST) i++;
            if (i - from >= LEAST) runs.add(new int[]{from, i});
        }
        return runs;
    }

    /**
     * Takes out the points beside other water, and where the brook has a fall of a kind of its own.
     *
     * @param blocked counts what was in the way
     */
    private void clear(WatercourseTerrain terrain, WatercourseShape old, boolean[] free, int[] blocked) {
        for (Step step : old.steps) {
            if (step.form() == null) continue;
            int above = 26;
            int below = 26;
            for (int i = Math.max(0, step.index() - above); i <= Math.min(old.count - 1, step.index() + below); i++) {
                if (free[i]) blocked[0]++;
                free[i] = false;
            }
        }
        int x0 = Integer.MAX_VALUE;
        int z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE;
        int z1 = Integer.MIN_VALUE;
        for (int i = 0; i < old.count; i++) {
            if (!free[i]) continue;
            int x = (int) Math.floor(old.xs[i]);
            int z = (int) Math.floor(old.zs[i]);
            x0 = Math.min(x0, x);
            z0 = Math.min(z0, z);
            x1 = Math.max(x1, x);
            z1 = Math.max(z1, z);
        }
        if (x0 > x1) return;
        List<WatercourseShape> others = new ArrayList<>(planner.coursesTouching(x0 - 24, z0 - 24, x1 + 24, z1 + 24));
        RiverPonds.add(planner, others, x0 - 24, z0 - 24, x1 + 24, z1 + 24);
        List<StillWater> still = new ArrayList<>();
        for (WatercourseShape shape : others) {
            for (StillWater body : shape.ponds.known()) if (body.touches(x0 - 24, z0 - 24, x1 + 24, z1 + 24)) still.add(body);
        }
        for (LostRivers.Lost lost : planner.lost.touching(x0 - 24, z0 - 24, x1 + 24, z1 + 24)) {
            others.removeIf(shape -> shape.course.cell().equals(lost.old.cell()));
            for (WatercourseShape part : List.of(lost.upper, lost.lower)) if (part.xs[0] != old.xs[0] || part.zs[0] != old.zs[0]) others.add(part);
        }
        others.removeIf(shape -> shape.count == old.count && shape.xs[0] == old.xs[0] && shape.zs[0] == old.zs[0]);
        others.addAll(planner.keyholesTouching(x0 - 24, z0 - 24, x1 + 24, z1 + 24));
        for (RiverForks.Fork fork : planner.forks.touching(x0 - 24, z0 - 24, x1 + 24, z1 + 24)) others.add(fork.arm);
        planner.forks.of(old.course.cell()).ifPresent(fork -> Arrays.fill(free, Math.max(0, fork.from - 10), Math.min(old.count, fork.to + 10), false));
        HotSprings hot = HotSprings.of(old, terrain);
        for (int i = 0; i < old.count; i += 2) {
            if (!free[i]) continue;
            int x = (int) Math.floor(old.xs[i]);
            int z = (int) Math.floor(old.zs[i]);
            int by = hot != null && Math.hypot(hot.place()[0] - x, hot.place()[2] - z) < 48 ? 2 : 0;
            for (WatercourseShape other : others) {
                if (by > 0) break;
                WatercourseShape.Probe probe = other.nearest(x, z);
                if (probe != null && probe.inside() < APART) by = 3;
            }
            for (StillWater body : still) {
                if (by == 0 && body.touches(x, z, x, z) && (body.mark(x, z) != StillWater.SHORE || body.away(x, z) < STILL_APART)) by = 4;
            }
            if (by == 0) continue;
            blocked[by]++;
            for (int j = Math.max(0, i - 4); j <= Math.min(old.count - 1, i + 4); j++) free[j] = false;
        }
    }

    // --- the levels ---

    /**
     * Lays out one stretch: where each pool ends, and with that how high its water stands. Of all ways to divide the
     * hillside into pools the one is taken that costs least, where long low pools cost nothing, and high steps, short pools and
     * cuts deep into the hill do.
     */
    private static Lay lay(WatercourseTerrain terrain, WatercourseShape old, int start, int end, SplittableRandom random) {
        int count = end - start;
        int[] ground = WatercourseShape.settle(Arrays.copyOfRange(old.xs, start, end), Arrays.copyOfRange(old.zs, start, end), terrain, 0, SIDE);
        for (int i = 1; i < count; i++) ground[i] = Math.min(ground[i], ground[i - 1]);
        // What it costs to have a lip at a point, beside the drop: no two brooks have them alike.
        double[] whim = new double[count];
        boolean[] lips = new boolean[count];
        for (int i = 0; i < count; i++) {
            whim[i] = 1.1 * random.nextDouble();
            lips[i] = !crosses(old, start + i);
        }
        double least = DEAREST;
        int[][] best = null;
        int bestFrom = 0;
        int bestTo = 0;
        double[][][] known = new double[count][Division.SUNK][LONG + 1];
        for (int from = 0; from <= Math.min(LEEWAY, count - LEAST); from += LEEWAY_STEP) {
            if (!joins(old, start + from, true)) continue;
            Division division = new Division(old, start, ground, lips, whim, known, from);
            for (int to = count - 1; to >= Math.max(count - 1 - LEEWAY, from + LEAST - 1); to -= LEEWAY_STEP) {
                if (!joins(old, start + to, false)) continue;
                double cost = division.cost(to);
                double each = cost / (to - from) + 0.004 * (count - (to - from));
                if (each >= least) continue;
                int[][] cuts = division.cuts(to);
                if (cuts.length == 0) continue;
                least = each;
                best = cuts;
                bestFrom = start + from;
                bestTo = start + to;
            }
        }
        return best == null ? null : shape(terrain, old, bestFrom, bestTo, best, random);
    }

    private static boolean crosses(WatercourseShape old, int index) {
        return WatercourseShape.crosses(step(old, index, 2, 1, 3), old.xs, old.zs);
    }

    /**
     * Whether a point lies in a slide or a bowl. A small fall of a kind of its own that lies in the grove as a whole gives way to
     * the pools, but none is cut in half.
     */
    private static boolean special(WatercourseShape old, int index) {
        for (Step step : old.steps) if (step.bowl() != null && index > step.index() - BOWL_ABOVE && index < step.index() + BOWL_BELOW) return true;
        return old.slide != null && index > old.slide.from - SLIDE_AROUND && index < old.slide.to + SLIDE_AROUND;
    }

    /** Whether the old brook can go over into a stretch, or go on after it, without cutting the pool or the lip of a fall. */
    private static boolean joins(WatercourseShape old, int index, boolean begins) {
        if (special(old, index)) return false;
        for (Step step : old.steps) {
            int way = begins ? index - step.index() : step.index() - index;
            int clear = begins || step.drop() <= 2 ? 2 : 4 + step.recess() + (step.style() == Style.HORSESHOE ? step.radius() + 2 : 0);
            if (way >= (begins ? 0 : 1) && way < clear) return false;
        }
        return true;
    }

    private static double drop(int drop) {
        return drop == 0 ? NECK : drop <= 2 ? 0 : 1.1 * (Math.min(drop, HIGHEST) - 2);
    }

    /**
     * All ways to divide a stretch into pools from one point on. The water of a pool stands as high as the ground at its end, or
     * a few blocks lower, so it is held by the land and never by a dam. On even land that still makes a step now and then,
     * and where there is none two pools are parted by a neck in the water.
     */
    private static final class Division {
        private static final int SUNK = 4;
        private final WatercourseShape old;
        private final int start;
        private final int[] ground;
        private final boolean[] lips;
        private final double[] whim;
        /** One more than what a pool costs, by its end, how far its water lies below the ground there and its length; 0 where not known yet. */
        private final double[][][] known;
        private final int from;
        /**
         * What the pools up to a lip cost, for each lip and how far below the ground the last of them lies, and the state before.
         * The first pool, whose water is that of the brook above, has a state of its own after those.
         */
        private final double[][] cost;
        private final int[][] before;

        Division(WatercourseShape old, int start, int[] ground, boolean[] lips, double[] whim, double[][][] known, int from) {
            this.old = old;
            this.start = start;
            this.ground = ground;
            this.lips = lips;
            this.whim = whim;
            this.known = known;
            this.from = from;
            cost = new double[ground.length][SUNK + 1];
            before = new int[ground.length][SUNK + 1];
            for (int j = from; j < ground.length; j++) {
                Arrays.fill(cost[j], Double.MAX_VALUE);
                if (j < from + SHORT || !lips[j]) continue;
                for (int sunk = 0; sunk < SUNK; sunk++) reach(j, ground[j - 1] - sunk, cost[j], before[j], sunk);
                int high = old.level[start + from];
                if (high > ground[j - 1]) continue;
                if (j - from <= LONG) {
                    cost[j][SUNK] = pool(from, j, high);
                    before[j][SUNK] = -1;
                }
                reach(j, high, cost[j], before[j], SUNK);
            }
        }

        /**
         * Looks for the cheapest way to a pool that ends at a point with its water at a height, over a lip above it.
         *
         * @param at where to keep what is found, or -1 for the end of the stretch
         */
        private void reach(int j, int water, double[] cost, int[] before, int at) {
            for (int i = Math.max(from + SHORT, j - LONG); i <= j - SHORT; i++) {
                double pool = -1;
                for (int sunk = 0; sunk <= SUNK; sunk++) {
                    if (this.cost[i][sunk] == Double.MAX_VALUE) continue;
                    int drop = above(i, sunk) - water;
                    if (drop < 0 || drop > (at < 0 ? FAREWELL : HIGHEST) || j - i < SHORT + drop / 3) continue;
                    if (pool < 0) pool = at < 0 || at == SUNK ? pool(i, j, water) : known(i, j, water, at);
                    double way = this.cost[i][sunk] + pool + whim[i] + (at < 0 && drop > 5 ? 3 + 0.2 * drop : drop(drop));
                    int slot = Math.max(0, at);
                    if (way >= cost[slot]) continue;
                    cost[slot] = way;
                    before[slot] = i * (SUNK + 1) + sunk;
                }
            }
        }

        private int above(int lip, int sunk) {
            return sunk == SUNK ? old.level[start + from] : ground[lip - 1] - sunk;
        }

        private double known(int i, int j, int water, int sunk) {
            double[] row = known[j][sunk];
            if (row[j - i] == 0) row[j - i] = 1 + pool(i, j, water);
            return row[j - i] - 1;
        }

        /** What one pool costs: cramped ones, those cut into the hill, and those that lie deeper than the old water did. */
        private double pool(int i, int j, int water) {
            double cost = Math.max(0, ROOMY - (j - i)) * 0.35 + Math.max(0, j - i - 18) * 0.12;
            for (int k = i; k < j; k += 2) {
                int cut = Math.min(DEEP, ground[k] - water);
                cost += 0.02 * cut * cut;
                if (old.level[start + k] - water > DEEPER) cost += 4;
            }
            return cost;
        }

        private final double[] endCost = new double[1];
        private final int[] endBefore = new int[1];

        double cost(int to) {
            endCost[0] = Double.MAX_VALUE;
            reach(to, old.level[start + to], endCost, endBefore, -1);
            return endCost[0];
        }

        /** The lips on the way to an end, each with the water above it, after the first and the last point. */
        int[][] cuts(int to) {
            List<int[]> cuts = new ArrayList<>();
            cost(to);
            for (int at = endBefore[0]; at >= 0; at = before[at / (SUNK + 1)][at % (SUNK + 1)]) {
                cuts.addFirst(new int[]{start + at / (SUNK + 1), above(at / (SUNK + 1), at % (SUNK + 1))});
            }
            return cuts.toArray(int[][]::new);
        }
    }

    /** A step at a path point, across the axis the brook mostly runs along there. */
    private static Step step(WatercourseShape old, int index, int above, int below, float lip) {
        int a = Math.max(0, index - 3);
        int b = Math.min(old.count - 1, index + 3);
        double dx = old.xs[b] - old.xs[a];
        double dz = old.zs[b] - old.zs[a];
        boolean alongX = Math.abs(dx) >= Math.abs(dz);
        int sign = (alongX ? dx : dz) < 0 ? -1 : 1;
        int drop = above - below;
        return new Step(index, alongX, sign, (int) Math.floor(alongX ? old.xs[index] : old.zs[index]), alongX ? old.zs[index] : old.xs[index],
                above, below, drop <= 2 ? Style.TERRACE : Style.CURTAIN, lip, 0, 0, drop < 4 ? 2 : 2 + Math.min(6, drop / 3));
    }

    // --- the pools ---

    private static Lay shape(WatercourseTerrain terrain, WatercourseShape old, int from, int to, int[][] cuts, SplittableRandom random) {
        int count = to - from;
        int[] level = new int[count];
        List<Step> steps = new ArrayList<>();
        List<Pool> pools = new ArrayList<>();
        double[][] wide = new double[2][count];
        float[] lips = new float[cuts.length + 2];
        lips[0] = old.half[from];
        lips[cuts.length + 1] = old.half[to];
        int water = old.level[from];
        for (int k = 0; k <= cuts.length; k++) {
            int a = k == 0 ? from : cuts[k - 1][0];
            int b = k == cuts.length ? to : cuts[k][0];
            int next = k == cuts.length ? old.level[to] : cuts[k][1];
            if (k > 0) {
                int drop = water - next;
                lips[k] = (float) (1.5 + (drop == 0 ? 0.5 : 1.5) * random.nextDouble() + 0.25 * Math.max(0, drop - 2));
                if (drop > 0) steps.add(step(old, a, water, next, lips[k]));
            }
            water = next;
            Arrays.fill(level, a - from, b - from, water);
            double[] most = new double[2];
            for (int side = 0; side < 2; side++) {
                double room = room(terrain, old, a, b, water, side == 0 ? 1 : -1);
                most[side] = Math.min(room, (3.4 + 4.2 * random.nextDouble()) * Math.min(1, 0.5 + (b - a) / 24.0));
            }
            pools.add(new Pool(a, b, water, most[0], most[1]));
        }
        for (int k = 0; k < pools.size(); k++) {
            Pool pool = pools.get(k);
            for (int side = 0; side < 2; side++) {
                double most = side == 0 ? pool.right : pool.left;
                // Where along the pool it is widest: seldom in the very middle, and not at the same place on both sides.
                double skew = 0.65 + 0.8 * random.nextDouble();
                for (int i = pool.from; i < pool.to; i++) {
                    double t = (i - pool.from + 0.5) / pool.length();
                    double lip = lips[k] + (lips[k + 1] - lips[k]) * t;
                    double bulge = Math.pow(Math.sin(Math.PI * Math.pow(t, skew)), 0.75);
                    wide[side][i - from] = Math.max(1.3, lip + (most - lip) * bulge);
                }
            }
        }
        for (Step step : steps) {
            // Under a higher fall the water has washed out a basin.
            for (int i = step.index() - from; step.drop() >= 4 && i < Math.min(count, step.index() - from + 3 + step.drop() / 3); i++) {
                for (double[] side : wide) side[i] = Math.max(side[i], step.lip() + 0.6);
            }
        }
        float[] half = new float[count];
        int[] depth = new int[count];
        float[][] shore = new float[2][count];
        for (int i = 0; i < count; i++) {
            double right = wide[0][i];
            double left = wide[1][i];
            double least = Math.max(Math.min(right, left), Math.max(right, left) - LOPSIDED);
            half[i] = (float) least;
            shore[0][i] = (float) Math.max(0, right - least);
            shore[1][i] = (float) Math.max(0, left - least);
            depth[i] = least + 0.5 * (shore[0][i] + shore[1][i]) > 4 ? 3 : 2;
        }
        return new Lay(from, to, level, half, depth, shore, List.copyOf(steps), List.copyOf(pools));
    }

    /** How far a pool can reach to one side before the land rises steeply or falls away from under it. */
    private static double room(WatercourseTerrain terrain, WatercourseShape old, int from, int to, int water, int side) {
        double room = WIDEST;
        for (int i = from + 2; i < to - 1; i += 3) {
            for (double off = 3; off <= 9; off += 3) {
                double[] at = beside(old, i, side * off);
                int ground = terrain.floor((int) Math.floor(at[0]), (int) Math.floor(at[1]));
                if (ground < water - 2) room = Math.min(room, off - 1.5);
                else if (ground > water + 2 + off * 0.7) room = Math.min(room, off - 0.5);
                else continue;
                break;
            }
        }
        return Math.max(1.6, room);
    }
}
