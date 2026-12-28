package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import wherewaterfalls.Watercourse.SourceType;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.SplittableRandom;

/**
 * The body of water a course starts from. It is grown over the land around the start, spot by spot, taking the ground
 * that lies nearest the water's own height first, so a lake fills the hollow or the level land there is and its shore
 * follows the contours. How much water it holds follows from the width of the stream that leaves it. It takes one of
 * these forms:
 * <ul>
 *     <li>a lake on level ground, with bays, islands where the land stands higher, and deep water in its middle;</li>
 *     <li>a marsh of several shallow pools joined by rills, on ground more level still;</li>
 *     <li>on a slope, a spring: a pool in a hollow of the hillside, fed out of a cave.</li>
 * </ul>
 *
 * <p>All of it lies level with the first water of the course. It keeps away from the lower water after the course's
 * first step, but for a short channel between the two. Everything comes from the terrain noise and the seed.
 */
final class SourceWater {
    enum Form { LAKE, MARSH, SPRING }

    /** Tells whether other water, or the edge of the course's own cell, keeps this water away from a place. */
    interface Taken {
        boolean at(int x, int z);
    }

    private static final long SALT = 0x536F757263655761L;
    private static final long SHORE_SALT = 0x5461726E53686F72L;
    private static final long DEPTH_SALT = 0x5461726E44656570L;
    /** Spacing of the spots the water grows over, and how many of them it may reach from the start. */
    private static final int GRID = 4;
    private static final int SPOTS = 14;
    private static final int RIVER_SPOTS = 20;
    /** The least water a source holds, as the width of a round pool of its area against the stream's width. */
    static final double LEAST = 3.5;
    /** Rock left between this water and the lower water of the course. */
    private static final double APART = 4.2;
    /** The most a spot may cost to take, which keeps the water off steep and far land. */
    private static final double LIMIT = 16;
    /** The largest radius of a brook's and a river's lake that is asked for because of the first fall. */
    private static final double SUITS = 10;
    private static final double RIVER_SUITS = 16;
    /** The least share of a marsh's ground that its pools cover. */
    private static final double WHOLE_MARSH = 0.33;
    /** The furthest the bending of the shore moves it. */
    private static final double BEND = 3.7;
    /** Solid rock a cave needs over it. */
    private static final int CAVE_ROOF = 3;

    final Form form;
    /** The surface of the water. */
    final int level;
    /** Columns of water. */
    final int area;
    /** How well the water lies in the land: 10 is a full lake on level ground, less with every fault. */
    final double quality;
    /** How far the water, its cave and the banks around them reach. */
    final int minX;
    final int maxX;
    final int minZ;
    final int maxZ;
    private final long seed;
    private final int bank;
    /** Round pieces of the water, which overlap into one shore; the channel to the course; and the cave. */
    private final List<Disc> discs;
    private final List<Disc> links;
    private final List<Disc> cave;
    /** Path points of the course that lie lower than this water. */
    private final List<Disc> lower;
    /** The course's first step, or null when it has none near. */
    private final WatercourseShape.Step lip;
    private final int deepest;
    private final double shelving;
    /** The columns of water that join the course, by row from a corner of the water's bounds. */
    private final java.util.BitSet connected;
    private final int width;
    private final int cornerX;
    private final int cornerZ;

    /** @param ragged how much the shore strays from a round one, as a share of the radius */
    private record Disc(double x, double z, double r, double ragged) {
        double from(double px, double pz) {
            return Math.hypot(px - x, pz - z);
        }
    }

    /**
     * The start of a course: where its first water runs, how high and how wide it is, and its first step if known.
     *
     * @param stream half the width of the stream where nothing widens it
     */
    record Start(float[] xs, float[] zs, int[] level, float[] half, float stream, WatercourseShape.Step lip,
                 boolean river, SourceType type, long cell) {}

