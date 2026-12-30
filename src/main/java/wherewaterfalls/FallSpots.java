package wherewaterfalls;

import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;

/**
 * The spots the big kinds of falls share. Every square of the land has one spot at most, and draws which kind it looks
 * for first, so none of them crowds out the others and two big falls never stand in each other's way. Colossal falls,
 * great horseshoe falls and cliff rivers have places of their own that rank above these spots.
 */
final class FallSpots {
    static final int SQUARE = 1024;
    private static final long SALT = 0x46616C6C53706F74L;
    /** How much land stays between two big falls. */
    static final int APART = 40;
    /** How far the brook of a big fall may run out of its square. */
    static final int SPILL = SpiralFalls.LONGEST + APART;

    /** The kinds that share the spots, with how readily each is drawn: the smaller and simpler, the more. */
    enum Kind {
        TIERED(6, Setting.TIERED, Setting.TIERED_COMMON), CIRCLE(4, Setting.CIRCLE, Setting.CIRCLE_COMMON),
        SPIRAL(2, Setting.SPIRAL, Setting.SPIRAL_COMMON), TWIN(4, Setting.TWIN, Setting.TWIN_COMMON),
        RING(3, Setting.RING, Setting.RING_COMMON);

        private final double weight;
        final Setting on;
        final Setting common;

        Kind(double weight, Setting on, Setting common) {
            this.weight = weight;
            this.on = on;
            this.common = common;
        }

        boolean of(Object fall) {
            return switch (this) {
                case TIERED -> fall instanceof TieredFalls.Falls;
                case CIRCLE -> fall instanceof CircleFalls.Circle;
                case SPIRAL -> fall instanceof SpiralFalls.Spiral;
                case TWIN -> fall instanceof TwinFalls.Pair;
                case RING -> fall instanceof HorseshoeLakes.Lake;
            };
        }
    }

    /**
     * A big fall in the land.
     *
     * @param below the cell of the underground river it opens into, or null; such a river has room for one of them
     */
    record Spot(Object fall, List<Cell> cells, List<Integer> below, int minX, int minZ, int maxX, int maxZ) {
        static Spot of(Object fall) {
            if (fall instanceof TieredFalls.Falls falls) return around(fall, List.of(falls.cell), null, falls.minX, falls.minZ, falls.maxX, falls.maxZ,
                    falls.nodes());
            if (fall instanceof CircleFalls.Circle circle) return around(fall, List.of(circle.cell), cave(circle.site.x(), circle.site.z()),
                    circle.minX, circle.minZ, circle.maxX, circle.maxZ, circle.nodes());
            if (fall instanceof SpiralFalls.Spiral spiral) return around(fall, List.of(spiral.cell),
                    spiral.site.shaft() ? cave(spiral.site.x(), spiral.site.z()) : null, spiral.minX, spiral.minZ, spiral.maxX,
                    spiral.maxZ, spiral.nodes);
            if (fall instanceof ColossalFalls.Fall colossal) return around(fall, List.of(colossal.cell),
                    colossal.cave ? cave(colossal.site.x(), colossal.site.z()) : null, colossal.minX, colossal.minZ, colossal.maxX,
                    colossal.maxZ, colossal.nodes);
            if (fall instanceof HorseshoeLakes.Lake lake) return around(fall, List.of(lake.cell), null, lake.minX, lake.minZ, lake.maxX, lake.maxZ,
                    lake.nodes());
            if (fall instanceof TwinFalls.Pair pair) return around(fall, List.of(pair.cell, pair.cell2), null,
                    Math.min(pair.shape.minX, pair.shape2.minX), Math.min(pair.shape.minZ, pair.shape2.minZ),
                    Math.max(pair.shape.maxX, pair.shape2.maxX), Math.max(pair.shape.maxZ, pair.shape2.maxZ), List.of());
            throw new IllegalArgumentException("Not a big fall: " + fall);
        }

        private static Spot around(Object fall, List<Cell> cells, List<Integer> below, int minX, int minZ, int maxX, int maxZ,
                                   List<Node> way) {
            for (Node node : way) {
                minX = Math.min(minX, node.x());
                minZ = Math.min(minZ, node.z());
                maxX = Math.max(maxX, node.x());
                maxZ = Math.max(maxZ, node.z());
            }
            return new Spot(fall, cells, below, minX, minZ, maxX, maxZ);
        }

        private static List<Integer> cave(int x, int z) {
            return List.of(Math.floorDiv(x, UndergroundPlanner.CELL), Math.floorDiv(z, UndergroundPlanner.CELL));
        }

