package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.Watercourse.Outlet;
import wherewaterfalls.Watercourse.OutletType;
import wherewaterfalls.Watercourse.Segment;
import wherewaterfalls.Watercourse.SegmentType;
import wherewaterfalls.Watercourse.Source;
import wherewaterfalls.Watercourse.SourceType;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.SplittableRandom;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;

/**
 * Plans watercourses from the terrain noise. The world is divided into cells; each cell may hold one course, which
 * starts at the best source in the cell and follows the land down to water the noise already has: a sea, a river,
 * an aquifer lake, or another course.
 *
 * <p>Plans must come out the same whichever chunk asks first, on any thread. Each cell first routes a <em>raw</em>
 * course that depends on nothing but the noise. Its final course is the raw one, cut short where it first meets a
 * neighbouring course of higher priority: there it joins that course as a tributary if the neighbour is itself
 * untouched by courses above it, and is dropped otherwise. That depends on at most two rings of raw neighbours. A
 * course nothing cut short may then be led over into one further away ({@link CourseLinks}). No two final courses
 * ever cross.
 *
 * <p>Rivers are planned the same way on a coarser grid of regions, and rank above every local course: a brook that
 * meets a river joins it or isn't made. A river is routed twice, first on a coarse lattice to find its way to the sea
 * and then on the fine lattice within a corridor around that way, and stays within its region and a margin around it,
 * so a river depends only on the regions next to it and a brook on the few regions around its cell.
 */
final class WatercoursePlanner {
    /** Spacing of the lattice that courses are routed on. */
    static final int STEP = 8;
    /** Size of a planning cell. */
    static final int CELL = 256;
    /** Shortest and longest course, along its path. */
    static final int MIN_LENGTH = 96;
    static final int MAX_LENGTH = 320;
    /** Sources stay this far inside their cell, which bounds how far a course can reach. */
    private static final int MARGIN = 32;
    /** Cells around a cell whose raw courses can come within {@link #JOIN_REACH} lattice steps of its own. */
    private static final int REACH = 3;
    /** Lattice steps apart within which a course may turn to join another, and must, where they meet. */
    private static final int JOIN_REACH = 3;
    private static final int CLASH = 1;
    private static final double CELL_CHANCE = 0.85;
    private static final int SOURCE_TRIES = 8;
    private static final int ROUTE_TRIES = 2;
    /** Height the water must lose between source and outlet. */
    private static final int MIN_DROP = 12;
    /** Cascades of at least two blocks and falls a course must have. */
    private static final int MIN_DROPS = 3;
    /** Steps up to this height are cascades; higher ones are falls. */
    static final int CASCADE_STEP = 4;
    /** Deepest cut through a rise in the ground, so courses follow valleys rather than tunnel through hills. */
    private static final int MAX_CUT = 8;
    private static final int MAX_EXPANSIONS = 3000;
    private static final int CACHE_SIZE = 4096;

