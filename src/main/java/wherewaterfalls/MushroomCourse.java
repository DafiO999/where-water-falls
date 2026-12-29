package wherewaterfalls;

import wherewaterfalls.CoralFalls.Land;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;

/**
 * The way of a brook down a hill of a mushroom island, from its spring to the sea or to a last pool, block by block, and the
 * steps its water takes on it. It follows the land: no step stands higher than the ground beside it, and the highest one is
 * where the hill is steepest.
 */
final class MushroomCourse {
    /** The longest and the shortest it gets. */
    private static final int LONGEST = 104;
    private static final int SHORTEST = 20;
    /** How far the main step and any other may cut into the hill. */
    private static final double DEEP_CUT = 7.5;
    private static final double CUT = 3.4;
    /** Water never steps down by less, as single steps would turn running water into still water. */
    static final int LEAST_STEP = 2;

    /** A place where the water widens, at a point of the way and in the step that begins at another. */
    record Pool(int at, double radius, int from, int to) {}

    final double[] x = new double[LONGEST];
    final double[] z = new double[LONGEST];
    /** The lowest ground across the way, and the surface of the water. */
    final double[] ground = new double[LONGEST];
    final int[] level = new int[LONGEST];
    final double[] half = new double[LONGEST];
    final List<Pool> pools = new ArrayList<>();
    int count;
    /** Whether it ends in the sea. */
    boolean sea;
    /** The first point below the main step, and how high that is. */
    int main;
    int drop;
    int steps;
    /** How good a place it is, or below 0 where there is none. */
    double worth = -1;

    private MushroomCourse() {}

    /** Follows the land down from a place. */
    static MushroomCourse down(Land land, double fromX, double fromZ, double turned, int sea, SplittableRandom random) {
        var course = new MushroomCourse();
        course.trace(land, fromX, fromZ, turned, sea, random.nextLong());
        if (course.count >= SHORTEST) course.step(sea, random);
        return course;
    }

    private void trace(Land land, double px, double pz, double turned, int sea, long bend) {
        double heading = 0;
        double lowest = Double.MAX_VALUE;
        for (int k = 0; k < 16; k++) {
            double angle = k * Math.PI / 8;
            double around = 0;
            for (int far = 10; far <= 34; far += 8) around += land.at(px + far * Math.cos(angle), pz + far * Math.sin(angle));
            if (around >= lowest) continue;
            lowest = around;
            heading = angle;
        }
        heading += turned;
        double first = heading;
        double reached = Double.MAX_VALUE;
        int under = 0;
        for (int k = 0; k < LONGEST; k++) {
            x[k] = px;
            z[k] = pz;
            double here = Double.MAX_VALUE;
            for (int side = -1; side <= 1; side++) here = Math.min(here, land.at(px - 2.2 * side * Math.sin(heading), pz + 2.2 * side * Math.cos(heading)));
            ground[k] = here;
            count = k + 1;
            reached = Math.min(reached, here);
            if (land.at(px, pz) < sea - 0.5 && land.sea(px, pz) && ++under > 4) {
                this.sea = true;
                return;
            }
            // Where the land rises again for good the water stays.
            if (k > 12 && here > reached + 2.6) {
                count = Math.max(1, k - 3);
                return;
            }
            double lean = 3.2 * WatercourseBanks.noise(bend, k / 9.0, 0.5);
            double least = Double.MAX_VALUE;
            double turn = 0;
            for (int t = -3; t <= 3; t++) {
                double angle = heading + 0.15 * t;
                double ahead = 0.6 * land.at(px + 5 * Math.cos(angle), pz + 5 * Math.sin(angle)) + 0.4 * land.at(px + 11 * Math.cos(angle), pz + 11 * Math.sin(angle));
                double away = Math.IEEEremainder(angle - first, 2 * Math.PI);
                double cost = 0.9 * ahead + 0.32 * Math.abs(t - lean) + 0.45 * away * away;
                if (cost >= least) continue;
                least = cost;
                turn = 0.15 * t;
            }
            heading += turn;
            px += Math.cos(heading);
            pz += Math.sin(heading);
        }
    }

    private double lowest(int from, int to) {
        double low = Double.MAX_VALUE;
        for (int k = Math.max(0, from); k <= Math.min(count - 1, to); k++) low = Math.min(low, ground[k]);
        return low;
    }