    private SourceWater(Form form, int level, double quality, long seed, int bank, List<Disc> discs, List<Disc> links,
                        List<Disc> cave, List<Disc> lower, WatercourseShape.Step lip, int deepest,
                        double shelving, int startX, int startZ) {
        this.form = form;
        this.level = level;
        this.quality = quality;
        this.seed = seed;
        this.bank = bank;
        this.discs = discs;
        this.links = links;
        this.cave = cave;
        this.lower = lower;
        this.lip = lip;
        this.deepest = deepest;
        this.shelving = shelving;
        double lowX = Double.MAX_VALUE, lowZ = Double.MAX_VALUE, highX = -Double.MAX_VALUE, highZ = -Double.MAX_VALUE;
        List<Disc> all = new ArrayList<>(discs);
        all.addAll(links);
        all.addAll(cave);
        for (Disc disc : all) {
            double reach = disc.r * (1 + disc.ragged) + 1 + BEND;
            lowX = Math.min(lowX, disc.x - reach);
            lowZ = Math.min(lowZ, disc.z - reach);
            highX = Math.max(highX, disc.x + reach);
            highZ = Math.max(highZ, disc.z + reach);
        }
        int wetX = (int) Math.floor(lowX);
        int wetZ = (int) Math.floor(lowZ);
        int endX = (int) Math.ceil(highX);
        int endZ = (int) Math.ceil(highZ);
        minX = wetX - bank - 1 - WatercourseShape.BEYOND;
        minZ = wetZ - bank - 1 - WatercourseShape.BEYOND;
        maxX = endX + bank + 1 + WatercourseShape.BEYOND;
        maxZ = endZ + bank + 1 + WatercourseShape.BEYOND;
        int wide = endX - wetX + 1;
        int deep = endZ - wetZ + 1;
        connected = new java.util.BitSet(wide * deep);
        width = wide;
        cornerX = wetX;
        cornerZ = wetZ;
        // Only water that reaches the course counts as its source.
        int from = -1;
        double nearest = 9;
        boolean[] wet = new boolean[wide * deep];
        for (int i = 0; i < wet.length; i++) {
            int x = wetX + i % wide;
            int z = wetZ + i / wide;
            wet[i] = open(x, z) <= 0;
            double away = Math.hypot(x - startX, z - startZ);
            if (!wet[i] || away >= nearest) continue;
            nearest = away;
            from = i;
        }
        int[] open = new int[wet.length];
        int waiting = 0;
        if (from >= 0) {
            connected.set(from);
            open[waiting++] = from;
        }
        while (waiting > 0) {
            int at = open[--waiting];
            int x = at % wide;
            int z = at / wide;
            if (x > 0) waiting = flood(wet, at - 1, open, waiting);
            if (x < wide - 1) waiting = flood(wet, at + 1, open, waiting);
            if (z > 0) waiting = flood(wet, at - wide, open, waiting);
            if (z < deep - 1) waiting = flood(wet, at + wide, open, waiting);
        }
        area = connected.cardinality();
    }

    private int flood(boolean[] wet, int at, int[] open, int waiting) {
        if (!wet[at] || connected.get(at)) return waiting;
        connected.set(at);
        open[waiting] = at;
        return waiting + 1;
    }

    /** This water without the pieces of it that nothing joins to the course. */
    private SourceWater whole(int startX, int startZ) {
        List<Disc> joined = discs.stream().filter(disc -> {
            int x = (int) Math.floor(disc.x) - cornerX;
            int z = (int) Math.floor(disc.z) - cornerZ;
            return connected.get(z * width + x);
        }).toList();
        return joined.size() == discs.size() ? this : joined.isEmpty() ? null
                : new SourceWater(form, level, quality, seed, bank, joined, links, cave, lower, lip, deepest,
                shelving, startX, startZ);
    }

    /** The least water a stream this wide may start from. */
    static double least(double width) {
        return Math.PI / 4 * (LEAST * width) * (LEAST * width);
    }

    /**
     * Finds water for a course to start from, or null when the land there has no room for enough of it.
     *
     * @param bank how far beyond the water its banks are shaped
     */
    static SourceWater find(WatercourseTerrain terrain, Start start, int bank, Taken taken) {
        long seed = WatercoursePlanner.mix(terrain.seed() ^ SALT, (int) (start.cell >> 32), (int) start.cell);
        Growth lake = new Growth(terrain, start, seed, false, taken, false);
        Growth spring = new Growth(terrain, start, seed, true, taken, false);
        SourceWater level = lake.fill(bank);
        SourceWater sloping = spring.fill(bank);
        if (level != null && level.area < least(lake.width)) level = null;
        if (sloping != null && sloping.area < least(spring.width)) sloping = null;
        if (level == null || sloping == null) return level == null ? sloping : level;
        double better = level.quality - sloping.quality + switch (start.type) {
            case HIGHLAND_LAKE, GLACIER -> 1.5;
            default -> 0;
        };
        // Without a cave nothing shows where a spring's water comes from.
        return better >= (sloping.cave.isEmpty() ? -2.5 : 0) ? level : sloping;
    }

    /**
     * How well water lies in the land around a start, as {@link #quality}, or negative infinity when there is no room
     * for enough. It only counts the spots the water would take, on ground guessed from the places routing has read, which
     * is much cheaper than {@link #find}.
     */
    static double scout(WatercourseTerrain terrain, Start start, Taken taken) {
        long seed = WatercoursePlanner.mix(terrain.seed() ^ SALT, (int) (start.cell >> 32), (int) start.cell);
        return Math.max(new Growth(terrain, start, seed, false, taken, true).promise(),
                new Growth(terrain, start, seed, true, taken, true).promise() - 0.5);
    }

