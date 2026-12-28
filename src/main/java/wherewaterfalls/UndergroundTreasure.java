package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.UndergroundRiver.Beam;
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
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiConsumer;

/**
 * Hides a treasure room beside some underground rivers: a small chamber with a pool of its own and a chest on its
 * shore, at the end of a tunnel that leaves one of the river's halls. The hall, the tunnel, the chamber and what
 * stands in it are drawn anew for every river; {@link RoomDressing} says what lies around the chest.
 *
 * <p>The chamber a flooded passage leads to from a river's last lake is such a room too, unless a gallery or a skylight
 * opens into it. The room is planned after the rest of the river and keeps clear of it, so it never changes a river.
 */
final class UndergroundTreasure {
    /** How a room is reached. */
    enum Tunnel {
        /** Under water all the way, short enough for one breath. */
        FLOODED,
        /** A low, narrow brook with air above it. */
        BROOK,
        /** A brook whose roof dips under the water for a stretch. */
        SUMP,
        /** A dry crack that climbs or drops from the hall's shore. */
        CRACK
    }

    /**
     * A treasure room.
     *
     * @param hall   the river's hall that is the room
     * @param way    the tunnel, if it is dry; one with water in it is a strand of the river
     * @param x      the chest's place
     * @param ground the height of the ground around the block the chest stands on
     * @param toX    the direction from the chest to the water, or to the way in
     * @param reach  how far level ground goes on from the chest in that direction
     * @param kind   what is around the chest
     */
    record Room(int hall, Tunnel tunnel, Way way, int x, int z, int ground, double toX, double toZ, double reach, RoomDressing.Kind kind) {
        BlockPos chest() {
            return new BlockPos(x, ground + (kind.raised() ? 2 : 1), z);
        }

        /** The same room with the great treasure of a long river in it. */
        Room great() {
            return new Room(hall, tunnel, way, x, z, ground, toX, toZ, reach, RoomDressing.Kind.HOARD);
        }

        private RoomDressing.Place place() {
            double far = Math.max(2, reach + 1);
            return new RoomDressing.Place(kind, hall, chest(), facing(), List.of(new double[]{x + 0.5, z + 0.5},
                    new double[]{x + 0.5 + toX * far, z + 0.5 + toZ * far}),
                    kind == RoomDressing.Kind.HOARD ? RoomDressing.HOARD : RoomDressing.TREASURE);
        }

        Direction facing() {
            return Direction.getApproximateNearest(toX, 0, toZ);
        }

        /** How far a place lies from the chest and the level ground before it. */
        double away(double px, double pz) {
            return beside(x + 0.5, z + 0.5, x + 0.5 + toX * reach, z + 0.5 + toZ * reach, px, pz);
        }

        boolean same(Room other) {
            return other != null && chest().equals(other.chest()) && hall == other.hall && tunnel == other.tunnel
                    && toX == other.toX && toZ == other.toZ && reach == other.reach && kind == other.kind
                    && (way == null ? other.way == null : other.way != null && way.same(other.way));
        }
    }

    private static final long SALT = 0x5472656173757265L;
    private static final long KIND_SALT = 0x4B696E64L;
    /** How likely the old stand between two lights is, compared to the weights of the other kinds. */
    private static final double SHRINE = 3;
    /** Share of the rivers without a flooded passage at their end that get a room, where one fits. */
    private static final double CHANCE = 0.3;
    private static final int TRIES = 90;
    /** How many places are read for caves, which is slow, before the best is taken. */
    private static final int COMPARED = 3;
    /** Rock kept between a room or its tunnel and everything else of the river. */
    private static final int APART = 6;
    /** Rock left above, and the lowest water above the bottom of the world, as for the river itself. */
    private static final int COVER = 12;
    private static final int LOWEST = 14;
    /** Blocks a room stays inside its cell. */
    private static final int MARGIN = 16;
    /** Rock over a place that no watercourse is expected to cut through. */
    private static final int DEEP = 26;

    static final LongAdder PLAN_NANOS = new LongAdder();

    private final UndergroundRiver river;
    private final WatercourseTerrain terrain;
    private final UndergroundPlanner planner;
    private final WatercourseTerrain.World world;
    private final SplittableRandom random;

