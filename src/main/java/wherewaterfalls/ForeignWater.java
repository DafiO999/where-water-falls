package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import wherewaterfalls.RiverReader.Land;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntPredicate;

/**
 * Leads waters that lie close to each other together: a short channel, a level inlet or a small fall from the higher
 * into the lower one. The terrain noise tells nothing of lakes and rivers other mods and data packs place, so this reads
 * the finished land and knows water only by its blocks and heights, whoever made it.
 *
 * <p>Where another mod draws all the rivers, any two waters may be led together. Otherwise only this mod's own courses
 * and water that is neither theirs nor the land's.
 *
 * @see SharedLand
 */
final class ForeignWater {
    private ForeignWater() {}

    /** Whose water a column holds. */
    enum Owner { OURS, LAND, OTHER }

    interface Owners {
        Owner of(int x, int z);
    }

    /** The longest and shortest way over dry land between two waters. */
    private static final int REACH = 40;
    private static final int LEAST_WAY = 3;
    /** How deep a channel may cut through the ground, and how far its water may come down altogether. */
    private static final int CUT = 5;
    private static final int MOST_DROP = 36;
    /** Fewer columns of water than this are a puddle, unless they go on beyond the land that was read. */
    private static final int LEAST_BODY = 24;
    /** Path points a channel starts in the upper water and ends in the lower one, wanted and at the least. */
    private static final int LEAD = 7;
    private static final int LEAST_LEAD = 4;
    private static final int TAIL = 11;
    private static final int LEAST_TAIL = 5;
    /** How much wider a channel opens at either shore, and how much of that is left a point further. */
    private static final float FLARE = 1.6F;
    private static final float NARROWS = 0.35F;
    /** Of the places where one of this mod's courses could be led together with other water, the share where it is. */
    private static final double CHANCE = 0.75;
    private static final long SALT = 0x466F726569676E57L;
    /** Columns looked at to tell whose a body of water is. */
    private static final int SAMPLES = 48;
    /** Columns of unknown water that make a chunk worth a closer look. */
    private static final int NOTABLE = 8;
    /** How far beyond the edge of a course's planned water its ragged shore may lie. */
    private static final double SHORE = 1.5;

    private static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DZ = {0, 0, 1, -1, 1, -1, 1, -1};

    /** Chunks looked at for water of others, and squares searched for ways, and the time they took. */
    static final WatercoursePlanner.Stats CHUNKS = new WatercoursePlanner.Stats();
    static final WatercoursePlanner.Stats SQUARES = new WatercoursePlanner.Stats();

    /** Tells this mod's water and the land's own from any other in a piece of land. Reads only plans, so any thread may ask. */
    static Owners owners(WatercoursePlanner planner, WeepingWalls walls, int minX, int minZ, int maxX, int maxZ) {
        List<WatercourseShape> shapes = planner.shapesTouching(minX, minZ, maxX, maxZ);
        WatercourseTerrain terrain = planner.terrain();
        return (x, z) -> {
            for (WatercourseShape shape : shapes) {
                WatercourseShape.Probe probe = shape.nearest(x, z);
                if (probe != null && probe.inside() <= SHORE) return Owner.OURS;
            }
            if (terrain.water(x, z)) return Owner.LAND;
            // What trickles down a weeping wall is no water to lead anywhere.
            if (walls.covers(x, z, x, z)) return Owner.LAND;
            return WatercourseFeature.classify(shapes, terrain, x, z).wet() ? Owner.OURS : Owner.OTHER;
        };
    }

    /** Whether a chunk holds enough water above the sea to ask whose it is. */
    static boolean wet(int[] water, int sea) {
        int wet = 0;
        for (int surface : water) if (surface > sea) wet++;
        return wet >= NOTABLE;
    }

    /** Whether some of a chunk's water is neither the land's nor this mod's. May plan courses, so not for the server's own thread. */
    static boolean notable(WatercoursePlanner planner, WeepingWalls walls, int x0, int z0, int[] water, int sea) {
        long start = System.nanoTime();
        Owners owners = owners(planner, walls, x0, z0, x0 + 15, z0 + 15);
        int other = 0;
        // One column in four tells enough.
        for (int x = 0; x < 16; x += 2) {
            for (int z = 0; z < 16; z += 2) if (water[z * 16 + x] > sea && owners.of(x0 + x, z0 + z) == Owner.OTHER) other++;
        }
        CHUNKS.add(System.nanoTime() - start);
        return other * 4 >= NOTABLE;
    }

