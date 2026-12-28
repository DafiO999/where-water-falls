package wherewaterfalls;

import java.util.SplittableRandom;

/**
 * The shape of a fall that froze: columns that swell and thin on their way down, thinner ice folded between them, ledges
 * where the water once broke and a bulge under each edge. Some columns end in the air as great teeth. Behind the lowest
 * step there may be a hollow, open at the ends, that one can walk through.
 *
 * <p>Places are given along the edge ({@code u}, 0 in its middle), out from it ({@code v}) and by height. All of it is
 * worked out from the seed and from how the rock behind it stands, so no two are alike.
 */
final class FrozenCurtain {
    /** Nothing of the fall; air it needs; and its ice. */
    static final byte NONE = 0;
    static final byte OPEN = 1;
    static final byte PACKED = 2;
    static final byte BLUE = 3;
    static final byte SNOW = 4;

    /** The rock a fall hangs on. */
    interface Rock {
        /** How far out it stands at a height. */
        double reach(double u, double y);

        /** Where the water ran over its edge. */
        double top(double u);
    }

    /** How far the ends of a fall take to run out into the rock beside it. */
    private static final double ENDS = 5;
    /** The least height of a step, and of the lowest one for a hollow behind it. */
    private static final int LEAST_STEP = 5;
    private static final int LEAST_HOLLOW = 8;
    /** How much of the slope one step may cut away behind itself. */
    private static final double CUT = 5.5;

    private final long seed;
    private final double half;
    private final int base;
    private final Rock rock;
    /** The edges of the steps from the top down, the foot at the end. */
    final double[] ledges;
    /** How far each step stands out before the one over it. */
    private final double[] forth;
    private final double[] middles;
    private final double[] radii;
    /** How far over the foot of a step a column ends, as a share of the step, or 0 for one that reaches down to it. */
    private final double[][] ends;
    /** How deep the hollow behind the lowest step goes into the rock, or 0. */
    final double hollow;
    private final double shell;
    /** The sides on which one gets into the hollow: 1 for the one towards lower u, 2 for the other. */
    private final int doors;
    private final double door;
    /** How open the ice between the columns is, how deep its folds are and how much of it is blue. */
    private final double gaps;
    private final double folds;
    private final double blue;

    /**
     * @param half   half the width of it
     * @param run    how far the rock comes out from the edge down to the foot
     * @param behind whether there may be a hollow
     */
    FrozenCurtain(long seed, double half, int base, int top, double run, boolean behind, Rock rock) {
        this.seed = seed;
        this.half = half;
        this.base = base;
        this.rock = rock;
        var random = new SplittableRandom(seed);
        int height = top - base;
        int steps = Math.max(1, (int) Math.ceil(run / CUT));
        // A high fall breaks more often, though now and then one hangs free all the way.
        if (height > 13 && random.nextDouble() < 0.75) steps = Math.max(steps, 1 + random.nextInt(1 + height / 11));
        steps = Math.max(1, Math.min(steps, height / LEAST_STEP));
        ledges = new double[steps + 1];
        forth = new double[steps];
        double[] shares = new double[steps];
        double sum = 0;
        for (int k = 0; k < steps; k++) sum += shares[k] = 0.65 + random.nextDouble() * 0.9 + (k == steps - 1 ? 0.35 : 0);
        double at = top;
        double out = 0;
        for (int k = 0; k < steps; k++) {
            ledges[k] = at;
            forth[k] = out;
            at -= height * shares[k] / sum;
            out += 1.1 + random.nextDouble() * 1.7;
        }
        ledges[steps] = base;

        double apart = 2.9 + random.nextDouble() * 2.6;
        int count = (int) Math.max(2, Math.round(2 * half / apart));
        middles = new double[count];
        radii = new double[count];
        ends = new double[count][steps];
        double thick = 1.15 + random.nextDouble() * 0.9 + Math.min(0.8, height / 45.0);
        double teeth = 0.15 + random.nextDouble() * 0.4;
        for (int i = 0; i < count; i++) {
            middles[i] = -half + (i + 0.5 + (random.nextDouble() - 0.5) * 0.8) * 2 * half / count;
            radii[i] = thick * (0.6 + random.nextDouble() * 0.85);
            for (int k = 0; k < steps; k++) {
                double roll = random.nextDouble();
                double end = 0.18 + random.nextDouble() * 0.5;
                ends[i][k] = roll < teeth ? end : 0;
            }
        }
        double last = ledges[steps - 1] - base;
        boolean open = random.nextDouble() < 0.8;
        double deep = 2.2 + random.nextDouble() * 2.3;
        hollow = behind && last >= LEAST_HOLLOW && open ? deep : 0;
        shell = 1.5 + random.nextDouble() * 0.7;
        doors = 1 + random.nextInt(3);
        door = 0.62 + random.nextDouble() * 0.16;
        gaps = random.nextDouble() * 0.5;
        folds = 0.4 + random.nextDouble() * 0.7;
        blue = random.nextDouble() * 0.3 - 0.12;
    }

    private double noise(int salt, double x, double y) {
        return FrozenIce.noise(seed + salt, x, y, salt * 7.3);
    }

