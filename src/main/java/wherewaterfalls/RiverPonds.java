package wherewaterfalls;

import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biomes;
import wherewaterfalls.StillWater.Canvas;
import wherewaterfalls.StillWater.Form;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.SplittableRandom;

/**
 * Still water along rivers and brooks: lakes they run through, ponds near their banks, old arms in their bends and reed
 * marshes; their mouths come from {@link RiverMouths}. The courses themselves keep their way, levels and falls.
 *
 * <p>All of it is planned once every course is, from the seed, the course and the land it lies in. How many a course has
 * is drawn for the course as a whole, so some have several and many have none. Where one could lie is then tried in a few
 * places, and it is left out where the land doesn't lie level enough. A piece of land belongs to the course nearest to it,
 * so the still water of one never meets that of another, whichever is planned first.
 */
final class RiverPonds {
    private static final long SALT = 0x5269766572506F6EL;
    /** How far from the middle of a course its still water and the shores of that may reach. */
    static final int REACH = 72;
    /** How far from a course's edge that water may lie: beside a river and beside a brook. */
    private static final double RIVER_FAR = 38;
    private static final double BROOK_FAR = 25;
    /** How much nearer to its own course than to any other it lies. */
    private static final double APART = 24;
    /** How many blocks of a course one is wished for on average, and in how many places it is tried. */
    private static final double RIVER_SPACING = 105;
    private static final double BROOK_SPACING = 105;
    private static final int TRIES = 7;
    /** What share of the courses has none, and how many times as many as on average the wettest have. */
    private static final double DRY = 0.24;
    private static final double WETTEST = 2.6;
    /** About how long a stretch is that is planned by itself, and how much nearer to it than to the rest its water lies. */
    private static final double STRETCH = 300;
    private static final double BETWEEN = 11;
    /** Path points at either end that have none. */
    private static final int ENDS = 18;
    private static final int SINK_END = 44;
    /** How many path points from a step a lake keeps. */
    private static final int STEP_CLEAR = 7;
    private static final int GRID = 4;
    private static final int SQUARE = 128;
    private static final int CLEARANCE = UndergroundPlanner.Surface.CLEARANCE + 2;

    private RiverPonds() {}

    /**
     * A stretch of a course whose still water is planned by itself, so that only the courses near it have to be known. None
     * of it reaches over to the next stretch.
     */
    private static final class Stretch {
        final int from;
        final int to;
        private float minX = Float.MAX_VALUE;
        private float maxX = -Float.MAX_VALUE;
        private float minZ = Float.MAX_VALUE;
        private float maxZ = -Float.MAX_VALUE;
        private volatile List<StillWater> bodies;

        Stretch(WatercourseShape shape, int from, int to) {
            this.from = from;
            this.to = to;
            for (int i = from; i <= to; i++) {
                minX = Math.min(minX, shape.xs[i]);
                maxX = Math.max(maxX, shape.xs[i]);
                minZ = Math.min(minZ, shape.zs[i]);
                maxZ = Math.max(maxZ, shape.zs[i]);
            }
        }

        boolean near(int x0, int z0, int x1, int z1) {
            return minX - REACH <= x1 && x0 <= maxX + REACH && minZ - REACH <= z1 && z0 <= maxZ + REACH;
        }
    }

    /** The still water of one course, stretch by stretch, once it has been asked for. */
    static final class Kept {
        private volatile List<Stretch> stretches = List.of();

        /** What has been planned so far, which is nothing for a course built on request. */
        List<StillWater> known() {
            List<Stretch> stretches = this.stretches;
            if (stretches.isEmpty()) return List.of();
            List<StillWater> found = new ArrayList<>();
            for (Stretch stretch : stretches) if (stretch.bodies != null) found.addAll(stretch.bodies);
            return found;
        }

        private synchronized List<Stretch> all(WatercourseShape shape) {
            if (stretches.isEmpty()) {
                int count = Math.max(1, (int) Math.round(shape.count / STRETCH));
                List<Stretch> found = new ArrayList<>();
                for (int k = 0; k < count; k++) {
                    found.add(new Stretch(shape, k * shape.count / count, (k + 1) * shape.count / count - 1));
                }
                stretches = List.copyOf(found);
            }
            return stretches;
        }
    }

    /** All the still water of a course, for the debug commands. */
    static List<StillWater> of(WatercoursePlanner planner, WatercourseShape shape) {
        if (!holds(shape)) return List.of();
        List<StillWater> found = new ArrayList<>();
        for (Stretch stretch : shape.ponds.all(shape)) found.addAll(of(planner, shape, stretch));
        return found;
    }

    /** That of one stretch. Asks for the courses around it, so nothing that those wait for may ask for this. */
    private static List<StillWater> of(WatercoursePlanner planner, WatercourseShape shape, Stretch stretch) {
        if (stretch.bodies != null) return stretch.bodies;
        synchronized (stretch) {
            if (stretch.bodies == null) {
                long start = System.nanoTime();
                Planner plans = new Planner(planner, shape, stretch.from, stretch.to);
                stretch.bodies = plans.plan().stream().filter(body -> planner.stands(shape, body)).toList();
                WatercoursePlanner.Stats.PONDS.add(System.nanoTime() - start - plans.waited);
            }
            return stretch.bodies;
        }
    }

    /** Whether a course can have any: those of the big falls and between cliffs shape the land around them themselves. */
    private static boolean holds(WatercourseShape shape) {
        return !shape.reworked() && !shape.alone && shape.sea == null && shape.great == null && shape.cliff == null && shape.twin == null && shape.tiered == null
                && shape.spiral == null && shape.colossal == null && shape.circle == null && shape.keyhole == null;
    }

    /** Adds the courses whose still water reaches into an area to those found there, and plans that of all of them. */
    static void add(WatercoursePlanner planner, List<WatercourseShape> found, int minX, int minZ, int maxX, int maxZ) {
        for (WatercourseShape shape : planner.coursesTouching(minX - REACH, minZ - REACH, maxX + REACH, maxZ + REACH)) {
            if (!holds(shape)) continue;
            boolean near = false;
            for (Stretch stretch : shape.ponds.all(shape)) {
                if (!stretch.near(minX, minZ, maxX, maxZ)) continue;
                for (StillWater body : of(planner, shape, stretch)) near |= body.touches(minX, minZ, maxX, maxZ);
            }
            if (near && !found.contains(shape)) found.add(shape);
        }
    }

    /** Whether still water beside any of these courses lies or has its shore within a distance of a place. */
    static boolean near(List<WatercourseShape> shapes, int x, int z, int reach) {
        for (WatercourseShape shape : shapes) {
            for (StillWater body : shape.ponds.known()) if (body.touches(x - reach, z - reach, x + reach, z + reach)) return true;
        }
        return false;
    }

