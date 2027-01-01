package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.Int2ByteOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Finds steep hillsides and makes weeping walls of them: broad cliffs that water seeps out of in many places at different
 * heights and runs down in threads one to three blocks wide, over ledges where some of them meet, into a lake or a long reach of water along the foot.
 *
 * <p>The wall is the hillside itself, made a little steeper and broken into ledges along its own contours. Threads are
 * drawn one after the other over the finished ground, and each is followed down block by block to still water. One that
 * would spread, or touch another in a way the game would turn into a new source, is left out.
 *
 * <p>The world is divided into squares that hold one wall at most. Walls rank below every other water: they are planned
 * after it and only where nothing else is, so no stream changes because of one.
 */
final class WeepingWalls {
    private static final long SALT = 0x5765657057616C6CL;
    /** Size of the squares that hold one wall at most, and spacing of the first look for slopes. */
    static final int SQUARE = 256;
    private static final int COARSE = 32;
    /** The least the land drops between two of those readings, and how high over the sea its upper end stands. */
    private static final int LEAST_SLOPE = 13;
    private static final int LEAST_HIGH = 9;
    /** Slopes looked at closely in a square. */
    private static final int SPOTS = 4;
    /** Spacing of the lines read across a slope, how far they reach to both sides, and the readings on them. */
    private static final int LINES = 6;
    private static final int ACROSS = 14;
    private static final int EACH = 2;
    /** The least a line drops over eight blocks and in all, and the most of it a wall takes up. */
    private static final int LEAST_STEEP = 8;
    private static final int LEAST_DROP = 9;
    private static final int MOST_DROP = 28;
    /** The least a wall is wide, and its half width at the most. */
    private static final int LEAST_WIDE = 24;
    private static final int WIDEST = 36;
    /** How far a wall fades out into the slope beside it, and how far behind its brink and before its foot it reaches. */
    private static final int ENDS = 6;
    private static final int BEHIND = 7;
    private static final int BEFORE = 30;
    /** How far before the middle of its slope a wall's foot lies at the most. */
    private static final int FOOT = 11;
    /** How far below the foot and how far above the water the ground may lie that a lake takes in, and its depth. */
    private static final int SUNK = 3;
    private static final int DUG = 5;
    private static final int DEEP = 4;
    /** The least number of columns of water before a wall, the land's own among them. */
    private static final int LEAST_WATER = 130;
    /** The least number of seeps, each one to three blocks wide, and of blocks they are wide together. */
    private static final int LEAST_SEEPS = 9;
    private static final int LEAST_THREADS = 20;
    /** Columns kept between a wall and any other water of the mod. */
    private static final int CLEAR = 3;

    static final LongAdder READS = new LongAdder();
    static final LongAdder READ_NANOS = new LongAdder();
    static final LongAdder SEARCHED = new LongAdder();
    static final LongAdder SEARCH_NANOS = new LongAdder();
    static final LongAdder BUILT = new LongAdder();
    static final LongAdder BUILD_NANOS = new LongAdder();

    private final WatercourseTerrain.World world;
    private final WatercoursePlanner planner;
    private final UndergroundPlanner underground;
    private final WatercoursePlanner.Lru<Optional<Wall>> squares = new WatercoursePlanner.Lru<>(1024);

    private WeepingWalls(ServerLevel level, Era era, WatercoursePlanner planner, UndergroundPlanner underground) {
        world = WatercourseTerrain.World.of(level, era);
        this.planner = planner;
        this.underground = underground;
    }

    static WeepingWalls of(ServerLevel level) {
        return Era.of(level).walls();
    }

    /** Makes the shared ones of an era. */
    static WeepingWalls shared(ServerLevel level, Era era) {
        return new WeepingWalls(level, era, era.rivers(), era.caves());
    }

    /** The same with nothing planned yet, for checking that walls don't depend on what was planned first. */
    static WeepingWalls detached(ServerLevel level) {
        return new WeepingWalls(level, Era.of(level), WatercoursePlanner.detached(level), UndergroundPlanner.detached(level, true));
    }

    /** The walls that reach into a block area. A wall lies wholly inside its square. */
    List<Wall> touching(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        if (world.site() != null) return world.site().places(Wall.class, one -> one.covers(minX, minZ, maxX, maxZ));
        List<Wall> found = new ArrayList<>(1);
        for (int x = Math.floorDiv(minX, SQUARE); x <= Math.floorDiv(maxX, SQUARE); x++) {
            for (int z = Math.floorDiv(minZ, SQUARE); z <= Math.floorDiv(maxZ, SQUARE); z++) {
                Wall wall = at(x, z);
                if (wall != null && wall.covers(minX, minZ, maxX, maxZ)) found.add(wall);
            }
        }
        return found;
    }