    /** The edge of a step, which rises and falls along the fall. */
    private double ledge(double u, int k) {
        if (k == 0) return rock.top(u);
        if (k == ledges.length - 1) return base;
        return Math.min(rock.top(u), ledges[k] + 1.7 * noise(3 + k, u / 6.5, 0));
    }

    /** How much of the fall there is at a place along its edge, from 0 at its ends to 1. */
    private double share(double u) {
        double beside = Math.clamp((half - Math.abs(u)) / ENDS, 0, 1);
        double high = Math.clamp((rock.top(u) - base - 1) / 5, 0, 1);
        return WatercourseBanks.fade(Math.min(beside, high));
    }

    /** What the fall makes of a block over its foot. */
    byte at(double u, double v, int y) {
        if (Math.abs(u) >= half || y <= base || y > Math.round(rock.top(u))) return NONE;
        double share = share(u);
        if (share < 0.1) return NONE;
        int step = 0;
        while (step < ledges.length - 2 && y <= ledge(u, step + 1)) step++;
        double top = Math.round(ledge(u, step));
        double foot = step == ledges.length - 2 ? base : Math.round(ledge(u, step + 1));
        double natural = rock.reach(u, y);
        // Where the step breaks off, before the rock its water ran over.
        double edge = rock.reach(u, Math.min(top, rock.top(u))) + 0.5 + forth[step];
        double under = top - y;
        double over = y - foot;
        double sheet = sheet(u, y, step, over / Math.max(1, top - foot));
        double column = column(u, y, step, over, top - foot, under);
        double thick = Math.max(sheet, column) * Math.min(1, 0.5 + 0.22 * under);
        double front = edge + thick;
        double shown = natural - 0.5 + share * (front - natural + 0.5);
        boolean last = step == ledges.length - 2;
        boolean hollowed = last && hollow > 0 && share > 0.55;
        double back = edge;
        if (hollowed) {
            double way = Math.abs(u) / half;
            double roof = foot + Math.min(top - foot - 3, 3.8 + (0.2 + 0.25 * (noise(11, u / 5, 0) + 1)) * (top - foot) * (1 - way * way));
            if (y <= roof) {
                double bend = (y - foot) / (roof - foot + 1);
                back = edge - hollow * Math.sqrt(1 - bend * bend * 0.85) * (0.75 + 0.35 * noise(12, u / 4, y / 4.0));
                double inner = Math.max(edge + 0.3, front - shell - 0.4 * noise(13, u / 3, y / 3.0));
                boolean gate = over <= 3.4 && ((doors & 1) != 0 && Math.abs(u + door * half) < 1.4 || (doors & 2) != 0 && Math.abs(u - door * half) < 1.4);
                if (v > back && (v <= inner || gate || thick <= 0)) return OPEN;
            }
        }
        if (v > shown || thick <= 0 && v > edge - 1) {
            // Rock that comes out further down is cut away before the ice, less and less towards the ends.
            return v <= natural + 0.5 && v > back ? OPEN : NONE;
        }
        // Behind its face a fall is ice as far as the rock.
        if (v <= Math.min(edge - 1.2, natural - 0.6)) return NONE;
        if (under < 1 && FrozenIce.noise(seed + 21, u / 3.6, v / 3.6, 0) > -0.15) return SNOW;
        return block(u, y, shown - v, column > sheet);
    }

    /** The thinner ice between the columns, or 0 where there is none. */
    private double sheet(double u, int y, int step, double high) {
        double end = noise(31 + step, u / 3.4, 0) + gaps - 0.35;
        // It hangs down unevenly and leaves openings between the columns under it.
        if (end > 0 && high < Math.min(0.72, 0.25 + end)) return 0;
        return 0.9 + folds * (0.5 + 0.5 * Math.sin(u * 1.9 + 2.2 * noise(33, u / 6, y / 7.0))) + 0.4 * noise(34, u / 2.5, y / 4.5);
    }

    /** How far out the columns stand at a place, or 0 between them. */
    private double column(double u, int y, int step, double over, double height, double under) {
        double most = 0;
        for (int i = 0; i < middles.length; i++) {
            if (Math.abs(u - middles[i]) > 6) continue;
            double end = ends[i][step] * height;
            if (over <= end) continue;
            double middle = middles[i] + 0.9 * noise(41 + i, y / 6.5, step);
            double radius = radii[i] * (0.86 + 0.32 * noise(71 + i, y / 3.9, step)) * (1 + 0.3 * Math.exp(-under / 2.2));
            if (end > 0) radius *= Math.sqrt(Math.min(1, (over - end) / 5));
            else radius *= 1 + 0.55 * Math.exp(-(over - 1) / 1.7);
            double beside = Math.abs(u - middle);
            if (beside < radius) most = Math.max(most, 0.45 + 1.15 * Math.sqrt(radius * radius - beside * beside));
        }
        return most;
    }

    /** Packed ice on the outside, blue in the folds, in streaks that run down with the water, and deep inside. */
    private byte block(double u, int y, double deep, boolean column) {
        double streak = FrozenIce.noise(seed + 51, u / 1.9, y / 13.0, 0) + blue;
        return streak > (column ? 0.34 : 0.02) || deep > 1.6 && streak > -0.25 ? BLUE : PACKED;
    }
}