    private UndergroundTreasure(UndergroundRiver river, WatercourseTerrain terrain, UndergroundPlanner planner,
                                WatercourseTerrain.World world) {
        this.river = river;
        this.terrain = terrain;
        this.planner = planner;
        this.world = world;
        random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ SALT, 0, 0));
    }

    /** The river with a treasure room, or as it is if it gets none. */
    static UndergroundRiver hide(UndergroundRiver river, WatercourseTerrain terrain, UndergroundPlanner planner,
                                 WatercourseTerrain.World world) {
        long start = System.nanoTime();
        UndergroundRiver hidden = new UndergroundTreasure(river, terrain, planner, world).hide();
        PLAN_NANOS.add(System.nanoTime() - start);
        return hidden;
    }

    private UndergroundRiver hide() {
        int chamber = chamber();
        if (chamber >= 0 && terrain.settings().on(Setting.HOARDS)) return furnished(chamber);
        if (random.nextDouble() >= CHANCE * terrain.settings().common(Setting.HOARDS, Setting.HOARDS_COMMON)) return river;
        Draft best = null;
        int found = 0;
        for (int i = 0; i < TRIES && found < COMPARED; i++) {
            Draft draft = draw(random.split());
            if (draft == null || !fits(draft)) continue;
            double score = score(draft);
            found++;
            if (score > -3 && (best == null || score > best.score) && !crosses(draft)) best = draft.scored(score);
        }
        return best == null ? river : built(best);
    }

    // --- the chamber behind the last lake

    /** The hall at the end of a flooded passage that nothing else leads to, or -1. */
    private int chamber() {
        int last = river.halls.size() - 1;
        Hall hall = river.halls.get(last);
        boolean flooded = false;
        for (int i = 0; i < river.length(); i++) flooded |= river.points.roof[i] == 0;
        if (!flooded || hall.drop() >= 0) return -1;
        for (Way way : river.ways) if (way.hall() == last) return -1;
        for (Shaft shaft : river.shafts) {
            if (Math.hypot(shaft.x() - hall.x(), shaft.z() - hall.z()) < hall.rim().reach() + shaft.rim().reach()) return -1;
        }
        return last;
    }

    /** Puts a chest into a chamber the river already has and gives its passage a roof of its own. */
    private UndergroundRiver furnished(int index) {
        Hall hall = river.halls.get(index);
        Points points = river.points.copy(river.points.size());
        int from = 0;
        while (points.roof[from] != 0) from++;
        int to = from;
        while (to + 1 < river.length() && points.roof[to + 1] == 0) to++;
        double roll = random.nextDouble();
        Tunnel tunnel = roll < 0.4 ? Tunnel.FLOODED : roll < 0.7 ? Tunnel.BROOK : Tunnel.SUMP;
        int height = 4 + random.nextInt(3);
        int middle = from + (to - from) / 3 + random.nextInt(Math.max(1, (to - from) / 3));
        for (int i = from; i <= to; i++) {
            if (tunnel == Tunnel.BROOK || tunnel == Tunnel.SUMP && Math.abs(i - middle) > 2) points.roof[i] = height;
        }
        List<double[]> path = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) {
            if (Math.hypot(points.x[i] - hall.x(), points.z[i] - hall.z()) < hall.rim().reach() + 2) {
                path.add(new double[]{points.x[i], points.z[i], points.half[i]});
            }
        }
        Room room = room(hall, index, tunnel, null, path, random);
        if (room == null) return river;
        // Nothing the chamber was drawn with stands on the chest or falls on it.
        List<Spring> springs = new ArrayList<>(river.springs);
        List<Rock> rocks = new ArrayList<>(river.rocks);
        List<Beam> beams = new ArrayList<>(river.beams);
        List<WaterfallEffects.Impact> impacts = new ArrayList<>(river.impacts);
        springs.removeIf(spring -> room.away(spring.x() + 0.5, spring.z() + 0.5) < 3);
        impacts.removeIf(impact -> room.away(impact.base().getX() + 0.5, impact.base().getZ() + 0.5) < 3);
        rocks.removeIf(rock -> room.away(rock.x(), rock.z()) < rock.radius() + 2.5);
        beams.removeIf(beam -> beside(beam, room.x + 0.5, room.z + 0.5) < beam.radius() + 2.5);
        return with(points, river.strands, river.halls, springs, rocks, beams, impacts, room);
    }

    // --- a room of its own

    /**
     * A tunnel and a room drawn beside a hall.
     *
     * @param inside the first point outside the hall
     * @param mouth  the first point inside the room
     * @param floor  the ground of a dry tunnel, or the water of one that isn't
     * @param roof   its height, 0 where it is flooded to the roof
     */
    private record Draft(int from, Tunnel tunnel, double[] x, double[] z, int inside, int mouth, int[] floor,
                         float[] half, int[] roof, Hall room, double score, SplittableRandom random) {
        Draft scored(double score) {
            return new Draft(from, tunnel, x, z, inside, mouth, floor, half, roof, room, score, random);
        }
    }

    private static Draft draw(UndergroundRiver river, int from, UndergroundTheme mood, SplittableRandom random) {
        Hall hall = river.halls.get(from);
        double angle = random.nextDouble() * Math.PI * 2;
        if (hall.terraces() > 0 && Math.cos(angle - hall.terraceAngle()) > -0.1) return null;
        double roll = random.nextDouble();
        Tunnel tunnel = roll < 0.29 ? Tunnel.FLOODED : roll < 0.6 ? Tunnel.BROOK : roll < 0.84 ? Tunnel.SUMP : Tunnel.CRACK;
        if (river.lava()) tunnel = Tunnel.CRACK;
        boolean dry = tunnel == Tunnel.CRACK;
        int climb = dry ? random.nextInt(24) - 9 : 0;
        int length = switch (tunnel) {
            case FLOODED -> 7 + random.nextInt(10);
            case BROOK -> 10 + random.nextInt(33);
            case SUMP -> 15 + random.nextInt(24);
            case CRACK -> Math.max(14 + random.nextInt(42), (int) (Math.abs(climb) * 1.8) + 8);
        };

        // Straight out through the wall of the hall, then winding from side to side.
        double rim = hall.rim().at(angle);
        double start = dry ? rim * 0.72 : hall.lakeAt(angle) * 0.55;
        int inside = (int) Math.ceil(rim - start) + 3;
        double x = hall.x() + Math.cos(angle) * start;
        double z = hall.z() + Math.sin(angle) * start;
        double heading = angle;
        int bend = 8 + random.nextInt(9);
        double turn = 0;
        List<double[]> path = new ArrayList<>();
        for (int i = 0; i < inside + length; i++) {
            path.add(new double[]{x, z});
            if (i >= inside) {
                if ((i - inside) % bend == 0) turn = between(random, 0.2, 1.3) * (random.nextBoolean() ? 1 : -1) / bend;
                heading += turn;
            }
            x += Math.cos(heading);
            z += Math.sin(heading);
        }

        Outline outline = outline(mood, random);
        double way = heading + between(random, -0.7, 0.7);
        double depth = outline.at(way + Math.PI) * 0.92;
        double middleX = x + Math.cos(way) * depth;
        double middleZ = z + Math.sin(way) * depth;
        int mouth = path.size();
        // Water runs on into the middle of the pool; a dry tunnel ends on the shore.
        double stop = outline.at(way + Math.PI) * (dry ? 0.62 : 0.15);
        for (double left = depth; left > stop; left--) {
            path.add(new double[]{middleX - Math.cos(way) * left, middleZ - Math.sin(way) * left});
        }

        int size = path.size();
        double[] xs = new double[size];
        double[] zs = new double[size];
        int[] floor = new int[size];
        float[] half = new float[size];
        int[] roof = new int[size];
        double width = dry ? between(random, 1.3, 2.2) : between(random, 1.2, 2.3);
        int height = dry ? 3 + random.nextInt(4) : 4 + random.nextInt(4);
        double swell = between(random, 0.1, 0.5);
        double rate = between(random, 0.2, 0.5);
        double phase = between(random, 0, 6.28);
        int sump = 5 + random.nextInt(7);
        int dip = inside + 3 + random.nextInt(Math.max(1, length - sump - 5));
        for (int i = 0; i < size; i++) {
            xs[i] = path.get(i)[0];
            zs[i] = path.get(i)[1];
            // Level at both ends, steepest in the middle.
            double t = Math.clamp((i - inside - 2.0) / (length - 4.0), 0, 1);
            floor[i] = hall.pool() + (int) Math.round(climb * t * t * (3 - 2 * t));
            half[i] = (float) Math.max(tunnel == Tunnel.FLOODED ? 1.6 : 1.2, width + swell * Math.sin(phase + i * rate));
            boolean flooded = tunnel == Tunnel.FLOODED && i >= inside - 3 && i < mouth
                    || tunnel == Tunnel.SUMP && i >= dip && i < dip + sump;
            roof[i] = flooded ? 0 : height;
            if (flooded) half[i] = Math.max(half[i], 1.6F);
        }

        int pool = hall.pool() + climb;
        double radius = outline.radius();
        int top = pool + 6 + random.nextInt(3 + (int) radius) + (random.nextDouble() < 0.18 ? 6 + random.nextInt(9) : 0);
        // A small pool of lava lights the room, too far from the chest to set it on fire.
        double share = mood == UndergroundTheme.LAVA ? between(random, 1.3, 2.4) / radius : between(random, 0.42, 0.75);
        Outline lake = new Outline(radius * share, outline.stretch() * between(random, 0.88, 1.12),
                outline.axis() + between(random, -0.5, 0.5), between(random, 0, 0.15), between(random, 0, 6.28),
                between(random, 0, 0.18), between(random, 0, 6.28), 0, 0);
        double sharp = switch (mood) {
            case ICE -> between(random, 0.22, 0.34);
            case CRYSTAL -> between(random, 0.4, 0.5);
            default -> between(random, 0.28, 0.72);
        };
        int terraces = mood != UndergroundTheme.LAVA && radius > 8 && top - pool > 9 && random.nextDouble() < (mood == UndergroundTheme.LIMESTONE ? 0.45 : 0.12)
                ? 2 + random.nextInt(2) : 0;
        Hall room = new Hall(middleX, middleZ, outline, lake, pool, top, between(random, 0, 0.35),
                between(random, 0, 6.28), sharp, terraces, way + between(random, -0.6, 0.6), false, -1, mood);
        return new Draft(from, tunnel, xs, zs, inside, mouth, floor, half, roof, room, 0, random);
    }

    private Draft draw(SplittableRandom random) {
        int from = random.nextInt(river.halls.size());
        // Mostly in the look of the river, now and then a geode, which is what everyone hopes to find.
        UndergroundTheme mood = random.nextDouble() < 0.1 && !river.lava() ? UndergroundTheme.CRYSTAL
                : river.halls.get(random.nextDouble() < 0.7 ? from : random.nextInt(river.halls.size())).theme();
        Draft draft = draw(river, from, mood, random);
        if (draft == null || !clear(draft)) return null;
        Hall room = draft.room;
        int bx = block(room.x());
        int bz = block(room.z());
        int ground = terrain.floor(bx, bz);
        UndergroundTheme theme = UndergroundTheme.choose(random, mood, terrain.biome(bx, room.pool() + 4, bz),
                terrain.biome(bx, ground, bz), new BlockPos(bx, ground, bz), terrain.seaLevel(), room.pool());
        return new Draft(from, draft.tunnel, draft.x, draft.z, draft.inside, draft.mouth, draft.floor, draft.half,
                draft.roof, room.themed(theme), 0, random);
    }

    private static Outline outline(UndergroundTheme mood, SplittableRandom random) {
        double stretch = mood == UndergroundTheme.ICE ? between(random, 1.2, 1.6)
                : mood == UndergroundTheme.CRYSTAL ? between(random, 1, 1.15) : between(random, 1, 1.45);
        return new Outline(between(random, mood == UndergroundTheme.LAVA ? 9 : 6, 12), stretch, between(random, 0, Math.PI), between(random, 0, 0.17),
                between(random, 0, 6.28), between(random, 0, mood == UndergroundTheme.CRYSTAL ? 0.06 : 0.2),
                between(random, 0, 6.28), mood == UndergroundTheme.CRYSTAL ? between(random, 0.05, 0.11) : 0,
                between(random, 0, 6.28));
    }

    /** Whether a drawing keeps clear of the river, its ways in and itself, by its numbers alone. */
    private boolean clear(Draft draft) {
        Hall from = river.halls.get(draft.from);
        Hall room = draft.room;
        // The cave of a long river comes into several cells, all of them its own; the room keeps to that of its hall.
        boolean wide = river.maxX - river.minX > UndergroundPlanner.CELL || river.maxZ - river.minZ > UndergroundPlanner.CELL;
        int cellX = Math.floorDiv(wide ? (int) Math.floor(from.x()) : river.minX, UndergroundPlanner.CELL) * UndergroundPlanner.CELL;
        int cellZ = Math.floorDiv(wide ? (int) Math.floor(from.z()) : river.minZ, UndergroundPlanner.CELL) * UndergroundPlanner.CELL;
        double reach = room.rim().reach();
        if (room.pool() < terrain.minY() + LOWEST || !within(room.x(), room.z(), reach, cellX, cellZ)
                || occupied(room.x(), room.z(), reach + APART, -1)) {
            return false;
        }
        for (int i = 0; i < draft.x.length; i++) {
            double x = draft.x[i];
            double z = draft.z[i];
            double half = draft.half[i];
            if (i < draft.inside) {
                if (blocked(draft.from, x, z, half)) return false;
                continue;
            }
            if (i >= draft.mouth) continue;
            if (!within(x, z, half, cellX, cellZ) || occupied(x, z, half + APART, draft.from)) return false;
            // Only its first blocks lie at the hall it leaves, and only its last ones at the room.
            double away = Math.hypot(x - from.x(), z - from.z()) - from.rim().at(Math.atan2(z - from.z(), x - from.x()));
            if (i > draft.inside + 5 && away < half + 5) return false;
            double left = Math.hypot(x - room.x(), z - room.z()) - room.rim().at(Math.atan2(z - room.z(), x - room.x()));
            if (i < draft.mouth - 6 && left < half + 4) return false;
            for (int j = draft.inside; j < i - 18; j += 2) {
                if (Math.hypot(x - draft.x[j], z - draft.z[j]) < 10) return false;
            }
        }
        return true;
    }

    private static boolean within(double x, double z, double reach, int cellX, int cellZ) {
        double edge = MARGIN + reach + UndergroundRiver.SHELL + 2;
        return x > cellX + edge && z > cellZ + edge && x < cellX + UndergroundPlanner.CELL - edge
                && z < cellZ + UndergroundPlanner.CELL - edge;
    }

    /** Whether anything of the river but one of its halls comes within {@code reach} of a place. */
    private boolean occupied(double x, double z, double reach, int except) {
        for (int i = 0; i < river.points.size(); i++) {
            if (near(x, z, river.points.x[i], river.points.z[i], river.points.wall[i] + reach)) return true;
        }
        for (int i = 0; i < river.halls.size(); i++) {
            Hall hall = river.halls.get(i);
            if (i != except && near(x, z, hall.x(), hall.z(), hall.rim().reach() + reach)) return true;
        }
        for (Way way : river.ways) {
            // Where a gallery comes out it is much wider than its line.
            for (int i = 0; i < way.size(); i++) {
                if (near(x, z, way.x()[i], way.z()[i], way.reach(i) - UndergroundRiver.SHELL - 2 + reach)) return true;
            }
        }
        for (Shaft shaft : river.shafts) if (near(x, z, shaft.x(), shaft.z(), shaft.rim().reach() + reach)) return true;
        return river.inflow != null && river.inflow.away(x, z) < reach + 6;
    }

    /** Whether falls, rock or a gallery stand where a tunnel leaves a hall. */
    private boolean blocked(int from, double x, double z, double half) {
        Points points = river.points;
        for (int i = 0; i < points.size(); i++) {
            if (points.level[i] != river.halls.get(from).pool()
                    && near(x, z, points.x[i], points.z[i], points.wall[i] + half + 3)) {
                return true;
            }
        }
        for (Rock rock : river.rocks) if (near(x, z, rock.x(), rock.z(), rock.radius() + half + 1.5)) return true;
        for (Beam beam : river.beams) if (beside(beam, x, z) < beam.radius() * 1.4 + half + 0.5) return true;
        for (Way way : river.ways) {
            for (int i = 0; i < way.size(); i++) if (near(x, z, way.x()[i], way.z()[i], way.half()[i] + half + 3)) return true;
        }
        return river.inflow != null && river.inflow.away(x, z) < half + 6;
    }

    /** Whether the land over a drawing is thick enough and no structure may lie there. */
    private boolean fits(Draft draft) {
        Hall room = draft.room;
        if (planner.blocked(terrain, block(room.x()), block(room.z()), room.pool())) return false;
        for (int side = -1; side < 8; side++) {
            double angle = side * Math.PI / 4;
            double share = side < 0 ? 0 : 0.75;
            double away = room.rim().at(angle) * share;
            int ground = UndergroundPlanner.ground(terrain, room.x() + Math.cos(angle) * away,
                    room.z() + Math.sin(angle) * away);
            if (ground - COVER < room.roof(angle, share)) return false;
        }
        for (int i = draft.inside; i < draft.mouth; i += 6) {
            if (UndergroundPlanner.ground(terrain, draft.x[i], draft.z[i]) - COVER < draft.floor[i] + draft.roof[i]
                    || planner.blocked(terrain, block(draft.x[i]), block(draft.z[i]), draft.floor[i])) {
                return false;
            }
        }
        return true;
    }

    /** How well hidden a place is: natural caves, and most of all flooded ones, would open the room to anyone. */
    private double score(Draft draft) {
        Hall room = draft.room;
        double score = draft.random.nextDouble() * 1.5;
        for (int side = -1; side < 4; side++) {
            double away = side < 0 ? 0 : room.rim().at(side * Math.PI / 2 + 0.4) * 0.85;
            score -= open(room.x() + Math.cos(side * Math.PI / 2 + 0.4) * away,
                    room.z() + Math.sin(side * Math.PI / 2 + 0.4) * away, room.pool());
        }
        int middle = (draft.inside + draft.mouth) / 2;
        return score - open(draft.x[middle], draft.z[middle], draft.floor[middle]) * 0.7;
    }

    private double open(double x, double z, int level) {
        NoiseColumn column = world.generator().getBaseColumn(block(x), block(z), world.heights(), world.random());
        double open = 0;
        // Some versions leave the world's default rock out of the column.
        BlockState state = column.getBlock(level + 2);
        if (state != null) open += state.isAir() ? 1 : state.getFluidState().isEmpty() ? 0 : 2;
        state = column.getBlock(level - 5);
        return state != null && state.isAir() ? open + 0.7 : open;
    }

    /** Whether a watercourse of the surface needs the rock a room would open. */
    private boolean crosses(Draft draft) {
        Hall room = draft.room;
        List<int[]> spots = new ArrayList<>();
        for (int side = 0; side < 8; side++) {
            double angle = side * Math.PI / 4;
            double away = room.rim().at(angle) + 2;
            spot(spots, room.x() + Math.cos(angle) * away, room.z() + Math.sin(angle) * away, room.top() + 7);
            spot(spots, room.x() + Math.cos(angle) * away / 2, room.z() + Math.sin(angle) * away / 2, room.top() + 7);
        }
        for (int i = draft.inside; i < draft.mouth; i += 3) {
            spot(spots, draft.x[i], draft.z[i], draft.floor[i] + draft.roof[i] + 3);
        }
        return !spots.isEmpty() && planner.surface().crosses(spots, river.inflow);
    }

    private void spot(List<int[]> spots, double x, double z, int top) {
        if (UndergroundPlanner.ground(terrain, x, z) - top <= DEEP) spots.add(new int[]{block(x), block(z), top});
    }

    private UndergroundRiver built(Draft draft) {
        SplittableRandom random = draft.random;
        int index = river.halls.size();
        int size = draft.x.length;
        boolean dry = draft.tunnel == Tunnel.CRACK;
        List<double[]> path = new ArrayList<>();
        for (int i = draft.mouth - 3; i < size; i++) path.add(new double[]{draft.x[i], draft.z[i], draft.half[i]});
        Way way = null;
        Points points = river.points;
        List<Strand> strands = new ArrayList<>(river.strands);
        if (dry) {
            int[] sky = new int[size];
            Arrays.fill(sky, Integer.MIN_VALUE);
            way = new Way(draft.x, draft.z, draft.floor, draft.half, draft.roof, sky, index, size, null);
        } else {
            int first = points.size();
            points = points.copy(first + size);
            for (int i = 0; i < size; i++) {
                int at = first + i;
                int next = Math.min(size - 1, i + 1);
                double dx = draft.x[next] - draft.x[next - 1];
                double dz = draft.z[next] - draft.z[next - 1];
                double run = Math.max(1e-6, Math.hypot(dx, dz));
                points.x[at] = draft.x[i];
                points.z[at] = draft.z[i];
                points.dx[at] = dx / run;
                points.dz[at] = dz / run;
                points.level[at] = draft.floor[i];
                points.half[at] = draft.half[i];
                points.wall[at] = draft.half[i] + (draft.roof[i] == 0 ? 1.4F : 1.8F);
                points.roof[at] = draft.roof[i];
                points.depth[at] = draft.roof[i] == 0 ? 3 : 2;
                points.drop[at] = -1;
                points.hall[at] = i < (draft.inside + draft.mouth) / 2 ? draft.from : index;
            }
            strands.add(new Strand(first, first + size - 1, false));
        }
        Room room = room(draft.room, index, draft.tunnel, way, path, random);
        if (room == null) return river;
        List<Hall> halls = new ArrayList<>(river.halls);
        halls.add(draft.room);
        List<Spring> springs = new ArrayList<>(river.springs);
        List<Rock> rocks = new ArrayList<>(river.rocks);
        List<Beam> beams = new ArrayList<>(river.beams);
        List<WaterfallEffects.Impact> impacts = new ArrayList<>(river.impacts);
        rocks(draft.room, room, path, rocks, random);
        beams(draft.room, room, path, beams, random);
        springs(draft.room, room, springs, impacts, random);
        return with(points, strands, halls, springs, rocks, beams, impacts, room);
    }

    private UndergroundRiver with(Points points, List<Strand> strands, List<Hall> halls, List<Spring> springs,
                                  List<Rock> rocks, List<Beam> beams, List<WaterfallEffects.Impact> impacts, Room room) {
        return new UndergroundRiver(river.key, points, strands, river.drops, halls, springs, rocks, beams, impacts,
                river.ways, river.shafts, river.seeps, river.inflow, river.contacts, room);
    }

    // --- what is in a room

    /**
     * Finds a place for the chest on the shore, or on an island in the pool, off the way in and away from terraces.
     *
     * @param path the way in: an x, a z and a half width for each point in or near the room
     */
    private Room room(Hall hall, int index, Tunnel tunnel, Way way, List<double[]> path, SplittableRandom random) {
        Room best = null;
        double least = Double.MAX_VALUE;
        for (int i = 0; i < 40; i++) {
            double angle = random.nextDouble() * Math.PI * 2;
            if (hall.terraces() > 0 && Math.cos(angle - hall.terraceAngle()) > -0.45) continue;
            double shore = hall.lakeAt(angle);
            boolean island = shore > 5.5 && random.nextDouble() < 0.3;
            double away = island ? between(random, 0, shore - 4)
                    : Math.min(hall.rim().at(angle) - 2, shore + (river.lava() ? between(random, 4.5, 6) : between(random, 0.8, 2.4)));
            if (river.lava() && away < shore + 4) continue;
            int x = block(hall.x() + Math.cos(angle) * away);
            int z = block(hall.z() + Math.sin(angle) * away);
            double toX = island ? path.getFirst()[0] - x : -Math.cos(angle);
            double toZ = island ? path.getFirst()[1] - z : -Math.sin(angle);
            double run = Math.max(1e-6, Math.hypot(toX, toZ));
            Room room = new Room(index, tunnel, way, x, z, hall.pool(), toX / run, toZ / run,
                    island ? 0 : Math.max(0, away - shore) + 1.5, RoomDressing.Kind.SHRINE);
            boolean free = true;
            for (double[] at : path) free &= Math.hypot(at[0] - x - 0.5, at[1] - z - 0.5) > at[2] + 2.4;
            if (!free) continue;
            // Of the places that would do, the one that asks for the least change to what stands there already.
            double cost = random.nextDouble();
            for (Spring spring : river.springs) if (room.away(spring.x() + 0.5, spring.z() + 0.5) < 3) cost += 2;
            for (Rock rock : river.rocks) if (room.away(rock.x(), rock.z()) < rock.radius() + 2.5) cost += 1;
            for (Beam beam : river.beams) if (beside(beam, x + 0.5, z + 0.5) < beam.radius() + 2.5) cost += 1;
            if (cost < least) {
                least = cost;
                best = room;
            }
        }
        if (best == null) return null;
        var own = new SplittableRandom(WatercoursePlanner.mix(river.key ^ KIND_SALT, best.x, best.z));
        return new Room(index, tunnel, way, best.x, best.z, best.ground, best.toX, best.toZ, best.reach,
                RoomDressing.draw(hall.theme(), hall.rim().radius(), List.of(), SHRINE, own));
    }

    private static void springs(Hall hall, Room room, List<Spring> springs, List<WaterfallEffects.Impact> impacts,
                                SplittableRandom random) {
        int count = random.nextDouble() < 0.2 ? 0 : 1 + random.nextInt(3);
        for (int i = 0; i < count; i++) {
            double angle = between(random, 0, 6.28);
            double away = hall.lakeAt(angle) * between(random, 0.1, 0.85);
            int x = block(hall.x() + Math.cos(angle) * away);
            int z = block(hall.z() + Math.sin(angle) * away);
            if (room.away(x + 0.5, z + 0.5) < 3.2
                    || springs.stream().anyMatch(one -> Math.abs(one.x() - x) + Math.abs(one.z() - z) < 4)) {
                continue;
            }
            double way = Math.atan2(z + 0.5 - hall.z(), x + 0.5 - hall.x());
            int source = hall.roof(way, Math.hypot(x + 0.5 - hall.x(), z + 0.5 - hall.z()) / hall.rim().at(way)) + 5;
            springs.add(new Spring(x, z, source, hall.pool()));
            impacts.add(new WaterfallEffects.Impact(new BlockPos(x, hall.pool() + 1, z), 1,
                    Math.clamp(source - hall.pool(), 3, 192), Direction.NORTH, hall.top() - hall.pool()));
        }
    }

    private static void rocks(Hall hall, Room room, List<double[]> path, List<Rock> rocks, SplittableRandom random) {
        double size = hall.rim().radius();
        int count = random.nextInt(hall.theme() == UndergroundTheme.LIMESTONE || hall.theme() == UndergroundTheme.DEEP ? 4 : 3);
        for (int i = 0; i < count; i++) {
            double angle = between(random, 0, 6.28);
            boolean pillar = size > 8 && random.nextDouble() < 0.5;
            double away = pillar ? hall.rim().at(angle) * between(random, 0.5, 0.85)
                    : hall.lakeAt(angle) * between(random, 0, 0.75);
            double x = hall.x() + Math.cos(angle) * away;
            double z = hall.z() + Math.sin(angle) * away;
            double radius = pillar ? between(random, 0.8, 1.7) : between(random, 1.2, 2.3);
            boolean free = room.away(x, z) > radius + 3;
            for (double[] at : path) free &= Math.hypot(at[0] - x, at[1] - z) > radius + at[2] + 1;
            if (free) rocks.add(new Rock(x, z, radius, pillar ? -1 : 1 + random.nextInt(2)));
        }
    }

    /** Giant crystals leaning through a geode. */
    private static void beams(Hall hall, Room room, List<double[]> path, List<Beam> beams, SplittableRandom random) {
        if (hall.theme() != UndergroundTheme.CRYSTAL) return;
        int count = 1 + random.nextInt(5);
        for (int i = 0; i < count; i++) {
            double angle = between(random, 0, 6.28);
            double foot = hall.rim().at(angle) * between(random, 0.8, 0.98);
            double lean = angle + Math.PI + between(random, -0.9, 0.9);
            double length = between(random, 3.5, 4 + hall.rim().radius() * 0.7);
            double pitch = between(random, 0.3, 1.2);
            double x = hall.x() + Math.cos(angle) * foot;
            double z = hall.z() + Math.sin(angle) * foot;
            double y = hall.pool() + between(random, -1, (hall.top() - hall.pool()) * 0.5);
            Beam beam = new Beam(x, y, z, x + Math.cos(lean) * Math.cos(pitch) * length, y + Math.sin(pitch) * length,
                    z + Math.sin(lean) * Math.cos(pitch) * length, between(random, 0.7, 1.4), 0, true);
            boolean free = beside(beam, room.x + 0.5, room.z + 0.5) > beam.radius() + 2.5
                    && beside(beam, room.x + 0.5 + room.toX * room.reach, room.z + 0.5 + room.toZ * room.reach) > beam.radius() + 1.5;
            for (double[] at : path) free &= beside(beam, at[0], at[1]) > beam.radius() + 1.2;
            if (free) beams.add(beam);
        }
    }

    // --- in the world

    /** Levels the ground around the chest, and before it down to the water. */
    static UndergroundFeature.Column level(UndergroundRiver river, UndergroundFeature.Column column, int x, int z) {
        Room room = river.treasure;
        if (room == null || Math.abs(x - room.x) > 6 || Math.abs(z - room.z) > 6) return column;
        int dx = x - room.x;
        int dz = z - room.z;
        boolean open = column != null && !column.solid();
        int floor = room.ground;
        if (dx == 0 && dz == 0) {
            if (room.kind.raised()) floor++;
        } else if (Math.max(Math.abs(dx), Math.abs(dz)) > 1) {
            double along = dx * room.toX + dz * room.toZ;
            if (along < 0 || along > room.reach || Math.abs(dz * room.toX - dx * room.toZ) > 1.3 || open && column.wet()) {
                return column;
            }
        } else if (room.kind == RoomDressing.Kind.LEDGE && dx * room.toX + dz * room.toZ < 0.7) {
            floor++;
        }
        int roof = Math.max(room.ground + 5, open ? column.roof() : Integer.MIN_VALUE);
        return new UndergroundFeature.Column(false, floor, Integer.MIN_VALUE, Integer.MIN_VALUE, roof, Integer.MIN_VALUE,
                0, Integer.MIN_VALUE, column == null ? river.look(room.hall) : column.look());
    }

    /** Whether a place belongs to a treasure, in a room or in plain sight, so that nothing grows there. */
    static boolean near(UndergroundRiver river, int x, int z) {
        return UndergroundFinds.near(river, x, z) || UndergroundRooms.near(river, x, z) || river.treasure != null && river.treasure.away(x + 0.5, z + 0.5) < 1.6;
    }

    /** Sets up the chest and what lies around it in the columns of one chunk, see {@link RoomDressing#lay}. */
    static void furnish(UndergroundRiver river, UndergroundFeature.Column[][] field, int x0, int z0, BlockGetter level,
                        BiConsumer<BlockPos, BlockState> writer, boolean again) {
        if (river.treasure != null) RoomDressing.lay(river, river.treasure.place(), field, x0, z0, level, writer, again);
    }

    /** The block a chest stands on where it has a stand. */
    static Block stand(UndergroundTheme theme) {
        return switch (theme) {
            case LIMESTONE -> Blocks.SMOOTH_SANDSTONE;
            case LUSH -> Blocks.MOSSY_STONE_BRICKS;
            case CRYSTAL -> Blocks.AMETHYST_BLOCK;
            case DEEP -> Blocks.POLISHED_DEEPSLATE;
            case ICE -> Blocks.BLUE_ICE;
            case SULFUR -> SulfurFalls.CHISELED;
            case HOT_SPRING -> Blocks.SMOOTH_BASALT;
            case LAVA -> Blocks.CRYING_OBSIDIAN;
        };
    }

    static Block tile(UndergroundTheme theme) {
        return switch (theme) {
            case LIMESTONE, CRYSTAL -> Blocks.CALCITE;
            case LUSH -> Blocks.MOSSY_COBBLESTONE;
            case DEEP -> Blocks.COBBLED_DEEPSLATE;
            case ICE -> Blocks.PACKED_ICE;
            case SULFUR -> SulfurFalls.CINNABAR;
            case HOT_SPRING -> Blocks.CALCITE;
            case LAVA -> Blocks.POLISHED_BLACKSTONE;
        };
    }

    // --- helpers

    private static boolean near(double x, double z, double otherX, double otherZ, double reach) {
        double dx = x - otherX;
        double dz = z - otherZ;
        return dx * dx + dz * dz < reach * reach;
    }

    /** How far a beam passes beside a place, seen from above. */
    private static double beside(Beam beam, double x, double z) {
        return beside(beam.x0(), beam.z0(), beam.x1(), beam.z1(), x, z);
    }

    static double beside(double x0, double z0, double x1, double z1, double x, double z) {
        double dx = x1 - x0;
        double dz = z1 - z0;
        double at = Math.clamp(((x - x0) * dx + (z - z0) * dz) / Math.max(1e-6, dx * dx + dz * dz), 0, 1);
        return Math.hypot(x0 + dx * at - x, z0 + dz * at - z);
    }

    private static double between(SplittableRandom random, double low, double high) {
        return low + random.nextDouble() * (high - low);
    }

    private static int block(double value) {
        return (int) Math.floor(value);
    }
}