    private static final double FLAT_COST = 1.0;
    private static final double DESCENT_COST = 0.5;
    private static final double LAKE_COST = 0.3;
    private static final double CUT_COST = 0.6;
    private static final double MEANDER_COST = 0.6;
    private static final int MEANDER_SCALE = 48;
    private static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] DZ = {0, 1, 1, 1, 0, -1, -1, -1};

    private static final long CELL_SALT = 0x5761746572636F75L;
    private static final long PRIORITY_SALT = 0x7273655072696F72L;
    private static final long MEANDER_SALT = 0x4D65616E64657273L;
    private static final long SINK_SALT = 0x53696E6B686F6C65L;
    /** Share of cells whose course may drain into a cave when one lies below it. */
    private static final double SINK_CHANCE = 0.5;
    /** What draining underground costs, so a course reaches surface water instead when it lies not much further. */
    private static final double SINK_COST = 20;
    /** Lattice points apart that are checked for a cave below, and how many one route checks at most. */
    private static final int SINK_SPACING = 2 * STEP;
    private static final int SINK_CHECKS = 48;

    /** Size of a region, the cell of the river grid. */
    static final int REGION = 2048;
    /** How far beyond its region a river may run; regions two apart can't come near each other's rivers. */
    private static final int RIVER_SPILL = 960;
    /** River sources stay this far inside their region. */
    private static final int RIVER_MARGIN = 256;
    private static final double RIVER_CHANCE = 0.6;
    private static final int RIVER_SOURCE_TRIES = 24;
    private static final int RIVER_ROUTE_TRIES = 4;
    static final int RIVER_MIN_LENGTH = 640;
    /** A river first tries to run this much further than the shortest, chosen per region, so lengths vary. */
    private static final int RIVER_EXTRA = 960;
    static final int RIVER_MAX_LENGTH = 4096;
    private static final int RIVER_MIN_DROP = 48;
    /** Spacing of the coarse lattice a river first finds its way on. */
    private static final int COARSE = 32;
    private static final int COARSE_CUT = 20;
    private static final int COARSE_EXPANSIONS = 12000;
    /** How far from the coarse way the fine route may wander. */
    private static final int CORRIDOR = 48;
    private static final int RIVER_CUT = 14;
    private static final int RIVER_EXPANSIONS = 60000;
    /** Lattice steps within which a brook meets a river, and within which it may turn to join one. */
    private static final int RIVER_CLASH = 2;
    private static final int RIVER_REACH = 4;
    private static final int RIVER_CACHE_SIZE = 256;
    private static final long RIVER_SALT = 0x5269766572734772L;
    private static final long RIVER_PRIORITY_SALT = 0x5269767250726972L;

    /** How a route is searched: its lattice, how deep it may cut, how long it may run and where it may go. */
    private record Rules(int step, int maxCut, double maxLength, int minLength, int minDrop, int expansions,
                         boolean sinks, java.util.function.LongPredicate allowed, int meander, boolean pools,
                         CourseLinks.Goal goal) {
        Rules(int step, int maxCut, double maxLength, int minLength, int minDrop, int expansions, boolean sinks,
              java.util.function.LongPredicate allowed, int meander, boolean pools) {
            this(step, maxCut, maxLength, minLength, minDrop, expansions, sinks, allowed, meander, pools, null);
        }
    }
    /** How far from the spot a course built on request may start, and how many starts are tried. */
    private static final int SKETCH_REACH = 32;
    private static final int SKETCH_TRIES = 6;
    /** How far a course built on request must run and drop before it may end in a pool of its own. */
    private static final int SKETCH_MIN_LENGTH = 32;
    private static final int SKETCH_MIN_DROP = 6;
    private static final int SKETCH_EXPANSIONS = 4000;
    /** Scale of the bends a river's coarse way follows, so long rivers swing across the land. */
    private static final int RIVER_MEANDER_SCALE = 224;

    private final WatercourseTerrain.World world;
    private final Lru<Optional<Raw>> raws = new Lru<>(CACHE_SIZE);
    private final Lru<Boolean> accepted = new Lru<>(CACHE_SIZE);
    private final Lru<Optional<Watercourse>> plans = new Lru<>(CACHE_SIZE);
    private final Lru<Optional<Watercourse>> alone = new Lru<>(CACHE_SIZE);
    private final Lru<Optional<Raw>> riverRaws = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Boolean> riverAccepted = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<Watercourse>> riverPlans = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<Watercourse>> riversAlone = new Lru<>(RIVER_CACHE_SIZE);
    /** Each region's final river, indexed for the brooks that meet it. */
    private final Lru<Optional<Raw>> riverFinals = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<WatercourseShape>> riverShapes = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<LongRivers.River>> longRivers = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<UndergroundRiver>> longCaves = new Lru<>(RIVER_CACHE_SIZE);
    /** The ways the long river of a square may take, which are known long before the river is. */
    private final Lru<List<LongRivers.Way>> longWays = new Lru<>(RIVER_CACHE_SIZE);

    private List<LongRivers.Way> longWays(int squareX, int squareZ) {
        return longWays.get(WatercourseTerrain.key(squareX, squareZ), () -> !wanted(Setting.LONG_RIVERS, Setting.LONG_RIVERS_COMMON, squareX, squareZ)
                ? List.of() : LongRivers.ways(new WatercourseTerrain(world), squareX, squareZ,
                WatercoursePlanner::source));
    }

    /** The regions whose rivers may come into a block area, without the long rivers that all of their ways keep away. */
    private List<Cell> regionsNear(int minX, int minZ, int maxX, int maxZ) {
        List<Cell> found = regionsTouching(minX, minZ, maxX, maxZ);
        found.removeIf(cell -> LongRivers.is(cell) && !comes(cell, minX, minZ, maxX, maxZ));
        return found;
    }

    /** Whether the long river of a cell may come into a block area. */
    private boolean comes(Cell cell, int minX, int minZ, int maxX, int maxZ) {
        return !world.shared() && longWays(LongRivers.squareX(cell), LongRivers.squareZ(cell)).stream()
                .anyMatch(way -> way.comes(minX, minZ, maxX, maxZ));
    }

    /** The long river of a square of the land, or null. */
    LongRivers.River longRiver(int squareX, int squareZ) {
        if (world.shared()) return null;
        return longRivers.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            var found = computeLongRiver(squareX, squareZ);
            Stats.LONG.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** Finds a long river's way, wide and then close, and the cave it runs on through; the first way that has both is kept. */
    private Optional<LongRivers.River> computeLongRiver(int squareX, int squareZ) {
        var terrain = new WatercourseTerrain(world);
        Cell cell = LongRivers.cell(squareX, squareZ);
        for (LongRivers.Way way : longWays(squareX, squareZ)) {
            List<Node> nodes = LongRivers.fine(terrain, way);
            if (nodes == null) continue;
            var random = new SplittableRandom(mix(world.seed() ^ RIVER_SALT, way.source().x(), way.source().z()));
            int level = nodes.getLast().level();
            int floor = level - LongRivers.deep(random);
            Raw raw = fed(terrain, new Raw(cell, way.source(), nodes, OutletType.UNDERGROUND, floor), LongRivers.LEAST_LENGTH,
                    LongRivers.LEAST_DROP);
            if (raw == null) continue;
            raw = bent(raw, terrain, key -> LongRivers.inside(squareX, squareZ, (int) (key >> 32), (int) key));
            if (LongRivers.length(raw.nodes) > LongRivers.LONGEST) continue;
            Node last = raw.nodes.getLast();
            // One that comes down too evenly to have falls would be no course at all, but its cave would still be there.
            if (finish(raw, raw.nodes, new Outlet(raw.outlet, last.x(), raw.outletY, last.z(), null), RIVER_MIN_LENGTH,
                    RIVER_MIN_DROP).isEmpty()) continue;
            Node before = raw.nodes.get(raw.nodes.size() - 7);
            double run = Math.max(1, Math.hypot(last.x() - before.x(), last.z() - before.z()));
            double dx = (last.x() - before.x()) / run;
            double dz = (last.z() - before.z()) / run;
            var swallow = LongRivers.Swallow.of(random.nextLong(), last.x() + 0.5, last.z() + 0.5, dx, dz, last.level(), floor, random);
            var cave = caves.chain(new UndergroundRiver.Inflow(swallow.sink(java.util.Set.of()), last.level()), squareX, squareZ,
                    Math.atan2(dz, dx));
            if (cave.isPresent()) return Optional.of(new LongRivers.River(raw, swallow, cave.get(), LongRivers.cells(cave.get())));
        }
        return Optional.empty();
    }

    /** The cave of a long river where that takes up a cell of the underground rivers, or null. */
    UndergroundRiver longCave(int cellX, int cellZ) {
        int cells = LongRivers.SQUARE / UndergroundPlanner.CELL;
        int squareX = Math.floorDiv(cellX, cells);
        int squareZ = Math.floorDiv(cellZ, cells);
        LongRivers.River river = longRiver(squareX, squareZ);
        if (river == null || !river.holds(cellX, cellZ)) return null;
        // Only the finished river tells where its water comes over the rim of the hole.
        return longCaves.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            UndergroundRiver cave = caves.furnished(river.cave());
            return Optional.of(shape(LongRivers.cell(squareX, squareZ)).map(shape -> cave.under(new UndergroundRiver.Inflow(
                    river.swallow().sink(river.swallow().edge(shape)), river.swallow().level()))).orElse(cave));
        }).get();
    }

    /** Whether the cave of a long river takes up the land deep below a place, so that no other water may drain there. */
    private boolean caved(int x, int z) {
        LongRivers.River river = longRiver(Math.floorDiv(x, LongRivers.SQUARE), Math.floorDiv(z, LongRivers.SQUARE));
        return river != null && river.holds(Math.floorDiv(x, UndergroundPlanner.CELL), Math.floorDiv(z, UndergroundPlanner.CELL));
    }

    /** The long rivers that come within some lattice steps of a course. */
    private List<Raw> longRivers(Raw raw, int reach) {
        List<Cell> cells = new ArrayList<>();
        int around = (reach + 1) * STEP;
        LongRivers.touching(raw.minX - around, raw.minZ - around, raw.maxX + around, raw.maxZ + around, cells);
        cells.removeIf(cell -> !comes(cell, raw.minX - around, raw.minZ - around, raw.maxX + around, raw.maxZ + around));
        List<Raw> found = new ArrayList<>();
        for (Cell cell : cells) riverRaw(cell).filter(river -> river.near(raw, reach)).ifPresent(found::add);
        return found;
    }


    /** Running totals of the time spent planning and carving, for the debug command. */
    static final class Stats {
        static final Stats ROUTES = new Stats();
        static final Stats CHUNKS = new Stats();
        static final Stats CARVED = new Stats();
        static final Stats LOOKUPS = new Stats();
        /** Blocks put back after later features cut into a course; the time field counts blocks, not nanoseconds. */
        static final Stats REPAIRS = new Stats();
        static final Stats CHECKED = new Stats();
        /** Columns checked for a cave below a course, and caves found; the time field counts caves. */
        static final Stats CAVES = new Stats();
        /** Tributaries planned; the time field is unused. */
        static final Stats JOINS = new Stats();
        /** Rivers routed, and the time it took. */
        static final Stats RIVERS = new Stats();
        /** Squares searched for a long river, and the time it took. */
        static final Stats LONG = new Stats();
        /** Bodies of water worked out for courses to start from, and the time it took. */
        static final Stats SOURCES = new Stats();
        /** Brooks planned to join a river; the time field is unused. */
        static final Stats RIVER_JOINS = new Stats();
        /** Squares searched for a great horseshoe fall, and the time it took. */
        static final Stats GREAT = new Stats();
        /** Squares whose promising places were read closely, and the time it took. */
        static final Stats GREAT_CLOSE = new Stats();
        /** The same two for cliff rivers. */
        static final Stats CLIFFS = new Stats();
        static final Stats CLIFFS_CLOSE = new Stats();
        /** The same two for twin falls. */
        static final Stats TWINS = new Stats();
        static final Stats TWINS_CLOSE = new Stats();
        /** Courses that looked for another nearby to flow into, and the time it took. */
        static final Stats LINKS = new Stats();
        /** The same two for ring falls. */
        static final Stats RINGS = new Stats();
        static final Stats RINGS_CLOSE = new Stats();
        /** Planning arcs of rock, and the part of it that finds the courses around them. */
        static final Stats ARCS = new Stats();
        static final Stats ARC_NEIGHBOURS = new Stats();
        /** The same two for tiered falls. */
        static final Stats TIERED = new Stats();
        static final Stats TIERED_CLOSE = new Stats();
        /** The same two for spirals. */
        static final Stats SPIRALS = new Stats();
        static final Stats SPIRALS_CLOSE = new Stats();
        /** The same two for colossal falls. */
        static final Stats COLOSSAL = new Stats();
        static final Stats COLOSSAL_CLOSE = new Stats();
        /** Brooks that gave way to one. */
        static final Stats COLOSSAL_GIVEN = new Stats();
        /** The same two for full circle falls. */
        static final Stats CIRCLES = new Stats();
        static final Stats CIRCLES_CLOSE = new Stats();
        /** The same two for keyhole falls. */
        static final Stats KEYHOLES = new Stats();
        /** Great lakes planned, brooks that gave way to one, that flow into one and that run out of one. */
        static final Stats SEAS = new Stats();
        static final Stats SEAS_GIVEN = new Stats();
        static final Stats SEA_RIVERS = new Stats();
        static final Stats SEAS_JOINED = new Stats();
        static final Stats SEAS_LEFT = new Stats();
        static final Stats KEYHOLES_CLOSE = new Stats();
        /** Courses whose still water was planned, and the time it took with what it waited for. */
        static final Stats PONDS = new Stats();
        /** Brooks searched for a cliff they could come out of again, and of those the ones worked out closely. */
        static final Stats LOST = new Stats();
        static final Stats LOST_CLOSE = new Stats();
        /** Rivers and brooks searched for a place where they could part around an island. */
        static final Stats FORKS = new Stats();
        private final java.util.concurrent.atomic.LongAdder count = new java.util.concurrent.atomic.LongAdder();
        private final java.util.concurrent.atomic.LongAdder nanos = new java.util.concurrent.atomic.LongAdder();

        void add(long elapsed) {
            count.increment();
            nanos.add(elapsed);
        }

        long count() {
            return count.sum();
        }

        double millis() {
            return nanos.sum() / 1.0e6;
        }

        static void reset() {
            for (Stats stats : new Stats[]{ROUTES, CHUNKS, CARVED, LOOKUPS, REPAIRS, CHECKED, CAVES, JOINS, RIVERS, LONG,
                    RIVER_JOINS, SOURCES, GREAT, GREAT_CLOSE, CLIFFS, CLIFFS_CLOSE, TWINS, TWINS_CLOSE, LINKS, ForeignWater.CHUNKS, ForeignWater.SQUARES, SlideFalls.SEARCHES, SlideFalls.SHEETS, RINGS, RINGS_CLOSE, ARCS, ARC_NEIGHBOURS, TIERED, TIERED_CLOSE, SPIRALS, SPIRALS_CLOSE, COLOSSAL,
                    COLOSSAL_CLOSE, COLOSSAL_GIVEN, CIRCLES, CIRCLES_CLOSE, KEYHOLES, KEYHOLES_CLOSE, SEAS, SEA_RIVERS, SEAS_GIVEN, SEAS_JOINED, SEAS_LEFT, PONDS, LOST, LOST_CLOSE, FORKS}) {
                stats.count.reset();
                stats.nanos.reset();
            }
        }
    }
    private final Lru<Optional<WatercourseShape>> shapes = new Lru<>(CACHE_SIZE);

    /** Draws the rivers under circle falls and spirals, on land whose surface it takes for dry. */
    private final UndergroundPlanner caves;

    /** Leads to the level's underground rivers, for keyhole falls only: those rivers are planned from the older courses. */
    private final java.lang.ref.WeakReference<ServerLevel> place;

    /**
     * Threads that search the land around a place before it is asked for. A course depends on much of the land around it,
     * which one thread would otherwise search square after square while the chunks of new land wait. They only ever fill
     * the caches, in the same order of dependence as everyone else, and nobody waits for a task as a whole. One that waits
     * for what another is working out has its place taken by a new one, so that some always get on with the rest.
     */
    private static final String HELPER = "Where Water Falls planner";
    private static final int HELPERS = Math.max(1, Runtime.getRuntime().availableProcessors() / 2 - 1);
    private static final ForkJoinPool AHEAD = new ForkJoinPool(HELPERS, pool -> {
        ForkJoinWorkerThread thread = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
        thread.setName(HELPER);
        thread.setContextClassLoader(WatercoursePlanner.class.getClassLoader());
        thread.setPriority(Thread.MIN_PRIORITY + 1);
        return thread;
    }, null, true, HELPERS, 6 * HELPERS, HELPERS, pool -> true, 30, TimeUnit.SECONDS);

    /** Has something worked out beside the game. */
    static void aside(Runnable work) {
        AHEAD.execute(work);
    }

    /** How many squares around a place are searched ahead. */
    private static final int FORESEEN = 2;
    /** The squares whose surroundings were searched ahead, or null for a planner that only works when asked. */
    private Lru<Boolean> foreseen;

    /** Has the land around a block area searched before it is needed. */
    void foresee(int minX, int minZ, int maxX, int maxZ) {
        if (foreseen == null || ForkJoinTask.getPool() == AHEAD) return;
        int middleX = Math.floorDiv(minX + maxX >> 1, FallSpots.SQUARE);
        int middleZ = Math.floorDiv(minZ + maxZ >> 1, FallSpots.SQUARE);
        foreseen.get(WatercourseTerrain.key(middleX, middleZ), () -> {
            List<int[]> squares = new ArrayList<>();
            for (int dx = -FORESEEN; dx <= FORESEEN; dx++) {
                for (int dz = -FORESEEN; dz <= FORESEEN; dz++) squares.add(new int[]{middleX + dx, middleZ + dz});
            }
            squares.sort(Comparator.comparingInt(square -> Math.max(Math.abs(square[0] - middleX), Math.abs(square[1] - middleZ))));
            // What others depend on comes first.
            squares.stream().map(square -> LongRivers.cell(Math.floorDiv(square[0] * FallSpots.SQUARE, LongRivers.SQUARE),
                    Math.floorDiv(square[1] * FallSpots.SQUARE, LongRivers.SQUARE))).distinct()
                    .forEach(cell -> AHEAD.execute(() -> Optional.of(cell).filter(one -> comes(one, minX - FallSpots.SQUARE,
                            minZ - FallSpots.SQUARE, maxX + FallSpots.SQUARE, maxZ + FallSpots.SQUARE)).flatMap(this::riverRaw).filter(raw -> raw.minX < maxX + FallSpots.SQUARE
                            && raw.maxX > minX - FallSpots.SQUARE && raw.minZ < maxZ + FallSpots.SQUARE
                            && raw.maxZ > minZ - FallSpots.SQUARE).ifPresent(raw -> shape(cell))));
            for (int[] square : squares) {
                int x = square[0] * FallSpots.SQUARE;
                int z = square[1] * FallSpots.SQUARE;
                AHEAD.execute(() -> riverRaw(regionAt(x, z)));
                AHEAD.execute(() -> greatFallOf(square[0], square[1]));
            }
            for (int[] square : squares) {
                int x = square[0] * FallSpots.SQUARE;
                int z = square[1] * FallSpots.SQUARE;
                AHEAD.execute(() -> cliffOf(Math.floorDiv(x, CliffRivers.SQUARE), Math.floorDiv(z, CliffRivers.SQUARE)));
                AHEAD.execute(() -> colossalOf(Math.floorDiv(x, ColossalFalls.SQUARE), Math.floorDiv(z, ColossalFalls.SQUARE)));
                AHEAD.execute(() -> spot(square[0], square[1]));
            }
            int cells = FallSpots.SQUARE / CELL;
            List<Cell> around = new ArrayList<>();
            for (int[] square : squares) {
                for (int c = 0; c < cells * cells; c++) around.add(new Cell(square[0] * cells + c / cells, square[1] * cells + c % cells));
            }
            around.sort(Comparator.comparingDouble(cell -> Math.hypot((cell.x() + 0.5) * CELL - (minX + maxX >> 1), (cell.z() + 0.5) * CELL - (minZ + maxZ >> 1))));
            for (Cell cell : around) {
                int squareX = Math.floorDiv(cell.x(), cells);
                int squareZ = Math.floorDiv(cell.z(), cells);
                AHEAD.execute(() -> raw(cell));
                if (Math.max(Math.abs(squareX - middleX), Math.abs(squareZ - middleZ)) < FORESEEN) AHEAD.execute(() -> shape(cell));
            }
            // The last layers only where chunks are being made.
            for (Cell cell : around) {
                if (Math.floorDiv(cell.x(), cells) == middleX && Math.floorDiv(cell.z(), cells) == middleZ) AHEAD.execute(() -> finish(cell));
            }
            return true;
        });
    }

    /** Has everything planned that chunks of a cell ask for. */
    private void finish(Cell cell) {
        ServerLevel level = place.get();
        if (level == null) return;
        int x = cell.x() * CELL;
        int z = cell.z() * CELL;
        shapesTouching(x, z, x + CELL - 1, z + CELL - 1);
        era.caves().at(x, z);
        era.walls().touching(x, z, x + CELL - 1, z + CELL - 1);
        era.lagoons().touching(x, z, x + CELL - 1, z + CELL - 1);
        era.volcanoes().touching(x, z, x + CELL - 1, z + CELL - 1);
        era.sulfur().touching(x, z, x + CELL - 1, z + CELL - 1);
        era.wetlands().touching(x, z, x + CELL - 1, z + CELL - 1);
        era.hollows().touching(x, z, x + CELL - 1, z + CELL - 1);
        era.dry().touching(x, z, x + CELL - 1, z + CELL - 1);
        era.mushrooms().touching(x, z, x + CELL - 1, z + CELL - 1);
    }

    /** The land this planner's water is for. */
    private final Era era;

    private WatercoursePlanner(ServerLevel level, Era era) {
        this.era = era;
        world = WatercourseTerrain.World.of(level, era);
        caves = UndergroundPlanner.dry(level, era);
        place = new java.lang.ref.WeakReference<>(level);
    }

    /** The shared planner of a level, with its cache. */
    static WatercoursePlanner of(ServerLevel level) {
        return Era.of(level).rivers();
    }

    /** Makes the shared planner of an era. */
    static WatercoursePlanner shared(ServerLevel level, Era era) {
        var planner = new WatercoursePlanner(level, era);
        if (!planner.shared()) planner.foreseen = new Lru<>(RIVER_CACHE_SIZE);
        return planner;
    }

    Settings settings() {
        return era.settings;
    }

    Era era() {
        return era;
    }

    /**
     * Whether Streams Reflowing runs its own water through this world, so the mod adds falls to that instead of
     * planning courses of its own.
     */
    boolean shared() {
        return world.shared();
    }

    /** A planner with an empty cache of its own, for checking that plans don't depend on what was planned first. */
    static WatercoursePlanner detached(ServerLevel level) {
        return new WatercoursePlanner(level, Era.of(level));
    }

    static Cell cellAt(int x, int z) {
        return new Cell(Math.floorDiv(x, CELL), Math.floorDiv(z, CELL));
    }

    static Cell regionAt(int x, int z) {
        return new Cell(Math.floorDiv(x, REGION), Math.floorDiv(z, REGION), true);
    }

    /** The final course of a cell, if it has one: a brook on the local grid, a river on the region grid. */
    Optional<Watercourse> plan(Cell cell) {
        if (world.shared()) return Optional.empty();
        WatercourseShape made = world.site() == null ? null : world.site().shape(cell);
        if (made != null) return Optional.of(made.course);
        return (cell.region() ? riverPlans : plans).get(cell.key(), () -> {
            CourseLinks.Link link = link(cell);
            return link != null ? led(link) : alone(cell);
        });
    }

    /** The course of a cell before any is led over into another further away. */
    private Optional<Watercourse> alone(Cell cell) {
        return cell.region() ? riversAlone.get(cell.key(), () -> computeRiverPlan(cell))
                : alone.get(cell.key(), () -> computePlan(cell));
    }

    /** The block-scale shape of a cell's course, if it has one that is long enough to carve. */
    Optional<WatercourseShape> shape(Cell cell) {
        // Streams Reflowing draws the rivers of this world.
        if (world.shared()) return Optional.empty();
        WatercourseShape there = world.site() == null ? null : world.site().shape(cell);
        if (there != null) return Optional.of(there);
        if (GreatSources.river(cell)) return seaRiver(cell);
        if (GreatSources.lies(cell)) return sea(cell);
        return (cell.region() ? riverShapes : shapes).get(cell.key(), () -> plan(cell).map(course -> {
            TwinFalls.Pair twins = twins(cell);
            if (twins != null) return twins.shape(cell);
            int end = course.nodes().getLast().level();
            WatercourseShape meets = null;
            if (course.outlet().type() == OutletType.TRIBUTARY) {
                // A tributary meets the course it joins at the level that course is carved at, which can lie below
                // the planned level where it gathers its drops into a fall. A joined course is never a tributary.
                Optional<WatercourseShape> joined = shape(course.outlet().joins());
                if (joined.isEmpty()) return null;
                meets = joined.get();
                // No water comes in from the side on a slide.
                int x = course.outlet().x();
                int z = course.outlet().z();
                if (meets.slide != null && meets.slide.covers(x, z, x, z)) return null;
                end = Math.min(end, joined.get().levelAt(course.outlet().x(), course.outlet().z()));
            }
            WatercourseShape.Sketch big = sketch(held(cell));
            if (big != null) return WatercourseShape.build(course, new WatercourseTerrain(world), end, null, big, null);
            if (LongRivers.is(cell)) {
                var swallow = longRiver(LongRivers.squareX(cell), LongRivers.squareZ(cell)).swallow();
                return WatercourseShape.build(course, new WatercourseTerrain(world), end, null,
                        new WatercourseShape.Sketch(null, null, null, null, swallow), taken(cell, course));
            }
            SpiralFalls.Spiral spiral = spiral(cell);
            if (spiral != null) {
                var sketch = new WatercourseShape.Sketch(null, null, null, null, spiral);
                SourceWater.Taken taken = spiral.site.shaft() ? taken(cell, course) : null;
                WatercourseShape fed = taken == null ? null : WatercourseShape.build(course, new WatercourseTerrain(world), end,
                        null, sketch, (x, z) -> taken.at(x, z) || spiral.reaches(x, z));
                return fed != null ? fed : WatercourseShape.build(course, new WatercourseTerrain(world), end, null, sketch, null);
            }
            SourceWater.Taken taken = taken(cell, course);
            WatercourseShape made = WatercourseShape.build(course, new WatercourseTerrain(world), end, meets, null, taken);
            if (made == null || made.slide == null || !entered(course, made.slide)) return made;
            // Another course is led in where the slide would be, so this one keeps its falls instead.
            WatercourseShape plain = WatercourseShape.build(course, new WatercourseTerrain(world), end, meets,
                    new WatercourseShape.Sketch(null, null), taken);
            return plain != null ? plain : made;
        }));
    }

    /** Whether another course led over into this one would come in from the side on a slide of it. */
    private boolean entered(Watercourse course, SlideFalls.Slide slide) {
        Cell cell = course.cell();
        // Those led into the bigger rivers look for their slides themselves.
        if (cell.region()) return false;
        List<Node> under = course.nodes().stream().filter(node -> slide.covers(node.x(), node.z(), node.x(), node.z())).toList();
        if (under.isEmpty()) return false;
        for (Raw other : around(cell)) {
            if (under.stream().noneMatch(node -> CourseLinks.mayReach(other, node))) continue;
            CourseLinks.Link link = link(other.cell);
            if (link != null && link.to().cell.equals(cell) && covers(slide, link)) return true;
        }
        return false;
    }

    private static boolean covers(SlideFalls.Slide slide, CourseLinks.Link link) {
        Node in = link.to().nodes.get(link.node());
        return slide.covers(in.x(), in.z(), in.x(), in.z());
    }

    /** Shapes whose water or banks may reach into a block area. */
    List<WatercourseShape> shapesTouching(int minX, int minZ, int maxX, int maxZ) {
        if (world.site() != null) return world.site().shapes(minX, minZ, maxX, maxZ);
        List<WatercourseShape> found = coursesTouching(minX, minZ, maxX, maxZ);
        found.addAll(keyholesTouching(minX, minZ, maxX, maxZ));
        // The ponds along a course that parts or gets lost are those of the course as it was.
        RiverPonds.add(this, found, minX, minZ, maxX, maxZ);
        return cherries.among(forks.among(lost.among(found, minX, minZ, maxX, maxZ), minX, minZ, maxX, maxZ));
    }

    /** The same without the keyhole falls, which come after everything else and give way to it. */
    List<WatercourseShape> coursesTouching(int minX, int minZ, int maxX, int maxZ) {
        if (world.site() != null) return world.site().shapes(minX, minZ, maxX, maxZ);
        foresee(minX, minZ, maxX, maxZ);
        int reach = MAX_LENGTH + 2 * STEP + WatercourseShape.BANK + 24;
        Cell low = cellAt(minX - reach, minZ - reach);
        Cell high = cellAt(maxX + reach, maxZ + reach);
        List<WatercourseShape> found = new ArrayList<>();
        for (int x = low.x(); x <= high.x(); x++) {
            for (int z = low.z(); z <= high.z(); z++) {
                Cell cell = new Cell(x, z);
                // Every course starts inside its own cell and runs at most MAX_LENGTH from there.
                if (!cellReaches(cell, minX, minZ, maxX, maxZ, reach)) continue;
                shape(cell).filter(shape -> shape.intersects(minX, minZ, maxX, maxZ)).ifPresent(found::add);
            }
        }
        int margin = WatercourseShape.BANK + 32;
        for (Cell region : regionsNear(minX - margin, minZ - margin, maxX + margin, maxZ + margin)) {
            shape(region).filter(shape -> shape.intersects(minX, minZ, maxX, maxZ)).ifPresent(found::add);
        }
        found.addAll(seas(minX, minZ, maxX, maxZ));
        for (Raw river : seaRivers(minX - margin, minZ - margin, maxX + margin, maxZ + margin)) {
            shape(river.cell).filter(shape -> shape.intersects(minX, minZ, maxX, maxZ)).ifPresent(found::add);
        }
        return found;
    }

    /** The brooks that sink and come out of a cliff again: a last layer, which only {@link #shapesTouching} asks. */
    final LostRivers lost = new LostRivers(this);

    /** Whether still water beside a course keeps clear of the rivers that part or get lost, which are planned without it. */
    boolean stands(WatercourseShape course, StillWater body) {
        // A brook that gets lost is made anew in two parts, neither of which has any.
        if (!course.course.cell().region() && lost.of(course.course.cell()).isPresent()) return false;
        int minX = body.x0 - 12, minZ = body.z0 - 12, maxX = body.x0 + body.width + 12, maxZ = body.z0 + body.length + 12;
        for (LostRivers.Lost one : lost.touching(minX, minZ, maxX, maxZ)) {
            if (one.upper.intersects(minX, minZ, maxX, maxZ)
                    || one.lower.intersects(minX, minZ, maxX, maxZ) || one.river.intersects(minX, minZ, maxX, maxZ)) return false;
        }
        for (RiverForks.Fork fork : forks.touching(minX, minZ, maxX, maxZ)) {
            if (fork.old.course.cell().equals(course.course.cell()) || fork.arm.intersects(minX, minZ, maxX, maxZ)) return false;
        }
        return true;
    }

    /** The rivers that part around an island: the very last layer, which only {@link #shapesTouching} asks. */
    final RiverForks forks = new RiverForks(this);
    final CherryFalls cherries = new CherryFalls(this);

    /** The cheapest way down from a river to where it is met again, with bends in it where it has room for them, or null. */
    List<Node> armWay(WatercourseTerrain terrain, Cell cell, List<Node> starts, CourseLinks.Meeting met, java.util.function.LongPredicate allowed) {
        Rules rules = new Rules(STEP, cell.region() ? RIVER_CUT : MAX_CUT, 600, 0, 0, RIVER_LINK_EXPANSIONS, false, allowed, MEANDER_SCALE, false,
                new CourseLinks.Goal(starts, met));
        Raw way = route(terrain, cell, new Source(SourceType.SPRING, starts.getFirst().x(), starts.getFirst().level(), starts.getFirst().z()), rules);
        if (way == null) return null;
        var bent = WatercourseBends.bend(way.nodes, terrain, mix(world.seed() ^ LINK_SALT, way.nodes.getFirst().x(), way.nodes.getFirst().z()), cell.region(), allowed);
        return bent == null ? way.nodes : bent.nodes();
    }

    /** What a big fall means for the course that comes from it, or null for a cell without one. */
    private static WatercourseShape.Sketch sketch(Object held) {
        if (held instanceof CliffRivers.Cut cliff) return new WatercourseShape.Sketch(null, null, null, cliff);
        if (held instanceof HorseshoeLakes.Lake great) return new WatercourseShape.Sketch(null, null, great);
        if (held instanceof TieredFalls.Falls tiered) return new WatercourseShape.Sketch(tiered.theme, null, null, null, tiered);
        if (held instanceof ColossalFalls.Fall colossal) return new WatercourseShape.Sketch(null, null, null, null, colossal);
        if (held instanceof CircleFalls.Circle circle) return new WatercourseShape.Sketch(null, null, null, null, circle);
        return null;
    }

    /** The course of a cell shaped once more, as part of a fork. */
    WatercourseShape remade(Cell cell, RiverForks.Arm fork) {
        Watercourse course = plan(cell).orElse(null);
        if (course == null) return null;
        int end = course.nodes().getLast().level();
        WatercourseShape meets = null;
        if (course.outlet().type() == OutletType.TRIBUTARY) {
            meets = shape(course.outlet().joins()).orElse(null);
            if (meets == null) return null;
            end = Math.min(end, meets.levelAt(course.outlet().x(), course.outlet().z()));
        }
        // As in shape(cell), for the kinds a river can have further up and still part.
        Object held = held(cell);
        WatercourseShape.Sketch sketch = held instanceof HorseshoeLakes.Lake great ? new WatercourseShape.Sketch(null, null, great, null, null, fork)
                : held instanceof TieredFalls.Falls tiered ? new WatercourseShape.Sketch(tiered.theme, null, null, null, tiered, fork) : null;
        if (sketch != null) return WatercourseShape.build(course, new WatercourseTerrain(world), end, null, sketch, null);
        return WatercourseShape.build(course, new WatercourseTerrain(world), end, meets,
                new WatercourseShape.Sketch(null, null, null, null, null, fork), taken(cell, course));
    }

    /** Where the brook of a cell would run before any other water is asked, or null. */
    Raw firstCourse(Cell cell) {
        return raw(cell).orElse(null);
    }

    /** The underground rivers of the level this planner works for, or null once it is gone. */
    UndergroundPlanner caverns() {
        ServerLevel level = place.get();
        return level == null ? null : era.caves();
    }

    private boolean maySink(Cell cell) {
        // Without underground rivers there is nothing for it to run on in.
        return settings().on(Setting.CAVES) && unit(mix(world.seed() ^ SINK_SALT, cell.x(), cell.z()))
                < SINK_CHANCE * settings().common(Setting.LOST_RIVERS, Setting.LOST_RIVERS_COMMON);
    }

    /** The courses that drain into a cave through a sinkhole within a block area. */
    List<WatercourseShape> sinking(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        foresee(minX, minZ, maxX, maxZ);
        int reach = MAX_LENGTH + 2 * STEP;
        Cell low = cellAt(minX - reach, minZ - reach);
        Cell high = cellAt(maxX + reach, maxZ + reach);
        List<WatercourseShape> found = new ArrayList<>();
        for (SpiralFalls.Spiral spiral : spirals(minX, minZ, maxX, maxZ)) {
            if (!spiral.site.shaft() || spiral.site.x() < minX || spiral.site.x() > maxX || spiral.site.z() < minZ
                    || spiral.site.z() > maxZ) continue;
            shape(spiral.cell).filter(shape -> shape.spiral != null).ifPresent(found::add);
        }
        for (int x = low.x(); x <= high.x(); x++) {
            for (int z = low.z(); z <= high.z(); z++) {
                Cell cell = new Cell(x, z);
                // Most cells are ruled out by their raw course, long before its neighbours have to be planned.
                if (!maySink(cell) || !cellReaches(cell, minX, minZ, maxX, maxZ, reach)) continue;
                Raw raw = raw(cell).orElse(null);
                if (raw == null || raw.outlet != OutletType.UNDERGROUND || spiral(cell) != null) continue;
                Node last = raw.nodes.getLast();
                if (last.x() < minX || last.x() > maxX || last.z() < minZ || last.z() > maxZ) continue;
                shape(cell).filter(shape -> shape.sink != null).ifPresent(found::add);
            }
        }
        return found;
    }

    /** Regions whose rivers may come into a block area: a river stays within its region and the spill around it. */
    static List<Cell> regionsTouching(int minX, int minZ, int maxX, int maxZ) {
        Cell low = regionAt(minX - RIVER_SPILL, minZ - RIVER_SPILL);
        Cell high = regionAt(maxX + RIVER_SPILL, maxZ + RIVER_SPILL);
        List<Cell> found = new ArrayList<>();
        for (int x = low.x(); x <= high.x(); x++) {
            for (int z = low.z(); z <= high.z(); z++) found.add(new Cell(x, z, true));
        }
        LongRivers.touching(minX, minZ, maxX, maxZ, found);
        return found;
    }

    private static boolean cellReaches(Cell cell, int minX, int minZ, int maxX, int maxZ, int reach) {
        int cellMinX = cell.x() * CELL;
        int cellMinZ = cell.z() * CELL;
        return cellMinX - reach <= maxX && minX <= cellMinX + CELL + reach
                && cellMinZ - reach <= maxZ && minZ <= cellMinZ + CELL + reach;
    }

    /** A fresh terrain reader for this planner's world, for one thread's use. */
    WatercourseTerrain terrain() {
        return new WatercourseTerrain(world);
    }

    /** Every course that comes within {@code radius} blocks of a position, nearest first. */
    List<Watercourse> near(int x, int z, int radius) {
        int reach = Math.ceilDiv(radius + MAX_LENGTH, CELL) + 1;
        Cell center = cellAt(x, z);
        List<Watercourse> found = new ArrayList<>();
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                plan(new Cell(center.x() + dx, center.z() + dz))
                        .filter(course -> distance(course, x, z) <= radius)
                        .ifPresent(found::add);
            }
        }
        for (Cell region : regionsNear(x - radius, z - radius, x + radius, z + radius)) {
            plan(region).filter(course -> distance(course, x, z) <= radius).ifPresent(found::add);
        }
        found.sort(Comparator.comparingDouble(course -> distance(course, x, z)));
        return found;
    }

    /** Distance from a position to the nearest node of a course. */
    static double distance(Watercourse course, int x, int z) {
        double nearest = Double.MAX_VALUE;
        for (Node node : course.nodes()) nearest = Math.min(nearest, Math.hypot(node.x() - x, node.z() - z));
        return nearest;
    }

    private Optional<Watercourse> computePlan(Cell cell) {
        Optional<Raw> own = raw(cell);
        if (own.isEmpty()) return Optional.empty();
        Raw raw = own.get();
        Object big = held(cell);
        if (big instanceof TwinFalls.Pair twins) return Optional.of(twins.course(cell));
        if (big != null && world.site() != null) return Optional.ofNullable(met(raw)).map(WatercoursePlanner::greatCourse);
        if (big != null) return Optional.of(greatCourse(raw));
        if (meetsColossal(raw)) {
            Stats.COLOSSAL_GIVEN.add(0);
            return Optional.empty();
        }
        if (givesWay(raw)) return Optional.empty();
        List<HorseshoeLakes.Lake> great = greatFallsNear(raw);
        List<CircleFalls.Circle> circles = circlesNear(raw);
        List<GreatSources.Lake> seas = seasNear(raw);
        GreatSources.Lake left = seas.isEmpty() ? null : leaves(raw, seas);
        if (left != null) {
            raw = out(raw, left);
            if (raw == null) {
                Stats.SEAS_GIVEN.add(0);
                return Optional.empty();
            }
            Stats.SEAS_LEFT.add(0);
        }
        List<Raw> rivers = riversNear(cell, raw);
        List<Raw> higher = higherNeighbours(cell, raw);
        List<RiverLake> lakes = riverLakesNear(raw);
        WatercourseTerrain terrain = null;
        for (int i = 0; i < raw.nodes.size(); i++) {
            Node node = raw.nodes.get(i);
            for (GreatSources.Lake sea : seas) if (sea != left && sea.from(node.x(), node.z()) <= (i == 0 ? GREAT_START : GREAT_REACH)) return join(raw, i, sea);
            // A brook that comes to a great fall flows into its lake, or isn't made.
            for (HorseshoeLakes.Lake lake : great) {
                if (lake.from(node.x(), node.z()) <= (i == 0 ? GREAT_START : GREAT_REACH)) return join(raw, i, lake.mouth(node.x(), node.z()), lake.above, lake.cell);
            }
            for (CircleFalls.Circle circle : circles) {
                if (circle.from(node.x(), node.z()) <= (i == 0 ? GREAT_START : GREAT_REACH)) return join(raw, i, circle.mouth(node.x(), node.z()), circle.above, circle.cell);
            }
            // The lake a river starts from takes in the brooks that come to it, or they aren't made.
            for (RiverLake lake : lakes) {
                double away = lake.water.inside(node.x(), node.z());
                if (away > (i == 0 ? LAKE_START : LAKE_REACH)) continue;
                if (terrain == null) terrain = new WatercourseTerrain(world);
                Optional<Watercourse> joined = join(raw, i, lake.river, 0, terrain, true, MIN_LENGTH, MIN_DROP, MAX_CUT);
                if (joined.isPresent()) Stats.RIVER_JOINS.add(0);
                if (joined.isPresent() || i == 0 || away <= LAKE_CLASH) return joined;
            }
            // Rivers rank above every brook: a brook that meets one joins it or isn't made.
            for (Raw river : rivers) {
                int j = river.touching(node.x(), node.z(), RIVER_CLASH);
                if (j >= 0) {
                    Optional<Watercourse> joined = join(raw, i, river, j, null, true, MIN_LENGTH, MIN_DROP, MAX_CUT);
                    if (joined.isPresent()) Stats.RIVER_JOINS.add(0);
                    return joined;
                }
                j = river.touching(node.x(), node.z(), RIVER_REACH);
                if (j < 0 || i == 0) continue;
                if (terrain == null) terrain = new WatercourseTerrain(world);
                Optional<Watercourse> joined = join(raw, i, river, j, terrain, true, MIN_LENGTH, MIN_DROP, MAX_CUT);
                if (joined.isPresent()) {
                    Stats.RIVER_JOINS.add(0);
                    return joined;
                }
            }
            for (Raw other : higher) {
                // Courses that meet can't both run on: this one joins the other or isn't made.
                int j = other.touching(node.x(), node.z(), CLASH);
                if (j >= 0) return join(raw, i, other, j, null, accepted(other.cell), MIN_LENGTH, MIN_DROP, MAX_CUT);
                // A course passing close by turns to join it where the ground lets the water across.
                j = other.touching(node.x(), node.z(), JOIN_REACH);
                if (j < 0 || i == 0) continue;
                if (terrain == null) terrain = new WatercourseTerrain(world);
                Optional<Watercourse> joined = join(raw, i, other, j, terrain, accepted(other.cell), MIN_LENGTH,
                        MIN_DROP, MAX_CUT);
                if (joined.isPresent()) return joined;
            }
        }
        Node last = raw.nodes.getLast();
        return finish(raw, raw.nodes, new Outlet(raw.outlet, last.x(), raw.outletY, last.z(), null), MIN_LENGTH,
                MIN_DROP);
    }

    /** A river's final course: its raw course, cut short where it meets a river of a region above it. */
    private Optional<Watercourse> computeRiverPlan(Cell region) {
        Optional<Raw> own = riverRaw(region);
        if (own.isEmpty()) return Optional.empty();
        Raw raw = own.get();
        List<Raw> higher = higherRivers(region, raw);
        WatercourseTerrain terrain = null;
        for (int i = 0; i < raw.nodes.size(); i++) {
            Node node = raw.nodes.get(i);
            for (Raw other : higher) {
                int j = other.touching(node.x(), node.z(), RIVER_CLASH);
                if (j >= 0) {
                    return join(raw, i, other, j, null, riverAccepted(other.cell), RIVER_MIN_LENGTH, RIVER_MIN_DROP,
                            RIVER_CUT);
                }
                j = other.touching(node.x(), node.z(), RIVER_REACH);
                if (j < 0 || i == 0) continue;
                if (terrain == null) terrain = new WatercourseTerrain(world);
                Optional<Watercourse> joined = join(raw, i, other, j, terrain, riverAccepted(other.cell),
                        RIVER_MIN_LENGTH, RIVER_MIN_DROP, RIVER_CUT);
                if (joined.isPresent()) return joined;
            }
        }
        Node last = raw.nodes.getLast();
        return finish(raw, raw.nodes, new Outlet(raw.outlet, last.x(), raw.outletY, last.z(), null), RIVER_MIN_LENGTH,
                RIVER_MIN_DROP);
    }

    private static final long LINK_SALT = 0x4C696E6B65645761L;
    /** How deep a brook on its way over may cut through a rise, a little deeper than others: most lie behind a low one. */
    private static final int LINK_CUT = 11;
    private static final int LINK_EXPANSIONS = 1500;
    private static final int RIVER_LINK_EXPANSIONS = 9000;
    /** The ways over that courses find to others ranking above them, those that are kept, and the same downwards. */
    private final Lru<Optional<CourseLinks.Link>> upward = new Lru<>(CACHE_SIZE);
    private final Lru<Optional<CourseLinks.Link>> up = new Lru<>(CACHE_SIZE);
    private final Lru<Optional<CourseLinks.Link>> downward = new Lru<>(CACHE_SIZE);
    private final Lru<Optional<CourseLinks.Link>> down = new Lru<>(CACHE_SIZE);

    /**
     * How a cell's course is led over into one further away, or null where it runs on by itself. Courses first look
     * among those that rank above them. One that finds none looks among those below that found none either. So every
     * search asks only for what was settled before it, and no two courses flow into each other.
     */
    private CourseLinks.Link link(Cell cell) {
        // Without the brooks between them there is nothing to lead together.
        if (era.land != null) return null;
        CourseLinks.Link link = up(cell);
        return link != null ? link : down(cell);
    }

    private CourseLinks.Link up(Cell cell) {
        return up.get(cell.key(), () -> Optional.ofNullable(upward(cell)).filter(link -> {
            // Two ways over may have been found across the same land; the course that ranks higher keeps its own.
            for (Raw other : around(cell)) {
                if (rank(other.cell, cell) > 0 && link.mayMeet(other) && link.meets(upward(other.cell))) return false;
            }
            return true;
        })).orElse(null);
    }

    private CourseLinks.Link down(Cell cell) {
        return down.get(cell.key(), () -> Optional.ofNullable(downward(cell)).filter(link -> {
            for (Raw other : around(cell)) {
                if (link.mayMeet(other) && (link.meets(up(other.cell))
                        || rank(other.cell, cell) < 0 && link.meets(downward(other.cell)))) return false;
            }
            return true;
        })).orElse(null);
    }

    private CourseLinks.Link upward(Cell cell) {
        return upward.get(cell.key(), () -> find(cell, true)).orElse(null);
    }

    private CourseLinks.Link downward(Cell cell) {
        return downward.get(cell.key(), () -> up(cell) != null ? Optional.empty() : find(cell, false)).orElse(null);
    }

    private Optional<Watercourse> led(CourseLinks.Link link) {
        boolean river = link.raw().cell.region();
        return join(link.raw(), link.raw().nodes.size() - 1, link.to(), link.node(), null, true,
                river ? RIVER_MIN_LENGTH : MIN_LENGTH, river ? RIVER_MIN_DROP : MIN_DROP, 0);
    }

    private int rank(Cell a, Cell b) {
        return a.region() ? compareRegions(a, b) : compare(a, b);
    }

    /** The raw courses of the cells around one, on its own grid. */
    private List<Raw> around(Cell cell) {
        int rings = cell.region() ? 1 : REACH;
        List<Raw> found = new ArrayList<>();
        for (int dx = -rings; dx <= rings; dx++) {
            for (int dz = -rings; dz <= rings; dz++) {
                if (dx == 0 && dz == 0) continue;
                Cell other = new Cell(cell.x() + dx, cell.z() + dz, cell.region());
                (cell.region() ? riverRaw(other) : raw(other)).ifPresent(found::add);
            }
        }
        if (cell.region()) riverRaw(cell).ifPresent(raw -> found.addAll(longRivers(raw, CourseLinks.around(raw) / STEP)));
        return found;
    }

    /** The way over from a cell's course to one that ranks above it or below, before others across the same land are. */
    private Optional<CourseLinks.Link> find(Cell cell, boolean above) {
        if (LongRivers.is(cell) || !wanted(Setting.JOINED, Setting.JOINED_COMMON, cell.x(), cell.z())) return Optional.empty();
        Raw raw = (cell.region() ? riverRaw(cell) : raw(cell)).orElse(null);
        if (raw == null || !(cell.region() ? riverAccepted(cell) : ordinary(cell) && accepted(cell))) return Optional.empty();
        List<Raw> others = around(cell);
        List<Raw> targets = new ArrayList<>();
        for (Raw other : others) if (rank(other.cell, cell) > 0 == above) targets.add(other);
        int reach = CourseLinks.around(raw);
        if (!cell.region()) {
            for (Cell region : regionsNear(raw.minX - reach, raw.minZ - reach, raw.maxX + reach, raw.maxZ + reach)) {
                riverFinal(region).filter(river -> river.near(raw, reach / STEP)).ifPresent(targets::add);
            }
        }
        // What was led over into this course before flows in above the place where it may turn off itself.
        int joined = 0;
        if (!above) {
            for (Raw other : others) {
                if (rank(other.cell, cell) > 0 || !other.near(raw, reach / STEP)) continue;
                CourseLinks.Link link = up(other.cell);
                if (link != null && link.to().cell.equals(cell)) joined = Math.max(joined, link.node() + 4);
            }
        }
        long start = System.nanoTime();
        var found = Optional.ofNullable(CourseLinks.find(raw, joined, others, targets,
                country(cell, raw, reach, above, new WatercourseTerrain(world))));
        Stats.LINKS.add(System.nanoTime() - start);
        return found;
    }

    /**
     * Whether the water of a course led over into one above it still only comes to courses that rank below a cell, or to
     * a river. Those look for others below themselves in turn, so it never comes back to the cell.
     */
    private boolean endsBelow(CourseLinks.Link link, Cell cell) {
        while (link != null) {
            Cell to = link.to().cell;
            if (to.region() && !cell.region()) return true;
            if (rank(to, cell) >= 0) return false;
            link = up(to);
        }
        return true;
    }

    /** Whether a cell's course is a brook of its own and no part of a big fall. */
    private boolean ordinary(Cell cell) {
        return held(cell) == null;
    }

    private CourseLinks.Country country(Cell cell, Raw raw, int reach, boolean above, WatercourseTerrain terrain) {
        boolean river = cell.region();
        // Everything else gives way to rivers, and brooks to what is listed here.
        int minX = raw.minX - reach, minZ = raw.minZ - reach, maxX = raw.maxX + reach, maxZ = raw.maxZ + reach;
        List<HorseshoeLakes.Lake> great = new ArrayList<>();
        if (!river) {
            great.addAll(greatFalls(minX, minZ, maxX, maxZ));
            great.addAll(rings(minX, minZ, maxX, maxZ));
        }
        List<CliffRivers.Cut> cliffs = river ? List.of() : cliffs(minX, minZ, maxX, maxZ);
        List<TwinFalls.Pair> twins = river ? List.of() : twins(minX, minZ, maxX, maxZ);
        List<TieredFalls.Falls> tiered = river ? List.of() : tieredFalls(minX, minZ, maxX, maxZ);
        List<SpiralFalls.Spiral> spirals = river ? List.of() : spirals(minX, minZ, maxX, maxZ);
        List<ColossalFalls.Fall> colossals = river ? List.of() : colossals(minX, minZ, maxX, maxZ);
        List<CircleFalls.Circle> circles = river ? List.of() : circles(minX, minZ, maxX, maxZ);
        List<GreatSources.Lake> seas = river ? List.of() : lakes(minX, minZ, maxX, maxZ);
        List<Raw> out = river ? List.of() : seaRivers(minX, minZ, maxX, maxZ);
        return new CourseLinks.Country() {
            @Override
            public boolean clear(int x, int z) {
                if (river) {
                    return x >= cell.x() * REGION - RIVER_SPILL && x <= (cell.x() + 1) * REGION + RIVER_SPILL
                            && z >= cell.z() * REGION - RIVER_SPILL && z <= (cell.z() + 1) * REGION + RIVER_SPILL;
                }
                for (HorseshoeLakes.Lake lake : great) if (lake.from(x, z) <= GREAT_START) return false;
                for (CliffRivers.Cut cut : cliffs) if (cut.from(x, z) < CLIFF_CLEAR) return false;
                for (TwinFalls.Pair pair : twins) if (pair.meets(x, z)) return false;
                for (TieredFalls.Falls falls : tiered) if (falls.from(x, z) < TIERED_CLEAR) return false;
                for (SpiralFalls.Spiral spiral : spirals) if (spiral.from(x, z) < SPIRAL_CLEAR) return false;
                for (ColossalFalls.Fall fall : colossals) if (fall.from(x, z) < COLOSSAL_CLEAR) return false;
                for (CircleFalls.Circle circle : circles) if (circle.from(x, z) <= GREAT_START) return false;
                for (GreatSources.Lake sea : seas) if (sea.from(x, z) <= GREAT_START) return false;
                for (Raw one : out) if (one.comes(x, z, GREAT_START)) return false;
                return true;
            }

            @Override
            public boolean lasts(CourseLinks.Link link) {
                if (led(link).isEmpty()) return false;
                if (river || !link.to().cell.region()) return true;
                WatercourseShape into = shape(link.to().cell).orElse(null);
                return into != null && (into.slide == null || !covers(into.slide, link));
            }

            @Override
            public Node inflow(Raw course) {
                return alone(course.cell).filter(runs -> cell.equals(runs.outlet().joins())).map(runs -> runs.nodes().getLast()).orElse(null);
            }

            @Override
            public Raw runs(Raw course) {
                Cell other = course.cell;
                if (other.region() && !river) return riverFinal(other).orElse(null);
                if (!river && !ordinary(other)) return null;
                CourseLinks.Link link = up(other);
                if (!above && link != null && !endsBelow(link, cell)) return null;
                Optional<Watercourse> plan = link != null ? led(link) : above ? alone(other) : plan(other);
                return plan.map(runs -> new Raw(other, runs.source(), runs.nodes(), runs.outlet().type(), runs.outlet().y()))
                        .orElse(null);
            }

            @Override
            public List<Node> way(java.util.function.LongPredicate allowed, CourseLinks.Goal goal) {
                Rules rules = new Rules(STEP, river ? RIVER_CUT : LINK_CUT, river ? 600 : 360, 0, 0,
                        river ? RIVER_LINK_EXPANSIONS : LINK_EXPANSIONS, false, allowed, MEANDER_SCALE, false, goal);
                Raw way = route(terrain, cell, raw.source, rules);
                return way == null ? null : way.nodes;
            }

            @Override
            public List<Node> wider(java.util.function.LongPredicate allowed, CourseLinks.Goal goal, int limit) {
                Rules rules = new Rules(STEP, limit == 1 ? 14 : limit == 2 ? 24 : limit == 5 ? 60 : river ? RIVER_CUT : MAX_CUT,
                        (river ? 600 : 360) * (limit >= 4 ? 2 : 1), 0, 0, 40000, limit == 3 || limit == 5, allowed, MEANDER_SCALE, false, goal);
                Raw way = route(terrain, cell, raw.source, rules);
                return way == null ? null : way.nodes;
            }

            @Override
            public String closed(List<Raw> within) {
                var found = new java.util.TreeSet<String>();
                for (Raw target : within) {
                    Raw runs = runs(target);
                    Object big = held(target.cell);
                    found.add(runs != null ? "only near its end or source" : big != null ? big.getClass().getSimpleName() : up(target.cell) != null ? "led over itself"
                            : "gave way");
                }
                return found.toString();
            }

            @Override
            public boolean explains() {
                return refusals != null;
            }

            @Override
            public void refuse(String why) {
                if (refusals != null) refusals.merge(cell, why, (a, b) -> a.startsWith("in between") || a.startsWith("every") ? a : b);
            }

            @Override
            public List<Node> bent(List<Node> way, java.util.function.LongPredicate allowed) {
                var bent = WatercourseBends.bend(way, terrain, mix(world.seed() ^ LINK_SALT, way.getFirst().x(), way.getFirst().z()),
                        river, allowed);
                return bent == null ? null : bent.nodes();
            }
        };
    }

    /** The courses led over into others whose way over begins within some blocks of a place, nearest first. */
    List<CourseLinks.Link> linksNear(int x, int z, int radius) {
        return linksNear(x, z, radius, false);
    }

    /** The same, or only those of the bigger rivers. */
    List<CourseLinks.Link> linksNear(int x, int z, int radius, boolean rivers) {
        List<Cell> cells = new ArrayList<>(regionsTouching(x - radius, z - radius, x + radius, z + radius));
        Cell low = cellAt(x - radius - MAX_LENGTH, z - radius - MAX_LENGTH);
        Cell high = cellAt(x + radius + MAX_LENGTH, z + radius + MAX_LENGTH);
        for (int cx = low.x(); cx <= high.x() && !rivers; cx++) for (int cz = low.z(); cz <= high.z(); cz++) cells.add(new Cell(cx, cz));
        Comparator<CourseLinks.Link> nearest = Comparator.comparingDouble(link -> away(link, x, z));
        return cells.parallelStream().flatMap(cell -> java.util.stream.Stream.ofNullable(link(cell)))
                .filter(link -> away(link, x, z) <= radius).sorted(nearest).toList();
    }

    /** Why courses are not led over into others, noted by a planner made to explain that; otherwise null. */
    private java.util.concurrent.ConcurrentHashMap<Cell, String> refusals;

    /** For the debug command: what stops the courses that end around a place from being led over, and how many it stops. */
    static List<String> refusals(ServerLevel level, int x, int z, int radius) {
        return refusals(detached(level), x, z, radius);
    }

    static List<String> refusals(WatercoursePlanner planner, int x, int z, int radius) {
        return refusals(planner, x, z, radius, false);
    }

    static List<String> refusals(WatercoursePlanner planner, int x, int z, int radius, boolean rivers) {
        planner.refusals = new java.util.concurrent.ConcurrentHashMap<>();
        planner.linksNear(x, z, radius, rivers);
        List<String> found = new ArrayList<>();
        for (boolean region : rivers ? new boolean[]{true} : new boolean[]{true, false}) {
            Map<String, Integer> counts = new java.util.TreeMap<>();
            for (Watercourse course : rivers ? regionsTouching(x - radius, z - radius, x + radius, z + radius).stream()
                    .flatMap(cell -> planner.plan(cell).stream()).toList() : planner.near(x, z, radius)) {
                Outlet end = course.outlet();
                if (course.cell().region() != region || Math.hypot(end.x() - x, end.z() - z) > radius) continue;
                String why = planner.link(course.cell()) != null ? "LED OVER" : planner.held(course.cell()) != null ? "a big fall"
                        : end.type() == OutletType.TRIBUTARY ? "joins another already"
                        : planner.refusals.getOrDefault(course.cell(), !(region ? planner.riverAccepted(course.cell()) : planner.accepted(course.cell()))
                        ? "passes close by another" : "gave way to another way over");
                counts.merge(why, 1, Integer::sum);
            }
            counts.forEach((why, count) -> found.add((region ? "Rivers: " : "Brooks: ") + count + " " + why));
        }
        return found;
    }

    private static double away(CourseLinks.Link link, int x, int z) {
        Node end = link.to().nodes.get(link.node());
        return Math.hypot(end.x() - x, end.z() - z);
    }

    /** Whether a region's raw river stays clear of the rivers of regions above it, so others may join it. */
    private boolean riverAccepted(Cell region) {
        return riverAccepted.get(region.key(), () -> {
            Optional<Raw> own = riverRaw(region);
            if (own.isEmpty()) return false;
            Raw raw = own.get();
            List<Raw> higher = higherRivers(region, raw);
            for (Node node : raw.nodes) {
                for (Raw other : higher) {
                    if (other.touching(node.x(), node.z(), RIVER_REACH) >= 0) return false;
                }
            }
            return true;
        });
    }

    /** Raw rivers of the regions next to this one that rank above it and come near its own, highest first. */
    private List<Raw> higherRivers(Cell region, Raw raw) {
        List<Raw> found = new ArrayList<>();
        if (LongRivers.is(region)) return found;
        for (Raw river : longRivers(raw, RIVER_REACH)) found.add(river);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                Cell other = new Cell(region.x() + dx, region.z() + dz, true);
                if (compareRegions(other, region) <= 0) continue;
                riverRaw(other).filter(candidate -> candidate.near(raw, RIVER_REACH)).ifPresent(found::add);
            }
        }
        found.sort((a, b) -> compareRegions(b.cell, a.cell));
        return found;
    }

    private int compareRegions(Cell a, Cell b) {
        // Long rivers rank above all others.
        if (LongRivers.is(a) != LongRivers.is(b)) return LongRivers.is(a) ? 1 : -1;
        int order = Long.compare(mix(world.seed() ^ RIVER_PRIORITY_SALT, a.x(), a.z()),
                mix(world.seed() ^ RIVER_PRIORITY_SALT, b.x(), b.z()));
        return order != 0 ? order : Long.compare(a.key(), b.key());
    }

    /** The final rivers a local cell's raw course comes near. */
    private List<Raw> riversNear(Cell cell, Raw raw) {
        int reach = MAX_LENGTH + (RIVER_REACH + 2) * STEP;
        List<Raw> found = new ArrayList<>();
        for (Cell region : regionsNear(cell.x() * CELL - reach, cell.z() * CELL - reach,
                (cell.x() + 1) * CELL + reach, (cell.z() + 1) * CELL + reach)) {
            riverFinal(region).filter(river -> river.near(raw, RIVER_REACH)).ifPresent(found::add);
        }
        return found;
    }

    private Optional<Raw> riverFinal(Cell region) {
        return riverFinals.get(region.key(), () -> plan(region).map(river -> new Raw(region, river.source(),
                river.nodes(), river.outlet().type(), river.outlet().y())));
    }

    private Optional<Raw> riverRaw(Cell region) {
        return riverRaws.get(region.key(), () -> {
            long start = System.nanoTime();
            Optional<Raw> computed = computeRiverRaw(region);
            Stats.RIVERS.add(System.nanoTime() - start);
            return computed;
        });
    }

    /**
     * Routes a region's river from the highest source it finds: first on the coarse lattice, then on the fine one
     * within a corridor around the coarse way, both kept within the region and its spill.
     */
    private Optional<Raw> computeRiverRaw(Cell region) {
        if (LongRivers.is(region)) {
            return Optional.ofNullable(longRiver(LongRivers.squareX(region), LongRivers.squareZ(region))).map(LongRivers.River::raw);
        }
        var random = new SplittableRandom(mix(world.seed() ^ RIVER_SALT, region.x(), region.z()));
        if (random.nextDouble() >= RIVER_CHANCE * settings().common(Setting.RIVERS, Setting.RIVERS_COMMON)) return Optional.empty();
        var terrain = new WatercourseTerrain(world);
        int minX = region.x() * REGION - RIVER_SPILL;
        int minZ = region.z() * REGION - RIVER_SPILL;
        int maxX = (region.x() + 1) * REGION + RIVER_SPILL;
        int maxZ = (region.z() + 1) * REGION + RIVER_SPILL;
        java.util.function.LongPredicate inside = key -> {
            int x = (int) (key >> 32);
            int z = (int) key;
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        };
        List<Source> sources = new ArrayList<>();
        for (int i = 0; i < RIVER_SOURCE_TRIES; i++) {
            int x = Math.floorDiv(region.x() * REGION + RIVER_MARGIN + random.nextInt(REGION - 2 * RIVER_MARGIN),
                    COARSE) * COARSE;
            int z = Math.floorDiv(region.z() * REGION + RIVER_MARGIN + random.nextInt(REGION - 2 * RIVER_MARGIN),
                    COARSE) * COARSE;
            Source source = source(terrain, x, z);
            if (source != null && source.y() >= terrain.seaLevel() + RIVER_MIN_DROP
                    && sources.stream().noneMatch(s -> s.x() == x && s.z() == z)) {
                sources.add(source);
            }
        }
        sources.sort(Comparator.comparingInt(Source::y).reversed().thenComparingInt(Source::x)
                .thenComparingInt(Source::z));
        // Rivers end at the first water they reach once long enough, which vanilla rivers make close; a length
        // wanted per region makes some run on to water further away, and the shortest length is the fallback.
        int wanted = RIVER_MIN_LENGTH + (int) (random.nextDouble() * RIVER_EXTRA);
        for (int length : new int[]{wanted, RIVER_MIN_LENGTH}) {
            Rules coarse = new Rules(COARSE, COARSE_CUT, RIVER_MAX_LENGTH, length, RIVER_MIN_DROP, COARSE_EXPANSIONS,
                    false, inside, RIVER_MEANDER_SCALE, false);
            for (Source source : sources.subList(0, Math.min(RIVER_ROUTE_TRIES, sources.size()))) {
                Raw way = route(terrain, region, source, coarse);
                if (way == null) continue;
                it.unimi.dsi.fastutil.longs.LongOpenHashSet corridor = corridor(way.nodes);
                Rules fine = new Rules(STEP, RIVER_CUT, RIVER_MAX_LENGTH * 1.25, RIVER_MIN_LENGTH, RIVER_MIN_DROP,
                        RIVER_EXPANSIONS, false, key -> corridor.contains(key) && inside.test(key), MEANDER_SCALE,
                        false);
                Raw river = route(terrain, region, source, fine);
                if (river != null) river = fed(terrain, river, RIVER_MIN_LENGTH, RIVER_MIN_DROP);
                if (river != null) return Optional.of(bent(river, terrain, inside));
            }
        }
        return Optional.empty();
    }

    /** A routed course with bends in it, or the course as it is where the land has no room for any. */
    private Raw bent(Raw raw, WatercourseTerrain terrain, java.util.function.LongPredicate allowed) {
        long seed = mix(world.seed() ^ raw.cell.salt(), raw.cell.x(), raw.cell.z());
        WatercourseBends.Bent bent = WatercourseBends.bend(raw.nodes, terrain, seed, raw.cell.region(), allowed);
        return bent == null ? raw : new Raw(raw, bent);
    }

    /** The fine lattice points within {@link #CORRIDOR} blocks of a coarse way. */
    private static it.unimi.dsi.fastutil.longs.LongOpenHashSet corridor(List<Node> way) {
        var points = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        int reach = CORRIDOR / STEP;
        for (int n = 1; n < way.size(); n++) {
            Node a = way.get(n - 1);
            Node b = way.get(n);
            double length = Math.hypot(b.x() - a.x(), b.z() - a.z());
            for (double t = 0; t <= length; t += STEP) {
                int cx = snap((int) Math.round(a.x() + (b.x() - a.x()) * t / length));
                int cz = snap((int) Math.round(a.z() + (b.z() - a.z()) * t / length));
                for (int dx = -reach; dx <= reach; dx++) {
                    for (int dz = -reach; dz <= reach; dz++) {
                        if (dx * dx + dz * dz <= reach * reach) {
                            points.add(WatercourseTerrain.key(cx + dx * STEP, cz + dz * STEP));
                        }
                    }
                }
            }
        }
        return points;
    }

    /**
     * Ends a raw course where node {@code i} comes near node {@code j} of a course of higher priority, joining it there.
     * With a terrain to check it against, the water must also cross the ground between the two without a deep cut.
     */
    private Optional<Watercourse> join(Raw raw, int i, Raw other, int j, WatercourseTerrain terrain, boolean clear,
                                       int minLength, int minDrop, int maxCut) {
        if (i == 0 || !clear) return Optional.empty();
        Node target = other.nodes.get(j);
        Node touching = raw.nodes.get(i);
        boolean same = touching.x() == target.x() && touching.z() == target.z();
        List<Node> nodes = new ArrayList<>(raw.nodes.subList(0, same ? i : i + 1));
        if (nodes.getLast().level() < target.level()) return Optional.empty();
        if (terrain != null && !crossable(terrain, touching, target, maxCut)) return Optional.empty();
        nodes.add(target);
        // Reaching the other course's outlet means reaching the same water, not the other course; a sinkhole is the
        // other course's own pool, so a course reaching it joins that course.
        Outlet outlet = j == other.nodes.size() - 1 && other.outlet != OutletType.UNDERGROUND
                && other.outlet != OutletType.TRIBUTARY
                ? new Outlet(other.outlet, target.x(), target.level(), target.z(), null)
                : new Outlet(OutletType.TRIBUTARY, target.x(), target.level(), target.z(), other.cell);
        Optional<Watercourse> done = finish(raw, nodes, outlet, minLength, minDrop);
        if (done.isPresent()) Stats.JOINS.add(0);
        return done;
    }

    /** Whether water can run straight from one node to another without cutting deeper than routes may. */
    private static boolean crossable(WatercourseTerrain terrain, Node from, Node to, int maxCut) {
        double length = Math.hypot(to.x() - from.x(), to.z() - from.z());
        for (double t = 0; t <= length; t += STEP / 2.0) {
            int x = (int) Math.round(from.x() + (to.x() - from.x()) * t / length);
            int z = (int) Math.round(from.z() + (to.z() - from.z()) * t / length);
            if (terrain.water(x, z) || terrain.floor(x, z) - from.level() > maxCut) return false;
        }
        return true;
    }

    private static Optional<Watercourse> finish(Raw raw, List<Node> nodes, Outlet outlet, int minLength,
                                                int minDrop) {
        Watercourse course = new Watercourse(raw.cell, raw.source, List.copyOf(nodes), segments(nodes), outlet);
        // Whether there is a course at all depends on its route, not on how that was bent.
        List<Node> route = raw.route(nodes);
        Watercourse plain = new Watercourse(raw.cell, raw.source, route, segments(route), outlet);
        if (plain.length() < minLength || plain.drop() < minDrop) return Optional.empty();
        long drops = plain.segments().stream()
                .filter(segment -> segment.type() == SegmentType.FALL
                        || segment.type() == SegmentType.CASCADE && segment.drop() >= 2)
                .count();
        return drops >= MIN_DROPS ? Optional.of(course) : Optional.empty();
    }

    /** Whether a cell's raw course stays clear of every course above it, so others may join it. */
    private boolean accepted(Cell cell) {
        if (GreatSources.river(cell)) return seaRiverRaw(cell).filter(river -> river.outlet != OutletType.TRIBUTARY).isPresent();
        return accepted.get(cell.key(), () -> computeAccepted(cell));
    }

    private boolean computeAccepted(Cell cell) {
        Object big = held(cell);
        if (big instanceof TwinFalls.Pair || big instanceof CircleFalls.Circle) return true;
        Optional<Raw> own = raw(cell);
        boolean clear = own.isPresent() && (big != null || !givesWay(own.get()));
        if (clear) {
            Raw raw = own.get();
            List<Raw> higher = higherNeighbours(cell, raw);
            List<Raw> rivers = riversNear(cell, raw);
            List<RiverLake> lakes = riverLakesNear(raw);
            List<HorseshoeLakes.Lake> great = big != null ? List.of() : greatFallsNear(raw);
            List<CircleFalls.Circle> circles = big != null ? List.of() : circlesNear(raw);
            List<GreatSources.Lake> seas = big != null ? List.of() : seasNear(raw);
            check:
            for (Node node : raw.nodes) {
                for (GreatSources.Lake sea : seas) {
                    if (sea.from(node.x(), node.z()) <= GREAT_START) {
                        clear = false;
                        break check;
                    }
                }
                for (CircleFalls.Circle circle : circles) {
                    if (circle.from(node.x(), node.z()) <= (node == raw.nodes.getFirst() ? GREAT_START : GREAT_REACH)) {
                        clear = false;
                        break check;
                    }
                }
                for (HorseshoeLakes.Lake lake : great) {
                    if (lake.from(node.x(), node.z()) <= (node == raw.nodes.getFirst() ? GREAT_START : GREAT_REACH)) {
                        clear = false;
                        break check;
                    }
                }
                for (RiverLake lake : lakes) {
                    if (lake.water.inside(node.x(), node.z())
                            <= (node == raw.nodes.getFirst() ? LAKE_START : LAKE_REACH)) {
                        clear = false;
                        break check;
                    }
                }
                for (Raw other : higher) {
                    // Anything close enough to join might have cut this course short, so only clear courses are joined.
                    if (other.touching(node.x(), node.z(), JOIN_REACH) >= 0) {
                        clear = false;
                        break check;
                    }
                }
                for (Raw river : rivers) {
                    if (river.touching(node.x(), node.z(), RIVER_REACH) >= 0) {
                        clear = false;
                        break check;
                    }
                }
            }
        }
        return clear;
    }

    /** Raw courses of higher priority close enough to touch this one, highest priority first. */
    private List<Raw> higherNeighbours(Cell cell, Raw raw) {
        List<Raw> found = new ArrayList<>();
        for (int dx = -REACH; dx <= REACH; dx++) {
            for (int dz = -REACH; dz <= REACH; dz++) {
                if (dx == 0 && dz == 0) continue;
                Cell other = new Cell(cell.x() + dx, cell.z() + dz);
                if (compare(other, cell) <= 0) continue;
                raw(other).filter(candidate -> candidate.near(raw, JOIN_REACH)).ifPresent(found::add);
            }
        }
        found.sort((a, b) -> compare(b.cell, a.cell));
        // The rivers out of great lakes rank above every brook.
        int margin = (JOIN_REACH + 1) * STEP;
        found.addAll(0, seaRivers(raw.minX - margin, raw.minZ - margin, raw.maxX + margin, raw.maxZ + margin));
        return found;
    }

    private final Lru<Optional<FallSpots.Spot>> choices = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<Object>> spots = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<Object>> holders = new Lru<>(CACHE_SIZE);

    /** The big fall a cell of brooks holds the course of in place of a brook, or null. */
    private Object held(Cell cell) {
        if (cell.region() || world.shared()) return null;
        if (world.site() != null) return world.site().held(cell);
        return holders.get(cell.key(), () -> {
            Object found = cliff(cell);
            if (found == null) found = colossal(cell);
            if (found == null) found = greatFall(cell);
            if (found != null) return Optional.of(found);
            int cells = FallSpots.SQUARE / CELL;
            int squareX = Math.floorDiv(cell.x(), cells);
            int squareZ = Math.floorDiv(cell.z(), cells);
            // Most cells are ruled out before the best places of their square have to be read closely.
            if (!TieredFalls.within(tieredSpots(squareX, squareZ), cell) && !CircleFalls.within(circleSpots(squareX, squareZ), cell)
                    && !SpiralFalls.within(spiralSpots(squareX, squareZ), cell) && !TwinFalls.within(twinSpots(squareX, squareZ), cell)
                    && !RingFalls.within(ringSpots(squareX, squareZ), cell)) return Optional.empty();
            Object spot = spot(squareX, squareZ);
            return spot != null && FallSpots.Spot.of(spot).cells().contains(cell) ? Optional.of(spot) : Optional.empty();
        }).orElse(null);
    }

    /** The big fall in the spot of a square of the land, unless that of a square beside it that ranks higher is in the way. */
    Object spot(int squareX, int squareZ) {
        if (world.shared()) return null;
        return spots.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            FallSpots.Spot own = choice(squareX, squareZ);
            if (own == null) return Optional.empty();
            for (int x = squareX - 1; x <= squareX + 1; x++) {
                for (int z = squareZ - 1; z <= squareZ + 1; z++) {
                    if (x == squareX && z == squareZ || !own.mayMeet(x, z)
                            || !FallSpots.above(world.seed(), x, z, squareX, squareZ)) continue;
                    FallSpots.Spot other = choice(x, z);
                    if (other != null && own.meets(other)) return Optional.empty();
                }
            }
            return Optional.of(own.fall());
        }).orElse(null);
    }

    /** The first kind of big fall, in the order drawn for a square, that the land there has room for, or null. */
    private FallSpots.Spot choice(int squareX, int squareZ) {
        return choices.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            for (FallSpots.Kind kind : FallSpots.order(world.seed(), settings(), squareX, squareZ)) {
                Object fall = found(kind, squareX, squareZ);
                if (fall == null) continue;
                FallSpots.Spot spot = FallSpots.Spot.of(fall);
                // The place of one that isn't wanted stays empty, or others around would have to give way to what came instead.
                if (clearForSpot(spot)) return wanted(kind, fall, squareX, squareZ) ? Optional.of(spot) : Optional.empty();
            }
            return Optional.<FallSpots.Spot>empty();
        }).orElse(null);
    }

    private boolean wanted(FallSpots.Kind kind, Object fall, int squareX, int squareZ) {
        boolean cenote = fall instanceof CircleFalls.Circle circle && circle.site.form() == CircleFalls.Form.CENOTE;
        if (!(cenote ? wanted(Setting.CENOTE, Setting.CENOTE_COMMON, squareX, squareZ) : wanted(kind.on, kind.common, squareX, squareZ))) return false;
        if (Lands.all(settings())) return true;
        FallSpots.Spot spot = FallSpots.Spot.of(fall);
        return Lands.has(new WatercourseTerrain(world), (spot.minX() + spot.maxX()) / 2, (spot.minZ() + spot.maxZ()) / 2);
    }

    /** Whether something the settings may turn off or make rarer is wanted in a square of the land. */
    boolean wanted(Setting on, Setting common, int x, int z) {
        return Wanted.at(settings(), on, common, world.seed(), x, z);
    }

    /** What a square of the land would hold of one kind if it were the only one. */
    Object found(FallSpots.Kind kind, int squareX, int squareZ) {
        return switch (kind) {
            case TIERED -> tieredFound(squareX, squareZ);
            case CIRCLE -> circleFound(squareX, squareZ);
            case SPIRAL -> spiralFound(squareX, squareZ);
            case TWIN -> twinsFound(squareX, squareZ);
            case RING -> ringFound(squareX, squareZ);
        };
    }

    /** Whether no fall with a place of its own needs the same land; bigger rivers and the like are checked for each kind. */
    private boolean clearForSpot(FallSpots.Spot spot) {
        for (Cell cell : spot.cells()) if (cliff(cell) != null || greatFall(cell) != null) return false;
        int around = Math.max(FallSpots.APART, spot.below() == null ? 0 : UndergroundPlanner.CELL);
        for (ColossalFalls.Fall fall : colossals(spot.minX() - around, spot.minZ() - around, spot.maxX() + around, spot.maxZ() + around)) {
            if (spot.meets(FallSpots.Spot.of(fall))) return false;
        }
        return true;
    }

    /** Whether a brook has to give way to a big fall, rather than join its water. */
    private boolean givesWay(Raw raw) {
        return meetsCliff(raw) || meetsColossal(raw) || meetsTwins(raw) || meetsTiered(raw) || meetsSpiral(raw);
    }

    private int compare(Cell a, Cell b) {
        // The course of a big fall ranks above every other brook.
        boolean big = held(a) != null;
        if (big != (held(b) != null)) return big ? 1 : -1;
        int order = Long.compare(mix(world.seed() ^ PRIORITY_SALT, a.x(), a.z()),
                mix(world.seed() ^ PRIORITY_SALT, b.x(), b.z()));
        return order != 0 ? order : Long.compare(a.key(), b.key());
    }

    /** How close a brook may come to a cliff river, and how far one of those stays from the bigger rivers. */
    private static final int CLIFF_CLEAR = 48;
    private static final int CLIFF_RIVER = 56;
    private final Lru<List<int[]>> cliffSpots = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<CliffRivers.Cut>> cliffRivers = new Lru<>(RIVER_CACHE_SIZE);

    /** Looks through a square of the land for the places that may hold a kind of falls. */
    private interface Search {
        List<int[]> of(WatercourseTerrain terrain, int squareX, int squareZ);
    }

    /** The same for falls with places of their own, where the settings want them. */
    private List<int[]> spots(Lru<List<int[]>> known, Stats stats, int squareX, int squareZ, Setting on, Setting common, Search search) {
        return spots(known, stats, squareX, squareZ, (terrain, x, z) -> {
            if (!wanted(on, common, x, z)) return List.of();
            List<int[]> found = search.of(terrain, x, z);
            return Lands.all(settings()) ? found : found.stream().filter(spot -> Lands.has(terrain, spot[0], spot[1])).toList();
        });
    }

    private List<int[]> spots(Lru<List<int[]>> known, Stats stats, int squareX, int squareZ, Search search) {
        // What is made in finished land is all there is.
        if (world.site() != null || world.nearby() != null && !world.nearby().wants(stats, squareX, squareZ)) return List.of();
        return known.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            var found = search.of(new WatercourseTerrain(world), squareX, squareZ);
            stats.add(System.nanoTime() - start);
            return found;
        });
    }

    /** The places of a square of the land that may hold a cliff river. */
    private List<int[]> cliffSpots(int squareX, int squareZ) {
        return spots(cliffSpots, Stats.CLIFFS, squareX, squareZ, Setting.CLIFF_RIVERS, Setting.CLIFF_RIVERS_COMMON, CliffRivers::promising);
    }

    /** The cliff river of a square of the land, or null. */
    private CliffRivers.Cut cliffOf(int squareX, int squareZ) {
        return cliffRivers.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            var terrain = new WatercourseTerrain(world);
            var found = Optional.ofNullable(CliffRivers.find(terrain, cliffSpots(squareX, squareZ),
                    cut -> clearForCliff(terrain, cut), (x, z, level) -> onward(terrain, x, z, level)));
            Stats.CLIFFS_CLOSE.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** The cliff river whose course a cell of brooks holds in place of its own, or null. */
    private CliffRivers.Cut cliff(Cell cell) {
        if (cell.region()) return null;
        if (world.site() != null) return world.site().held(cell) instanceof CliffRivers.Cut cut ? cut : null;
        int cells = CliffRivers.SQUARE / CELL;
        int squareX = Math.floorDiv(cell.x(), cells);
        int squareZ = Math.floorDiv(cell.z(), cells);
        if (!CliffRivers.within(cliffSpots(squareX, squareZ), cell)) return null;
        CliffRivers.Cut cut = cliffOf(squareX, squareZ);
        return cut != null && cut.cell.equals(cell) ? cut : null;
    }

    private interface Square<T> {
        T of(int x, int z);
    }

    /**
     * What stands on the squares that lie within some blocks of an area. Only squares with a place near the area are
     * searched, which costs far more than looking at their places.
     */
    private static <T> List<T> standing(int size, int reach, int minX, int minZ, int maxX, int maxZ, Square<Boolean> near, Square<T> of,
                                        Predicate<T> comes) {
        List<T> found = new ArrayList<>();
        for (int x = Math.floorDiv(minX - reach, size); x <= Math.floorDiv(maxX + reach, size); x++) {
            for (int z = Math.floorDiv(minZ - reach, size); z <= Math.floorDiv(maxZ + reach, size); z++) {
                T one = near.of(x, z) ? of.of(x, z) : null;
                if (one != null && comes.test(one)) found.add(one);
            }
        }
        return found;
    }

    /** The cliff rivers that may come into a block area. */
    List<CliffRivers.Cut> cliffs(int minX, int minZ, int maxX, int maxZ) {
        return standing(CliffRivers.SQUARE, CliffRivers.LONGEST, minX, minZ, maxX, maxZ,
                (x, z) -> CliffRivers.near(cliffSpots(x, z), minX, minZ, maxX, maxZ), this::cliffOf, one -> true);
    }

    /** Whether a brook comes so close to a cliff river that it gives way to it. */
    private boolean meetsCliff(Raw raw) {
        for (CliffRivers.Cut cut : cliffs(raw.minX - CLIFF_CLEAR, raw.minZ - CLIFF_CLEAR, raw.maxX + CLIFF_CLEAR,
                raw.maxZ + CLIFF_CLEAR)) {
            for (Node node : raw.nodes) if (cut.from(node.x(), node.z()) < CLIFF_CLEAR) return true;
        }
        return false;
    }

    /** Whether no village, bigger river or great horseshoe fall lies where a cliff river would run. */
    private boolean clearForCliff(WatercourseTerrain terrain, CliffRivers.Cut cut) {
        if (greatFall(cut.cell) != null) return false;
        for (Node node : cut.nodes) {
            int x = node.x();
            int z = node.z();
            if (terrain.nearVillage(x, z) || WaterfallBiomes.floating(terrain.biome(x, node.ground(), z))
                    || !greatFalls(x - CLIFF_RIVER, z - CLIFF_RIVER, x + CLIFF_RIVER, z + CLIFF_RIVER).isEmpty()
                    || !clearOfRivers(x, z, CLIFF_RIVER - GREAT_RIVER)) return false;
        }
        return true;
    }

    /** How close a brook may come to tiered falls, and how far those stay from cliff rivers. */
    private static final int TIERED_CLEAR = 30;
    private static final int TIERED_CLIFF = 56;
    private final Lru<List<int[]>> tieredSpots = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<TieredFalls.Falls>> tieredFalls = new Lru<>(RIVER_CACHE_SIZE);

    /** The places of a square of the land that may hold tiered falls. */
    private List<int[]> tieredSpots(int squareX, int squareZ) {
        return spots(tieredSpots, Stats.TIERED, squareX, squareZ, TieredFalls::promising);
    }

    /** The tiered falls a square of the land has room for, or null. */
    private TieredFalls.Falls tieredFound(int squareX, int squareZ) {
        return tieredFalls.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            var found = Optional.ofNullable(TieredFalls.find(new WatercourseTerrain(world),
                    tieredSpots(squareX, squareZ), squareX, squareZ, this::clearForTiered));
            Stats.TIERED_CLOSE.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** The tiered falls whose course a cell of brooks holds in place of its own, or null. */
    private TieredFalls.Falls tiered(Cell cell) {
        return held(cell) instanceof TieredFalls.Falls falls ? falls : null;
    }

    private TieredFalls.Falls tieredOf(int squareX, int squareZ) {
        return spot(squareX, squareZ) instanceof TieredFalls.Falls falls ? falls : null;
    }

    /** The tiered falls whose waters or banks may reach into a block area. */
    List<TieredFalls.Falls> tieredFalls(int minX, int minZ, int maxX, int maxZ) {
        return standing(TieredFalls.SQUARE, 0, minX, minZ, maxX, maxZ,
                (x, z) -> TieredFalls.near(tieredSpots(x, z), minX, minZ, maxX, maxZ), this::tieredOf,
                falls -> falls.minX <= maxX && minX <= falls.maxX && falls.minZ <= maxZ && minZ <= falls.maxZ);
    }

    /** Whether a brook comes so close to tiered falls that it gives way to them. */
    private boolean meetsTiered(Raw raw) {
        for (TieredFalls.Falls falls : tieredFalls(raw.minX - TIERED_CLEAR, raw.minZ - TIERED_CLEAR, raw.maxX + TIERED_CLEAR,
                raw.maxZ + TIERED_CLEAR)) {
            for (Node node : raw.nodes) if (falls.from(node.x(), node.z()) < TIERED_CLEAR) return true;
        }
        return false;
    }

    /** Whether no bigger river, great horseshoe fall or cliff river lies where tiered falls would stand. */
    private boolean clearForTiered(TieredFalls.Falls falls) {
        if (greatFall(falls.cell) != null || cliff(falls.cell) != null) return false;
        if (!greatFalls(falls.minX, falls.minZ, falls.maxX, falls.maxZ).isEmpty()) return false;
        int x = (falls.minX + falls.maxX) / 2;
        int z = (falls.minZ + falls.maxZ) / 2;
        for (CliffRivers.Cut cut : cliffs(falls.minX - TIERED_CLIFF, falls.minZ - TIERED_CLIFF, falls.maxX + TIERED_CLIFF,
                falls.maxZ + TIERED_CLIFF)) {
            for (Node node : cut.nodes) if (falls.from(node.x(), node.z()) < TIERED_CLIFF) return false;
        }
        return clearOfRivers(x, z, Math.max(falls.maxX - falls.minX, falls.maxZ - falls.minZ) / 2);
    }

    /** How close a brook may come to a spiral, and how far one of those stays from bigger rivers and falls. */
    private static final int SPIRAL_CLEAR = 40;
    private static final int SPIRAL_RIVER = 48;
    private final Lru<List<int[]>> spiralSpots = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<SpiralFalls.Spiral>> spirals = new Lru<>(RIVER_CACHE_SIZE);

    /** The places of a square of the land that may hold a spiral. */
    private List<int[]> spiralSpots(int squareX, int squareZ) {
        return spots(spiralSpots, Stats.SPIRALS, squareX, squareZ, SpiralFalls::promising);
    }

    /** The spiral a square of the land has room for, or null. */
    private SpiralFalls.Spiral spiralFound(int squareX, int squareZ) {
        return spirals.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            var terrain = new WatercourseTerrain(world);
            var found = Optional.ofNullable(SpiralFalls.find(terrain, spiralSpots(squareX, squareZ),
                    spiral -> clearForSpiral(terrain, spiral), (x, z, level) -> onward(terrain, x, z, level), caves::takes));
            Stats.SPIRALS_CLOSE.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** The spiral whose course a cell of brooks holds in place of its own, or null. */
    private SpiralFalls.Spiral spiral(Cell cell) {
        return held(cell) instanceof SpiralFalls.Spiral spiral ? spiral : null;
    }

    private SpiralFalls.Spiral spiralOf(int squareX, int squareZ) {
        return spot(squareX, squareZ) instanceof SpiralFalls.Spiral spiral ? spiral : null;
    }

    /** The spirals that may come into a block area, their brooks included. */
    List<SpiralFalls.Spiral> spirals(int minX, int minZ, int maxX, int maxZ) {
        return standing(SpiralFalls.SQUARE, SpiralFalls.LONGEST, minX, minZ, maxX, maxZ,
                (x, z) -> SpiralFalls.near(spiralSpots(x, z), minX, minZ, maxX, maxZ), this::spiralOf, one -> true);
    }

    /** Whether a brook comes so close to a spiral that it gives way to it. */
    private boolean meetsSpiral(Raw raw) {
        for (SpiralFalls.Spiral spiral : spirals(raw.minX - SPIRAL_CLEAR, raw.minZ - SPIRAL_CLEAR, raw.maxX + SPIRAL_CLEAR,
                raw.maxZ + SPIRAL_CLEAR)) {
            for (Node node : raw.nodes) if (spiral.from(node.x(), node.z()) < SPIRAL_CLEAR) return true;
        }
        return false;
    }

    /** Whether no village, bigger river, great horseshoe fall or cliff river lies where a spiral would be. */
    private boolean clearForSpiral(WatercourseTerrain terrain, SpiralFalls.Spiral spiral) {
        if (greatFall(spiral.cell) != null || cliff(spiral.cell) != null || spiral.site.shaft() && caved(spiral.site.x(), spiral.site.z())) return false;
        int middle = spiral.maxX - spiral.site.x();
        for (int i = -1; i < spiral.nodes.size(); i++) {
            int x = i < 0 ? spiral.site.x() : spiral.nodes.get(i).x();
            int z = i < 0 ? spiral.site.z() : spiral.nodes.get(i).z();
            int reach = SPIRAL_RIVER + (i < 0 ? middle : 0);
            if (terrain.nearVillage(x, z) || !greatFalls(x - reach, z - reach, x + reach, z + reach).isEmpty()
                    || !clearOfRivers(x, z, reach - GREAT_RIVER)) return false;
            for (CliffRivers.Cut cut : cliffs(x - reach, z - reach, x + reach, z + reach)) {
                if (cut.from(x, z) < reach) return false;
            }
        }
        return true;
    }

    /** How far a circle fall stays from a cliff river, and from the waters of a great fall. */
    private static final int CIRCLE_CLEAR = 40;
    private final Lru<List<int[]>> circleSpots = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<CircleFalls.Circle>> circles = new Lru<>(RIVER_CACHE_SIZE);

    /** The places of a square of the land that may hold a full circle fall. */
    private List<int[]> circleSpots(int squareX, int squareZ) {
        return spots(circleSpots, Stats.CIRCLES, squareX, squareZ, CircleFalls::promising);
    }

    /** The circle fall a square of the land has room for, or null. */
    private CircleFalls.Circle circleFound(int squareX, int squareZ) {
        return circles.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            var found = Optional.ofNullable(CircleFalls.find(new WatercourseTerrain(world), circleSpots(squareX, squareZ),
                    this::clearForCircle, caves));
            Stats.CIRCLES_CLOSE.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** The circle fall whose course a cell of brooks holds in place of its own, or null. */
    private CircleFalls.Circle circle(Cell cell) {
        return held(cell) instanceof CircleFalls.Circle circle ? circle : null;
    }

    private CircleFalls.Circle circleOf(int squareX, int squareZ) {
        return spot(squareX, squareZ) instanceof CircleFalls.Circle circle ? circle : null;
    }

    /** The circle falls whose waters or banks may reach into a block area, so also whether one covers any of it. */
    List<CircleFalls.Circle> circles(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        if (world.site() != null) return world.site().big(CircleFalls.Circle.class);
        return standing(CircleFalls.SQUARE, 0, minX, minZ, maxX, maxZ,
                (x, z) -> CircleFalls.near(circleSpots(x, z), minX, minZ, maxX, maxZ), this::circleOf,
                circle -> circle.minX <= maxX && minX <= circle.maxX && circle.minZ <= maxZ && minZ <= circle.maxZ);
    }

    private List<CircleFalls.Circle> circlesNear(Raw raw) {
        int reach = (int) GREAT_START;
        return circles(raw.minX - reach, raw.minZ - reach, raw.maxX + reach, raw.maxZ + reach);
    }

    /** Whether no bigger river, great horseshoe fall or cliff river comes near a place for a circle fall. */
    private boolean clearForCircle(int x, int z, int reach) {
        if (caved(x, z)) return false;
        int around = reach + CIRCLE_CLEAR;
        if (!clearOfRivers(x, z, reach) || !greatFalls(x - around, z - around, x + around, z + around).isEmpty()) return false;
        for (CliffRivers.Cut cut : cliffs(x - around, z - around, x + around, z + around)) if (cut.from(x, z) < around) return false;
        return true;
    }

    /** How far keyhole falls stay from all other courses, and their brooks until they join one. */
    private static final int KEYHOLE_CLEAR = 12;
    private static final int KEYHOLE_EXPANSIONS = 500;
    private final Lru<List<int[]>> keyholeSpots = new Lru<>(CACHE_SIZE);
    private final Lru<Optional<WatercourseShape>> keyholeRaws = new Lru<>(CACHE_SIZE);
    private final Lru<Optional<WatercourseShape>> keyholes = new Lru<>(CACHE_SIZE);

    /** The places of a square of the land that may hold keyhole falls. */
    List<int[]> keyholeSpots(int squareX, int squareZ) {
        return spots(keyholeSpots, Stats.KEYHOLES, squareX, squareZ, Setting.KEYHOLE, Setting.KEYHOLE_COMMON, KeyholeFalls::promising);
    }

    /** The keyhole falls of a square of the land, unless those of a square beside it that ranks higher are in the way. */
    Optional<WatercourseShape> keyhole(int squareX, int squareZ) {
        if (world.shared()) return Optional.empty();
        return keyholes.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            Optional<WatercourseShape> own = keyholeRaw(squareX, squareZ);
            if (own.isEmpty()) return own;
            WatercourseShape shape = own.get();
            long rank = KeyholeFalls.priority(world.seed(), squareX, squareZ);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0 || KeyholeFalls.priority(world.seed(), squareX + dx, squareZ + dz) < rank) continue;
                    WatercourseShape other = keyholeRaw(squareX + dx, squareZ + dz).orElse(null);
                    if (other != null && other.minX <= shape.maxX && shape.minX <= other.maxX && other.minZ <= shape.maxZ
                            && shape.minZ <= other.maxZ) return Optional.empty();
                }
            }
            return own;
        });
    }

    private Optional<WatercourseShape> keyholeRaw(int squareX, int squareZ) {
        return keyholeRaws.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            List<int[]> spots = keyholeSpots(squareX, squareZ);
            if (spots.isEmpty()) return Optional.empty();
            long start = System.nanoTime();
            WatercourseTerrain terrain = new WatercourseTerrain(world);
            // Time that went into the courses around, which are needed anyway.
            long[] others = {0};
            WatercourseShape found = null;
            for (int[] spot : spots) {
                KeyholeFalls.Site site = KeyholeFalls.read(terrain, spot);
                if (site == null) continue;
                if (!clearForKeyhole(terrain, site, others)) continue;
                KeyholeFalls.Fall fall = new KeyholeFalls.Fall(terrain, site, KeyholeFalls.cell(squareX, squareZ));
                if (!fall.sound) continue;
                found = keyholeCourse(terrain, fall, others);
                if (found != null && !clearOfCaverns(found, others)) found = null;
                if (found != null) break;
            }
            Stats.KEYHOLES_CLOSE.add(System.nanoTime() - start - others[0]);
            return Optional.ofNullable(found);
        });
    }

    /** Whether no village, water or other course lies where keyhole falls would. */
    boolean clearForKeyhole(WatercourseTerrain terrain, KeyholeFalls.Site site, long[] others) {
        if (terrain.nearVillage(site.x(), site.z()) || WaterfallBiomes.floating(terrain.biome(site.x(), site.below(), site.z()))) return false;
        long start = System.nanoTime();
        int reach = 30;
        boolean clear = clearOfRivers(site.x(), site.z(), KEYHOLE_CLEAR);
        List<WatercourseShape> around = clear ? coursesTouching(site.x() - reach, site.z() - reach, site.x() + reach, site.z() + reach) : List.of();
        others[0] += System.nanoTime() - start;
        if (!clear) return false;
        for (WatercourseShape shape : around) {
            for (int dx = -24; dx <= 24; dx += 6) {
                for (int dz = -24; dz <= 24; dz += 6) {
                    WatercourseShape.Probe probe = shape.nearest(site.x() + dx, site.z() + dz);
                    if (probe != null && probe.inside() < KEYHOLE_CLEAR) return false;
                }
            }
        }
        return true;
    }

    /** Whether the caves of keyhole falls and their brook lie well above every cavern of an underground river. */
    boolean clearOfCaverns(WatercourseShape shape, long[] others) {
        ServerLevel level = place.get();
        if (level == null) return true;
        long start = System.nanoTime();
        UndergroundPlanner caverns = era.caves();
        // The rivers below are needed there anyway.
        boolean any = false;
        for (int x = shape.minX >> 4; x <= shape.maxX >> 4; x++) {
            for (int z = shape.minZ >> 4; z <= shape.maxZ >> 4; z++) any |= caverns.at(x << 4, z << 4).isPresent();
        }
        others[0] += System.nanoTime() - start;
        return !any || KeyholeFalls.above(shape, caverns) >= KeyholeFalls.CAVERN;
    }

    /** The course that leads out of the pool of keyhole falls to the nearest water, or into the first course it meets. */
    WatercourseShape keyholeCourse(WatercourseTerrain terrain, KeyholeFalls.Fall fall, long[] waited) {
        return keyholeCourse(terrain, fall, waited, KeyholeFalls.BROOK, KEYHOLE_EXPANSIONS, false);
    }

    private WatercourseShape keyholeCourse(WatercourseTerrain terrain, KeyholeFalls.Fall fall, long[] waited, int longest, int expansions, boolean pools) {
        int[] front = fall.front();
        int[] middle = fall.start();
        Rules rules = new Rules(STEP, 6, longest, pools ? 72 : 16, pools ? 4 : 0, expansions, false,
                key -> fall.open((int) (key >> 32), (int) key), MEANDER_SCALE, pools);
        Raw raw = route(terrain, fall.cell, new Source(SourceType.SPRING, snap(front[0] + STEP / 2), fall.below,
                snap(front[1] + STEP / 2)), rules);
        if (raw == null) return null;
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(middle[0], middle[1], fall.below, fall.below));
        long start = System.nanoTime();
        List<WatercourseShape> others = coursesTouching(raw.minX - STEP, raw.minZ - STEP, raw.maxX + STEP, raw.maxZ + STEP);
        waited[0] += System.nanoTime() - start;
        WatercourseShape joined = null;
        for (int i = 0; i < raw.nodes.size() && joined == null; i++) {
            Node node = raw.nodes.get(i);
            nodes.add(node);
            for (WatercourseShape other : others) {
                WatercourseShape.Probe probe = other.nearest(node.x(), node.z());
                if (probe == null || probe.inside() > STEP / 2.0) continue;
                if (i < 3 || other.levelAt(node.x(), node.z()) > node.level()) return null;
                joined = other;
                break;
            }
        }
        Node last = nodes.getLast();
        Outlet outlet = joined == null ? new Outlet(raw.outlet, last.x(), raw.outletY, last.z(), null)
                : new Outlet(OutletType.TRIBUTARY, last.x(), last.level(), last.z(), joined.course.cell());
        int end = joined == null ? last.level() : Math.min(last.level(), joined.levelAt(last.x(), last.z()));
        Watercourse course = new Watercourse(fall.cell, new Source(SourceType.SPRING, middle[0], fall.below, middle[1]),
                List.copyOf(nodes), segments(nodes), outlet);
        return WatercourseShape.build(course, terrain, end, joined, new WatercourseShape.Sketch(null, null, null, null, fall), null);
    }

    /** The furthest the water of a lost river runs from its pool until it is back on its old way. */
    private static final int LOST_BROOK = 400;
    private static final int LOST_EXPANSIONS = 3000;

    /**
     * The course out of the pool of keyhole falls back to the brook that got lost and on along that one to its end, or by
     * a way of its own to the same end. A brook that always ended in a sinkhole has no end of its own any more, and runs
     * to whatever is nearest. Null where there is no such way.
     *
     * @param after the first node of the old brook that lies low enough
     */
    WatercourseShape lostCourse(WatercourseTerrain terrain, KeyholeFalls.Fall fall, Watercourse old, int after, List<WatercourseShape> others) {
        WatercourseShape back = after >= old.nodes().size() ? null : backCourse(terrain, fall, old, after, others);
        if (back != null) return back;
        WatercourseShape own = keyholeCourse(terrain, fall, new long[1], LOST_BROOK, LOST_EXPANSIONS, false);
        // One that ended in a hole may end in a pool, where nothing else is near.
        if (own == null && old.outlet().type() == OutletType.UNDERGROUND) own = keyholeCourse(terrain, fall, new long[1], LOST_BROOK, LOST_EXPANSIONS, true);
        if (own == null) return null;
        Outlet outlet = own.course.outlet();
        if (old.cell().equals(outlet.joins())) return null;
        if (old.outlet().type() == OutletType.UNDERGROUND) return own;
        return outlet.type() == old.outlet().type() && java.util.Objects.equals(outlet.joins(), old.outlet().joins())
                && (outlet.joins() != null || outlet.y() == old.outlet().y()) ? own : null;
    }

    private WatercourseShape backCourse(WatercourseTerrain terrain, KeyholeFalls.Fall fall, Watercourse old, int after, List<WatercourseShape> others) {
        int[] front = fall.front();
        int[] middle = fall.start();
        List<Node> way = old.nodes().subList(after, old.nodes().size());
        // It meets the old brook as soon as that lies beside it and no higher.
        var goal = new CourseLinks.Goal(List.of(new Node(snap(front[0] + STEP / 2), snap(front[1] + STEP / 2), fall.below, fall.below)),
                (x, z, level) -> way.stream().anyMatch(node -> node.level() <= level && Math.hypot(node.x() - x, node.z() - z) <= STEP));
        Rules rules = new Rules(STEP, 7, LOST_BROOK, 16, 0, LOST_EXPANSIONS, false,
                key -> fall.open((int) (key >> 32), (int) key), MEANDER_SCALE, false, goal);
        Raw raw = route(terrain, fall.cell, new Source(SourceType.SPRING, front[0], fall.below, front[1]), rules);
        if (raw == null) return null;
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(middle[0], middle[1], fall.below, fall.below));
        nodes.addAll(raw.nodes);
        int level = nodes.getLast().level();
        int on = way.size();
        for (int i = 0; i < way.size() && on == way.size(); i++) {
            Node node = way.get(i);
            if (node.level() <= level && Math.hypot(node.x() - nodes.getLast().x(), node.z() - nodes.getLast().z()) <= STEP) on = i;
        }
        for (Node node : way.subList(on, way.size())) nodes.add(new Node(node.x(), node.z(), node.ground(), Math.min(level, node.level())));
        for (Node node : raw.nodes) {
            for (WatercourseShape other : others) {
                WatercourseShape.Probe probe = other.nearest(node.x(), node.z());
                if (probe != null && probe.inside() < KEYHOLE_CLEAR) return null;
            }
        }
        WatercourseShape joined = null;
        int end = nodes.getLast().level();
        if (old.outlet().type() == OutletType.TRIBUTARY) {
            joined = shape(old.outlet().joins()).orElse(null);
            if (joined == null) return null;
            end = Math.min(end, joined.levelAt(old.outlet().x(), old.outlet().z()));
        }
        Watercourse course = new Watercourse(fall.cell, new Source(SourceType.SPRING, middle[0], fall.below, middle[1]),
                List.copyOf(nodes), segments(nodes), old.outlet());
        return WatercourseShape.build(course, terrain, end, joined, new WatercourseShape.Sketch(null, null, null, null, fall), null);
    }

    /** The keyhole falls whose water or banks may reach into a block area, with their brooks. */
    List<WatercourseShape> keyholesTouching(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        List<WatercourseShape> found = new ArrayList<>();
        int reach = KeyholeFalls.BROOK + KeyholeFalls.REACH;
        for (int x = Math.floorDiv(minX - reach, KeyholeFalls.SQUARE); x <= Math.floorDiv(maxX + reach, KeyholeFalls.SQUARE); x++) {
            for (int z = Math.floorDiv(minZ - reach, KeyholeFalls.SQUARE); z <= Math.floorDiv(maxZ + reach, KeyholeFalls.SQUARE); z++) {
                boolean near = false;
                for (int[] spot : keyholeSpots(x, z)) {
                    near |= spot[0] >= minX - reach && spot[0] <= maxX + reach && spot[1] >= minZ - reach && spot[1] <= maxZ + reach;
                }
                if (near) keyhole(x, z).filter(shape -> shape.intersects(minX, minZ, maxX, maxZ)).ifPresent(found::add);
            }
        }
        return found;
    }

    /** The way on from the foot of a cliff fall to the nearest water. */
    private List<Node> onward(WatercourseTerrain terrain, int x, int z, int level) {
        if (terrain.water(x, z)) return List.of(new Node(x, z, terrain.floor(x, z), terrain.surface(x, z)));
        Rules rules = new Rules(STEP, 10, 200, 8, 0, 4000, false, null, MEANDER_SCALE, false);
        Raw raw = route(terrain, cellAt(x, z), new Source(SourceType.SPRING, snap(x + STEP / 2), level, snap(z + STEP / 2)), rules);
        return raw == null ? null : raw.nodes;
    }

    /** How far twin falls stay from bigger rivers, beyond what those ask for themselves, and from other great falls. */
    private static final int TWIN_RIVER = 20;
    private static final int TWIN_GREAT = 44;
    private final Lru<List<int[]>> twinSpots = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<TwinFalls.Pair>> twinFalls = new Lru<>(RIVER_CACHE_SIZE);

    /** The hollows of a square of the land that may hold twin falls. */
    private List<int[]> twinSpots(int squareX, int squareZ) {
        return spots(twinSpots, Stats.TWINS, squareX, squareZ, TwinFalls::promising);
    }

    /** The twin falls a square of the land has room for, or null. */
    private TwinFalls.Pair twinsFound(int squareX, int squareZ) {
        return twinFalls.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            var terrain = new WatercourseTerrain(world);
            var found = Optional.ofNullable(TwinFalls.find(terrain, twinSpots(squareX, squareZ), new TwinFalls.Country() {
                @Override
                public boolean clear(int x, int z) {
                    return !terrain.nearVillage(x, z) && !WaterfallBiomes.floating(terrain.biome(x, terrain.floor(x, z), z))
                            && greatFalls(x - TWIN_GREAT, z - TWIN_GREAT, x + TWIN_GREAT, z + TWIN_GREAT).isEmpty()
                            && cliffs(x - TWIN_GREAT, z - TWIN_GREAT, x + TWIN_GREAT, z + TWIN_GREAT).stream()
                            .noneMatch(cut -> cut.from(x, z) < CLIFF_CLEAR + TWIN_GREAT) && clearOfRivers(x, z, TWIN_RIVER);
                }

                @Override
                public boolean free(Cell cell) {
                    return greatFall(cell) == null && cliff(cell) == null;
                }

                @Override
                public Source source(int x, int z) {
                    return WatercoursePlanner.source(terrain, x, z);
                }

                @Override
                public TwinFalls.Out onward(int x, int z, int level, java.util.function.LongPredicate allowed) {
                    Rules rules = new Rules(STEP, MAX_CUT, 200, 3 * STEP, 0, MAX_EXPANSIONS, false, allowed, MEANDER_SCALE, false);
                    Raw raw = route(terrain, cellAt(x, z), new Source(SourceType.SPRING, x, level, z), rules);
                    return raw == null ? null : new TwinFalls.Out(raw.nodes, raw.outlet, raw.outletY);
                }
            }));
            Stats.TWINS_CLOSE.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** The twin falls one of whose courses a cell of brooks holds in place of its own, or null. */
    private TwinFalls.Pair twins(Cell cell) {
        return held(cell) instanceof TwinFalls.Pair pair ? pair : null;
    }

    private TwinFalls.Pair twinsOf(int squareX, int squareZ) {
        return spot(squareX, squareZ) instanceof TwinFalls.Pair pair ? pair : null;
    }

    /** The twin falls that may come into a block area. */
    List<TwinFalls.Pair> twins(int minX, int minZ, int maxX, int maxZ) {
        return standing(TwinFalls.SQUARE, 0, minX, minZ, maxX, maxZ,
                (x, z) -> TwinFalls.near(twinSpots(x, z), minX, minZ, maxX, maxZ), this::twinsOf,
                pair -> pair.covers(minX, minZ, maxX, maxZ));
    }

    /** Whether a brook comes so close to twin falls that it gives way to them. */
    private boolean meetsTwins(Raw raw) {
        int reach = 64;
        for (TwinFalls.Pair pair : twins(raw.minX - reach, raw.minZ - reach, raw.maxX + reach, raw.maxZ + reach)) {
            for (Node node : raw.nodes) if (pair.meets(node.x(), node.z())) return true;
        }
        return false;
    }

    /** How close a brook may come to the land of a colossal fall, and how far one stays from what ranks above it. */
    private static final int COLOSSAL_CLEAR = 24;
    private static final int COLOSSAL_APART = 40;
    private final Lru<List<int[]>> colossalSpots = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<ColossalFalls.Fall>> colossalFalls = new Lru<>(RIVER_CACHE_SIZE);

    /** The places of a square of the land that may hold a colossal fall. */
    private List<int[]> colossalSpots(int squareX, int squareZ) {
        return spots(colossalSpots, Stats.COLOSSAL, squareX, squareZ, Setting.COLOSSAL, Setting.COLOSSAL_COMMON, ColossalFalls::promising);
    }

    /** The colossal fall of a square of the land, or null. */
    ColossalFalls.Fall colossalOf(int squareX, int squareZ) {
        return colossalFalls.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            var terrain = new WatercourseTerrain(world);
            // What ranks above it is planned for the land anyway, so the time that takes isn't counted here.
            long[] waited = {0};
            var found = Optional.ofNullable(ColossalFalls.find(terrain, colossalSpots(squareX, squareZ), fall -> {
                long from = System.nanoTime();
                boolean clear = clearForColossal(fall);
                waited[0] += System.nanoTime() - from;
                return clear;
            }, (x, z, level) -> onward(terrain, x, z, level)));
            Stats.COLOSSAL_CLOSE.add(System.nanoTime() - start - waited[0]);
            return found;
        }).orElse(null);
    }

    /** The colossal fall whose course a cell of brooks holds in place of its own, or null. */
    private ColossalFalls.Fall colossal(Cell cell) {
        if (cell.region()) return null;
        if (world.site() != null) return world.site().held(cell) instanceof ColossalFalls.Fall fall ? fall : null;
        int cells = ColossalFalls.SQUARE / CELL;
        int squareX = Math.floorDiv(cell.x(), cells);
        int squareZ = Math.floorDiv(cell.z(), cells);
        if (!ColossalFalls.within(colossalSpots(squareX, squareZ), cell)) return null;
        ColossalFalls.Fall fall = colossalOf(squareX, squareZ);
        return fall != null && fall.cell.equals(cell) ? fall : null;
    }

    /** The colossal falls that may come into a block area, with the streams that leave them. */
    List<ColossalFalls.Fall> colossals(int minX, int minZ, int maxX, int maxZ) {
        if (world.site() != null) return world.site().big(ColossalFalls.Fall.class);
        return standing(ColossalFalls.SQUARE, ColossalFalls.ONWARD, minX, minZ, maxX, maxZ,
                (x, z) -> ColossalFalls.near(colossalSpots(x, z), minX - ColossalFalls.ONWARD, minZ - ColossalFalls.ONWARD,
                        maxX + ColossalFalls.ONWARD, maxZ + ColossalFalls.ONWARD), this::colossalOf, one -> true);
    }

    /** Whether a brook comes so close to a colossal fall that it gives way to it. */
    private boolean meetsColossal(Raw raw) {
        for (ColossalFalls.Fall fall : colossals(raw.minX - COLOSSAL_CLEAR, raw.minZ - COLOSSAL_CLEAR,
                raw.maxX + COLOSSAL_CLEAR, raw.maxZ + COLOSSAL_CLEAR)) {
            for (Node node : raw.nodes) if (fall.from(node.x(), node.z()) < COLOSSAL_CLEAR) return true;
        }
        return false;
    }

    /** Whether nothing that ranks above a colossal fall lies where one would. */
    private boolean clearForColossal(ColossalFalls.Fall fall) {
        if (greatFall(fall.cell) != null || cliff(fall.cell) != null) return false;
        int apart = COLOSSAL_APART;
        if (!greatFalls(fall.minX - apart, fall.minZ - apart, fall.maxX + apart, fall.maxZ + apart).isEmpty()) return false;
        int x = (fall.minX + fall.maxX) / 2;
        int z = (fall.minZ + fall.maxZ) / 2;
        int reach = (fall.maxX - fall.minX) / 2;
        if (!clearOfRivers(x, z, reach) || fall.cave && caved(x, z)) return false;
        for (CliffRivers.Cut cut : cliffs(fall.minX - apart, fall.minZ - apart, fall.maxX + apart, fall.maxZ + apart)) {
            if (cut.from(x, z) < reach + apart) return false;
        }
        var terrain = new WatercourseTerrain(world);
        for (Node node : fall.nodes) {
            int nx = node.x();
            int nz = node.z();
            if (terrain.nearVillage(nx, nz) || !greatFalls(nx - apart, nz - apart, nx + apart, nz + apart).isEmpty()
                    || !clearOfRivers(nx, nz, CLIFF_RIVER - GREAT_RIVER)) return false;
            for (CliffRivers.Cut cut : cliffs(nx - apart, nz - apart, nx + apart, nz + apart)) if (cut.from(nx, nz) < apart) return false;
        }
        return true;
    }

    private Optional<Raw> raw(Cell cell) {
        return raws.get(cell.key(), () -> {
            long start = System.nanoTime();
            Optional<Raw> computed = computeRaw(cell);
            Stats.ROUTES.add(System.nanoTime() - start);
            return computed;
        });
    }

    private Optional<Raw> computeRaw(Cell cell) {
        CliffRivers.Cut cliff = cliff(cell);
        if (cliff != null) {
            Node last = cliff.nodes.getLast();
            Node head = cliff.nodes.getFirst();
            return Optional.of(new Raw(cell, new Source(SourceType.HIGHLAND_LAKE, head.x(), head.level(), head.z()), cliff.nodes,
                    outlet(new WatercourseTerrain(world), last.x(), last.level(), last.z()), last.level()));
        }
        ColossalFalls.Fall colossal = colossal(cell);
        if (colossal != null) {
            Node last = colossal.nodes.getLast();
            return Optional.of(new Raw(cell, new Source(SourceType.HIGHLAND_LAKE, colossal.site.x(), colossal.above, colossal.site.z()),
                    colossal.nodes, colossal.pool ? OutletType.POOL
                    : outlet(new WatercourseTerrain(world), last.x(), last.level(), last.z()), last.level()));
        }
        CircleFalls.Circle circle = circle(cell);
        if (circle != null) {
            return Optional.of(new Raw(cell, new Source(SourceType.HIGHLAND_LAKE, circle.site.x(), circle.above, circle.site.z()),
                    circle.nodes(), OutletType.POOL, circle.above));
        }
        HorseshoeLakes.Lake great = greatFall(cell);
        if (great != null) {
            Node last = great.nodes().getLast();
            return Optional.of(new Raw(cell, new Source(SourceType.HIGHLAND_LAKE, great.site.x(), great.above, great.site.z()),
                    great.nodes(), outlet(new WatercourseTerrain(world), last.x(), great.below, last.z()), great.below));
        }
        TwinFalls.Pair twins = twins(cell);
        if (twins != null) {
            Watercourse course = twins.course(cell);
            return Optional.of(new Raw(cell, course.source(), course.nodes(), course.outlet().type(), course.outlet().y()));
        }
        HorseshoeLakes.Lake ring = ring(cell);
        if (ring != null) {
            Node last = ring.nodes().getLast();
            return Optional.of(new Raw(cell, new Source(SourceType.HIGHLAND_LAKE, ring.site.x(), ring.above, ring.site.z()),
                    ring.nodes(), outlet(new WatercourseTerrain(world), last.x(), ring.below, last.z()), ring.below));
        }
        TieredFalls.Falls tiered = tiered(cell);
        if (tiered != null) {
            int below = tiered.site.below();
            Node last = tiered.nodes().getLast();
            return Optional.of(new Raw(cell, new Source(SourceType.HIGHLAND_LAKE, tiered.site.x(), below, tiered.site.z()),
                    tiered.nodes(), outlet(new WatercourseTerrain(world), last.x(), below, last.z()), below));
        }
        SpiralFalls.Spiral spiral = spiral(cell);
        if (spiral != null) {
            Node last = spiral.nodes.getLast();
            Node head = spiral.nodes.getFirst();
            if (spiral.site.shaft()) {
                return Optional.of(new Raw(cell, new Source(SourceType.HIGHLAND_LAKE, head.x(), head.level(), head.z()), spiral.nodes,
                        OutletType.UNDERGROUND, spiral.sink.floor()));
            }
            return Optional.of(new Raw(cell, new Source(SourceType.HIGHLAND_LAKE, head.x(), head.level(), head.z()), spiral.nodes,
                    outlet(new WatercourseTerrain(world), last.x(), last.level(), last.z()), last.level()));
        }
        if (era.land != null) return Optional.empty();
        var random = new SplittableRandom(mix(world.seed() ^ CELL_SALT, cell.x(), cell.z()));
        if (random.nextDouble() >= CELL_CHANCE * settings().common(Setting.BROOKS, Setting.BROOKS_COMMON)) return Optional.empty();
        var terrain = new WatercourseTerrain(world);
        List<Source> sources = new ArrayList<>();
        for (int i = 0; i < SOURCE_TRIES; i++) {
            int x = snap(cell.x() * CELL + MARGIN + random.nextInt(CELL - 2 * MARGIN));
            int z = snap(cell.z() * CELL + MARGIN + random.nextInt(CELL - 2 * MARGIN));
            Source source = source(terrain, x, z);
            if (source != null && sources.stream().noneMatch(s -> s.x() == x && s.z() == z)) sources.add(source);
        }
        // Water the land already holds above the rest of it is rare and small, so the cell is searched for it.
        Source overflow = overflow(terrain, cell);
        if (overflow != null && sources.stream().noneMatch(s -> s.x() == overflow.x() && s.z() == overflow.z())) {
            sources.add(overflow);
        }
        // Water the land already holds up high spills over first; otherwise water starts as high as it can.
        sources.sort(Comparator.comparing((Source source) -> source.type() != SourceType.OVERFLOW)
                .thenComparing(Comparator.comparingInt(Source::y).reversed()).thenComparingInt(Source::x)
                .thenComparingInt(Source::z));
        boolean sinks = maySink(cell);
        Rules rules = new Rules(STEP, MAX_CUT, MAX_LENGTH, MIN_LENGTH, MIN_DROP, MAX_EXPANSIONS, sinks, null,
                MEANDER_SCALE, false);
        int tries = ROUTE_TRIES;
        for (int i = 0; i < Math.min(tries, sources.size()); i++) {
            Raw raw = route(terrain, cell, sources.get(i), rules);
            if (raw == null) continue;
            raw = fed(terrain, raw, MIN_LENGTH, MIN_DROP);
            if (raw != null) return Optional.of(bent(raw, terrain, null));
            // A course that only lacks room for its water is worth another look elsewhere in the cell.
            if (tries < 2 * ROUTE_TRIES) tries++;
        }
        return Optional.empty();
    }

    /**
     * A short course from high ground near a spot down to water or to a pool of its own, built on request rather
     * than planned, or empty where the land has no room for one. The features of the old waterfalls place these. A
     * longer course must also run and drop further before it may end.
     */
    Optional<Watercourse> sketch(int x, int z, int maxLength) {
        var terrain = new WatercourseTerrain(world);
        List<Source> sources = new ArrayList<>();
        for (int dx = -SKETCH_REACH; dx <= SKETCH_REACH; dx += STEP) {
            for (int dz = -SKETCH_REACH; dz <= SKETCH_REACH; dz += STEP) {
                if (dx * dx + dz * dz > SKETCH_REACH * SKETCH_REACH || terrain.water(x + dx, z + dz)) continue;
                int floor = terrain.floor(x + dx, z + dz);
                var biome = terrain.biome(x + dx, floor, z + dz);
                if (WaterfallBiomes.floating(biome)) continue;
                SourceType type = WaterfallBiomes.glacier(biome) ? SourceType.GLACIER : SourceType.SPRING;
                sources.add(new Source(type, x + dx, floor, z + dz));
            }
        }
        // Water starts as high as it can, and nearest the spot among sources as high.
        sources.sort(Comparator.comparingInt(Source::y).reversed()
                .thenComparingInt(source -> (source.x() - x) * (source.x() - x) + (source.z() - z) * (source.z() - z)));
        Cell cell = cellAt(x, z);
        Rules rules = new Rules(STEP, MAX_CUT, maxLength, Math.max(SKETCH_MIN_LENGTH, maxLength / 2),
                Math.max(SKETCH_MIN_DROP, maxLength / 10), SKETCH_EXPANSIONS, false, null, MEANDER_SCALE, true);
        for (Source source : sources.subList(0, Math.min(SKETCH_TRIES, sources.size()))) {
            Raw raw = route(terrain, cell, source, rules);
            if (raw == null) continue;
            Node last = raw.nodes.getLast();
            Watercourse course = new Watercourse(cell, source, raw.nodes, segments(raw.nodes),
                    new Outlet(raw.outlet, last.x(), raw.outletY, last.z(), null));
            boolean drops = course.segments().stream().anyMatch(segment -> segment.type() == SegmentType.FALL
                    || segment.type() == SegmentType.CASCADE && segment.drop() >= 2);
            if (drops) return Optional.of(course);
        }
        return Optional.empty();
    }

    // --- in finished land with the rivers of another mod ---

    /** How many starts a brook in finished land is tried from, and how near to other water it may start. */
    private static final int SITE_TRIES = 6;
    private static final int SITE_APART = 24;
    private static final long SITE_SALT = 0x4F776E42726F6F6BL;

    /** The big fall a cell holds, or null. */
    Object big(Cell cell) {
        return held(cell);
    }

    /** A course cut short where it first comes to water that is there already, or null where that stands higher than it. */
    private Raw met(Raw raw) {
        var terrain = new WatercourseTerrain(world);
        for (int i = 1; i < raw.nodes.size(); i++) {
            Node from = raw.nodes.get(i - 1);
            Node to = raw.nodes.get(i);
            int steps = Math.max(1, (int) Math.ceil(Math.hypot(to.x() - from.x(), to.z() - from.z()) / 2));
            for (int step = 1; step <= steps; step++) {
                int x = Math.round(from.x() + (to.x() - from.x()) * (float) step / steps);
                int z = Math.round(from.z() + (to.z() - from.z()) * (float) step / steps);
                if (!terrain.water(x, z)) continue;
                int surface = terrain.surface(x, z);
                if (surface > from.level()) return null;
                // The stream out of a basin at that very height just runs on in it.
                if (surface == from.level() && raw.source.y() == surface) continue;
                List<Node> nodes = new ArrayList<>(raw.nodes.subList(0, i));
                nodes.add(new Node(x, z, terrain.floor(x, z), surface));
                return new Raw(raw.cell, raw.source, nodes, outlet(terrain, x, surface, z), surface);
            }
        }
        return raw;
    }

    /** The brook of keyhole falls, led to the water that is really there, or null. */
    WatercourseShape keyhole(KeyholeFalls.Fall fall) {
        return keyholeCourse(new WatercourseTerrain(world), fall, new long[1]);
    }

    /** Whether a brook is looked for in a square of finished land. Some of them are left to the rivers of the other mod. */
    boolean brookWanted(int x0, int z0) {
        return unit(mix(world.seed() ^ SITE_SALT ^ 1, x0, z0)) < CELL_CHANCE / 2 * era.land.settings.common(Setting.BROOKS, Setting.BROOKS_COMMON);
    }

    /**
     * A brook that rises in a square of finished land and runs into the water there, or null.
     *
     * @param open  the lattice points it may run over
     * @param fits  whether the land has room for it as it is shaped
     */
    WatercourseShape brook(int x0, int z0, int size, java.util.function.LongPredicate open, Predicate<WatercourseShape> fits) {
        if (!brookWanted(x0, z0)) return null;
        var random = new SplittableRandom(mix(world.seed() ^ SITE_SALT, x0, z0));
        var terrain = new WatercourseTerrain(world);
        List<Source> sources = new ArrayList<>();
        for (int i = 0; i < SOURCE_TRIES; i++) {
            int x = snap(x0 + random.nextInt(size));
            int z = snap(z0 + random.nextInt(size));
            Source source = open.test(WatercourseTerrain.key(x, z)) ? source(terrain, x, z) : null;
            // It adds water to the rivers there and takes none away.
            if (source == null || source.type() == SourceType.OVERFLOW || beside(terrain, x, z)
                    || sources.stream().anyMatch(other -> other.x() == x && other.z() == z)) continue;
            sources.add(source);
        }
        sources.sort(Comparator.comparingInt(Source::y).reversed().thenComparingInt(Source::x).thenComparingInt(Source::z));
        Rules rules = new Rules(STEP, MAX_CUT, MAX_LENGTH, MIN_LENGTH / 2, MIN_DROP / 2, MAX_EXPANSIONS, false, open, MEANDER_SCALE, false);
        for (Source source : sources.subList(0, Math.min(SITE_TRIES, sources.size()))) {
            Cell cell = cellAt(source.x(), source.z());
            Raw raw = route(terrain, cell, source, rules);
            if (raw != null) raw = fed(terrain, raw, MIN_LENGTH / 2, MIN_DROP / 2);
            if (raw != null) raw = met(bent(raw, terrain, open));
            if (raw == null) continue;
            Node last = raw.nodes.getLast();
            var course = finish(raw, raw.nodes, new Outlet(raw.outlet, last.x(), raw.outletY, last.z(), null), MIN_LENGTH / 2, MIN_DROP / 2);
            if (course.isEmpty()) continue;
            WatercourseShape shape = WatercourseShape.build(course.get(), terrain, last.level(), null, null, outside(cell));
            if (shape != null && fits.test(shape)) return shape;
        }
        return null;
    }

    private static boolean beside(WatercourseTerrain terrain, int x, int z) {
        for (int dx = -SITE_APART; dx <= SITE_APART; dx += STEP) {
            for (int dz = -SITE_APART; dz <= SITE_APART; dz += STEP) if (terrain.water(x + dx, z + dz)) return true;
        }
        return false;
    }

    /** Spacing of the search for water to overflow from. */
    private static final int OVERFLOW_SPACING = 32;

    /** The highest water in a cell that lies well above the sea, for a course to overflow from, or null. */
    private static Source overflow(WatercourseTerrain terrain, Cell cell) {
        Source best = null;
        for (int x = cell.x() * CELL + MARGIN; x < (cell.x() + 1) * CELL - MARGIN; x += OVERFLOW_SPACING) {
            for (int z = cell.z() * CELL + MARGIN; z < (cell.z() + 1) * CELL - MARGIN; z += OVERFLOW_SPACING) {
                if (!terrain.water(x, z)) continue;
                Source source = source(terrain, x, z);
                if (source != null && source.type() == SourceType.OVERFLOW && (best == null || source.y() > best.y())) {
                    best = source;
                }
            }
        }
        return best;
    }

    /** Whether water the land holds is wide enough around a place to feed a course, not just a puddle. */
    private static boolean broad(WatercourseTerrain terrain, int x, int z, int surface) {
        int wet = 0;
        for (int d = 0; d < 8; d++) {
            int nx = x + DX[d] * STEP;
            int nz = z + DZ[d] * STEP;
            if (terrain.water(nx, nz) && terrain.surface(nx, nz) == surface) wet++;
        }
        return wet >= 5;
    }

    private static Source source(WatercourseTerrain terrain, int x, int z) {
        int floor = terrain.floor(x, z);
        if (terrain.nearVillage(x, z)) return null;
        var biome = terrain.biome(x, floor, z);
        if (WaterfallBiomes.floating(biome) || biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_RIVER)
                || !Lands.all(terrain.settings()) && !Lands.has(terrain.settings(), biome)) {
            return null;
        }
        int lowest = terrain.seaLevel() + MIN_DROP;
        if (terrain.water(x, z)) {
            int surface = terrain.surface(x, z);
            return surface >= lowest && broad(terrain, x, z, surface)
                    ? new Source(SourceType.OVERFLOW, x, surface, z) : null;
        }
        if (floor < lowest) return null;
        if (WaterfallBiomes.glacier(biome)) return new Source(SourceType.GLACIER, x, floor, z);
        int highest = floor;
        int deepest = floor;
        for (int d = 0; d < 8; d++) {
            int around = terrain.floor(x + DX[d] * STEP, z + DZ[d] * STEP);
            highest = Math.max(highest, around);
            deepest = Math.min(deepest, around);
        }
        // Level high ground holds a lake; ground that falls away steeply lets a spring break out of the slope.
        SourceType type = floor - deepest < 6 && highest - deepest <= 3 ? SourceType.HIGHLAND_LAKE : SourceType.SPRING;
        return new Source(type, x, floor, z);
    }

    /**
     * Finds the cheapest way down from a source to water. Level water costs more than water that drops, so courses
     * prefer to descend, and cutting through a rise costs more the deeper the cut. Water never climbs: the level
     * at each node is at most the level of the node before it.
     */
    private Raw route(WatercourseTerrain terrain, Cell cell, Source source, Rules rules) {
        PriorityQueue<Visit> open = new PriorityQueue<>(
                Comparator.comparingDouble((Visit visit) -> visit.cost).thenComparingLong(visit -> visit.order));
        Long2ObjectOpenHashMap<Visit> settled = new Long2ObjectOpenHashMap<>();
        long[] order = {0};
        if (rules.goal() != null) {
            for (Node start : rules.goal().starts()) {
                open.add(new Visit(start.x(), start.z(), start.ground(), start.level(), 0, 0, null, null, order[0]++));
            }
        } else {
            open.add(new Visit(source.x(), source.z(), terrain.floor(source.x(), source.z()), source.y(), 0, 0, null,
                    null, order[0]++));
        }
        int expansions = 0;
        int sinkChecks = 0;
        while (!open.isEmpty()) {
            Visit at = open.poll();
            if (at.outlet != null) {
                return new Raw(cell, source, at.path(), at.outlet, at.outlet == OutletType.UNDERGROUND ? at.cave
                        : at.level);
            }
            long key = WatercourseTerrain.key(at.x, at.z);
            if (settled.containsKey(key)) continue;
            settled.put(key, at);
            if (++expansions > rules.expansions()) return null;
            // Far enough down, a cave below can take the water instead.
            if (rules.sinks() && rules.goal() == null && sinkChecks < SINK_CHECKS && at.length >= MIN_LENGTH && source.y() - at.level >= MIN_DROP
                    && Math.floorMod(at.x, SINK_SPACING) == 0 && Math.floorMod(at.z, SINK_SPACING) == 0
                    && at.ground == at.level && !caved(at.x, at.z)) {
                sinkChecks++;
                int cave = terrain.cavern(at.x, at.z, at.level);
                Stats.CAVES.add(cave != Integer.MIN_VALUE ? 1 : 0);
                if (cave != Integer.MIN_VALUE) {
                    Visit sink = new Visit(at.x, at.z, at.ground, at.level, at.cost + SINK_COST, at.length, at.parent,
                            OutletType.UNDERGROUND, order[0]++);
                    sink.cave = cave;
                    open.add(sink);
                }
            }
            for (int d = 0; d < 8; d++) {
                int x = at.x + DX[d] * rules.step();
                int z = at.z + DZ[d] * rules.step();
                long next = WatercourseTerrain.key(x, z);
                if (settled.containsKey(next)) continue;
                if (rules.allowed() != null && !rules.allowed().test(next)) continue;
                double distance = DX[d] != 0 && DZ[d] != 0 ? rules.step() * Math.sqrt(2) : rules.step();
                double length = at.length + distance;
                if (length > rules.maxLength() || terrain.nearVillage(x, z)) continue;
                int floor = terrain.floor(x, z);
                if (floor <= terrain.minY()) continue;
                if (terrain.water(x, z)) {
                    if (rules.goal() != null && !rules.sinks()) continue;
                    if (rules.goal() != null) {
                        open.add(new Visit(x, z, floor, Math.min(at.level, terrain.surface(x, z)), at.cost + distance, length, at, null, order[0]++));
                        continue;
                    }
                    int surface = terrain.surface(x, z);
                    if (source.type() == SourceType.OVERFLOW && surface == source.y() && at.level == source.y()) {
                        // Still inside the lake the course overflows from.
                        open.add(new Visit(x, z, floor, at.level, at.cost + distance * LAKE_COST, length, at, null,
                                order[0]++));
                    } else if (surface <= at.level && length >= rules.minLength()
                            && source.y() - surface >= rules.minDrop()) {
                        open.add(new Visit(x, z, floor, surface, at.cost + distance, length, at,
                                outlet(terrain, x, surface, z), order[0]++));
                    }
                    continue;
                }
                int cut = Math.max(0, floor - at.level);
                if (cut > rules.maxCut() || WaterfallBiomes.floating(terrain.biome(x, floor, z))) continue;
                int level = Math.min(at.level, floor);
                double cost = distance * (level < at.level ? DESCENT_COST : FLAT_COST) + cut * cut * CUT_COST
                        + distance * MEANDER_COST * meander(x, z, rules.meander());
                // A course built on request may end in a pool of its own once it has run and dropped far enough.
                boolean pool = rules.pools() && length >= rules.minLength() && source.y() - level >= rules.minDrop();
                boolean met = rules.goal() != null && rules.goal().met().at(x, z, level);
                open.add(new Visit(x, z, floor, level, at.cost + cost, length, at,
                        met ? OutletType.TRIBUTARY : pool ? OutletType.POOL : null, order[0]++));
            }
        }
        return null;
    }

    /**
     * Names the water a course reaches. The first water point often still lies in the shore's biome, so the points
     * around it count too.
     */
    private static OutletType outlet(WatercourseTerrain terrain, int x, int y, int z) {
        boolean river = false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                var biome = terrain.biome(x + dx * STEP, y, z + dz * STEP);
                if (biome.is(BiomeTags.IS_OCEAN)) return OutletType.SEA;
                river |= biome.is(BiomeTags.IS_RIVER);
            }
        }
        return river ? OutletType.RIVER : OutletType.LAKE;
    }

    /** Splits a course into level channels, runs of short steps and single tall drops. */
    static List<Segment> segments(List<Node> nodes) {
        List<Segment> segments = new ArrayList<>();
        int from = 0;
        while (from < nodes.size() - 1) {
            SegmentType type = stepType(nodes, from + 1);
            int to = from + 1;
            if (type != SegmentType.FALL) {
                while (to + 1 < nodes.size() && stepType(nodes, to + 1) == type) to++;
            }
            segments.add(new Segment(type, from, to, nodes.get(from).level(), nodes.get(to).level()));
            from = to;
        }
        return List.copyOf(segments);
    }

    private static SegmentType stepType(List<Node> nodes, int index) {
        int drop = nodes.get(index - 1).level() - nodes.get(index).level();
        return drop == 0 ? SegmentType.CHANNEL : drop <= CASCADE_STEP ? SegmentType.CASCADE : SegmentType.FALL;
    }

    /** Smooth noise from 0 to 1 that bends courses, so they wander a little instead of running straight. */
    private double meander(int x, int z, int scale) {
        double fx = (double) x / scale;
        double fz = (double) z / scale;
        int x0 = (int) Math.floor(fx);
        int z0 = (int) Math.floor(fz);
        double tx = smooth(fx - x0);
        double tz = smooth(fz - z0);
        long salt = world.seed() ^ MEANDER_SALT;
        double top = lerp(tx, unit(mix(salt, x0, z0)), unit(mix(salt, x0 + 1, z0)));
        double bottom = lerp(tx, unit(mix(salt, x0, z0 + 1)), unit(mix(salt, x0 + 1, z0 + 1)));
        return lerp(tz, top, bottom);
    }

    private static double smooth(double t) {
        return t * t * (3 - 2 * t);
    }

    private static double lerp(double t, double a, double b) {
        return a + (b - a) * t;
    }

    private static double unit(long hash) {
        return (hash >>> 11) * 0x1.0p-53;
    }

    /**
     * A seed for a place. One coordinate is hashed before the other joins it: combined in one step, the places
     * {@code (a, b)} and {@code (-a, -b)} share a seed whenever both can be halved equally often, a third of them all.
     */
    static long mix(long seed, int a, int b) {
        return scramble(scramble(scramble(seed) + a) + b);
    }

    private static long scramble(long hash) {
        hash += 0x9E3779B97F4A7C15L;
        hash = (hash ^ hash >>> 30) * 0xBF58476D1CE4E5B9L;
        hash = (hash ^ hash >>> 27) * 0x94D049BB133111EBL;
        return hash ^ hash >>> 31;
    }

    private static int snap(int value) {
        return Math.floorDiv(value, STEP) * STEP;
    }

    /** How far from the lake a river starts from a brook still turns into it, and must. */
    private static final double LAKE_REACH = 10;
    private static final double LAKE_CLASH = 5;
    /** Closer than this to such a lake no brook starts, or the lake would seem to have two ways out. */
    private static final double LAKE_START = 24;
    /** The furthest any part of a source's water lies from the start of its course. */
    private static final int LAKE_SIZE = 88;
    /** How far a brook's source water stays from the edge of its cell, so those of two cells never meet. */
    private static final int LAKE_MARGIN = 6;
    /** How far from another course's path a source's water stays, and from a river's own water. */
    private static final double LAKE_CLEAR = 14;
    private static final double LAKE_RIVER = 8;
    /** Lattice steps a brook's and a river's start may move along its way to land with room for more water. */
    private static final int LAKE_TRIES = 4;
    private static final int RIVER_LAKE_TRIES = 10;
    /** How far below the ground at the start the water may lie, so it fills a hollow in the land around. */
    private static final int LAKE_SUNK = 4;
    /** The most of that where the way ahead stays level, and lattice steps within which it otherwise has to fall. */
    private static final int LAKE_LEVEL = 1;
    private static final int LAKE_AHEAD = 3;
    /** How well source water has to lie in the land for no better place to be looked for. */
    private static final double LAKE_GOOD = 8;

    /** A river and the water it starts from. */
    private record RiverLake(Raw river, SourceWater water) {}

    /**
     * Fits the start of a raw course to the land: moves it a little way down the course, or lowers its first water a
     * block or two, to where enough water lies well in the land to feed it. Null when no such place is near.
     */
    private Raw fed(WatercourseTerrain terrain, Raw raw, int minLength, int minDrop) {
        long began = System.nanoTime();
        Raw found = findSource(terrain, raw, minLength, minDrop);
        Stats.SOURCES.add(System.nanoTime() - began);
        return found;
    }

    private Raw findSource(WatercourseTerrain terrain, Raw raw, int minLength, int minDrop) {
        if (raw.source.type() == SourceType.OVERFLOW || !lasts(raw, minLength, minDrop)) return raw;
        Cell cell = raw.cell;
        SourceWater.Taken taken = cell.region() ? (x, z) -> false : outside(cell);
        float half = WatercourseShape.sourceHalf(world.seed(), cell);
        Raw best = null;
        double most = Double.NEGATIVE_INFINITY;
        int tries = cell.region() ? RIVER_LAKE_TRIES : LAKE_TRIES;
        // Where nothing fits at all, the course may start further down rather than not at all.
        for (int from = 0; from <= Math.min(raw.nodes.size() - 2, best == null ? 2 * tries : tries)
                && most < LAKE_GOOD; from++) {
            for (int sunk = 0; sunk <= LAKE_SUNK; sunk++) {
                Raw moved = from == 0 && sunk == 0 ? raw : moved(raw, from, sunk);
                if (moved != raw && !lasts(moved, minLength, minDrop)) continue;
                // Low water is only led out through ground that soon falls to it, not in a trench across level land.
                if (sunk > LAKE_LEVEL && raw.nodes.get(Math.min(raw.nodes.size() - 1, from + LAKE_AHEAD)).ground()
                        > moved.source.y()) continue;
                // The stream runs on a little before its first step.
                boolean calm = moved.nodes.get(1).level() == moved.source.y();
                int count = moved.nodes.size();
                float[] xs = new float[count];
                float[] zs = new float[count];
                int[] level = new int[count];
                float[] halves = new float[count];
                for (int i = 0; i < count; i++) {
                    xs[i] = moved.nodes.get(i).x() + 0.5F;
                    zs[i] = moved.nodes.get(i).z() + 0.5F;
                    level[i] = moved.nodes.get(i).level();
                    halves[i] = half;
                }
                double water = SourceWater.scout(terrain, new SourceWater.Start(xs, zs, level, halves, half, null,
                        cell.region(), raw.source.type(), WatercourseTerrain.key(cell.x(), cell.z()) ^ cell.salt()),
                        taken);
                double quality = water - 0.6 * from - 0.3 * sunk
                        - (calm ? 0 : 1);
                if (quality > most) {
                    most = quality;
                    best = moved;
                }
            }
        }
        return best;
    }

    private static boolean lasts(Raw raw, int minLength, int minDrop) {
        Node last = raw.nodes.getLast();
        return finish(raw, raw.nodes, new Outlet(raw.outlet, last.x(), raw.outletY, last.z(), null), minLength,
                minDrop).isPresent();
    }

    /** A raw course that starts further down its way, with its first water some blocks lower. */
    private static Raw moved(Raw raw, int from, int sunk) {
        Node start = raw.nodes.get(from);
        int level = start.level() - sunk;
        List<Node> nodes = new ArrayList<>();
        for (Node node : raw.nodes.subList(from, raw.nodes.size())) {
            nodes.add(new Node(node.x(), node.z(), node.ground(), Math.min(level, node.level())));
        }
        return new Raw(raw.cell, new Source(raw.source.type(), start.x(), level, start.z()), nodes, raw.outlet,
                raw.outletY);
    }

    private static SourceWater.Taken outside(Cell cell) {
        int minX = cell.x() * CELL + LAKE_MARGIN;
        int minZ = cell.z() * CELL + LAKE_MARGIN;
        int maxX = (cell.x() + 1) * CELL - LAKE_MARGIN;
        int maxZ = (cell.z() + 1) * CELL - LAKE_MARGIN;
        return (x, z) -> x < minX || z < minZ || x >= maxX || z >= maxZ;
    }

    /** Whether what leads a cell's brook to another water comes near a place. */
    private boolean linked(Cell cell, int x, int z, double reach) {
        CourseLinks.Link link = link(cell);
        return link != null && link.raw().comes(x, z, reach);
    }

    /**
     * Where the water a course starts from may not lie: beyond the course's own cell and beside other courses. Only
     * brooks have to look, because they keep clear of a river's lake when they are planned.
     */
    SourceWater.Taken taken(Cell cell, Watercourse course) {
        if (cell.region()) return (x, z) -> false;
        SourceWater.Taken outside = outside(cell);
        int sx = course.source().x();
        int sz = course.source().z();
        double reach = LAKE_SIZE / 2.0 + LAKE_CLEAR + 2 * STEP;
        List<double[]> points = new ArrayList<>();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                Cell other = new Cell(cell.x() + dx, cell.z() + dz);
                if (dx == 0 && dz == 0 || !raw(other).map(raw -> raw.comes(sx, sz, reach)).orElse(false)
                        && !linked(other, sx, sz, reach)) continue;
                plan(other).ifPresent(passing -> {
                    boolean own = passing.outlet().joins() != null && passing.outlet().joins().equals(cell);
                    List<Node> nodes = passing.nodes();
                    for (int i = 1; i < nodes.size(); i++) {
                        Node a = nodes.get(i - 1);
                        Node b = nodes.get(i);
                        // A course that flows into this one may as well flow into its lake.
                        if (own && b.level() >= course.source().y()) continue;
                        for (int p = 0; p <= 3; p++) {
                            double x = a.x() + (b.x() - a.x()) * p / 3.0;
                            double z = a.z() + (b.z() - a.z()) * p / 3.0;
                            if (Math.hypot(x - sx, z - sz) <= reach) points.add(new double[]{x, z});
                        }
                    }
                });
            }
        }
        List<WatercourseShape> rivers = new ArrayList<>();
        int around = LAKE_SIZE / 2 + STEP;
        for (Cell region : regionsNear(sx - around, sz - around, sx + around, sz + around)) {
            if (riverFinal(region).map(river -> river.comes(sx, sz, reach + LAKE_SIZE)).orElse(false)) {
                shape(region).ifPresent(rivers::add);
            }
        }
        List<HorseshoeLakes.Lake> great = greatFalls(sx - LAKE_SIZE, sz - LAKE_SIZE, sx + LAKE_SIZE, sz + LAKE_SIZE);
        List<TwinFalls.Pair> twins = twins(sx - LAKE_SIZE, sz - LAKE_SIZE, sx + LAKE_SIZE, sz + LAKE_SIZE);
        great.addAll(rings(sx - LAKE_SIZE, sz - LAKE_SIZE, sx + LAKE_SIZE, sz + LAKE_SIZE));
        List<TieredFalls.Falls> tiered = tieredFalls(sx - LAKE_SIZE, sz - LAKE_SIZE, sx + LAKE_SIZE, sz + LAKE_SIZE);
        List<CircleFalls.Circle> circles = circles(sx - LAKE_SIZE, sz - LAKE_SIZE, sx + LAKE_SIZE, sz + LAKE_SIZE);
        List<GreatSources.Lake> seas = lakes(sx - LAKE_SIZE, sz - LAKE_SIZE, sx + LAKE_SIZE, sz + LAKE_SIZE);
        List<Raw> out = seaRivers(sx - LAKE_SIZE, sz - LAKE_SIZE, sx + LAKE_SIZE, sz + LAKE_SIZE);
        return (x, z) -> {
            if (outside.at(x, z)) return true;
            for (TwinFalls.Pair pair : twins) if (pair.beside(x, z, LAKE_CLEAR)) return true;
            for (HorseshoeLakes.Lake lake : great) if (lake.from(x, z) < LAKE_CLEAR) return true;
            for (TieredFalls.Falls falls : tiered) if (falls.from(x, z) < TIERED_CLEAR) return true;
            for (CircleFalls.Circle circle : circles) if (circle.from(x, z) < LAKE_CLEAR) return true;
            for (GreatSources.Lake sea : seas) if (sea.from(x, z) < GREAT_START) return true;
            for (Raw one : out) if (one.comes(x, z, GREAT_START)) return true;
            for (double[] point : points) if (Math.hypot(point[0] - x, point[1] - z) < LAKE_CLEAR) return true;
            for (WatercourseShape river : rivers) {
                WatercourseShape.Probe probe = river.nearest(x, z);
                if (probe != null && probe.inside() < LAKE_RIVER) return true;
            }
            return false;
        };
    }

    /** How close a brook comes to the waters of a great fall before it turns into its lake, and may start to one. */
    private static final double GREAT_REACH = 12;
    private static final double GREAT_START = 28;
    /** How far a great fall stays from a river's path, and from the lake a river starts from, beyond its own reach. */
    private static final int GREAT_RIVER = 28;
    private final Lru<Optional<HorseshoeLakes.Lake>> greatFalls = new Lru<>(RIVER_CACHE_SIZE);

    private final Lru<List<int[]>> greatSpots = new Lru<>(RIVER_CACHE_SIZE);

    /** The places of a square of the land that may hold a great horseshoe fall. */
    private List<int[]> greatSpots(int squareX, int squareZ) {
        return spots(greatSpots, Stats.GREAT, squareX, squareZ, Setting.HORSESHOE, Setting.HORSESHOE_COMMON, HorseshoeLakes::promising);
    }

    /** The great horseshoe fall of a square of the land, or null. */
    private HorseshoeLakes.Lake greatFallOf(int squareX, int squareZ) {
        return greatFalls.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            var found = Optional.ofNullable(HorseshoeLakes.find(new WatercourseTerrain(world),
                    greatSpots(squareX, squareZ), squareX, squareZ, this::clearOfRivers));
            Stats.GREAT_CLOSE.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** The great fall whose course a cell of brooks holds in place of its own, or null. */
    private HorseshoeLakes.Lake greatFall(Cell cell) {
        if (cell.region()) return null;
        if (world.site() != null) return world.site().held(cell) instanceof HorseshoeLakes.Lake lake && lake.form == null ? lake : null;
        int cells = HorseshoeLakes.SQUARE / CELL;
        int squareX = Math.floorDiv(cell.x(), cells);
        int squareZ = Math.floorDiv(cell.z(), cells);
        if (!HorseshoeLakes.within(greatSpots(squareX, squareZ), cell)) return null;
        HorseshoeLakes.Lake lake = greatFallOf(squareX, squareZ);
        return lake != null && lake.cell.equals(cell) ? lake : null;
    }

    /** The great falls whose waters or banks may reach into a block area. */
    List<HorseshoeLakes.Lake> greatFalls(int minX, int minZ, int maxX, int maxZ) {
        return standing(HorseshoeLakes.SQUARE, 0, minX, minZ, maxX, maxZ,
                (x, z) -> HorseshoeLakes.near(greatSpots(x, z), minX, minZ, maxX, maxZ), this::greatFallOf,
                lake -> lake.minX <= maxX && minX <= lake.maxX && lake.minZ <= maxZ && minZ <= lake.maxZ);
    }

    private List<HorseshoeLakes.Lake> greatFallsNear(Raw raw) {
        int reach = (int) GREAT_START;
        List<HorseshoeLakes.Lake> found = greatFalls(raw.minX - reach, raw.minZ - reach, raw.maxX + reach, raw.maxZ + reach);
        found.addAll(rings(raw.minX - reach, raw.minZ - reach, raw.maxX + reach, raw.maxZ + reach));
        return found;
    }

    private final Lru<List<int[]>> ringSpots = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<HorseshoeLakes.Lake>> ringFalls = new Lru<>(RIVER_CACHE_SIZE);

    /** The places of a square of the land that may hold a ring fall. */
    private List<int[]> ringSpots(int squareX, int squareZ) {
        return spots(ringSpots, Stats.RINGS, squareX, squareZ, RingFalls::promising);
    }

    /** The ring fall a square of the land has room for, or null. */
    private HorseshoeLakes.Lake ringFound(int squareX, int squareZ) {
        return ringFalls.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            // Finding what lies near is counted where that is found.
            long[] others = new long[1];
            var found = Optional.ofNullable(RingFalls.find(new WatercourseTerrain(world), ringSpots(squareX, squareZ),
                    squareX, squareZ, (x, z, reach) -> {
                        long began = System.nanoTime();
                        boolean clear = clearForRing(x, z, reach);
                        others[0] += System.nanoTime() - began;
                        return clear;
                    }));
            Stats.RINGS_CLOSE.add(System.nanoTime() - start - others[0]);
            return found;
        }).orElse(null);
    }

    /** The ring fall whose course a cell of brooks holds in place of its own, or null. */
    private HorseshoeLakes.Lake ring(Cell cell) {
        return held(cell) instanceof HorseshoeLakes.Lake lake && lake.form != null ? lake : null;
    }

    private HorseshoeLakes.Lake ringOf(int squareX, int squareZ) {
        return spot(squareX, squareZ) instanceof HorseshoeLakes.Lake ring ? ring : null;
    }

    /** The ring falls whose waters or banks may reach into a block area. */
    List<HorseshoeLakes.Lake> rings(int minX, int minZ, int maxX, int maxZ) {
        if (world.site() != null) return List.of();
        return standing(RingFalls.SQUARE, 0, minX, minZ, maxX, maxZ,
                (x, z) -> RingFalls.near(ringSpots(x, z), minX, minZ, maxX, maxZ), this::ringOf,
                ring -> RingFalls.covers(ring, minX, minZ, maxX, maxZ));
    }

    /** Whether no river, great horseshoe fall or cliff river lies where a ring fall would. */
    private boolean clearForRing(int x, int z, int reach) {
        Cell cell = cellAt(x, z);
        if (greatFall(cell) != null || cliff(cell) != null || !clearOfRivers(x, z, reach)) return false;
        int wide = reach + CLIFF_CLEAR;
        if (!greatFalls(x - wide, z - wide, x + wide, z + wide).isEmpty()) return false;
        for (CliffRivers.Cut cut : cliffs(x - wide, z - wide, x + wide, z + wide)) if (cut.from(x, z) < wide) return false;
        return true;
    }

    /** Whether a special place may stand where it was found. */
    boolean allows(Object thing) {
        return world.nearby() == null || world.nearby().allows(thing);
    }

    /** A big fall looked for again on finished land, near where it was planned, or null. */
    Object again(Object fall) {
        int x = world.nearby().squareX();
        int z = world.nearby().squareZ();
        if (fall instanceof KeyholeFalls.Fall) return keyholeRaw(x, z).map(shape -> shape.keyhole).orElse(null);
        if (fall instanceof ColossalFalls.Fall) return colossalOf(x, z);
        if (fall instanceof CliffRivers.Cut) return cliffOf(x, z);
        if (fall instanceof HorseshoeLakes.Lake lake && lake.form == null) return greatFallOf(x, z);
        for (FallSpots.Kind kind : FallSpots.Kind.values()) if (kind.of(fall)) return found(kind, x, z);
        return null;
    }

    private boolean clearOfRivers(int x, int z, int reach) {
        if (world.nearby() != null) return world.nearby().room(x, z, reach);
        int most = reach + LAKE_SIZE + GREAT_RIVER;
        for (Cell region : regionsNear(x - most, z - most, x + most, z + most)) {
            Raw river = riverFinal(region).orElse(null);
            if (river == null) continue;
            if (river.comes(x, z, reach + GREAT_RIVER)
                    || Math.hypot(river.source.x() - x, river.source.z() - z) <= most) return false;
        }
        return true;
    }

    /** The course that leads out of a great fall's basin. */
    private static Watercourse greatCourse(Raw raw) {
        Node last = raw.nodes.getLast();
        return new Watercourse(raw.cell, raw.source, raw.nodes, segments(raw.nodes),
                new Outlet(raw.outlet, last.x(), raw.outletY, last.z(), null));
    }

    /** Ends a brook in the lake above a big fall, where it comes to that from higher ground. */
    private static Optional<Watercourse> join(Raw raw, int i, int[] mouth, int level, Cell lake) {
        if (i == 0 || mouth == null || raw.nodes.get(i).level() < level) return Optional.empty();
        List<Node> nodes = new ArrayList<>(raw.nodes.subList(0, i + 1));
        nodes.add(new Node(mouth[0], mouth[1], level, level));
        return finish(raw, nodes, new Outlet(OutletType.TRIBUTARY, mouth[0], level, mouth[1], lake), MIN_LENGTH, MIN_DROP);
    }

    // --- the great lakes of big falls ---

    /** How far a great lake stays from rivers, from the water they start from, and from cliff rivers and other big falls. */
    private static final int SEA_RIVER = 34;
    private static final int SEA_CLEAR = 40;
    private final Lru<Optional<WatercourseShape>> seas = new Lru<>(RIVER_CACHE_SIZE);

    /** The great lake whose cell this is. */
    private Optional<WatercourseShape> sea(Cell cell) {
        return seas.get(cell.key(), () -> {
            GreatSources.Fall fall = GreatSources.Fall.of(held(GreatSources.fall(cell)), world.seed(), settings());
            if (fall == null || !wanted(Setting.GREAT_LAKES, Setting.GREAT_LAKES_COMMON, fall.cell().x(), fall.cell().z())) return Optional.empty();
            int minX = fall.x() - fall.reach(), minZ = fall.z() - fall.reach(), maxX = fall.x() + fall.reach(), maxZ = fall.z() + fall.reach();
            List<Raw> rivers = new ArrayList<>();
            for (Cell region : regionsNear(minX - LAKE_SIZE, minZ - LAKE_SIZE, maxX + LAKE_SIZE, maxZ + LAKE_SIZE)) {
                riverFinal(region).ifPresent(rivers::add);
            }
            List<CliffRivers.Cut> cliffs = cliffs(minX, minZ, maxX, maxZ);
            List<Object> others = bigFalls(minX - SEA_CLEAR, minZ - SEA_CLEAR, maxX + SEA_CLEAR, maxZ + SEA_CLEAR);
            others.removeIf(other -> FallSpots.Spot.of(other).cells().contains(fall.cell()));
            List<FallSpots.Spot> spots = others.stream().map(FallSpots.Spot::of).toList();
            // Falls that both want a lake share the land between them.
            List<GreatSources.Fall> rivals = new ArrayList<>();
            // Further away than this no fall can lie nearer to any water of the lake, for its size, than the lake's own.
            double most = fall.reach() + GreatSources.RIVAL * GreatSources.WIDEST_LAKE;
            for (GreatSources.Fall rival : fed(fall.x(), fall.z(), fall.x(), fall.z(), most, fall.reach() + GreatSources.RIVAL * GreatSources.WIDEST)) {
                if (!rival.cell().equals(fall.cell())) rivals.add(rival);
            }
            long start = System.nanoTime();
            var terrain = new WatercourseTerrain(world);
            GreatSources.Lake lake = GreatSources.find(terrain, fall, (x, z) -> {
                // What is kept clear for other falls ends unevenly, or a shore would run straight along it.
                double clear = SEA_CLEAR + 22 * Math.abs(WatercourseBanks.noise(world.seed(), x / 31.0, z / 31.0));
                for (FallSpots.Spot spot : spots) {
                    if (x > spot.minX() - clear && x < spot.maxX() + clear && z > spot.minZ() - clear && z < spot.maxZ() + clear) return true;
                }
                double own = Math.hypot(x - fall.x(), z - fall.z()) / fall.wide() + 0.12;
                for (GreatSources.Fall rival : rivals) if (Math.hypot(x - rival.x(), z - rival.z()) / rival.wide() < own) return true;
                for (Raw river : rivers) {
                    // A long river has lakes of its own beside its course.
                    if (river.comes(x, z, LongRivers.is(river.cell) ? SEA_RIVER + LongRivers.LAKE_REACH : SEA_RIVER) || Math.hypot(river.source.x() - x, river.source.z() - z) < LAKE_SIZE + STEP) return true;
                }
                for (CliffRivers.Cut cut : cliffs) if (cut.from(x, z) < SEA_CLEAR) return true;
                return terrain.nearVillage(x, z) || terrain.nearBuilding(x, z, 1);
            });
            Stats.SEAS.add(System.nanoTime() - start);
            return Optional.ofNullable(lake).map(found -> WatercourseShape.of(found, world.seed()));
        });
    }

    /** The big falls that come into a block area. */
    List<Object> bigFalls(int minX, int minZ, int maxX, int maxZ) {
        List<Object> found = new ArrayList<>(colossals(minX, minZ, maxX, maxZ));
        found.addAll(greatFalls(minX, minZ, maxX, maxZ));
        found.addAll(rings(minX, minZ, maxX, maxZ));
        found.addAll(tieredFalls(minX, minZ, maxX, maxZ));
        found.addAll(circles(minX, minZ, maxX, maxZ));
        found.addAll(spirals(minX, minZ, maxX, maxZ));
        found.addAll(twins(minX, minZ, maxX, maxZ));
        return found;
    }

    /** How far from the place it was looked for at a big fall may end up. */
    private static final int ASIDE = 34;
    private static final int COLOSSAL_ASIDE = 50;

    /**
     * The falls that have a use for a great lake and lie close to a block area. Lakes reach far, so whatever has none there
     * is ruled out by the places its square has for it, long before one of them is read closely.
     *
     * @param far     how far from the area they may lie
     * @param further the same for colossal falls
     */
    private List<GreatSources.Fall> fed(int minX, int minZ, int maxX, int maxZ, double far, double further) {
        List<Object> falls = new ArrayList<>();
        double looked = far + ASIDE;
        int out = (int) looked + 1;
        for (int x = Math.floorDiv(minX - out, FallSpots.SQUARE); x <= Math.floorDiv(maxX + out, FallSpots.SQUARE); x++) {
            for (int z = Math.floorDiv(minZ - out, FallSpots.SQUARE); z <= Math.floorDiv(maxZ + out, FallSpots.SQUARE); z++) {
                if (about(greatSpots(x, z), minX, minZ, maxX, maxZ, looked)) falls.add(greatFallOf(x, z));
                if (about(ringSpots(x, z), minX, minZ, maxX, maxZ, looked)
                        || about(tieredSpots(x, z), minX, minZ, maxX, maxZ, looked)) falls.add(spot(x, z));
            }
        }
        falls.addAll(colossalsAbout(minX, minZ, maxX, maxZ, further));
        List<GreatSources.Fall> found = new ArrayList<>();
        for (Object fall : falls) {
            GreatSources.Fall fed = GreatSources.Fall.of(fall, world.seed(), settings());
            if (fed != null && from(fed.x(), fed.z(), minX, minZ, maxX, maxZ) <= (fall instanceof ColossalFalls.Fall ? further : far)) found.add(fed);
        }
        return found;
    }

    /** The colossal falls whose middle lies in a block area or that far from it. */
    private List<ColossalFalls.Fall> colossalsAbout(int minX, int minZ, int maxX, int maxZ, double far) {
        List<ColossalFalls.Fall> found = new ArrayList<>();
        double looked = far + COLOSSAL_ASIDE;
        int out = (int) looked + 1;
        for (int x = Math.floorDiv(minX - out, ColossalFalls.SQUARE); x <= Math.floorDiv(maxX + out, ColossalFalls.SQUARE); x++) {
            for (int z = Math.floorDiv(minZ - out, ColossalFalls.SQUARE); z <= Math.floorDiv(maxZ + out, ColossalFalls.SQUARE); z++) {
                if (!about(colossalSpots(x, z), minX, minZ, maxX, maxZ, looked)) continue;
                ColossalFalls.Fall fall = colossalOf(x, z);
                if (fall != null) found.add(fall);
            }
        }
        return found;
    }

    private static boolean about(List<int[]> spots, int minX, int minZ, int maxX, int maxZ, double far) {
        for (int[] spot : spots) if (from(spot[0], spot[1], minX, minZ, maxX, maxZ) <= far) return true;
        return false;
    }

    private static double from(int x, int z, int minX, int minZ, int maxX, int maxZ) {
        return Math.hypot(Math.max(0, Math.max(minX - x, x - maxX)), Math.max(0, Math.max(minZ - z, z - maxZ)));
    }

    /** Searches a block area for big falls on several threads, for the debug commands. */
    void search(int minX, int minZ, int maxX, int maxZ) {
        List<int[]> squares = new ArrayList<>();
        for (int x = Math.floorDiv(minX, FallSpots.SQUARE); x <= Math.floorDiv(maxX, FallSpots.SQUARE); x++) {
            for (int z = Math.floorDiv(minZ, FallSpots.SQUARE); z <= Math.floorDiv(maxZ, FallSpots.SQUARE); z++) squares.add(new int[]{x, z});
        }
        squares.parallelStream().forEach(square -> spot(square[0], square[1]));
    }

    /** The great lakes that come into a block area, as courses. */
    List<WatercourseShape> seas(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        List<WatercourseShape> found = new ArrayList<>();
        for (GreatSources.Fall fed : fed(minX, minZ, maxX, maxZ, GreatSources.FURTHEST_LAKE, GreatSources.FURTHEST)) {
            if (from(fed.x(), fed.z(), minX, minZ, maxX, maxZ) > fed.reach() + GreatSources.SHORE + STEP) continue;
            sea(GreatSources.cell(fed.cell())).filter(shape -> shape.intersects(minX, minZ, maxX, maxZ)).ifPresent(found::add);
        }
        return found;
    }

    private List<GreatSources.Lake> lakes(int minX, int minZ, int maxX, int maxZ) {
        return seas(minX, minZ, maxX, maxZ).stream().map(shape -> shape.sea).toList();
    }

    // --- the rivers out of the greatest of them ---

    /** How far a river out of a great lake may run, how far it has to and how far it has to drop. */
    private static final int OUT_LENGTH = 300;
    /**
     * How far beyond the furthest its lake may come it stays, seen from the fall. Every brook within that has to know the
     * lake, and to plan one takes all the falls around it, so this is what the rivers cost.
     */
    private static final int OUT_ROOM = 120;
    private static final int OUT_LEAST = 120;
    private static final int OUT_DROP = 14;
    private static final int OUT_CUT = 9;
    private static final int OUT_EXPANSIONS = 3500;
    /** How many places a lake tries to let one out, and the least angle between two of them, seen from its middle. */
    private static final int OUT_TRIES = 7;
    private static final double OUT_APART = 1.1;
    private final Lru<List<Watercourse>> seaRivers = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<Raw>> seaRiverRaws = new Lru<>(RIVER_CACHE_SIZE);
    private final Lru<Optional<WatercourseShape>> seaRiverShapes = new Lru<>(RIVER_CACHE_SIZE);

    /** The rivers that run out of the lake of a colossal fall on its other sides, where that is as wide as a sea. */
    private List<Watercourse> riversOf(Cell lake) {
        return seaRivers.get(lake.key(), () -> {
            GreatSources.Lake sea = settings().on(Setting.GREAT_LAKES_RIVERS) ? sea(lake).map(shape -> shape.sea).orElse(null) : null;
            if (sea == null || sea.across < GreatSources.SEA || !(held(GreatSources.fall(lake)) instanceof ColossalFalls.Fall)) return List.of();
            long start = System.nanoTime();
            var terrain = new WatercourseTerrain(world);
            int most = sea.fall.reach() + OUT_ROOM;
            int minX = Math.max(sea.minX - OUT_LENGTH, sea.fall.x() - most), minZ = Math.max(sea.minZ - OUT_LENGTH, sea.fall.z() - most);
            int maxX = Math.min(sea.maxX + OUT_LENGTH, sea.fall.x() + most), maxZ = Math.min(sea.maxZ + OUT_LENGTH, sea.fall.z() + most);
            List<FallSpots.Spot> spots = new ArrayList<>();
            List<GreatSources.Fall> rivals = new ArrayList<>();
            for (Object other : bigFalls(minX - SEA_CLEAR, minZ - SEA_CLEAR, maxX + SEA_CLEAR, maxZ + SEA_CLEAR)) spots.add(FallSpots.Spot.of(other));
            for (GreatSources.Fall rival : fed(minX, minZ, maxX, maxZ, GreatSources.FURTHEST_LAKE, GreatSources.FURTHEST)) {
                if (!rival.cell().equals(sea.fall.cell())) rivals.add(rival);
            }
            List<CliffRivers.Cut> cliffs = cliffs(minX, minZ, maxX, maxZ);
            List<Raw> rivers = new ArrayList<>();
            for (Cell region : regionsNear(minX, minZ, maxX, maxZ)) riverFinal(region).ifPresent(rivers::add);
            List<Watercourse> found = new ArrayList<>();
            List<double[]> taken = new ArrayList<>();
            int tries = 0;
            for (double[] way : sea.ways()) {
                if (found.size() == GreatSources.RIVERS || tries == OUT_TRIES) break;
                if (taken.stream().anyMatch(other -> Math.abs(Math.IEEEremainder(other[2] - way[2], 2 * Math.PI)) < OUT_APART)) continue;
                tries++;
                int fromX = snap((int) way[0]);
                int fromZ = snap((int) way[1]);
                java.util.function.LongPredicate allowed = key -> {
                    int x = (int) (key >> 32);
                    int z = (int) key;
                    if (Math.hypot(x - sea.fall.x(), z - sea.fall.z()) > most) return false;
                    // It leaves the lake at once, and for good.
                    if (Math.hypot(x - fromX, z - fromZ) > 28 && sea.from(x, z) < 14) return false;
                    for (FallSpots.Spot spot : spots) {
                        if (x > spot.minX() - SEA_CLEAR && x < spot.maxX() + SEA_CLEAR && z > spot.minZ() - SEA_CLEAR && z < spot.maxZ() + SEA_CLEAR) return false;
                    }
                    double own = Math.hypot(x - sea.fall.x(), z - sea.fall.z()) / sea.fall.wide() + 0.2;
                    for (GreatSources.Fall rival : rivals) if (Math.hypot(x - rival.x(), z - rival.z()) / rival.wide() < own) return false;
                    for (CliffRivers.Cut cut : cliffs) if (cut.from(x, z) < SEA_CLEAR) return false;
                    return !terrain.nearBuilding(x, z, 1);
                };
                Cell cell = GreatSources.river(lake, found.size() + 1);
                Raw raw = route(terrain, cell, new Source(SourceType.OVERFLOW, fromX, sea.level, fromZ),
                        new Rules(STEP, OUT_CUT, OUT_LENGTH, OUT_LEAST, OUT_DROP, OUT_EXPANSIONS, false, allowed, MEANDER_SCALE, false));
                if (raw == null) continue;
                List<Raw> meets = rivers.stream().filter(river -> river.near(raw, RIVER_REACH)).toList();
                Optional<Watercourse> course = ended(bent(raw, terrain, allowed), meets, terrain);
                if (course.isEmpty()) continue;
                found.add(course.get());
                taken.add(way);
            }
            Stats.SEA_RIVERS.add(System.nanoTime() - start);
            return List.copyOf(found);
        });
    }

    /** The course of a river out of a great lake, which ends where it meets another river. */
    private Optional<Watercourse> ended(Raw raw, List<Raw> rivers, WatercourseTerrain terrain) {
        for (int i = 0; i < raw.nodes.size(); i++) {
            Node node = raw.nodes.get(i);
            for (Raw river : rivers) {
                int j = river.touching(node.x(), node.z(), RIVER_CLASH);
                if (j >= 0) return join(raw, i, river, j, null, true, OUT_LEAST, OUT_DROP, OUT_CUT);
                j = river.touching(node.x(), node.z(), RIVER_REACH);
                if (j < 0 || i == 0) continue;
                Optional<Watercourse> joined = join(raw, i, river, j, terrain, true, OUT_LEAST, OUT_DROP, OUT_CUT);
                if (joined.isPresent()) return joined;
            }
        }
        Node last = raw.nodes.getLast();
        return finish(raw, raw.nodes, new Outlet(raw.outlet, last.x(), raw.outletY, last.z(), null), OUT_LEAST, OUT_DROP);
    }

    private Optional<Watercourse> seaRiverCourse(Cell cell) {
        return riversOf(GreatSources.lake(cell)).stream().filter(course -> course.cell().equals(cell)).findFirst();
    }

    private Optional<Raw> seaRiverRaw(Cell cell) {
        return seaRiverRaws.get(cell.key(), () -> seaRiverCourse(cell)
                .map(river -> new Raw(cell, river.source(), river.nodes(), river.outlet().type(), river.outlet().y())));
    }

    private Optional<WatercourseShape> seaRiver(Cell cell) {
        return seaRiverShapes.get(cell.key(), () -> seaRiverCourse(cell).map(course -> {
            int end = course.nodes().getLast().level();
            WatercourseShape meets = null;
            if (course.outlet().type() == OutletType.TRIBUTARY) {
                meets = shape(course.outlet().joins()).orElse(null);
                if (meets == null) return null;
                end = Math.min(end, meets.levelAt(course.outlet().x(), course.outlet().z()));
            }
            return WatercourseShape.build(course, new WatercourseTerrain(world), end, meets, null, null);
        }));
    }

    /** The rivers out of great lakes that come into a block area. */
    private List<Raw> seaRivers(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        List<Raw> found = new ArrayList<>();
        // Where it flows into another river it runs on to the middle of that.
        int past = OUT_ROOM + (RIVER_REACH + 1) * STEP;
        for (ColossalFalls.Fall fall : colossalsAbout(minX, minZ, maxX, maxZ, GreatSources.FURTHEST + past)) {
            GreatSources.Fall fed = GreatSources.Fall.of(fall, world.seed(), settings());
            if (fed == null || from(fed.x(), fed.z(), minX, minZ, maxX, maxZ) > fed.reach() + past) continue;
            for (Watercourse river : riversOf(GreatSources.cell(fall.cell))) {
                seaRiverRaw(river.cell()).filter(raw -> raw.minX <= maxX && raw.maxX >= minX && raw.minZ <= maxZ && raw.maxZ >= minZ).ifPresent(found::add);
            }
        }
        return found;
    }

    /** The rivers that run out of a great lake besides its falls. */
    List<WatercourseShape> riversOf(GreatSources.Lake sea) {
        return riversOf(sea.cell).stream().map(course -> shape(course.cell())).flatMap(Optional::stream).toList();
    }

    private List<GreatSources.Lake> seasNear(Raw raw) {
        int reach = (int) GREAT_START;
        return lakes(raw.minX - reach, raw.minZ - reach, raw.maxX + reach, raw.maxZ + reach);
    }

    /** The great lake over the place a brook starts from, which is then its water, or null. */
    private static GreatSources.Lake leaves(Raw raw, List<GreatSources.Lake> seas) {
        Node start = raw.nodes.getFirst();
        for (GreatSources.Lake sea : seas) if (sea.from(start.x(), start.z()) <= GREAT_START) return sea;
        return null;
    }

    /**
     * The rest of a brook that starts where a great lake lies now, from the lake on. Its course must leave the lake for good
     * and lie lower than that, or null comes back and there is no such brook.
     */
    private static Raw out(Raw raw, GreatSources.Lake sea) {
        int last = -1;
        for (int i = 0; i < raw.nodes.size(); i++) if (sea.from(raw.nodes.get(i).x(), raw.nodes.get(i).z()) <= OUTFLOW) last = i;
        if (last < 0 || last + 2 >= raw.nodes.size()) return null;
        Node shore = raw.nodes.get(last);
        int[] mouth = sea.mouth(shore.x(), shore.z());
        if (mouth == null || shore.ground() > sea.level + 5) return null;
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(mouth[0], mouth[1], sea.level, sea.level));
        for (Node node : raw.nodes.subList(last, raw.nodes.size())) {
            // The stream cuts a little into the shore rather than run uphill.
            nodes.add(new Node(node.x(), node.z(), node.ground(), Math.min(sea.level, node.level())));
        }
        return new Raw(raw.cell, new Source(SourceType.OVERFLOW, mouth[0], sea.level, mouth[1]), nodes, raw.outlet, raw.outletY);
    }

    /** How close to a great lake a brook that runs out of it still counts as leaving it. */
    private static final double OUTFLOW = 6;

    /** Ends a brook in a great lake, where it comes to that from higher ground. */
    private static Optional<Watercourse> join(Raw raw, int i, GreatSources.Lake sea) {
        Node node = raw.nodes.get(i);
        var joined = join(raw, i, sea.mouth(node.x(), node.z()), sea.level, sea.cell);
        (joined.isPresent() ? Stats.SEAS_JOINED : Stats.SEAS_GIVEN).add(0);
        return joined;
    }

    /** The water of the rivers that start near a raw course. */
    private List<RiverLake> riverLakesNear(Raw raw) {
        List<RiverLake> found = new ArrayList<>();
        for (Cell region : regionsNear(raw.minX - LAKE_SIZE, raw.minZ - LAKE_SIZE, raw.maxX + LAKE_SIZE,
                raw.maxZ + LAKE_SIZE)) {
            Raw river = riverFinal(region).orElse(null);
            if (river == null || !raw.comes(river.source.x(), river.source.z(), LAKE_SIZE + LAKE_START)) continue;
            shape(region).filter(shape -> shape.source != null)
                    .ifPresent(shape -> found.add(new RiverLake(river, shape.source)));
        }
        return found;
    }

    /** A course routed from its own cell's noise alone, before it is fitted to its neighbours. */
    static final class Raw {
        final Cell cell;
        final Source source;
        final List<Node> nodes;
        final OutletType outlet;
        /** The surface of the water the course ends in; for a sinkhole, of the pool in the cave. */
        final int outletY;
        /** The course as it was routed, and the node of that each node follows, where bends were added; or null. */
        private List<Node> route;
        private int[] origin;
        private final Long2IntOpenHashMap index = new Long2IntOpenHashMap();
        private final int minX;
        private final int maxX;
        private final int minZ;
        private final int maxZ;

        Raw(Cell cell, Source source, List<Node> nodes, OutletType outlet, int outletY) {
            this.cell = cell;
            this.source = source;
            this.nodes = List.copyOf(nodes);
            this.outlet = outlet;
            this.outletY = outletY;
            index.defaultReturnValue(-1);
            int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
            for (int i = 0; i < nodes.size(); i++) {
                Node node = nodes.get(i);
                index.put(lattice(node.x(), node.z()), i);
                minX = Math.min(minX, node.x());
                maxX = Math.max(maxX, node.x());
                minZ = Math.min(minZ, node.z());
                maxZ = Math.max(maxZ, node.z());
            }
            this.minX = minX;
            this.maxX = maxX;
            this.minZ = minZ;
            this.maxZ = maxZ;
        }

        /** A routed course with bends in it. */
        Raw(Raw routed, WatercourseBends.Bent bent) {
            this(routed.cell, routed.source, bent.nodes(), routed.outlet, routed.outletY);
            route = routed.nodes;
            origin = bent.route();
        }

        /** The route behind the first of this course's nodes, which may end in one of another course. */
        List<Node> route(List<Node> nodes) {
            if (route == null) return nodes;
            if (nodes.size() == this.nodes.size() && nodes.getLast().equals(this.nodes.getLast())) return route;
            List<Node> cut = new ArrayList<>(route.subList(0, origin[nodes.size() - 2] + 1));
            cut.add(nodes.getLast());
            return cut;
        }

        /** Whether this course's bounds come within {@code reach} lattice steps of another's. */
        boolean near(Raw other, int reach) {
            int margin = (reach + 1) * STEP;
            return minX - margin <= other.maxX && other.minX <= maxX + margin
                    && minZ - margin <= other.maxZ && other.minZ <= maxZ + margin;
        }

        /**
         * The index of the furthest-downstream node on this course within {@code reach} lattice steps of a point, or
         * -1. The nodes of bent courses lie between lattice points, so those less than another step away count too.
         * Downstream nodes lie lower, so a course that comes near this one prefers to drop into it there.
         */
        int touching(int x, int z, int reach) {
            int found = -1;
            int within = (reach + 1) * STEP;
            for (int dx = -reach - 1; dx <= reach + 1; dx++) {
                for (int dz = -reach - 1; dz <= reach + 1; dz++) {
                    long square = lattice(x + dx * STEP, z + dz * STEP);
                    // A square holds several nodes of a bent course; the last of them is the one filed.
                    for (int i = index.get(square); i > found; i--) {
                        Node node = nodes.get(i);
                        if (lattice(node.x(), node.z()) != square) break;
                        if (Math.abs(node.x() - x) < within && Math.abs(node.z() - z) < within) found = i;
                    }
                }
            }
            return found;
        }

        /** Whether this course passes within so many blocks of a place. */
        boolean comes(int x, int z, double reach) {
            if (x < minX - reach || x > maxX + reach || z < minZ - reach || z > maxZ + reach) return false;
            for (Node node : nodes) if (Math.hypot(node.x() - x, node.z() - z) <= reach) return true;
            return false;
        }

        private static long lattice(int x, int z) {
            return WatercourseTerrain.key(Math.floorDiv(x, STEP), Math.floorDiv(z, STEP));
        }
    }

    private static final class Visit {
        final int x;
        final int z;
        final int ground;
        final int level;
        final double cost;
        final double length;
        final Visit parent;
        final OutletType outlet;
        final long order;
        /** Where the water lands in the cave, for a sinkhole. */
        int cave;

        Visit(int x, int z, int ground, int level, double cost, double length, Visit parent, OutletType outlet,
              long order) {
            this.x = x;
            this.z = z;
            this.ground = ground;
            this.level = level;
            this.cost = cost;
            this.length = length;
            this.parent = parent;
            this.outlet = outlet;
            this.order = order;
        }

        List<Node> path() {
            List<Node> path = new ArrayList<>();
            for (Visit visit = this; visit != null; visit = visit.parent) {
                path.add(new Node(visit.x, visit.z, visit.ground, visit.level));
            }
            Collections.reverse(path);
            return path;
        }
    }

    /** A small least-recently-used cache shared by world generation threads. Values are computed outside it. */
    /**
     * A bounded cache that works each value out once: a thread asking for a value another thread is still working out
     * waits for it instead of repeating the work. Values never depend on themselves, so the waits can't form a cycle.
     */
    static final class Lru<V> {
        private final LinkedHashMap<Long, Once<V>> map;

        Lru(int capacity) {
            map = new LinkedHashMap<>(capacity, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, Once<V>> eldest) {
                    return size() > capacity;
                }
            };
        }

        V get(long key, java.util.function.Supplier<V> compute) {
            Once<V> once;
            synchronized (this) {
                once = map.computeIfAbsent(key, ignored -> new Once<>());
            }
            return once.get(compute);
        }
    }

    private static final class Once<V> extends ReentrantLock implements ForkJoinPool.ManagedBlocker {
        private volatile V value;

        V get(java.util.function.Supplier<V> compute) {
            V known = value;
            if (known != null) return known;
            if (!tryLock()) {
                if (ForkJoinTask.getPool() == AHEAD) stepAside(this);
                else lock();
            }
            try {
                if (value == null) value = compute.get();
                return value;
            } finally {
                unlock();
            }
        }

        private static void stepAside(ForkJoinPool.ManagedBlocker lock) {
            try {
                ForkJoinPool.managedBlock(lock);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public boolean block() {
            if (!isHeldByCurrentThread()) lock();
            return true;
        }

        @Override
        public boolean isReleasable() {
            return isHeldByCurrentThread() || tryLock();
        }
    }
}
