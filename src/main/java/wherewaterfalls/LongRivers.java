package wherewaterfalls;

import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.Watercourse.Source;
import wherewaterfalls.Watercourse.SourceType;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Rivers that cross two to four thousand blocks of land and then go under it. They have a grid of their own, much wider
 * than that of other rivers, with one of them at most in each square and all of it, its cave too, inside that square. They
 * depend on nothing but the land, and everything else gives way to them or flows into them.
 *
 * <p>A long river is worth its length only if it still has height to lose far down its way, so it is looked for the other
 * way round from other rivers: not the cheapest way down, but one that keeps its height as long as the land lets it, over
 * high country and through gaps in the hills. That way is found on a wide lattice first and on the usual one along it.
 * It ends where it falls into a great open hole, and runs on below as a cave river.
 */
final class LongRivers {
    /** Size of the squares that hold one long river at most: ten cells of the underground rivers. */
    static final int SQUARE = 10 * UndergroundPlanner.CELL;
    /** Long rivers are filed among the regions of other rivers, this far away from all of those. */
    private static final int CELLS = 1 << 26;
    /** How far a river and its cave stay inside their square. */
    static final int EDGE = 128;
    static final int LEAST_LENGTH = 2000;
    /** What the search goes to, before the river gets its bends, and the longest with them. */
    static final int MOST_LENGTH = 3400;
    static final int LONGEST = 4000;
    static final int LEAST_DROP = 34;

    /** The wide lattice. */
    private static final int WIDE = 32;
    private static final int SIDE = SQUARE / WIDE;
    /** Points of it between those looked at for a source, how many sources are tried, and how far apart they lie. */
    private static final int TOPS = 4;
    private static final int SOURCES = 18;
    private static final int SOURCES_APART = 11;
    /** Height above the sea a source needs, and the highest place one may lie at. */
    private static final int SOURCE_HEIGHT = 33;
    private static final int HIGHEST = 120;
    /** The deepest cut through a rise. */
    private static final int WIDE_CUT = 20;
    /** What a block of height costs to lose, and what low country costs more than high. */
    private static final double KEEP = 60;
    private static final double LOW_COST = 3;
    private static final double SWING_COST = 1.6;
    private static final int SWING_SCALE = 260;
    /** How often a way is looked for again with what the land between its points turned out to be. */
    private static final int CLOSER = 24;
    /** The share of a river's length that may lie right above the sea, and how good a way ends the search. */
    private static final double FLAT = 0.6;
    private static final double GOOD = 230;

    /** The usual lattice, how far from the wide way it may wander, and how deep it may cut. */
    private static final int FINE = WatercoursePlanner.STEP;
    private static final int CORRIDOR = 40;
    private static final int FINE_CUT = 20;
    private static final double FINE_KEEP = 14;

