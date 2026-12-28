package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import wherewaterfalls.WatercourseShape.Probe;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * The falls of savanna courses. Most come down in broad, shallow terraces, their lips parted by low rocks with grass
 * on top, so several falls stand side by side. Where a large fall lies in open, level land it takes the shape of the
 * Victoria Falls: the river spreads into a wide sheet of water with low green islands and drops along its whole width
 * into a chasm across its way, which it leaves through a gorge at one place in the opposite wall.
 *
 * <p>All of it is drawn from the plan, the land and the seed, so every chunk makes its own share of the same falls.
 */
final class SavannaFalls {
    private static final long SALT = 0x536176616E6E6146L;
    private static final long CHASM_SALT = 0x436861736D536176L;

    /** How steeply the walls of a chasm rise from its pool, in blocks up for each one away. */
    private static final double CLIFF = 2.6;

    private SavannaFalls() {}

    /**
     * A low island or a rock in the water.
     *
     * @param t      how far its middle lies past the lip, negative above it
     * @param w      how far its middle lies to the right of the middle of the lip
     * @param length half its length along the way the water runs
     * @param width  half its width
     */
    record Isle(double t, double w, double length, double width, long seed) {
        /** How far a place lies inside the island's edge, as a share of its half width, or 0 outside. */
        double inside(double pt, double pw, int x, int z) {
            double out = Math.hypot((pt - t) / length, (pw - w) / width);
            if (out > 1.3) return 0;
            out += 0.24 * WatercourseBanks.noise(seed, x / 2.4, z / 2.4) * Math.min(1, width / 2);
            return Math.max(0, 1 - out);
        }
    }