    /**
     * Finds where the waters of a square of land could be led together, the best first.
     *
     * @param owners whose water is whose, or null where any two may be led together
     * @param notes  takes why others are not, for the debug command, or is null
     */
    static List<RiverSites.Site> ways(Land land, int x0, int z0, int size, long seed, Settings settings, Owners owners, List<String> notes) {
        int n = land.size();
        int[] water = land.water();
        int[] body = new int[n * n];
        Set<Long> touching = new HashSet<>();
        boolean[] open = bodies(land, body, touching);
        Owner[] owner = owners == null ? null : whose(land, body, open, owners);
        if (owner != null && !Arrays.asList(owner).contains(Owner.OTHER)) return List.of();
        if (owner != null && notes != null) notes.add("Waters: " + Arrays.stream(owner).filter(some -> some != Owner.LAND).toList());

        // The shores of each water, and from there down over the land to the others around it.
        List<List<Integer>> shores = new ArrayList<>();
        for (int i = 0; i < open.length; i++) shores.add(new ArrayList<>());
        for (int i = 0; i < n * n; i++) {
            if (water[i] == RiverReader.DRY || water[i] <= land.sea() || !open[body[i]]) continue;
            if (owner != null && owner[body[i]] == Owner.LAND) continue;
            for (int side = 0; side < 4; side++) {
                int to = step(i, side, n);
                if (to < 0 || water[to] != RiverReader.DRY) continue;
                shores.get(body[i]).add(i);
                break;
            }
        }
        Map<Long, Way> best = new HashMap<>();
        Reach reach = new Reach(n * n);
        for (int from = 0; from < open.length; from++) {
            int own = from;
            reach.from(shores.get(from), land, body, other -> open[other] && !touching.contains(pair(own, other)) && wanted(owner, own, other),
                    // One way between two waters is enough, whichever of them it starts from.
                    way -> best.merge(pair(own, body[way.to()]), way, (one, two) -> two.cost < one.cost ? two : one));
        }
        List<Way> ways = new ArrayList<>(best.values());
        ways.sort(Comparator.comparingDouble((Way way) -> way.cost - 0.6 * way.drop(water)).thenComparingInt(Way::to));
        float[] shore = RiverReader.shore(land);
        List<RiverSites.Site> found = new ArrayList<>();
        for (Way way : ways) {
            int x = land.x0() + way.to() % n;
            int z = land.z0() + way.to() / n;
            double draw = new java.util.SplittableRandom(WatercoursePlanner.mix(seed ^ SALT, x, z)).nextDouble();
            boolean kept = owner == null || draw < CHANCE * settings.share(Setting.FOREIGN_WATER_COMMON);
            RiverSites.Site site = kept ? site(land, way, shore, draw) : null;
            if (site == null && notes != null) notes.add(x + " " + z + " way over: " + (kept ? "too little water at an end" : "not drawn"));
            // Each belongs to the square its first drop lies in.
            if (site != null && site.x() >= x0 && site.x() < x0 + size && site.z() >= z0 && site.z() < z0 + size) found.add(site);
        }
        return found;
    }

    /**
     * A way over dry land.
     *
     * @param path   its columns, from the shore it leaves to the one it comes to
     * @param levels how high its water may stand in each
     */
    private record Way(List<Integer> path, List<Integer> levels, double cost) {
        int to() {
            return path.getLast();
        }

        int drop(int[] water) {
            return water[path.getFirst()] - water[to()];
        }
    }

    /** The search for the ways from one water to others, its arrays used again for each. */
    private static final class Reach {
        private record Visit(int at, double cost) {}

        final double[] cost;
        final int[] before;
        final int[] level;
        final float[] length;
        final IntArrayList touched = new IntArrayList();

        Reach(int columns) {
            cost = new double[columns];
            before = new int[columns];
            level = new int[columns];
            length = new float[columns];
            Arrays.fill(cost, Double.MAX_VALUE);
        }