    /** Whether a wall stands anywhere in a block area, for shapes that rank below. */
    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return !touching(minX, minZ, maxX, maxZ).isEmpty();
    }

    /** The wall of a square, or null. */
    Wall at(int squareX, int squareZ) {
        return squares.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            if (!Wanted.at(world.settings(), Setting.WEEPING, Setting.WEEPING_COMMON, world.seed(), squareX, squareZ)) return Optional.empty();
            return Optional.ofNullable(find(squareX, squareZ));
        }).orElse(null);
    }

    // --- reading the land ---

    /**
     * Heights of the land for one search. The game works out all of the noise of a column it is asked about, so it is only
     * asked about the part where the ground can be; a column that goes on above that is read again as a whole.
     */
    private static final class Land {
        private static final int PIECE = 16;
        /** The game's noise is laid out in cells this wide, and smooth in between. */
        static final int EVERY = 4;
        private final WatercourseTerrain.World world;
        private final WatercourseTerrain terrain;
        private final boolean plain;
        private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap heights = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
        /** The highest open space under the ground of a column that has one. */
        private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap hollows = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        private int low;
        private int high;

        Land(WatercourseTerrain.World world, WatercourseTerrain terrain) {
            this.world = world;
            this.terrain = terrain;
            // Other generators may count their layers from the bottom of what they are asked about.
            plain = world.generator().getClass() != NoiseBasedChunkGenerator.class;
            between(world.seaLevel() - 4, world.seaLevel() + 76);
        }

        /** Expects the ground of the columns read from here on between two heights. */
        void between(int low, int high) {
            this.low = Math.max(world.heights().getMinY(), Math.floorDiv(low, PIECE) * PIECE);
            this.high = Math.min(world.heights().getMinY() + world.heights().getHeight(), Math.floorDiv(high, PIECE) * PIECE + PIECE);
        }

        int floor(int x, int z) {
            return (int) read(x, z);
        }

        int surface(int x, int z) {
            return (int) (read(x, z) >> 32);
        }

        /** The ground as the places read on every side of a column have it, which costs little where much is asked. */
        int about(int x, int z) {
            int a = Math.floorDiv(x, EVERY) * EVERY;
            int b = Math.floorDiv(z, EVERY) * EVERY;
            double s = (double) (x - a) / EVERY;
            double t = (double) (z - b) / EVERY;
            double high = 0;
            for (int k = 0; k < 4; k++) {
                double weight = ((k & 1) == 0 ? 1 - s : s) * ((k >> 1) == 0 ? 1 - t : t);
                if (weight > 0) high += weight * floor(a + EVERY * (k & 1), b + EVERY * (k >> 1));
            }
            return (int) Math.round(high);
        }

        /** Whether the ground hangs over an open space above a height, as an arch or the roof of a cave does. */
        boolean hollow(int x, int z, int above) {
            read(x, z);
            return hollows.getOrDefault(WatercourseTerrain.key(x, z), OUTSIDE) > above;
        }

        private long read(int x, int z) {
            long key = WatercourseTerrain.key(x, z);
            if (heights.containsKey(key)) return heights.get(key);
            long read = plain ? pack(terrain.surface(x, z), terrain.floor(x, z)) : look(x, z);
            heights.put(key, read);
            return read;
        }

        private long look(int x, int z) {
            long start = System.nanoTime();
            long found = scan(x, z);
            READS.increment();
            READ_NANOS.add(System.nanoTime() - start);
            return found;
        }

        private long scan(int x, int z) {
            var column = world.generator().getBaseColumn(x, z, LevelHeightAccessor.create(low, high - low), world.random());
            int surface = OUTSIDE;
            for (int y = high - 1; y >= low; y--) {
                var state = column.getBlock(y);
                if (state != null && state.isAir()) continue;
                if (y == high - 1) break;
                if (surface == OUTSIDE) surface = y;
                if (state != null && !state.getFluidState().isEmpty()) continue;
                int open = 0;
                for (int k = y - 1; k >= low; k--) {
                    var below = column.getBlock(k);
                    open = below != null && (below.isAir() || !below.getFluidState().isEmpty()) ? open + 1 : 0;
                    if (open < 3) continue;
                    hollows.put(WatercourseTerrain.key(x, z), k + 2);
                    break;
                }
                return pack(surface, y);
            }
            return pack(terrain.surface(x, z), terrain.floor(x, z));
        }

        private static long pack(int surface, int floor) {
            return (long) surface << 32 | floor & 0xFFFFFFFFL;
        }
    }

    // --- finding a slope ---

    /** A steep place, and the way down from it in radians from +x towards +z. */
    private record Spot(double x, double z, double way, int low, int high) {}

    private Wall find(int squareX, int squareZ) {
        long start = System.nanoTime();
        var terrain = new WatercourseTerrain(world);
        var land = new Land(world, terrain);
        SEARCHED.increment();
        List<Spot> spots = spots(world, land, squareX, squareZ);
        SEARCH_NANOS.add(System.nanoTime() - start);
        for (Spot spot : spots) {
            start = System.nanoTime();
            Slope slope = slope(world, land, spot, squareX, squareZ);
            SEARCH_NANOS.add(System.nanoTime() - start);
            if (slope == null || !Lands.has(terrain, (int) slope.x, (int) slope.z) || terrain.nearVillage((int) slope.x, (int) slope.z)) continue;
            if (crossed(terrain, slope)) continue;
            start = System.nanoTime();
            Wall wall = new Wall(terrain, land, slope, squareX, squareZ);
            BUILT.increment();
            BUILD_NANOS.add(System.nanoTime() - start);
            if (!wall.sound) continue;
            if (clear(terrain, wall)) return wall;
        }
        return null;
    }

    /** The steepest places of a square from a few widely spaced readings, best first. */
    private static List<Spot> spots(WatercourseTerrain.World terrain, Land land, int squareX, int squareZ) {
        // Far enough inside that a wall has room to both sides.
        int size = SQUARE / COARSE - 2;
        int x0 = squareX * SQUARE + COARSE + COARSE / 2;
        int z0 = squareZ * SQUARE + COARSE + COARSE / 2;
        int[][] high = new int[size][size];
        int lowest = Integer.MAX_VALUE;
        int highest = Integer.MIN_VALUE;
        // Every other place first: most of the world is flat or sea.
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < size; i++) {
                for (int j = 0; j < size; j++) {
                    if ((i % 2 == 0 && j % 2 == 0) != (pass == 0)) continue;
                    high[i][j] = land.floor(x0 + i * COARSE, z0 + j * COARSE);
                    lowest = Math.min(lowest, high[i][j]);
                    highest = Math.max(highest, high[i][j]);
                }
            }
            if (highest < terrain.seaLevel() + LEAST_HIGH - 5 * (1 - pass) || highest - lowest < LEAST_SLOPE - 5 * (1 - pass)) return List.of();
        }
        List<int[]> pairs = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                for (int side = 0; side < 2; side++) {
                    if ((side == 0 ? i : j) == size - 1) continue;
                    int a = high[i][j];
                    int b = side == 0 ? high[i + 1][j] : high[i][j + 1];
                    if (Math.abs(a - b) < LEAST_SLOPE || Math.max(a, b) < terrain.seaLevel() + LEAST_HIGH) continue;
                    long hash = WatercoursePlanner.mix(terrain.seed() ^ SALT + 1 + side, x0 + i, z0 + j);
                    pairs.add(new int[]{i, j, side, 16 * Math.min(Math.abs(a - b), 34) + (int) (hash >>> 57)});
                }
            }
        }
        pairs.sort(Comparator.comparingInt((int[] pair) -> -pair[3]).thenComparingInt(pair -> pair[0]).thenComparingInt(pair -> pair[1])
                .thenComparingInt(pair -> pair[2]));
        List<Spot> kept = new ArrayList<>();
        for (int[] pair : pairs) {
            if (kept.size() == SPOTS) break;
            // The steepest quarter of the way between the two readings, and the way down there.
            int dx = pair[2] == 0 ? COARSE / 4 : 0;
            int dz = pair[2] == 0 ? 0 : COARSE / 4;
            int x = x0 + pair[0] * COARSE;
            int z = z0 + pair[1] * COARSE;
            int before = high[pair[0]][pair[1]];
            int over = pair[2] == 0 ? high[pair[0] + 1][pair[1]] : high[pair[0]][pair[1] + 1];
            land.between(Math.min(before, over) - 16, Math.max(before, over) + 16);
            int most = 0;
            int at = 0;
            int down = 0;
            for (int k = 1; k <= 4; k++) {
                int next = land.floor(x + k * dx, z + k * dz);
                if (Math.abs(before - next) > most) {
                    most = Math.abs(before - next);
                    at = k;
                    down = before - next;
                }
                before = next;
            }
            if (most < LEAST_STEEP - 2) continue;
            double px = x + (at - 0.5) * dx;
            double pz = z + (at - 0.5) * dz;
            if (kept.stream().anyMatch(other -> Math.hypot(other.x - px, other.z - pz) < 28)) continue;
            int left = land.floor((int) px - dz, (int) pz - dx);
            int right = land.floor((int) px + dz, (int) pz + dx);
            double aside = (left - right) / 2.0;
            kept.add(new Spot(px, pz, pair[2] == 0 ? Math.atan2(aside, down) : Math.atan2(down, aside),
                    Math.min(high[pair[0]][pair[1]], over), Math.max(high[pair[0]][pair[1]], over)));
        }
        return kept;
    }

    /**
     * What one line across a slope finds.
     *
     * @param middle how far down the slope from the wall's axis its steepest part lies
     */
    private record Line(double middle, int top, int base) {}

    /**
     * A stretch of steep land.
     *
     * @param x     the middle of it
     * @param way   the way down
     * @param first how far along the slope the first line lies, in lines; the others follow it
     */
    private record Slope(double x, double z, double way, int first, List<Line> lines) {}

    /** The steep land around a spot, followed to both sides as far as it goes on, or null. */
    private static Slope slope(WatercourseTerrain.World terrain, Land land, Spot spot, int squareX, int squareZ) {
        land.between(spot.low - 16, spot.high + 16);
        Line middle = line(terrain, land, spot, 0, 0, ACROSS - 4);
        if (middle == null) return null;
        var random = new SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ SALT + 5, (int) spot.x, (int) spot.z));
        int most = LEAST_WIDE + 2 + random.nextInt(2 * WIDEST - LEAST_WIDE);
        List<Line> lines = new ArrayList<>(List.of(middle));
        int first = 0;
        boolean left = true;
        boolean right = true;
        while ((left || right) && (lines.size() - 1) * LINES < most) {
            if (left) {
                Line next = line(terrain, land, spot, (first - 1) * LINES, lines.getFirst().middle, 3);
                if (next == null || !follows(lines.getFirst(), next) || !inside(spot, (first - 1) * LINES, next, squareX, squareZ)) left = false;
                else {
                    lines.addFirst(next);
                    first--;
                }
            }
            if (right) {
                Line next = line(terrain, land, spot, (first + lines.size()) * LINES, lines.getLast().middle, 3);
                if (next == null || !follows(lines.getLast(), next)
                        || !inside(spot, (first + lines.size()) * LINES, next, squareX, squareZ)) right = false;
                else lines.add(next);
            }
        }
        int width = (lines.size() - 1) * LINES;
        if (width < LEAST_WIDE) return null;
        return new Slope(spot.x, spot.z, spot.way, first, lines);
    }

    /** Whether a line leaves room for the end of a wall before the edge of its square. */
    private static boolean inside(Spot spot, int along, Line line, int squareX, int squareZ) {
        double x = spot.x - Math.sin(spot.way) * along + Math.cos(spot.way) * line.middle - squareX * SQUARE;
        double z = spot.z + Math.cos(spot.way) * along + Math.sin(spot.way) * line.middle - squareZ * SQUARE;
        int room = FOOT + ENDS + 9;
        // The water before the wall needs room too.
        double farX = x + Math.cos(spot.way) * (BEFORE + 9);
        double farZ = z + Math.sin(spot.way) * (BEFORE + 9);
        return x >= room && z >= room && x < SQUARE - room && z < SQUARE - room
                && farX >= 6 && farZ >= 6 && farX < SQUARE - 6 && farZ < SQUARE - 6;
    }

    private static boolean follows(Line one, Line next) {
        return Math.abs(one.base - next.base) <= 5 && Math.abs(one.top - next.top) <= 8;
    }

    /** Reads the land across a slope and finds the steepest part of it near a place, or null where nothing is steep. */
    private static Line line(WatercourseTerrain.World terrain, Land land, Spot spot, int along, double near, int shift) {
        double dx = Math.cos(spot.way);
        double dz = Math.sin(spot.way);
        int count = (int) (Math.ceil((shift + 8.0) / EACH)) * 2 + 1;
        int[] high = new int[count];
        for (int i = 0; i < count; i++) {
            double out = near + (i - count / 2) * EACH;
            high[i] = land.about((int) Math.floor(spot.x - dz * along + dx * out), (int) Math.floor(spot.z + dx * along + dz * out));
        }
        int half = 4 / EACH;
        int best = -1;
        double most = LEAST_STEEP - 0.01;
        for (int i = half; i < count - half; i++) {
            if (Math.abs(i - count / 2) * EACH > shift) continue;
            double steep = high[i - half] - high[i + half] - 0.2 * Math.abs(i - count / 2);
            if (steep > most) {
                most = steep;
                best = i;
            }
        }
        if (best < 0) return null;
        int up = best - half;
        while (up > 0 && high[up - 1] - high[up] >= EACH) up--;
        int down = best + half;
        while (down < count - 1 && high[down] - high[down + 1] >= EACH) down++;
        int base = Math.max(high[down], terrain.seaLevel() - 1);
        int top = Math.min(high[up], base + MOST_DROP);
        if (top - base < LEAST_DROP) return null;
        return new Line(near + (best - count / 2) * EACH, top, base);
    }

    /** Whether other water of the mod runs over a slope, as a few places on it show long before its wall is worked out. */
    private boolean crossed(WatercourseTerrain terrain, Slope slope) {
        for (int i = 0; i < slope.lines.size(); i += 2) {
            double u = (slope.first + i) * LINES;
            double v = slope.lines.get(i).middle;
            int x = (int) Math.floor(slope.x - Math.sin(slope.way) * u + Math.cos(slope.way) * v);
            int z = (int) Math.floor(slope.z + Math.cos(slope.way) * u + Math.sin(slope.way) * v);
            List<WatercourseShape> shapes = planner.shapesTouching(x, z, x, z);
            if (!shapes.isEmpty() && WatercourseFeature.classify(shapes, terrain, x, z).kind() != WatercourseFeature.Kind.NONE) return true;
        }
        return false;
    }

    /** Whether no other water of the mod, above ground or below it, comes near a wall. */
    private boolean clear(WatercourseTerrain terrain, Wall wall) {
        if (world.nearby() != null && !world.nearby().allows(wall)) return false;
        int x1 = wall.x0 + wall.wide - 1;
        int z1 = wall.z0 + wall.deep - 1;
        List<WatercourseShape> shapes = planner.shapesTouching(wall.x0 - CLEAR, wall.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR);
        for (int c = 0; c < wall.ground.length; c++) {
            if (!wall.changed(c)) continue;
            int x = wall.x0 + c / wall.deep;
            int z = wall.z0 + c % wall.deep;
            for (int[] side : NEAR) {
                if (!shapes.isEmpty() && WatercourseFeature.classify(shapes, terrain, x + side[0], z + side[1]).kind()
                        != WatercourseFeature.Kind.NONE) return false;
            }
        }
        for (int cx = wall.x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = wall.z0 >> 4; cz <= z1 >> 4; cz++) {
                UndergroundRiver river = underground.at(cx << 4, cz << 4).orElse(null);
                int[][] tops = river == null ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int c = wall.index((cx << 4) + (i >> 4), (cz << 4) + (i & 15));
                    if (c >= 0 && wall.changed(c) && tops[i >> 4][i & 15] > wall.ground[c] - 8) return false;
                }
            }
        }
        return true;
    }

    private static final int[][] NEAR = {{0, 0}, {CLEAR, 0}, {-CLEAR, 0}, {0, CLEAR}, {0, -CLEAR}};
    static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** Still water, water that has just run out over an edge, falling water, and still water the land has there itself. */
    static final byte STILL = 1;
    static final byte SPILL = 2;
    static final byte FALLING = 3;
    static final byte LAKE = 4;
    static final int OUTSIDE = Integer.MIN_VALUE;

    /** One such wall, worked out from the land. */
    static final class Wall {
        final long seed;
        /** Its key, which its rock is drawn from. */
        final long key;
        final int x0;
        final int z0;
        final int wide;
        final int deep;
        /** The highest solid block of each column, or {@link #OUTSIDE} where the wall says nothing. */
        final int[] ground;
        /** The same before the wall was made. */
        final int[] natural;
        /** How much of the wall shows in a column, from 0 to 1. */
        final double[] share;
        /** Every block of water by its {@link #key(int, int)}. */
        final Int2ByteOpenHashMap water = new Int2ByteOpenHashMap();
        /** Columns with water in them. */
        final boolean[] wet;
        /** Blocks that have to be solid to hold it, and those among them that have to be rock, as they hang over water. */
        final IntOpenHashSet held = new IntOpenHashSet();
        final WatercourseTheme theme;
        /** Whether plants grow on it, and whether its water could freeze. */
        final boolean green;
        final boolean cold;
        final boolean dry;
        final boolean sound;
        /** How much moss, and how much hangs and grows, from 0 to 1. */
        final double moss;
        final double growth;
        /** What can be found beside it, once {@link FallTreasures} has planned it. */
        volatile FallTreasures.Group treasures;
        private final boolean[] pools;
        private final Slope slope;
        private final double cos;
        private final double sin;
        private final double middle;
        private final double half;
        /** Whether its water is a long reach that follows the foot, and not a broad lake. */
        private final boolean reach;
        /** Columns of water before it. */
        int lake;
        private final int sea;
        int threads;
        /** How many of them come out of the rock one, two and three blocks wide. */
        final int[] widths = new int[3];
        private int columns;
        private int top = Integer.MIN_VALUE;
        private int base = Integer.MAX_VALUE;
        private String fault = "";

        private Wall(WatercourseTerrain terrain, Land land, Slope slope, int squareX, int squareZ) {
            this.slope = slope;
            seed = WatercoursePlanner.mix(terrain.seed() ^ SALT, (int) Math.floor(slope.x), (int) Math.floor(slope.z));
            key = WatercourseTerrain.key((int) Math.floor(slope.x), (int) Math.floor(slope.z));
            var random = new SplittableRandom(seed);
            sea = terrain.seaLevel() - 1;
            cos = Math.cos(slope.way);
            sin = Math.sin(slope.way);
            middle = (slope.first + (slope.lines.size() - 1) / 2.0) * LINES;
            half = (slope.lines.size() - 1) * LINES / 2.0;
            double nearest = Double.MAX_VALUE;
            double furthest = -Double.MAX_VALUE;
            for (Line line : slope.lines) {
                nearest = Math.min(nearest, line.middle);
                furthest = Math.max(furthest, line.middle);
                top = Math.max(top, line.top);
                base = Math.min(base, line.base);
            }
            double lowX = Double.MAX_VALUE;
            double lowZ = Double.MAX_VALUE;
            double highX = -Double.MAX_VALUE;
            double highZ = -Double.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                double u = middle + (i < 2 ? -1 : 1) * (half + ENDS + 1);
                double v = (i & 1) == 0 ? nearest - 4 - BEHIND : furthest + 4 + BEFORE;
                double x = slope.x - sin * u + cos * v;
                double z = slope.z + cos * u + sin * v;
                lowX = Math.min(lowX, x);
                lowZ = Math.min(lowZ, z);
                highX = Math.max(highX, x);
                highZ = Math.max(highZ, z);
            }
            x0 = Math.floorDiv((int) Math.floor(lowX), 4) * 4;
            z0 = Math.floorDiv((int) Math.floor(lowZ), 4) * 4;
            wide = (int) Math.ceil(highX) - x0 + 3;
            deep = (int) Math.ceil(highZ) - z0 + 3;
            ground = new int[wide * deep];
            natural = new int[wide * deep];
            share = new double[wide * deep];
            wet = new boolean[wide * deep];
            pools = new boolean[wide * deep];
            java.util.Arrays.fill(ground, OUTSIDE);
            var biome = terrain.biome((int) slope.x, (top + base) / 2, (int) slope.z);
            var kind = WatercourseTheme.of(biome);
            Biome climate = biome.value();
            // Snow anywhere on it means that its water could freeze there.
            boolean snowy = false;
            for (int i = 0; i < 9; i++) {
                double u = middle + (i % 3 - 1) * half;
                double v = between(u, Line::middle) + (i / 3 - 1) * 8;
                int x = (int) Math.floor(slope.x - sin * u + cos * v);
                int z = (int) Math.floor(slope.z + cos * u + sin * v);
                var at = new BlockPos(x, i / 3 == 0 ? top : i / 3 == 1 ? (top + base) / 2 : base, z);
                snowy |= terrain.biome(x, at.getY(), z).value().coldEnoughToSnow(at, terrain.seaLevel());
            }
            cold = snowy;
            dry = !climate.hasPrecipitation() || kind == WatercourseTheme.SANDSTONE || kind == WatercourseTheme.OASIS
                    || kind == WatercourseTheme.SAVANNA;
            green = !cold && !dry;
            double roll = random.nextDouble();
            theme = kind == WatercourseTheme.TEMPERATE && !cold ? base <= terrain.seaLevel() + 1 && roll < 0.5 ? WatercourseTheme.COASTAL
                    : roll > 0.84 ? WatercourseTheme.TRAVERTINE : kind : kind;
            moss = random.nextDouble();
            growth = random.nextDouble();
            reach = random.nextDouble() < 0.4;
            boolean inside = x0 >= squareX * SQUARE && z0 >= squareZ * SQUARE && x0 + wide <= (squareX + 1) * SQUARE
                    && z0 + deep <= (squareZ + 1) * SQUARE;
            if (!inside || WaterfallBiomes.floating(biome)) {
                fault = "outside";
                sound = false;
                return;
            }
            land.between(base - 12, top + 12);
            if (!read(terrain, land)) {
                sound = false;
                return;
            }
            shape(random);
            pool(random);
            thread(random);
            hold();
            if (lake < Math.max(LEAST_WATER, 5 * half)) fault = "water " + lake;
            int across = widths[0] + 2 * widths[1] + 3 * widths[2];
            if (threads < LEAST_SEEPS || across < Math.max(LEAST_THREADS, 0.7 * half)) fault = "threads " + threads;
            String broken = broken();
            if (broken != null) fault = broken;
            sound = fault.isEmpty();
        }

        /** A block's place in {@link #water}. */
        static int key(int c, int y) {
            return c << 9 | y + 128;
        }

        int index(int x, int z) {
            return x < x0 || z < z0 || x >= x0 + wide || z >= z0 + deep ? -1 : (x - x0) * deep + z - z0;
        }

        boolean covers(int minX, int minZ, int maxX, int maxZ) {
            return x0 <= maxX && z0 <= maxZ && x0 + wide > minX && z0 + deep > minZ;
        }

        /** Whether the wall makes anything of a column. */
        boolean changed(int c) {
            return ground[c] != OUTSIDE && (wet[c] || ground[c] != natural[c]);
        }

        private double along(int x, int z) {
            return -sin * (x + 0.5 - slope.x) + cos * (z + 0.5 - slope.z);
        }

        private double out(int x, int z) {
            return cos * (x + 0.5 - slope.x) + sin * (z + 0.5 - slope.z);
        }

        /** Something of the lines at a place along the wall, between two of them. */
        private double between(double along, java.util.function.ToDoubleFunction<Line> what) {
            double at = Math.clamp(along / LINES - slope.first, 0, slope.lines.size() - 1.001);
            int i = (int) at;
            double t = WatercourseBanks.fade(at - i);
            return what.applyAsDouble(slope.lines.get(i)) * (1 - t) + what.applyAsDouble(slope.lines.get(i + 1)) * t;
        }

        /** The land around, from every fourth block of it, and whether it is solid. */
        private boolean read(WatercourseTerrain terrain, Land land) {
            int high = 0;
            int hollow = 0;
            for (int i = 0; i < wide; i++) {
                for (int j = 0; j < deep; j++) {
                    int x = x0 + i;
                    int z = z0 + j;
                    double u = along(x, z);
                    double off = out(x, z) - between(u, Line::middle);
                    double aside = Math.abs(u - middle) - half;
                    if (aside > ENDS || off < -4 - BEHIND || off > 4 + BEFORE) continue;
                    int a = x0 + (i & -Land.EVERY);
                    int b = z0 + (j & -Land.EVERY);
                    int wetted = 0;
                    for (int k = 0; k < 4; k++) {
                        int nx = a + Land.EVERY * (k & 1);
                        int nz = b + Land.EVERY * (k >> 1);
                        if (land.surface(nx, nz) > land.floor(nx, nz)) wetted++;
                    }
                    int c = i * deep + j;
                    natural[c] = land.about(x, z);
                    ground[c] = natural[c];
                    double sides = WatercourseBanks.fade(Math.clamp(-aside / ENDS + 0.5, 0, 1));
                    double ends = Math.clamp(Math.min((off + 4 + BEHIND) / 4, (4 + BEFORE - off) / 4), 0, 1);
                    share[c] = sides * ends;
                    // Caves further in stay behind the rock.
                    if (share[c] > 0.3 && off > -4 && natural[c] > base + 4) {
                        high++;
                        if (land.hollow(a, b, base + 1)) hollow++;
                    }
                    // The shore of water that is there already has to be known to the block.
                    boolean shore = wetted > 0 && wetted < 4 || wetted == 0 && natural[c] < terrain.seaLevel() && share[c] > 0;
                    if (wetted == 4 || shore && land.surface(x, z) > land.floor(x, z)) {
                        int surface = shore ? land.surface(x, z) : land.surface(a, b);
                        ground[c] = natural[c] = surface - 1;
                        share[c] = 0;
                        this.water.put(key(c, surface), LAKE);
                    }
                }
            }
            // Threads down an overhang would hang in the air.
            return hollow <= 0.1 * high;
        }

        // --- the rock ---

        /** Makes the slope steeper and breaks it into ledges along its contours. */
        private void shape(SplittableRandom random) {
            double contrast = 1.7 + 0.9 * random.nextDouble();
            double center = 0.5 + 0.12 * random.nextDouble();
            double tilt = 0.12 * (random.nextDouble() - 0.5);
            double wave = 0.6 + 1.6 * random.nextDouble();
            double thick = 4.5 + 5 * random.nextDouble();
            List<double[]> ledges = new ArrayList<>();
            for (double y = 3 + 4 * random.nextDouble(); y < top - base + 4; ) {
                double step = thick * (0.65 + 0.8 * random.nextDouble());
                // Its height, how much of the rock over it is cut back, and how much of it is broken away.
                ledges.add(new double[]{y, step * (0.5 + 0.4 * random.nextDouble()), 0.6 * random.nextDouble() - 0.25, 0.3 * (random.nextDouble() - 0.5)});
                y += step;
            }
            for (int c = 0; c < ground.length; c++) {
                if (ground[c] == OUTSIDE || share[c] <= 0) continue;
                int x = x0 + c / deep;
                int z = z0 + c % deep;
                double u = along(x, z);
                double low = between(u, Line::base);
                double high = between(u, Line::top);
                double land = smooth(c);
                if (land <= low || land >= high) continue;
                double rough = 1.1 * WatercourseBanks.noise(seed + 3, x / 4.5, z / 4.5);
                double at = Math.clamp((land + rough - low) / (high - low), 0, 1);
                double to = low + (high - low) * Math.clamp(center + (at - center) * contrast + 0.06, 0, 1);
                double drift = tilt * (u - middle) + wave * WatercourseBanks.noise(seed + 4, u / 11, 0.5);
                for (int i = 0; i < ledges.size(); i++) {
                    double[] ledge = ledges.get(i);
                    double level = base + ledge[0] + drift + ledge[3] * (u - middle);
                    if (level > high - 2.5 || level < low + 2 || to < level - 0.8 || to > level + ledge[1]) continue;
                    if (WatercourseBanks.noise(seed + 10 + i, u / 7, 0.5) < ledge[2]) continue;
                    to = level;
                    break;
                }
                ground[c] = (int) Math.round(natural[c] + (to - natural[c]) * share[c] * front(c));
            }
            for (int pass = 0; pass < 2; pass++) plain();
        }

        /** How much of the wall there is at a column, which is nothing further out over the water. */
        private double front(int c) {
            int x = x0 + c / deep;
            int z = z0 + c % deep;
            return Math.clamp((4 + FOOT - out(x, z) + between(along(x, z), Line::middle)) / 4, 0, 1);
        }

        private double smooth(int c) {
            double sum = 2 * natural[c];
            int count = 2;
            for (int[] side : SIDES) {
                int n = beside(c, side);
                if (n < 0 || ground[n] == OUTSIDE) continue;
                sum += natural[n];
                count++;
            }
            return sum / count;
        }

        /** Takes single columns off that stand out of the ground, and fills single holes. */
        private void plain() {
            int[] before = ground.clone();
            for (int c = 0; c < ground.length; c++) {
                if (before[c] == OUTSIDE || share[c] <= 0) continue;
                int higher = 0;
                int lower = 0;
                int next = Integer.MIN_VALUE;
                int under = Integer.MAX_VALUE;
                for (int[] side : SIDES) {
                    int n = beside(c, side);
                    if (n < 0 || before[n] == OUTSIDE) continue;
                    if (before[n] > before[c]) {
                        higher++;
                        under = Math.min(under, before[n]);
                    } else if (before[n] < before[c]) {
                        lower++;
                        next = Math.max(next, before[n]);
                    }
                }
                if (lower >= 3 && higher == 0) ground[c] = next;
                else if (higher >= 3 && lower == 0) ground[c] = under;
            }
        }

        private int beside(int c, int[] side) {
            int i = c / deep + side[0];
            int j = c % deep + side[1];
            return i < 0 || j < 0 || i >= wide || j >= deep ? -1 : i * deep + j;
        }

        // --- the water at the foot ---

        /** Lays a lake or a long reach of water before the foot, with small pools over it where the foot climbs. */
        private void pool(SplittableRandom random) {
            int from = (int) Math.ceil(middle - half);
            int count = (int) Math.floor(middle + half) - from + 1;
            double[] foot = new double[count];
            int[] level = new int[count];
            for (int i = 0; i < count; i++) {
                double u = from + i;
                double low = between(u, Line::base);
                double v = between(u, Line::middle) - 4;
                foot[i] = Double.NaN;
                level[i] = Integer.MAX_VALUE;
                for (; v < furthest(u); v += 0.5) {
                    int c = place(u, v);
                    if (c < 0 || ground[c] == OUTSIDE || ground[c] > low + 1.2) continue;
                    foot[i] = v;
                    int ahead = place(u, v + 1.5);
                    level[i] = Math.min(ground[c], ahead < 0 || ground[ahead] == OUTSIDE ? ground[c] : ground[ahead]);
                    break;
                }
            }
            // Stretches of one level each. Neighbours that differ little are one.
            int[] held = new int[count];
            List<int[]> stretches = new ArrayList<>();
            for (int i = 0; i < count; ) {
                int to = Math.min(count, i + 7 + random.nextInt(8));
                if (count - to < 5) to = count;
                int low = Integer.MAX_VALUE;
                for (int k = i; k < to; k++) low = Math.min(low, level[k]);
                if (!stretches.isEmpty() && Math.abs(stretches.getLast()[2] - low) <= (cold ? 3 : 1)) {
                    stretches.getLast()[1] = to;
                    stretches.getLast()[2] = Math.min(stretches.getLast()[2], low);
                } else stretches.add(new int[]{i, to, low});
                i = to;
            }
            // Never lower than the sea, which may lie closer than the plan knows.
            for (int[] stretch : stretches) stretch[2] = Math.max(stretch[2], sea);
            for (int[] stretch : stretches) for (int k = stretch[0]; k < stretch[1]; k++) held[k] = stretch[2];
            // One level for the lake: the one at which the land takes in most of it with the least digging.
            double wide = Math.min(20, 8 + 0.28 * half) * (0.75 + 0.35 * random.nextDouble());
            double broad = reach ? 6 + 2.5 * random.nextDouble() : wide;
            double heart = middle + 0.5 * half * (random.nextDouble() - 0.5);
            double[] far = new double[ground.length];
            int[] at = new int[ground.length];
            int own = 0;
            int surface = 0;
            for (int c = 0; c < ground.length; c++) {
                far[c] = -1;
                if (ground[c] == OUTSIDE) continue;
                int x = x0 + c / deep;
                int z = z0 + c % deep;
                double u = along(x, z);
                int i = (int) Math.round(u) - from;
                if (i < 0 || i >= count || Double.isNaN(foot[i])) continue;
                double off = out(x, z) - foot[i];
                if (lake(c)) {
                    if (off < 0 || off > 20) continue;
                    own++;
                    surface = Math.max(surface, ground[c] + 1);
                    continue;
                }
                double side = u < heart ? (heart - u) / (heart - middle + half + 1) : (u - heart) / (middle + half + 1 - heart);
                double round = reach ? Math.pow(Math.max(0, 1 - Math.pow(side, 6)), 0.5) : Math.sqrt(Math.max(0, 1 - Math.pow(side, 2.6)));
                double edge = 1.5 + (broad - 1.5) * round + (reach ? 1.4 : 2.2) * WatercourseBanks.noise(seed + 20, x / 8.0, z / 8.0)
                        + 0.9 * WatercourseBanks.noise(seed + 23, x / 3.5, z / 3.5);
                if (off < -0.8 || off > edge || share[c] <= 0.2) continue;
                far[c] = Math.max(0, off);
                at[c] = i;
            }
            int low = Integer.MAX_VALUE;
            for (int i = 0; i < count; i++) low = Math.min(low, level[i]);
            int main = Integer.MIN_VALUE;
            double most = 0;
            for (int y = Math.max(sea, low - SUNK); y <= low + 4; y++) {
                double sum = own > 20 && y == surface ? own : 0;
                for (int c = 0; c < ground.length; c++) {
                    if (far[c] >= 0 && fits(ground[c], y)) sum += 1 - 0.09 * Math.max(0, ground[c] - y);
                }
                if (sum <= most) continue;
                most = sum;
                main = y;
            }
            int[] pool = new int[ground.length];
            java.util.Arrays.fill(pool, OUTSIDE);
            for (int c = 0; c < ground.length; c++) {
                if (far[c] < 0) continue;
                int i = at[c];
                if (Math.abs(level[i] - 1 - main) <= DUG - 1) {
                    if (fits(ground[c], main)) pool[c] = main;
                } else if (i > 0 && i < count - 1 && far[c] < 3 && ground[c] <= held[i] + 3 && ground[c] >= held[i] - 2) pool[c] = held[i];
            }
            shrink(pool);
            puddles(pool, main);
            settle(pool);
            int[] shore = shore(pool);
            lake = own;
            for (int c = 0; c < ground.length; c++) {
                if (pool[c] == OUTSIDE) continue;
                if (pool[c] == main) lake++;
                double rough = 0.9 * WatercourseBanks.noise(seed + 21, (c / deep) / 4.0, (c % deep) / 4.0);
                int down = pool[c] != main ? shore[c] > 1 ? 2 : 1 : (int) Math.clamp(Math.round(0.4 + 0.62 * shore[c] + rough), 1, DEEP);
                int bed = Math.min(pool[c] - down, Math.max(ground[c], pool[c] - DEEP));
                ground[c] = bed;
                pools[c] = true;
                for (int y = bed + 1; y <= pool[c]; y++) water.put(key(c, y), STILL);
            }
            soften(pool);
            // Where one stretch lies over the next, its water runs over.
            for (int c = 0; c < ground.length; c++) {
                if (pool[c] == OUTSIDE) continue;
                for (int[] side : SIDES) {
                    int n = beside(c, side);
                    if (open(n, pool[c])) pour(n, pool[c], new IntArrayList(), 0);
                }
            }
        }

        private double furthest(double u) {
            return between(u, Line::middle) + FOOT;
        }

        private int place(double u, double v) {
            return index((int) Math.floor(slope.x - sin * u + cos * v), (int) Math.floor(slope.z + cos * u + sin * v));
        }

        private boolean lake(int c) {
            return ground[c] != OUTSIDE && water.get(key(c, ground[c] + 1)) == LAKE;
        }

        /** Whether a lake with its surface at a height takes in ground as high as this. */
        private static boolean fits(int ground, int y) {
            return ground >= y - DEEP && ground <= y + DUG;
        }

        /** Takes small waters out that lie apart from the lake, unless they join water of the land. */
        private void puddles(int[] pool, int main) {
            boolean[] seen = new boolean[pool.length];
            for (int start = 0; start < pool.length; start++) {
                if (pool[start] != main || seen[start]) continue;
                IntArrayList part = new IntArrayList(new int[]{start});
                seen[start] = true;
                boolean joins = false;
                for (int k = 0; k < part.size(); k++) {
                    for (int[] side : SIDES) {
                        int n = beside(part.getInt(k), side);
                        if (n < 0) continue;
                        joins |= lake(n);
                        if (seen[n] || pool[n] != main) continue;
                        seen[n] = true;
                        part.add(n);
                    }
                }
                if (part.size() < 24 && !joins) for (int c : part) pool[c] = OUTSIDE;
            }
        }

        /** How many blocks each column of the water lies from its shore. */
        private int[] shore(int[] pool) {
            int[] away = new int[pool.length];
            IntArrayList queue = new IntArrayList();
            for (int c = 0; c < pool.length; c++) {
                if (pool[c] == OUTSIDE) continue;
                for (int[] side : SIDES) {
                    int n = beside(c, side);
                    if (pool[n] == pool[c] || lake(n)) continue;
                    away[c] = 1;
                    queue.add(c);
                    break;
                }
            }
            for (int k = 0; k < queue.size(); k++) {
                int c = queue.getInt(k);
                for (int[] side : SIDES) {
                    int n = beside(c, side);
                    if (n < 0 || pool[n] == OUTSIDE || away[n] != 0) continue;
                    away[n] = away[c] + 1;
                    queue.add(n);
                }
            }
            // Water that lies open to the land's own on every side.
            for (int c = 0; c < pool.length; c++) if (pool[c] != OUTSIDE && away[c] == 0) away[c] = DEEP;
            return away;
        }

        /** Takes columns out of the pool until ground can hold the rest, and raises that ground. */
        private void settle(int[] pool) {
            shrink(pool);
            for (int c = 0; c < pool.length; c++) {
                if (pool[c] == OUTSIDE) continue;
                for (int[] side : SIDES) {
                    int n = beside(c, side);
                    if (pool[n] == OUTSIDE && !lake(n)) ground[n] = Math.max(ground[n], pool[c]);
                }
            }
        }

        private void shrink(int[] pool) {
            boolean again = true;
            while (again) {
                again = false;
                for (int c = 0; c < pool.length; c++) {
                    if (pool[c] == OUTSIDE) continue;
                    int over = 0;
                    int highest = OUTSIDE;
                    boolean holds = true;
                    int near = 0;
                    for (int[] side : SIDES) {
                        int n = beside(c, side);
                        if (n < 0 || ground[n] == OUTSIDE) {
                            holds = false;
                            continue;
                        }
                        if (pool[n] != OUTSIDE) {
                            near++;
                            if (pool[n] > pool[c]) {
                                over++;
                                highest = Math.max(highest, pool[n]);
                            }
                            // Ice on the upper water would cut off what runs over.
                            if (cold && pool[n] < pool[c]) holds = false;
                        } else if (lake(n)) {
                            if (ground[n] + 1 != pool[c]) holds = false;
                        } else if (ground[n] < pool[c] - 2) holds = false;
                    }
                    if (over >= 2) {
                        // Two waters over one block would make a new source there: a rock parts them.
                        ground[c] = highest;
                        pool[c] = OUTSIDE;
                        again = true;
                    } else if (!holds || near == 0) {
                        if (cold) ground[c] = Math.max(ground[c], pool[c]);
                        pool[c] = OUTSIDE;
                        again = true;
                    }
                }
            }
        }

        /** Eases the ground around the pool: down to it where it is cut in, and from its rim where that is raised. */
        private void soften(int[] pool) {
            int[] level = pool.clone();
            int[] away = new int[pool.length];
            for (int step = 1; step <= 11; step++) {
                int[] before = level.clone();
                for (int c = 0; c < pool.length; c++) {
                    if (before[c] != OUTSIDE || ground[c] == OUTSIDE || lake(c)) continue;
                    for (int[] side : SIDES) {
                        int n = beside(c, side);
                        if (n < 0 || before[n] == OUTSIDE) continue;
                        level[c] = Math.max(level[c], before[n]);
                        away[c] = step;
                    }
                }
            }
            for (int c = 0; c < pool.length; c++) {
                if (away[c] == 0) continue;
                int x = x0 + c / deep;
                int z = z0 + c % deep;
                double u = along(x, z);
                // The wall itself stands as it is.
                if (out(x, z) < between(u, Line::middle) + 1 && ground[c] > level[c] + 3) continue;
                double slack = 0.7 * WatercourseBanks.noise(seed + 22, x / 3.5, z / 3.5);
                int most = level[c] + (int) Math.round(0.85 * away[c] + slack);
                // Low land beyond the shore rises to it, or the rim would stand there as a dam.
                int least = level[c] - (int) Math.round(0.55 * Math.max(0, away[c] - 2 - Math.abs(slack)));
                if (away[c] <= 7 && ground[c] > most && ground[c] <= most + 5) ground[c] = most;
                else if (ground[c] < least && ground[c] >= least - 5) ground[c] = least;
            }
        }

        // --- the threads ---

        private boolean open(int c, int y) {
            return c >= 0 && ground[c] != OUTSIDE && y > ground[c] && !water.containsKey(key(c, y));
        }

        private boolean solid(int c, int y) {
            return c >= 0 && ground[c] != OUTSIDE && y <= ground[c] && !water.containsKey(key(c, y));
        }

        /** Lets water out of the rock in one place after another. */
        private void thread(SplittableRandom random) {
            // A layer that lets water through lies over one that doesn't: many seeps start along that line.
            double[] lines = new double[1 + random.nextInt(3)];
            for (int i = 0; i < lines.length; i++) lines[i] = i == 0 ? 0.72 + 0.24 * random.nextDouble() : 0.3 + 0.55 * random.nextDouble();
            double tilt = 0.1 * (random.nextDouble() - 0.5);
            double close = 1.5 + 0.6 * random.nextDouble();
            double loose = 0.5 + 1.8 * random.nextDouble();
            double groups = 4 + 7 * random.nextDouble();
            double narrow = 0.4 + 0.5 * random.nextDouble();
            List<int[]> faces = new ArrayList<>();
            for (int s = 0; s < ground.length; s++) {
                if (ground[s] == OUTSIDE || share[s] < 0.45 || front(s) < 0.5) continue;
                for (int[] side : SIDES) {
                    int f = beside(s, side);
                    if (f >= 0 && ground[f] != OUTSIDE && ground[s] - Math.max(ground[f], surface(f)) >= 4) faces.add(new int[]{s, f});
                }
            }
            for (int i = faces.size() - 1; i > 0; i--) Collections.swap(faces, i, random.nextInt(i + 1));
            for (int pass = 0; pass < 8; pass++) {
                for (int[] face : faces) {
                    int s = face[0];
                    int f = face[1];
                    int x = x0 + f / deep;
                    int z = z0 + f % deep;
                    double u = along(x, z);
                    int lowest = Math.max(ground[f], surface(f)) + 3;
                    int highest = Math.min(ground[s] - 1, top + 1);
                    double y;
                    if (pass == 0) {
                        double low = between(u, Line::base);
                        double line = lines[random.nextInt(lines.length)];
                        y = low + (between(u, Line::top) - low) * line + tilt * (u - middle) + 1.8 * WatercourseBanks.noise(seed + 30, u / 5, line * 9)
                                + random.nextDouble() * 1.5;
                        if (y > highest + 2 || y < lowest) continue;
                        y = Math.min(y, highest);
                    } else {
                        if (random.nextDouble() < 0.35) continue;
                        y = lowest + (highest - lowest) * Math.sqrt(random.nextDouble());
                    }
                    // Rock on both sides and behind holds the seep, so it lies no higher than the lowest of them.
                    for (int[] side : SIDES) {
                        int n = beside(s, side);
                        if (n != f && n >= 0 && ground[n] != OUTSIDE) y = Math.min(y, ground[n]);
                    }
                    if (y < lowest) continue;
                    double gather = 0.5 + 0.5 * WatercourseBanks.noise(seed + 31, u / groups, y / 9);
                    double apart = close + loose * WatercourseBanks.fade(Math.clamp(1.7 * gather - 0.5, 0, 1));
                    if (!room(f, (int) y, apart)) continue;
                    // Broad seeps find room only while there are few others, so narrow ones wait for what those leave.
                    int broad = pass < 5 && random.nextDouble() < 0.7 ? 3 : 2;
                    int least = pass < 3 ? broad : widths[0] < narrow * (widths[1] + widths[2]) + 1 ? 1 : 2;
                    for (; broad >= least; broad--) {
                        IntArrayList added = new IntArrayList();
                        if (seep(s, f, (int) y, broad, apart, added, random)) {
                            threads++;
                            widths[broad - 1]++;
                            break;
                        }
                        undo(added);
                    }
                }
            }
            for (int c = 0; c < ground.length; c++) {
                if (ground[c] == OUTSIDE) continue;
                boolean falls = false;
                for (int y = lowest(); y <= highest(); y++) {
                    byte kind = water.get(key(c, y));
                    wet[c] |= kind != 0 && kind != LAKE;
                    falls |= kind == FALLING;
                }
                if (falls) columns++;
            }
        }

        /** Takes a thread out again, also from the top of any other it fell into. */
        private void undo(IntArrayList added) {
            for (int[] column : raised.reversed()) ground[column[0]] = column[1];
            for (int k : added) water.remove(k);
            for (int k : added) if (water.get(k - 1) == FALLING) water.put(k - 1, SPILL);
        }

        private int surface(int c) {
            int y = ground[c];
            while (water.get(key(c, y + 1)) == STILL || water.get(key(c, y + 1)) == LAKE) y++;
            return y;
        }

        /** Whether no other thread runs down close to a place. */
        private boolean room(int f, int y, double apart) {
            int reach = (int) Math.ceil(apart);
            for (int di = -reach; di <= reach; di++) {
                for (int dj = -reach; dj <= reach; dj++) {
                    if (di * di + dj * dj >= apart * apart) continue;
                    int i = f / deep + di;
                    int j = f % deep + dj;
                    if (i < 0 || j < 0 || i >= wide || j >= deep) continue;
                    byte kind = water.get(key(i * deep + j, y - 1));
                    if (kind == SPILL || kind == FALLING) return false;
                }
            }
            return true;
        }

        /** Columns raised for the thread that is being drawn, with their ground before, and whether it may part in two. */
        private final List<int[]> raised = new ArrayList<>();
        private boolean splits;

        /** What the parts of the same seep beside the one being drawn have laid already. */
        private final IntOpenHashSet lanes = new IntOpenHashSet();

        /** Opens a seep some blocks wide in the rock, each of them with its own fall below it. */
        private boolean seep(int s, int f, int y, int broad, double apart, IntArrayList added, SplittableRandom random) {
            raised.clear();
            lanes.clear();
            splits = broad == 1 && random.nextDouble() < 0.1;
            int depth = random.nextDouble() < 0.12 ? -1 : 0;
            int turn = random.nextBoolean() ? 1 : -1;
            // A little lower the rock may close over all of it where it doesn't here.
            List<int[]> parts = null;
            for (int down = 0; down < (broad == 1 ? 1 : 3) && parts == null; down++) parts = parts(s, f, y - down, broad, turn);
            if (parts == null) return false;
            y = parts.getFirst()[2];
            for (int[] part : parts) if (broad > 1 && !room(part[1], y, apart)) return false;
            for (int[] part : parts) put(part[0], y, STILL, added);
            for (int[] part : parts) {
                // The one beside it may have filled this place on its way.
                if (open(part[1], y) && !pour(part[1], y, added, depth)) return false;
                lanes.addAll(added);
            }
            return lasts(added) && alone(added);
        }

        /** The blocks of a seep and those before them, side by side along the face and around its corners, or null. */
        private List<int[]> parts(int s, int f, int y, int broad, int turn) {
            List<int[]> parts = new ArrayList<>();
            parts.add(new int[]{s, f, y});
            for (int way = turn; parts.size() < broad; ) {
                int[] next = next(way == turn ? parts.getLast() : parts.getFirst(), y, way);
                if (next != null && way == turn) parts.add(next);
                else if (next != null) parts.addFirst(next);
                else if (way == turn) way = -turn;
                else return null;
            }
            for (int[] part : parts) {
                if (!solid(part[0], y) || !solid(part[0], y - 1) || !solid(part[0], y + 1) || !open(part[1], y)
                        || y < Math.max(ground[part[1]], surface(part[1])) + 2) return null;
                for (int[] side : SIDES) {
                    int n = beside(part[0], side);
                    boolean front = false;
                    for (int[] other : parts) front |= other[1] == n;
                    if (!front && !solid(n, y)) return null;
                }
            }
            return parts;
        }

        /** The block of the face next to one of it, with the open one before it, or null where the face ends. */
        private int[] next(int[] part, int y, int way) {
            int di = part[1] / deep - part[0] / deep;
            int dj = part[1] % deep - part[0] % deep;
            int[] aside = {-dj * way, di * way};
            int s = beside(part[0], aside);
            int f = beside(part[1], aside);
            if (s < 0 || f < 0) return null;
            if (open(s, y)) {
                f = s;
                s = beside(s, new int[]{-di, -dj});
            } else if (solid(f, y)) {
                s = f;
                f = beside(f, new int[]{di, dj});
            }
            return s >= 0 && solid(s, y) && open(f, y) ? new int[]{s, f, y} : null;
        }

        /** Whether water lies at a place that is not of the thread being drawn, or of a part of it beside this one. */
        private boolean other(int k, IntArrayList added) {
            return water.containsKey(k) && (lanes.contains(k) || !added.contains(k));
        }

        private void put(int c, int y, byte kind, IntArrayList added) {
            water.put(key(c, y), kind);
            added.add(key(c, y));
        }

        /**
         * Follows water that runs into a column at a height down to still water, and on from every ledge it lands on.
         *
         * @param depth how many ledges it has run over; below 0 for water that may end in a wet hollow on one
         */
        private boolean pour(int c, int y, IntArrayList added, int depth) {
            if (depth > 14) return false;
            int to = y;
            while (open(c, to)) to--;
            if (ground[c] == OUTSIDE || to == y) return to != y;
            byte below = water.get(key(c, to));
            if (below == SPILL) {
                // Another thread begins further down here: this one falls into it.
                water.put(key(c, to), FALLING);
            }
            for (int k = to + 1; k <= y; k++) put(c, k, k == y ? SPILL : FALLING, added);
            if (below != 0) return true;
            return hollow(c, to, added, depth);
        }

        /** Makes a hollow in the rock where water lands, and leads it on over the edge of the ledge. */
        private boolean hollow(int c, int y, IntArrayList added, int depth) {
            if (share[c] <= 0.05 || !solid(c, y - 1)) return false;
            put(c, y, STILL, added);
            int joined = 0;
            List<Integer> over = new ArrayList<>();
            for (int[] side : SIDES) {
                int n = beside(c, side);
                if (n < 0 || ground[n] == OUTSIDE) return false;
                if (other(key(n, y), added)) joined++;
                else if (open(n, y)) over.add(n);
            }
            // On a slanting wall a hollow is open to two sides. Rock closes all but one, or threads would widen into fans.
            while (over.size() > (splits ? 2 : 1)) {
                int first = over.getFirst();
                for (int n : over) if (ground[n] < ground[first]) first = n;
                int shut = over.get(over.getFirst() == first ? 1 : 0);
                over.remove((Integer) shut);
                if (share[shut] <= 0.05 || pools[shut] || lake(shut) || !clearDown(shut, y)) return false;
                raised.add(new int[]{shut, ground[shut]});
                ground[shut] = y;
            }
            if (over.isEmpty() && joined == 0) return ledge(c, y, added, depth);
            for (int n : over) if (open(n, y) && !pour(n, y, added, Math.max(0, depth) + 1)) return false;
            return true;
        }

        /** Whether a column has no water, so that its ground may be raised to a height. */
        private boolean clearDown(int c, int y) {
            for (int k = ground[c]; k <= y; k++) if (water.containsKey(key(c, k))) return false;
            for (int[] side : SIDES) {
                // It must not close the way of water that is there already.
                int n = beside(c, side);
                for (int k = ground[c] + 1; k <= y; k++) if (n < 0 || water.get(key(n, k)) == LAKE) return false;
            }
            return true;
        }

        /** The furthest water runs along a ledge. */
        private static final int RUN = 6;

        /** Leads water along a level ledge to its edge, or to other water on it. */
        private boolean ledge(int c, int y, IntArrayList added, int depth) {
            // Open water freezes where it is cold, and would run dry.
            if (cold) return false;
            Map<Integer, Integer> from = new LinkedHashMap<>();
            List<Integer> queue = new ArrayList<>(List.of(c));
            from.put(c, -1);
            int found = -1;
            search:
            for (int i = 0; i < queue.size() && queue.size() < 60; i++) {
                int at = queue.get(i);
                int turn = (int) (WatercoursePlanner.mix(seed, at, y) >>> 62);
                for (int k = 0; k < 4; k++) {
                    int n = beside(at, SIDES[k + turn & 3]);
                    if (n < 0 || ground[n] == OUTSIDE || from.containsKey(n)) continue;
                    if (at != c && (open(n, y) || other(key(n, y), added))) {
                        found = at;
                        break search;
                    }
                    if (ground[n] == y && solid(n, y) && solid(n, y - 1) && share[n] > 0.05) {
                        from.put(n, at);
                        queue.add(n);
                    }
                }
            }
            if (found < 0) return depth < 0;
            List<Integer> way = new ArrayList<>();
            for (int at = found; at != c; at = from.get(at)) way.add(at);
            if (way.size() > RUN) return depth < 0;
            for (int at : way) put(at, y, STILL, added);
            for (int at : way) {
                for (int[] side : SIDES) {
                    int n = beside(at, side);
                    if (n < 0 || ground[n] == OUTSIDE) return false;
                    if (open(n, y) && !pour(n, y, added, Math.max(0, depth) + 1)) return false;
                }
            }
            return true;
        }

        /** Whether a thread keeps apart from the others for most of its way, so they don't close up into a curtain. */
        private boolean alone(IntArrayList added) {
            var own = new IntOpenHashSet(added);
            int falls = 0;
            int beside = 0;
            for (int k : added) {
                if (water.get(k) == STILL) continue;
                falls++;
                for (int[] side : SIDES) {
                    int n = beside(k >>> 9, side);
                    int other = n < 0 ? 0 : n << 9 | k & 511;
                    byte kind = n < 0 || own.contains(other) ? 0 : water.get(other);
                    if (kind != SPILL && kind != FALLING) continue;
                    beside++;
                    break;
                }
            }
            if (beside > 0.3 * falls) return false;
            for (int k : added) if (water.get(k) != STILL && crowded(k)) return false;
            return true;
        }

        /** Whether more than three threads run down side by side at a place, corner to corner or closer. */
        private boolean crowded(int k) {
            IntArrayList group = new IntArrayList(new int[]{k});
            for (int at = 0; at < group.size(); at++) {
                int c = group.getInt(at) >>> 9;
                for (int di = -1; di <= 1; di++) {
                    for (int dj = -1; dj <= 1; dj++) {
                        int n = beside(c, new int[]{di, dj});
                        if (n < 0) continue;
                        int other = n << 9 | k & 511;
                        byte kind = water.get(other);
                        if (kind != SPILL && kind != FALLING || group.contains(other)) continue;
                        group.add(other);
                        if (group.size() > 3) return true;
                    }
                }
            }
            return false;
        }

        /** Whether the game leaves running water as it is, that is, whether none of it becomes a new source. */
        private boolean lasts(IntArrayList added) {
            for (int k : added) {
                int c = k >>> 9;
                int y = (k & 511) - 128;
                if (!steady(c, y)) return false;
                for (int[] side : SIDES) {
                    int n = beside(c, side);
                    if (n >= 0 && !steady(n, y)) return false;
                }
                if (!steady(c, y + 1)) return false;
            }
            return true;
        }

        private boolean still(int c, int y) {
            byte kind = c < 0 ? 0 : water.get(key(c, y));
            return kind == STILL || kind == LAKE;
        }

        private boolean steady(int c, int y) {
            byte kind = water.get(key(c, y));
            if (kind != SPILL && kind != FALLING) return true;
            if (water.get(key(c, y - 1)) == 0) return false;
            int beside = 0;
            for (int[] side : SIDES) if (still(beside(c, side), y)) beside++;
            return beside < 2 || !still(c, y - 1) && beside < 3;
        }

        /** Notes every block that has to hold the water. */
        private void hold() {
            for (var entry : water.int2ByteEntrySet()) {
                int k = entry.getIntKey();
                if (entry.getByteValue() != STILL) continue;
                int c = k >>> 9;
                int y = (k & 511) - 128;
                if (solid(c, y - 1)) held.add(key(c, y - 1));
                if (solid(c, y + 1)) held.add(key(c, y + 1));
                for (int[] side : SIDES) {
                    int n = beside(c, side);
                    if (solid(n, y)) held.add(key(n, y));
                }
            }
        }

        /** What is wrong with the water, or null. */
        private String broken() {
            for (var entry : water.int2ByteEntrySet()) {
                int c = entry.getIntKey() >>> 9;
                int y = (entry.getIntKey() & 511) - 128;
                byte kind = entry.getByteValue();
                if (kind == LAKE) continue;
                if (y < lowest() || y > highest()) return "outside";
                String at = " " + (x0 + c / deep) + " " + y + " " + (z0 + c % deep);
                if (kind != STILL) {
                    if (!steady(c, y)) return "unsteady" + at;
                    continue;
                }
                if (open(c, y - 1)) return "floating" + at;
                for (int[] side : SIDES) {
                    int n = beside(c, side);
                    if (n < 0 || ground[n] == OUTSIDE || open(n, y)) return "open" + at;
                }
            }
            return null;
        }

        // --- telling about it ---

        /** The heights between which all of its water lies. */
        int lowest() {
            return base - 8;
        }

        int highest() {
            return top + 2;
        }

        /** Whether a column is part of the water at the foot. */
        boolean pool(int c) {
            return pools[c];
        }

        double centerX() {
            return slope.x - sin * middle + cos * between(middle, Line::middle);
        }

        double centerZ() {
            return slope.z + cos * middle + sin * between(middle, Line::middle);
        }

        String describe() {
            return String.format(Locale.ROOT, "%s wall at %.0f %d %.0f: %.0f wide, %d high, %d threads (%d of 1 block, %d of 2, %d of 3), %s of %d",
                    theme.name().toLowerCase(Locale.ROOT), centerX(), base, centerZ(), 2 * half, top - base, threads,
                    widths[0], widths[1], widths[2],
                    reach ? "reach" : "lake", lake);
        }

        /** Where to stand to see the whole wall, over the land there: a position, yaw and pitch. */
        /** The heights its water lies between. */
        int base() {
            return base;
        }

        int top() {
            return top;
        }

        String view(WatercourseTerrain terrain) {
            double away = 12 + 0.65 * (half + 6);
            double x = centerX() + cos * away;
            double z = centerZ() + sin * away;
            double y = Math.max(base + 0.62 * (top - base) + 3, terrain.surface((int) Math.floor(x), (int) Math.floor(z)) + 9);
            double pitch = Math.toDegrees(Math.atan2(y + 1.6 - base - 0.45 * (top - base), away));
            return String.format(Locale.ROOT, "%.1f %.0f %.1f %.0f %.0f", x, y, z, Math.toDegrees(Math.atan2(cos, -sin)), pitch);
        }

        static boolean same(Wall a, Wall b) {
            return a == b || a != null && b != null && a.x0 == b.x0 && a.z0 == b.z0 && a.deep == b.deep && a.theme == b.theme
                    && java.util.Arrays.equals(a.ground, b.ground) && a.water.equals(b.water);
        }
    }
}
