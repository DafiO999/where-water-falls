package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Finds the few mountain edges that ask for a cliff river, and shapes one there: a river cuts its way out through the
 * mountain in a deep notch between high walls, and falls into the open where the flank begins.
 *
 * <p>None of them is a set form. The way behind the edge grows from random curves, and the longest of them that keep
 * high ground beside it are taken. Most follow the edge of the mountain, under a wall on one side and open to the land
 * below on the other; the rest wind through the middle of it between two walls. Whether the river comes down in one
 * great fall or in several depends on how sheer the edge is; and width, depth, lean and ledges of the walls are drawn
 * for each from its own seed. The walls are the mountain's own rock, cut free and otherwise left as it was.
 *
 * <p>The world is divided into squares that hold one of them at most. The search reads only the terrain noise, the
 * rivers and the great horseshoe falls, so brooks can give way to a cliff river and never the other way round.
 */
final class CliffRivers {
    private static final long SALT = 0x436C696666526976L;
    /** What {@link Column#sheer} is for a bank whose {@code stand} is the height it is cut down to, and nothing else. */
    static final double WALL = 2;
    /** The furthest from the water a wall may still lean back. */
    private static final double REACH = 21;

    /** Size of the squares that hold one cliff river at most, and how far the places looked at stay from their edges. */
    static final int SQUARE = 2048;
    private static final int MARGIN = 96;
    /** Spacing of the first look for high ground, of the look for edges, and of the readings after that. */
    private static final int COARSE = 64;
    private static final int MIDDLE = 32;
    private static final int FINE = 8;
    /** How high over the sea the ground behind an edge has to stand, and the edge itself. */
    private static final int LEAST_HIGH = 46;
    private static final int LEAST_EDGE = 30;
    /** Edges looked at closely in a square, and those a river is worked out for, at the most. */
    private static final int SPOTS = 10;
    private static final int TRIES = 6;
    /** How far the place found around an edge may lie from it, and how much further out the river may leave the rock. */
    private static final int SHIFT = 24;
    private static final int FORWARD = 22;
    /** The least the land drops in front of an edge and rises behind it, on both sides. */
    private static final double LEAST_FRONT = 28;
    private static final double LEAST_BACK = 22;
    /** The least the river falls at the edge, and how high its walls stand on average. */
    private static final int LEAST_FALL = 24;
    private static final double LEAST_WALL = 28;
    /** The most of the mountain beside a cut that may hang over hollows, and the thinnest roof left over one. */
    private static final double MOST_HOLLOW = 0.35;
    private static final int LEAST_ROOF = 5;
    /** How high over the water walls are freed of dripstone. */
    private static final int SCOURED = 72;
    /** How high spikes in the river itself may stand over it. */
    private static final int SPIKES = 12;
    /** How often the relief of a fall is drawn anew until no rock stands in it. */
    private static final int DRAWS = 10;
    /** The least that fall and walls come to together, so only the grandest places hold one. */
    private static final double LEAST_GRAND = 66;
    /** How far any of it may lie from its mouth: the way on to water is the longest part. */
    static final int LONGEST = 240;
    /** How long a river runs through its mountain: at least, and how much it asks for, with as much again by chance. */
    private static final int LEAST_LENGTH = 110;
    private static final int LENGTH = 240;
    private static final int MORE_LENGTH = 180;
    /** How many rivers run around their mountain, along its edge, and how many wind through the middle of it. */
    private static final double AROUND = 0.75;
    /** The least the one wall of a river along an edge stands over it on average, and that and its fall together. */
    private static final double LEAST_FLANK = 20;
    private static final double LEAST_GRAND_FLANK = 73;
    /** The stretch behind the mouth whose walls decide whether a place is good enough. */
    private static final int SHOWN = 96;
    /** Ways followed at once while one is looked for, and the curves tried at the end of each. */
    private static final int WAYS = 7;
    private static final int CURVES = 7;
    /** How far apart two stretches of a river stay beside its width, so the rock between them stays a mountain. */
    private static final double APART = 46;
    /** How far a river stays from the edges of its square, so those of two squares never meet. */
    private static final int INSIDE = 28;
    /** The widest any reach of one gets, as half its width. */
    private static final double WIDEST = 6.5;
    private static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] DZ = {0, 1, 1, 1, 0, -1, -1, -1};

    enum Look {
        /** A narrow river in a deep cleft. */
        CLEFT,
        /** A broad river between two high shoulders, with one great fall. */
        GATE,
        /** A river that comes down through the cut in several great falls. */
        STAIR
    }

    /** A place on the edge of a mountain: where the river comes out, and which way, in degrees from +x towards +z. */
    record Place(int x, int z, double way) {}

    private record Edge(Place place, double score) {}

    /** Tells whether nothing that ranks above a cliff river comes near one. */
    interface Clear {
        boolean of(Cut cut);
    }

    private CliffRivers() {}

    /**
     * The edges of a square that look right from a few widely spaced readings of the land, best first. Most of the
     * land is too low for one, and is left after the first of them.
     */
    static List<int[]> promising(WatercourseTerrain terrain, int squareX, int squareZ) {
        int x0 = squareX * SQUARE;
        int z0 = squareZ * SQUARE;
        int size = SQUARE / MIDDLE;
        boolean[] near = new boolean[(size + 1) * (size + 1)];
        int wide = COARSE / MIDDLE;
        for (int i = 0; i <= size; i += wide) {
            for (int j = 0; j <= size; j += wide) {
                if (terrain.floor(x0 + i * MIDDLE, z0 + j * MIDDLE) < terrain.seaLevel() + LEAST_HIGH) continue;
                for (int a = Math.max(0, i - wide); a <= Math.min(size, i + wide); a++) {
                    for (int b = Math.max(0, j - wide); b <= Math.min(size, j + wide); b++) near[a * (size + 1) + b] = true;
                }
            }
        }
        List<int[]> found = new ArrayList<>();
        int edge = MARGIN / MIDDLE;
        for (int i = edge; i <= size - edge; i++) {
            for (int j = edge; j <= size - edge; j++) {
                if (!near[i * (size + 1) + j]) continue;
                int x = x0 + i * MIDDLE;
                int z = z0 + j * MIDDLE;
                int floor = terrain.floor(x, z);
                if (floor < terrain.seaLevel() + LEAST_EDGE) continue;
                int best = 0;
                for (int d = 0; d < 8; d++) {
                    int front = floor - Math.max(terrain.seaLevel(), terrain.floor(x + DX[d] * MIDDLE, z + DZ[d] * MIDDLE));
                    if (front < LEAST_FRONT - 10) continue;
                    int back = Math.min(terrain.floor(x + DX[d + 3 & 7] * MIDDLE, z + DZ[d + 3 & 7] * MIDDLE),
                            terrain.floor(x + DX[d + 5 & 7] * MIDDLE, z + DZ[d + 5 & 7] * MIDDLE)) - floor;
                    if (back < LEAST_BACK - 10) continue;
                    best = Math.max(best, Math.min(front, 70) + Math.min(back, 50));
                }
                if (best > 0) found.add(new int[]{x, z, best});
            }
        }
        found.sort(Comparator.comparingInt((int[] spot) -> -spot[2]).thenComparingInt(spot -> spot[0])
                .thenComparingInt(spot -> spot[1]));
        List<int[]> kept = new ArrayList<>();
        for (int[] spot : found) {
            if (kept.size() == SPOTS) break;
            if (kept.stream().noneMatch(other -> Math.max(Math.abs(other[0] - spot[0]), Math.abs(other[1] - spot[1]))
                    <= COARSE)) kept.add(spot);
        }
        return kept;
    }

    /** Whether a river found at one of some edges could come into a block area. */
    static boolean near(List<int[]> spots, int minX, int minZ, int maxX, int maxZ) {
        return FallSpots.near(spots, SHIFT + FORWARD + LONGEST, minX, minZ, maxX, maxZ);
    }

    /** Whether the mouth of a river found at one of some edges could lie in a cell. */
    static boolean within(List<int[]> spots, Cell cell) {
        int reach = SHIFT + FORWARD + 2;
        int x = cell.x() * WatercoursePlanner.CELL;
        int z = cell.z() * WatercoursePlanner.CELL;
        for (int[] spot : spots) {
            if (spot[0] + reach >= x && spot[0] - reach < x + WatercoursePlanner.CELL && spot[1] + reach >= z
                    && spot[1] - reach < z + WatercoursePlanner.CELL) return true;
        }
        return false;
    }

    /** The cliff river of a square among its {@link #promising} edges, or null when none of them holds one. */
    static Cut find(WatercourseTerrain terrain, List<int[]> spots, Clear clear, Way way) {
        List<Edge> edges = new ArrayList<>();
        for (int[] spot : spots) {
            Edge best = null;
            for (int dx = -SHIFT; dx <= SHIFT; dx += FINE) {
                for (int dz = -SHIFT; dz <= SHIFT; dz += FINE) {
                    Edge edge = judge(terrain, spot[0] + dx, spot[1] + dz);
                    if (edge != null && (best == null || edge.score > best.score)) best = edge;
                }
            }
            if (best != null) edges.add(best);
        }
        edges.sort(Comparator.comparingDouble((Edge edge) -> -edge.score).thenComparingInt(edge -> edge.place.x)
                .thenComparingInt(edge -> edge.place.z));
        for (Edge edge : edges.subList(0, Math.min(TRIES, edges.size()))) {
            Cut cut = new Cut(terrain, edge.place, way);
            if (cut.sound && !cut.hollow(terrain) && clear.of(cut)) return cut;
        }
        return null;
    }

    /** The best way out over the edge at a place, or null where the land drops or stands too little. */
    private static Edge judge(WatercourseTerrain terrain, int x, int z) {
        double floor = terrain.floor(x, z);
        if (floor < terrain.seaLevel() + LEAST_FRONT) return null;
        Edge best = null;
        for (int k = 0; k < 16; k++) {
            double dx = Math.cos(k * Math.PI / 8);
            double dz = Math.sin(k * Math.PI / 8);
            double low = 0;
            for (int o = -10; o <= 10; o += 10) low += rough(terrain, x + dx * 32 - dz * o, z + dz * 32 + dx * o) / 3;
            double front = floor - Math.max(terrain.seaLevel(), low);
            if (front < LEAST_FRONT) continue;
            double back = Double.MAX_VALUE;
            for (int side = -1; side <= 1; side += 2) {
                double sum = 0;
                for (int t = 24; t <= 56; t += 8) {
                    for (int o = 8; o <= 32; o += 8) {
                        sum += rough(terrain, x - dx * t - dz * o * side, z - dz * t + dx * o * side);
                    }
                }
                back = Math.min(back, sum / 20 - floor);
            }
            if (back < LEAST_BACK) continue;
            double score = Math.min(front, 70) + 0.8 * Math.min(back, 60);
            if (best == null || score > best.score) best = new Edge(new Place(x, z, k * 22.5), score);
        }
        return best;
    }

    /** Finds the way from the foot of the fall to water, as nodes that start there, or null. */
    interface Way {
        List<Node> from(int x, int z, int level);
    }

    /** One such river, worked out from the land. */
    static final class Cut {
        final Place place;
        final Look look;
        /** Whether the river follows the edge of the mountain, open on one side, instead of winding through it. */
        final boolean around;
        final Cell cell;
        final long seed;
        final List<Node> nodes = new ArrayList<>();
        /** The river's line from its head to the foot of the last fall, a point every block. */
        private final List<double[]> line = new ArrayList<>();
        private final List<Integer> levels = new ArrayList<>();
        /** How far each point of that line is open to its one side (towards 1) or the other (towards -1), seen up the river. */
        private final double[] open;
        /** The point of the line each path point lies at, for those down to the foot of the great fall. */
        private int[] places = new int[0];
        /** Where along that line the river leaves the mountain. */
        private int mouth;
        final int above;
        int below;
        final boolean sound;
        private final double half;
        /** How much the walls lean back, how broad their ledges are and how high the first of them lies. */
        private final double lean;
        private final double ledges;
        private final double first;
        /** How high the walls stand over the river, on average. */
        private final double walls;

        Cut(WatercourseTerrain terrain, Place edge, Way way) {
            seed = WatercoursePlanner.mix(terrain.seed() ^ SALT, edge.x, edge.z);
            SplittableRandom random = new SplittableRandom(seed);
            double out = Math.toRadians(edge.way);
            double brink = (terrain.floor(edge.x, edge.z) + ground(terrain, edge.x - 2 * Math.cos(out),
                    edge.z - 2 * Math.sin(out))) / 2;
            double fall = brink - Math.max(terrain.seaLevel(), ahead(terrain, edge, 26));
            // The river lies deep in the edge itself, so it leaves the rock where the flank has come down to it.
            above = (int) Math.round(brink - 1 - Math.clamp(fall * (0.18 + 0.2 * random.nextDouble()), 4, 20));
            int forward = 0;
            while (forward < FORWARD && ahead(terrain, edge, forward + 1) > above + 1) forward++;
            place = new Place((int) Math.floor(edge.x + 0.5 + Math.cos(out) * forward),
                    (int) Math.floor(edge.z + 0.5 + Math.sin(out) * forward), edge.way);
            cell = WatercoursePlanner.cellAt(place.x, place.z);
            // A sheer edge makes one great fall, a sloping one several.
            boolean sheer = above - ahead(terrain, place, 12) >= 0.7 * (above - ahead(terrain, place, 26));
            double pick = random.nextDouble();
            look = pick < (sheer ? 0.15 : 0.6) ? Look.STAIR : pick < (sheer ? 0.5 : 0.75) ? Look.CLEFT : Look.GATE;
            double wide = random.nextDouble();
            half = switch (look) {
                case CLEFT -> 1.2 + 0.7 * wide;
                case GATE -> 2.3 + 1.7 * wide;
                case STAIR -> 1.6 + 1.6 * wide;
            };
            lean = 0.7 + 0.6 * random.nextDouble();
            ledges = 0.6 + 0.9 * random.nextDouble();
            first = 6 + 14 * random.nextDouble();
            // Ahead: where the flank has come down far enough, not too far out.
            int foot = 10;
            double most = Double.NEGATIVE_INFINITY;
            for (int t = 7; t <= 26; t++) {
                double worth = above - ahead(terrain, place, t) - 1.1 * t;
                if (worth > most) {
                    most = worth;
                    foot = t;
                }
            }
            below = Math.max(terrain.seaLevel() - 1, Math.min(above - 6, (int) Math.floor(ahead(terrain, place, foot))));
            if (ground(terrain, place.x + Math.cos(out) * foot, place.z + Math.sin(out) * foot) < terrain.seaLevel()) below = terrain.seaLevel() - 1;
            boolean falls = above - below >= LEAST_FALL;
            // Behind: a way into the mountain that winds as far as high ground goes on beside it.
            boolean aside = random.nextDouble() < AROUND;
            int target = LENGTH + random.nextInt(MORE_LENGTH);
            Bend found = falls ? wind(terrain, random, target, aside) : null;
            if (falls && !grand(found, aside)) {
                Bend other = wind(terrain, random, target, !aside);
                if (grand(other, !aside)) {
                    found = other;
                    aside = !aside;
                }
            }
            around = aside;
            List<double[]> best = found == null ? List.of(new double[]{place.x + 0.5, place.z + 0.5}) : found.points();
            int length = best.size() - 1;
            int[] rises = rises(random, length, found == null ? new double[0] : found.walls());
            for (int s = length; s > 0; s--) {
                line.add(best.get(s));
                levels.add(above + rises[s]);
            }
            mouth = line.size();
            open = new double[mouth];
            if (around) {
                for (int i = 0; i < mouth; i++) {
                    // Where the mountain changes sides, so does the open one, over some blocks.
                    int at = (mouth - i) / EACH - 1;
                    int count = 0;
                    for (int j = Math.max(0, at - 3); j <= Math.min(found.open().length - 1, at + 3); j++, count++) open[i] += found.open()[j];
                    if (count > 0) open[i] /= count;
                }
            }
            for (int t = 0; t <= foot; t++) {
                line.add(new double[]{place.x + 0.5 + Math.cos(out) * t, place.z + 0.5 + Math.sin(out) * t});
                levels.add(t == 0 ? above : below);
            }
            for (int i = 0; i < line.size() - 4; i += 6) {
                double[] at = line.get(i);
                node(terrain, at, levels.get(i));
            }
            double[] end = line.getLast();
            walls = found == null ? 0 : found.shown();
            boolean good = falls && grand(found, around) && above - below + walls >= (around ? LEAST_GRAND_FLANK : LEAST_GRAND);
            List<Node> rest = !good ? null : way.from((int) Math.floor(end[0]), (int) Math.floor(end[1]), below);
            if (rest != null) for (Node node : rest) nodes.add(node);
            else node(terrain, end, below);
            boolean near = true;
            for (Node node : nodes) near &= Math.hypot(node.x() - place.x, node.z() - place.z) <= LONGEST && inside(node.x(), node.z());
            // The stream below must not come back under the walls of the river above.
            if (rest != null) for (Node node : rest) {
                for (int i = 0; i < mouth - 40; i += 6) {
                    near &= Math.hypot(node.x() - line.get(i)[0], node.z() - line.get(i)[1]) >= APART - 6;
                }
            }
            sound = rest != null && near;
        }

        String describe() {
            return String.format(java.util.Locale.ROOT, "%s %s %.0f wide at %d %d %d: falls %d to %d, %d long, walls %.0f",
                    look.name().toLowerCase(java.util.Locale.ROOT), around ? "around" : "through", 2 * half, place.x, above, place.z, above - below, below,
                    line.size(), walls);
        }

        /** Whether much of the mountain beside the cut hangs over hollows, so loose pieces of it would be left in the air. */
        private boolean hollow(WatercourseTerrain terrain) {
            int read = 0;
            int found = 0;
            for (int i = 4; i < mouth - 2; i += 8) {
                double[] a = line.get(i - 2);
                double[] b = line.get(i + 2);
                double span = Math.max(1, Math.hypot(b[0] - a[0], b[1] - a[1]));
                for (int side = -1; side <= 1; side += 2) {
                    for (int away = 4; away <= 24; away += 10) {
                        double out = side * (half + away) / span;
                        read++;
                        if (terrain.undercut((int) Math.floor(line.get(i)[0] - (b[1] - a[1]) * out),
                                (int) Math.floor(line.get(i)[1] + (b[0] - a[0]) * out), levels.get(i))) found++;
                    }
                }
            }
            return found > MOST_HOLLOW * read;
        }

        /** Whether two planners worked out the same river. */
        static boolean same(Cut a, Cut b) {
            return a == b || a != null && b != null && a.place.equals(b.place) && a.above == b.above && a.below == b.below
                    && a.half == b.half && a.levels.equals(b.levels) && a.nodes.equals(b.nodes);
        }

        /** Where to stand to look out along the river between its walls: a position, yaw and pitch. */
        String view() {
            return view(mouth - straight(), 5, 0, mouth + 4, 1);
        }

        /** How far up the river one can stand and still see the mouth past its last bends. */
        private int straight() {
            int far = 12;
            while (far < 42) {
                double[] from = on(mouth - far - 2);
                double[] to = on(mouth);
                double span = Math.max(1, Math.hypot(to[0] - from[0], to[1] - from[1]));
                for (int i = mouth - far; i < mouth; i++) {
                    double off = Math.abs((on(i)[0] - from[0]) * (to[1] - from[1]) - (on(i)[1] - from[1]) * (to[0] - from[0])) / span;
                    if (off > half + 2.5) return far;
                }
                far += 2;
            }
            return far;
        }

        private double[] on(int i) {
            if (i < 0) i = 0;
            if (i < line.size()) return line.get(i);
            double out = Math.toRadians(place.way);
            double t = i - mouth;
            return new double[]{place.x + 0.5 + Math.cos(out) * t, place.z + 0.5 + Math.sin(out) * t};
        }

        private int water(int i) {
            return levels.get(Math.clamp(i, 0, levels.size() - 1));
        }

        /** A look from one point of the river to another, each some blocks over the water and to the side. */
        private String view(int from, int up, int side, int to, int aim) {
            double out = Math.toRadians(place.way);
            double x = on(from)[0] - Math.sin(out) * side;
            double z = on(from)[1] + Math.cos(out) * side;
            double y = water(from) + up;
            double dx = on(to)[0] - x;
            double dz = on(to)[1] - z;
            double dy = water(Math.min(to, mouth - 1)) + aim - y;
            return String.format(java.util.Locale.ROOT, "%.1f %.0f %.1f %.0f %.0f", x, y, z,
                    Math.toDegrees(Math.atan2(-dx, dz)), -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz))));
        }

        private void node(WatercourseTerrain terrain, double[] at, int level) {
            int x = (int) Math.floor(at[0]);
            int z = (int) Math.floor(at[1]);
            nodes.add(new Node(x, z, terrain.floor(x, z), level));
        }

        /** Whether a way is long and high enough for one of these rivers. */
        private static boolean grand(Bend way, boolean around) {
            return way != null && way.points.size() > LEAST_LENGTH && way.shown() >= (around ? LEAST_FLANK : LEAST_WALL);
        }

        /** Whether a point lies far enough inside the square of the river's mouth. */
        private boolean inside(double x, double z) {
            double left = x - Math.floorDiv(place.x, SQUARE) * (double) SQUARE;
            double top = z - Math.floorDiv(place.z, SQUARE) * (double) SQUARE;
            return left >= INSIDE && left <= SQUARE - INSIDE && top >= INSIDE && top <= SQUARE - INSIDE;
        }

        /**
         * A way up the river from its mouth.
         *
         * @param points a point every block, from the mouth
         * @param walls  how high the ground beside it lets the river climb over the mouth's water, every {@link #EACH} blocks
         * @param high   the same for the wall one sees: the lower of two, or the one of a river along an edge
         * @param open   which side of it is the lower one, seen up the river: 1 or -1
         * @param head   where the way points at its end, in radians
         * @param sum    what all the readings are worth together
         * @param turned which way the last curve went
         */
        private record Bend(List<double[]> points, double[] walls, double[] high, double[] open, double head, double sum, int turned) {
            double worth(int target) {
                return sum / Math.max(1, walls.length) + 60.0 * Math.min(1, (double) points.size() / target);
            }

            /** How high the walls stand along the stretch behind the mouth, on average. */
            double shown() {
                int count = Math.min(high.length, SHOWN / EACH);
                double all = 0;
                for (int i = 0; i < count; i++) all += Math.min(75, high[i]);
                return count == 0 ? 0 : all / count;
            }
        }

        private static final int EACH = 5;

        /** How high the lower wall has to stand over the mouth's water some way up the river, so it can climb there. */
        private double need(int s, boolean around) {
            if (around) return 2 + Math.min(look == Look.STAIR ? 16 : 6, (look == Look.STAIR ? 0.07 : 0.025) * s);
            return look == Look.STAIR ? 10 + Math.min(26, 0.22 * s) : 10 + Math.min(12, 0.05 * s);
        }

        /** The best way found up into the mountain, or null where it has no room for one. */
        private Bend wind(WatercourseTerrain terrain, SplittableRandom random, int target, boolean around) {
            double back = Math.toRadians(place.way) + Math.PI;
            Bend start = new Bend(List.of(new double[]{place.x + 0.5, place.z + 0.5}), new double[0], new double[0], new double[0], back, 0, 0);
            List<Bend> ways = new ArrayList<>();
            for (int i = 0; i < 2 * CURVES; i++) {
                // Around the mountain it turns aside right behind the mouth.
                double turn = around ? (i % 2 == 0 ? 1 : -1) * (35 + 60 * random.nextDouble()) : -40 + 80 * random.nextDouble();
                Bend first = curve(terrain, start, 26 + random.nextInt(16), Math.toRadians(turn), around);
                if (first != null) ways.add(first);
            }
            Bend best = null;
            // Curves no tighter than the river's width allows.
            double radius = 11 + 2.4 * half;
            while (!ways.isEmpty()) {
                ways.sort(Comparator.comparingDouble(way -> -way.worth(target)));
                if (ways.size() > WAYS) ways = new ArrayList<>(ways.subList(0, WAYS));
                for (Bend way : ways) if (best == null || way.worth(target) > best.worth(target)) best = way;
                List<Bend> longer = new ArrayList<>();
                for (Bend way : ways) {
                    if (way.points.size() >= target) continue;
                    for (int i = 0; i < CURVES; i++) {
                        int run = 22 + random.nextInt(22);
                        int side = random.nextDouble() < (around ? 0.5 : 0.35) ? way.turned : -way.turned;
                        // The edge of the mountain itself makes the curves of a river that follows it.
                        double much = around ? 0.1 + 0.9 * random.nextDouble() : 0.6 + 0.4 * random.nextDouble();
                        Bend next = curve(terrain, way, run, side * much * run / (1.5 * radius), around);
                        if (next != null) longer.add(next);
                    }
                }
                ways = longer;
            }
            return best;
        }

        /** A way with one more curve at its end, or null where the mountain ends or the river would meet itself. */
        private Bend curve(WatercourseTerrain terrain, Bend way, int run, double turn, boolean around) {
            List<double[]> points = new ArrayList<>(way.points);
            double[] walls = java.util.Arrays.copyOf(way.walls, (points.size() - 1 + run) / EACH);
            double[] high = java.util.Arrays.copyOf(way.high, walls.length);
            double[] open = java.util.Arrays.copyOf(way.open, walls.length);
            double x = points.getLast()[0];
            double z = points.getLast()[1];
            double head = way.head;
            double sum = way.sum;
            double outX = Math.cos(Math.toRadians(place.way));
            double outZ = Math.sin(Math.toRadians(place.way));
            for (int i = 1; i <= run; i++) {
                head = way.head + turn * WatercourseBanks.fade((double) i / run);
                x += Math.cos(head);
                z += Math.sin(head);
                points.add(new double[]{x, z});
                int s = points.size() - 1;
                if (s % EACH != 0) continue;
                double left = wall(terrain, x, z, head, 1);
                double right = wall(terrain, x, z, head, -1);
                double low = rough(terrain, x, z) - above;
                double side = around ? Math.max(left, right) : Math.min(left, right);
                high[s / EACH - 1] = side;
                open[s / EACH - 1] = left < right ? 1 : -1;
                // Along an edge the river lies in the slope, with just enough of it left to hold the water.
                double rim = around ? Math.min(low, Math.min(rim(terrain, x, z, head, 1), rim(terrain, x, z, head, -1))) : Math.min(side, low + 6);
                walls[s / EACH - 1] = rim;
                if (s > 24) {
                    if (rim < need(s, around) || !inside(x, z)
                            || Math.hypot(x - place.x, z - place.z) > LONGEST - 10) return null;
                    double ahead = (x - place.x) * outX + (z - place.z) * outZ;
                    if (ahead > -10 && Math.abs((z - place.z) * outX - (x - place.x) * outZ) < 60) return null;
                    for (int j = 0; j < s - 70; j += EACH) {
                        if (Math.hypot(points.get(j)[0] - x, points.get(j)[1] - z) < APART + 2 * half) return null;
                    }
                }
                if (around) {
                    double outer = Math.min(left, right);
                    // The lower the outer side, the better the view.
                    sum += Math.min(side, 60) - 1.6 * Math.clamp(outer - 5, 0, 40) + (rim < 2 ? 6 * (rim - 2) : 0);
                } else sum += Math.min(side, s <= SHOWN ? 75 : 50) + (low < 1 ? 6 * (low - 1) : 0) + (side < 8 ? side - 8 : 0);
            }
            return new Bend(points, walls, high, open, head, sum, turn < 0 ? -1 : 1);
        }

        /** How far the river lies above its mouth at each point of the way up, given how high its walls stand there. */
        private int[] rises(SplittableRandom random, int length, double[] walls) {
            int[] rise = new int[length + 1];
            int high = 0;
            int at = 20 + random.nextInt(look == Look.GATE ? 24 : 12);
            for (int k = 0; at < length - 16; k++) {
                int by = switch (look) {
                    case CLEFT -> 1 + random.nextInt(k == 0 ? 2 : 3);
                    case GATE -> 1 + random.nextInt(k == 0 ? 2 : 4);
                    case STAIR -> k < 2 ? 8 + random.nextInt(7) : 2 + random.nextInt(6);
                };
                // Only as high as the ground all the way beyond still leaves walls.
                double room = Double.MAX_VALUE;
                for (int i = at / EACH; i < walls.length; i++) room = Math.min(room, walls[i]);
                by = Math.min(by, (int) room - high - (around ? 1 : 9));
                if (by > 0) {
                    high += by;
                    for (int s = at; s <= length; s++) rise[s] = high;
                }
                at += 26 + random.nextInt(34);
            }
            return rise;
        }

        private double wall(WatercourseTerrain terrain, double x, double z, double head, int side) {
            double nx = -Math.sin(head) * side;
            double nz = Math.cos(head) * side;
            double near = half + 8;
            return (rough(terrain, x + nx * near, z + nz * near) + rough(terrain, x + nx * (near + 8), z + nz * (near + 8))) / 2
                    - above;
        }

        /** How high the ground right beside the river stands over the mouth's water. */
        private double rim(WatercourseTerrain terrain, double x, double z, double head, int side) {
            double away = (half + 4.5) * side;
            return ground(terrain, x - Math.sin(head) * away, z + Math.cos(head) * away) - above;
        }

        /** The point of the river's own line nearest a path point, or -1 past its end. */
        private int along(double x, double z) {
            int near = -1;
            double least = 9;
            for (int i = 0; i < line.size(); i++) {
                double d = Math.hypot(line.get(i)[0] - x, line.get(i)[1] - z);
                if (d < least) {
                    least = d;
                    near = i;
                }
            }
            return near;
        }

        /** Path points up to the foot of the great fall. */
        int upper;
        /** The path point where the river leaves the mountain. */
        int lip;

        /** Sets the water each path point may stand at. */
        void level(float[] xs, float[] zs, int[] ground) {
            int last = 0;
            places = new int[xs.length];
            for (int i = 0; i < xs.length; i++) {
                int at = along(xs[i], zs[i]);
                if (at < 0 || at >= line.size() - 1) break;
                places[i] = at;
                ground[i] = levels.get(at);
                if (at < mouth) lip = i + 1;
                last = i;
            }
            upper = last;
            for (int i = last + 1; i < ground.length; i++) ground[i] = Math.min(ground[i], below);
        }

        void widths(float[] half, int[] depth) {
            for (int i = 0; i < half.length; i++) {
                // Narrows and wide reaches follow each other all the way down.
                double wide = this.half * Math.clamp(0.95 + 1.1 * WatercourseBanks.noise(seed + 7, i / 19.0, 0.5)
                        + 1.5 * Math.max(0, WatercourseBanks.noise(seed + 8, i / 33.0, 0.5)), 0.5, 2.6);
                wide = Math.clamp(wide, 1, WIDEST);
                // The head lies in a pool of its own.
                if (i < 14) wide = Math.max(wide, this.half + 2.8 - 0.3 * i);
                // Out in the open the water gathers into a stream again.
                if (i > upper) {
                    double open = Math.min(1, (i - upper) / 30.0);
                    wide = Math.max(1.4, wide * 0.85 * (1 - open) + Math.min(wide * 0.8, 3.4) * open);
                }
                half[i] = (float) wide;
                depth[i] = wide >= 3.6 ? 4 : wide >= 1.6 ? 3 : 2;
            }
        }

        /** The falls of the course: single sheets as wide as the river, and nothing gathered or split. */
        List<Step> steps(List<Step> steps, float[] half) {
            List<Step> styled = new ArrayList<>();
            for (Step step : steps) {
                float width = half[Math.max(0, step.index() - 1)];
                styled.add(step.drop() <= 2 ? step.with(Style.CASCADE, width, 0, 0)
                        : step.with(Style.CURTAIN, step.drop() >= 6 ? width + 0.5F : width, 0, 0));
            }
            return styled;
        }

        /** The wall beside the water, or null further down the course, where the banks are those of any other. */
        Column bank(int index, int x, int z, double excess, WatercourseShape.Bank bank, WatercourseTheme theme, long course) {
            if (index > upper + 10) return null;
            int level = bank.level();
            double cap = level + 400;
            if (excess > REACH + 2) return Column.NONE;
            double broad = WatercourseBanks.noise(seed + 11, x / 19.0, z / 19.0);
            double ledge = WatercourseBanks.noise(seed + 12, x / 27.0, z / 27.0);
            int top = 0;
            while (++top <= 130 && excess >= worn(top, broad, ledge, x, level + top, z));
            if (top <= 130) cap = level + top - 1;
            double low = level + lowered(index, x, z, excess, ledge);
            // Soil and grass stay where the wall steps back far enough for them.
            int next = top;
            while (next <= top + 2 && excess + 1 >= worn(next, broad, ledge, x, level + next, z)) next++;
            boolean soft = next <= top + 2 || low < cap;
            cap = Math.min(cap, low);
            // Low ground beside the upper water is built up a little way out.
            double build = level - 1.3 * Math.max(0, excess - 3);
            return new Column(WatercourseFeature.Kind.BANK, level, 0, excess, WatercourseBanks.ease(excess, REACH + 2),
                    Math.max(build, Integer.MIN_VALUE / 2), cap, WALL, Integer.MIN_VALUE, 0, soft ? 1 : 0, theme, false, course);
        }

        /** How high the open side of a river along an edge is left over the water: a low rim, and more further out. */
        private double lowered(int index, int x, int z, double excess, double ledge) {
            if (!around || index >= places.length) return 400;
            int at = Math.clamp(places[index], 1, line.size() - 1);
            if (at >= mouth) return 400;
            double upX = line.get(at - 1)[0] - line.get(at)[0];
            double upZ = line.get(at - 1)[1] - line.get(at)[1];
            double side = Math.signum((x + 0.5 - line.get(at)[0]) * -upZ + (z + 0.5 - line.get(at)[1]) * upX);
            double much = side * open[at];
            if (much <= 0) return 400;
            // Both walls stand at the mouth, and at the head the river comes out of the mountain.
            double shut = Math.max(0, 1 - (mouth - at - 14) / 16.0) + Math.max(0, 1 - at / 14.0) + 2 * (1 - much);
            double rim = 2.5 + 2.5 * ledge + 1.5 * WatercourseBanks.noise(seed + 15, x / 9.0, z / 9.0);
            double hill = (0.35 * excess + 0.06 * excess * excess) * (1 + 0.55 * WatercourseBanks.noise(seed + 16, x / 13.0, z / 13.0));
            return Math.max(1, rim) + hill + 45 * shut;
        }

        /** How far from the water the wall stands back at a height over it. */
        private double worn(int up, double broad, double ledge, int x, int y, int z) {
            // Bulges and hollows as broad as they are high, so no edge runs up the whole wall.
            double rough = 1.5 * WatercourseBanks.noise(seed + 13, x / 11.0, y / 7.5, z / 11.0)
                    + 0.7 * WatercourseBanks.noise(seed + 14, x / 5.0, y / 4.0, z / 5.0);
            rough *= Math.min(1, up / 5.0);
            double from = switch (look) {
                case CLEFT -> 1.2 + 0.9 * broad + 0.12 * lean * up + shelf(up, first + 6 + 7 * ledge, 1.8);
                case GATE -> 2.6 + 2.2 * broad + 0.2 * lean * up + shelf(up, first + 5 * ledge, 2.2)
                        + shelf(up, first + 19 + 9 * ledge, 2.4);
                case STAIR -> 1.6 + 1.4 * broad + 0.16 * lean * up + shelf(up, first + 3 + 7 * ledge, 2.2);
            };
            return Math.clamp(from + rough, 0.2, REACH);
        }

        private double shelf(int up, double at, double wide) {
            return ledges * wide * WatercourseBanks.fade(Math.clamp((up - at) / 3, 0.0, 1.0));
        }

        double from(int x, int z) {
            double least = Double.MAX_VALUE;
            for (int i = 0; i < line.size(); i += 3) least = Math.min(least, Math.hypot(line.get(i)[0] - x, line.get(i)[1] - z));
            for (Node node : nodes) least = Math.min(least, Math.hypot(node.x() - x, node.z() - z));
            return least;
        }
    }

    /** The land some way out from a place. */
    private static double ahead(WatercourseTerrain terrain, Place place, int t) {
        double out = Math.toRadians(place.way);
        return ground(terrain, place.x + Math.cos(out) * t, place.z + Math.sin(out) * t);
    }

    /** The land between the places the game works its noise out at. */
    private static double ground(WatercourseTerrain terrain, double x, double z) {
        return LandGrid.height(terrain, 4, x, z);
    }

    /** The same from wider spaced readings, for looking at much of it. */
    private static double rough(WatercourseTerrain terrain, double x, double z) {
        return LandGrid.height(terrain, FINE, x, z);
    }

    /** The look of the course: that of the mountain's own rock, whatever the country around would ask for. */
    static WatercourseTheme theme(WatercourseTheme theme) {
        return switch (theme) {
            case SAVANNA, TRAVERTINE, CAVERN, BASALT, COASTAL -> WatercourseTheme.TEMPERATE;
            default -> theme;
        };
    }

    private static final FallRelief.Taste SHEET = new FallRelief.Taste(0.8, 0.35, 0, 0.4);

    /** The relief of its falls: one whole sheet over ledges, with as little bare rock standing in it as can be. */
    static FallRelief sheet(FallRelief.Site site, long seed) {
        FallRelief best = null;
        for (int go = 0; go < DRAWS && (best == null || best.poles() > 0); go++) {
            FallRelief relief = FallRelief.of(site, SHEET, WatercoursePlanner.mix(seed, go, 0));
            if (relief != null && (best == null || relief.poles() < best.poles())) best = relief;
        }
        return best;
    }

    /** The highest block of a wall that rests on enough rock, below thin roofs the cut has left over hollows. */
    static int firm(WorldGenLevel level, BlockPos.MutableBlockPos pos, Column column, int top) {
        int y = top;
        while (y > column.level() + 1) {
            int low = y;
            while (low > column.level() && y - low < LEAST_ROOF && !level.getBlockState(pos.setY(low)).isAir()) low--;
            if (low <= column.level() || y - low >= LEAST_ROOF) return y;
            while (low > column.level() && level.getBlockState(pos.setY(low)).isAir()) low--;
            y = low;
        }
        return y;
    }

    /**
     * Clears a column of the open cut. A flooded cave the cut runs through is opened with it, since rock put in place of
     * its water would hang in the air. Only water beyond the cut is walled off; {@link #plug} sees to that in its walls.
     */
    static void open(WorldGenLevel level, Column[][] field, int fx, int fz, BlockPos.MutableBlockPos pos, int from, int to) {
        for (int y = from; y <= to; y++) {
            BlockState state = level.getBlockState(pos.setY(y));
            if (state.isAir() || level instanceof ServerLevel && WaterfallCanopy.foliage(state)) continue;
            boolean borders = false;
            for (Direction side : Direction.Plane.HORIZONTAL) {
                Column beside = field[fx + side.getStepX()][fz + side.getStepZ()];
                boolean cut = beside.kind() != WatercourseFeature.Kind.NONE && beside.course() == field[fx][fz].course();
                if (!cut && level.getFluidState(pos.relative(side)).isSource()) borders = true;
            }
            level.setBlock(pos, borders ? WatercourseFeature.fill(level, pos) : Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    /** Turns to rock what water or lava a flooded cave has inside a wall of the cut, so that none runs out of it. */
    static void plug(WorldGenLevel level, BlockPos.MutableBlockPos pos, int from, int to) {
        for (int y = from; y <= to; y++) {
            if (level.getFluidState(pos.setY(y)).isSource()) {
                level.setBlock(pos, WatercourseFeature.fill(level, pos), Block.UPDATE_CLIENTS);
            }
        }
    }

    /** Whether a column belongs to one of the cliff rivers among some courses. */
    static boolean owns(List<WatercourseShape> shapes, Column column) {
        for (WatercourseShape shape : shapes) {
            if (shape.cliff != null && shape.course.cell().key() == column.course()) return true;
        }
        return false;
    }

    /**
     * Takes away what a dripstone cave grew in the water of a river cut through it, also under its falls. Returns how
     * many blocks that took.
     */
    static int drain(LevelChunk chunk, BlockPos.MutableBlockPos pos, Column column, int spill) {
        int drained = 0;
        for (int y = column.bed() + 1; y <= column.level() + SPIKES; y++) {
            BlockState state = chunk.getBlockState(pos.setY(y));
            boolean spike = state.is(Blocks.POINTED_DRIPSTONE);
            if (!spike && !state.is(Blocks.DRIPSTONE_BLOCK)) continue;
            // The ledges a fall runs over are the mountain's own rock, whatever that is.
            FallRelief.Face face = column.face();
            if (!spike && face != null && y >= face.from() && y <= face.top() && face.rock(y)) continue;
            BlockState water = y <= column.level() ? Blocks.WATER.defaultBlockState()
                    : y <= spill ? column.falling(y, spill) : Blocks.AIR.defaultBlockState();
            chunk.setBlockState(pos, water, Block.UPDATE_SKIP_ON_PLACE);
            drained++;
        }
        return drained;
    }

    /** Takes away what a dripstone cave grew on a wall that was cut open through it. Returns how many blocks that took. */
    static int scour(LevelChunk chunk, BlockPos.MutableBlockPos pos, Column column) {
        int scoured = 0;
        for (int y = column.level() + 1; y <= column.level() + SCOURED; y++) {
            BlockState state = chunk.getBlockState(pos.setY(y));
            // What lies right on the wall can hold a pool, so it stays as stone.
            boolean spike = state.is(Blocks.POINTED_DRIPSTONE);
            if (!spike && !state.is(Blocks.DRIPSTONE_BLOCK)) continue;
            boolean stays = !spike && y <= column.stand() + 1 || holdsPool(chunk, pos);
            chunk.setBlockState(pos, (stays ? Blocks.STONE : Blocks.AIR).defaultBlockState(), Block.UPDATE_SKIP_ON_PLACE);
            scoured++;
        }
        return scoured;
    }

    /** Whether water lies on a block or right beside it, so that taking the block away would let it out. */
    private static boolean holdsPool(LevelChunk chunk, BlockPos pos) {
        if (!chunk.getFluidState(pos.above()).isEmpty()) return true;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos beside = pos.relative(side);
            int cx = beside.getX() >> 4, cz = beside.getZ() >> 4;
            LevelChunk there = (pos.getX() >> 4) == cx && (pos.getZ() >> 4) == cz ? chunk
                    : chunk.getLevel().getChunkSource().getChunkNow(cx, cz);
            if (there != null && !there.getFluidState(beside).isEmpty()) return true;
        }
        return false;
    }

    /** Leaves a few heaps of fallen rock at the foot of the walls. */
    static void strew(WorldGenLevel level, Column column, int x, int z, BlockPos.MutableBlockPos pos) {
        if (column.excess() > 3 || WatercourseBanks.noise(level.getSeed() ^ SALT, x / 2.8, z / 2.8) < 0.5) return;
        int y = column.level() + 2;
        while (y >= column.level() && level.getBlockState(pos.set(x, y, z)).isAir()) y--;
        if (y < column.level() || y > column.level() + 1 || !WatercourseFeature.holds(level.getBlockState(pos))) return;
        if (!level.getBlockState(pos.set(x, y + 1, z)).isAir()) return;
        BlockState rock = WatercourseDecoration.lush(level, column.theme(), pos) ? Blocks.MOSSY_COBBLESTONE.defaultBlockState()
                : Blocks.COBBLESTONE.defaultBlockState();
        level.setBlock(pos, WatercourseBeds.fallen(level, pos, rock), Block.UPDATE_CLIENTS);
    }

    /** Whether soil lies on a wall here, where the ground was so high before: where it steps back far enough, or was hardly cut. */
    static boolean keepsSoil(Column column, int ground) {
        return column.stand() >= ground - 2 || column.floor() == 1;
    }

    static boolean wall(Column column) {
        return column.kind() == WatercourseFeature.Kind.BANK && column.sheer() == WALL;
    }
}