        void from(List<Integer> shore, Land land, int[] body, IntPredicate wanted, Consumer<Way> found) {
            if (shore.isEmpty()) return;
            int n = land.size();
            int[] water = land.water();
            for (int at : touched) cost[at] = Double.MAX_VALUE;
            touched.clear();
            PriorityQueue<Visit> queue = new PriorityQueue<>(Comparator.comparingDouble(Visit::cost).thenComparingInt(Visit::at));
            for (int at : shore) {
                cost[at] = 0;
                before[at] = -1;
                level[at] = water[at];
                length[at] = 0;
                touched.add(at);
                queue.add(new Visit(at, 0));
            }
            Set<Integer> reached = new HashSet<>();
            while (!queue.isEmpty()) {
                Visit visit = queue.poll();
                int at = visit.at;
                if (visit.cost > cost[at]) continue;
                for (int side = 0; side < 8; side++) {
                    int to = step(at, side, n);
                    if (to < 0) continue;
                    float far = length[at] + (side < 4 ? 1 : 1.4142F);
                    if (far > REACH) continue;
                    if (water[to] != RiverReader.DRY) {
                        if (before[at] < 0 || far < LEAST_WAY || water[to] > level[at] || reached.contains(body[to]) || !wanted.test(body[to])) continue;
                        Way way = way(at, to, visit.cost);
                        if (way.drop(water) > MOST_DROP) continue;
                        reached.add(body[to]);
                        found.accept(way);
                        continue;
                    }
                    int ground = land.ground()[to];
                    int cut = Math.max(0, ground - level[at]);
                    if (cut > CUT) continue;
                    double more = visit.cost + (far - length[at]) * (ground < level[at] ? 0.8 : 1) + 0.5 * cut * cut;
                    if (more >= cost[to]) continue;
                    if (cost[to] == Double.MAX_VALUE) touched.add(to);
                    cost[to] = more;
                    before[to] = at;
                    level[to] = Math.min(level[at], ground);
                    length[to] = far;
                    queue.add(new Visit(to, more));
                }
            }
        }

        private Way way(int last, int to, double cost) {
            List<Integer> path = new ArrayList<>();
            List<Integer> levels = new ArrayList<>();
            for (int at = last; at >= 0; at = before[at]) {
                path.add(at);
                levels.add(level[at]);
            }
            Collections.reverse(path);
            Collections.reverse(levels);
            path.add(to);
            return new Way(path, levels, cost);
        }
    }

    private static boolean wanted(Owner[] owner, int a, int b) {
        return owner == null || owner[a] == Owner.OURS && owner[b] == Owner.OTHER || owner[a] == Owner.OTHER && owner[b] == Owner.OURS;
    }

    private static long pair(int a, int b) {
        return (long) Math.min(a, b) << 32 | Math.max(a, b);
    }

    private static int step(int at, int side, int n) {
        int x = at % n + DX[side];
        int z = at / n + DZ[side];
        return x < 0 || x >= n || z < 0 || z >= n ? -1 : z * n + x;
    }

