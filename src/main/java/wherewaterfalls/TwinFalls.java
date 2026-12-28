package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.Watercourse.Outlet;
import wherewaterfalls.Watercourse.OutletType;
import wherewaterfalls.Watercourse.Source;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.SplittableRandom;
import java.util.function.LongPredicate;

/**
 * Finds the hollows that lie between two heights, and lets a brook fall into one from either side: two falls that face
 * each other over one basin, with one way out.
 *
 * <p>Both are brooks like all others. Each springs from water of its own, finds its way over its own height, and has a
 * width and a kind of fall drawn for it, so the two are siblings and no mirror images. Where they fall from, how high and
 * at what angle to each other is up to the land. Only the basin is made here, out of the pools of the two: how broad it
 * is, and whether a rock or a spit of land stands between the falls, is drawn for each place from its own seed.
 *
 * <p>The world is divided into squares that hold one pair at most. The search reads only the terrain noise and what ranks
 * above these falls: rivers, great horseshoe falls and cliff rivers. Other brooks give way to them.
 */
final class TwinFalls {
    /** Size of the squares that hold one pair at most, and how far the middle of its basin stays from their edges. */
    static final int SQUARE = 1024;
    private static final int MARGIN = 160;
    /** How far any path of a pair stays from the edges of its square, so those of two squares never meet. */
    private static final int INSIDE = 28;
    private static final long SALT = 0x5477696E46616C6CL;
    /** Spacing of the first look at the land, and of the readings after that. */
    private static final int COARSE = 32;
    private static final int FINE = 8;
    /** Places looked at closely in a square, and those a pair is worked out for, at the most. */
    private static final int TRIES = 6;
    private static final int SITES = 5;
    /** How far the middle found may lie from the place it was looked for at. */
    private static final int SHIFT = 16;
    /** The furthest any path of a pair runs from the middle of its basin. */
    static final int LONGEST = 240;
    /** How much higher the ground has to stand on both sides at the first look. */
    private static final int ROUGH = 9;
    /** How high each of the falls is. */
    private static final int LEAST_DROP = 8;
    private static final int MOST_DROP = 30;
    /** How far from the middle a lip may lie. */
    private static final int NEAREST = 11;
    private static final int FURTHEST = 27;
    /** Directions the land around a place is read in, and how far apart the two falls have to lie, in degrees. */
    private static final int RAYS = 24;
    private static final double LEAST_ANGLE = 120;
    private static final double LEAST_WAY = 50;
    /** The least a place has to score. */
    private static final double GOOD = 30;
    /** How long an arm asks to be, from its source to its lip. */
    private static final int SHORT = 40;
    private static final int LONG = 125;
    /** How far the ways of the arms stay from each other and from the stream that leaves the basin. */
    private static final double APART = 34;
    /** How close another brook may come to an arm, and to the water it starts from. */
    private static final double CLEAR = 36;
    private static final double SOURCE_CLEAR = 56;
    private static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] DZ = {0, 1, 1, 1, 0, -1, -1, -1};
    private static final Style[] STYLES = {Style.CURTAIN, Style.HORSESHOE, Style.VEIL, Style.FAN};

    private TwinFalls() {}

    /** The way of the water out of a basin, and what it ends in. */
    record Out(List<Node> nodes, OutletType type, int y) {}

    /** What a pair asks of the planner. */
    interface Country {
        /** Whether nothing that ranks above these falls, and no village, comes near a place. */
        boolean clear(int x, int z);

        /** Whether no other fall of its own kind holds a cell. */
        boolean free(Cell cell);

        /** What water could start from a place, or null. */
        Source source(int x, int z);

        /** The way from a basin down to other water, or null. */
        Out onward(int x, int z, int level, LongPredicate allowed);
    }

    /** A place on a height where a brook can fall into the hollow. */
    private record Lip(double angle, double r, int above, double score) {}

    /** A hollow between two heights: its middle, the water level in it, and the two lips. */
    private record Site(int x, int z, int below, Lip one, Lip two, double score) {}

    // --- the search ---

    /** The hollows of a square that look right from a few widely spaced readings, best first. */
    static List<int[]> promising(WatercourseTerrain terrain, int squareX, int squareZ) {
        int x0 = squareX * SQUARE + MARGIN - COARSE;
        int z0 = squareZ * SQUARE + MARGIN - COARSE;
        int size = (SQUARE - 2 * MARGIN) / COARSE + 3;
        int[][] floor = new int[size][size];
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) floor[i][j] = terrain.floor(x0 + i * COARSE, z0 + j * COARSE);
        }
        List<int[]> found = new ArrayList<>();
        for (int i = 1; i < size - 1; i++) {
            for (int j = 1; j < size - 1; j++) {
                int low = floor[i][j];
                if (low < terrain.seaLevel()) continue;
                int best = 0;
                for (int a = 0; a < 8; a++) {
                    int one = floor[i + DX[a]][j + DZ[a]] - low;
                    if (one < ROUGH) continue;
                    for (int gap = 3; gap <= 4; gap++) {
                        int b = a + gap & 7;
                        int two = floor[i + DX[b]][j + DZ[b]] - low;
                        if (two < ROUGH) continue;
                        // The way out leads off to the side, where the two leave more room.
                        int out = Integer.MAX_VALUE;
                        for (int c = 0; c < 8; c++) {
                            if (gap(a, c) >= 2 && gap(b, c) >= 2) out = Math.min(out, floor[i + DX[c]][j + DZ[c]] - low);
                        }
                        if (out > 5) continue;
                        best = Math.max(best, Math.min(one, 26) + Math.min(two, 26) + (gap == 4 ? 4 : 0) - Math.max(0, out));
                    }
                }
                if (best > 0) found.add(new int[]{x0 + i * COARSE, z0 + j * COARSE, best});
            }
        }
        found.sort(Comparator.comparingInt((int[] spot) -> -spot[2]).thenComparingInt(spot -> spot[0])
                .thenComparingInt(spot -> spot[1]));
        List<int[]> kept = new ArrayList<>();
        for (int[] spot : found) {
            if (kept.size() == TRIES) break;
            if (kept.stream().noneMatch(other -> Math.max(Math.abs(other[0] - spot[0]), Math.abs(other[1] - spot[1]))
                    <= COARSE)) kept.add(spot);
        }
        return kept;
    }

    private static int gap(int a, int b) {
        int gap = a - b & 7;
        return Math.min(gap, 8 - gap);
    }

    /** Whether a pair found at one of some places could come into a block area. */
    static boolean near(List<int[]> spots, int minX, int minZ, int maxX, int maxZ) {
        return FallSpots.near(spots, SHIFT + LONGEST, minX, minZ, maxX, maxZ);
    }

    /** Whether one of the two courses of a pair found at one of some places could belong to a cell. */
    static boolean within(List<int[]> spots, Cell cell) {
        int reach = SHIFT + WatercoursePlanner.CELL;
        int x = cell.x() * WatercoursePlanner.CELL;
        int z = cell.z() * WatercoursePlanner.CELL;
        return near(spots, x - reach + SHIFT + LONGEST, z - reach + SHIFT + LONGEST,
                x + WatercoursePlanner.CELL + reach - SHIFT - LONGEST, z + WatercoursePlanner.CELL + reach - SHIFT - LONGEST);
    }

    /** The pair of a square among its {@link #promising} hollows, or null when none of them holds one. */
    static Pair find(WatercourseTerrain terrain, List<int[]> spots, Country country) {
        List<Site> sites = new ArrayList<>();
        for (int[] spot : spots) {
            Site best = null;
            for (int dx = -SHIFT; dx <= SHIFT; dx += FINE) {
                for (int dz = -SHIFT; dz <= SHIFT; dz += FINE) {
                    Site site = judge(terrain, spot[0] + dx, spot[1] + dz);
                    if (site != null && (best == null || site.score > best.score)) best = site;
                }
            }
            if (best != null) sites.add(best);
        }
        sites.sort(Comparator.comparingDouble((Site site) -> -site.score).thenComparingInt(Site::x)
                .thenComparingInt(Site::z));
        for (Site site : sites.subList(0, Math.min(SITES, sites.size()))) {
            Pair pair = new Pair(terrain, site, country);
            if (pair.sound) return pair;
        }
        return null;
    }

    /** The best two lips around a middle, or null where the land there doesn't offer two that face each other. */
    private static Site judge(WatercourseTerrain terrain, int x, int z) {
        double low = LandGrid.height(terrain, FINE, x, z);
        for (int k = 0; k < 8; k++) {
            if (terrain.water(x + DX[k] * FINE, z + DZ[k] * FINE)) return null;
            low = Math.min(low, LandGrid.height(terrain, FINE, x + 5 * Math.cos(k * Math.PI / 4), z + 5 * Math.sin(k * Math.PI / 4)));
        }
        int below = (int) Math.floor(low);
        if (below < terrain.seaLevel() || terrain.water(x, z)) return null;
        Lip[] lips = new Lip[RAYS];
        double[] front = new double[RAYS];
        for (int k = 0; k < RAYS; k++) {
            double angle = 2 * Math.PI * k / RAYS;
            front[k] = Math.max(LandGrid.height(terrain, FINE, x + 16 * Math.cos(angle), z + 16 * Math.sin(angle)),
                    LandGrid.height(terrain, FINE, x + 24 * Math.cos(angle), z + 24 * Math.sin(angle))) - below;
            if (front[k] >= LEAST_DROP - 3) lips[k] = lip(terrain, x, z, below, angle);
        }
        Site best = null;
        for (int a = 0; a < RAYS; a++) {
            if (lips[a] == null) continue;
            for (int b = a + 1; b < RAYS; b++) {
                if (lips[b] == null) continue;
                double apart = apart(lips[a].angle, lips[b].angle);
                if (apart < LEAST_ANGLE) continue;
                double out = Double.MAX_VALUE;
                for (int k = 0; k < RAYS; k++) {
                    double angle = 2 * Math.PI * k / RAYS;
                    if (apart(angle, lips[a].angle) < LEAST_WAY || apart(angle, lips[b].angle) < LEAST_WAY) continue;
                    out = Math.min(out, front[k]);
                }
                if (out > 5) continue;
                double score = lips[a].score + lips[b].score + 16 * (apart - LEAST_ANGLE) / (180 - LEAST_ANGLE)
                        - 0.5 * Math.max(0, out);
                if (score >= GOOD && (best == null || score > best.score)) best = new Site(x, z, below, lips[a], lips[b], score);
            }
        }
        return best;
    }

    private static double apart(double a, double b) {
        return Math.toDegrees(Math.abs(Math.IEEEremainder(a - b, 2 * Math.PI)));
    }

    /** The best place for a lip in one direction, or null: where a height ends that goes on behind it. */
    private static Lip lip(WatercourseTerrain terrain, int x, int z, int below, double angle) {
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        Lip best = null;
        double before = 0;
        for (int r = 6; r <= FURTHEST; r++) {
            double high = LandGrid.height(terrain, FINE, x + 0.5 + cos * r, z + 0.5 + sin * r);
            double least = before;
            before = Math.max(before, high);
            int above = (int) Math.floor(high);
            int drop = above - below;
            if (r < NEAREST || drop < LEAST_DROP || least > high + 1) continue;
            if (drop > MOST_DROP) break;
            double back = Math.min(LandGrid.height(terrain, FINE, x + cos * (r + 7), z + sin * (r + 7)),
                    LandGrid.height(terrain, FINE, x + cos * (r + 14), z + sin * (r + 14)));
            if (back < high - 1.5) continue;
            double beside = Double.MAX_VALUE;
            for (int side = -9; side <= 9; side += 18) {
                beside = Math.min(beside, LandGrid.height(terrain, FINE, x + cos * (r + 4) - sin * side, z + sin * (r + 4) + cos * side));
            }
            double steep = LandGrid.height(terrain, FINE, x + cos * (r + 14), z + sin * (r + 14)) - high - 7;
            double score = Math.min(drop, 24) - 0.3 * (r - NEAREST) - 0.5 * Math.max(0, steep)
                    - 0.6 * Math.max(0, high - 2 - beside);
            if (best == null || score > best.score) best = new Lip(angle, r, above, score);
        }
        return best;
    }

    // --- one of the two brooks ---

    /** What sets one of the two courses apart from any other brook: its lip, and its share of the basin. */
    static final class Arm {
        final Pair pair;
        /** Whether the water of the basin leaves it along this course. The other one ends in the basin. */
        final boolean main;
        final double x;
        final double z;
        final int above;
        /** Added to half the width a brook has. */
        final float wider;
        private final long seed;
        private Arm other;
        /** The path points where the water lands, and where the basin ends. */
        private int at;
        private int end;
        /** The step at the lip, once the course is shaped. */
        private Step step;

        private Arm(Pair pair, boolean main, double x, double z, int above, float wider, long seed) {
            this.pair = pair;
            this.main = main;
            this.x = x;
            this.z = z;
            this.above = above;
            this.wider = wider;
            this.seed = seed;
        }

        /** Sets the water at the lip and in the basin; up on its height and further down the brook goes by the land. */
        void level(float[] xs, float[] zs, int[] ground) {
            at = 0;
            double least = Double.MAX_VALUE;
            for (int i = 0; i < xs.length; i++) {
                double away = Math.hypot(xs[i] - x, zs[i] - z);
                if (away >= least) continue;
                least = away;
                at = i;
            }
            end = xs.length;
            if (main) {
                int middle = at;
                least = Double.MAX_VALUE;
                for (int i = at; i < xs.length; i++) {
                    double away = Math.hypot(xs[i] - pair.x, zs[i] - pair.z);
                    if (away >= least) continue;
                    least = away;
                    middle = i;
                }
                end = middle;
                while (end < xs.length && Math.hypot(xs[end] - pair.x, zs[end] - pair.z) < pair.broad - 1) end++;
            }
            for (int i = 0; i < ground.length; i++) {
                ground[i] = i < at ? Math.max(ground[i], above) : i < end ? pair.below : Math.min(ground[i], pair.below);
            }
        }

        /** Gathers the small drops above the lip and below the basin, each for themselves. */
        void gather(int[] level, int[] ground, long drops, long heads) {
            gather(level, ground, 0, Math.min(level.length, at + 1), drops, heads);
            if (main && end < level.length) gather(level, ground, end - 1, level.length, drops + 1, heads + 1);
        }

        private static void gather(int[] level, int[] ground, int from, int to, long drops, long heads) {
            if (to - from < 4) return;
            int[] part = java.util.Arrays.copyOfRange(level, from, to);
            WatercourseDrops.gather(part, false, drops);
            WatercourseHeads.lead(part, java.util.Arrays.copyOfRange(ground, from, to), false, 0, heads);
            System.arraycopy(part, 0, level, from, part.length);
        }

        /** Widens the pool under the fall into this course's share of the basin. */
        void basin(float[] half, int[] depth) {
            float lip = half[Math.min(at, half.length - 1)];
            for (int i = at; i < half.length; i++) {
                int way = i - at;
                double wide = pair.broad * (1 + 0.24 * WatercourseBanks.noise(seed + 1, i / 6.5, 0.5));
                double open = Math.min(lip + 0.55 * way, wide);
                if (i >= end) open = Math.min(open, wide - 0.8 * (i - end));
                if (open > half[i]) half[i] = (float) open;
                int deep = i < end ? way < 3 ? 3 : 4 : 3;
                if (i < end + 6) depth[i] = Math.max(depth[i], deep);
            }
        }

        private void take(WatercourseShape shape) {
            for (Step step : shape.steps) {
                if (step.below() == pair.below && Math.abs(step.index() - at) <= 2 && step.above() > step.below()) this.step = step;
            }
        }

        /**
         * Keeps the water of the basin out of the heights the brooks come over, and off what stands in it.
         *
         * @param inside how far a column lies beyond the water of path point {@code index}, or into it where negative
         */
        double clip(int index, int px, int pz, double inside) {
            if (index < at || index > end + 12 || step == null) return inside;
            inside = Math.max(inside, step(step, px, pz, Math.abs(step.across(px, pz)) - span(step) - 1));
            if (other.step != null) inside = Math.max(inside, step(other.step, px, pz, Double.MAX_VALUE));
            return pair.rock == null ? inside : Math.max(inside, pair.rock.inside(px, pz));
        }

        private static double span(Step step) {
            return step.style() == Style.HORSESHOE ? Math.max(step.radius(), step.lip()) : step.lip();
        }

        private static double step(Step step, int px, int pz, double most) {
            double beside = span(step) + 10 - Math.abs(step.across(px, pz));
            return Math.min(Math.min(-step.past(px, pz), beside), most);
        }

        /** The ground of what stands in the basin, or null where a column is no part of that. */
        Column ground(int index, int px, int pz, double inside, WatercourseTheme theme, long course) {
            if (pair.rock == null || index < at) return null;
            return pair.rock.inside(px, pz) == inside ? pair.rock.column(pair.below, px, pz, inside, theme, course) : null;
        }

        /** Whether two planners made the same of it. */
        static boolean same(Arm a, Arm b) {
            return a == b || a != null && b != null && a.at == b.at && a.end == b.end && a.above == b.above
                    && a.wider == b.wider && java.util.Objects.equals(a.step, b.step) && java.util.Objects.equals(a.pair.rock, b.pair.rock);
        }
    }

    /**
     * Rock or land that stands between the falls.
     *
     * @param dx   the way it is longest, for a spit away from the shore it starts from
     * @param high how far it rises over the water
     * @param bare whether it is bare rock
     */
    private record Rock(double x, double z, double dx, double dz, double along, double across, double high, boolean spit,
                        boolean bare, long seed) {
        /** How far a column lies in from its shore, or out where negative. */
        double inside(int px, int pz) {
            double ox = px + 0.5 - x;
            double oz = pz + 0.5 - z;
            double part = Math.hypot((ox * dx + oz * dz) / along, (oz * dx - ox * dz) / across);
            if (part > 3) return -across;
            return (1 - part - 0.3 * WatercourseBanks.noise(seed, px / 3.4, pz / 3.4)) * across;
        }

        Column column(int level, int px, int pz, double inside, WatercourseTheme theme, long course) {
            double up = high * WatercourseBanks.fade(Math.clamp(inside / (0.75 * across), 0.0, 1.0));
            // A spit comes down from the bank it starts from.
            double back = spit ? Math.clamp(-((px + 0.5 - x) * dx + (pz + 0.5 - z) * dz) / along, -0.6, 1.0) : 0;
            up *= 1 + 0.8 * back;
            up += Math.min(1, inside / 2) * (bare ? 1.3 : 0.7) * WatercourseBanks.noise(seed + 1, px / 2.8, pz / 2.8);
            return Column.bank(level, inside, HorseshoeLakes.ISLAND, level, level + Math.max(0, up), bare && up > 1.5 ? 1 : 0, theme, course);
        }
    }

    // --- the pair ---

    /** Two brooks and their basin, worked out once. */
    static final class Pair {
        final int x;
        final int z;
        /** The water level of the basin, and half its breadth. */
        final int below;
        final double broad;
        final long seed;
        /** The cells of the brooks' grid whose courses these are. The first holds the one that leaves the basin. */
        final Cell cell;
        final Cell cell2;
        final boolean sound;
        private final double angle;
        private final double score;
        private Rock rock;
        private Watercourse course;
        private Watercourse course2;
        WatercourseShape shape;
        WatercourseShape shape2;

        private Pair(WatercourseTerrain terrain, Site site, Country country) {
            x = site.x;
            z = site.z;
            below = site.below;
            score = site.score;
            angle = apart(site.one.angle, site.two.angle);
            seed = WatercoursePlanner.mix(terrain.seed() ^ SALT, x, z);
            var random = new SplittableRandom(seed);
            boolean first = random.nextBoolean();
            Lip one = first ? site.one : site.two;
            Lip two = first ? site.two : site.one;
            broad = Math.clamp(0.3 * Math.min(one.r, two.r) + 3 + 3.5 * random.nextDouble(), 6.5, 11);
            // One of the brooks is clearly the wider.
            double wide = 2.3 * random.nextDouble();
            double wide2 = 2.3 * random.nextDouble();
            if (Math.abs(wide - wide2) < 0.8) wide2 = wide > 1.15 ? wide - 0.9 : wide + 0.9;
            int style = random.nextInt(STYLES.length);
            int style2 = (style + 1 + random.nextInt(STYLES.length - 1)) % STYLES.length;
            Arm arm = arm(true, one, wide, seed + 11);
            Arm arm2 = arm(false, two, wide2, seed + 12);
            arm.other = arm2;
            arm2.other = arm;
            cell = WatercoursePlanner.cellAt(x, z);
            cell2 = beside(cell, two);
            sound = country.clear(x, z) && country.free(cell) && country.free(cell2)
                    && work(terrain, country, random, one, arm, STYLES[style], two, arm2, STYLES[style2]);
        }

        private Arm arm(boolean main, Lip lip, double wide, long seed) {
            return new Arm(this, main, x + 0.5 + Math.cos(lip.angle) * lip.r, z + 0.5 + Math.sin(lip.angle) * lip.r, lip.above,
                    (float) wide, seed);
        }

        /** The cell nearest the height the second brook comes from that isn't the first one's. */
        private Cell beside(Cell cell, Lip lip) {
            double px = x + Math.cos(lip.angle) * (lip.r + 40);
            double pz = z + Math.sin(lip.angle) * (lip.r + 40);
            Cell best = null;
            double least = Double.MAX_VALUE;
            for (int d = 0; d < 8; d += 2) {
                Cell other = new Cell(cell.x() + DX[d], cell.z() + DZ[d]);
                // Other courses look for a pair in the square of their own cell only.
                int cells = SQUARE / WatercoursePlanner.CELL;
                if (Math.floorDiv(other.x(), cells) != Math.floorDiv(cell.x(), cells)
                        || Math.floorDiv(other.z(), cells) != Math.floorDiv(cell.z(), cells)) continue;
                double away = Math.hypot((other.x() + 0.5) * WatercoursePlanner.CELL - px, (other.z() + 0.5) * WatercoursePlanner.CELL - pz);
                if (away >= least) continue;
                least = away;
                best = other;
            }
            return best;
        }

        private boolean work(WatercourseTerrain terrain, Country country, SplittableRandom random, Lip one, Arm arm, Style style,
                             Lip two, Arm arm2, Style style2) {
            Out out = country.onward(x, z, below, key -> {
                int px = (int) (key >> 32);
                int pz = (int) key;
                return inside(px, pz, INSIDE) && Math.hypot(px - x, pz - z) < LONGEST - 8 && !blocked(px, pz, one) && !blocked(px, pz, two);
            });
            if (out == null) return false;
            List<double[]> taken = new ArrayList<>();
            for (Node node : out.nodes) if (Math.hypot(node.x() - x, node.z() - z) > broad + 8) taken.add(new double[]{node.x(), node.z()});
            List<Node> way = way(terrain, country, random, one, arm, cell, taken);
            if (way == null) return false;
            for (Node node : way) taken.add(new double[]{node.x(), node.z()});
            List<Node> way2 = way(terrain, country, random, two, arm2, cell2, taken);
            if (way2 == null) return false;

            List<Node> nodes = new ArrayList<>(way);
            nodes.addAll(out.nodes.getFirst().x() == x && out.nodes.getFirst().z() == z ? out.nodes.subList(1, out.nodes.size()) : out.nodes);
            Node last = nodes.getLast();
            for (int i = 0; i < nodes.size(); i += 2) if (!country.clear(nodes.get(i).x(), nodes.get(i).z())) return false;
            for (int i = 0; i < way2.size(); i += 2) if (!country.clear(way2.get(i).x(), way2.get(i).z())) return false;
            course = course(cell, country, nodes, new Outlet(out.type, last.x(), out.y, last.z(), null));
            course2 = course(cell2, country, way2, new Outlet(OutletType.TRIBUTARY, x, below, z, cell));
            if (course == null || course2 == null) return false;

            shape = WatercourseShape.build(course, terrain, last.level(), null, sketch(style, arm),
                    (px, pz) -> !inside(px, pz, WatercourseShape.BANK) || near(way2, px, pz));
            if (shape == null) return false;
            shape2 = WatercourseShape.build(course2, terrain, below, shape, sketch(style2, arm2), (px, pz) -> {
                if (!inside(px, pz, WatercourseShape.BANK) || near(nodes, px, pz)) return true;
                WatercourseShape.Probe probe = shape.nearest(px, pz);
                return probe != null && probe.inside() < 14;
            });
            if (shape2 == null) return false;
            arm.take(shape);
            arm2.take(shape2);
            if (arm.step == null || arm2.step == null) return false;
            rock = rock(random, arm, arm2, out);
            return true;
        }

        private static WatercourseShape.Sketch sketch(Style style, Arm arm) {
            return new WatercourseShape.Sketch(null, style, null, null, arm);
        }

        private static boolean near(List<Node> nodes, int px, int pz) {
            for (Node node : nodes) if (Math.hypot(node.x() - px, node.z() - pz) < 18) return true;
            return false;
        }

        private static Watercourse course(Cell cell, Country country, List<Node> nodes, Outlet outlet) {
            Node head = nodes.getFirst();
            Source source = country.source(head.x(), head.z());
            return source == null ? null : new Watercourse(cell, new Source(source.type(), head.x(), head.level(), head.z()),
                    List.copyOf(nodes), WatercoursePlanner.segments(nodes), outlet);
        }

        /** Whether a place lies far enough inside the square of this pair. */
        private boolean inside(int px, int pz, int margin) {
            int left = px - Math.floorDiv(x, SQUARE) * SQUARE;
            int top = pz - Math.floorDiv(z, SQUARE) * SQUARE;
            return left >= margin && left <= SQUARE - margin && top >= margin && top <= SQUARE - margin;
        }

        /** Whether the water may not leave the basin over a place, as one of the falls comes down there. */
        private boolean blocked(int px, int pz, Lip lip) {
            double along = (px - x) * Math.cos(lip.angle) + (pz - z) * Math.sin(lip.angle);
            double across = Math.abs((pz - z) * Math.cos(lip.angle) - (px - x) * Math.sin(lip.angle));
            return along > 3 && across < Math.min(15, 6 + along) + (along > lip.r ? 16 : 0);
        }

        /** A step of the search for the way up from a lip. */
        private record Climb(int x, int z, int ground, int high, double cost, double length, Climb from, int order) {}

        /**
         * The way of a brook from its source to the middle of the basin, or null. It is looked for from the lip up, over
         * ground that never lies lower than the lip, and ends where the land has room for the water it starts from.
         */
        private List<Node> way(WatercourseTerrain terrain, Country country, SplittableRandom random, Lip lip, Arm arm, Cell cell,
                               List<double[]> taken) {
            long own = random.nextLong();
            double wanted = SHORT + (LONG - SHORT) * random.nextDouble();
            // The lip is a line along one axis, so the brook turns towards the other before it falls.
            double dx = Math.cos(lip.angle);
            double dz = Math.sin(lip.angle);
            if (Math.abs(dx) >= Math.abs(dz)) dx += 0.8 * Math.signum(dx);
            else dz += 0.8 * Math.signum(dz);
            double span = Math.hypot(dx, dz);
            dx /= span;
            dz /= span;
            int qx = (int) Math.floor(arm.x + dx * 12);
            int qz = (int) Math.floor(arm.z + dz * 12);
            int ground = terrain.floor(qx, qz);
            if (ground < lip.above - 1) return null;
            var open = new PriorityQueue<Climb>(Comparator.comparingDouble(Climb::cost).thenComparingInt(Climb::order));
            var settled = new LongOpenHashSet();
            List<Climb> heads = new ArrayList<>();
            int order = 0;
            open.add(new Climb(qx, qz, ground, Math.max(ground, lip.above), 0, 12, null, order++));
            while (!open.isEmpty() && settled.size() < 700) {
                Climb now = open.poll();
                if (!settled.add(WatercourseTerrain.key(now.x, now.z))) continue;
                if (now.length >= SHORT - 6) heads.add(now);
                for (int d = 0; d < 8; d++) {
                    int px = now.x + DX[d] * FINE;
                    int pz = now.z + DZ[d] * FINE;
                    double step = FINE * Math.hypot(DX[d], DZ[d]);
                    if (now.length + step > wanted + 24 || settled.contains(WatercourseTerrain.key(px, pz))
                            || (px - arm.x) * dx + (pz - arm.z) * dz < 9 || !inside(px, pz, INSIDE + 14)
                            || Math.hypot(px - x, pz - z) > LONGEST - 60) continue;
                    if (taken.stream().anyMatch(other -> Math.hypot(other[0] - px, other[1] - pz) < APART)) continue;
                    if (terrain.nearVillage(px, pz) || terrain.water(px, pz)) continue;
                    int high = terrain.floor(px, pz);
                    int dip = Math.max(0, now.high - high);
                    if (high < lip.above || dip > 4) continue;
                    double bends = 0.9 * (1 + WatercourseBanks.noise(own, px / 26.0, pz / 26.0));
                    double cost = step * (1 + bends) + 1.5 * dip * dip + 1.5 * Math.max(0, high - now.ground - 5);
                    open.add(new Climb(px, pz, high, Math.max(now.high, high), now.cost + cost, now.length + step, now, order++));
                }
            }
            heads.sort(Comparator.comparingDouble((Climb head) -> level(terrain, head, wanted)).thenComparingInt(Climb::order));
            float half = WatercourseShape.sourceHalf(terrain.seed(), cell) + arm.wider;
            List<Node> best = null;
            double most = 0;
            for (Climb head : heads.subList(0, Math.min(HEADS, heads.size()))) {
                Source source = country.source(head.x, head.z);
                if (source == null || source.type() == Watercourse.SourceType.OVERFLOW) continue;
                List<Node> nodes = nodes(terrain, head, lip, arm, dx, dz, own);
                double quality = SourceWater.scout(terrain, start(nodes, half, source, cell),
                        (px, pz) -> !inside(px, pz, WatercourseShape.BANK)) - 0.05 * Math.abs(head.length - wanted);
                if (quality <= most) continue;
                most = quality;
                best = nodes;
            }
            return best;
        }

        /** Places looked at for the water a brook starts from. */
        private static final int HEADS = 10;

        /** What speaks against a place as the start of a brook: another length than wanted, and uneven ground. */
        private static double level(WatercourseTerrain terrain, Climb head, double wanted) {
            int high = head.ground;
            int low = head.ground;
            for (int d = 0; d < 8; d++) {
                int floor = terrain.floor(head.x + DX[d] * FINE, head.z + DZ[d] * FINE);
                high = Math.max(high, floor);
                low = Math.min(low, floor);
            }
            return 0.12 * Math.abs(head.length - wanted) + 0.6 * (high - low) + 0.8 * (head.high - head.ground);
        }

        private static SourceWater.Start start(List<Node> nodes, float half, Source source, Cell cell) {
            int count = nodes.size();
            float[] xs = new float[count];
            float[] zs = new float[count];
            int[] level = new int[count];
            float[] halves = new float[count];
            for (int i = 0; i < count; i++) {
                xs[i] = nodes.get(i).x() + 0.5F;
                zs[i] = nodes.get(i).z() + 0.5F;
                level[i] = nodes.get(i).level();
                halves[i] = half;
            }
            return new SourceWater.Start(xs, zs, level, halves, half, null, false, source.type(),
                    WatercourseTerrain.key(cell.x(), cell.z()) ^ cell.salt());
        }

        private List<Node> nodes(WatercourseTerrain terrain, Climb head, Lip lip, Arm arm, double dx, double dz, long own) {
            List<Node> nodes = new ArrayList<>();
            int level = head.ground;
            for (Climb at = head; at != null; at = at.from) {
                level = Math.max(lip.above, Math.min(level, at.ground));
                nodes.add(new Node(at.x, at.z, at.ground, level));
            }
            WatercourseBends.Bent bent = WatercourseBends.bend(nodes, terrain, own, false, null);
            if (bent != null) nodes = new ArrayList<>(bent.nodes());
            for (int t = 5; t >= -5; t -= 5) {
                int px = (int) Math.floor(arm.x + dx * t);
                int pz = (int) Math.floor(arm.z + dz * t);
                nodes.add(new Node(px, pz, terrain.floor(px, pz), t >= 0 ? lip.above : below));
            }
            nodes.add(new Node(x, z, terrain.floor(x, z), below));
            return nodes;
        }

        /** What stands between the falls: nothing, a rock or an island, or a spit from the bank across from the way out. */
        private Rock rock(SplittableRandom random, Arm arm, Arm arm2, Out out) {
            double pick = random.nextDouble();
            double size = random.nextDouble();
            double turn = 0.8 * (random.nextDouble() - 0.5);
            double high = random.nextDouble();
            boolean bare = random.nextDouble() < 0.55;
            long own = random.nextLong();
            if (pick < 0.2) return null;
            Node way = out.nodes.get(Math.min(out.nodes.size() - 1, 2));
            // Away from the outflow, as far as the two falls leave room.
            double dx = x - way.x();
            double dz = z - way.z();
            double span = Math.max(1, Math.hypot(dx, dz));
            double cos = Math.cos(turn);
            double sin = Math.sin(turn);
            double ax = (dx * cos - dz * sin) / span;
            double az = (dx * sin + dz * cos) / span;
            boolean spit = pick > 0.6;
            double across = spit ? 2.2 + 1.6 * size : 2.4 + 1.8 * size;
            double along = spit ? 0.75 * broad : across * (1.1 + 0.6 * high);
            double back = spit ? 0.85 * broad : 0.25 * broad;
            double rx = x + 0.5 + ax * back;
            double rz = z + 0.5 + az * back;
            // Open water stays in front of both falls.
            for (Arm one : new Arm[]{arm, arm2}) if (Math.hypot(one.x - rx, one.z - rz) < across + 6.5) return null;
            return new Rock(rx, rz, spit ? -ax : -az, spit ? -az : ax, along, across, (bare ? 2.5 : 1.6) + 2.4 * high, spit, bare, own);
        }

        // --- what the planner and other courses ask ---

        boolean holds(Cell cell) {
            return cell.equals(this.cell) || cell.equals(cell2);
        }

        Watercourse course(Cell cell) {
            return cell.equals(this.cell) ? course : course2;
        }

        WatercourseShape shape(Cell cell) {
            return cell.equals(this.cell) ? shape : shape2;
        }

        /** Whether a brook that comes to a place is too close to the basin, or to one of the two brooks above it. */
        boolean meets(int px, int pz) {
            for (Watercourse one : new Watercourse[]{course, course2}) {
                if (Math.hypot(one.source().x() - px, one.source().z() - pz) < SOURCE_CLEAR) return true;
                for (Node node : one.nodes()) {
                    if (Math.hypot(node.x() - px, node.z() - pz) < CLEAR) return true;
                    if (node.x() == x && node.z() == z) break;
                }
            }
            return false;
        }

        /** Whether water of the pair lies within some blocks of a place. */
        boolean beside(int px, int pz, double reach) {
            WatercourseShape.Probe probe = shape.nearest(px, pz);
            WatercourseShape.Probe probe2 = shape2.nearest(px, pz);
            return probe != null && probe.inside() < reach || probe2 != null && probe2.inside() < reach;
        }

        /** Whether any of its water or banks may lie in a rectangle, for what ranks below these falls. */
        boolean covers(int minX, int minZ, int maxX, int maxZ) {
            return shape.intersects(minX, minZ, maxX, maxZ) || shape2.intersects(minX, minZ, maxX, maxZ);
        }

        String describe() {
            Arm arm = shape.twin;
            Arm arm2 = shape2.twin;
            return String.format(java.util.Locale.ROOT, "Twin falls at %d %d %d, %.0f degrees apart: %s and %s, basin %.0f wide%s, score %.1f",
                    x, below, z, angle, describe(shape, arm), describe(shape2, arm2), 2 * broad,
                    rock == null ? "" : rock.spit ? " with a spit" : rock.bare ? " with a rock" : " with an island", score);
        }

        private String describe(WatercourseShape shape, Arm arm) {
            Step step = arm.step;
            return String.format(java.util.Locale.ROOT, "%s %s %d down and %.0f wide after %d blocks (%s)",
                    WatercourseShape.dominant(java.util.Arrays.copyOfRange(shape.theme, 0, arm.at + 1)).name().toLowerCase(java.util.Locale.ROOT),
                    step.style().name().toLowerCase(java.util.Locale.ROOT), shape.level[Math.max(0, arm.at - 14)] - below, 2 * Arm.span(step), arm.at,
                    shape.source == null ? "none" : shape.source.form.name().toLowerCase(java.util.Locale.ROOT));
        }

        /** Where to stand to see both falls at once, over the way out, as arguments for a teleport command. */
        String view() {
            Arm arm = shape.twin;
            Arm arm2 = shape2.twin;
            double dx = arm2.x - arm.x;
            double dz = arm2.z - arm.z;
            double span = Math.hypot(dx, dz);
            double mx = (arm.x + arm2.x) / 2;
            double mz = (arm.z + arm2.z) / 2;
            Node way = course.nodes().getLast();
            for (Node node : course.nodes()) {
                if (Math.hypot(node.x() - x, node.z() - z) > broad + 14 && node.level() <= below) {
                    way = node;
                    break;
                }
            }
            double side = Math.signum((way.x() - mx) * -dz + (way.z() - mz) * dx);
            if (side == 0) side = 1;
            double back = 0.62 * span + 14;
            double px = mx - dz / span * side * back;
            double pz = mz + dx / span * side * back;
            double py = Math.max(arm.above, arm2.above) + 9;
            double aim = below + 3 - py - 1.6;
            return String.format(java.util.Locale.ROOT, "%.0f %.0f %.0f %.0f %.0f", px, py, pz, Math.toDegrees(Math.atan2(px - mx, mz - pz)),
                    -Math.toDegrees(Math.atan2(aim, back)));
        }
    }
}