    /** The water of one form, while it spreads over the land. */
    private static final class Growth {
        private final WatercourseTerrain terrain;
        private final Start start;
        private final long seed;
        private final SplittableRandom random;
        private final Taken taken;
        private final boolean spring;
        /** Whether the ground is guessed from the routing lattice instead of read. */
        private final boolean rough;
        private final int level;
        private final double width;
        private final int originX;
        private final int originZ;
        private final int most;
        private final double gridX;
        private final double gridZ;
        /** The place on the grid of the spot nearest the start. */
        private final long rootA;
        private final long rootB;
        private final double turnX;
        private final double turnZ;
        private final double stretch;
        private final double radius;
        private final boolean marsh;
        private final double quality;
        private final List<Disc> lower = new ArrayList<>();
        /** The last path point level with the water, and the way the course runs from there. */
        private double edgeX;
        private double edgeZ;
        private double wayX;
        private double wayZ;
        private int edge;
        private final List<Spot> spots = new ArrayList<>();
        private final Long2IntOpenHashMap index = new Long2IntOpenHashMap();

        /** @param link whether this is only part of the channel between the water and the course */
        private record Spot(int a, int b, double cost, int parent, boolean link, int order) {}

        Growth(WatercourseTerrain terrain, Start start, long seed, boolean spring, Taken taken, boolean rough) {
            this.rough = rough;
            this.terrain = terrain;
            this.start = start;
            this.seed = seed;
            this.spring = spring;
            this.taken = taken;
            random = new SplittableRandom(seed + (spring ? 1 : 0));
            level = start.level[0];
            width = 2 * start.stream;
            originX = (int) Math.floor(start.xs[0]);
            originZ = (int) Math.floor(start.zs[0]);
            most = start.river ? RIVER_SPOTS : SPOTS;
            index.defaultReturnValue(-1);
            double grid = Math.PI / 2 * WatercourseBanks.fade(((seed >>> 12) & 0xFFF) / 4096.0);
            gridX = Math.cos(grid);
            gridZ = Math.sin(grid);
            rootA = Math.round((originX * gridX + originZ * gridZ) / GRID);
            rootB = Math.round((originZ * gridX - originX * gridZ) / GRID);
            double angle = random.nextDouble() * Math.PI;
            turnX = Math.cos(angle);
            turnZ = Math.sin(angle);
            stretch = 1 + 0.7 * random.nextDouble();
            double much = random.nextDouble();
            double times = spring ? 4 + 1.4 * much : start.river ? 5 + 2.2 * much : 5 + 2.8 * much;
            edge(start);
            boolean wantsMarsh = !spring && start.type != SourceType.GLACIER && random.nextDouble() < 0.4;
            // Water suits the stream that leaves it, and the first fall that stream comes to. A marsh spreads anyway.
            double suits = start.lip == null || wantsMarsh ? 0 : Math.min(start.river ? RIVER_SUITS : SUITS,
                    (start.river ? 5 : 2.5) + 0.85 * start.lip.lip() + 0.2 * start.lip.drop()) * (0.75 + 0.5 * much);
            radius = Math.max(times * width / 2, suits);
            // The pools of a marsh cover less than half its ground.
            int wanted = (int) Math.ceil(Math.PI * radius * radius / (GRID * GRID) * (wantsMarsh ? 1.6 : 1));
            int filled = spread(wanted);
            smooth();
            double cut = 0;
            int shore = 0;
            double low = 0;
            for (Spot spot : spots) {
                if (spot.link) continue;
                cut += Math.max(0, floor(spot.a, spot.b) - level);
                for (int[] side : SIDES) {
                    if (index.get(key(spot.a + side[0], spot.b + side[1])) >= 0) continue;
                    shore++;
                    low += Math.max(0, level - floor(spot.a + side[0], spot.b + side[1]))
                            + 0.5 * Math.max(0, level - 1 - floor(spot.a + 2 * side[0], spot.b + 2 * side[1]));
                }
            }
            cut /= Math.max(1, filled);
            // How far the shore has to be built up, on average.
            low /= Math.max(1, shore);
            marsh = wantsMarsh && cut < 1.4 && low < 0.8 && filled >= 0.8 * wanted;
            quality = 10 * Math.min(1, (double) filled / wanted) - 3 * Math.min(4, low)
                    - (spring ? 0.25 * Math.max(0, cut - 4) : 0.9 * Math.max(0, cut - 1.2));
        }

        private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

        private static long key(int a, int b) {
            return WatercourseTerrain.key(a, b);
        }

        /**
         * The spots lie on a grid turned by an angle of the course's own, so shores don't run along the axes. It is the
         * same grid wherever the course starts, so the ground is only read once.
         */
        private double x(double a, double b) {
            return 0.5 + GRID * ((a + rootA) * gridX - (b + rootB) * gridZ);
        }

