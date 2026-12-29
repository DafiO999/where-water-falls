package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A planned underground river. It is made of strands, each a run of points one block apart with a water level and the
 * widths of the water and the cavern around it: the river itself, and side streams that fall into its halls. Halls are
 * free-form chambers with a lake. Everything the carver writes follows from these numbers alone, so every chunk
 * rebuilds the same river, while no two rivers share a layout.
 */
final class UndergroundRiver {
    enum Fall {
        /** One wide sheet. */
        CURTAIN,
        /** A sheet split by a rock standing in the lip. */
        TWIN,
        /** Two to four steps with narrow pools between them. */
        TIERS,
        /** A sheet in front of a dry hollow that can be walked through. */
        VEIL,
        /** The kinds from here on are made of finished falls by {@link CaveFalls}. Water that runs down a long smooth slope. */
        SLIDE,
        /** Wide pools one below the other, each running over into the next. */
        POOLS,
        /** A narrow fall into a round bowl worn into the rock. */
        BOWL,
        /** A lake that falls into a shaft from all sides. */
        RING,
        /** A lake that runs down along the wall of a shaft. */
        SPIRAL,
        /** Two rivers that fall into one lake. */
        PAIR,
        /** A stream that comes out of a hole high in a wall. */
        KEYHOLE,
        /** Many thin threads out of a wall. */
        WEEPING;

        /** How many of the kinds are drawn with a river: the first four. */
        static final int DRAWN = 4;
    }

    /**
     * A closed outline around a hall's middle: an ellipse, bent by a few waves of its own.
     *
     * @param stretch how much longer it is along {@code axis} than a circle, and narrower across it
     * @param facet   depth of the straight-sided corners of a geode
     */
    record Outline(double radius, double stretch, double axis, double two, double phaseTwo, double three,
                   double phaseThree, double facet, double phaseFacet) {
        double at(double angle) {
            double along = Math.cos(angle - axis) / stretch;
            double across = Math.sin(angle - axis) * stretch;
            double corner = (angle * 6 + phaseFacet) / Math.PI;
            double zigzag = Math.abs(corner - 2 * Math.floor(corner / 2) - 1) * 2 - 1;
            return radius / Math.sqrt(along * along + across * across)
                    * (1 + two * Math.cos(2 * angle + phaseTwo) + three * Math.cos(3 * angle + phaseThree)
                    + facet * zigzag);
        }

        double reach() {
            return radius * stretch * (1 + two + three + facet);
        }
    }

    /**
     * A hall around a lake.
     *
     * @param pool     the lake's water level
     * @param top      the height of the roof over the middle
     * @param tilt     how much higher the roof is on the side of {@code tiltAngle}
     * @param sharp    how the roof meets the walls: low for upright walls, high for a tent
     * @param terraces how many steps of shallow pools climb the side of {@code terraceAngle}
     * @param wraps    whether the hall reaches back around both sides of its fall, which then drops off a promontory
     * @param drop     the fall that feeds it, or -1
     */
    record Hall(double x, double z, Outline rim, Outline lake, int pool, int top, double tilt, double tiltAngle,
                double sharp, int terraces, double terraceAngle, boolean wraps, int drop, UndergroundTheme theme) {
        double lakeAt(double angle) {
            return Math.min(lake.at(angle), rim.at(angle) - 1.5);
        }

        /** The roof above a point {@code share} of the way from the middle to the wall. */
        int roof(double angle, double share) {
            if (share >= 1) return pool;
            double crown = (top - pool) * (1 + tilt * Math.cos(angle - tiltAngle) * share);
            return pool + (int) Math.round(crown * Math.pow(1 - share * share, sharp));
        }

        Hall themed(UndergroundTheme other) {
            return new Hall(x, z, rim, lake, pool, top, tilt, tiltAngle, sharp, terraces, terraceAngle, wraps, drop,
                    other);
        }

        Hall topped(int top) {
            return new Hall(x, z, rim, lake, pool, top, tilt, tiltAngle, sharp, terraces, terraceAngle, wraps, drop,
                    theme);
        }

        Hall moved(double dx, int dy, double dz) {
            return new Hall(x + dx, z + dz, rim, lake, pool + dy, top + dy, tilt, tiltAngle, sharp, terraces,
                    terraceAngle, wraps, drop, theme);
        }
    }