    /**
     * What makes a step a savanna fall.
     *
     * @param chasm whether its water drops into a chasm; the lip then lies square to the course and not to an axis
     * @param x     where the course crosses the lip, and the way it runs there
     * @param left  how far the lip and the chasm reach to the left of the course, and to its right
     * @param gap   how wide the chasm is
     * @param swing how far the lip swings out and back
     * @param reach over how many blocks the river spreads above the lip
     */
    record Form(boolean chasm, double x, double z, double dx, double dz, double left, double right, double gap,
                double swing, int reach, int drop, long seed, List<Isle> isles) {
        /** How far a column lies along the course from the middle of the lip. */
        double t(int px, int pz) {
            return (px + 0.5 - x) * dx + (pz + 0.5 - z) * dz;
        }

        /** How far it lies to the right of the course. */
        double w(int px, int pz) {
            return (pz + 0.5 - z) * dx - (px + 0.5 - x) * dz;
        }

        private double side(double w) {
            return w > 0 ? right : left;
        }

        /** How far the edge of a chasm lies past its straight line at a place across the course. */
        private double lip(double w) {
            double end = side(w) - Math.abs(w);
            if (end <= 0) return 0;
            double broad = WatercourseBanks.noise(seed, w / 12.0, 0.5);
            double fine = WatercourseBanks.noise(seed + 1, w / 4.3, 0.5);
            return swing * (0.95 * broad + 0.4 * fine) * Math.min(1, end / 6);
        }

        /** How far the opposite wall of the chasm lies past that line. */
        private double wall(double w) {
            double end = side(w) - Math.abs(w);
            double lip = lip(w);
            double wide = Math.max(LEAST_GAP, gap - lip + 2.6 * WatercourseBanks.noise(seed + 2, w / 10.0, 0.5)
                    + 1.1 * WatercourseBanks.noise(seed + 3, w / 3.7, 0.5));
            // The chasm runs out round at both ends.
            double near = Math.clamp(1 - end / ROUND, 0.0, 1.0);
            return lip + wide * Math.sqrt(1 - near * near);
        }

        double past(int px, int pz) {
            return t(px, pz) - lip(w(px, pz));
        }

        /** How far a column below the lip lies from the water in the chasm, or into it where negative. */
        private double off(double t, double w) {
            double end = Math.abs(w) - side(w);
            if (end >= 0) return Math.hypot(Math.max(0, t - 3), end) + 0.3;
            return Math.max(t - wall(w), end);
        }

        /**
         * The path point a column by the chasm belongs to and how far it lies from the water, or null where the course
         * itself has the last word.
         *
         * @param step   the path point of the lip
         * @param inside how far the column lies from the water by the course alone
         */
        Probe probe(int step, double inside, int px, int pz) {
            double t = t(px, pz);
            if (t < -swing - 2 || t > gap + 24) return null;
            double w = w(px, pz);
            if (Math.abs(w) > side(w) + 18) return null;
            if (t - lip(w) > 0) {
                double off = off(t, w);
                // A column of the wide water above whose edge lies further out than the chasm goes with the bank.
                if (off >= inside && !(inside < 0 && t < wall(w))) return null;
                return new Probe(step + (int) Math.clamp(t, 0, gap + 2), off, false);
            }
            double off = Math.abs(w) - side(w) + 1;
            return t < -3 && inside <= 0 && off <= 0 ? null : new Probe(Math.max(0, step - 1), off, false);
        }

        /** How many path points past the lip lie beside its chasm. */
        int after() {
            return chasm ? (int) gap + 24 : 0;
        }

        /** Path points on either side of a chasm's edge over which the course runs straight. */
        double straight() {
            return Math.max(18, gap + 8);
        }

        /** How many path points on either side of a chasm its edge decides which water a column takes. */
        double span() {
            return swing + 6;
        }

        /**
         * How high the island at a column stands above the water, or 0 where there is none.
         *
         * @param past how far the column lies past the lip
         */
        double isle(Step step, int px, int pz, double past) {
            if (past > 0 || past < -reach - 8) return 0;
            double w = chasm ? w(px, pz) : step.across(px, pz);
            double high = 0;
            for (Isle isle : isles) {
                double inside = isle.inside(past, w, px, pz);
                if (inside > 0) high = Math.max(high, Math.min(chasm ? 1.45 : 1.2, 0.35 + inside * isle.width * 0.7));
            }
            return high;
        }

        /** Whether a column lies on an island broad enough to be overgrown; the small ones are bare rock. */
        boolean wooded(Step step, int px, int pz) {
            double past = step.past(px, pz);
            double w = chasm ? w(px, pz) : step.across(px, pz);
            for (Isle isle : isles) if (isle.width >= WOODED && isle.inside(past, w, px, pz) > 0) return true;
            return false;
        }

        /** How high the wall across a chasm stands above the pool at least: the land there is hardly ever lower. */
        double edge(int px, int pz) {
            double t = t(px, pz);
            double w = w(px, pz);
            double beyond = t - wall(w);
            double end = Math.abs(w) - side(w);
            if (beyond < 0 && end < 0 || t < 0) return 0;
            double far = Math.max(beyond, end);
            double high = drop * (0.72 + 0.16 * WatercourseBanks.noise(seed + 4, w / 13.0, t / 13.0));
            return high * (1 - WatercourseBanks.fade(Math.clamp((far - 4) / 9, 0.0, 1.0)));
        }

        /**
         * How high above the pool ground that is there already stays standing beside a chasm: up to the land above, in a
         * calm wall that bulges here and there. It eases into slopes where the gorge has left the chasm behind.
         */
        double cliff(int px, int pz, double excess) {
            double bulge = WatercourseBanks.noise(seed + 6, px / 7.0, pz / 7.0);
            double high = Math.min(drop, Math.max(0, CLIFF * excess * (1 + 0.35 * bulge) + 1.5 * bulge));
            return high * (1 - WatercourseBanks.fade(Math.clamp((t(px, pz) - gap - 8) / 16, 0.0, 1.0)));
        }

        /** Whether a column lies on the ground across the chasm, where its spray keeps everything green. */
        boolean green(int px, int pz) {
            double t = t(px, pz);
            double w = w(px, pz);
            return t > 0 && t < gap + 17 + 4 * WatercourseBanks.noise(seed + 5, w / 7.0, t / 7.0)
                    && Math.abs(w) < side(w) + 7;
        }

        /** The land the falls take up, from the least x and z to the greatest. */
        int[] bounds() {
            double minX = Double.MAX_VALUE, minZ = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
            for (double t : new double[]{-swing - 7, gap + swing + 5}) {
                for (double w : new double[]{-left - 3, right + 3}) {
                    double px = x + t * dx - w * dz;
                    double pz = z + t * dz + w * dx;
                    minX = Math.min(minX, px);
                    maxX = Math.max(maxX, px);
                    minZ = Math.min(minZ, pz);
                    maxZ = Math.max(maxZ, pz);
                }
            }
            return new int[]{(int) Math.floor(minX), (int) Math.floor(minZ), (int) Math.ceil(maxX), (int) Math.ceil(maxZ)};
        }

        /** Whether the falls and the rock around them may reach into a piece of land. */
        boolean meets(int x0, int z0, int width, int length) {
            int[] land = bounds();
            return land[0] - 12 <= x0 + width && land[2] + 12 >= x0 && land[1] - 12 <= z0 + length && land[3] + 12 >= z0;
        }

        /** Where the water of a long lip lands: at many places along it, so spray stands in the whole chasm. */
        void impacts(Step step, List<WaterfallEffects.Impact> impacts) {
            Direction direction = Math.abs(dx) >= Math.abs(dz) ? dx > 0 ? Direction.EAST : Direction.WEST
                    : dz > 0 ? Direction.SOUTH : Direction.NORTH;
            for (double w = -left + 4; w <= right - 3; w += SPRAY) {
                double t = lip(w) + 1;
                BlockPos at = BlockPos.containing(x + t * dx - w * dz, step.below() + 1, z + t * dz + w * dx);
                if (isle(step, at.getX() - (int) Math.round(2 * dx), at.getZ() - (int) Math.round(2 * dz), -1) > 0) continue;
                impacts.add(new WaterfallEffects.Impact(at, 9, Math.clamp(step.drop(), 3, 192), direction, 0, step.drop() + 5));
            }
        }
    }