        private double z(double a, double b) {
            return 0.5 + GRID * ((a + rootA) * gridZ + (b + rootB) * gridX);
        }

        private int floor(int a, int b) {
            return ground((int) Math.floor(x(a, b)), (int) Math.floor(z(a, b)));
        }

        private int ground(int x, int z) {
            if (!rough) return terrain.floor(x, z);
            int step = WatercoursePlanner.STEP;
            int x0 = Math.floorDiv(x, step) * step;
            int z0 = Math.floorDiv(z, step) * step;
            double tx = (double) (x - x0) / step;
            double tz = (double) (z - z0) / step;
            double low = terrain.floor(x0, z0) * (1 - tx) + (tx == 0 ? 0 : tx * terrain.floor(x0 + step, z0));
            double high = tz == 0 ? 0
                    : terrain.floor(x0, z0 + step) * (1 - tx) + (tx == 0 ? 0 : tx * terrain.floor(x0 + step, z0 + step));
            return (int) Math.round(low * (1 - tz) + high * tz);
        }

        private boolean taken(int a, int b) {
            return taken.at((int) Math.floor(x(a, b)), (int) Math.floor(z(a, b)));
        }

        /** Finds where the course leaves the water's level, and what of it lies lower nearby. */
        private void edge(Start start) {
            int count = start.xs.length;
            while (edge + 1 < count && start.level[edge + 1] >= level) edge++;
            edgeX = start.xs[edge];
            edgeZ = start.zs[edge];
            int next = Math.min(count - 1, edge + 1);
            int before = Math.max(0, edge - 1);
            wayX = start.xs[next] - (next == edge + 1 ? edgeX : start.xs[before]);
            wayZ = start.zs[next] - (next == edge + 1 ? edgeZ : start.zs[before]);
            double length = Math.max(1.0E-3, Math.hypot(wayX, wayZ));
            wayX /= length;
            wayZ /= length;
            double reach = (most + 4) * GRID;
            for (int i = edge + 1; i < count; i++) {
                double half = start.half[Math.min(i, start.half.length - 1)];
                if (Math.hypot(start.xs[i] - originX, start.zs[i] - originZ) > reach) continue;
                // Path points can lie further apart than blocks.
                double gap = Math.hypot(start.xs[i] - start.xs[i - 1], start.zs[i] - start.zs[i - 1]);
                int parts = Math.max(1, (int) Math.round(gap / 2));
                for (int p = 1; p <= parts; p++) {
                    double t = (double) p / parts;
                    lower.add(new Disc(start.xs[i - 1] + (start.xs[i] - start.xs[i - 1]) * t,
                            start.zs[i - 1] + (start.zs[i] - start.zs[i - 1]) * t, half, 0));
                }
            }
        }

        /** Spreads from the start over the cheapest spots, and returns how many of them hold the water itself. */
        private int spread(int wanted) {
            PriorityQueue<Spot> open = new PriorityQueue<>(Comparator.comparingDouble(Spot::cost)
                    .thenComparingInt(Spot::order));
            int order = 0;
            open.add(new Spot(0, 0, 0, -1, !free(0, 0), order++));
            int filled = 0;
            while (!open.isEmpty() && filled < wanted) {
                Spot at = open.poll();
                if (index.get(key(at.a, at.b)) >= 0 || at.parent >= 0 && !dry(at.a, at.b)) continue;
                index.put(key(at.a, at.b), spots.size());
                int self = spots.size();
                spots.add(at);
                if (!at.link) filled++;
                for (int[] side : SIDES) {
                    int a = at.a + side[0];
                    int b = at.b + side[1];
                    if (Math.abs(a) > most || Math.abs(b) > most || index.get(key(a, b)) >= 0) continue;
                    boolean free = free(a, b);
                    // Water that has left the course's own channel behind doesn't come back to it.
                    if (!free && (!at.link || !behind(a, b))) continue;
                    double cost = cost(a, b) + (free ? 0 : 3);
                    if (cost <= LIMIT) open.add(new Spot(a, b, cost, self, !free, order++));
                }
            }
            return filled;
        }

        /** Whether a spot is free of water the land already has, and of villages. Slow, so only asked of spots taken. */
        private boolean dry(int a, int b) {
            int x = (int) Math.floor(x(a, b));
            int z = (int) Math.floor(z(a, b));
            if (rough) {
                int step = WatercoursePlanner.STEP;
                x = Math.floorDiv(x + step / 2, step) * step;
                z = Math.floorDiv(z + step / 2, step) * step;
            }
            return !terrain.nearVillage(x, z) && !terrain.water(x, z);
        }

