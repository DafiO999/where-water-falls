package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.RoomDressing.Kind;
import wherewaterfalls.UndergroundFeature.Column;
import wherewaterfalls.UndergroundRiver.Beam;
import wherewaterfalls.UndergroundRiver.Drop;
import wherewaterfalls.UndergroundRiver.Fall;
import wherewaterfalls.UndergroundRiver.Hall;
import wherewaterfalls.UndergroundRiver.Outline;
import wherewaterfalls.UndergroundRiver.Points;
import wherewaterfalls.UndergroundRiver.Rock;
import wherewaterfalls.UndergroundRiver.Shaft;
import wherewaterfalls.UndergroundRiver.Spring;
import wherewaterfalls.UndergroundRiver.Strand;
import wherewaterfalls.UndergroundRiver.Way;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.function.BiConsumer;

/**
 * Small treasure rooms where the side streams of underground rivers rise: the stream comes out of one, or a short way leads
 * from its bank into one behind the rock. Whoever swims up the stream's fall finds them. In the last hall of a long river's
 * cave a larger one opens from the shore of the lake, with the great treasure in it.
 *
 * <p>They are dug once all else of the river has its place and change nothing about it.
 */
final class UndergroundRooms {
    /**
     * A room at the height of the water it opens to.
     *
     * @param strand the side stream it lies at, or -1 for the great one
     * @param ground the height of its ground and of that water
     * @param height open blocks over the ground in its middle
     * @param fromX  where the way in leaves the water, from where it bends past {@code bendX} to the middle of the room
     * @param half   half the width of the way in, or 0 where the stream rises in the room itself
     * @param toX    the direction from the chest to the way in
     * @param pool   the radius of a pool in it, or 0
     */
    record Room(int strand, Kind kind, int hall, double x, double z, int ground, Outline rim, int height, double fromX, double fromZ,
                double bendX, double bendZ, double half, int chestX, int chestZ, double toX, double toZ, double poolX, double poolZ,
                double pool) {
        boolean great() {
            return strand < 0;
        }

        BlockPos chest() {
            return new BlockPos(chestX, ground + 1 + rise(chestX, chestZ), chestZ);
        }

        Direction facing() {
            return Direction.getApproximateNearest(toX, 0, toZ);
        }

        /** How much higher than the way in the ground is. */
        private int rise(int px, int pz) {
            if (!kind.raised()) return 0;
            double dx = px - chestX;
            double dz = pz - chestZ;
            if (kind == Kind.HOARD) {
                double away = Math.hypot(dx, dz);
                // Some corners of the step are broken off, each room its own.
                double worn = (WatercoursePlanner.mix(chestX * 31L + chestZ, px, pz) & 3) * 0.25;
                return away < 1.2 || away < 1.5 && worn < 0.5 ? 2 : away + worn < 3.2 ? 1 : 0;
            }
            return dx * toX + dz * toZ < 0.7 ? 1 : 0;
        }

        /** A point of the way in, from 0 at the water to 1 in the middle of the room. */
        private double wayX(double t) {
            return (1 - t) * (1 - t) * fromX + 2 * t * (1 - t) * bendX + t * t * x;
        }

        private double wayZ(double t) {
            return (1 - t) * (1 - t) * fromZ + 2 * t * (1 - t) * bendZ + t * t * z;
        }

        private double beside(double px, double pz) {
            double least = Double.MAX_VALUE;
            for (int i = 0; i < PARTS; i++) {
                double a = i / (double) PARTS;
                double b = (i + 1) / (double) PARTS;
                least = Math.min(least, UndergroundTreasure.beside(wayX(a), wayZ(a), wayX(b), wayZ(b), px, pz));
            }
            return least;
        }

        /** The furthest any of it lies from its middle. */
        double reach() {
            return Math.max(rim.reach(), half == 0 ? 0 : Math.max(Math.hypot(fromX - x, fromZ - z), Math.hypot(bendX - x, bendZ - z)) + half) + 1;
        }

        /** How far a place lies outside the room and its way in, less than 0 inside. */
        double away(double px, double pz) {
            double chamber = Math.hypot(px - x, pz - z) - rim.at(Math.atan2(pz - z, px - x));
            return half == 0 ? chamber : Math.min(chamber, beside(px, pz) - half);
        }

        /** The way to the chest, which has to stay free. */
        private List<double[]> path() {
            List<double[]> path = new ArrayList<>();
            for (int i = 0; i <= PARTS; i++) path.add(new double[]{wayX(i / (double) PARTS), wayZ(i / (double) PARTS)});
            Direction front = facing();
            path.add(new double[]{chestX + 0.5 + front.getStepX(), chestZ + 0.5 + front.getStepZ()});
            return path;
        }

        RoomDressing.Place place() {
            return new RoomDressing.Place(kind, hall, chest(), facing(), path(), great() ? RoomDressing.HOARD : RoomDressing.FIND);
        }
    }