    /** Lays the steps. */
    private void step(int sea, SplittableRandom random) {
        int steepest = -1;
        double most = 0;
        for (int k = 9; k < count - 5; k++) {
            double falls = ground[k - 2] - ground[Math.min(count - 1, k + 8)] + 1.4 * WatercourseBanks.noise(random.nextLong(), 0.5, 0.5);
            if (falls <= most) continue;
            most = falls;
            steepest = k;
        }
        if (steepest < 0) return;
        double narrow = 1 + 0.8 * random.nextDouble();
        double wide = 4.4 + 4.4 * Math.pow(random.nextDouble(), 1.2);
        long uneven = random.nextLong();
        int at = (int) Math.floor(lowest(0, 6) + 0.2);
        int highest = at;
        int began = 0;
        int cut = 0;
        List<Integer> starts = new ArrayList<>(List.of(0));
        level[0] = at;
        for (int k = 1; k < count; k++) {
            level[k] = at;
            half[k] = narrow + 0.45 * WatercourseBanks.noise(uneven, k / 5.0, 0.5);
            // The steepest stretch goes into one fall, and none of it is lost to a small step right before.
            boolean great = main == 0 && k <= steepest && (k == steepest || k >= steepest - 6 && lowest(k, k + 2) < at - 0.6);
            if (at <= sea || !great && (lowest(k, k + 2) >= at - 0.6 || k - began < 3)) continue;
            // It drops as far as the land ahead allows, and so gathers small steps into one.
            int look = great ? (int) (1.7 * wide) + 3 : 4 + random.nextInt(5);
            double most1 = great ? DEEP_CUT : CUT;
            while (look > 4 && ground[k] - lowest(k, k + look) > most1) look--;
            int to = Math.min((int) Math.floor(lowest(k, k + look) + 0.4), at - LEAST_STEP);
            if (this.sea && to <= sea + 1) to = sea;
            else if (!this.sea) to = Math.max(to, sea + 1);
            if (at - to < LEAST_STEP) {
                // The main step waits for the land to fall far enough.
                if (great && steepest < count - 6) steepest++;
                continue;
            }
            if (great) {
                main = k;
                drop = at - to;
            }
            cut = Math.max(cut, (int) (ground[k] - to));
            at = to;
            level[k] = at;
            began = k;
            starts.add(k);
            steps++;
        }
        if (main == 0) {
            // The land fell too evenly: the highest of the steps is the main one.
            for (int i = 1; i < starts.size(); i++) {
                int k = starts.get(i);
                if (level[k - 1] - level[k] <= drop) continue;
                drop = level[k - 1] - level[k];
                main = k;
            }
        }
        if (main == 0) return;
        half[0] = half[1];
        starts.add(count);
        for (int i = 0; i + 1 < starts.size(); i++) {
            int from = starts.get(i);
            int to = starts.get(i + 1);
            int length = to - from;
            boolean last = i + 2 == starts.size();
            if (from == 0) pools.add(new Pool(2, Math.min(2.2 + 1.5 * random.nextDouble(), 1 + length / 2.0), from, to));
            else if (from == main) {
                double radius = Math.min(wide, 2.4 + 0.55 * length);
                pools.add(new Pool(Math.min(count - 1, from + (int) Math.round(0.8 * radius)), radius, from, to));
            } else if (level[from] > sea && (length > 5 || last)) {
                double radius = Math.min(2 + 1.7 * random.nextDouble() + (last ? 1.4 : 0), 1 + length / 2.0);
                pools.add(new Pool(Math.min(count - 1, from + (int) Math.round(0.8 * radius)), radius, from, to));
            }
        }
        // Everything the water falls counts, its main step the most, and more steps are better than one. A deep cut and long
        // stretches without any step take away from it.
        worth = 0.7 * Math.min(20, highest - level[count - 1]) + 1.6 * Math.min(12, drop) + (this.sea ? 2 : 0) - 0.6 * Math.max(0, cut - 4)
                + 1.7 * Math.min(4, steps) + (level[main] > sea ? 4 : 0) - 0.07 * Math.max(0, count - 14 * (steps + 1)) - 0.16 * Math.max(0, 40 - count);
    }

    /** How far the water falls altogether. */
    int height() {
        return level[0] - level[count - 1];
    }

    boolean same(MushroomCourse other) {
        return count == other.count && Arrays.equals(level, other.level) && Arrays.equals(x, other.x) && Arrays.equals(z, other.z);
    }
}