        /** Takes in dry spots the water surrounds on three sides, but for those that stand high enough for islands. */
        private void smooth() {
            List<Spot> added = new ArrayList<>();
            for (Spot spot : spots) {
                if (spot.link) continue;
                for (int[] side : SIDES) {
                    int a = spot.a + side[0];
                    int b = spot.b + side[1];
                    if (index.get(key(a, b)) >= 0 || !free(a, b) || beside(a, b, false) < 3) continue;
                    int high = floor(a, b) - level;
                    if (high < -1 || high > (spring ? 9 : 3) || taken(a, b) || !dry(a, b)) continue;
                    index.put(key(a, b), spots.size() + added.size());
                    added.add(new Spot(a, b, 0, index.get(key(spot.a, spot.b)), false, 0));
                }
            }
            spots.addAll(added);
        }

        /** How many of the spots around one hold water. */
        private int beside(int a, int b, boolean corners) {
            int found = 0;
            for (int da = -1; da <= 1; da++) {
                for (int db = -1; db <= 1; db++) {
                    if ((da != 0 || db != 0) && (corners || da == 0 || db == 0) && index.get(key(a + da, b + db)) >= 0) {
                        found++;
                    }
                }
            }
            return found;
        }

        /** Whether a spot is far enough from the lower water of the course. */
        private boolean free(int a, int b) {
            double x = x(a, b);
            double z = z(a, b);
            for (Disc point : lower) if (point.from(x, z) - point.r < APART + 2) return false;
            return true;
        }

        /** Whether a spot lies on the upper side of the course's first step. */
        private boolean behind(int a, int b) {
            return (x(a, b) - edgeX) * wayX + (z(a, b) - edgeZ) * wayZ < -1.5;
        }

        /** What it costs to put water on a spot: ground above or below its surface, distance, and chance. */
        private double cost(int a, int b) {
            int x = (int) Math.floor(x(a, b));
            int z = (int) Math.floor(z(a, b));
            if (taken.at(x, z)) return Double.MAX_VALUE;
            int ground = ground(x, z);
            int high = ground - level;
            if (high > (spring ? start.river ? 16 : 12 : 5) || high < -3) return Double.MAX_VALUE;
            double cost = high >= 0 ? (spring ? 0.4 * high : 1.3 * Math.max(0, high - 1)) : -6 * high;
            // Water spreads broadly rather than in threads.
            cost += 1.6 * Math.max(0, 3 - beside(a, b, true));
            // Land that falls away beside the water would need a dam.
            for (int[] side : SIDES) {
                int fall = level - 1 - floor(a + side[0], b + side[1]);
                if (fall > 0) cost += Math.min(7, 2 * fall);
            }
            double dx = x - originX;
            double dz = z - originZ;
            double along = (dx * turnX + dz * turnZ) / stretch;
            double across = -dx * turnZ + dz * turnX;
            cost += 4 * Math.pow(Math.hypot(along, across) / radius, 1.5);
            return cost + 4.5 * WatercourseBanks.noise(seed, x / 11.0, z / 11.0)
                    + 1.5 * WatercourseBanks.noise(seed + 1, x / 5.0, z / 5.0);
        }

        double promise() {
            long water = spots.stream().filter(spot -> !spot.link).count() * GRID * GRID;
            return water * (marsh ? 0.45 : 1) < 1.2 * least(width) ? Double.NEGATIVE_INFINITY : quality;
        }

        /** Makes water of the spots, or returns null when there are none. */
        SourceWater fill(int bank) {
            SourceWater found = fill(bank, marsh);
            if (!marsh) return found;
            // Where lower water parts most of its pools from the stream, all that is left of a marsh is a puddle.
            long ground = spots.stream().filter(spot -> !spot.link).count() * GRID * GRID;
            if (found != null && found.area >= WHOLE_MARSH * ground) return found;
            SourceWater lake = fill(bank, false);
            return found == null || lake != null && lake.area > found.area ? lake : found;
        }

        private SourceWater fill(int bank, boolean marsh) {
            List<Disc> discs = marsh ? pools() : lake();
            if (discs.isEmpty()) return null;
            List<Disc> cave = new ArrayList<>();
            if (spring || start.type == SourceType.GLACIER) cave(discs, cave);
            int deepest = marsh ? 2 : spring ? 3 + random.nextInt(2) : start.river ? 6 + random.nextInt(3)
                    : 4 + random.nextInt(2);
            return new SourceWater(marsh ? Form.MARSH : spring ? Form.SPRING : Form.LAKE, level, quality, seed, bank,
                    List.copyOf(discs), links(), List.copyOf(cave), List.copyOf(lower), start.lip, deepest,
                    0.5 + 0.4 * random.nextDouble(), originX, originZ).whole(originX, originZ);
        }