    /**
     * A drop in a strand.
     *
     * @param firstLip the last point above its first step
     * @param lip      the last point above its last step
     * @param skew     how far the lip slants, in blocks along the river for each block across it
     * @param bow      how far the lip bends back in the middle (a horseshoe) or forward
     * @param hall     the hall it falls into, or -1 for a cascade in a passage
     */
    record Drop(int firstLip, int lip, int upper, int pool, Fall kind, double skew, double bow, double jag, int hall) {
        int height() {
            return upper - pool;
        }

        /** How far the lip lies upstream of its usual place at a distance {@code side} across the river. */
        double shift(double side, double half, double noise) {
            double across = side / Math.max(1, half);
            return Math.clamp(skew * side + bow * (1 - Math.min(2, across * across)) + jag * noise, -6, 6);
        }
    }

    /** A run of points; the last point of an {@code open} strand is a lip over a hall. */
    record Strand(int from, int to, boolean open) {}

    /** A thin fall from the roof of a hall: a source at {@code y} in a chimney over the lake at {@code pool}. */
    record Spring(int x, int z, int y, int pool) {}

    /**
     * A watercourse of the surface that falls through the roof of the first hall and feeds the river.
     *
     * @param sink the shaft it falls down, which ends at the hall's lake
     * @param top  the surface of the pool above the shaft
     * @param pit  the colossal fall that comes down here through a wide hole, or null
     * @param circle the wide hole the water falls through from all sides in place of a shaft, or null
     * @param lost the brook that sinks here and comes out of a cliff again, or null
     */
    record Inflow(WatercourseShape.Sink sink, int top, ColossalFalls.Fall pit, CircleFalls.Circle circle, LostRivers.Way lost) {
        Inflow(WatercourseShape.Sink sink, int top, ColossalFalls.Fall pit, CircleFalls.Circle circle) {
            this(sink, top, pit, circle, null);
        }

        Inflow(WatercourseShape.Sink sink, int top) {
            this(sink, top, null, null);
        }

        Inflow(WatercourseShape.Sink sink, int top, ColossalFalls.Fall pit) {
            this(sink, top, pit, null);
        }

        Inflow(WatercourseShape.Sink sink, int top, CircleFalls.Circle circle) {
            this(sink, top, null, circle);
        }

        double away(double x, double z) {
            // As far from the rim of a hole as from the middle of a shaft two blocks wide.
            if (circle != null) return circle.beyond(x, z) + 2;
            double middle = Math.hypot(x - sink.x(), z - sink.z());
            // Everything keeps away from the edge of a wide hole as it does from a narrow one.
            return pit == null && sink.throat() == null ? middle : Math.max(0, middle - sink.radius());
        }

        boolean contains(int x, int z) {
            return circle != null ? circle.hole(x, z) : pit != null ? pit.hole(x, z) : sink.contains(x, z);
        }

        /** Whether a column is part of the hole a colossal fall comes down, which the watercourse on the surface makes. */
        boolean pit(int x, int z) {
            return pit != null && pit.hole(x, z);
        }
    }

    /** Rock standing in a hall: a pillar up to the roof, or an island rising {@code height} above the lake. */
    record Rock(double x, double z, double radius, int height) {
        boolean pillar() {
            return height < 0;
        }
    }

    /** Rock crossing the open space of a hall: an arch from wall to wall, or a giant crystal. */
    record Beam(double x0, double y0, double z0, double x1, double y1, double z1, double radius, double rise,
                boolean crystal) {}