    private static final long SALT = 0x4C6F6E6752697665L;
    private static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] DZ = {0, 1, 1, 1, 0, -1, -1, -1};

    private LongRivers() {}

    // --- its grid ---

    /** The cell a long river is filed under among the rivers. */
    static Cell cell(int squareX, int squareZ) {
        return new Cell(squareX + CELLS, squareZ + CELLS, true);
    }

    static boolean is(Cell cell) {
        return cell.region() && far(cell.x()) && far(cell.z());
    }

    /** The rivers out of great lakes lie as far away, but only one way, and second arms of rivers further still. */
    private static boolean far(int cell) {
        return cell >= CELLS / 2 && cell < 2 * CELLS;
    }

    static int squareX(Cell cell) {
        return cell.x() - CELLS;
    }

    static int squareZ(Cell cell) {
        return cell.z() - CELLS;
    }

    /** Adds the cells of the long rivers that may come into a block area. */
    static void touching(int minX, int minZ, int maxX, int maxZ, List<Cell> found) {
        for (int x = Math.floorDiv(minX, SQUARE); x <= Math.floorDiv(maxX, SQUARE); x++) {
            for (int z = Math.floorDiv(minZ, SQUARE); z <= Math.floorDiv(maxZ, SQUARE); z++) found.add(cell(x, z));
        }
    }

    /**
     * A long river: its course, the hole it ends in and the river that runs on below, which holds several cells of the
     * underground rivers for itself.
     */
    record River(WatercoursePlanner.Raw raw, Swallow swallow, UndergroundRiver cave, Set<Long> cells) {
        boolean holds(int cellX, int cellZ) {
            return cells.contains(WatercourseTerrain.key(cellX, cellZ));
        }
    }

    /** The cells of the underground rivers that a cave comes into. */
    static Set<Long> cells(UndergroundRiver cave) {
        var cells = new LongOpenHashSet();
        for (int i = 0; i < cave.points.size(); i++) cells(cave.points.x[i], cave.points.z[i], cave.points.wall[i] + 14, cells);
        for (var hall : cave.halls) cells(hall.x(), hall.z(), hall.rim().reach() + 14, cells);
        // Its ways in keep to the cells of the halls they lead to.
        return Set.copyOf(cells);
    }

    private static void cells(double x, double z, double reach, Set<Long> cells) {
        for (int side = 0; side < 4; side++) {
            cells.add(WatercourseTerrain.key(Math.floorDiv((int) Math.floor(x + (side % 2 == 0 ? -reach : reach)), UndergroundPlanner.CELL),
                    Math.floorDiv((int) Math.floor(z + (side < 2 ? -reach : reach)), UndergroundPlanner.CELL)));
        }
    }

    // --- its way ---

    /** A way over the land, and how good a river it would make. */
    record Way(Source source, List<Node> nodes, double score) {
        /** How far the finished river, its lakes, banks and hole may lie from the way it was found by, with room to spare. */
        private static final int STRAY = 320;

        /** Whether a river along this way may come into a block area. */
        boolean comes(int minX, int minZ, int maxX, int maxZ) {
            for (Node node : nodes) {
                if (node.x() >= minX - STRAY && node.x() <= maxX + STRAY && node.z() >= minZ - STRAY && node.z() <= maxZ + STRAY) return true;
            }
            return false;
        }
    }

    /** A place on a way that is still being looked for, with the best way to it so far. */
    private static final class Visit {
        final int x;
        final int z;
        final int ground;
        final int level;
        final double cost;
        final double length;
        /** Blocks of the way that lie low, and the height above its end summed up along it. */
        final double low;
        final double held;
        /** Drops worth seeing, and lattice steps since the last. */
        final int falls;
        final int since;
        final int start;
        final Visit parent;

        Visit(int x, int z, int ground, int level, double cost, double length, double low, double held, int falls, int since,
              int start, Visit parent) {
            this.x = x;
            this.z = z;
            this.ground = ground;
            this.level = level;
            this.cost = cost;
            this.length = length;
            this.low = low;
            this.held = held;
            this.falls = falls;
            this.since = since;
            this.start = start;
            this.parent = parent;
        }

        List<Node> path() {
            List<Node> path = new ArrayList<>();
            for (Visit visit = this; visit != null; visit = visit.parent) {
                path.add(new Node(visit.x, visit.z, visit.ground, visit.level));
            }
            Collections.reverse(path);
            return path;
        }

        /** Long rivers that lose their height late and in many falls are the best ones. */
        double score() {
            int drop = start - level;
            double share = drop <= 0 ? 0 : Math.max(0, held / Math.max(1, length) - level) / drop;
            return Math.min(length, 3000) / 30 + Math.min(80, drop) * 0.8
                    + 180 * Math.min(0.5, share) * Math.min(1, drop / 50.0) + Math.min(falls, 7) * 8;
        }
    }

    /** The land of a square on the wide lattice, read where it is asked for. */
    private static final class Land {
        private static final int WET = Integer.MIN_VALUE + 1;
        private static final int UNREAD = Integer.MIN_VALUE;
        final WatercourseTerrain terrain;
        final int x0;
        final int z0;
        private final int[] ground = new int[SIDE * SIDE];

        Land(WatercourseTerrain terrain, int squareX, int squareZ) {
            this.terrain = terrain;
            x0 = squareX * SQUARE;
            z0 = squareZ * SQUARE;
            Arrays.fill(ground, UNREAD);
        }

        private final boolean[] exact = new boolean[SIDE * SIDE];
        /** Places something is built too close to for a river to end there. */
        private final boolean[] built = new boolean[SIDE * SIDE];

        /** About the height of the land, or {@link #WET} where water stands; exactly so once it was {@link #read}. */
        int at(int i, int j) {
            int known = ground[i * SIDE + j];
            if (known != UNREAD) return known;
            int about = terrain.about(x0 + i * WIDE, z0 + j * WIDE);
            return ground[i * SIDE + j] = about < terrain.seaLevel() - 1 ? WET : about;
        }

        private int read(int i, int j) {
            int at = i * SIDE + j;
            if (exact[at]) return ground[at];
            exact[at] = true;
            int x = x0 + i * WIDE;
            int z = z0 + j * WIDE;
            return ground[at] = terrain.water(x, z) ? WET : terrain.floor(x, z);
        }

        /** The lowest and highest ground read between two neighbouring points, or null where water lies there. */
        private final Long2ObjectOpenHashMap<int[]> between = new Long2ObjectOpenHashMap<>();
        private static final int[] BARRED = {0, 0};

        private static long edge(int i, int j, int a, int b) {
            int one = i * SIDE + j;
            int two = a * SIDE + b;
            return WatercourseTerrain.key(Math.min(one, two), Math.max(one, two));
        }

        int[] known(int i, int j, int a, int b) {
            return between.get(edge(i, j, a, b));
        }

        /** Reads the land along a way, and tells whether it is as the way took it to be. */
        boolean confirms(List<Node> way) {
            boolean confirmed = true;
            for (int n = 0; n < way.size(); n++) {
                Node node = way.get(n);
                int ground = read(node.x(), node.z());
                confirmed &= ground >= Math.max(terrain.seaLevel(), node.level() - 1)
                        && (n == 0 || ground <= way.get(n - 1).level() + WIDE_CUT);
            }
            Node end = way.getLast();
            for (int d = 0; d < 8; d++) read(end.x() + DX[d], end.z() + DZ[d]);
            confirmed &= ends(this, end.x(), end.z(), end.level());
            if (confirmed && (terrain.nearVillage(x0 + end.x() * WIDE, z0 + end.z() * WIDE)
                    || terrain.nearBuilding(x0 + end.x() * WIDE, z0 + end.z() * WIDE, 4))) {
                built[end.x() * SIDE + end.z()] = true;
                confirmed = false;
            }
            for (int n = 1; n < way.size(); n++) {
                Node from = way.get(n - 1);
                Node to = way.get(n);
                long edge = edge(from.x(), from.z(), to.x(), to.z());
                if (between.containsKey(edge)) continue;
                int low = Math.min(read(from.x(), from.z()), read(to.x(), to.z()));
                int high = Math.max(read(from.x(), from.z()), read(to.x(), to.z()));
                boolean wet = false;
                for (int t = 1; t < WIDE / FINE; t++) {
                    int x = x0 + from.x() * WIDE + (to.x() - from.x()) * FINE * t;
                    int z = z0 + from.z() * WIDE + (to.z() - from.z()) * FINE * t;
                    int floor = terrain.floor(x, z);
                    wet |= terrain.water(x, z) || floor < terrain.seaLevel() || terrain.nearVillage(x, z);
                    low = Math.min(low, floor);
                    high = Math.max(high, floor);
                }
                between.put(edge, wet ? BARRED : new int[]{low, high});
                confirmed &= !wet && low >= to.level() - 1 && high <= from.level() + WIDE_CUT;
            }
            return confirmed;
        }

        boolean dry(int i, int j) {
            if (at(i, j) < terrain.seaLevel()) return false;
            return at(i + 1, j) != WET && at(i - 1, j) != WET && at(i, j + 1) != WET && at(i, j - 1) != WET;
        }
    }

    /** What water could start from at a place, or null. */
    interface Springs {
        Source at(WatercourseTerrain terrain, int x, int z);
    }

    /** The best ways through a square, one from each of some sources, best first. */
    static List<Way> ways(WatercourseTerrain terrain, int squareX, int squareZ, Springs springs) {
        Land land = new Land(terrain, squareX, squareZ);
        int margin = EDGE / WIDE;
        List<int[]> tops = new ArrayList<>();
        for (int i = margin + 2; i < SIDE - margin - 2; i += TOPS) {
            for (int j = margin + 2; j < SIDE - margin - 2; j += TOPS) {
                int height = land.at(i, j);
                if (height != Land.WET && height >= terrain.seaLevel() + SOURCE_HEIGHT
                        && height <= terrain.seaLevel() + HIGHEST) tops.add(new int[]{i, j, height});
            }
        }
        tops.sort(Comparator.<int[]>comparingInt(top -> -top[2]).thenComparingInt(top -> top[0]).thenComparingInt(top -> top[1]));
        List<int[]> picked = new ArrayList<>();
        for (int[] top : tops) {
            if (picked.size() == SOURCES) break;
            if (picked.stream().allMatch(other -> Math.hypot(other[0] - top[0], other[1] - top[1]) >= SOURCES_APART)) picked.add(top);
        }
        List<Way> found = new ArrayList<>();
        for (int[] top : picked) {
            Source source = springs.at(terrain, land.x0 + top[0] * WIDE, land.z0 + top[1] * WIDE);
            if (source == null || source.type() == SourceType.OVERFLOW) continue;
            Visit end = null;
            for (int i = 0; i < CLOSER; i++) {
                end = spread(land, top, source.y());
                if (end == null || land.confirms(end.path())) break;
                if (i == CLOSER - 1) end = null;
            }
            if (end == null) continue;
            // From the lattice back to the world.
            List<Node> nodes = end.path().stream().map(node -> new Node(land.x0 + node.x() * WIDE, land.z0 + node.z() * WIDE,
                    node.ground(), node.level())).toList();
            found.add(new Way(source, nodes, end.score()));
            if (end.score() > GOOD) break;
        }
        found.sort(Comparator.comparingDouble(way -> -way.score));
        return found;
    }

    /** Follows the land from a source to everywhere it leads, and returns the end of the best river among all those ways. */
    private static Visit spread(Land land, int[] from, int level) {
        WatercourseTerrain terrain = land.terrain;
        long salt = WatercoursePlanner.mix(terrain.seed() ^ SALT, land.x0 + from[0], land.z0 + from[1]);
        int margin = EDGE / WIDE;
        int sea = terrain.seaLevel();
        var open = new PriorityQueue<Visit>(Comparator.<Visit>comparingDouble(visit -> visit.cost)
                .thenComparingInt(visit -> visit.x).thenComparingInt(visit -> visit.z));
        boolean[] settled = new boolean[SIDE * SIDE];
        open.add(new Visit(from[0], from[1], from[2], level, 0, 0, 0, 0, 0, 0, level, null));
        Visit best = null;
        double most = 0;
        int longest = Math.min(MOST_LENGTH, terrain.settings().get(Setting.LONG_RIVERS_LENGTH));
        while (!open.isEmpty()) {
            Visit at = open.poll();
            if (settled[at.x * SIDE + at.z]) continue;
            settled[at.x * SIDE + at.z] = true;
            if (at.length >= LEAST_LENGTH && at.low <= FLAT * at.length && at.start - at.level >= LEAST_DROP) {
                double score = at.score();
                if (score > most && ends(land, at.x, at.z, at.level)) {
                    most = score;
                    best = at;
                }
            }
            for (int d = 0; d < 8; d++) {
                int i = at.x + DX[d];
                int j = at.z + DZ[d];
                if (i < margin || j < margin || i >= SIDE - margin || j >= SIDE - margin || settled[i * SIDE + j]) continue;
                double distance = d % 2 == 1 ? WIDE * Math.sqrt(2) : WIDE;
                if (at.length + distance > longest || !land.dry(i, j)) continue;
                int ground = land.at(i, j);
                int[] known = land.known(at.x, at.z, i, j);
                if (known == Land.BARRED) continue;
                int cut = Math.max(0, (known == null ? ground : known[1]) - at.level);
                if (cut > WIDE_CUT) continue;
                // It never comes down to the sea itself; ground that low is built up beside it.
                int now = Math.min(at.level, Math.max(sea + 1, known == null ? ground : known[0]));
                double high = Math.clamp((now - sea - 3) / 40.0, 0.0, 1.0);
                double swing = 0.5 + 0.5 * WatercourseBanks.noise(salt, i * WIDE / (double) SWING_SCALE, j * WIDE / (double) SWING_SCALE);
                double cost = distance * (1 + LOW_COST * (1 - high) + SWING_COST * swing) + cut * cut * 0.5 + (at.level - now) * KEEP;
                boolean falls = at.level - now >= 5;
                boolean counts = falls && (at.since > 6 || at.falls == 0);
                open.add(new Visit(i, j, ground, now, at.cost + cost, at.length + distance, at.low + (now <= sea + 2 ? distance : 0),
                        at.held + at.level * distance, at.falls + (counts ? 1 : 0), falls ? 0 : at.since + 1, level, at));
            }
        }
        return best;
    }

    /** Whether the land around a place could hold the hole a river ends in. */
    private static boolean ends(Land land, int i, int j, int level) {
        if (land.at(i, j) > level + 9 || level <= land.terrain.seaLevel()) return false;
        for (int d = 0; d < 8; d++) {
            int ground = land.at(i + DX[d], j + DZ[d]);
            if (ground == Land.WET || ground < level - 6) return false;
        }
        return !land.built[i * SIDE + j];
    }

    static double length(List<Node> nodes) {
        double length = 0;
        for (int i = 1; i < nodes.size(); i++) length += Math.hypot(nodes.get(i).x() - nodes.get(i - 1).x(), nodes.get(i).z() - nodes.get(i - 1).z());
        return length;
    }

    /** The same way on the usual lattice, close along the one on the wide lattice, or null where none gets through. */
    static List<Node> fine(WatercourseTerrain terrain, Way way) {
        // Where the easiest way comes down too early to get on, one closer by that keeps its height does better.
        List<Node> easy = fine(terrain, way, CORRIDOR, FINE_KEEP);
        return easy != null ? easy : fine(terrain, way, CORRIDOR / 3, KEEP);
    }

    private static List<Node> fine(WatercourseTerrain terrain, Way way, int wide, double keep) {
        LongOpenHashSet corridor = corridor(way.nodes, wide);
        long salt = WatercoursePlanner.mix(terrain.seed() ^ SALT, way.source.x(), way.source.z());
        Node last = way.nodes.getLast();
        var open = new PriorityQueue<Visit>(Comparator.<Visit>comparingDouble(visit -> visit.cost)
                .thenComparingInt(visit -> visit.x).thenComparingInt(visit -> visit.z));
        var settled = new Long2ObjectOpenHashMap<Visit>();
        open.add(new Visit(way.source.x(), way.source.z(), terrain.floor(way.source.x(), way.source.z()), way.source.y(), 0, 0, 0,
                0, 0, 0, way.source.y(), null));
        while (!open.isEmpty()) {
            Visit at = open.poll();
            if (settled.putIfAbsent(WatercourseTerrain.key(at.x, at.z), at) != null) continue;
            if (at.x == last.x() && at.z == last.z()) return at.level > terrain.seaLevel() ? at.path() : null;
            for (int d = 0; d < 8; d++) {
                int x = at.x + DX[d] * FINE;
                int z = at.z + DZ[d] * FINE;
                long next = WatercourseTerrain.key(x, z);
                if (!corridor.contains(next) || settled.containsKey(next)) continue;
                int floor = terrain.floor(x, z);
                if (terrain.water(x, z) || floor < terrain.seaLevel() || floor - at.level > FINE_CUT || terrain.nearVillage(x, z)) continue;
                double distance = d % 2 == 1 ? FINE * Math.sqrt(2) : FINE;
                int cut = Math.max(0, floor - at.level);
                int level = Math.min(at.level, Math.max(terrain.seaLevel() + 1, floor));
                double swing = 0.5 + 0.5 * WatercourseBanks.noise(salt, x / 70.0, z / 70.0);
                double cost = distance * (1 + swing) + cut * cut * 0.5 + (at.level - level) * keep;
                open.add(new Visit(x, z, floor, level, at.cost + cost, at.length + distance, 0, 0, 0, 0, way.source.y(), at));
            }
        }
        return null;
    }

    private static LongOpenHashSet corridor(List<Node> way, int wide) {
        var points = new LongOpenHashSet();
        int reach = wide / FINE;
        for (int n = 1; n < way.size(); n++) {
            Node a = way.get(n - 1);
            Node b = way.get(n);
            for (int t = 0; t <= WIDE / FINE; t++) {
                int x = Math.floorDiv(a.x() + (b.x() - a.x()) * t / (WIDE / FINE), FINE) * FINE;
                int z = Math.floorDiv(a.z() + (b.z() - a.z()) * t / (WIDE / FINE), FINE) * FINE;
                for (int dx = -reach; dx <= reach; dx++) {
                    for (int dz = -reach; dz <= reach; dz++) {
                        if (dx * dx + dz * dz <= reach * reach) points.add(WatercourseTerrain.key(x + dx * FINE, z + dz * FINE));
                    }
                }
            }
        }
        return points;
    }

    /** Whether a bend may lie over a place: it keeps to the square. */
    static boolean inside(int squareX, int squareZ, int x, int z) {
        return x >= squareX * SQUARE + EDGE && z >= squareZ * SQUARE + EDGE && x < (squareX + 1) * SQUARE - EDGE
                && z < (squareZ + 1) * SQUARE - EDGE;
    }

    // --- where it ends ---

    /** How far below the last water of the river the lake in the hall lies. */
    static int deep(SplittableRandom random) {
        return 27 + random.nextInt(14);
    }

    /**
     * The great hole a long river falls into. The rock around it is the land's own; the river comes over a part of its
     * rim, and below lies the first hall of the cave.
     *
     * @param level the water at the rim
     * @param floor the lake in the hall
     */
    record Swallow(float x, float z, float radius, int level, int floor, SpiralFalls.Throat throat) {
        /** Rock around the hole that is made sound, in blocks. */
        private static final double RIM = 3.4;
        /** The least rock between the river and the hall below it. */
        private static final int CRUST = 13;

        /** @param dx which way the river runs at its end */
        static Swallow of(long seed, double endX, double endZ, double dx, double dz, int level, int floor, SplittableRandom random) {
            float radius = (float) (8.5 + 6 * random.nextDouble());
            // The river's last water reaches a little way over the rim.
            float x = (float) (endX + dx * (radius + 0.5));
            float z = (float) (endZ + dz * (radius + 0.5));
            return new Swallow(x, z, radius, level, floor, new SpiralFalls.Throat(seed, (float) endX, (float) endZ, 0, true, Set.of()));
        }

        boolean open(int bx, int bz) {
            return throat.open(x, z, radius, bx, bz);
        }

        int reach() {
            return (int) Math.ceil(1.35 * radius + RIM) + 4;
        }

        boolean near(int bx, int bz) {
            return Math.abs(bx + 0.5 - x) <= reach() && Math.abs(bz + 0.5 - z) <= reach();
        }

        WatercourseShape.Sink sink(Set<Long> edge) {
            return new WatercourseShape.Sink(x, z, radius, floor, new SpiralFalls.Throat(throat.seed(), throat.lipX(), throat.lipZ(),
                    throat.lipRadius(), throat.lake(), edge));
        }

        /** The columns of the hole that the river's water falls through: those beside it. */
        Set<Long> edge(WatercourseShape shape) {
            var edge = new LongOpenHashSet();
            for (int bx = (int) x - reach(); bx <= x + reach(); bx++) {
                for (int bz = (int) z - reach(); bz <= z + reach(); bz++) {
                    if (!open(bx, bz)) continue;
                    for (int d = 0; d < 8; d += 2) {
                        if (!open(bx + DX[d], bz + DZ[d]) && shape.flows(bx + DX[d], bz + DZ[d])) edge.add(WatercourseTerrain.key(bx, bz));
                    }
                }
            }
            return Set.copyOf(edge);
        }

        /** The hole and its rim come before the river's own banks, but not before its water. */
        WatercourseShape.Probe nearest(WatercourseShape.Probe stream, int bx, int bz, int last) {
            if (!near(bx, bz)) return stream;
            if (open(bx, bz)) return new WatercourseShape.Probe(last, -2, true);
            if (stream != null && stream.inside() <= 0) return stream;
            double off = beyond(bx, bz);
            return off > RIM ? stream : new WatercourseShape.Probe(last, off, true);
        }

        private double beyond(int bx, int bz) {
            double least = RIM + 1;
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) if (open(bx + dx, bz + dz)) least = Math.min(least, Math.hypot(dx, dz) - 0.6);
            }
            return least;
        }

        boolean owns(int bx, int bz) {
            return near(bx, bz) && (open(bx, bz) || beyond(bx, bz) <= RIM);
        }

        Column column(WatercourseTerrain terrain, int bx, int bz, WatercourseTheme theme, long course) {
            if (open(bx, bz)) return Column.water(floor, floor - 2, theme, false, course);
            // The land stays as high as it is, and stands on rock all the way down to the hall.
            double stand = terrain.floor(bx, bz);
            for (int d = 0; d < 8; d++) {
                if (Math.hypot(bx + DX[d] + 0.5 - throat.lipX(), bz + DZ[d] + 0.5 - throat.lipZ()) < 7) stand = Math.max(stand, level + 1);
            }
            return new Column(Kind.BANK, level, level - CRUST, Math.max(0, beyond(bx, bz)), 0, stand, stand, stand, SpiralFalls.GROUND, Integer.MIN_VALUE,
                    0, 0, theme, false, course, null);
        }

        /** The rock that has to stand under the river's last water, or null. */
        int[] footing(int bx, int bz, Column column) {
            if (column.kind() != Kind.WATER || column.level() != level || open(bx, bz)
                    || !near(bx, bz)) return null;
            return new int[]{level - CRUST, column.bed() - 1};
        }
    }

    /** Whether a long river makes a column for its hole. */
    static boolean owns(List<WatercourseShape> shapes, int x, int z) {
        for (WatercourseShape shape : shapes) if (shape.swallow != null && shape.swallow.owns(x, z)) return true;
        return false;
    }

    // --- its lakes ---

    /**
     * A lake the river runs through: the level land beside a calm stretch of it, as far as that goes.
     *
     * @param discs each an x, a z and a radius
     */
    record Lake(int level, int from, int to, List<float[]> discs, double deepest, long seed, int cells) {
        /** How far a column lies from its water, or into it where negative. */
        double inside(int x, int z) {
            double px = x + 0.5 + 2.6 * WatercourseBanks.noise(seed, x / 10.0, z / 10.0) + 1.1 * WatercourseBanks.noise(seed + 1, x / 4.3, z / 4.3);
            double pz = z + 0.5 + 2.6 * WatercourseBanks.noise(seed + 2, x / 10.0, z / 10.0) + 1.1 * WatercourseBanks.noise(seed + 3, x / 4.3, z / 4.3);
            double inside = Double.MAX_VALUE;
            for (float[] disc : discs) inside = Math.min(inside, Math.hypot(px - disc[0], pz - disc[1]) - disc[2]);
            return inside;
        }

        /** How deep its water is so far from the shore. */
        int depth(double off, int x, int z) {
            double bed = Math.min(1.2 + 0.42 * off, deepest) + 0.7 * WatercourseBanks.noise(seed + 4, x / 7.0, z / 7.0);
            return Math.clamp((int) Math.floor(bed), 1, 8);
        }
    }

    /** What a lake of a long river asks of the ground that lies nearer to it than to the river, which keeps its own banks. */
    static WatercourseShape.Lie shore(Lake lake, WatercourseTerrain terrain, WatercourseShape.Lie banks, int x, int z, double excess, double reach) {
        if (lake == null) return banks;
        double share = WatercourseBanks.fade(Math.clamp((excess + 3 - lake.inside(x, z)) / 3, 0.0, 1.0));
        if (share <= 0) return banks;
        double[] shore = LakeShores.heights(terrain, lake.seed + 60, x, z, lake.level, excess, reach);
        double low = banks.low() + (lake.level + shore[0] - banks.low()) * share;
        return new WatercourseShape.Lie(low, Math.max(low, banks.high() + (lake.level + shore[1] - banks.high()) * share));
    }

    /** Path points between the middles of two lakes, along the calm water a lake needs, and from its ends to a fall. */
    private static final int LAKES_APART = 230;
    private static final int LAKE_CALM = 34;
    private static final int LAKE_CLEAR = 9;
    /** Lattice points a lake covers, at the least and at the most, and how far from the river it reaches. */
    private static final int LEAST_LAKE = 9;
    private static final int MOST_LAKE = 64;
    static final int LAKE_REACH = 44;
    /** How far the ground of a lake may lie below its water, and above it. */
    private static final int LAKE_LOW = 1;
    private static final int LAKE_HIGH = 7;

    /** Finds the lakes of a river along its path, the widest first where two would lie close together. */
    static List<Lake> lakes(float[] xs, float[] zs, int[] level, WatercourseTerrain terrain, long seed, int first) {
        var random = new SplittableRandom(seed ^ SALT);
        List<Lake> all = new ArrayList<>();
        for (int from = first; from < level.length - 40; ) {
            int to = from;
            while (to < level.length - 40 && level[to] == level[from]) to++;
            if (to - from >= LAKE_CALM) {
                // Long calm stretches hold several.
                for (int a = from + LAKE_CLEAR; a + LAKE_CALM - 2 * LAKE_CLEAR <= to - LAKE_CLEAR; a += 60) {
                    int b = Math.min(to - LAKE_CLEAR, a + 50 + random.nextInt(60));
                    int most = LEAST_LAKE + (int) (Math.pow(random.nextDouble(), 1.2) * (MOST_LAKE - LEAST_LAKE));
                    Lake lake = lake(xs, zs, level, a, b, most, terrain, random.nextLong());
                    if (lake != null) all.add(lake);
                }
            }
            from = Math.max(to, from + 1);
        }
        all.sort(Comparator.<Lake>comparingInt(lake -> -lake.cells).thenComparingInt(lake -> lake.from));
        List<Lake> kept = new ArrayList<>();
        for (Lake lake : all) {
            if (kept.stream().allMatch(other -> Math.abs(other.from + other.to - lake.from - lake.to) / 2 >= LAKES_APART)) kept.add(lake);
        }
        kept.sort(Comparator.comparingInt(Lake::from));
        return List.copyOf(kept);
    }

    private static Lake lake(float[] xs, float[] zs, int[] level, int from, int to, int most, WatercourseTerrain terrain, long seed) {
        int water = level[from];
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (int i = from; i <= to; i++) {
            minX = Math.min(minX, (int) xs[i]);
            minZ = Math.min(minZ, (int) zs[i]);
            maxX = Math.max(maxX, (int) xs[i]);
            maxZ = Math.max(maxZ, (int) zs[i]);
        }
        int x0 = Math.floorDiv(minX - LAKE_REACH, FINE) * FINE;
        int z0 = Math.floorDiv(minZ - LAKE_REACH, FINE) * FINE;
        int wide = (maxX + LAKE_REACH - x0) / FINE + 2;
        int deep = (maxZ + LAKE_REACH - z0) / FINE + 2;
        // How far each lattice point lies from the stretch of the river the lake belongs to, and whether water may stand there.
        double[] away = new double[wide * deep];
        byte[] fits = new byte[wide * deep];
        for (int c = 0; c < away.length; c++) {
            int x = x0 + c / deep * FINE;
            int z = z0 + c % deep * FINE;
            double own = Double.MAX_VALUE;
            double other = Double.MAX_VALUE;
            for (int i = Math.max(0, from - 160); i < Math.min(xs.length, to + 160); i += 2) {
                double far = Math.hypot(xs[i] - x, zs[i] - z);
                if (i >= from && i <= to) own = Math.min(own, far);
                else if (level[i] != water) other = Math.min(other, far);
            }
            away[c] = own;
            if (own > LAKE_REACH || other < 20 || other < own + 8) continue;
            int floor = terrain.floor(x, z);
            fits[c] = (byte) (terrain.water(x, z) || floor < water - LAKE_LOW ? 2 : floor <= water + LAKE_HIGH ? 1 : 0);
        }
        var open = new PriorityQueue<double[]>(Comparator.<double[]>comparingDouble(one -> one[0]).thenComparingDouble(one -> one[1]));
        boolean[] seen = new boolean[away.length];
        boolean[] wet = new boolean[away.length];
        for (int c = 0; c < away.length; c++) {
            if (away[c] < FINE * 0.75 && holds(fits, wide, deep, c)) {
                open.add(new double[]{0, c});
                seen[c] = true;
            }
        }
        int count = 0;
        while (!open.isEmpty() && count < most) {
            double[] one = open.poll();
            int c = (int) one[1];
            wet[c] = true;
            count++;
            for (int d = 0; d < 8; d += 2) {
                int i = c / deep + DX[d];
                int j = c % deep + DZ[d];
                if (i < 1 || j < 1 || i >= wide - 1 || j >= deep - 1) continue;
                int n = i * deep + j;
                if (seen[n] || !holds(fits, wide, deep, n)) continue;
                seen[n] = true;
                int above = Math.max(0, terrain.floor(x0 + i * FINE, z0 + j * FINE) - water - 1);
                open.add(new double[]{away[n] + 3 * above + 16 * WatercourseBanks.noise(seed, i / 2.6, j / 2.6), n});
            }
        }
        if (count < LEAST_LAKE) return null;
        List<float[]> discs = new ArrayList<>();
        int beside = 0;
        for (int c = 0; c < wet.length; c++) {
            if (!wet[c]) continue;
            int i = c / deep;
            int j = c % deep;
            if (away[c] > 10) beside++;
            double dry = Double.MAX_VALUE;
            for (int reach = 1; dry == Double.MAX_VALUE || reach <= dry; reach++) {
                for (int di = -reach; di <= reach; di++) {
                    for (int dj = -reach; dj <= reach; dj++) {
                        int a = i + di;
                        int b = j + dj;
                        if (a < 0 || b < 0 || a >= wide || b >= deep || !wet[a * deep + b]) dry = Math.min(dry, Math.hypot(di, dj));
                    }
                }
            }
            discs.add(new float[]{x0 + i * FINE + 0.5F, z0 + j * FINE + 0.5F, (float) (dry * FINE - 3.4)});
            if (wet[c + 1] && wet[c + deep] && wet[c + deep + 1]) {
                discs.add(new float[]{x0 + i * FINE + 4.5F, z0 + j * FINE + 4.5F, 5.4F});
            }
        }
        // Water that only follows the river makes it wider, but no lake.
        if (beside < 5) return null;
        return new Lake(water, from, to, List.copyOf(discs), 2.6 + 0.035 * count + 1.5 * unit(seed), seed, count);
    }

    /** Whether water may stand at a lattice point, with no lower land right beside it. */
    private static boolean holds(byte[] fits, int wide, int deep, int c) {
        if (fits[c] != 1) return false;
        int i = c / deep;
        int j = c % deep;
        for (int d = 0; d < 8; d++) {
            int a = i + DX[d];
            int b = j + DZ[d];
            if (a >= 0 && b >= 0 && a < wide && b < deep && fits[a * deep + b] == 2) return false;
        }
        return true;
    }

    private static double unit(long seed) {
        return (WatercoursePlanner.mix(seed, 3, 5) >>> 11) * 0x1.0p-53;
    }

    // --- finding them ---

    /** Whether two plans of a long river end in the same hole and run through the same lakes. */
    static boolean same(WatercourseShape a, WatercourseShape b) {
        if (a.swallow == null || b.swallow == null) return a.swallow == b.swallow;
        if (a.swallow.x() != b.swallow.x() || a.swallow.z() != b.swallow.z() || a.swallow.radius() != b.swallow.radius()
                || a.swallow.floor() != b.swallow.floor() || a.lakes.size() != b.lakes.size()) return false;
        for (int i = 0; i < a.lakes.size(); i++) {
            Lake one = a.lakes.get(i);
            Lake two = b.lakes.get(i);
            if (one.from != two.from || one.to != two.to || one.seed != two.seed || one.discs.size() != two.discs.size()) return false;
            for (int k = 0; k < one.discs.size(); k++) if (!java.util.Arrays.equals(one.discs.get(k), two.discs.get(k))) return false;
        }
        return true;
    }

    static String cost() {
        var searched = WatercoursePlanner.Stats.LONG;
        return String.format(java.util.Locale.ROOT, "Squares searched for long rivers: %d in %.0f ms", searched.count(), searched.millis());
    }

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        var radius = IntegerArgumentType.integer(16, 16384);
        return Commands.literal("longrivers").executes(context -> list(context.getSource(), 6000))
                .then(Commands.argument("radius", radius).executes(context ->
                        list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))));
    }

    /** The long rivers that come within a square around the player, nearest source first, with places to see them from. */
    private static int list(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        long start = System.nanoTime();
        List<Cell> cells = new ArrayList<>();
        touching(x - radius, z - radius, x + radius, z + radius, cells);
        record Found(River river, WatercourseShape shape) {}
        List<Found> found = cells.parallelStream().map(cell -> {
            River river = planner.longRiver(squareX(cell), squareZ(cell));
            WatercourseShape shape = river == null ? null : planner.shape(cell).orElse(null);
            return shape == null || !shape.intersects(x - radius, z - radius, x + radius, z + radius) ? null : new Found(river, shape);
        }).filter(java.util.Objects::nonNull).sorted(Comparator.comparingDouble(one ->
                Math.hypot(one.shape.xs[0] - x, one.shape.zs[0] - z))).toList();
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (Found one : found) for (String line : describe(one.river, one.shape, planner.terrain())) WatercourseCommand.reply(source, line);
        WatercourseCommand.reply(source, found.size() + " long rivers within " + radius + " blocks, " + cells.size() + " squares searched ("
                + millis + " ms)");
        return found.size();
    }

    private static List<String> describe(River river, WatercourseShape shape, WatercourseTerrain terrain) {
        List<String> lines = new ArrayList<>();
        int last = shape.level.length - 1;
        double length = 0;
        for (int i = 1; i <= last; i++) length += Math.hypot(shape.xs[i] - shape.xs[i - 1], shape.zs[i] - shape.zs[i - 1]);
        var high = shape.steps.stream().filter(step -> step.drop() >= 5).toList();
        UndergroundRiver cave = river.cave;
        lines.add(String.format(java.util.Locale.ROOT, "Long river from %d %d %d to %d %d %d: %.0f blocks, %d down, %d lakes, %d falls of 5 or more;"
                        + " cave %d blocks in %d cells, %d halls, %d falls of 5 or more, down to %d", (int) shape.xs[0], shape.level[0],
                (int) shape.zs[0], (int) shape.swallow.x(), shape.swallow.level(), (int) shape.swallow.z(), length,
                shape.level[0] - shape.level[last], shape.lakes.size(), high.size(), cave.length(), river.cells.size(), cave.halls.size(),
                cave.drops.stream().filter(drop -> drop.hall() >= 0 && drop.height() >= 5).count(), cave.points.level[cave.length() - 1]));
        lines.add("  source: " + along(shape, terrain, 14, 34, 14));
        for (Lake lake : shape.lakes) {
            lines.add(String.format("  lake of about %d blocks: %s", lake.cells * FINE * FINE, along(shape, terrain, (lake.from + lake.to) / 2, 52, 32)));
        }
        for (var step : high) {
            lines.add(String.format("  fall of %d, %s: %s", step.drop(), step.style().name().toLowerCase(java.util.Locale.ROOT),
                    along(shape, terrain, step.index(), 24 + step.drop(), 6)));
        }
        Swallow hole = shape.swallow;
        // From within the hole, across from where the river comes over its rim: trees hide it from outside.
        double run = Math.max(1, Math.hypot(hole.x() - shape.xs[last], hole.z() - shape.zs[last]));
        double across = hole.radius() * 0.6 / run;
        lines.add("  hole: /tp @s " + facing(hole.x() + (hole.x() - shape.xs[last]) * across, hole.level() - 7,
                hole.z() + (hole.z() - shape.zs[last]) * across, shape.xs[last], hole.level(), shape.zs[last]));
        for (int i = 0; i < cave.halls.size(); i++) {
            var hall = cave.halls.get(i);
            double angle = i * 2.4;
            double away = hall.rim().at(angle) * 0.5;
            lines.add(String.format("  hall %d, %s: /tp @s %s", i + 1, hall.theme().name().toLowerCase(java.util.Locale.ROOT),
                    facing(hall.x() + Math.cos(angle) * away, hall.pool() + 6, hall.z() + Math.sin(angle) * away, hall.x(), hall.pool() + 5, hall.z())));
        }
        return lines;
    }

    /** A place downstream of a point of a river and above it, from which to look back at it. */
    private static String along(WatercourseShape shape, WatercourseTerrain terrain, int index, int away, int up) {
        int from = Math.min(shape.level.length - 1, index + away);
        return look(terrain, shape.xs[from], shape.level[index] + up, shape.zs[from], shape.xs[index], shape.level[index], shape.zs[index]);
    }

    private static String look(WatercourseTerrain terrain, double x, double y, double z, double toX, double toY, double toZ) {
        for (int i = 0; i <= 4; i++) {
            double t = i / 6.0;
            y = Math.max(y, terrain.floor((int) (x + (toX - x) * t), (int) (z + (toZ - z) * t)) + 5);
        }
        return "/tp @s " + facing(x, y, z, toX, toY, toZ);
    }

    private static String facing(double x, double y, double z, double toX, double toY, double toZ) {
        return String.format(java.util.Locale.ROOT, "%.1f %.0f %.1f %.0f %.0f", x, y, z, Math.toDegrees(Math.atan2(x - toX, toZ - z)),
                Math.toDegrees(Math.atan2(y + 1.6 - toY, Math.hypot(toX - x, toZ - z))));
    }
}