        /** The channel between the water and the course: the spots the water came through on its way from the start. */
        private List<Disc> links() {
            boolean[] used = new boolean[spots.size()];
            for (Spot spot : spots) {
                if (spot.link) continue;
                for (int at = spot.parent; at >= 0 && !used[at]; at = spots.get(at).parent) used[at] = true;
            }
            List<Disc> links = new ArrayList<>();
            double r = start.stream + 0.4;
            Spot root = spots.getFirst();
            links.add(new Disc((originX + 0.5 + x(root.a, root.b)) / 2, (originZ + 0.5 + z(root.a, root.b)) / 2, r, 0));
            for (int i = 0; i < used.length; i++) {
                Spot spot = spots.get(i);
                if (!used[i]) continue;
                // From each such spot on to the next one, so the channel has no gaps.
                for (int j = i + 1; j < spots.size(); j++) {
                    Spot next = spots.get(j);
                    if (next.parent != i || !spot.link || next.link && !used[j]) continue;
                    for (double t = 0; t <= 1; t += 0.5) links.add(between(spot, next, t, r));
                }
            }
            return links.stream().distinct().toList();
        }

        private Disc between(Spot from, Spot to, double t, double r) {
            double a = from.a + (to.a - from.a) * t;
            double b = from.b + (to.b - from.b) * t;
            return new Disc(x(a, b), z(a, b), r, 0);
        }

        /** A lake over all the spots: each piece reaches as far as the nearest spot left dry. */
        private List<Disc> lake() {
            List<Disc> found = new ArrayList<>();
            for (Spot spot : spots) {
                if (spot.link) continue;
                double dry = nearestDry(spot.a, spot.b);
                double jitter = Math.min(1.2, dry / 6);
                found.add(new Disc(x(spot.a, spot.b) + jitter * (2 * random.nextDouble() - 1),
                        z(spot.a, spot.b) + jitter * (2 * random.nextDouble() - 1), dry - 1.1, 0.24));
                // Between four spots of water there is no gap.
                if (wet(spot.a + 1, spot.b) && wet(spot.a, spot.b + 1) && wet(spot.a + 1, spot.b + 1)) {
                    found.add(new Disc(x(spot.a + 0.5, spot.b + 0.5), z(spot.a + 0.5, spot.b + 0.5), 2.6, 0.1));
                }
            }
            // Pieces that lie within others change nothing.
            found.sort(Comparator.comparingDouble((Disc disc) -> -disc.r));
            List<Disc> kept = new ArrayList<>();
            for (Disc disc : found) {
                if (kept.stream().noneMatch(other -> other.from(disc.x, disc.z) + disc.r <= other.r)) kept.add(disc);
            }
            return kept;
        }

        private boolean wet(int a, int b) {
            int at = index.get(key(a, b));
            return at >= 0 && !spots.get(at).link;
        }

        private double nearestDry(int a, int b) {
            for (int reach = 1; ; reach++) {
                double best = Double.MAX_VALUE;
                for (int da = -reach; da <= reach; da++) {
                    for (int db = -reach; db <= reach; db++) {
                        if (!wet(a + da, b + db)) best = Math.min(best, Math.hypot(da, db));
                    }
                }
                if (best <= reach) return best * GRID;
            }
        }

        /** Pools of a marsh, uneven and apart from each other, and the rills between them. */
        private List<Disc> pools() {
            List<Spot> left = new ArrayList<>(spots.stream().filter(spot -> !spot.link).toList());
            List<Disc> found = new ArrayList<>();
            List<Disc> middles = new ArrayList<>();
            double size = start.river ? 1.5 : 1;
            while (!left.isEmpty()) {
                // The first pool is the one the stream leaves.
                Spot spot = left.remove(middles.isEmpty() ? 0 : random.nextInt(left.size()));
                double r = size * (middles.isEmpty() ? 4.2 : 2.4 + 2.4 * random.nextDouble());
                double x = x(spot.a, spot.b);
                double z = z(spot.a, spot.b);
                if (middles.stream().anyMatch(other -> other.from(x, z) < other.r + r + 1.5)) continue;
                middles.add(new Disc(x, z, r, 0));
                found.add(new Disc(x, z, r, 0.3));
                double angle = random.nextDouble() * 2 * Math.PI;
                found.add(new Disc(x + Math.cos(angle) * r * 0.8, z + Math.sin(angle) * r * 0.8,
                        r * (0.55 + 0.25 * random.nextDouble()), 0.3));
                // A rill runs back the way the water came.
                Spot at = spot;
                while (at.parent >= 0) {
                    Spot next = spots.get(at.parent);
                    for (double t = 0; t < 1; t += 0.25) found.add(between(at, next, t, 1.15));
                    if (next.link) break;
                    at = next;
                }
            }
            return found.stream().distinct().toList();
        }