    private static final long SALT = 0x5374726561526F6DL;
    /** Share of the side streams a room is looked for at. Most of them have the rock for one. */
    private static final double SHARE = 0.55;
    private static final int TRIES = 70;
    /** Drawings of the great room, which get smaller and simpler. */
    private static final int GREAT_TRIES = 600;
    /** How many places for the great room are given up because a cave opens into them. */
    private static final int GREAT_CAVES = 40;
    private static final int PARTS = 6;
    /** No part of a room lies further from its middle. */
    private static final int FAR = 48;
    /** Rock kept between a room and everything else of the river. */
    private static final double APART = 3.5;
    /** Rock left above, and the rock over a place that no watercourse is expected to cut through. */
    private static final int COVER = 10;
    private static final int DEEP = 26;
    private static final int NONE = Integer.MIN_VALUE;

    private final UndergroundRiver river;
    private final WatercourseTerrain terrain;
    private final UndergroundPlanner planner;
    private final WatercourseTerrain.World world;
    private final Set<Long> cells;
    private final List<Room> rooms = new ArrayList<>();
    private final List<Kind> used = new ArrayList<>();

    private UndergroundRooms(UndergroundRiver river, WatercourseTerrain terrain, UndergroundPlanner planner, WatercourseTerrain.World world) {
        this.river = river;
        this.terrain = terrain;
        this.planner = planner;
        this.world = world;
        cells = LongRivers.cells(river);
        if (river.treasure != null) used.add(river.treasure.kind());
    }

    /**
     * The river with its treasure rooms.
     *
     * @param last the last hall of a long river's cave, or -1 for any other river
     */
    static UndergroundRiver dig(UndergroundRiver river, WatercourseTerrain terrain, UndergroundPlanner planner, WatercourseTerrain.World world, int last) {
        long start = System.nanoTime();
        UndergroundRiver dug = new UndergroundRooms(river, terrain, planner, world).dig(last);
        UndergroundTreasure.PLAN_NANOS.add(System.nanoTime() - start);
        return dug;
    }

    private UndergroundRiver dig(int last) {
        if (!terrain.settings().on(Setting.HOARDS)) return river;
        boolean chamber = river.treasure != null && river.treasure.hall() == last;
        if (last >= 0 && !chamber) {
            Hall hall = river.halls.get(last);
            if (Wanted.at(terrain.settings(), Setting.HOARDS_COMMON, world.seed(), block(hall.x()), block(hall.z()))) great(last);
        }
        // Nobody swims up a fall of lava.
        for (int s = 1; s < river.strands.size() && !river.lava(); s++) if (rises(river, s)) stream(s);
        if (rooms.isEmpty() && !chamber) return river;
        return river.with(rooms, chamber ? river.treasure.great() : river.treasure);
    }

    /** Whether a strand is a side stream that rises at its first point, not an arm of the river or a tunnel. */
    static boolean rises(UndergroundRiver river, int strand) {
        Strand stream = river.strands.get(strand);
        return strand > 0 && stream.open() && river.points.drop[stream.to()] >= 0
                && river.drops.get(river.points.drop[stream.to()]).kind() != Fall.PAIR;
    }