    /**
     * A dry gallery from the shore of a hall up to the land, a point for every block of it.
     *
     * @param floor  the ground
     * @param height open blocks above the ground
     * @param sky    how high a gallery close under the land is open, or {@link Integer#MIN_VALUE} under a roof
     * @param hall   the hall it starts from
     * @param inner  the point up to which its rock looks like that hall's
     * @param mouth  how its last stretch comes out, or null while it is being drawn and for the tunnel to a hidden room
     */
    record Way(double[] x, double[] z, int[] floor, float[] half, int[] height, int[] sky, int hall, int inner,
               UndergroundMouth mouth) {
        int size() {
            return x.length;
        }

        boolean same(Way other) {
            return Arrays.equals(x, other.x) && Arrays.equals(z, other.z) && Arrays.equals(floor, other.floor)
                    && Arrays.equals(sky, other.sky)
                    && (mouth == null ? other.mouth == null : mouth.same(other.mouth));
        }

        Way with(UndergroundMouth mouth) {
            return new Way(x, z, floor, half, height, sky, hall, inner, mouth);
        }

        /** How far from one of its points it still reads or changes blocks. */
        double reach(int i) {
            boolean open = mouth != null && i >= mouth.lip() - 4;
            // A brook rises at most this far beside the edge of the overhang.
            double brook = open && mouth.brook() != null && i < mouth.lip() + 6 ? UndergroundMouth.BROOK_REACH : 0;
            return Math.max(half[i] + (open ? UndergroundMouth.REACH : 0), brook) + SHELL + 2;
        }
    }

    /**
     * An open shaft from the land into the roof of a hall.
     *
     * @param natural the height above which its walls are the land's own rock
     */
    record Shaft(double x, double z, Outline rim, int top, int natural) {}

    /** A pool in the mouth of a gallery, with the thin falls that feed it from the rock above. */
    record Seep(double x, double z, Outline rim, int level, List<Spring> springs) {}

    /** How far beyond its walls a river still reads or changes blocks. */
    static final int SHELL = 4;

    /** What a river keeps for each of its points. */
    static final class Points {
        final double[] x;
        final double[] z;
        /** The direction the water runs. */
        final double[] dx;
        final double[] dz;
        final int[] level;
        final float[] half;
        final float[] wall;
        /** Height of the roof above the water; 0 where the passage is flooded to the roof. */
        final int[] roof;
        final int[] depth;
        /** Half width of an island the river parts around. */
        final float[] isle;
        /** Share of the water that boulders stand in. */
        final float[] rough;
        /** The drop a point lies near, or -1. */
        final int[] drop;
        /** The hall whose look each stretch shares. */
        final int[] hall;

        Points(int size) {
            x = new double[size];
            z = new double[size];
            dx = new double[size];
            dz = new double[size];
            level = new int[size];
            half = new float[size];
            wall = new float[size];
            roof = new int[size];
            depth = new int[size];
            isle = new float[size];
            rough = new float[size];
            drop = new int[size];
            hall = new int[size];
        }

        int size() {
            return x.length;
        }

        /** The same points, with room for more after them. */
        Points copy(int size) {
            Points to = new Points(size);
            int kept = size();
            System.arraycopy(x, 0, to.x, 0, kept);
            System.arraycopy(z, 0, to.z, 0, kept);
            System.arraycopy(dx, 0, to.dx, 0, kept);
            System.arraycopy(dz, 0, to.dz, 0, kept);
            System.arraycopy(level, 0, to.level, 0, kept);
            System.arraycopy(half, 0, to.half, 0, kept);
            System.arraycopy(wall, 0, to.wall, 0, kept);
            System.arraycopy(roof, 0, to.roof, 0, kept);
            System.arraycopy(depth, 0, to.depth, 0, kept);
            System.arraycopy(isle, 0, to.isle, 0, kept);
            System.arraycopy(rough, 0, to.rough, 0, kept);
            System.arraycopy(drop, 0, to.drop, 0, kept);
            System.arraycopy(hall, 0, to.hall, 0, kept);
            return to;
        }

        /** Notes for each point of the strands the fall it lies near. */
        void mark(List<Strand> strands, List<Drop> drops) {
            Arrays.fill(drop, -1);
            for (Strand strand : strands) {
                for (int i = strand.from(); i <= strand.to(); i++) {
                    int nearest = Integer.MAX_VALUE;
                    for (int d = 0; d < drops.size(); d++) {
                        Drop fall = drops.get(d);
                        if (fall.lip() < strand.from() || fall.lip() > strand.to()) continue;
                        int away = i < fall.firstLip() ? fall.firstLip() - i : Math.max(0, i - fall.lip());
                        if (away < 8 && away < nearest) {
                            nearest = away;
                            drop[i] = d;
                        }
                    }
                }
            }
        }
    }