    /** Half the width from which an island has soil and shrubs on it. */
    private static final double WOODED = 1.9;
    /** The least a chasm is wide, and over how many blocks its ends are rounded. */
    private static final double LEAST_GAP = 6;
    private static final double ROUND = 6;
    /** Blocks between the places along a lip where spray rises. */
    private static final int SPRAY = 4;

    /** The least a fall drops into a chasm, on a river and on a brook. */
    private static final int RIVER_DROP = 7;
    private static final int BROOK_DROP = 9;
    /** The least the lip is long from end to end, and the most it reaches to one side. */
    private static final double RIVER_LEAST = 34;
    private static final double BROOK_LEAST = 22;
    private static final double RIVER_MOST = 30;
    private static final double BROOK_MOST = 17;
    /** The least it reaches to either side. */
    private static final double LEAST_SIDE = 4;
    /** Path points between the places where the land beside a lip is read. */
    private static final int LOOK = 4;
    /** How far a course may stray from a straight line where it crosses a chasm. */
    private static final double STRAIGHT = 1.4;

    /** How far a chasm may eat back into the high land from where the water came down before, and how deep it gets. */
    private static final int RIVER_RETREAT = 64;
    private static final int BROOK_RETREAT = 44;
    private static final int RIVER_DEEPEST = 38;
    private static final int BROOK_DEEPEST = 26;
    /** The least length a brook has behind it before it can spread over a chasm: the small ones stay small. */
    private static final int BROOK_RUN = 72;
    /** Small steps this high in the river above are taken out, by lowering the water. */
    private static final int EVEN = 4;
    /** Path points between two places the land is read for. */
    private static final int APART = 5;
    /** How far from where it was found a lip may move once the course is straight there: the ground differs a little. */
    private static final int AROUND = 10;