    // --- at the head of a side stream

    private void stream(int index) {
        Points points = river.points;
        Strand strand = river.strands.get(index);
        int from = strand.from();
        var random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ SALT, block(points.x[from]), block(points.z[from])));
        if (random.nextDouble() >= SHARE * terrain.settings().share(Setting.HOARDS_COMMON)) return;
        int hall = river.drops.get(points.drop[strand.to()]).hall();
        UndergroundTheme theme = river.halls.get(hall).theme();
        int caves = 0;
        for (int i = 0; i < TRIES && caves < 6; i++) {
            SplittableRandom own = random.split();
            Room room = draw(index, hall, theme, own, 1 - i / (double) TRIES);
            if (room == null || !clear(room, index, -1)) continue;
            // Reading the caves of the land is slow, so that comes last.
            if (!covered(room) || !walks(room)) continue;
            if (caved(room)) {
                caves++;
                continue;
            }
            rooms.add(room);
            used.add(room.kind);
            return;
        }
    }

    /**
     * Draws a room at a stream.
     *
     * @param ease from 1 for the first drawings to 0 for the last, which are hardly more than a niche
     */
    private Room draw(int index, int hall, UndergroundTheme theme, SplittableRandom random, double ease) {
        Points points = river.points;
        Strand strand = river.strands.get(index);
        int from = strand.from();
        double size = 1.8 + random.nextDouble() * (0.4 + 2.2 * ease);
        double heading = Math.atan2(points.dz[from], points.dx[from]);
        boolean around = size > 2.6 && random.nextDouble() < 0.35;
        int at = from;
        double way;
        double out;
        double half = 0;
        if (around) {
            // The stream rises at the foot of one wall and the chest stands at the other.
            way = heading + Math.PI + between(random, -1, 1);
            out = points.half[from] * 0.7 + size * 0.75;
        } else {
            if (random.nextDouble() < 0.4) {
                way = heading + Math.PI + between(random, -1.1, 1.1);
            } else {
                at = from + random.nextInt(Math.max(1, (strand.to() - from) * 3 / 5));
                way = Math.atan2(points.dz[at], points.dx[at]) + (random.nextBoolean() ? 1 : -1) * between(random, 1.1, 2);
            }
            half = between(random, 0.85, 1.25);
            out = points.half[at] + between(random, 0.6, 1.4 + 4.5 * ease) + size;
        }
        double x = points.x[at] + Math.cos(way) * out;
        double z = points.z[at] + Math.sin(way) * out;
        double bend = between(random, -0.3, 0.3) * Math.max(0, out - size);
        Kind kind = RoomDressing.draw(theme, size, used, 0, random);
        Outline rim = rim(size, random);
        int height = Math.max(kind.raised() ? 5 : 4, 3 + (int) Math.round(size * between(random, 0.4, 0.9)));
        double turn = way + between(random, -1.1, 1.1);
        double back = rim.at(turn) - between(random, 1, 1.4);
        return room(index, kind, hall, x, z, points.level[at], rim, height, points.x[at], points.z[at],
                (points.x[at] + x) / 2 - Math.sin(way) * bend, (points.z[at] + z) / 2 + Math.cos(way) * bend, half,
                x + Math.cos(turn) * back, z + Math.sin(turn) * back,
                !around && kind == Kind.SUNKEN && size > 2.3 ? between(random, 0.8, 1.5) : 0, random);
    }

    private static Outline rim(double size, SplittableRandom random) {
        return new Outline(size, between(random, 1, 1.3), between(random, 0, Math.PI), between(random, 0, 0.1), between(random, 0, 6.28),
                between(random, 0, 0.12), between(random, 0, 6.28), 0, 0);
    }

    /** A room with a chest at a place and, unless its radius is 0, a pool away from that and from the way in. */
    private static Room room(int strand, Kind kind, int hall, double x, double z, int ground, Outline rim, int height, double fromX, double fromZ,
                             double bendX, double bendZ, double half, double chestX, double chestZ, double pool, SplittableRandom random) {
        int cx = block(chestX);
        int cz = block(chestZ);
        // Towards the middle of the room or, where that is the chest's own place, the way in.
        double toX = x - cx - 0.5;
        double toZ = z - cz - 0.5;
        if (Math.hypot(toX, toZ) < 1) {
            toX = bendX - cx - 0.5;
            toZ = bendZ - cz - 0.5;
        }
        double run = Math.max(1e-6, Math.hypot(toX, toZ));
        var room = new Room(strand, kind, hall, x, z, ground, rim, height, fromX, fromZ, bendX, bendZ, half, cx, cz, toX / run, toZ / run, 0, 0, 0);
        if (pool == 0) return room;
        List<double[]> path = room.path();
        for (int i = 0; i < 30; i++) {
            double angle = random.nextDouble() * Math.PI * 2;
            double away = Math.max(0, rim.at(angle) - pool * 0.6) * Math.sqrt(random.nextDouble());
            double px = x + Math.cos(angle) * away;
            double pz = z + Math.sin(angle) * away;
            boolean free = Math.hypot(px - cx - 0.5, pz - cz - 0.5) > pool + (kind == Kind.HOARD ? 3.6 : 1.9);
            for (int k = 0; k + 1 < path.size(); k++) {
                free &= UndergroundTreasure.beside(path.get(k)[0], path.get(k)[1], path.get(k + 1)[0], path.get(k + 1)[1], px, pz) > pool + 0.9;
            }
            if (free) return new Room(strand, kind, hall, x, z, ground, rim, height, fromX, fromZ, bendX, bendZ, half, cx, cz, toX / run, toZ / run, px, pz, pool);
        }
        return room;
    }

    // --- in the last hall of a long river

    /** Opens a room from the shore of a hall's lake for the great treasure. */
    private void great(int index) {
        Hall hall = river.halls.get(index);
        var random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ SALT, index, 1));
        int caves = 0;
        for (int i = 0; i < GREAT_TRIES; i++) {
            SplittableRandom own = random.split();
            double ease = 1 - i / (double) GREAT_TRIES;
            double angle = own.nextDouble() * Math.PI * 2;
            double size = 3.6 + own.nextDouble() * (0.6 + 2.6 * ease);
            Outline rim = rim(size, own);
            double shore = hall.lakeAt(angle) * 0.96;
            double out = hall.rim().at(angle) + 2.5 + between(own, 0.5, 1 + 5 * ease) + rim.reach();
            double x = hall.x() + Math.cos(angle) * out;
            double z = hall.z() + Math.sin(angle) * out;
            double bend = between(own, -0.12, 0.12) * (out - shore);
            double middle = (out + shore) / 2;
            double turn = angle + between(own, -0.6, 0.6);
            double back = rim.at(turn) - between(own, 1.6, 2.2);
            Room room = room(-1, Kind.HOARD, index, x, z, hall.pool(), rim, 6 + (int) Math.round(size * between(own, 0.3, 0.8)),
                    hall.x() + Math.cos(angle) * shore, hall.z() + Math.sin(angle) * shore,
                    hall.x() + Math.cos(angle) * middle - Math.sin(angle) * bend, hall.z() + Math.sin(angle) * middle + Math.cos(angle) * bend,
                    between(own, 1.4, 1.6 + 0.9 * ease), x + Math.cos(turn) * back, z + Math.sin(turn) * back,
                    size > 4.2 ? between(own, 1, 1.6) : 0, own);
            if (hall.terraces() > 0 && Math.cos(angle - hall.terraceAngle()) > -0.1 || !clear(room, -1, index) || !covered(room) || !walks(room)) continue;
            // Better one that a cave opens into than none.
            if (caves < GREAT_CAVES && caved(room)) {
                caves++;
                continue;
            }
            rooms.add(room);
            return;
        }
    }

    // --- what is in the way

    /**
     * Whether a room keeps clear of the river, all that comes into it and other rooms.
     *
     * @param own  the strand it may touch, or -1
     * @param open the hall its way in starts from, or -1
     */
    private boolean clear(Room room, int own, int open) {
        double reach = room.reach();
        if (reach + 3 > FAR) return false;
        for (int side = 0; side < 4; side++) {
            double edge = reach + UndergroundRiver.SHELL + 2;
            if (!cells.contains(WatercourseTerrain.key(Math.floorDiv(block(room.x + (side % 2 == 0 ? -edge : edge)), UndergroundPlanner.CELL),
                    Math.floorDiv(block(room.z + (side < 2 ? -edge : edge)), UndergroundPlanner.CELL)))) return false;
        }
        Points points = river.points;
        double chestX = room.chestX + 0.5;
        double chestZ = room.chestZ + 0.5;
        for (int s = 0; s < river.strands.size(); s++) {
            Strand strand = river.strands.get(s);
            for (int i = strand.from(); i <= strand.to(); i++) {
                double x = points.x[i];
                double z = points.z[i];
                if (Math.hypot(x - room.x, z - room.z) > reach + points.wall[i] + APART + 2) continue;
                if (s != own) {
                    // On the lake of its hall the river only has to leave the way in alone.
                    boolean lake = open >= 0 && points.level[i] == room.ground && inside(river.halls.get(open), x, z);
                    if (room.away(x, z) < (lake ? points.half[i] * 0.5 : points.wall[i] + APART)) return false;
                    continue;
                }
                if (Math.hypot(x - chestX, z - chestZ) < points.half[i] + 2.4) return false;
                double wall = Math.hypot(x - room.x, z - room.z) - room.rim.at(Math.atan2(z - room.z, x - room.x));
                if (room.half > 0 ? wall < points.half[i] + 0.4 : i > strand.to() - 6 && wall < points.wall[i]) return false;
            }
        }
        for (int h = 0; h < river.halls.size(); h++) {
            Hall hall = river.halls.get(h);
            if (Math.hypot(hall.x() - room.x, hall.z() - room.z) > reach + hall.rim().reach() + APART + 2) continue;
            for (int side = 0; side < 16; side++) {
                double angle = side * Math.PI / 8;
                double away = room.rim.at(angle);
                if (Math.hypot(room.x + Math.cos(angle) * away - hall.x(), room.z + Math.sin(angle) * away - hall.z())
                        < hall.rim().at(Math.atan2(room.z + Math.sin(angle) * away - hall.z(), room.x + Math.cos(angle) * away - hall.x())) + APART) return false;
            }
            if (h == open) continue;
            for (int i = 0; i <= PARTS && room.half > 0; i++) {
                double x = room.wayX(i / (double) PARTS) - hall.x();
                double z = room.wayZ(i / (double) PARTS) - hall.z();
                if (Math.hypot(x, z) < hall.rim().at(Math.atan2(z, x)) + room.half + 2) return false;
            }
        }
        for (Way way : river.tunnels()) {
            for (int i = 0; i < way.size(); i++) {
                double room2 = Math.hypot(way.x()[i] - room.x, way.z()[i] - room.z);
                if (room2 < reach + way.reach(i) + 2 && room.away(way.x()[i], way.z()[i]) < way.reach(i) - UndergroundRiver.SHELL + 0.5) return false;
            }
        }
        for (Shaft shaft : river.shafts) if (room.away(shaft.x(), shaft.z()) < shaft.rim().reach() + APART + 2) return false;
        for (CaveFalls.Form form : river.forms) {
            for (int i = 0; i <= PARTS; i++) if (form.near(room.wayX(i / (double) PARTS), room.wayZ(i / (double) PARTS), room.half + 1.5) && (open >= 0 || i > 1)) return false;
            if (form.near(room.x, room.z, room.rim.reach() + 2)) return false;
        }
        for (Room other : rooms) if (Math.hypot(other.x - room.x, other.z - room.z) < other.reach() + reach + 2) return false;
        if (river.inflow != null && river.inflow.away(room.x, room.z) < reach + 8) return false;
        return open < 0 || entered(room, river.halls.get(open));
    }

    /** Whether nothing stands or falls in a hall where the way into the great room starts. */
    private boolean entered(Room room, Hall hall) {
        for (Rock rock : river.rocks) if (room.away(rock.x(), rock.z()) < rock.radius() + 1.5) return false;
        for (Spring spring : river.springs) if (room.away(spring.x() + 0.5, spring.z() + 0.5) < 4) return false;
        for (Beam beam : river.beams) {
            for (double t = 0; t <= 1; t += 0.05) {
                double y = beam.y0() + (beam.y1() - beam.y0()) * t;
                if (y < hall.pool() + 9 && room.away(beam.x0() + (beam.x1() - beam.x0()) * t, beam.z0() + (beam.z1() - beam.z0()) * t) < beam.radius() * 1.4 + 0.5) return false;
            }
        }
        for (Drop drop : river.drops) {
            int lip = drop.lip();
            for (int ahead = 0; ahead <= 6; ahead += 2) {
                if (room.away(river.points.x[lip] + river.points.dx[lip] * ahead, river.points.z[lip] + river.points.dz[lip] * ahead)
                        < river.points.half[lip] + 3) return false;
            }
        }
        return true;
    }

    private static boolean inside(Hall hall, double x, double z) {
        return Math.hypot(x - hall.x(), z - hall.z()) < hall.rim().at(Math.atan2(z - hall.z(), x - hall.x()));
    }

    /** Whether enough rock lies over a room, which no structure and no watercourse of the surface needs. */
    private boolean covered(Room room) {
        if (planner.blocked(terrain, block(room.x), block(room.z), room.ground)) return false;
        List<int[]> spots = new ArrayList<>();
        int top = room.ground + room.height + 1;
        for (int side = -1; side < 6; side++) {
            double away = side < 0 ? 0 : room.rim.at(side * Math.PI / 3);
            double x = room.x + Math.cos(side * Math.PI / 3) * away;
            double z = room.z + Math.sin(side * Math.PI / 3) * away;
            int ground = UndergroundPlanner.ground(terrain, x, z);
            if (ground - COVER < top) return false;
            if (ground - top <= DEEP) spots.add(new int[]{block(x), block(z), top});
        }
        return spots.isEmpty() || !planner.surface().crosses(spots, river.inflow);
    }

    /** Whether a natural cave would open the room, or water run into it. */
    private boolean caved(Room room) {
        if (caved(block(room.x), block(room.z), room) || caved(room.chestX, room.chestZ, room)) return true;
        for (int side = 0; side < 4 && room.great(); side++) {
            double angle = side * Math.PI / 2;
            double away = room.rim.at(angle);
            if (caved(block(room.x + Math.cos(angle) * away), block(room.z + Math.sin(angle) * away), room)) return true;
        }
        return false;
    }

    private boolean caved(int x, int z, Room room) {
        NoiseColumn column = world.generator().getBaseColumn(x, z, world.heights(), world.random());
        for (int y = room.ground - 1; y <= room.ground + room.height; y += 2) {
            // Some versions leave the world's default rock out of the column.
            BlockState state = column.getBlock(y);
            if (state != null && (state.isAir() || !state.getFluidState().isEmpty())) return true;
        }
        return false;
    }

    /** Whether the chest has its place in the ground as it will be and one can walk to it out of the water. */
    private boolean walks(Room room) {
        var ground = new UndergroundFinds.Ground(river, block(room.x), block(room.z), (int) room.reach() + 6) {
            @Override
            Column made(int x, int z) {
                return shape(river, room, super.made(x, z), x, z);
            }
        };
        int floor = ground.floor(room.chestX, room.chestZ);
        BlockPos chest = room.chest();
        if (floor != chest.getY() - 1 || ground.column(room.chestX, room.chestZ).roof() < chest.getY() + 1) return false;
        for (Direction side : Direction.Plane.HORIZONTAL) if (ground.wet(room.chestX + side.getStepX(), room.chestZ + side.getStepZ())) return false;
        int x = room.chestX + room.facing().getStepX();
        int z = room.chestZ + room.facing().getStepZ();
        int front = ground.floor(x, z);
        return front != NONE && Math.abs(front - floor) <= 1 && ground.reached(x, z, front, room.pool == 0 ? null
                : (px, pz) -> Math.hypot(px + 0.5 - room.poolX, pz + 0.5 - room.poolZ) < room.pool + 1.5);
    }

    // --- in the world

    /** Opens the rooms and the ways into them. */
    static Column shape(UndergroundRiver river, Column column, int x, int z) {
        for (Room room : river.rooms) {
            if (Math.abs(x - room.x) < FAR && Math.abs(z - room.z) < FAR) column = shape(river, room, column, x, z);
        }
        return column;
    }

    private static Column shape(UndergroundRiver river, Room room, Column column, int x, int z) {
        double cx = x + 0.5;
        double cz = z + 0.5;
        double away = Math.hypot(cx - room.x, cz - room.z);
        if (away > room.reach() + 3 || column != null && column.wet()) return column;
        double fine = UndergroundRiver.noise(river.key ^ SALT, x / 2.5, room.ground / 4.0, z / 2.5);
        double rim = room.rim.at(Math.atan2(cz - room.z, cx - room.x));
        double share = Math.max(0, away + fine * 0.5) / rim;
        double beside = room.half == 0 ? Double.MAX_VALUE : room.beside(cx, cz) + fine * 0.25;
        Direction front = room.facing();
        // The chest and the place before it.
        boolean kept = x == room.chestX && z == room.chestZ || x == room.chestX + front.getStepX() && z == room.chestZ + front.getStepZ();
        if (share >= 1 && beside >= room.half && !kept) {
            // Its walls wear the hall's rock too.
            return column == null && (away < rim + 2.2 || beside < room.half + 2.2)
                    ? new Column(true, room.ground, NONE, NONE, room.ground + 1, NONE, 0, NONE, river.look(room.hall)) : column;
        }
        if (room.pool > 0 && share < 1 && (column == null || column.solid())
                && Math.hypot(cx - room.poolX, cz - room.poolZ) + fine * 0.3 < room.pool) {
            return new Column(false, room.ground - 1, room.ground, NONE, room.ground + 3, NONE, 0, NONE, river.look(room.hall));
        }
        int rise = share < 1 || kept ? room.rise(x, z) : 0;
        int floor = room.ground + rise;
        int roof = room.ground + 3;
        if (share < 1) roof += (int) Math.round((room.height - 3) * Math.sqrt(1 - share * share) + fine * 0.4);
        roof = Math.max(roof, floor + 3);
        if (column == null || column.solid()) return new Column(false, floor, NONE, NONE, roof, NONE, 0, NONE, river.look(room.hall));
        return new Column(false, floor, NONE, NONE, Math.max(column.roof(), roof), column.behind(), column.ledge(), NONE,
                column.low(), column.high(), column.gem(), column.look(), column.natural(), column.outside(), false);
    }

    /** Whether a place belongs to a room, so that nothing but its own dressing stands there. */
    static boolean near(UndergroundRiver river, int x, int z) {
        for (Room room : river.rooms) {
            if (Math.abs(x - room.x) < FAR && Math.abs(z - room.z) < FAR && room.away(x + 0.5, z + 0.5) < 0.8) return true;
        }
        return false;
    }

    static void furnish(UndergroundRiver river, Column[][] field, int x0, int z0, BlockGetter level, BiConsumer<BlockPos, BlockState> writer, boolean again) {
        for (Room room : river.rooms) {
            if (room.x + room.reach() < x0 || room.x - room.reach() > x0 + 16 || room.z + room.reach() < z0 || room.z - room.reach() > z0 + 16) continue;
            RoomDressing.lay(river, room.place(), field, x0, z0, level, writer, again);
        }
    }

    // --- helpers

    private static double between(SplittableRandom random, double low, double high) {
        return low + random.nextDouble() * (high - low);
    }

    private static int block(double value) {
        return (int) Math.floor(value);
    }
}