    /**
     * Numbers the bodies of water of a piece of land, those at the level of the sea apart from what runs into them.
     *
     * @param touching takes the pairs of them that run into each other already
     * @return for each body, whether it is more than a puddle
     */
    private static boolean[] bodies(Land land, int[] body, Set<Long> touching) {
        int n = land.size();
        int[] water = land.water();
        List<Integer> sizes = new ArrayList<>(List.of(0));
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int start = 0; start < n * n; start++) {
            if (body[start] != 0 || water[start] == RiverReader.DRY) continue;
            boolean sea = water[start] <= land.sea();
            int mark = sizes.size();
            int columns = 0;
            body[start] = mark;
            queue.add(start);
            while (!queue.isEmpty()) {
                int at = queue.poll();
                int x = at % n;
                int z = at / n;
                columns += Math.min(Math.min(x, z), Math.min(n - 1 - x, n - 1 - z)) == 0 ? LEAST_BODY : 1;
                for (int side = 0; side < 8; side++) {
                    int to = step(at, side, n);
                    if (to < 0 || water[to] == RiverReader.DRY) continue;
                    if (water[to] <= land.sea() != sea) {
                        if (body[to] != 0) touching.add(pair(body[to], mark));
                    } else if (body[to] == 0) {
                        body[to] = mark;
                        queue.add(to);
                    }
                }
            }
            sizes.add(columns);
        }
        boolean[] open = new boolean[sizes.size()];
        for (int i = 1; i < open.length; i++) open[i] = sizes.get(i) >= LEAST_BODY;
        return open;
    }

    /** Whose each body of water is: this mod's where any of it is, and the land's where most of it is. */
    private static Owner[] whose(Land land, int[] body, boolean[] open, Owners owners) {
        int n = land.size();
        int[] columns = new int[open.length];
        for (int at : body) columns[at]++;
        Owner[] owner = new Owner[open.length];
        int[] seen = new int[open.length];
        int[] natural = new int[open.length];
        int[] looked = new int[open.length];
        Arrays.fill(owner, Owner.LAND);
        for (int i = 0; i < body.length; i++) {
            int at = body[i];
            // What lies at the level of the sea is the land's.
            if (at == 0 || land.water()[i] <= land.sea() || !open[at] || owner[at] == Owner.OURS || seen[at]++ % Math.max(1, columns[at] / SAMPLES) != 0) continue;
            looked[at]++;
            switch (owners.of(land.x0() + i % n, land.z0() + i / n)) {
                case OURS -> owner[at] = Owner.OURS;
                case LAND -> natural[at]++;
                case OTHER -> {
                }
            }
        }
        for (int at = 1; at < open.length; at++) {
            if (owner[at] != Owner.OURS && looked[at] > 0 && 2 * natural[at] < looked[at]) owner[at] = Owner.OTHER;
        }
        return owner;
    }

    /** The channel along a way, from out in the upper water to out in the lower one, or null where either is too small for it. */
    private static RiverSites.Site site(Land land, Way way, float[] shore, double draw) {
        List<Integer> path = new ArrayList<>(way.path.subList(0, way.path.size() - 1));
        int dry = path.size() - 1;
        Collections.reverse(path);
        int lead = out(land, path, shore, LEAD);
        Collections.reverse(path);
        path.add(way.to());
        int tail = out(land, path, shore, TAIL);
        if (lead < LEAST_LEAD || tail < LEAST_TAIL) return null;
        int[] water = land.water().clone();
        for (int i = 1; i <= dry; i++) water[way.path.get(i)] = way.levels.get(i);
        RiverReader.Stem stem = RiverReader.stem(new Land(land.x0(), land.z0(), land.size(), water, land.ground(), land.sea()),
                path, path.size(), shore);
        if (stem == null) return null;
        int count = stem.length();
        int first = 1;
        while (first < count && stem.level()[first] == stem.level()[first - 1]) first++;
        int last = count - 1;
        while (last > 0 && stem.level()[last] == stem.level()[last - 1]) last--;
        // Level water just goes across.
        if (first == count) first = last = count / 2;
        if (first < LEAST_LEAD || count - last < LEAST_TAIL) return null;
        int drop = stem.level()[0] - stem.level()[count - 1];
        float width = 1.4F + 0.9F * (float) draw + (drop >= 14 ? 0.5F : 0);
        for (int i = 0; i < count; i++) {
            // The channel opens towards both waters, as streams do where they meet.
            int away = Math.min(Math.abs(i - lead), Math.abs(i - (count - tail)));
            stem.half()[i] = width + Math.max(0, FLARE - NARROWS * away);
        }
        return new RiverSites.Site(stem, 0, first, last, count);
    }

    /** Leads a path that ends in a column of water further out into it, and returns how many of its columns lie there. */
    private static int out(Land land, List<Integer> path, float[] shore, int most) {
        int n = land.size();
        int surface = land.water()[path.getLast()];
        Set<Integer> seen = new HashSet<>(path);
        int run = 1;
        for (; run < most; run++) {
            int at = path.getLast();
            int back = path.get(Math.max(0, path.size() - 8));
            int best = -1;
            double furthest = -1;
            for (int side = 0; side < 8; side++) {
                int to = step(at, side, n);
                if (to < 0 || land.water()[to] != surface || seen.contains(to)) continue;
                double worth = Math.min(shore[to], 6) + Math.hypot(to % n - back % n, to / n - back / n);
                if (worth > furthest) {
                    furthest = worth;
                    best = to;
                }
            }
            if (best < 0) break;
            seen.add(best);
            path.add(best);
        }
        return run;
    }
}