    /**
     * Moves the falls of a savanna course back into the high land they come down from, as such falls cut their gorges
     * upstream, where that gives them room for a chasm. This only lowers water.
     *
     * @param lip where the edge of the chasm was before the course was straightened there, or null
     * @return the first path point below the edge, or -1 where there is no room
     */
    static int retreat(float[] xs, float[] zs, int[] level, WatercourseTheme[] theme, WatercourseTerrain terrain,
                       boolean river, long course, int tries, double[] lip) {
        int count = level.length;
        int room = room(river);
        // Where the land was found good before, the water is brought down to it a little further.
        int even = lip == null ? EVEN : 2 * EVEN;
        int least = (river ? RIVER_DROP : BROOK_DROP) - (lip == null ? 0 : 2);
        int deepest = river ? RIVER_DEEPEST : BROOK_DEEPEST;
        int far = (river ? RIVER_RETREAT : BROOK_RETREAT) + (lip == null ? 0 : AROUND);
        List<int[]> places = new ArrayList<>();
        int known = lip == null ? 0 : nearest(xs, zs, lip);
        for (int i = Math.max(room + 32, river ? 0 : BROOK_RUN); i < count - gorge(river) - 18; i++) {
            if (lip == null ? i % APART != 0 : Math.abs(i - known) > AROUND) continue;
            if (theme[i] != WatercourseTheme.SAVANNA || level[i - 3 - room] - level[i - 1] > even) continue;
            int foot = i;
            while (foot + 1 < Math.min(count - 18, i + far) && level[i - 1] - level[foot + 1] <= deepest) foot++;
            // The water leaves the gorge where it has come down as far as it will.
            while (foot > i + gorge(river) && level[foot - 1] == level[foot]) foot--;
            int drop = level[i - 1] - level[foot];
            if (drop >= least && foot >= i + gorge(river)) places.add(new int[]{i, foot, drop});
        }
        int[] best = null;
        double widest = 0;
        for (int[] place : places) {
            Form form = chasm(place[0], level[place[0] - 1], level[place[1]], room + 2, xs, zs, terrain, river, course, tries);
            if (form == null) continue;
            // Better where the course hardly has to be straightened.
            boolean bent = bent(xs, zs, place[0], new double[]{form.dx(), form.dz()}, form.gap());
            double wide = form.left() + form.right() + place[2] - (bent ? 15 : 0);
            if (best != null && wide <= widest) continue;
            widest = wide;
            best = place;
        }
        if (best == null) return -1;
        int above = level[best[0] - 1];
        for (int j = best[0] - 3 - room; j < best[0]; j++) level[j] = above;
        java.util.Arrays.fill(level, best[0], best[1], level[best[1]]);
        return best[0];
    }

    /** Path points of level water a chasm needs above it, and of its own water below. */
    private static int room(boolean river) {
        return river ? 26 : 18;
    }

    private static int gorge(boolean river) {
        return river ? 20 : 15;
    }

    /** The path point nearest a place. */
    private static int nearest(float[] xs, float[] zs, double[] place) {
        int best = 0;
        for (int i = 1; i < xs.length; i++) {
            if (Math.hypot(xs[i] - place[0], zs[i] - place[1]) < Math.hypot(xs[best] - place[0], zs[best] - place[1])) best = i;
        }
        return best;
    }

    /**
     * Gives the fall that {@link #retreat} moved its chasm. The river above is level for as far as it spreads, the land
     * there about level with it, and the land beyond high enough to be the other wall.
     *
     * @param tries how many more stretches of the course may be straightened
     */
    static List<Step> chasms(List<Step> steps, int chasm, float[] xs, float[] zs, WatercourseTerrain terrain,
                             boolean river, long course, int tries) {
        for (int k = 0; chasm >= 0 && k < steps.size(); k++) {
            Step step = steps.get(k);
            if (step.index() != chasm) continue;
            int before = chasm - (k > 0 ? steps.get(k - 1).index() : 0);
            Form form = chasm(chasm, step.above(), step.below(), before, xs, zs, terrain, river, course, tries);
            if (form == null) break;
            List<Step> formed = new ArrayList<>(steps);
            formed.set(k, step.with(form, Style.CHASM, (float) Math.max(form.left(), form.right())));
            return formed;
        }
        return steps;
    }