        /**
         * Finds where the ground beside the water stands highest and opens a cave there, out of which the water comes.
         * Without ground high enough for its roof there is none.
         */
        private void cave(List<Disc> discs, List<Disc> cave) {
            double best = level + 4;
            double fromX = 0, fromZ = 0;
            double[] wall = {0, 0};
            for (Spot spot : spots) {
                if (spot.link) continue;
                for (int[] side : SIDES) {
                    if (index.get(key(spot.a + side[0], spot.b + side[1])) >= 0) continue;
                    int near = floor(spot.a + side[0], spot.b + side[1]);
                    int far = floor(spot.a + 2 * side[0], spot.b + 2 * side[1]);
                    double height = Math.min(near, far) + 0.3 * Math.max(near, far) - 0.3 * level;
                    if (height <= best) continue;
                    best = height;
                    fromX = x(spot.a, spot.b);
                    fromZ = z(spot.a, spot.b);
                    wall[0] = side[0] * gridX - side[1] * gridZ;
                    wall[1] = side[0] * gridZ + side[1] * gridX;
                }
            }
            if (wall[0] == 0 && wall[1] == 0) return;
            double heading = Math.atan2(wall[1], wall[0]) + 0.5 * (random.nextDouble() - 0.5);
            double r = (start.river ? 3.6 : 2.5) + 0.6 * random.nextDouble();
            int length = (start.river ? 9 : 6) + random.nextInt(5);
            double x = fromX;
            double z = fromZ;
            int under = 0;
            for (int step = 0; step < length + 6; step++) {
                heading += 0.35 * (random.nextDouble() - 0.5);
                x += Math.cos(heading);
                z += Math.sin(heading);
                double px = x;
                double pz = z;
                double near = r + 4;
                boolean covered = terrain.floor((int) Math.floor(x), (int) Math.floor(z))
                        >= level + CAVE_HIGH + CAVE_ROOF + 1;
                boolean wet = discs.stream().anyMatch(disc -> disc.from(px, pz) < disc.r - 0.5);
                if (!covered && under > 0 || lower.stream().anyMatch(point -> point.from(px, pz) < point.r + near)
                        || taken.at((int) Math.floor(x), (int) Math.floor(z))) break;
                if (covered && !wet) under++;
                if (under > length) break;
                cave.add(new Disc(x, z, r, 0.25));
                if (under > 2) r = Math.max(1.4, r - 0.12);
            }
            if (under < 3) cave.clear();
        }
    }

    /** How high at least the ground lets a cave open in its middle. */
    private static final int CAVE_HIGH = 3;

    /** How high above the water a cave opens where its side is so far away, if the ground over it is high enough. */
    private static int arch(double inside) {
        return Math.clamp((int) Math.round(2.2 + 1.5 * inside), 2, 7);
    }

    /** How far a column lies from the open water, or into it where negative. */
    private double open(int x, int z) {
        return shore(x, z, 1);
    }

    /** The same with the fine part of the shore's bays and corners only so {@code ragged}. */
    private double shore(int x, int z, double ragged) {
        double px = x + 0.5;
        double pz = z + 0.5;
        double broad = WatercourseBanks.noise(seed ^ SHORE_SALT, x / 8.5, z / 8.5);
        double fine = ragged * 0.9 * WatercourseBanks.noise(seed ^ SHORE_SALT, x / 3.1, z / 3.1);
        // Bending the whole shape gives the shore its bays without cutting it into pieces.
        double inside = inside(discs, px + bend(x, z, 1, ragged), pz + bend(x, z, 2, ragged), broad, fine);
        if (inside < APART) {
            for (Disc point : lower) inside = Math.max(inside, APART + point.r - point.from(px, pz));
        }
        for (Disc link : links) {
            double from = link.from(px, pz) - link.r;
            // The channel stops at the step it runs to.
            if (from < inside && (lip == null || !lip.lower(x, z) || link.from(px, pz) > link.r + 6)) inside = from;
        }
        return inside;
    }

    private double bend(int x, int z, int way, double ragged) {
        return 2.6 * WatercourseBanks.noise((seed ^ SHORE_SALT) + way, x / 9.5, z / 9.5)
                + ragged * 1.1 * WatercourseBanks.noise((seed ^ SHORE_SALT) + way, x / 4.3, z / 4.3);
    }

    private static double inside(List<Disc> discs, double px, double pz, double broad, double fine) {
        double inside = Double.MAX_VALUE;
        for (Disc disc : discs) {
            double r = disc.ragged == 0 ? disc.r : disc.r * (1 + disc.ragged * broad) + fine;
            inside = Math.min(inside, disc.from(px, pz) - r);
        }
        return inside;
    }

    private double cave(int x, int z) {
        if (cave.isEmpty()) return Double.MAX_VALUE;
        return inside(cave, x + 0.5, z + 0.5, WatercourseBanks.noise(seed ^ DEPTH_SALT, x / 4.0, z / 4.0), 0);
    }