    final long key;
    private final UndergroundTheme.Look[] looks;
    final Points points;
    final List<Strand> strands;
    final List<Drop> drops;
    final List<Hall> halls;
    final List<Spring> springs;
    final List<Rock> rocks;
    final List<Beam> beams;
    final List<WaterfallEffects.Impact> impacts;
    /** Galleries from the land into the halls. */
    final List<Way> ways;
    final List<Shaft> shafts;
    final List<Seep> seeps;
    /** The watercourse that feeds the river from above, or null. */
    final Inflow inflow;
    /** The relief of each fall, by the last point above it; worked out by {@link UndergroundFeature}. */
    final java.util.Map<Integer, java.util.Optional<FallRelief>> reliefs = new java.util.concurrent.ConcurrentHashMap<>();
    /** Rings of rock in its halls, or null until the rest is settled. */
    volatile CaveRings rings;
    /** Its halls whose falls froze, set last of all. */
    volatile List<FrozenHalls.Frozen> frozen = List.of();
    /** How many places tested along the river open into a natural cave. */
    final int contacts;
    /** The hidden room off the river, or null. */
    final UndergroundTreasure.Room treasure;
    /** Chests that stand in its halls in plain sight. */
    final List<UndergroundFinds.Find> finds;
    /** Treasure rooms at its side streams, and the great one at the end of a long river. */
    final List<UndergroundRooms.Room> rooms;
    /** What lies around the chests of its rooms, by where they stand; worked out by {@link RoomDressing}. */
    final java.util.Map<BlockPos, List<RoomDressing.Piece>> dressings = new java.util.concurrent.ConcurrentHashMap<>();
    /** The falls that were made anew once the river was drawn; see {@link CaveFalls}. */
    final List<CaveFalls.Form> forms;
    /** Furthest any hall or passage reaches from the river's line. */
    private final double widest;
    final int minX;
    final int minZ;
    final int maxX;
    final int maxZ;
    /** Where the water that falls into the halls gathers. */
    final UndergroundPools pools;

    UndergroundRiver(long key, Points points, List<Strand> strands, List<Drop> drops, List<Hall> halls,
                     List<Spring> springs, List<Rock> rocks, List<Beam> beams,
                     List<WaterfallEffects.Impact> impacts, List<Way> ways, List<Shaft> shafts, List<Seep> seeps,
                     Inflow inflow, int contacts) {
        this(key, points, strands, drops, halls, springs, rocks, beams, impacts, ways, shafts, seeps, inflow, contacts,
                null);
    }

    UndergroundRiver(long key, Points points, List<Strand> strands, List<Drop> drops, List<Hall> halls,
                     List<Spring> springs, List<Rock> rocks, List<Beam> beams,
                     List<WaterfallEffects.Impact> impacts, List<Way> ways, List<Shaft> shafts, List<Seep> seeps,
                     Inflow inflow, int contacts, UndergroundTreasure.Room treasure) {
        this(key, points, strands, drops, halls, springs, rocks, beams, impacts, ways, shafts, seeps, inflow, contacts,
                treasure, List.of(), List.of(), List.of());
    }