    private static Form chasm(int i, int above, int below, int before, float[] xs, float[] zs, WatercourseTerrain terrain,
                              boolean river, long course, int tries) {
        int room = room(river);
        if (before < room + 2 || i < room + 30 || i + gorge(river) + 16 >= xs.length) return null;
        double[] way = way(xs, zs, i);
        var random = new SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ CHASM_SALT, (int) (course >> 32),
                (int) course));
        double gap = (river ? 8 : 6.5) + 3 * random.nextDouble() + Math.min(2, (above - below) / 12.0);
        // The river seldom comes over the middle of the lip.
        double most = river ? RIVER_MOST : BROOK_MOST;
        double one = most * (0.45 + 0.55 * random.nextDouble());
        double other = most * (0.85 + 0.15 * random.nextDouble());
        boolean mirrored = random.nextBoolean();
        double left = open(terrain, xs[i], zs[i], way, -1, mirrored ? one : other, gap, above, below);
        double right = open(terrain, xs[i], zs[i], way, 1, mirrored ? other : one, gap, above, below);
        if (Math.min(left, right) < LEAST_SIDE || left + right < (river ? RIVER_LEAST : BROOK_LEAST)) return null;
        // A bend beside the lip is straightened first, and where that doesn't help the fall stays an ordinary one.
        if (tries == 0 && bent(xs, zs, i, way, gap)) return null;
        int reach = (int) Math.min(before - 2, (river ? 30 : 20) + (river ? 16 : 8) * random.nextDouble());
        double swing = Math.min(4.6, (left + right) * 0.09) * (0.75 + 0.25 * random.nextDouble());
        List<Isle> isles = isles(random, left, right, reach, river);
        return new Form(true, xs[i], zs[i], way[0], way[1], left, right, gap, swing, reach, above - below,
                random.nextLong(), isles);
    }

    /** The way a course runs around one of its path points. */
    private static double[] way(float[] xs, float[] zs, int i) {
        int a = Math.max(0, i - 14);
        int b = Math.min(xs.length - 1, i + 12);
        double dx = xs[b] - xs[a];
        double dz = zs[b] - zs[a];
        double length = Math.max(1.0E-3, Math.hypot(dx, dz));
        return new double[]{dx / length, dz / length};
    }

    /** Whether a course bends where it crosses a chasm. */
    private static boolean bent(float[] xs, float[] zs, int i, double[] way, double gap) {
        for (int j = Math.max(0, i - 16); j <= Math.min(xs.length - 1, i + (int) gap + 5); j++) {
            if (Math.abs((zs[j] - zs[i]) * way[0] - (xs[j] - xs[i]) * way[1]) > STRAIGHT) return true;
        }
        return false;
    }

    /** The first step over a chasm whose course bends there, or null. */
    static Step bent(List<Step> steps, float[] xs, float[] zs) {
        for (Step step : steps) {
            Form form = step.form();
            if (form != null && form.chasm() && bent(xs, zs, step.index(), way(xs, zs, step.index()), form.gap())) {
                return step;
            }
        }
        return null;
    }

    /** How far to one side of a course the land is open enough for the wide water, its lip and the chasm below. */
    private static double open(WatercourseTerrain terrain, double x, double z, double[] way, int side, double most,
                               double gap, int above, int below) {
        double open = 0;
        int poor = 0;
        for (double w = LOOK; w <= most + LOOK - 0.01; w += LOOK) {
            boolean fits = true;
            for (double t : new double[]{-18, -8, -1}) {
                int over = ground(terrain, x, z, way, t, side * w) - above;
                fits &= over >= -4 && over <= 8;
            }
            for (double t : new double[]{gap + 2, gap + 7}) {
                int over = ground(terrain, x, z, way, t, side * w) - below;
                fits &= over >= 0.45 * (above - below) && over <= above - below + 9;
            }
            // A single hollow or knoll doesn't end the lip.
            poor = fits ? 0 : poor + 1;
            if (poor > 1) break;
            if (fits) open = Math.min(most, w);
        }
        return open;
    }

    private static int ground(WatercourseTerrain terrain, double x, double z, double[] way, double t, double w) {
        return terrain.floor((int) Math.floor(x + t * way[0] - w * way[1]), (int) Math.floor(z + t * way[1] + w * way[0]));
    }

    /** The islands above a chasm: a few that reach its edge and part the fall, and others further up the river. */
    private static List<Isle> isles(SplittableRandom random, double left, double right, int reach, boolean river) {
        List<Isle> isles = new ArrayList<>();
        double lip = left + right;
        double size = river ? 1 : 0.7;
        int parts = Math.max(1, (int) Math.round(lip / (15 + 7 * random.nextDouble())));
        for (int n = 0; n < parts; n++) {
            double w = -left + lip * (n + 0.25 + 0.5 * random.nextDouble()) / parts;
            // Now and then a wooded island, otherwise a rock.
            boolean broad = random.nextDouble() < 0.6;
            double width = size * (broad ? 3.2 + 2.6 * random.nextDouble() : 1.4 + 1.2 * random.nextDouble());
            double length = width * (broad ? 1.5 + 0.9 * random.nextDouble() : 1.3 + 0.9 * random.nextDouble());
            double t = -length * (0.45 + 0.4 * random.nextDouble());
            long shape = random.nextLong();
            // The river itself always runs on past them, and so does water at either end.
            if (Math.abs(w) < width + 1.5) w = (w < 0 ? -1 : 1) * (width + 1.5 + random.nextDouble());
            if (w - width < -left + 2.5 || w + width > right - 2.5) continue;
            isles.add(new Isle(t, w, length, width, shape));
        }
        int more = (int) Math.round(lip * reach / 260 * (0.7 + 0.6 * random.nextDouble()));
        for (int n = 0; n < more; n++) {
            double width = size * (1.3 + 2.4 * random.nextDouble() * random.nextDouble());
            double length = width * (2 + 1.8 * random.nextDouble());
            double t = -9 - length - (reach - 9) * random.nextDouble();
            // The river is narrower further up.
            double share = Math.clamp((reach + t) / (reach - 8.0), 0.25, 1.0);
            double w = (-left + lip * random.nextDouble()) * share;
            isles.add(new Isle(t, w, length, width, random.nextLong()));
        }
        return List.copyOf(isles);
    }

    /** Widens the river above a chasm, narrows it below, and stands its gorge between sheer walls. */
    static void spread(Step step, float[] half, int[] depth, boolean[] slot, int next) {
        Form form = step.form();
        int i = step.index();
        float most = (float) Math.max(form.left(), form.right()) - 1;
        for (int j = Math.max(0, i - form.reach()); j < i; j++) {
            float ease = ease(form, i - j);
            half[j] = Math.max(half[j], half[j] + (most - half[j]) * ease);
            depth[j] = ease < 0.3 ? depth[j] : i - j > 7 ? 3 : 2;
        }
        int foot = i + (int) Math.ceil(form.gap());
        for (int j = i; j < Math.min(half.length, foot + 4); j++) depth[j] = Math.max(depth[j], step.plunge());
        for (int j = i; j < Math.min(half.length, next); j++) half[j] = Math.min(half[j], Math.max(2.2F, half[j] * 0.8F));
        for (int j = i; j < Math.min(half.length, Math.min(next, i + GORGE)); j++) slot[j] = true;
    }

    /** The longest gorge that leads out of a chasm. */
    private static final int GORGE = 48;

    /** How much of its full width the river has a way above a chasm. */
    private static float ease(Form form, int above) {
        return (float) WatercourseBanks.fade(Math.clamp((form.reach() - above) / (form.reach() * 0.7), 0.0, 1.0));
    }

    /** Lets both shores of the wide water above a chasm run to their own end of the lip. */
    static void shores(List<Step> steps, float[] half, float[][] shore) {
        for (Step step : steps) {
            Form form = step.form();
            if (form == null || !form.chasm()) continue;
            int i = step.index();
            double most = Math.max(form.left(), form.right());
            for (int j = Math.max(0, i - form.reach()); j < i; j++) {
                float ease = ease(form, i - j);
                if (ease <= 0) continue;
                double loose = Math.clamp((i - j - 3) / 6.0, 0.0, 1.0);
                for (int side = 0; side < 2; side++) {
                    double less = (most - (side == 0 ? form.right() : form.left())) * ease;
                    double ragged = loose * 2.4 * WatercourseBanks.noise(form.seed() + 6 + side, j / 7.0, 0.5);
                    shore[side][j] = (float) (Math.min(ragged, 2.5) - less - 0.01);
                }
            }
        }
    }

    /** The highest drop that can come down in terraces, and path points between two of them. */
    private static final int MOST_TERRACED = 9;
    private static final int LEAST_SHELF = 5;

    /**
     * Turns ordinary savanna falls into broad terraces with rocks in their lips. A terrace lowers the water above the
     * next one, which only ever cuts deeper into the ground.
     */
    static List<Step> terraces(List<Step> steps, float[] xs, float[] zs, int[] level, float[] half,
                               WatercourseTheme[] theme, long seed, boolean river, long course) {
        List<Step> formed = new ArrayList<>();
        for (int k = 0; k < steps.size(); k++) {
            Step step = steps.get(k);
            if (theme[step.index()] != WatercourseTheme.SAVANNA || step.form() != null
                    || step.style() != Style.CURTAIN && step.style() != Style.TERRACE && step.style() != Style.VEIL) {
                formed.add(step);
                continue;
            }
            var random = new SplittableRandom(WatercoursePlanner.mix(seed ^ SALT ^ course, step.line(), (int) step.center()));
            int before = step.index() - (k > 0 ? steps.get(k - 1).index() : 0);
            List<Step> tiers = random.nextDouble() < 0.65 ? tiers(step, before, xs, zs, level, half, river, random) : List.of(step);
            for (Step tier : tiers) formed.add(parted(tier, river, random));
        }
        return List.copyOf(formed);
    }

    /** Splits a fall into terraces a few blocks high with broad shelves between them, where the course has room. */
    private static List<Step> tiers(Step step, int before, float[] xs, float[] zs, int[] level, float[] half,
                                    boolean river, SplittableRandom random) {
        int drop = step.drop();
        if (drop < 4 || drop > MOST_TERRACED || step.style() == Style.VEIL) return List.of(step);
        int count = drop >= 7 ? 3 : 2;
        int shelf = LEAST_SHELF + random.nextInt(river ? 5 : 3);
        while (count > 1 && before < (count - 1) * shelf + 8) count--;
        List<Step> tiers = new ArrayList<>();
        int water = step.above();
        for (int t = 0; t < count; t++) {
            int index = step.index() - (count - 1 - t) * shelf;
            int below = t == count - 1 ? step.below() : water - Math.max(2, (water - step.below()) / (count - t));
            int from = Math.max(0, index - 3);
            int to = Math.min(xs.length - 1, index + 3);
            boolean alongX = Math.abs(xs[to] - xs[from]) >= Math.abs(zs[to] - zs[from]);
            double way = step.alongX() ? xs[to] - xs[from] : zs[to] - zs[from];
            if (alongX != step.alongX() || Math.signum(way) != step.sign()) return List.of(step);
            int line = (int) Math.floor(alongX ? xs[index] : zs[index]);
            if (!tiers.isEmpty() && step.sign() * (line - tiers.getLast().line()) < 3) return List.of(step);
            float lip = half[index] + (river ? 3 : 1.8F) + (river ? 3 : 1.6F) * (float) random.nextDouble();
            tiers.add(new Step(index, alongX, step.sign(), line, alongX ? zs[index] : xs[index], water, below,
                    Style.TERRACE, lip, 0, 0, t == count - 1 ? step.plunge() : 2));
            water = below;
        }
        for (int t = 0; t < count - 1; t++) {
            java.util.Arrays.fill(level, tiers.get(t).index(), tiers.get(t + 1).index(), tiers.get(t).below());
        }
        return tiers;
    }

    /** The narrowest lip, as half its width, that rocks may part. */
    private static final float PARTED = 3.6F;

    /** Broadens a lip and stands low rocks with grass on them in it, so its water falls in several places. */
    private static Step parted(Step step, boolean river, SplittableRandom random) {
        float lip = Math.min(river ? 14 : 8, step.lip() * (1.05F + 0.35F * (float) random.nextDouble()));
        List<Isle> isles = new ArrayList<>();
        if (lip >= PARTED) {
            int parts = 1 + (int) ((2 * lip - 5) / 7 + random.nextDouble() * 0.8);
            for (int n = 0; n < parts; n++) {
                double w = -lip + 2 * lip * (n + 0.2 + 0.6 * random.nextDouble()) / parts;
                double width = (river ? 1.1 : 0.9) + (river ? 1.5 : 0.8) * random.nextDouble();
                double length = width * (1.1 + 1.2 * random.nextDouble());
                double t = -length * (0.3 + 0.5 * random.nextDouble());
                long shape = random.nextLong();
                if (Math.abs(w) + width > lip - 1.2) continue;
                isles.add(new Isle(t, w, length, width, shape));
            }
        }
        Form form = new Form(false, 0, 0, 0, 0, lip, lip, 0, 0, 12, step.drop(), 0, List.copyOf(isles));
        return step.with(form, step.style(), lip);
    }

    /** How far a column lies on an island beside a fall, as {@link Probe#inside}, or 0 where there is none. */
    static double onIsle(Step step, int x, int z) {
        double high = step.form().isle(step, x, z, step.past(x, z));
        // Just beside the water as far as its banks go: how high it stands is told by the island itself.
        return high > 0 ? Math.min(0.9, high * 0.6) : 0;
    }
}