        /** Whether two of them are too close to stand side by side. */
        boolean meets(Spot other) {
            if (below != null && below.equals(other.below)) return true;
            for (Cell cell : cells) if (other.cells.contains(cell)) return true;
            return other.minX <= maxX + APART && minX <= other.maxX + APART && other.minZ <= maxZ + APART
                    && minZ <= other.maxZ + APART;
        }

        /** The land between two of them, in blocks. */
        double apart(Spot other) {
            return Math.hypot(Math.max(0, Math.max(other.minX - maxX, minX - other.maxX)),
                    Math.max(0, Math.max(other.minZ - maxZ, minZ - other.maxZ)));
        }

        /** Whether the big fall of another square may come near this one. */
        boolean mayMeet(int squareX, int squareZ) {
            // Those that open into one hall may lie further apart.
            int reach = below == null ? SPILL : Math.max(SPILL, UndergroundPlanner.CELL);
            return squareX * SQUARE <= maxX + reach && minX <= (squareX + 1) * SQUARE + reach
                    && squareZ * SQUARE <= maxZ + reach && minZ <= (squareZ + 1) * SQUARE + reach;
        }
    }

    private FallSpots() {}

    /** The cells that hold the course of a big fall. */
    static List<Cell> cells(Object fall) {
        return fall instanceof CliffRivers.Cut cut ? List.of(cut.cell) : Spot.of(fall).cells();
    }

    /** About the middle of a big fall, without the stream out of it where it has one. */
    static int[] middle(Object fall) {
        if (fall instanceof KeyholeFalls.Fall keyhole) return new int[]{keyhole.site.x(), keyhole.site.z()};
        if (fall instanceof CliffRivers.Cut cut) return new int[]{cut.nodes.get(cut.nodes.size() / 2).x(), cut.nodes.get(cut.nodes.size() / 2).z()};
        if (fall instanceof TieredFalls.Falls falls) return new int[]{falls.minX + falls.maxX >> 1, falls.minZ + falls.maxZ >> 1};
        if (fall instanceof CircleFalls.Circle circle) return new int[]{circle.site.x(), circle.site.z()};
        if (fall instanceof SpiralFalls.Spiral spiral) return new int[]{spiral.site.x(), spiral.site.z()};
        if (fall instanceof ColossalFalls.Fall colossal) return new int[]{colossal.site.x(), colossal.site.z()};
        if (fall instanceof HorseshoeLakes.Lake lake) return new int[]{lake.minX + lake.maxX >> 1, lake.minZ + lake.maxZ >> 1};
        Spot spot = Spot.of(fall);
        return new int[]{spot.minX + spot.maxX >> 1, spot.minZ + spot.maxZ >> 1};
    }

    /** The kinds in the order a square looks for them. */
    static Kind[] order(long seed, Settings settings, int squareX, int squareZ) {
        var random = new SplittableRandom(WatercoursePlanner.mix(seed ^ SALT, squareX, squareZ));
        Kind[] kinds = Kind.values();
        double[] drawn = new double[kinds.length];
        for (Kind kind : kinds) {
            // More of a kind means that it is looked for before the others more often. Fewer are left out once they are found.
            double more = Math.max(1, settings.common(kind.on, kind.common));
            drawn[kind.ordinal()] = Math.log(1 - random.nextDouble()) / (kind.weight * more);
        }
        Arrays.sort(kinds, Comparator.comparingDouble(kind -> -drawn[kind.ordinal()]));
        return kinds;
    }

    /** Which of two squares keeps its fall where they come too close; no two rank alike. */
    static boolean above(long seed, int x, int z, int otherX, int otherZ) {
        int order = Long.compare(WatercoursePlanner.mix(seed ^ SALT + 1, x, z), WatercoursePlanner.mix(seed ^ SALT + 1, otherX, otherZ));
        return order != 0 ? order > 0 : x != otherX ? x > otherX : z > otherZ;
    }

    /** Whether what is found within some blocks of one of some places could come into a block area. */
    static boolean near(List<int[]> spots, int reach, int minX, int minZ, int maxX, int maxZ) {
        for (int[] spot : spots) {
            if (spot[0] + reach >= minX && spot[0] - reach <= maxX && spot[1] + reach >= minZ && spot[1] - reach <= maxZ) {
                return true;
            }
        }
        return false;
    }

    /** Whether what is found near one of some places, but shifted by some blocks at most, could lie in a cell. */
    static boolean within(List<int[]> spots, int shift, Cell cell) {
        for (int[] spot : spots) {
            for (int dx = -shift; dx <= shift; dx += 2 * shift) {
                for (int dz = -shift; dz <= shift; dz += 2 * shift) {
                    if (WatercoursePlanner.cellAt(spot[0] + dx, spot[1] + dz).equals(cell)) return true;
                }
            }
        }
        return false;
    }
}