    /** How far a column lies from this water and its cave, or into them where negative; huge beyond the banks. */
    double inside(int x, int z) {
        return inside(x, z, bank);
    }

    /**
     * Draws the lower water of the course in again where it was widened too close to this water.
     *
     * @param plain half the width it has at each path point without that
     */
    void keepClear(float[] xs, float[] zs, float[] plain, float[] half) {
        for (int i = 0; i < half.length; i++) {
            if (half[i] > plain[i]) half[i] = (float) Math.max(plain[i], Math.min(half[i], room(xs[i], zs[i])));
        }
    }

    /** How far lower water may reach from a place without coming too close to this water. */
    double room(double x, double z) {
        return inside((int) Math.floor(x), (int) Math.floor(z), 2 * bank) - APART;
    }

    /** The same for a column that may lie as far out as deep cuts reach. */
    double around(int x, int z) {
        return inside(x, z, bank + WatercourseShape.BEYOND);
    }

    /** How far it lies from the open water alone, as the hill over the cave keeps its height. */
    double open(int x, int z, int reach) {
        if (x < minX || x > maxX || z < minZ || z > maxZ) return Double.MAX_VALUE;
        double open = open(x, z);
        return open <= reach ? open : Double.MAX_VALUE;
    }

    private double inside(int x, int z, int reach) {
        if (x < minX || x > maxX || z < minZ || z > maxZ) return Double.MAX_VALUE;
        double inside = Math.min(open(x, z), cave(x, z));
        return inside <= reach ? inside : Double.MAX_VALUE;
    }

    boolean reaches(int minX, int minZ, int maxX, int maxZ) {
        return this.minX <= maxX && minX <= this.maxX && this.minZ <= maxZ && minZ <= this.maxZ;
    }

    /** What this water makes of a column it is nearest to. */
    Column column(int x, int z, WatercourseTheme theme, long course) {
        double open = open(x, z);
        double cave = cave(x, z);
        if (open <= 0) {
            // A short slope along the shore, then a broad bed that lies a little deeper far out.
            double off = -shore(x, z, 0);
            double far = WatercourseBanks.fade(Math.clamp((off - 5) / 14, 0.0, 1.0));
            double middle = Math.min(deepest, 3 + (deepest - 3) * 0.4 * far) + 0.5
                    + 0.8 * WatercourseFloor.soft(seed ^ DEPTH_SALT + 1, x, z);
            int depth = open > -1 ? 1 : Math.clamp((int) Math.floor(Math.min(1.5 + off * shelving, middle)), 1, deepest + 1);
            return Column.water(level, level - depth, theme, true, course);
        }
        double ease = WatercourseBanks.ease(open, bank + WatercourseShape.BEYOND);
        if (cave <= 0) {
            return new Column(Kind.WATER, level, level - (cave > -1 ? 1 : 2), open, ease, level + arch(-cave), level, 0,
                    Integer.MIN_VALUE, 0, 0, theme, false, course);
        }
        double roof = level + roof(cave, open);
        return Column.bank(level, open, ease, level, roof, 0, theme, course)
                .between(roof - WatercourseBanks.dyke(open), roof);
    }

    /**
     * How high ground on a bank of the course may stand because it lies beside the cave of its spring, so that rock goes
     * on evenly from the banks of the spring to those further down, or a height below all ground where it doesn't.
     *
     * @param water  the water the bank belongs to
     * @param excess how far that lies from it
     */
    double beside(int x, int z, int water, double excess) {
        if (x < minX || x > maxX || z < minZ || z > maxZ) return Integer.MIN_VALUE;
        double cave = cave(x, z);
        double roof = roof(cave, excess);
        if (roof <= 0) return Integer.MIN_VALUE;
        double most = cave < 2 ? Double.MAX_VALUE : WatercourseBanks.shore(water, excess);
        return Math.min(level + roof, most);
    }

    /** How far above the water the rock beside a cave has to stand to hold its roof. It eases off further out. */
    private static double roof(double cave, double excess) {
        double roof = Math.max(0, arch(0) + WatercourseBanks.CAVE_COVER - COVER_SLOPE * cave);
        // Beside its mouth that rock steps back from the shore.
        return Math.min(roof, Math.max(cave < 2 ? MOUTH : 0, excess));
    }

    /** How high the rock right beside a cave's mouth stands, as high as the cave opens there. */
    private static final double MOUTH = 5;
    /** How fast the rock that covers a cave comes down beside it, in blocks for each one away. */
    private static final double COVER_SLOPE = 1.2;

    /** Whether another shape of the same course came out the same, for the debug command. */
    static boolean same(SourceWater a, SourceWater b) {
        if (a == null || b == null) return a == b;
        return a.form == b.form && a.level == b.level && a.area == b.area && a.discs.equals(b.discs)
                && a.links.equals(b.links) && a.cave.equals(b.cave);
    }
}