    private UndergroundRiver(long key, Points points, List<Strand> strands, List<Drop> drops, List<Hall> halls,
                             List<Spring> springs, List<Rock> rocks, List<Beam> beams,
                             List<WaterfallEffects.Impact> impacts, List<Way> ways, List<Shaft> shafts, List<Seep> seeps,
                             Inflow inflow, int contacts, UndergroundTreasure.Room treasure,
                             List<UndergroundFinds.Find> finds, List<CaveFalls.Form> forms, List<UndergroundRooms.Room> rooms) {
        this.key = key;
        this.rooms = List.copyOf(rooms);
        this.forms = List.copyOf(forms);
        this.finds = List.copyOf(finds);
        this.treasure = treasure;
        this.inflow = inflow;
        this.seeps = List.copyOf(seeps);
        this.ways = List.copyOf(ways);
        this.shafts = List.copyOf(shafts);
        looks = new UndergroundTheme.Look[halls.size()];
        for (int i = 0; i < looks.length; i++) looks[i] = halls.get(i).theme().look(WatercoursePlanner.mix(key, i, 0));
        this.points = points;
        this.strands = List.copyOf(strands);
        this.drops = List.copyOf(drops);
        this.halls = List.copyOf(halls);
        this.springs = List.copyOf(springs);
        this.rocks = List.copyOf(rocks);
        this.beams = List.copyOf(beams);
        this.impacts = List.copyOf(impacts);
        this.contacts = contacts;
        double lowX = Double.MAX_VALUE;
        double lowZ = Double.MAX_VALUE;
        double highX = -Double.MAX_VALUE;
        double highZ = -Double.MAX_VALUE;
        double widest = 0;
        for (int i = 0; i < points.size(); i++) {
            double reach = points.wall[i] + SHELL + 2;
            widest = Math.max(widest, points.wall[i]);
            lowX = Math.min(lowX, points.x[i] - reach);
            lowZ = Math.min(lowZ, points.z[i] - reach);
            highX = Math.max(highX, points.x[i] + reach);
            highZ = Math.max(highZ, points.z[i] + reach);
        }
        for (Hall hall : halls) {
            double reach = hall.rim.reach() + SHELL + 2;
            widest = Math.max(widest, hall.rim.reach());
            lowX = Math.min(lowX, hall.x - reach);
            lowZ = Math.min(lowZ, hall.z - reach);
            highX = Math.max(highX, hall.x + reach);
            highZ = Math.max(highZ, hall.z + reach);
        }
        for (Way way : tunnels()) {
            for (int i = 0; i < way.size(); i++) {
                double reach = way.reach(i);
                lowX = Math.min(lowX, way.x[i] - reach);
                lowZ = Math.min(lowZ, way.z[i] - reach);
                highX = Math.max(highX, way.x[i] + reach);
                highZ = Math.max(highZ, way.z[i] + reach);
            }
        }
        for (UndergroundRooms.Room room : rooms) {
            double reach = room.reach() + SHELL + 2;
            lowX = Math.min(lowX, room.x() - reach);
            lowZ = Math.min(lowZ, room.z() - reach);
            highX = Math.max(highX, room.x() + reach);
            highZ = Math.max(highZ, room.z() + reach);
        }
        this.widest = widest;
        minX = (int) Math.floor(lowX);
        minZ = (int) Math.floor(lowZ);
        maxX = (int) Math.ceil(highX);
        maxZ = (int) Math.ceil(highZ);
        pools = UndergroundPools.of(this);
    }

    /** The same river with ways into it. */
    UndergroundRiver with(List<Way> ways, List<Shaft> shafts, List<Seep> seeps) {
        List<Spring> fed = new ArrayList<>(springs);
        List<WaterfallEffects.Impact> sounds = new ArrayList<>(impacts);
        for (Seep seep : seeps) {
            for (Spring spring : seep.springs) {
                fed.add(spring);
                sounds.add(new WaterfallEffects.Impact(new BlockPos(spring.x, seep.level + 1, spring.z), 1,
                        Math.clamp(spring.y - seep.level, 3, 192), Direction.NORTH));
            }
        }
        for (Way way : ways) {
            if (way.mouth.brook() != null && way.mouth.brook().impact() != null) sounds.add(way.mouth.brook().impact());
        }
        return new UndergroundRiver(key, points, strands, drops, halls, fed, rocks, beams, sounds, ways, shafts, seeps,
                inflow, contacts);
    }

    /** The same river with the watercourse that feeds it as that turned out. */
    UndergroundRiver under(Inflow inflow) {
        var river = new UndergroundRiver(key, points, strands, drops, halls, springs, rocks, beams, impacts, ways, shafts, seeps,
                inflow, contacts, treasure, finds, forms, rooms);
        river.frozen = frozen;
        System.arraycopy(looks, 0, river.looks, 0, looks.length);
        return river;
    }

    /** The same river with islands raised in its lakes and chests in plain sight. */
    UndergroundRiver with(List<Rock> rocks, List<UndergroundFinds.Find> finds) {
        return new UndergroundRiver(key, points, strands, drops, halls, springs, rocks, beams, impacts, ways, shafts, seeps,
                inflow, contacts, treasure, finds, forms, rooms);
    }