    /** Whether a column is still water of a course or its shore, for the debug commands. */
    static boolean holds(WatercourseShape shape, int x, int z) {
        for (StillWater body : shape.ponds.known()) {
            if (body.touches(x, z, x, z) && (body.mark(x, z) != StillWater.SHORE || body.away(x, z) <= 4)) return true;
        }
        return false;
    }

    /** The lowest block to look at under still water in a column, for the debug commands. */
    static int bottom(List<WatercourseShape> shapes, int x, int z) {
        int bottom = Integer.MAX_VALUE;
        for (WatercourseShape shape : shapes) {
            for (StillWater body : shape.ponds.known()) if (body.touches(x, z, x, z)) bottom = Math.min(bottom, body.level(x, z) - 16);
        }
        return bottom;
    }

    /** Lays the still water of courses over what those make of a column. */
    static Column apply(List<WatercourseShape> shapes, WatercourseTerrain terrain, int x, int z, Column column) {
        for (WatercourseShape shape : shapes) {
            for (StillWater body : shape.ponds.known()) {
                column = body.column(x, z, column, shape.course.cell().key(), terrain.seed());
            }
        }
        return column;
    }

    static boolean same(List<StillWater> a, List<StillWater> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!StillWater.same(a.get(i), b.get(i))) return false;
        return true;
    }

    /** Where a column lies to a course: how far from the edge of its water, and by which of its path points. */
    record Spot(double off, int index) {}

    /** Works out the still water of one course. */
    static final class Planner {
        final WatercourseShape shape;
        final WatercourseTerrain terrain;
        final WatercoursePlanner planner;
        final long seed;
        private final SplittableRandom random;
        private final List<StillWater> bodies = new ArrayList<>();
        /** The first and last path point at the level of each. */
        private final int[] first;
        private final int[] last;
        private final HotSprings spring;
        /** The path points of the stretch. */
        final int start;
        final int end;
        private final Map<Long, List<WatercourseShape>> others = new HashMap<>();
        /** Time that went into the courses and caverns around, which are needed anyway. */
        private long waited;

        Planner(WatercoursePlanner planner, WatercourseShape shape, int start, int end) {
            this.start = start;
            this.end = end;
            this.planner = planner;
            this.shape = shape;
            terrain = planner.terrain();
            var cell = shape.course.cell();
            seed = WatercoursePlanner.mix(terrain.seed() ^ SALT ^ cell.salt(), cell.x(), cell.z());
            random = new SplittableRandom(WatercoursePlanner.mix(seed, start, 0));
            spring = HotSprings.of(shape, terrain);
            first = new int[shape.count];
            last = new int[shape.count];
            for (int i = 1; i < shape.count; i++) first[i] = shape.level[i] == shape.level[i - 1] ? first[i - 1] : i;
            last[shape.count - 1] = shape.count - 1;
            for (int i = shape.count - 2; i >= 0; i--) last[i] = shape.level[i] == shape.level[i + 1] ? last[i + 1] : i;
        }

        List<StillWater> plan() {
            var mouths = random.split();
            StillWater mouth = RiverMouths.plan(this, mouths);
            if (mouth != null) bodies.add(mouth);
            int from = Math.max(start, ENDS);
            int to = Math.min(end, shape.count - (shape.sink != null ? SINK_END : ENDS));
            if (to - from < 24) return bodies;
            // Some courses are wet along much of their way and others nowhere, and so are the parts of a long one.
            double share = 0.65 * new SplittableRandom(seed).nextDouble() + 0.35 * random.nextDouble();
            double wet = WETTEST * Math.pow(Math.max(0, share - DRY) / (1 - DRY), 1.6);
            double wished = wet * terrain.settings().common(Setting.STILL_WATER, Setting.STILL_WATER_COMMON) * (to - from) / (shape.river ? RIVER_SPACING : BROOK_SPACING);
            int count = (int) Math.floor(wished + random.nextDouble());
            for (int i = 0; i < count; i++) {
                var own = random.split();
                // Kept through all tries, or the forms that find room anywhere would take the place of the others.
                double roll = own.nextDouble();
                for (int t = 0; t < TRIES; t++) {
                    var once = own.split();
                    StillWater body = body(from + once.nextInt(to - from), roll, once);
                    if (body == null) continue;
                    bodies.add(body);
                    break;
                }
            }
            return bodies;
        }

        private StillWater body(int at, double roll, SplittableRandom random) {
            int x = (int) Math.floor(shape.xs[at]);
            int z = (int) Math.floor(shape.zs[at]);
            WatercourseTheme theme = shape.theme[at];
            Form form = form(theme, roll);
            if (form == null || !wanted(form, roll) || terrain.nearVillage(x, z) || shape.slot[at] || lake(at)) return null;
            var biome = terrain.biome(x, shape.level[at], z);
            if (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_BEACH) || biome.is(BiomeTags.IS_BADLANDS)
                    || biome.is(Biomes.DESERT) && theme != WatercourseTheme.OASIS || WaterfallBiomes.floating(biome)) return null;
            StillWater body = switch (form) {
                case LAKE -> lake(at, random);
                case POND -> ponds(at, random);
                case OXBOW -> oxbow(at, random);
                case MARSH -> marsh(at, random);
                case MOUTH -> null;
            };
            return body != null && fits(body) ? body : null;
        }

        /** Drawn from the roll, which all tries for one water share, so none of them finds another place for it. */
        private boolean wanted(Form form, double roll) {
            int drawn = (int) (roll * 0x40000000);
            return switch (form) {
                case LAKE -> planner.wanted(Setting.LAKES, Setting.LAKES_COMMON, start, drawn);
                case POND -> planner.wanted(Setting.PONDS, Setting.PONDS_COMMON, start, drawn);
                case OXBOW -> planner.wanted(Setting.OLD_ARMS, Setting.OLD_ARMS_COMMON, start, drawn);
                case MARSH -> planner.wanted(Setting.MARSHES, Setting.MARSHES_COMMON, start, drawn);
                case MOUTH -> true;
            };
        }

        /** What suits the land, or null for nothing. */
        private static Form form(WatercourseTheme theme, double roll) {
            // How much of a lake, ponds, an old arm and a marsh a theme has; what is left over is nothing.
            double[] shares = switch (theme) {
                case TEMPERATE -> new double[]{0.3, 0.34, 0.2, 0.16};
                case CLOUD_FOREST -> new double[]{0.27, 0.33, 0.2, 0.2};
                case SAVANNA -> new double[]{0.16, 0.44, 0.2, 0.08};
                case ALPINE -> new double[]{0.42, 0.46, 0, 0};
                case GLACIER -> new double[]{0.38, 0.4, 0, 0};
                case OASIS -> new double[]{0, 0.22, 0, 0};
                case COASTAL -> new double[]{0.1, 0.25, 0.15, 0.15};
                case SANDSTONE, BASALT, CAVERN, TRAVERTINE, HOT_SPRING, CHERRY -> new double[]{0, 0, 0, 0};
            };
            for (int i = 0; i < shares.length; i++) {
                if (roll < shares[i]) return Form.values()[i];
                roll -= shares[i];
            }
            return null;
        }

        // --- the land ---

        /** The height of the land, from the columns read every eight blocks. */
        double ground(double x, double z) {
            int cx = Math.floorDiv((int) Math.floor(x), 8) * 8;
            int cz = Math.floorDiv((int) Math.floor(z), 8) * 8;
            double tx = (x - cx) / 8;
            double tz = (z - cz) / 8;
            double north = terrain.floor(cx, cz) + (terrain.floor(cx + 8, cz) - terrain.floor(cx, cz)) * tx;
            double south = terrain.floor(cx, cz + 8) + (terrain.floor(cx + 8, cz + 8) - terrain.floor(cx, cz + 8)) * tx;
            return north + (south - north) * tz;
        }

        /** Whether the land has water of its own near a place. */
        boolean wet(double x, double z) {
            int cx = Math.floorDiv((int) Math.floor(x), 8) * 8;
            int cz = Math.floorDiv((int) Math.floor(z), 8) * 8;
            return terrain.water(cx, cz) || terrain.water(cx + 8, cz) || terrain.water(cx, cz + 8) || terrain.water(cx + 8, cz + 8);
        }

        /** The same once the course has shaped its banks. */
        double shaped(double x, double z, Spot spot) {
            double ground = ground(x, z);
            int water = shape.level[spot.index()];
            double off = Math.max(0, spot.off());
            if (off > WatercourseShape.BANK) return ground;
            return Math.clamp(ground, water - WatercourseBanks.dyke(off), water + WatercourseBanks.rise(off, WatercourseShape.BANK, 0));
        }

        Spot spot(WatercourseShape shape, double x, double z) {
            double best = Double.MAX_VALUE;
            int index = 0;
            for (int i = 0; i < shape.count; i += 3) {
                double dx = shape.xs[i] - x;
                double dz = shape.zs[i] - z;
                double d = dx * dx + dz * dz;
                if (d >= best) continue;
                best = d;
                index = i;
            }
            for (int i = Math.max(0, index - 2); i <= Math.min(shape.count - 1, index + 2); i++) {
                double d = Math.pow(shape.xs[i] - x, 2) + Math.pow(shape.zs[i] - z, 2);
                if (d >= best) continue;
                best = d;
                index = i;
            }
            double off = Math.sqrt(best) - shape.half[index];
            WatercourseShape.Probe probe = off > 40 ? null : shape.nearest((int) Math.floor(x), (int) Math.floor(z));
            if (probe != null) return new Spot(probe.source() ? Math.min(off, probe.inside()) : probe.inside(), probe.source() ? 0 : probe.index());
            return new Spot(off, index);
        }

        /** The other courses near a place, by squares of land. */
        private List<WatercourseShape> others(int x, int z) {
            int sx = Math.floorDiv(x, SQUARE);
            int sz = Math.floorDiv(z, SQUARE);
            return others.computeIfAbsent(WatercourseTerrain.key(sx, sz), key -> {
                int reach = (int) (RIVER_FAR + APART) + 8;
                int x0 = sx * SQUARE - reach;
                int z0 = sz * SQUARE - reach;
                int x1 = (sx + 1) * SQUARE + reach;
                int z1 = (sz + 1) * SQUARE + reach;
                long start = System.nanoTime();
                List<WatercourseShape> found = planner.coursesTouching(x0, z0, x1, z1);
                found.addAll(planner.keyholesTouching(x0, z0, x1, z1));
                found.remove(shape);
                waited += System.nanoTime() - start;
                return found;
            });
        }

        /** Whether a place lies clearly nearer to this stretch than to the ones before and after it. */
        private boolean within(double x, double z, Spot spot) {
            if (spot.index() < start || spot.index() > end) return false;
            double least = Math.max(0, spot.off()) + BETWEEN;
            for (int i = Math.max(0, start - 120); i < Math.min(shape.count, end + 121); i += 2) {
                if (i >= start && i <= end) continue;
                if (Math.hypot(shape.xs[i] - x, shape.zs[i] - z) - shape.half[i] < least) return false;
            }
            return true;
        }

        /** Whether a lake that long rivers run through covers a point of the course, or its shore does. */
        private boolean lake(int at) {
            for (LongRivers.Lake lake : shape.lakes) if (at > lake.from() - 12 && at < lake.to() + 12) return true;
            return false;
        }

        /** Whether still water may lie at a place, which has room for its shore then. */
        boolean free(double x, double z, Spot spot) {
            if (spot.off() > (shape.river ? RIVER_FAR : BROOK_FAR)) return false;
            if (shape.source != null && shape.source.around((int) x, (int) z) < 16) return false;
            if (terrain.nearVillage((int) x, (int) z)) return false;
            for (Step step : shape.steps) {
                if (Math.abs(step.index() - spot.index()) > 90 || step.drop() < 2) continue;
                double away = Math.hypot(shape.xs[step.index()] - x, shape.zs[step.index()] - z);
                if (away < 9 + 1.3 * step.drop() + step.lip()) return false;
            }
            int bx = (int) Math.floor(x);
            int bz = (int) Math.floor(z);
            for (LongRivers.Lake lake : shape.lakes) if (lake.inside(bx, bz) < 14) return false;
            if (shape.swallow != null && Math.hypot(shape.swallow.x() - x, shape.swallow.z() - z) < shape.swallow.reach() + 20) return false;
            if (shape.slide != null && shape.slide.covers(bx - 12, bz - 12, bx + 12, bz + 12)) return false;
            if (PunchbowlFalls.covers(shape, bx - 12, bz - 12, bx + 12, bz + 12)) return false;
            if (spring != null) {
                for (int k = 0; k < 5; k++) {
                    if (HotSprings.column(List.of(shape), terrain, bx + (k == 1 ? 8 : k == 2 ? -8 : 0), bz + (k == 3 ? 8 : k == 4 ? -8 : 0)) != null) return false;
                }
            }
            for (WatercourseShape other : others(bx, bz)) {
                if (x < other.minX - APART || x > other.maxX + APART || z < other.minZ - APART || z > other.maxZ + APART) continue;
                if (other.nearest(bx, bz) != null || spot(other, x, z).off() < Math.max(0, spot.off()) + APART) return false;
            }
            if (!within(x, z, spot)) return false;
            for (StillWater body : bodies) {
                if (body.away(bx, bz) < 9 || StillWater.wet(body.mark(bx, bz))) return false;
            }
            return true;
        }

        // --- spreading over level land ---

        /** How water spreads from a course over the land, by how much of an effort it is for it to come to a place. */
        private final class Spread {
            final int i0;
            final int j0;
            final int wide;
            final int long_;
            final double[] cost;
            final Spot[] spots;
            double reached;
            int count;

            /**
             * @param from   the first and {@code to} the last path point it may lie by, all at one level
             * @param wanted how much land it takes, in blocks
             * @param up     how much higher than the water land may be before it gets hard to spread to
             */
            Spread(int at, int from, int to, double wanted, double up, double hard, long salt) {
                int water = shape.level[at];
                double far = (shape.river ? RIVER_FAR : BROOK_FAR) + 12;
                float lowX = Float.MAX_VALUE, highX = -Float.MAX_VALUE, lowZ = Float.MAX_VALUE, highZ = -Float.MAX_VALUE;
                for (int i = from; i <= to; i++) {
                    if (Math.abs(i - at) > 60) continue;
                    lowX = Math.min(lowX, shape.xs[i]);
                    highX = Math.max(highX, shape.xs[i]);
                    lowZ = Math.min(lowZ, shape.zs[i]);
                    highZ = Math.max(highZ, shape.zs[i]);
                }
                i0 = Math.floorDiv((int) (lowX - far), GRID);
                j0 = Math.floorDiv((int) (lowZ - far), GRID);
                wide = Math.floorDiv((int) (highX + far), GRID) - i0 + 2;
                long_ = Math.floorDiv((int) (highZ + far), GRID) - j0 + 2;
                cost = new double[wide * long_];
                spots = new Spot[cost.length];
                Arrays.fill(cost, Double.MAX_VALUE);
                boolean[] done = new boolean[cost.length];
                var next = new PriorityQueue<double[]>(Comparator.<double[]>comparingDouble(e -> e[0]).thenComparingDouble(e -> e[1]));
                for (int i = Math.max(from, at - 4); i <= Math.min(to, at + 4); i++) {
                    int c = (Math.round(shape.xs[i] / GRID) - i0) * long_ + Math.round(shape.zs[i] / GRID) - j0;
                    if (cost[c] == 0) continue;
                    cost[c] = 0;
                    next.add(new double[]{0, c});
                }
                while (!next.isEmpty() && count * GRID * GRID < wanted) {
                    double[] entry = next.poll();
                    int c = (int) entry[1];
                    if (done[c]) continue;
                    int i = c / long_;
                    int j = c % long_;
                    double x = (i0 + i) * GRID;
                    double z = (j0 + j) * GRID;
                    Spot spot = spots[c] = spot(shape, x, z);
                    done[c] = true;
                    boolean own = spot.off() <= 1;
                    if (i < 1 || j < 1 || i >= wide - 1 || j >= long_ - 1 || spot.index() < from || spot.index() > to
                            || !own && (wet(x, z) || !free(x, z, spot))) {
                        // Closed ground, with some more before it.
                        cost[c] = Double.MAX_VALUE;
                        continue;
                    }
                    reached = entry[0];
                    if (!own) count++;
                    for (int di = -1; di <= 1; di++) {
                        for (int dj = -1; dj <= 1; dj++) {
                            int n = (i + di) * long_ + j + dj;
                            if (n == c || done[n]) continue;
                            double nx = x + di * GRID;
                            double nz = z + dj * GRID;
                            double high = ground(nx, nz) - water;
                            double climb = high > up ? hard * Math.pow(high - up, 1.4) : high < -1.5 ? 0.45 * Math.pow(-1.5 - high, 1.3) : 0;
                            // Hollows and spurs, too slight to show in the heights that were read.
                            double way = 0.45 + 1.7 * Math.pow(0.5 + 0.5 * WatercourseBanks.noise(salt, nx / 21, nz / 21), 1.6)
                                    + 0.5 * WatercourseBanks.noise(salt + 1, nx / 9, nz / 9) * 0.5;
                            double to_ = entry[0] + GRID * (di != 0 && dj != 0 ? 1.4142 : 1) * (Math.max(0.2, way) + climb);
                            if (to_ >= cost[n]) continue;
                            cost[n] = to_;
                            next.add(new double[]{to_, n});
                        }
                    }
                }
            }

            /** Evens out how far places lie from the water, so its shore has no corners where the land was closed to it. */
            void soften() {
                for (int c = 0; c < cost.length; c++) cost[c] = cost[c] == Double.MAX_VALUE ? 9 : Math.clamp(cost[c] - reached, -9.0, 9.0);
                reached = 0;
                for (int pass = 0; pass < 2; pass++) {
                    double[] old = cost.clone();
                    for (int i = 1; i < wide - 1; i++) {
                        for (int j = 1; j < long_ - 1; j++) {
                            int c = i * long_ + j;
                            cost[c] = 0.36 * old[c] + 0.12 * (old[c - 1] + old[c + 1] + old[c - long_] + old[c + long_])
                                    + 0.04 * (old[c - long_ - 1] + old[c - long_ + 1] + old[c + long_ - 1] + old[c + long_ + 1]);
                        }
                    }
                }
            }

            /** How far outside the water a column lies, or in it where negative. */
            double off(int x, int z) {
                double u = (double) x / GRID - i0;
                double v = (double) z / GRID - j0;
                int i = (int) Math.floor(u);
                int j = (int) Math.floor(v);
                if (i < 0 || j < 0 || i >= wide - 1 || j >= long_ - 1) return 10;
                double tu = u - i;
                double tv = v - j;
                double north = value(i, j) + (value(i + 1, j) - value(i, j)) * tu;
                double south = value(i, j + 1) + (value(i + 1, j + 1) - value(i, j + 1)) * tu;
                return north + (south - north) * tv;
            }

            private double value(int i, int j) {
                return cost[i * long_ + j];
            }
        }

        // --- lakes ---

        /** A lake the course runs through, spread over the level land beside it. */
        private StillWater lake(int at, SplittableRandom random) {
            int from = first[at] + (first[at] == 0 ? ENDS : STEP_CLEAR);
            int to = last[at] - (last[at] == shape.count - 1 ? ENDS : STEP_CLEAR);
            if (to - from < 16 || at < from || at > to || shape.half[at] < (shape.river ? 0 : 1.35)) return null;
            double roll = random.nextDouble();
            double size = shape.river ? 330 + 2900 * Math.pow(roll, 2.3) : 130 + 800 * Math.pow(roll, 2.1);
            long salt = random.nextLong();
            Spread spread = new Spread(at, from, to, size, 1.2, 0.4, salt);
            if (spread.count * GRID * GRID < 0.5 * size && spread.count * GRID * GRID < (shape.river ? 300 : 110)) return null;
            Canvas canvas = new Canvas(spread.i0 * GRID, spread.j0 * GRID, (spread.i0 + spread.wide) * GRID, (spread.j0 + spread.long_) * GRID);
            int water = shape.level[at];
            double widest = fill(canvas, spread, water, from, to, salt, 1.6);
            if (widest < (shape.river ? 7 : 4.5)) return null;
            int islands = islands(canvas, water, random.split(), salt);
            canvas.drop(30, StillWater.SHORE);
            canvas.deepen(2.4 + Math.sqrt(size) / 14 + 1.4 * random.nextDouble(), salt);
            return canvas.finish(Form.LAKE, shape.theme[at], at, islands == 0 ? "" : islands + (islands == 1 ? " island" : " islands"));
        }

        /** Lays water where it has spread to, joined to the course's own. Returns how far from that it reaches. */
        private double fill(Canvas canvas, Spread spread, int water, int from, int to, long salt, double ragged) {
            spread.soften();
            double widest = 0;
            for (int x = canvas.x0; x < canvas.x0 + canvas.width; x++) {
                for (int z = canvas.z0; z < canvas.z0 + canvas.length; z++) {
                    int i = canvas.at(x, z);
                    if (i < 0) continue;
                    double off = spread.off(x, z);
                    if (off > 5) continue;
                    off += ragged * (1.7 * WatercourseBanks.noise(salt + 2, x / 12.0, z / 12.0) + WatercourseBanks.noise(salt + 4, x / 6.0, z / 6.0))
                            + 0.45 * WatercourseBanks.noise(salt + 3, x / 2.9, z / 2.9);
                    WatercourseShape.Probe probe = shape.nearest(x, z);
                    if (probe != null && !probe.source() && (shape.level[probe.index()] != water || probe.index() < from - 2 || probe.index() > to + 2)) continue;
                    boolean own = probe != null && !probe.source() && probe.inside() <= 0;
                    if (off > 0 && !(own && off < 4 && probe.index() >= from && probe.index() <= to)) continue;
                    canvas.water(x, z, water, StillWater.WATER);
                    canvas.course[i] = own;
                    if (!own) widest = Math.max(widest, probe == null ? WatercourseShape.BANK + WatercourseShape.BEYOND : probe.inside());
                }
            }
            return widest;
        }

        /** Leaves an island or two where a lake is wide enough, and returns how many. */
        private int islands(Canvas canvas, int water, SplittableRandom random, long salt) {
            int wanted = (int) (3.2 * Math.pow(random.nextDouble(), 1.5));
            int laid = 0;
            for (int t = 0; t < 90 && laid < wanted; t++) {
                double x = canvas.x0 + random.nextInt(canvas.width);
                double z = canvas.z0 + random.nextInt(canvas.length);
                double radius = 2.4 + 5.6 * Math.pow(random.nextDouble(), 1.7);
                if (canvas.markAt((int) x, (int) z) != StillWater.WATER) continue;
                // Three blocks of water or more on every side, and the course's own way stays open.
                boolean room = true;
                double clear = radius * 1.25 + 2.8;
                for (int k = 0; k < 24 && room; k++) {
                    for (int ring = 1; ring <= 2 && room; ring++) {
                        int px = (int) Math.floor(x + Math.cos(k * Math.PI / 12) * clear * ring / 2);
                        int pz = (int) Math.floor(z + Math.sin(k * Math.PI / 12) * clear * ring / 2);
                        int i = canvas.at(px, pz);
                        room = i >= 0 && canvas.mark[i] == StillWater.WATER && !(canvas.course[i] && ring == 1);
                    }
                }
                if (!room) continue;
                for (int px = (int) (x - radius * 1.6); px <= x + radius * 1.6; px++) {
                    for (int pz = (int) (z - radius * 1.6); pz <= z + radius * 1.6; pz++) {
                        double off = Math.hypot(px - x, pz - z) - radius
                                - 0.35 * radius * WatercourseBanks.noise(salt + 11 + laid, px / (radius * 1.1), pz / (radius * 1.1));
                        int i = canvas.at(px, pz);
                        if (off <= 0 && i >= 0 && !canvas.course[i]) canvas.dry(px, pz, StillWater.ISLAND);
                    }
                }
                laid++;
            }
            return laid;
        }

        // --- marshes ---

        /** Shallow water among tussocks on flat land beside a slow bend. */
        private StillWater marsh(int at, SplittableRandom random) {
            int from = first[at] + (first[at] == 0 ? ENDS : 4);
            int to = last[at] - (last[at] == shape.count - 1 ? ENDS : 4);
            if (to - from < 12 || at < from || at > to) return null;
            double size = (shape.river ? 480 : 270) + (shape.river ? 1500 : 560) * Math.pow(random.nextDouble(), 1.8);
            long salt = random.nextLong();
            Spread spread = new Spread(at, from, to, size, 0.9, 1.1, salt);
            if (spread.count * GRID * GRID < 0.55 * size) return null;
            Canvas canvas = new Canvas(spread.i0 * GRID, spread.j0 * GRID, (spread.i0 + spread.wide) * GRID, (spread.j0 + spread.long_) * GRID);
            int water = shape.level[at];
            if (fill(canvas, spread, water, from, to, salt, 2) < 7) return null;
            // How much of it is open water, how large its tussocks are.
            double open = -0.24 + 0.3 * random.nextDouble();
            double grain = 2.6 + 1.3 * random.nextDouble();
            for (int x = canvas.x0; x < canvas.x0 + canvas.width; x++) {
                for (int z = canvas.z0; z < canvas.z0 + canvas.length; z++) {
                    int i = canvas.at(x, z);
                    if (i < 0 || canvas.mark[i] != StillWater.WATER) continue;
                    canvas.mark[i] = StillWater.REEDS;
                    if (canvas.course[i]) continue;
                    WatercourseShape.Probe probe = shape.nearest(x, z);
                    double inside = probe == null ? 20 : probe.inside();
                    double land = WatercourseBanks.noise(salt + 5, x / grain, z / grain) + 0.25 * WatercourseBanks.noise(salt + 6, x / 13.0, z / 13.0);
                    // Winding rills stay open through all of it.
                    double rill = Math.abs(WatercourseBanks.noise(salt + 7, x / 8.5, z / 8.5));
                    double edge = Math.max(0, 1 + spread.off(x, z) / 6);
                    if (rill > 0.13 && land + 0.3 * edge > open + 0.2 * Math.clamp(2.5 - inside, 0, 1)) canvas.mark[i] = StillWater.TUSSOCK;
                }
            }
            canvas.drop(16, StillWater.TUSSOCK);
            canvas.deepen(2, salt);
            return canvas.finish(Form.MARSH, shape.theme[at], at, "");
        }

        // --- old arms ---

        /** How far the course turns around a path point, in radians, to the left where positive. */
        private double turn(int at) {
            int a = Math.max(0, at - 16);
            int b = Math.min(shape.count - 1, at + 16);
            double in = Math.atan2(shape.zs[at] - shape.zs[a], shape.xs[at] - shape.xs[a]);
            double out = Math.atan2(shape.zs[b] - shape.zs[at], shape.xs[b] - shape.xs[at]);
            return Math.IEEEremainder(out - in, 2 * Math.PI);
        }

        /** An arm the course has left: a crescent of still water that bends away from it, partly grown over. */
        private StillWater oxbow(int at, SplittableRandom random) {
            // The sharpest bend nearby.
            int best = at;
            for (int i = Math.max(ENDS, at - 24); i < Math.min(shape.count - ENDS, at + 24); i += 3) {
                if (Math.abs(turn(i)) > Math.abs(turn(best))) best = i;
            }
            double turn = turn(best);
            if (Math.abs(turn) < 0.45) return null;
            at = best;
            int river = shape.level[at];
            int before = Math.max(0, at - 14);
            int after = Math.min(shape.count - 1, at + 14);
            if (shape.level[before] - river > 1 || river - shape.level[after] > 1) return null;
            double way = Math.atan2(shape.zs[at + 4] - shape.zs[at - 4], shape.xs[at + 4] - shape.xs[at - 4]);
            // It lies on the outside of the bend, where the water once went on, or now and then across from it.
            double side = (turn > 0 ? -1 : 1) * (random.nextDouble() < 0.8 ? 1 : -1);
            double nx = Math.cos(way + side * Math.PI / 2);
            double nz = Math.sin(way + side * Math.PI / 2);
            double half = Math.clamp(shape.half[at] * (0.55 + 0.45 * random.nextDouble()), 1.7, 4.6);
            double most = (shape.river ? RIVER_FAR : BROOK_FAR) - 4;
            double radius = shape.river ? 10 + 11 * random.nextDouble() : 7 + 6 * random.nextDouble();
            double open = 1.15 + 0.75 * random.nextDouble();
            double gap = 4.5 + 3 * random.nextDouble();
            double out = shape.half[at] + gap + half - radius * Math.cos(open);
            if (gap + 2 * half + radius * (1 - Math.cos(open)) > most) return null;
            double mx = shape.xs[at] + nx * out;
            double mz = shape.zs[at] + nz * out;
            double lean = 0.5 * (random.nextDouble() - 0.5);
            long salt = random.nextLong();
            double reach = radius * 1.35 + half + 4;
            Canvas canvas = new Canvas(mx - reach, mz - reach, mx + reach, mz + reach);
            List<Double> heights = new ArrayList<>();
            for (double angle = -open; angle <= open; angle += 0.3) {
                double a = Math.atan2(nz, nx) + lean + angle;
                double x = mx + Math.cos(a) * radius;
                double z = mz + Math.sin(a) * radius;
                Spot spot = spot(shape, x, z);
                if (wet(x, z) || !free(x, z, spot) || spot.off() < half + 2.5) return null;
                heights.add(shaped(x, z, spot));
            }
            heights.sort(null);
            double low = heights.get(heights.size() / 4);
            int water = Math.max(river, (int) Math.floor(low));
            if (water > river + 2 || low < river - 1.5 || heights.getLast() - water > 4.5) return null;
            boolean grown = random.nextDouble() < 0.75;
            double overgrown = random.nextDouble() * 2 - 1;
            for (int x = canvas.x0; x < canvas.x0 + canvas.width; x++) {
                for (int z = canvas.z0; z < canvas.z0 + canvas.length; z++) {
                    double px = x + 0.5 - mx + 2.4 * WatercourseBanks.noise(salt, x / 11.0, z / 11.0);
                    double pz = z + 0.5 - mz + 2.4 * WatercourseBanks.noise(salt + 1, x / 11.0, z / 11.0);
                    double angle = Math.IEEEremainder(Math.atan2(pz, px) - Math.atan2(nz, nx) - lean, 2 * Math.PI);
                    double along = angle / open;
                    if (Math.abs(along) > 1.25) continue;
                    double thin = half * Math.sqrt(Math.max(0, 1 - Math.pow(Math.abs(along), 3)));
                    double off = Math.abs(Math.hypot(px, pz) - radius) - thin + 0.55 * WatercourseBanks.noise(salt + 2, x / 3.6, z / 3.6);
                    if (off > 0 || thin < 0.7) continue;
                    WatercourseShape.Probe probe = shape.nearest(x, z);
                    if (probe != null && probe.inside() < 3) continue;
                    // One end silts up first.
                    double old = WatercourseBanks.noise(salt + 3, x / 3.3, z / 3.3) + 0.9 * along * Math.signum(overgrown) + 0.4 * Math.abs(overgrown);
                    canvas.water(x, z, water, grown && old > -0.1 ? StillWater.REEDS : StillWater.WATER);
                    if (grown && old > 0.75) canvas.dry(x, z, StillWater.TUSSOCK);
                }
            }
            boolean joined = water == river && random.nextDouble() < 0.4 && join(canvas, water, random.nextBoolean() ? open : -open, mx, mz,
                    Math.atan2(nz, nx) + lean, radius, salt);
            canvas.drop(26, StillWater.TUSSOCK);
            canvas.deepen(3, salt);
            return canvas.finish(Form.OXBOW, shape.theme[at], at, joined ? "joined" : "");
        }

        /** Lets one end of an old arm open into the course still. */
        private boolean join(Canvas canvas, int water, double angle, double mx, double mz, double out, double radius, long salt) {
            double x = mx + Math.cos(out + angle * 0.86) * radius;
            double z = mz + Math.sin(out + angle * 0.86) * radius;
            Spot spot = spot(shape, x, z);
            return shape.level[spot.index()] == water && inlet(canvas, x, z, spot.index(), water, 1.2, salt);
        }

        // --- ponds ---

        private record Pond(double x, double z, double radius, double stretch, double turn, int level, long salt) {
            double off(int px, int pz) {
                double dx = px + 0.5 - x;
                double dz = pz + 0.5 - z;
                double u = (dx * Math.cos(turn) + dz * Math.sin(turn)) / stretch;
                double v = (dz * Math.cos(turn) - dx * Math.sin(turn)) * stretch;
                return Math.hypot(u, v) - radius * (1 + 0.42 * WatercourseBanks.noise(salt, px / (radius * 1.05 + 1), pz / (radius * 1.05 + 1)))
                        + 0.45 * WatercourseBanks.noise(salt + 1, px / 2.8, pz / 2.8);
            }
        }

        /** One pond or a few beside the course. */
        private StillWater ponds(int at, SplittableRandom random) {
            double side = random.nextBoolean() ? 1 : -1;
            int wanted = 1 + (int) (4.6 * Math.pow(random.nextDouble(), 2.4));
            List<Pond> ponds = new ArrayList<>();
            double most = shape.river ? RIVER_FAR : BROOK_FAR;
            double along = at;
            for (int i = 0; i < wanted; i++) {
                double roll = random.nextDouble();
                double radius = (shape.river ? 3.3 : 2.8) + (shape.river ? 7.5 : 4.5) * Math.pow(roll, 1.8) * (i == 0 ? 1 : 0.7);
                double gap = 4.5 + 11 * Math.pow(random.nextDouble(), 1.7);
                double stretch = 1 + 0.4 * random.nextDouble();
                double turn = Math.PI * random.nextDouble();
                long salt = random.nextLong();
                double off = Math.min(gap + radius * 1.3, most - radius * 1.2 - 1);
                int by = (int) Math.round(along);
                along += (radius * 2 + 4 + 7 * random.nextDouble()) * (side > 0 ? 1 : -1);
                if (by < ENDS || by >= shape.count - ENDS) continue;
                double way = Math.atan2(shape.zs[by + 3] - shape.zs[by - 3], shape.xs[by + 3] - shape.xs[by - 3]) + side * Math.PI / 2;
                Pond pond = pond(shape.xs[by] + Math.cos(way) * (shape.half[by] + off), shape.zs[by] + Math.sin(way) * (shape.half[by] + off),
                        radius, stretch, turn, salt, ponds);
                if (pond != null) ponds.add(pond);
                else if (i == 0) return null;
            }
            double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, minZ = Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
            for (Pond pond : ponds) {
                Spot spot = spot(shape, pond.x, pond.z);
                double reach = pond.radius * 2 + 3;
                minX = Math.min(minX, Math.min(pond.x - reach, shape.xs[spot.index()] - 8));
                maxX = Math.max(maxX, Math.max(pond.x + reach, shape.xs[spot.index()] + 8));
                minZ = Math.min(minZ, Math.min(pond.z - reach, shape.zs[spot.index()] - 8));
                maxZ = Math.max(maxZ, Math.max(pond.z + reach, shape.zs[spot.index()] + 8));
            }
            Canvas canvas = new Canvas(minX, minZ, maxX, maxZ);
            ponds.sort(Comparator.comparingInt(pond -> -pond.level));
            for (int x = canvas.x0; x < canvas.x0 + canvas.width; x++) {
                for (int z = canvas.z0; z < canvas.z0 + canvas.length; z++) {
                    for (Pond pond : ponds) {
                        if (pond.off(x, z) > 0) continue;
                        WatercourseShape.Probe probe = shape.nearest(x, z);
                        if (probe == null || probe.inside() >= 3) canvas.water(x, z, pond.level, StillWater.WATER);
                        break;
                    }
                }
            }
            canvas.drop(16, StillWater.SHORE);
            int inlets = 0;
            int runs = 0;
            for (Pond pond : ponds) {
                Spot spot = spot(shape, pond.x, pond.z);
                int river = shape.level[spot.index()];
                double roll = random.nextDouble();
                if (pond.level == river) {
                    if (roll < 0.6 && inlet(canvas, pond.x, pond.z, spot.index(), river, 1.25 + 0.8 * random.nextDouble(), pond.salt)) inlets++;
                } else if (roll < 0.62 && run(canvas, pond, spot.index())) runs++;
            }
            canvas.deepen(2 + 1.8 * random.nextDouble(), ponds.getFirst().salt);
            String extra = (ponds.size() > 1 ? ponds.size() + " ponds" : "") + (inlets > 0 ? " inlet" : "") + (runs > 0 ? " trickle" : "");
            return canvas.finish(Form.POND, shape.theme[at], at, extra.strip());
        }

        /** A pond at a place, as low as the land lies there, or null where that isn't level. */
        private Pond pond(double x, double z, double radius, double stretch, double turn, long salt, List<Pond> others) {
            Spot spot = spot(shape, x, z);
            if (wet(x, z) || !free(x, z, spot) || spot.off() < radius + 2) return null;
            int river = shape.level[spot.index()];
            List<Double> heights = new ArrayList<>();
            double reach = radius * 1.25;
            for (double dx = -reach; dx <= reach; dx += reach / 2) {
                for (double dz = -reach; dz <= reach; dz += reach / 2) {
                    if (dx * dx + dz * dz > reach * reach * 1.05) continue;
                    if (dx * dx + dz * dz > reach * reach * 0.8 && !free(x + dx, z + dz, spot(shape, x + dx, z + dz))) return null;
                    heights.add(shaped(x + dx, z + dz, spot(shape, x + dx, z + dz)));
                }
            }
            heights.sort(null);
            double low = heights.get(heights.size() / 4);
            int level = (int) Math.floor(low);
            if (Math.abs(low - river) <= 1.7) level = river;
            if (level < river || level > river + 9 || heights.getLast() - level > 3.2 + 0.25 * radius || level - heights.getFirst() > 2.6) return null;
            // Water that stands higher is held back by the land between it and the course.
            if (level - river > 1 + 0.75 * (spot.off() - radius)) return null;
            for (Pond other : others) {
                double between = Math.hypot(other.x - x, other.z - z) - 1.25 * (other.radius + radius);
                if (between < 2 + 1.6 * Math.abs(other.level - level)) return null;
            }
            return new Pond(x, z, radius, stretch, turn, level, salt);
        }

        /** A narrow way in for the course's water, winding a little. False where the land between is too high. */
        private boolean inlet(Canvas canvas, double x, double z, int index, int water, double half, long salt) {
            double tx = shape.xs[index];
            double tz = shape.zs[index];
            double far = Math.hypot(tx - x, tz - z);
            if (far < 2) return false;
            double sway = (0.16 + 0.12 * WatercourseBanks.noise(salt + 7, x / 7, z / 7)) * far * ((salt & 1) == 0 ? 1 : -1);
            double px = -(tz - z) / far;
            double pz = (tx - x) / far;
            for (double t = 0; t <= 1; t += 2 / far) {
                double bow = sway * Math.sin(Math.PI * t) + 0.5 * sway * Math.sin(2.7 * Math.PI * t);
                double cx = x + (tx - x) * t + px * bow;
                double cz = z + (tz - z) * t + pz * bow;
                Spot spot = spot(shape, cx, cz);
                if (shape.level[spot.index()] != water || spot.off() > 0 && shaped(cx, cz, spot) > water + 3.2) return false;
            }
            for (double t = 0; t <= 1; t += 0.5 / far) {
                double bow = sway * Math.sin(Math.PI * t) + 0.5 * sway * Math.sin(2.7 * Math.PI * t);
                double cx = x + (tx - x) * t + px * bow;
                double cz = z + (tz - z) * t + pz * bow;
                // It opens out a little where it leaves the course.
                double r = half * (1 + 0.3 * WatercourseBanks.noise(salt + 8, cx / 5, cz / 5)
                        + 0.9 * Math.max(0, 1 - Math.abs(spot(shape, cx, cz).off() - 0.5) / 4));
                for (int bx = (int) Math.floor(cx - r); bx <= cx + r; bx++) {
                    for (int bz = (int) Math.floor(cz - r); bz <= cz + r; bz++) {
                        int i = canvas.at(bx, bz);
                        if (i < 0 || StillWater.wet(canvas.mark[i]) || Math.hypot(bx + 0.5 - cx, bz + 0.5 - cz) > r) continue;
                        WatercourseShape.Probe probe = shape.nearest(bx, bz);
                        boolean own = probe != null && probe.inside() <= 0;
                        if (own && probe.inside() < -2) continue;
                        canvas.water(bx, bz, water, StillWater.RUN);
                        canvas.course[i] = own;
                    }
                }
            }
            return true;
        }

        /** Lets a pond that lies higher run over in a trickle that comes down to the course block by block. */
        private boolean run(Canvas canvas, Pond pond, int index) {
            double tx = shape.xs[index];
            double tz = shape.zs[index];
            double far = Math.hypot(tx - pond.x, tz - pond.z);
            double bow = 0.3 * far * WatercourseBanks.noise(pond.salt + 7, pond.x / 7, pond.z / 7);
            double px = -(tz - pond.z) / far;
            double pz = (tx - pond.x) / far;
            List<int[]> way = new ArrayList<>();
            int x = (int) Math.floor(pond.x);
            int z = (int) Math.floor(pond.z);
            boolean arrived = false;
            for (double t = 0; t <= 1 && !arrived; t += 0.2 / far) {
                int nx = (int) Math.floor(pond.x + (tx - pond.x) * t + px * bow * Math.sin(Math.PI * t));
                int nz = (int) Math.floor(pond.z + (tz - pond.z) * t + pz * bow * Math.sin(Math.PI * t));
                while ((x != nx || z != nz) && !arrived) {
                    // One side at a time, so each column of it touches the next.
                    if (x != nx) x += Integer.signum(nx - x);
                    else z += Integer.signum(nz - z);
                    if (canvas.at(x, z) < 0) return false;
                    if (canvas.markAt(x, z) == StillWater.WATER) {
                        // Still in the pond, or in one below it.
                        if (!way.isEmpty()) return false;
                        continue;
                    }
                    WatercourseShape.Probe probe = shape.nearest(x, z);
                    arrived = probe != null && probe.inside() <= 0;
                    if (!arrived) way.add(new int[]{x, z});
                }
            }
            if (!arrived || way.size() < 3) return false;
            int level = pond.level;
            int[] levels = new int[way.size()];
            // Every step of it is two blocks long at least: a lone source over a river of lava is dried up as a stray spring.
            int since = 0;
            for (int k = 0; k < levels.length; k++) {
                int[] place = way.get(k);
                Spot spot = spot(shape, place[0] + 0.5, place[1] + 0.5);
                int river = shape.level[spot.index()];
                double ground = shaped(place[0] + 0.5, place[1] + 0.5, spot);
                if (ground > level + 3 || river > level) return false;
                // Everything it still has to come down is spread over the way that is left.
                double share = (double) (k + 1) / levels.length;
                double even = pond.level + (shape.level[index] - pond.level) * share;
                if (k - since > 1 && level > river && (ground < level - 0.4 || even < level - 1.5)) {
                    level = Math.max(river, Math.max(level - 3, (int) Math.floor(Math.min(ground + 0.6, even + 1))));
                    if (level != levels[k - 1]) since = k;
                }
                levels[k] = level;
                // Two columns of it side by side that don't follow each other would let it run past itself.
                for (int j = 0; j < k - 1; j++) {
                    if (Math.abs(way.get(j)[0] - place[0]) + Math.abs(way.get(j)[1] - place[1]) <= 1) return false;
                }
                for (int side = 0; side < 4 && k > 0; side++) {
                    if (canvas.markAt(place[0] + (side == 0 ? 1 : side == 1 ? -1 : 0), place[1] + (side == 2 ? 1 : side == 3 ? -1 : 0))
                            != StillWater.SHORE) return false;
                }
            }
            if (since == levels.length - 1) levels[since] = levels[since - 1];
            if (levels[levels.length - 1] - shape.level[index] > 3) return false;
            for (int k = 0; k < levels.length; k++) canvas.water(way.get(k)[0], way.get(k)[1], levels[k], StillWater.RUN);
            return true;
        }

        // --- whether it suits the land ---

        /** Whether what was drawn neither cuts deep into the land nor stands above it, and lies over no cave of a river below. */
        boolean fits(StillWater body) {
            int count = 0;
            double cut = 0;
            int bad = 0;
            int shore = 0;
            for (int x = Math.floorDiv(body.x0, GRID) * GRID + GRID; x < body.x0 + body.width; x += GRID) {
                for (int z = Math.floorDiv(body.z0, GRID) * GRID + GRID; z < body.z0 + body.length; z += GRID) {
                    double away = body.away(x, z);
                    boolean water = StillWater.wet(body.mark(x, z));
                    if (!water && away > StillWater.AROUND) continue;
                    Spot spot = spot(shape, x, z);
                    if (spot.off() <= 1) continue;
                    double high = shaped(x, z, spot) - body.level(x, z);
                    if (water) {
                        count++;
                        cut += Math.max(0, high);
                    } else {
                        shore++;
                        if (high > StillWater.rise(away) + 3.5 || high < -StillWater.fall(away) - 2.5) bad++;
                    }
                }
            }
            if (body.area < 14 || count > 0 && cut / count > 2.6 || bad > 0.12 * shore + 1) return false;
            return aboveCaverns(body);
        }

        /** Whether enough rock is left between the water and the caverns of underground rivers. */
        private boolean aboveCaverns(StillWater body) {
            UndergroundPlanner caverns = planner.caverns();
            if (caverns == null) return true;
            for (int cx = body.x0 >> 4; cx <= body.x0 + body.width >> 4; cx++) {
                for (int cz = body.z0 >> 4; cz <= body.z0 + body.length >> 4; cz++) {
                    long start = System.nanoTime();
                    UndergroundRiver river = caverns.at(cx << 4, cz << 4).orElse(null);
                    waited += System.nanoTime() - start;
                    int[][] tops = river == null ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                    if (tops == null) continue;
                    for (int i = 0; i < 256; i++) {
                        int x = (cx << 4) + (i >> 4);
                        int z = (cz << 4) + (i & 15);
                        if (tops[i >> 4][i & 15] == Integer.MIN_VALUE || body.away(x, z) > 3 && !StillWater.wet(body.mark(x, z))) continue;
                        if (tops[i >> 4][i & 15] > body.level(x, z) - 4 - CLEARANCE) return false;
                    }
                }
            }
            return true;
        }
    }
}