    /** The same river with treasure rooms at its side streams, and the hidden one as it is now. */
    UndergroundRiver with(List<UndergroundRooms.Room> rooms, UndergroundTreasure.Room treasure) {
        return new UndergroundRiver(key, points, strands, drops, halls, springs, rocks, beams, impacts, ways, shafts, seeps,
                inflow, contacts, treasure, finds, forms, rooms);
    }

    /** The same river with some of its falls made anew. */
    UndergroundRiver with(Points points, List<Strand> strands, List<Drop> drops, List<Hall> halls, List<Spring> springs, List<Rock> rocks,
                          List<Beam> beams, List<WaterfallEffects.Impact> impacts, List<CaveFalls.Form> forms) {
        return new UndergroundRiver(key, points, strands, drops, halls, springs, rocks, beams, impacts, ways, shafts, seeps,
                inflow, contacts, treasure, finds, forms, rooms);
    }

    /** How a hall and the passages beside it look. */
    /** Gives a hall whose falls froze its own rock, while the river is still being made. */
    void chill(int hall) {
        looks[hall] = UndergroundTheme.frozen(looks[hall]);
    }

    UndergroundTheme.Look look(int hall) {
        return looks[hall];
    }

    /** Whether lava runs in it instead of water. */
    boolean lava() {
        return halls.getFirst().theme() == UndergroundTheme.LAVA;
    }

    /** The length of the river itself, without its side streams. */
    int length() {
        return strands.getFirst().to + 1;
    }

    boolean intersects(int x0, int z0, int x1, int z1) {
        return maxX >= x0 && minX <= x1 && maxZ >= z0 && minZ <= z1;
    }

    /** The galleries, and the dry tunnel to a hidden room. */
    List<Way> tunnels() {
        if (treasure == null || treasure.way() == null) return ways;
        List<Way> all = new ArrayList<>(ways);
        all.add(treasure.way());
        return all;
    }

    /** The galleries and dry tunnels that pass through a block area. */
    List<Way> waysNear(int x0, int z0, int x1, int z1) {
        return tunnels().stream().filter(way -> {
            for (int i = 0; i < way.size(); i++) {
                double reach = way.reach(i);
                if (way.x[i] > x0 - reach && way.x[i] < x1 + reach && way.z[i] > z0 - reach && way.z[i] < z1 + reach) {
                    return true;
                }
            }
            return false;
        }).toList();
    }

    /** For each strand, the points near enough to a block area to shape any of its columns. */
    int[][] pointsNear(int x0, int z0, int x1, int z1) {
        int[][] near = new int[strands.size()][];
        for (int s = 0; s < near.length; s++) {
            Strand strand = strands.get(s);
            int[] found = new int[strand.to - strand.from + 1];
            int count = 0;
            for (int i = strand.from; i <= strand.to; i++) {
                double dx = Math.max(0, Math.max(x0 - points.x[i], points.x[i] - x1));
                double dz = Math.max(0, Math.max(z0 - points.z[i], points.z[i] - z1));
                // Halls reach further than the walls of the points inside them.
                double reach = widest + SHELL + 2;
                if (dx * dx + dz * dz <= reach * reach) found[count++] = i;
            }
            near[s] = java.util.Arrays.copyOf(found, count);
        }
        return near;
    }

    /** Smooth noise between -1 and 1, the same for every chunk. */
    static double noise(long seed, double x, double y, double z) {
        int x0 = (int) Math.floor(x);
        int y0 = (int) Math.floor(y);
        int z0 = (int) Math.floor(z);
        double fx = smooth(x - x0);
        double fy = smooth(y - y0);
        double fz = smooth(z - z0);
        double sum = 0;
        for (int corner = 0; corner < 8; corner++) {
            int dx = corner & 1;
            int dy = corner >> 1 & 1;
            int dz = corner >> 2;
            double weight = (dx == 0 ? 1 - fx : fx) * (dy == 0 ? 1 - fy : fy) * (dz == 0 ? 1 - fz : fz);
            if (weight > 0) sum += weight * value(seed + (y0 + dy) * 0x632BE59BD9B4E019L, x0 + dx, z0 + dz);
        }
        return sum;
    }

    private static double smooth(double t) {
        return t * t * (3 - 2 * t);
    }

    private static double value(long seed, int x, int z) {
        return (WatercoursePlanner.mix(seed, x, z) >> 11) * 0x1.0p-52;
    }
}
