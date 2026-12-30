package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import wherewaterfalls.UndergroundRiver.Beam;
import wherewaterfalls.UndergroundRiver.Drop;
import wherewaterfalls.UndergroundRiver.Fall;
import wherewaterfalls.UndergroundRiver.Hall;
import wherewaterfalls.UndergroundRiver.Outline;
import wherewaterfalls.UndergroundRiver.Rock;
import wherewaterfalls.UndergroundRiver.Spring;
import wherewaterfalls.UndergroundRiver.Strand;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Plans underground rivers from the terrain noise. Each cell holds at most one, wholly inside it, so a river depends
 * on nothing but its own cell and comes out the same whichever chunk asks first.
 *
 * <p>A river is drawn first: a spring or a crack it rises in, winding passages with rapids and islands, and one to four
 * free-form halls with falls and side streams, the last of which holds the lake it ends in. Several drawings are then
 * fitted under the land at different places and depths. The one that meets the most natural caves without hanging over
 * them is kept, provided a gallery can climb from it to dry land.
 *
 * <p>Where a watercourse of the surface drains into a cave through a sinkhole, the river rises right under it: its first
 * hall is drawn around the place where that water lands.
 */
final class UndergroundPlanner {
    static final int CELL = 512;
    /** Rivers stay this far inside their cell. */
    private static final int MARGIN = 16;
    private static final double CHANCE = 0.65;
    private static final int TRIES = 40;
    /** How many places that have room are compared, since looking for caves at each is slow. */
    private static final int COMPARED = 5;
    /** A place this good ends the search. */
    private static final double GOOD = 11;
    /** Furthest a hall reaches from its middle. */
    static final int MAX_HALL = 62;
    /** How much bigger than the usual the greatest falls are. */
    private static final double GREATEST = 2.5;
    /** The usual falls are no taller than this and, from the middle of the lip to its end, no wider. */
    private static final int USUAL_HEIGHT = 27;
    private static final double USUAL_HALF = 6.5;
    /** Rock left between the roof of a cavern and the land or sea floor above it. */
    static final int COVER = 12;
    /** Lowest water level above the bottom of the world. */
    private static final int LOWEST = 14;
    /** Spacing of the points along a river where the terrain is read. */
    private static final int SAMPLE = 12;
    /** Chunks kept clear of possible trial chambers and ancient cities, and the levels below which they matter. */
    private static final int STRUCTURE_CLEARANCE = 6;
    private static final int TRIAL_TOP = 10;
    private static final int CITY_TOP = -10;
    private static final int CITY_HEIGHT = -27;
    private static final long CELL_SALT = 0x556E646572576174L;
    private static final long RAPIDS_SALT = 0x52617069647353L;
    /** Points between two steps of rapids at the least, and the highest a gathered step gets. */
    private static final int LEAST_CALM = 9;
    private static final int HIGHEST_STEP = 8;
    /** Half the width of the smallest step. */
    private static final double LEAST_LIP = 1.9;
    private static final long INFLOW_SALT = 0x496E666C6F77696EL;
    /** How many drawings are tried around a sinkhole: most fail at once, by running out of the cell. */
    private static final int INFLOW_TRIES = 120;
    /** Lowest roof a hall may have over the place a watercourse lands in. */
    private static final int INFLOW_ROOM = 10;

    static final LongAdder PLANS = new LongAdder();
    static final LongAdder PLAN_NANOS = new LongAdder();
    /** The part of planning spent on surface courses near mouths and skylights. */
    static final LongAdder COURSE_NANOS = new LongAdder();
    static final LongAdder WAY_NANOS = new LongAdder();
    /** Places galleries were looked for, galleries drawn, those that came out, and those a surface course cut. */
    static final LongAdder SITES = new LongAdder();
    static final LongAdder DRAWN = new LongAdder();
    static final LongAdder OUT = new LongAdder();
    static final LongAdder CUT = new LongAdder();

    private final WatercourseTerrain.World world;
    private final List<Holder<StructureSet>> trials = new ArrayList<>();
    private final List<Holder<StructureSet>> cities = new ArrayList<>();
    private final Long2BooleanOpenHashMap trialsNear = new Long2BooleanOpenHashMap();
    private final Long2BooleanOpenHashMap citiesNear = new Long2BooleanOpenHashMap();
    private final Surface surface;
    private final WatercoursePlanner.Lru<Optional<UndergroundRiver>> rivers = new WatercoursePlanner.Lru<>(512);

    /** The land this planner's rivers are for. */
    private final Era era;

    private UndergroundPlanner(ServerLevel level, Era era, WatercoursePlanner courses) {
        this.era = era;
        world = WatercourseTerrain.World.of(level, era);
        // Where another mod draws the rivers, the mod's own falls are made later, but what they fall into comes with the land.
        surface = new Surface(courses, courses != null && era.shared ? era.own().rivers() : courses);
        if (level.structureManager().shouldGenerateStructures()) {
            var sets = level.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET);
            sets.get(BuiltinStructureSets.TRIAL_CHAMBERS).ifPresent(trials::add);
            sets.get(BuiltinStructureSets.ANCIENT_CITIES).ifPresent(cities::add);
        }
    }

    static UndergroundPlanner of(ServerLevel level) {
        return Era.of(level).caves();
    }

    /** Makes the shared planner of an era. */
    static UndergroundPlanner shared(ServerLevel level, Era era) {
        return new UndergroundPlanner(level, era, era.rivers());
    }

    Era era() {
        return era;
    }

    /** One that takes the surface for dry. */
    static UndergroundPlanner dry(ServerLevel level, Era era) {
        return new UndergroundPlanner(level, era, null);
    }

    /** A planner that has planned nothing yet, not even on the surface, or that takes the surface for dry, for the debug command. */
    static UndergroundPlanner detached(ServerLevel level, boolean courses) {
        return new UndergroundPlanner(level, Era.of(level), courses ? WatercoursePlanner.detached(level) : null);
    }

    /**
     * What the water on the surface leaves room for. The only place that knows about other water systems: the caverns
     * stay below everything it reports.
     */
    static final class Surface {
        static final int CLEARANCE = 6;
        /** A sea or lake a course ends in may be deeper than the course knows. */
        private static final int OUTLET_CLEARANCE = 16;
        /** Columns of rock left between a cavern and open water beside it. */
        private static final int BESIDE = 3;
        private final WatercoursePlanner planner;
        /** Knows the falls that come down into a cavern, and those a cavern leaves room for. */
        private final WatercoursePlanner falls;

        private Surface(WatercoursePlanner planner, WatercoursePlanner falls) {
            this.planner = planner;
            this.falls = falls;
        }

        /** The watercourses that drain into a cave within a cell, far enough from its edge for a hall around them. */
        List<UndergroundRiver.Inflow> inflows(int cellX, int cellZ) {
            if (planner == null) return List.of();
            int margin = MARGIN + 12;
            int x0 = cellX * CELL + margin;
            int z0 = cellZ * CELL + margin;
            int room = CELL - 2 * margin;
            long start = System.nanoTime();
            List<UndergroundRiver.Inflow> found = new ArrayList<>();
            // Wide holes first: they are there whatever else drains into this cell.
            for (ColossalFalls.Fall fall : pits(cellX, cellZ)) found.add(pit(fall));
            for (CircleFalls.Circle circle : circles(cellX, cellZ)) found.add(circle.inflow());
            for (WatercourseShape shape : falls.sinking(x0, z0, x0 + room, z0 + room)) {
                UndergroundRiver.Inflow inflow = new UndergroundRiver.Inflow(shape.sink,
                        shape.spiral != null ? shape.spiral.below : shape.level[shape.level.length - 1]);
                if (shape.spiral != null) found.addFirst(inflow);
                else found.add(inflow);
            }
            // Counted with what the galleries wait for, which then find these courses planned.
            long spent = System.nanoTime() - start;
            COURSE_NANOS.add(spent);
            WAY_NANOS.add(spent);
            return found;
        }

        /** The colossal falls that come down into the hall of a river of a cell. */
        List<ColossalFalls.Fall> pits(int cellX, int cellZ) {
            if (planner == null) return List.of();
            falls.foresee(cellX * CELL, cellZ * CELL, (cellX + 1) * CELL - 1, (cellZ + 1) * CELL - 1);
            return falls.colossals(cellX * CELL, cellZ * CELL, (cellX + 1) * CELL - 1, (cellZ + 1) * CELL - 1).stream()
                    .filter(fall -> fall.cave && Math.floorDiv(fall.site.x(), CELL) == cellX && Math.floorDiv(fall.site.z(), CELL) == cellZ)
                    .toList();
        }

        /** The circle falls over a cell. */
        List<CircleFalls.Circle> circles(int cellX, int cellZ) {
            if (planner == null) return List.of();
            return falls.circles(cellX * CELL, cellZ * CELL, (cellX + 1) * CELL - 1, (cellZ + 1) * CELL - 1);
        }

        /**
         * The highest block an underground river may open in each column of an area, indexed from its corner. The shaft
         * of the watercourse that feeds it is no hindrance, though the pool above still is.
         */
        int[][] limits(int x0, int z0, int size, UndergroundRiver.Inflow inflow) {
            int[][] limits = new int[size][size];
            for (int[] row : limits) java.util.Arrays.fill(row, Integer.MAX_VALUE);
            // One block more on every side, so rock also stands beside a sinkhole.
            List<WatercourseShape> shapes = falls.coursesTouching(x0 - 1, z0 - 1, x0 + size, z0 + size);
            if (inflow != null && inflow.lost() != null) shapes = inflow.lost().above(shapes);
            if (shapes.isEmpty()) return limits;
            WatercourseTerrain terrain = falls.terrain();
            for (int dx = -1; dx <= size; dx++) {
                for (int dz = -1; dz <= size; dz++) {
                    if (inflow != null && inflow.contains(x0 + dx, z0 + dz)) continue;
                    WatercourseFeature.Column above = WatercourseFeature.course(shapes, terrain, x0 + dx, z0 + dz);
                    int limit = limit(above);
                    // The hall opens into the hole of its own colossal fall, and only the lake above needs rock under it.
                    if (inflow != null && inflow.pit() != null && ColossalFalls.wall(above)
                            && inflow.pit().toHole(x0 + dx, z0 + dz) < 60 && !inflow.pit().carries(x0 + dx, z0 + dz)) {
                        limit = (int) Math.min(inflow.top(), Math.floor(above.top())) - CLEARANCE;
                    }
                    if (limit == Integer.MAX_VALUE) continue;
                    for (int nx = Math.max(0, dx - 1); nx <= Math.min(size - 1, dx + 1); nx++) {
                        for (int nz = Math.max(0, dz - 1); nz <= Math.min(size - 1, dz + 1); nz++) {
                            limits[nx][nz] = Math.min(limits[nx][nz], limit);
                        }
                    }
                }
            }
            return limits;
        }

        /**
         * Lowers the limits of a chunk and the ring around it under the open water another mod drew there. That water
         * can't be planned for, but it is in the land before any cavern is carved. What it comes to is kept with the
         * chunk, because a complete one no longer tells that water from what came later.
         */
        void giveWay(int[][] limits, ChunkPos chunk, UndergroundFeature.Neighbours neighbours) {
            if (planner == null || !planner.shared()) return;
            ChunkAccess own = neighbours.at(chunk.x(), chunk.z());
            if (own == null) return;
            int size = limits.length;
            List<Integer> kept = UndergroundFeature.DRAWN_WATER.get(own);
            if (kept == null) {
                if (own.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES)) return;
                kept = drawn(chunk, size, neighbours);
                if (kept.isEmpty()) return;
                UndergroundFeature.DRAWN_WATER.set(own, kept);
            }
            for (int i = 0; i < size * size; i++) {
                limits[i / size][i % size] = Math.min(limits[i / size][i % size], kept.get(i));
            }
        }

        /** The highest block a cavern may open in each column under and beside open water, or an empty list. */
        private static List<Integer> drawn(ChunkPos chunk, int size, UndergroundFeature.Neighbours neighbours) {
            int x0 = chunk.getMinBlockX() - (size - 16) / 2;
            int z0 = chunk.getMinBlockZ() - (size - 16) / 2;
            Integer[] limits = new Integer[size * size];
            java.util.Arrays.fill(limits, Integer.MAX_VALUE);
            boolean any = false;
            for (int dx = -BESIDE; dx < size + BESIDE; dx++) {
                for (int dz = -BESIDE; dz < size + BESIDE; dz++) {
                    int x = x0 + dx;
                    int z = z0 + dz;
                    ChunkAccess land = neighbours.at(x >> 4, z >> 4);
                    if (land == null) continue;
                    // These two heights stay as they were before any feature, whatever order the chunks come in.
                    int bed = land.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x & 15, z & 15);
                    if (land.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x & 15, z & 15) <= bed) continue;
                    any = true;
                    for (int nx = Math.max(0, dx - BESIDE); nx <= Math.min(size - 1, dx + BESIDE); nx++) {
                        for (int nz = Math.max(0, dz - BESIDE); nz <= Math.min(size - 1, dz + BESIDE); nz++) {
                            limits[nx * size + nz] = Math.min(limits[nx * size + nz], bed - CLEARANCE);
                        }
                    }
                }
            }
            return any ? List.of(limits) : List.of();
        }

        /** The same for a river, whose circle fall is there even for a planner that takes the surface for dry. */
        boolean crosses(List<int[]> spots, UndergroundRiver.Inflow inflow) {
            return inflow != null && inflow.circle() != null && inflow.circle().floods(spots) || crosses(spots);
        }

        /** Whether water on the surface needs the rock at any of these places, each an x, a z and a height. */
        boolean crosses(List<int[]> spots) {
            if (planner == null) return false;
            int lowX = Integer.MAX_VALUE;
            int lowZ = Integer.MAX_VALUE;
            int highX = Integer.MIN_VALUE;
            int highZ = Integer.MIN_VALUE;
            for (int[] spot : spots) {
                lowX = Math.min(lowX, spot[0]);
                lowZ = Math.min(lowZ, spot[1]);
                highX = Math.max(highX, spot[0]);
                highZ = Math.max(highZ, spot[1]);
            }
            long start = System.nanoTime();
            List<WatercourseShape> shapes = falls.coursesTouching(lowX - 2, lowZ - 2, highX + 2, highZ + 2);
            COURSE_NANOS.add(System.nanoTime() - start);
            if (shapes.isEmpty()) return false;
            WatercourseTerrain terrain = falls.terrain();
            for (int[] spot : spots) {
                if (limit(WatercourseFeature.course(shapes, terrain, spot[0], spot[1])) < spot[2]) return true;
            }
            return false;
        }

        /** Whether a watercourse drains into a cave within an area. */
        boolean drains(int x0, int z0, int x1, int z1) {
            return planner != null && (!falls.sinking(x0, z0, x1, z1).isEmpty() || !falls.circles(x0, z0, x1, z1).isEmpty());
        }

        /** Plans every course that touches an area, for the debug command. */
        void prepare(int x0, int z0, int x1, int z1) {
            planner.coursesTouching(x0, z0, x1, z1);
        }

        private static int limit(WatercourseFeature.Column column) {
            return switch (column.kind()) {
                case NONE -> Integer.MAX_VALUE;
                case WATER -> column.lowestWater() - 1 - CLEARANCE;
                // Further out a cut only ever stays well above the water.
                case BANK -> column.excess() > WatercourseShape.BANK ? Integer.MAX_VALUE
                        : (int) Math.min(column.level(), Math.floor(column.foot())) - CLEARANCE;
                case OUTLET -> column.level() - OUTLET_CLEARANCE;
            };
        }
    }

    Surface surface() {
        return surface;
    }

    /** Whether an underground river takes in the water of a watercourse. */
    private static boolean below(UndergroundRiver river, WatercourseShape shape) {
        WatercourseShape.Sink sink = mouth(shape);
        return sink != null && river.inflow != null && river.inflow.sink().x() == sink.x() && river.inflow.sink().z() == sink.z();
    }

    /** Where a watercourse comes down into a cavern, or null. */
    static WatercourseShape.Sink mouth(WatercourseShape shape) {
        if (shape.circle != null) return shape.circle.inflow().sink();
        if (shape.colossal != null && shape.colossal.cave) return pit(shape.colossal).sink();
        return shape.sink;
    }

    private static UndergroundRiver.Inflow pit(ColossalFalls.Fall fall) {
        return new UndergroundRiver.Inflow(new WatercourseShape.Sink(fall.site.x() + 0.5F, fall.site.z() + 0.5F,
                (float) fall.hole, fall.below), fall.crust, fall);
    }

    /** Whether a watercourse made in finished land stays clear of every cavern, gallery and skylight under it. */
    boolean clear(WatercourseShape shape, WatercourseTerrain terrain) {
        return clear(shape, terrain, 0);
    }

    /** @param thinner how much less rock than usual may be left over them, where they made room for it as it was planned */
    boolean clear(WatercourseShape shape, WatercourseTerrain terrain, int thinner) {
        for (int cx = shape.minX - 2 >> 4; cx <= shape.maxX + 2 >> 4; cx++) {
            for (int cz = shape.minZ - 2 >> 4; cz <= shape.maxZ + 2 >> 4; cz++) {
                UndergroundRiver river = at(cx << 4, cz << 4).orElse(null);
                // The hall it falls into was made for it.
                int[][] tops = river == null || below(river, shape) ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int top = tops[i >> 4][i & 15];
                    if (top != Integer.MIN_VALUE && Surface.limit(WatercourseFeature.course(List.of(shape), terrain,
                            (cx << 4) + (i >> 4), (cz << 4) + (i & 15))) < top - thinner) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    long seed() {
        return world.seed();
    }

    /** The lowest height water may stand at. */
    int bottom() {
        return world.heights().getMinY() + LOWEST;
    }

    /** The river of the cell a block lies in, if it has one. */
    Optional<UndergroundRiver> at(int x, int z) {
        return cell(Math.floorDiv(x, CELL), Math.floorDiv(z, CELL));
    }

    Optional<UndergroundRiver> cell(int cellX, int cellZ) {
        return rivers.get(WatercourseTerrain.key(cellX, cellZ), () -> timed(cellX, cellZ));
    }

    /** Works a cell out again without the cache, for the debug command. */
    Optional<UndergroundRiver> fresh(int cellX, int cellZ) {
        return plan(cellX, cellZ);
    }

    private Optional<UndergroundRiver> timed(int cellX, int cellZ) {
        long start = System.nanoTime();
        Optional<UndergroundRiver> river = plan(cellX, cellZ);
        PLANS.increment();
        PLAN_NANOS.add(System.nanoTime() - start);
        return river;
    }

    private Optional<UndergroundRiver> plan(int cellX, int cellZ) {
        // The cave of a long river has all the cells it comes into for itself.
        UndergroundRiver passing = surface.planner == null ? null : surface.planner.longCave(cellX, cellZ);
        if (passing != null) return Optional.of(passing);
        SplittableRandom random = new SplittableRandom(WatercoursePlanner.mix(world.seed() ^ CELL_SALT, cellX, cellZ));
        boolean wanted = random.nextDouble() < CHANCE * world.settings().common(Setting.CAVES, Setting.CAVES_COMMON);
        List<UndergroundRiver.Inflow> inflows = surface.inflows(cellX, cellZ);
        if (!wanted && inflows.isEmpty()) {
            return LavaFalls.wanted(world.seed(), world.settings().common(Setting.LAVA, Setting.LAVA_COMMON), cellX, cellZ) ? lava(cellX, cellZ) : Optional.empty();
        }
        WatercourseTerrain terrain = new WatercourseTerrain(world);
        var land = new UndergroundWays.Land(terrain, cellX * CELL, cellZ * CELL);
        if (land.none()) return Optional.empty();
        // Water that already falls into a cave here goes on as a river wherever one fits.
        for (UndergroundRiver.Inflow inflow : inflows) {
            var own = inflow(inflow);
            Optional<UndergroundRiver> fed = search(own, terrain, land, cellX, cellZ, inflow, false);
            if (fed.isPresent()) return fed;
            // There is one for certain where nothing on the surface is in the way of its galleries.
            if (inflow.circle() != null) return inflow.circle().river();
        }
        return wanted ? search(random, terrain, land, cellX, cellZ, null, false) : Optional.empty();
    }

    /** The river that fits under a circle fall, or none. */
    Optional<UndergroundRiver> under(UndergroundRiver.Inflow inflow) {
        int cellX = Math.floorDiv(block(inflow.sink().x()), CELL);
        int cellZ = Math.floorDiv(block(inflow.sink().z()), CELL);
        WatercourseTerrain terrain = new WatercourseTerrain(world);
        var land = new UndergroundWays.Land(terrain, cellX * CELL, cellZ * CELL);
        if (land.none()) return Optional.empty();
        return search(new SplittableRandom(WatercoursePlanner.mix(world.seed() ^ INFLOW_SALT, block(inflow.sink().x()),
                block(inflow.sink().z()))), terrain, land, cellX, cellZ, inflow, false);
    }

    /** Drawings tried for the cave of a long river, and halls and passages in one, at the most and at the least. */
    private static final int CHAIN_TRIES = 220;
    private static final long CHAIN_SALT = 0x4C6F6E6743617665L;
    private static final int MOST_LEGS = 11;
    private static final int LEAST_LEGS = 6;
    /** How often one hall of such a cave and the passages to it are drawn before the whole drawing is given up. */
    private static final int LEG_TRIES = 14;
    /** How far the passages before a hall usually come down. */
    private static final int STEPS_DOWN = 6;

    /**
     * The cave a long river runs on through once it has fallen into the ground: hall after hall with falls and lakes, over
     * several cells. It depends on that river alone, and those cells hold no river of their own.
     *
     * @param heading the way the river ran on the surface, which the cave roughly keeps to where the land lets it
     */
    Optional<UndergroundRiver> chain(UndergroundRiver.Inflow inflow, int squareX, int squareZ, double heading) {
        WatercourseTerrain terrain = new WatercourseTerrain(world);
        SplittableRandom random = inflow(inflow);
        int floor = inflow.sink().floor();
        int room = inflow.top() - COVER - floor;
        int deep = floor - world.heights().getMinY() - LOWEST;
        if (room < INFLOW_ROOM || deep < 20) return Optional.empty();
        int lowX = squareX * LongRivers.SQUARE + LongRivers.EDGE;
        int lowZ = squareZ * LongRivers.SQUARE + LongRivers.EDGE;
        int highX = lowX + LongRivers.SQUARE - 2 * LongRivers.EDGE;
        int highZ = lowZ + LongRivers.SQUARE - 2 * LongRivers.EDGE;
        for (int i = 0; i < CHAIN_TRIES; i++) {
            SplittableRandom own = random.split();
            double late = i / (double) CHAIN_TRIES;
            // The first drawings go on the way the river came. Later ones turn off further, and are shorter and less deep.
            double way = heading + (0.5 + 2.6 * Math.min(1, 2 * late)) * (2 * own.nextDouble() - 1);
            int legs = MOST_LEGS - (int) (late * (MOST_LEGS - LEAST_LEGS + 1)) - own.nextInt(2);
            Draft draft = new Draft(own, inflow, room, (int) (deep * (1 - 0.45 * late)), deep, way, Math.max(LEAST_LEGS, legs));
            if (draft.crossesItself()) continue;
            double[] landing = draft.landing();
            if (landing == null) continue;
            double x = inflow.sink().x() - landing[0];
            double z = inflow.sink().z() - landing[1];
            if (x + draft.minX < lowX || z + draft.minZ < lowZ || x + draft.maxX > highX || z + draft.maxZ > highZ
                    || !runs(draft, terrain, x, z, floor)) continue;
            Site site = new Site(draft, x, z, floor, 0, 0);
            UndergroundRiver river = draft.finish(site, terrain, world.seed(), Math.floorDiv(block(x), CELL), Math.floorDiv(block(z), CELL), inflow);
            return Optional.of(river);
        }
        return Optional.empty();
    }

    /** Such a cave with its ways in and all that lies in it, which takes about as long as the river itself. */
    UndergroundRiver furnished(UndergroundRiver chain) {
        WatercourseTerrain terrain = new WatercourseTerrain(world);
        UndergroundRiver river = opened(chain, terrain, new SplittableRandom(WatercoursePlanner.mix(chain.key ^ CHAIN_SALT, 0, 0)));
        river = HotSpringHalls.claim(SulfurFalls.claim(UndergroundTreasure.hide(river, terrain, this, world), terrain), terrain);
        return FrozenHalls.freeze(CaveRings.place(UndergroundFinds.place(UndergroundRooms.dig(CaveFalls.shape(river, terrain, this), terrain, this, world,
                chain.halls.size() - 1), terrain, this), terrain, this), terrain);
    }

    /** Whether the land leaves room for a drawing at a place, with nothing else built there. */
    private boolean runs(Draft draft, WatercourseTerrain terrain, double x, double z, int start) {
        if (start + draft.water < world.heights().getMinY() + LOWEST) return false;
        int size = draft.points.size();
        for (int i = 0; i < size; i += SAMPLE) {
            Point point = draft.points.get(i);
            if (blocked(terrain, block(x + point.x), block(z + point.z), start + point.level)) return false;
        }
        for (Hall hall : draft.halls) {
            for (int side = -1; side < 8; side++) {
                double angle = side * Math.PI / 4;
                double share = side < 0 ? 0 : side % 2 == 0 ? 0.5 : 0.9;
                double away = hall.rim().at(angle) * share;
                double hx = x + hall.x() + Math.cos(angle) * away;
                double hz = z + hall.z() + Math.sin(angle) * away;
                if (side % 2 != 0 && blocked(terrain, block(hx), block(hz), start + hall.pool())) return false;
                if (ground(terrain, hx, hz) - COVER < start + hall.roof(angle, share)) return false;
            }
        }
        for (int i = 0; i < size; i += SAMPLE) {
            Point point = draft.points.get(i);
            if (ground(terrain, x + point.x, z + point.z) - COVER < start + point.level + point.roof) return false;
        }
        return true;
    }

    /** Leads galleries out of the halls of a long cave, in each of the cells it crosses where the land has a place for one. */
    private UndergroundRiver opened(UndergroundRiver river, WatercourseTerrain terrain, SplittableRandom random) {
        List<UndergroundRiver.Way> ways = new ArrayList<>();
        List<UndergroundRiver.Shaft> shafts = new ArrayList<>();
        List<UndergroundRiver.Seep> seeps = new ArrayList<>();
        List<int[]> cells = river.halls.stream().map(hall -> new int[]{Math.floorDiv(block(hall.x()), CELL), Math.floorDiv(block(hall.z()), CELL)})
                .toList();
        for (int i = 0; i < cells.size(); i++) {
            int[] cell = cells.get(i);
            SplittableRandom own = random.split();
            if (cells.subList(0, i).stream().anyMatch(other -> java.util.Arrays.equals(other, cell))) continue;
            var land = new UndergroundWays.Land(terrain, cell[0] * CELL, cell[1] * CELL);
            if (land.none()) continue;
            for (var entrance : new UndergroundWays(river, terrain, this, own, land).galleries()) {
                ways.add(entrance.way());
                if (entrance.seep() != null) seeps.add(entrance.seep());
            }
        }
        return river.with(ways, shafts, seeps);
    }

    /** A river of lava, in a cell that no water of the surface drains into. */
    private Optional<UndergroundRiver> lava(int cellX, int cellZ) {
        WatercourseTerrain terrain = new WatercourseTerrain(world);
        var land = new UndergroundWays.Land(terrain, cellX * CELL, cellZ * CELL);
        if (land.none() || surface.drains(land.x0 - MARGIN, land.z0 - MARGIN, land.x0 + CELL + MARGIN, land.z0 + CELL + MARGIN)) {
            return Optional.empty();
        }
        return search(LavaFalls.random(world.seed(), cellX, cellZ).split(), terrain, land, cellX, cellZ, null, true);
    }

    /** Draws rivers until one fits under a cell's land, with its first hall around {@code inflow} unless that is null. */
    private Optional<UndergroundRiver> search(SplittableRandom random, WatercourseTerrain terrain,
                                              UndergroundWays.Land land, int cellX, int cellZ,
                                              UndergroundRiver.Inflow inflow, boolean lava) {
        int tries = lava ? LavaFalls.TRIES : inflow == null ? TRIES : INFLOW_TRIES;
        int bottom = world.heights().getMinY() + LOWEST;
        int room = inflow == null ? 0 : inflow.top() - COVER - inflow.sink().floor();
        if (inflow != null && room < INFLOW_ROOM) return Optional.empty();
        List<Site> sites = new ArrayList<>();
        UndergroundRiver sealed = null;
        // Settled for the whole cell: drawn anew for every try, the great falls would lose to small ones that fit easily.
        double size = 1 + (greatest() - 1) * random.nextDouble();
        int deep = inflow == null ? land.highest() - COVER - bottom : inflow.sink().floor() - bottom + 20;
        if (lava) deep = Math.min(deep, LavaFalls.HIGHEST + LavaFalls.HEADROOM - bottom);
        for (int i = 0; i < tries; i++) {
            SplittableRandom own = random.split();
            // Later tries draw shorter and lower rivers, which fit under low land.
            double ease = Math.max(0, i - 8) / (double) tries;
            // Under a colossal fall there is always at least the hall it falls into, with its lake.
            ColossalFalls.Fall pit = inflow == null ? null : inflow.pit();
            boolean alone = pit != null && i >= tries - 12;
            Draft draft = new Draft(own, alone ? 0 : i < tries / 2 ? 2 + own.nextInt(3) : 1 + own.nextInt(3),
                    1 + (size - 1) * (1 - 0.5 * ease), (int) (deep * (1 - 0.5 * ease)), room, lava, inflow);
            Site site = fit(draft, terrain, own, land, inflow);
            if (site != null) sites.add(site);
            if (sites.isEmpty() || site != null && sites.size() < COMPARED && site.score < GOOD && i < tries - 1
                    || site == null && i < tries - 1) {
                continue;
            }
            // A river nobody can walk to is left out: another place may have dry land to come out on.
            sites.sort(java.util.Comparator.comparingDouble(one -> -one.score));
            for (Site one : sites) {
                SITES.increment();
                UndergroundRiver river = one.draft.finish(one, terrain, world.seed(), cellX, cellZ, inflow);
                if (lava && !LavaFalls.dry(river, terrain, world)) continue;
                // Below a spiral the shaft itself is the way in.
                if (sealed == null && inflow != null && inflow.sink().throat() != null) sealed = river;
                var ways = new UndergroundWays(river, terrain, this, random.split(), land);
                long start = System.nanoTime();
                var galleries = ways.galleries();
                WAY_NANOS.add(System.nanoTime() - start);
                if (!galleries.isEmpty() || pit != null) {
                    UndergroundRiver open = river.with(galleries.stream().map(UndergroundWays.Entrance::way).toList(),
                            ways.skylights(), galleries.stream().map(UndergroundWays.Entrance::seep)
                                    .filter(java.util.Objects::nonNull).toList());
                    if (inflow != null && inflow.circle() != null) {
                        return Optional.of(UndergroundFinds.place(UndergroundRooms.dig(CaveFalls.shape(UndergroundTreasure.hide(open, terrain, this, world),
                                terrain, this), terrain, this, world, -1), terrain, this));
                    }
                    UndergroundRiver whole = HotSpringHalls.claim(SulfurFalls.claim(
                            UndergroundTreasure.hide(open, terrain, this, world), terrain), terrain);
                    return Optional.of(FrozenHalls.freeze(CaveRings.place(UndergroundFinds.place(UndergroundRooms.dig(CaveFalls.shape(whole, terrain, this),
                            terrain, this, world, -1), terrain, this), terrain, this), terrain));
                }
            }
            sites.clear();
        }
        return Optional.ofNullable(sealed);
    }

    /** How many times its least size a hall may have. */
    private double greatest() {
        return 1 + (GREATEST - 1) * (world.settings().share(Setting.HALLS_SIZE) - 0.4) / 0.6;
    }

    /** Whether the land leaves room below for a river that takes in water from above. {@link #search} then finds one too. */
    boolean takes(UndergroundRiver.Inflow inflow) {
        int cellX = Math.floorDiv(block(inflow.sink().x()), CELL);
        int cellZ = Math.floorDiv(block(inflow.sink().z()), CELL);
        WatercourseTerrain terrain = new WatercourseTerrain(world);
        var land = new UndergroundWays.Land(terrain, cellX * CELL, cellZ * CELL);
        if (land.none()) return false;
        SplittableRandom random = inflow(inflow);
        int bottom = world.heights().getMinY() + LOWEST;
        int room = inflow.top() - COVER - inflow.sink().floor();
        if (room < INFLOW_ROOM) return false;
        double size = 1 + (greatest() - 1) * random.nextDouble();
        int deep = inflow.sink().floor() - bottom + 20;
        for (int i = 0; i < INFLOW_TRIES; i++) {
            SplittableRandom own = random.split();
            double ease = Math.max(0, i - 8) / (double) INFLOW_TRIES;
            Draft draft = new Draft(own, i < INFLOW_TRIES / 2 ? 2 + own.nextInt(3) : 1 + own.nextInt(3),
                    1 + (size - 1) * (1 - 0.5 * ease), (int) (deep * (1 - 0.5 * ease)), room, false, inflow);
            if (fit(draft, terrain, own, land, inflow) != null) return true;
        }
        return false;
    }

    private SplittableRandom inflow(UndergroundRiver.Inflow inflow) {
        return new SplittableRandom(WatercoursePlanner.mix(world.seed() ^ INFLOW_SALT, block(inflow.sink().x()), block(inflow.sink().z())));
    }

    /** A drawing placed in the world: where its first point lies, the level it starts at and how well it fits. */
    private record Site(Draft draft, double x, double z, int start, double score, int contacts) {}

    private Site fit(Draft draft, WatercourseTerrain terrain, SplittableRandom random, UndergroundWays.Land land,
                     UndergroundRiver.Inflow inflow) {
        double spanX = draft.maxX - draft.minX;
        double spanZ = draft.maxZ - draft.minZ;
        double room = CELL - 2 * MARGIN;
        if (spanX > room || spanZ > room || draft.crossesItself()) return null;
        double x = land.x0 + MARGIN - draft.minX + random.nextDouble() * (room - spanX);
        double z = land.z0 + MARGIN - draft.minZ + random.nextDouble() * (room - spanZ);
        if (inflow != null) {
            double[] landing = draft.landing();
            if (landing == null) return null;
            x = inflow.sink().x() - landing[0];
            z = inflow.sink().z() - landing[1];
            if (x + draft.minX < land.x0 + MARGIN || x + draft.maxX > land.x0 + CELL - MARGIN
                    || z + draft.minZ < land.z0 + MARGIN || z + draft.maxZ > land.z0 + CELL - MARGIN) {
                return null;
            }
        }

        boolean reachable = false;
        for (Hall hall : draft.halls) reachable |= land.towards(x + hall.x(), z + hall.z(), 0, Math.PI);
        if (!reachable && (inflow == null || inflow.pit() == null)) return null;
        int lowest = world.heights().getMinY() + LOWEST - draft.water;
        if (inflow != null) {
            // Its lake lies where the water lands.
            if (inflow.sink().floor() < lowest) return null;
            lowest = inflow.sink().floor();
        }
        int highest = draft.lava ? LavaFalls.HIGHEST : Integer.MAX_VALUE;
        if (highest < lowest) return null;
        int size = draft.points.size();
        // The middles of the halls first: they need the most room, so most places fail there after a few readings.
        for (int side = -1; side < 8; side++) {
            for (Hall hall : draft.halls) {
                double angle = side * Math.PI / 4;
                double away = side < 0 ? 0 : hall.rim().at(angle) * 0.7;
                int ground = ground(terrain, x + hall.x() + Math.cos(angle) * away,
                        z + hall.z() + Math.sin(angle) * away);
                highest = Math.min(highest, ground - COVER - hall.roof(angle, side < 0 ? 0 : 0.7));
                if (highest < lowest) return null;
            }
        }
        // Wide halls pass under more land than those few places show.
        for (Hall hall : draft.halls) {
            if (hall.rim().reach() < 34) continue;
            for (int side = 0; side < 16; side++) {
                double angle = (side + 0.5) * Math.PI / 8;
                double share = side % 2 == 0 ? 0.4 : 0.9;
                double away = hall.rim().at(angle) * share;
                int ground = ground(terrain, x + hall.x() + Math.cos(angle) * away,
                        z + hall.z() + Math.sin(angle) * away);
                highest = Math.min(highest, ground - COVER - hall.roof(angle, share));
                if (highest < lowest) return null;
            }
        }
        for (int i = 0; i < size; i += SAMPLE) {
            Point point = draft.points.get(i);
            int ground = ground(terrain, x + point.x, z + point.z);
            highest = Math.min(highest, ground - COVER - (point.level + point.roof));
            if (highest < lowest) return null;
        }
        // Halfway up on average, a little more often near the top where players start to dig.
        int start = inflow != null ? lowest
                : lowest + (int) (Math.sqrt(random.nextDouble()) * (highest - lowest));

        for (int i = 0; i < size; i += SAMPLE) {
            Point point = draft.points.get(i);
            if (blocked(terrain, block(x + point.x), block(z + point.z), start + point.level)) return null;
        }
        for (Hall hall : draft.halls) {
            if (hall.rim().reach() < 34) continue;
            for (int side = 0; side < 4; side++) {
                double angle = side * Math.PI / 2;
                double away = hall.rim().at(angle);
                if (blocked(terrain, block(x + hall.x() + Math.cos(angle) * away),
                        block(z + hall.z() + Math.sin(angle) * away), start + hall.pool())) {
                    return null;
                }
            }
        }

        int contacts = 0;
        double score = 0;
        for (int i = 0; i < size; i += 2 * SAMPLE) {
            Point point = draft.points.get(i);
            int px = block(x + point.x);
            int pz = block(z + point.z);
            int level = start + point.level;
            NoiseColumn column = world.generator().getBaseColumn(px, pz, world.heights(), world.random());
            if (air(column, level + 2)) contacts++;
            // A river hanging over a cave would need a dam under it, and a flooded cave leaves walls in the way.
            if (air(column, level - 6)) score -= 1.2;
            if (flooded(column, level + 2)) score -= 1.2;
        }
        for (Hall hall : draft.halls) {
            for (int side = 0; side < 4; side++) {
                double angle = side * Math.PI / 2 + 0.4;
                double away = hall.rim().at(angle) * 0.9;
                NoiseColumn column = world.generator().getBaseColumn(block(x + hall.x() + Math.cos(angle) * away),
                        block(z + hall.z() + Math.sin(angle) * away), world.heights(), world.random());
                if (air(column, start + hall.pool() + 3)) contacts++;
                if (flooded(column, start + hall.pool() + 3)) score -= 0.5;
            }
            // Longer rivers with a tall fall are worth looking for, and so are places that suit how a hall was drawn.
            if (hall.drop() >= 0) score += 0.8 + draft.drops.get(hall.drop()).height() * 0.04;
            if (theme(hall, terrain, x, start, z, random.split()) != hall.theme()) score -= 1;
        }
        // One way in is worth a lot, more are welcome, but a hall that is mostly cave already loses its shape.
        score += Math.min(contacts, 4) + (contacts > 0 ? 3 : 0) - Math.max(0, contacts - 8) * 0.5;
        return new Site(draft, x, z, start, score, contacts);
    }

    /** The theme a hall gets where it lies: the one it was drawn for if the place allows it. */
    private static UndergroundTheme theme(Hall hall, WatercourseTerrain terrain, double x, int start, double z,
                                          SplittableRandom random) {
        int bx = block(x + hall.x());
        int bz = block(z + hall.z());
        int pool = start + hall.pool();
        int ground = terrain.floor(bx, bz);
        UndergroundTheme theme = UndergroundTheme.choose(random, hall.theme(), terrain.biome(bx, pool + 4, bz),
                terrain.biome(bx, ground, bz), new BlockPos(bx, ground, bz), terrain.seaLevel(), pool);
        return theme == UndergroundTheme.ICE && !terrain.settings().on(Setting.ICE) ? UndergroundTheme.CRYSTAL : theme;
    }

    /** The height of the ground, read on a lattice so that attempts at the same cell share what they read. */
    static int ground(WatercourseTerrain terrain, double x, double z) {
        return terrain.floor(Math.floorDiv(block(x) + 4, 8) * 8, Math.floorDiv(block(z) + 4, 8) * 8);
    }

    boolean blocked(WatercourseTerrain terrain, int x, int z, int level) {
        if (level < TRIAL_TOP && near(trials, x, z)) return true;
        return level < CITY_TOP && near(cities, x, z) && terrain.biome(x, CITY_HEIGHT, z).is(Biomes.DEEP_DARK);
    }

    /** Whether a structure may lie near a chunk. Each answer looks at 169 chunks, so they are kept. */
    private boolean near(List<Holder<StructureSet>> sets, int x, int z) {
        if (sets.isEmpty()) return false;
        long key = WatercourseTerrain.key(x >> 4, z >> 4);
        var known = sets == trials ? trialsNear : citiesNear;
        synchronized (known) {
            if (known.containsKey(key)) return known.get(key);
        }
        boolean near = false;
        for (Holder<StructureSet> set : sets) {
            near |= world.structures().hasStructureChunkInRange(set, x >> 4, z >> 4, STRUCTURE_CLEARANCE);
        }
        synchronized (known) {
            if (known.size() > 65536) known.clear();
            known.put(key, near);
        }
        return near;
    }

    private static boolean air(NoiseColumn column, int y) {
        BlockState state = column.getBlock(y);
        // Some versions leave the world's default rock out of the column.
        return state != null && state.isAir();
    }

    private static boolean flooded(NoiseColumn column, int y) {
        BlockState state = column.getBlock(y);
        return state != null && !state.getFluidState().isEmpty();
    }

    private static int block(double value) {
        return (int) Math.floor(value);
    }

    /** A point of a drawing, relative to its first point and its starting level. */
    private static final class Point {
        double x;
        double z;
        double heading;
        int level;
        double half;
        double wall;
        int roof;
        int depth;
        double isle;
        double rough;
        int hall;
    }

    /**
     * A river drawn from the random numbers alone, before it has a place in the world. Each hall is drawn for a theme,
     * which leans its shape one way: ice cracks into crevasses, limestone builds terraces, crystal grows geodes.
     */
    private static final class Draft {
        final List<Point> points = new ArrayList<>();
        final List<Strand> strands = new ArrayList<>();
        final List<Drop> drops = new ArrayList<>();
        final List<Hall> halls = new ArrayList<>();
        /** For each hall, the first and last point of the river itself inside it. */
        private final List<int[]> spans = new ArrayList<>();
        private final SplittableRandom random;
        final boolean lava;
        /** The wide hole of a spiral over the first hall, or the colossal fall that comes down into it, or null. */
        private final WatercourseShape.Sink hole;
        private final ColossalFalls.Fall pit;
        private final CircleFalls.Circle circle;
        double minX;
        double minZ;
        double maxX;
        double maxZ;
        int water;
        private double x;
        private double z;
        private double heading;

        /**
         * @param falls how many great falls are wanted; fewer are drawn where they would go too deep
         * @param size  how much bigger than usual one of them is, with the others anywhere between
         * @param deep  how many blocks lie between the lowest water and the highest roof the land allows
         * @param room  how high the first hall may be at most, for a watercourse to fall into it, or 0 without one
         * @param lava  whether it is a river of lava
         * @param inflow the watercourse that comes down into its first hall, or null
         */
        Draft(SplittableRandom random, int falls, double size, int deep, int room, boolean lava, UndergroundRiver.Inflow inflow) {
            this.random = random;
            hole = inflow == null || inflow.sink().throat() == null ? null : inflow.sink();
            pit = inflow == null ? null : inflow.pit();
            circle = inflow == null ? null : inflow.circle();
            this.lava = lava;
            double[] sizes = new double[falls];
            int[] heights = new int[falls];
            int greatest = random.nextInt(Math.max(1, falls));
            // Room for the roof of the first hall and for the small steps between the falls.
            int left = Math.max(7, deep - 26);
            for (int i = 0; i < falls; i++) {
                // The greatest first, so the others take what it leaves.
                int fall = i == 0 ? greatest : i <= greatest ? i - 1 : i;
                sizes[fall] = i == 0 ? size : between(1, size);
                heights[fall] = Math.min(left, (int) (height(i == 0 ? 0.8 : 1.4) * sizes[fall]));
                if (heights[fall] < 7) heights[fall] = 0;
                left -= heights[fall] == 0 ? 0 : heights[fall] + 3;
            }
            // Under some circles lies one great lake and nothing else.
            boolean alone = circle != null && circle.site.form() == CircleFalls.Form.LAKE;
            if (alone) java.util.Arrays.fill(heights, 0);
            int last = falls - 1;
            while (last >= 0 && heights[last] == 0) last--;
            heading = random.nextDouble() * Math.PI * 2;
            UndergroundTheme mood = mood(null);
            if (pit != null) {
                heading = pit.site.out() + between(-0.9, 0.9);
                pitHall(mood, room, last < 0);
            } else if (circle != null) circleHall(mood, room, last < 0);
            else if (room > 0) landingHall(mood, room);
            else if (random.nextDouble() < 0.65) springHall(mood);
            else fissure(mood);
            int side = random.nextBoolean() ? 1 : -1;
            Fall before = null;
            for (int i = 0; i <= last; i++) {
                if (heights[i] == 0) continue;
                if (random.nextDouble() < 0.7) mood = mood(mood);
                passage(side, mood, 1 + (sizes[i] - 1) * 0.5);
                // Mostly winding from side to side, so a river crosses the land instead of curling up.
                if (random.nextDouble() < 0.75) side = -side;
                Fall fall;
                do fall = Fall.values()[random.nextInt(Fall.DRAWN)]; while (fall == before);
                before = fall;
                fallHall(fall, mood, i == last, heights[i], sizes[i]);
            }
            // Nobody could swim through a siphon of lava.
            if (!lava && random.nextDouble() < 0.35) siphon(mood);
            strands.add(new Strand(0, points.size() - 1, false));
            int main = points.size();
            for (int i = 0; i < halls.size(); i++) sideStreams(i, main);
            for (Point point : points) bound(point.x, point.z, point.wall + UndergroundRiver.SHELL + 2);
            for (Hall hall : halls) bound(hall.x(), hall.z(), hall.rim().reach() + UndergroundRiver.SHELL + 2);
        }

        /**
         * The drawing of a cave that runs on over several cells.
         *
         * @param deep how far it comes down, about
         * @param most how far it may come down
         * @param way  where it heads for as a whole
         * @param legs how many halls follow the one the water falls into
         */
        Draft(SplittableRandom random, UndergroundRiver.Inflow inflow, int room, int deep, int most, double way, int legs) {
            int lowest = water - most;
            this.random = random;
            hole = inflow.sink();
            pit = null;
            circle = null;
            lava = false;
            heading = way + between(-0.4, 0.4);
            UndergroundTheme mood = mood(null);
            landingHall(mood, room);
            // About every third hall holds a lake and no fall. One fall is much greater than the others.
            boolean[] falls = new boolean[legs];
            for (int i = 0; i < legs; i++) falls[i] = i % 3 != 1 ^ random.nextDouble() < 0.15;
            int greatest = random.nextInt(legs);
            falls[greatest] = true;
            double[] shares = new double[legs];
            double sum = 0;
            for (int i = 0; i < legs; i++) if (falls[i]) sum += shares[i] = i == greatest ? 2.4 : between(0.5, 1.3);
            int bottom = water - deep + STEPS_DOWN;
            // The passages between the halls come down by small steps of their own.
            double left = Math.max(0, deep - STEPS_DOWN * (legs + 1)) / sum;
            Fall before = null;
            for (int i = 0; i < legs; i++) {
                if (random.nextDouble() < 0.75) mood = mood(mood);
                int height = falls[i] ? (int) Math.clamp(shares[i] * left, 6, 46) : 0;
                double size = height > USUAL_HEIGHT ? 1.5 : between(1, 1.4);
                height = Math.min(height, water - bottom);
                Fall fall = null;
                if (height >= 5) do fall = Fall.values()[random.nextInt(Fall.DRAWN)]; while (fall == before);
                if (fall != null) before = fall;
                // A stretch that would run into what is drawn already, or too deep, is drawn anew.
                Mark mark = new Mark(points.size(), drops.size(), halls.size(), water, x, z, heading);
                for (int n = 0; n < LEG_TRIES; n++) {
                    back(mark);
                    int parts = 1 + random.nextInt(3);
                    for (int part = 0; part < parts; part++) {
                        double off = Math.IEEEremainder(way - heading, 2 * Math.PI);
                        int side = Math.abs(off) < 0.3 ? random.nextBoolean() ? 1 : -1 : off > 0 ? 1 : -1;
                        passage(side, mood, 1 + (size - 1) * 0.5);
                    }
                    if (fall == null) lakeHall(mood, i == legs - 1);
                    else fallHall(fall, mood, i == legs - 1, height, size);
                    if (water >= lowest && !crosses(mark)) break;
                }
            }
            Mark mark = new Mark(points.size(), drops.size(), halls.size(), water, x, z, heading);
            if (random.nextDouble() < 0.35) {
                siphon(mood);
                if (water < lowest || crosses(mark)) back(mark);
            }
            strands.add(new Strand(0, points.size() - 1, false));
            int main = points.size();
            for (int i = 0; i < halls.size(); i++) sideStreams(i, main);
            for (Point point : points) bound(point.x, point.z, point.wall + UndergroundRiver.SHELL + 2);
            for (Hall hall : halls) bound(hall.x(), hall.z(), hall.rim().reach() + UndergroundRiver.SHELL + 2);
        }

        /** How far a drawing had come. */
        private record Mark(int points, int drops, int halls, int water, double x, double z, double heading) {}

        /** Takes back everything drawn since. */
        private void back(Mark mark) {
            points.subList(mark.points, points.size()).clear();
            drops.subList(mark.drops, drops.size()).clear();
            halls.subList(mark.halls, halls.size()).clear();
            spans.subList(mark.halls, spans.size()).clear();
            water = mark.water;
            x = mark.x;
            z = mark.z;
            heading = mark.heading;
        }

        /** Whether anything drawn since comes too close to the rest, by the same distances as {@link #crossesItself}. */
        private boolean crosses(Mark mark) {
            int size = points.size();
            for (int j = mark.points - mark.points % 4 + 2; j < size; j += 4) {
                Point b = points.get(j);
                for (int i = 0; i <= j - 50; i += 4) {
                    Point a = points.get(i);
                    if (Math.hypot(a.x - b.x, a.z - b.z) < Math.max(26, a.wall + b.wall + 10)) return true;
                }
            }
            for (int h = 0; h < halls.size(); h++) {
                Hall hall = halls.get(h);
                for (int i = h < mark.halls ? mark.points / 4 * 4 : 0; i < size; i += 4) {
                    if (i > spans.get(h)[0] - 26 && i < spans.get(h)[1] + 26) continue;
                    if (Math.hypot(points.get(i).x - hall.x(), points.get(i).z - hall.z())
                            < hall.rim().reach() + Math.max(8, points.get(i).wall)) return true;
                }
                for (int k = Math.max(h + 1, mark.halls); k < halls.size(); k++) {
                    Hall other = halls.get(k);
                    double needed = (hall.rim().reach() + other.rim().reach()) * 0.9 + 6;
                    if (Math.hypot(hall.x() - other.x(), hall.z() - other.z()) < needed) return true;
                }
            }
            return false;
        }

        /** A hall whose floor is mostly one lake, which the river runs into and out of again. */
        private void lakeHall(UndergroundTheme mood, boolean end) {
            int from = points.size() - 1;
            Hall hall = hall(mood, between(17, 36), between(0.55, 0.85), between(-0.6, 0.6), 4 + random.nextInt(9), -1);
            through(hall, from, end);
        }

        /** The height of a fall of the usual size; the larger {@code low} is, the more often it is a low one. */
        private int height(double low) {
            int height = 7 + (int) (Math.pow(random.nextDouble(), low) * (USUAL_HEIGHT - 7));
            // Now and then a very deep one.
            return random.nextDouble() < 0.12 ? height + 8 + random.nextInt(10) : height;
        }

        private double between(double low, double high) {
            return low + random.nextDouble() * (high - low);
        }

        /** How many of the themes halls are drawn for: the first five. */
        private static final int DRAWN = 5;

        private UndergroundTheme mood(UndergroundTheme last) {
            if (lava) return UndergroundTheme.LAVA;
            UndergroundTheme[] moods = UndergroundTheme.values();
            UndergroundTheme mood;
            // The later themes take over finished halls, so the draws for all others stay as they were.
            do mood = moods[random.nextInt(DRAWN)]; while (mood == last);
            return mood;
        }

        private void bound(double px, double pz, double reach) {
            minX = Math.min(minX, px - reach);
            minZ = Math.min(minZ, pz - reach);
            maxX = Math.max(maxX, px + reach);
            maxZ = Math.max(maxZ, pz + reach);
        }

        /** Moves one block on and notes what the river is like there. */
        private Point point(double half, double wall, int roof, int depth, double turn) {
            heading += turn;
            if (!points.isEmpty()) {
                x += Math.cos(heading);
                z += Math.sin(heading);
            }
            Point point = new Point();
            point.x = x;
            point.z = z;
            point.heading = heading;
            point.level = water;
            point.half = half;
            point.wall = wall;
            point.roof = roof;
            point.depth = depth;
            point.hall = -1;
            points.add(point);
            return point;
        }

        // --- halls

        private Outline outline(double radius, UndergroundTheme mood) {
            double stretch = switch (mood) {
                case ICE -> between(1.35, 1.75);
                case DEEP -> between(1.0, 1.45);
                case CRYSTAL -> between(1.0, 1.15);
                case LAVA -> between(1.05, 1.65);
                default -> between(1.0, 1.35);
            };
            double facet = mood == UndergroundTheme.CRYSTAL ? between(0.05, 0.11)
                    : mood == UndergroundTheme.LAVA ? between(0, 0.08) : 0;
            double two = between(0, 0.16);
            double three = between(0, mood == UndergroundTheme.CRYSTAL ? 0.06 : 0.2);
            radius = Math.min(radius, MAX_HALL / (stretch * (1 + two + three + facet)));
            return new Outline(radius, stretch, between(0, Math.PI), two, between(0, 6.28), three, between(0, 6.28),
                    facet, between(0, 6.28));
        }

        /**
         * Draws a hall whose wall the river comes through at the current place, {@code inside} of the way from the
         * wall to the middle, with the middle off to one side by {@code swing}.
         */
        private Hall hall(UndergroundTheme mood, double radius, double inside, double swing, int above, int drop) {
            Outline rim = outline(radius, mood);
            double way = heading + swing;
            // The way back from the middle to where the river enters.
            double depth = rim.at(way + Math.PI) * inside;
            // Beside lava there has to be more dry ground to walk on.
            double share = mood == UndergroundTheme.LAVA ? between(0.42, 0.64) : between(0.5, 0.78);
            Outline lake = new Outline(rim.radius() * share, rim.stretch() * between(0.88, 1.08),
                    rim.axis() + between(-0.4, 0.4), between(0, 0.14), between(0, 6.28), between(0, 0.16),
                    between(0, 6.28), 0, 0);
            double sharp = switch (mood) {
                case ICE -> between(0.22, 0.34);
                case LUSH -> between(0.3, 0.5);
                case DEEP -> between(0.25, 0.7);
                case CRYSTAL -> between(0.4, 0.5);
                case LIMESTONE -> between(0.35, 0.75);
                case SULFUR, HOT_SPRING -> between(0.35, 0.7);
                case LAVA -> between(0.3, 0.8);
            };
            // Over the lake it stands on, however far down the river that is; some halls soar well above their falls.
            int top = water + above + above / 7 + (random.nextDouble() < 0.5 ? random.nextInt(6 + above / 3) : 0)
                    + switch (mood) {
                case ICE -> 11 + random.nextInt(8);
                case LUSH -> 9 + random.nextInt(9);
                case LAVA -> 10 + random.nextInt(12);
                default -> 7 + random.nextInt(7);
            };
            int terraces = random.nextDouble() < (mood == UndergroundTheme.LIMESTONE ? 0.6
                    : mood == UndergroundTheme.CRYSTAL ? 0.1 : 0.2) ? 2 + random.nextInt(3) : 0;
            return new Hall(x + Math.cos(way) * depth, z + Math.sin(way) * depth, rim, lake, water, top,
                    between(0, 0.35), between(0, 6.28), sharp, terraces, between(0, 6.28),
                    random.nextDouble() < 0.4, drop, mood);
        }

        /** Runs the river on through a hall until it leaves by the far wall, or stops in the lake. */
        private void through(Hall hall, int from, boolean end) {
            int index = halls.size();
            halls.add(hall);
            double bend = between(-1, 1) * (end ? 0 : 0.022);
            int length = 0;
            while (length < 160) {
                double dx = x - hall.x();
                double dz = z - hall.z();
                double away = Math.hypot(dx, dz) / hall.rim().at(Math.atan2(dz, dx));
                boolean ahead = dx * Math.cos(heading) + dz * Math.sin(heading) > 0;
                if (ahead && away > (end ? 0.35 : 1.02)) break;
                Point point = point(2.3, 4.6, 6, 2, length < 4 ? 0 : bend);
                point.hall = index;
                length++;
            }
            spans.add(new int[]{from, points.size() - 1});
        }

        private void springHall(UndergroundTheme mood) {
            Hall hall = hall(mood, between(9, 15), between(0.1, 0.4), between(-0.8, 0.8), 3, -1);
            through(hall, 0, false);
        }

        /** The hall a watercourse of the surface falls into, wider and higher than where a river merely rises. */
        private void landingHall(UndergroundTheme mood, int room) {
            double radius = hole == null ? between(12, 21) : hole.throat().lake() ? between(30, 46) : between(19, 26);
            Hall hall = hall(mood, radius, between(0.1, 0.5), between(-0.8, 0.8), 4 + random.nextInt(14), -1);
            // The roof rises above its middle on one side.
            int most = (int) (room / (1 + hall.tilt() * 0.4));
            if (hall.top() > most) hall = hall.topped(Math.max(INFLOW_ROOM - 2, most - random.nextInt(4)));
            through(hall, 0, false);
        }

        /**
         * The huge hall under the hole of a colossal fall. Its middle lies a little in front of the hole's, so that most
         * of it is seen from the foot of the fall.
         */
        private void pitHall(UndergroundTheme mood, int room, boolean end) {
            double stretch = between(1, 1.12);
            double two = between(0, 0.09);
            double three = between(0, 0.09);
            double radius = Math.min(between(42, 56), MAX_HALL / (stretch * (1 + two + three)));
            Outline rim = new Outline(radius, stretch, between(0, Math.PI), two, between(0, 6.28), three, between(0, 6.28), 0, 0);
            Outline lake = new Outline(radius * between(0.62, 0.8), stretch * between(0.9, 1.08), rim.axis() + between(-0.4, 0.4),
                    between(0, 0.14), between(0, 6.28), between(0, 0.16), between(0, 6.28), 0, 0);
            Hall hall = new Hall(x, z, rim, lake, water, room - random.nextInt(4), 0, 0, between(0.24, 0.42),
                    0, 0, false, -1, mood);
            through(hall, 0, end);
        }

        /** The hall under a circle fall: a lake wider than the hole, and more or less shore around it. */
        private void circleHall(UndergroundTheme mood, int room, boolean end) {
            CircleFalls.Form form = circle.site.form();
            double hole = circle.reach();
            double radius = hole + switch (form) {
                case LAKE -> between(17, 32);
                case RIVER -> between(11, 21);
                case CENOTE -> between(7, 12);
            };
            double two = between(0, form == CircleFalls.Form.CENOTE ? 0.04 : 0.09);
            double three = between(0, form == CircleFalls.Form.CENOTE ? 0.05 : 0.1);
            double stretch = between(1, form == CircleFalls.Form.CENOTE ? 1.08 : 1.2);
            radius = Math.min(radius, MAX_HALL / (stretch * (1 + two + three)));
            Outline rim = new Outline(radius, stretch, between(0, Math.PI), two, between(0, 6.28), three, between(0, 6.28), 0, 0);
            double share = form == CircleFalls.Form.CENOTE ? between(0.84, 0.92) : between(0.7, 0.84);
            Outline lake = new Outline(radius * share, stretch * between(0.95, 1.05), rim.axis() + between(-0.3, 0.3),
                    two * 0.6, between(0, 6.28), three * 0.7, rim.phaseThree(), 0, 0);
            if (form == CircleFalls.Form.CENOTE && random.nextDouble() < 0.7) mood = UndergroundTheme.LUSH;
            double tilt = between(0, 0.2);
            int top = (int) (room / (1 + tilt * 0.4)) - random.nextInt(5);
            double way = heading + between(-0.8, 0.8);
            double depth = rim.at(way + Math.PI) * between(0.1, 0.4);
            Hall hall = new Hall(x + Math.cos(way) * depth, z + Math.sin(way) * depth, rim, lake, water,
                    Math.max(INFLOW_ROOM - 2, top), tilt, between(0, 6.28), between(0.2, 0.42), 0, 0, false, -1, mood);
            through(hall, 0, end);
        }

        /** Where the middle of a circle fall may lie so that all of its hole opens over the lake, or null. */
        private double[] under(Hall hall) {
            for (int i = 0; i < 24; i++) {
                double angle = between(0, 6.28);
                double away = i == 23 ? 0 : Math.max(0, hall.lakeAt(angle) - circle.reach() - 2) * random.nextDouble();
                double px = hall.x() + Math.cos(angle) * away;
                double pz = hall.z() + Math.sin(angle) * away;
                boolean clear = true;
                for (int k = 0; k < 24 && clear; k++) {
                    double turn = k * Math.PI / 12;
                    double edge = circle.rim(turn) + 2.5;
                    double ex = px + Math.cos(turn) * edge - hall.x();
                    double ez = pz + Math.sin(turn) * edge - hall.z();
                    clear = Math.hypot(ex, ez) < hall.lakeAt(Math.atan2(ez, ex));
                }
                for (Point point : points) {
                    clear &= point.level == hall.pool() || Math.hypot(point.x - px, point.z - pz) > point.wall + 5 + circle.reach();
                }
                if (clear) return new double[]{px, pz};
            }
            return null;
        }

        /** A place in the first hall's lake for water to fall into from above, clear of every other fall, or null. */
        double[] landing() {
            Hall hall = halls.getFirst();
            double wide = hole == null ? 0 : hole.radius();
            if (pit != null) {
                double before = between(0.7, 1) * ColossalFalls.HALL;
                return new double[]{hall.x() - pit.ox * before, hall.z() - pit.oz * before};
            }
            if (circle != null) return under(hall);
            for (int i = 0; i < 6; i++) {
                double angle = between(0, 6.28);
                double away = (hall.lakeAt(angle) - 4 - wide) * Math.sqrt(random.nextDouble());
                if (away <= 0) continue;
                double px = hall.x() + Math.cos(angle) * away;
                double pz = hall.z() + Math.sin(angle) * away;
                boolean clear = true;
                for (Point point : points) {
                    clear &= point.level == hall.pool() || Math.hypot(point.x - px, point.z - pz) > point.wall + 6 + wide;
                }
                if (clear) return new double[]{px, pz};
            }
            return null;
        }

        /** The river rises in the end of a tall, narrow crack. */
        private void fissure(UndergroundTheme mood) {
            int length = 16 + random.nextInt(16);
            int height = 8 + random.nextInt(8);
            double bend = between(-0.05, 0.05);
            for (int i = 0; i < length; i++) {
                double grown = Math.min(1, i / 12.0);
                point(0.9 + grown * 1.2, 2.2 + grown * 1.4, height, 1 + (i > 6 ? 1 : 0), bend);
            }
        }

        private void fallHall(Fall fall, UndergroundTheme mood, boolean end, int height, double size) {
            double lipHalf = switch (fall) {
                case CURTAIN -> between(2, 6.5);
                case TWIN -> between(4.2, 6.5);
                case TIERS -> between(2.4, 4.5);
                default -> between(3, 6);
            };
            // Some great falls are broad, others slender for their height.
            double broad = 1 + (size - 1) * between(0.65, 1);
            lipHalf *= broad;
            double beyond = Math.max(0, lipHalf - USUAL_HALF);
            int upper = water;
            // The channel widens to the lip and runs straight over it.
            double before = points.getLast().half;
            int run = 9 + (int) Math.ceil(beyond * 1.3);
            for (int i = 1; i <= run; i++) {
                double width = before + (lipHalf - before) * Math.min(1, i / (run - 3.0));
                point(width, width + between(2.4, 3.2), 8 + (int) (beyond * 0.6), 2, 0);
            }
            int firstLip = points.size() - 1;
            if (fall == Fall.TIERS) {
                int tiers = Math.min(4 + height / 40, 2 + random.nextInt(1 + height / 9));
                int left = height;
                for (int i = tiers; i > 1; i--) {
                    int step = Math.clamp(left / i + random.nextInt(5) - 2, 2, left - 2 * (i - 1));
                    water -= step;
                    left -= step;
                    lipHalf = Math.max(2, lipHalf + between(-0.6, 1.6));
                    int pool = 3 + random.nextInt((int) (6 * broad));
                    double turn = between(-0.08, 0.08);
                    for (int k = 0; k < pool; k++) point(lipHalf, lipHalf + 2.5, 6 + height / 3, 3, turn);
                }
                water -= left;
            } else {
                water -= height;
            }
            int lip = points.size() - 1;
            boolean straight = fall == Fall.TIERS;
            Drop drop = new Drop(firstLip, lip, upper, water, fall, (straight ? between(-0.2, 0.2) : between(-0.6, 0.6)) / broad,
                    fall == Fall.VEIL ? 0 : between(straight ? -1 : -2.5, straight ? 1 : 4.5),
                    fall == Fall.VEIL ? 0.4 : between(0, 1.6), halls.size());
            double radius = 10 + Math.min(height, USUAL_HEIGHT) * 0.36 + Math.max(0, height - USUAL_HEIGHT) * 0.24
                    + between(0, 7) + (end ? 2 : 0);
            radius = Math.max(radius, lipHalf * 1.7 + 5);
            Hall hall = hall(mood, radius, between(0.45, 0.8), between(-0.75, 0.75), height, drops.size());
            drops.add(drop);
            through(hall, firstLip - run, end);
        }

        /** The lake drains through a flooded passage into a small, hidden chamber. */
        private void siphon(UndergroundTheme mood) {
            Hall lake = halls.getLast();
            int guard = 0;
            // On to the wall first, still under the open lake.
            while (Math.hypot(x - lake.x(), z - lake.z()) < lake.rim().at(Math.atan2(z - lake.z(), x - lake.x())) - 1
                    && guard++ < 90) {
                point(2.3, 4.6, 6, 3, 0).hall = halls.size() - 1;
            }
            spans.getLast()[1] = points.size() - 1;
            int length = 9 + random.nextInt(8);
            double bend = between(-0.05, 0.05);
            for (int i = 0; i < length; i++) point(1.7, 3.2, 0, 3, bend);
            Hall chamber = hall(random.nextBoolean() ? UndergroundTheme.CRYSTAL : mood, between(8, 11), 0.9,
                    between(-0.5, 0.5), 0, -1);
            through(chamber, points.size() - length, true);
        }

        // --- passages

        /** @param wide how much wider than usual, on the way to a great fall */
        private void passage(int side, UndergroundTheme mood, double wide) {
            boolean crack = mood == UndergroundTheme.ICE || random.nextDouble() < (mood == UndergroundTheme.LAVA ? 0.45 : 0.15);
            boolean rapids = random.nextDouble() < 0.35;
            int length = 22 + random.nextInt(40);
            double bend = side * Math.toRadians(crack ? between(5, 45) : between(20, 100));
            double width = crack ? between(1.5, 2.2) : between(1.8, 3.4) * wide;
            double shore = crack ? between(1.5, 2.2) : between(2, 5.5);
            int height = crack ? 11 + random.nextInt(9) : 5 + random.nextInt(6);
            double swellRate = between(0.12, 0.35);
            double swellSize = between(0.2, 0.9);
            double phase = between(0, 6);
            // Where the river parts around an island.
            int isleAt = !crack && !rapids && length > 34 && random.nextDouble() < 0.5
                    ? 8 + random.nextInt(length - 30) : -100;
            int isleLength = 14 + random.nextInt(8);
            double isleHalf = between(1.4, 3);
            int next = rapids ? 5 + random.nextInt(4)
                    : random.nextDouble() < 0.7 ? length / 3 + random.nextInt(length / 3) : -1;
            for (int i = 0; i < length; i++) {
                double t = (i + 0.5) / length;
                double swell = Math.sin(phase + i * swellRate) * swellSize;
                double part = i > isleAt && i < isleAt + isleLength
                        ? isleHalf * Math.sin(Math.PI * (i - isleAt) / isleLength) : 0;
                Point point = point(width + swell + part * 1.25, width + shore + swell + part * 1.25,
                        height + (int) (swell * 1.5), 2, bend * Math.PI / 2 * Math.sin(Math.PI * t) / length);
                point.isle = part > 0.8 ? part : 0;
                point.rough = rapids ? 0.3 : 0;
                if (i == next && Math.abs(i - isleAt - isleLength / 2) > isleLength / 2 + 3) {
                    int lip = points.size() - 1;
                    int step = 2 + random.nextInt(rapids ? 2 : 3);
                    drops.add(new Drop(lip, lip, water, water - step, Fall.CURTAIN, between(-0.7, 0.7),
                            between(-1.5, 2), between(0, 1), -1));
                    water -= step;
                    if (rapids && i < length - 9) next = i + 5 + random.nextInt(5);
                }
            }
            if (rapids) gather(points.size() - length, Double.doubleToLongBits(bend));
            for (int i = drops.size() - 1; i >= 0 && drops.get(i).lip() >= points.size() - length; i--) {
                // A slanting lip on a thread of water would leave a single block of it to fall.
                int lip = drops.get(i).lip();
                for (int k = Math.max(0, lip - 2); k <= Math.min(points.size() - 1, lip + 3); k++) {
                    Point point = points.get(k);
                    point.half = Math.max(point.half, LEAST_LIP);
                    point.wall = Math.max(point.wall, point.half + 1.5);
                }
            }
        }

        /**
         * Gathers the steps drawn for rapids into fewer, higher ones with calm water between them. The river comes
         * down as far as before, so everything after it stays where it was.
         *
         * @param from  the first point of the passage
         * @param drawn a number of its own, so that no other drawing changes
         */
        private void gather(int from, long drawn) {
            int first = drops.size();
            while (first > 0 && drops.get(first - 1).lip() >= from) first--;
            List<Drop> steps = new ArrayList<>(drops.subList(first, drops.size()));
            drops.subList(first, drops.size()).clear();
            var own = new SplittableRandom(drawn ^ RAPIDS_SALT);
            for (int i = 0; i < steps.size(); ) {
                Drop top = steps.get(i);
                int calm = LEAST_CALM + own.nextInt(12);
                int next = i + 1;
                while (next < steps.size() && steps.get(next).lip() - top.lip() < calm
                        && top.upper() - steps.get(next).pool() <= HIGHEST_STEP) {
                    next++;
                }
                int pool = steps.get(next - 1).pool();
                int height = top.upper() - pool;
                drops.add(new Drop(top.lip(), top.lip(), top.upper(), pool, top.kind(), top.skew(), top.bow(),
                        top.jag(), top.hall()));
                int end = next < steps.size() ? steps.get(next).lip() : points.size() - 1;
                for (int k = top.lip() + 1; k <= end; k++) {
                    Point point = points.get(k);
                    int past = k - top.lip() - 1;
                    point.level = pool;
                    // Room to see the fall under the roof, and a deeper pool where it lands.
                    point.roof = Math.max(point.roof, height + 3 - past / 2);
                    if (past < 4) point.depth = 3;
                }
                i = next;
            }
        }

        // --- side streams

        /** Lets up to three more streams fall into a hall from its walls, each from a small basin of its own. */
        private void sideStreams(int index, int main) {
            Hall hall = halls.get(index);
            int room = hall.top() - hall.pool();
            if (room < 9) return;
            int count = hall.drop() < 0 ? random.nextInt(3) : Math.max(0, random.nextInt(5) - 1);
            for (int i = 0; i < count; i++) {
                double angle = between(0, 6.28);
                double rim = hall.rim().at(angle);
                double outward = angle + between(-0.5, 0.5);
                int length = 7 + random.nextInt(16);
                double lipX = hall.x() + Math.cos(angle) * (rim * 0.93);
                double lipZ = hall.z() + Math.sin(angle) * (rim * 0.93);
                double startX = lipX + Math.cos(outward) * length;
                double startZ = lipZ + Math.sin(outward) * length;
                // Great halls get great side falls too.
                double half = between(0.9, 2.8) * between(1, big(hall));
                if (crowded(lipX, lipZ, startX, startZ, index, half + 9)) continue;
                int height = 4 + random.nextInt(Math.max(1, Math.min(room - 6, (int) (24 * big(hall)))));
                x = startX - Math.cos(outward + Math.PI);
                z = startZ - Math.sin(outward + Math.PI);
                heading = outward + Math.PI;
                water = hall.pool() + height;
                int from = points.size();
                double sway = between(-0.06, 0.06);
                for (int k = 0; k <= length; k++) {
                    // Swings out and back, so the lip still lies in the hall's wall.
                    double turn = sway * Math.cos(Math.PI * 2 * k / length);
                    point(half * (k < 4 ? 1.3 : 1), half + 1.8, 5, 2, turn);
                }
                int lip = points.size() - 1;
                drops.add(new Drop(lip, lip, water, hall.pool(), Fall.CURTAIN, between(-0.4, 0.4), 0,
                        between(0, 0.6), index));
                strands.add(new Strand(from, lip, true));
            }
            water = 0;
            for (Point point : points) water = Math.min(water, point.level);
        }

        /** How much bigger than usual a hall is. */
        private static double big(Hall hall) {
            return Math.clamp(hall.rim().radius() / 22, 1, 2);
        }

        /** Whether a side stream would run into the river, another stream or another hall. */
        private boolean crowded(double lipX, double lipZ, double startX, double startZ, int index, double reach) {
            for (Point point : points) {
                for (double t = 0; t <= 1; t += 0.25) {
                    double px = lipX + (startX - lipX) * t - point.x;
                    double pz = lipZ + (startZ - lipZ) * t - point.z;
                    // The river may pass closer under the lip than behind it.
                    double needed = (t == 0 && point.hall == index ? reach - 4 : reach)
                            + Math.max(0, point.half - USUAL_HALF);
                    if (px * px + pz * pz < needed * needed) return true;
                }
            }
            for (int i = 0; i < halls.size(); i++) {
                Hall other = halls.get(i);
                if (i != index && Math.hypot(startX - other.x(), startZ - other.z()) < other.rim().reach() + 8) {
                    return true;
                }
            }
            return false;
        }

        boolean crossesItself() {
            int size = strands.getFirst().to() + 1;
            for (int i = 0; i < size; i += 4) {
                Point a = points.get(i);
                for (int j = i + 50; j < size; j += 4) {
                    Point b = points.get(j);
                    if (Math.hypot(a.x - b.x, a.z - b.z) < Math.max(26, a.wall + b.wall + 10)) return true;
                }
            }
            for (int h = 0; h < halls.size(); h++) {
                Hall hall = halls.get(h);
                for (int i = 0; i < size; i += 4) {
                    if (i > spans.get(h)[0] - 26 && i < spans.get(h)[1] + 26) continue;
                    if (Math.hypot(points.get(i).x - hall.x(), points.get(i).z - hall.z())
                            < hall.rim().reach() + Math.max(8, points.get(i).wall)) {
                        return true;
                    }
                }
                for (int k = h + 1; k < halls.size(); k++) {
                    Hall other = halls.get(k);
                    double needed = (hall.rim().reach() + other.rim().reach()) * 0.9 + 6;
                    if (Math.hypot(hall.x() - other.x(), hall.z() - other.z()) < needed) return true;
                }
            }
            return false;
        }

        // --- in the world

        UndergroundRiver finish(Site site, WatercourseTerrain terrain, long seed, int cellX, int cellZ,
                                UndergroundRiver.Inflow inflow) {
            int size = points.size();
            UndergroundRiver.Points placed = new UndergroundRiver.Points(size);
            for (int i = 0; i < size; i++) {
                Point point = points.get(i);
                placed.x[i] = site.x + point.x;
                placed.z[i] = site.z + point.z;
                placed.dx[i] = Math.cos(point.heading);
                placed.dz[i] = Math.sin(point.heading);
                placed.level[i] = site.start + point.level;
                placed.half[i] = (float) point.half;
                placed.wall[i] = (float) point.wall;
                placed.roof[i] = point.roof;
                placed.depth[i] = point.depth;
                placed.isle[i] = (float) point.isle;
                placed.rough[i] = (float) point.rough;
            }
            List<Hall> places = new ArrayList<>();
            for (Hall hall : halls) {
                places.add(hall.themed(UndergroundPlanner.theme(hall, terrain, site.x, site.start, site.z,
                        random.split())).moved(site.x, site.start, site.z));
            }
            List<Drop> falls = new ArrayList<>();
            for (Drop drop : drops) {
                falls.add(new Drop(drop.firstLip(), drop.lip(), drop.upper() + site.start, drop.pool() + site.start,
                        drop.kind(), drop.skew(), drop.bow(), drop.jag(), drop.hall()));
            }
            placed.mark(strands, falls);
            looks(placed, falls);

            long key = WatercoursePlanner.mix(seed ^ CELL_SALT, cellX, cellZ);
            List<Spring> springs = new ArrayList<>();
            List<Rock> rocks = new ArrayList<>();
            List<Beam> beams = new ArrayList<>();
            List<WaterfallEffects.Impact> impacts = new ArrayList<>();
            for (int i = 0; i < places.size(); i++) {
                Hall hall = places.get(i);
                rocks(hall, placed, spans.get(i), rocks);
                beams(hall, beams);
                springs(hall, placed, springs, impacts);
            }
            if (inflow != null) {
                // Nothing stands or hangs in the way of the water falling in.
                rocks.removeIf(rock -> inflow.away(rock.x(), rock.z()) < rock.radius() + 6);
                beams.removeIf(beam -> beside(beam, inflow) < beam.radius() + 4);
                springs.removeIf(spring -> inflow.away(spring.x() + 0.5, spring.z() + 0.5) < 6);
                impacts.removeIf(impact -> inflow.away(impact.base().getX() + 0.5, impact.base().getZ() + 0.5) < 6);
            }
            if (inflow != null && inflow.pit() == null && inflow.circle() == null) {
                Hall first = places.getFirst();
                impacts.add(new WaterfallEffects.Impact(BlockPos.containing(inflow.sink().x(), first.pool() + 1,
                        inflow.sink().z()), 3, Math.clamp(inflow.top() - first.pool(), 3, 192), Direction.NORTH,
                        first.top() - first.pool()));
            }
            for (Drop drop : falls) impacts(drop, placed, places, impacts);
            return new UndergroundRiver(key, placed, strands, falls, places, springs, rocks, beams, impacts,
                    List.of(), List.of(), List.of(), inflow, site.contacts);
        }

        /** How far a beam passes beside the water that falls in from above. */
        private static double beside(Beam beam, UndergroundRiver.Inflow inflow) {
            double dx = beam.x1() - beam.x0();
            double dz = beam.z1() - beam.z0();
            if (inflow.circle() != null) {
                double least = Double.MAX_VALUE;
                for (double t = 0; t <= 1; t += 0.05) least = Math.min(least, inflow.away(beam.x0() + dx * t, beam.z0() + dz * t));
                return least;
            }
            double at = Math.clamp(((inflow.sink().x() - beam.x0()) * dx + (inflow.sink().z() - beam.z0()) * dz)
                    / Math.max(1e-6, dx * dx + dz * dz), 0, 1);
            return inflow.away(beam.x0() + dx * at, beam.z0() + dz * at);
        }

        /** Each stretch takes the look of the hall nearest along the river; side streams that of the hall they feed. */
        private void looks(UndergroundRiver.Points placed, List<Drop> falls) {
            int main = strands.getFirst().to();
            for (int i = 0; i <= main; i++) {
                int nearest = 0;
                int best = Integer.MAX_VALUE;
                for (int h = 0; h < spans.size(); h++) {
                    int away = Math.max(0, Math.max(spans.get(h)[0] - i, i - spans.get(h)[1]));
                    if (away < best) {
                        best = away;
                        nearest = h;
                    }
                }
                placed.hall[i] = nearest;
            }
            for (Strand strand : strands.subList(1, strands.size())) {
                int hall = falls.get(placed.drop[strand.to()]).hall();
                for (int i = strand.from(); i <= strand.to(); i++) placed.hall[i] = hall;
            }
        }

        /** Marks where falls land, across the width of each, so their spray and sound play there. */
        private void impacts(Drop drop, UndergroundRiver.Points placed, List<Hall> places,
                             List<WaterfallEffects.Impact> impacts) {
            int room = drop.hall() < 0 ? placed.roof[drop.lip()] + drop.height()
                    : places.get(drop.hall()).top() - places.get(drop.hall()).pool();
            int height = drop.kind() == Fall.TIERS ? 3 : drop.height();
            if (height < 3) return;
            int lip = drop.lip();
            double half = placed.half[lip];
            Direction direction = Direction.getApproximateNearest(placed.dx[lip], 0, placed.dz[lip]);
            for (double side : half < 2.5 ? new double[]{0} : new double[]{-half * 0.6, 0, half * 0.6}) {
                double along = 1.3 - drop.shift(side, half, 0);
                double ix = placed.x[lip] + placed.dx[lip] * along - placed.dz[lip] * side;
                double iz = placed.z[lip] + placed.dz[lip] * along + placed.dx[lip] * side;
                impacts.add(new WaterfallEffects.Impact(new BlockPos(block(ix), drop.pool() + 1, block(iz)),
                        Math.clamp((int) half, 1, 13), Math.clamp(height, 3, 192), direction, Math.max(1, room)));
            }
        }

        /** Whether a place in a hall lies in front of one of its falls. */
        private boolean beforeFall(Hall hall, UndergroundRiver.Points placed, double px, double pz, double reach) {
            for (Drop drop : drops) {
                if (drop.hall() < 0 || drop.lip() >= placed.size()) continue;
                int lip = drop.lip();
                double dx = px - placed.x[lip];
                double dz = pz - placed.z[lip];
                double along = dx * placed.dx[lip] + dz * placed.dz[lip];
                double side = Math.abs(dz * placed.dx[lip] - dx * placed.dz[lip]);
                if (along > -8 && along < reach && side < placed.half[lip] + 3) return true;
            }
            return false;
        }

        /** Thin falls from the roof: often where the river springs, sometimes beside a great fall. */
        private void springs(Hall hall, UndergroundRiver.Points placed, List<Spring> springs,
                             List<WaterfallEffects.Impact> impacts) {
            int count = hall.drop() < 0 ? 1 + random.nextInt(3) : Math.max(0, random.nextInt(5) - 2);
            for (int i = 0; i < count; i++) {
                double angle = between(0, 6.28);
                double away = hall.lakeAt(angle) * between(0.2, 0.85);
                double px = hall.x() + Math.cos(angle) * away;
                double pz = hall.z() + Math.sin(angle) * away;
                if (beforeFall(hall, placed, px, pz, 40)) continue;
                int sx = block(px);
                int sz = block(pz);
                boolean crowded = false;
                for (Spring spring : springs) {
                    crowded |= Math.abs(spring.x() - sx) + Math.abs(spring.z() - sz) < 5;
                }
                if (crowded) continue;
                double reach = Math.hypot(sx + 0.5 - hall.x(), sz + 0.5 - hall.z());
                double way = Math.atan2(sz + 0.5 - hall.z(), sx + 0.5 - hall.x());
                int source = hall.roof(way, reach / hall.rim().at(way)) + 5;
                springs.add(new Spring(sx, sz, source, hall.pool()));
                impacts.add(new WaterfallEffects.Impact(new BlockPos(sx, hall.pool() + 1, sz), 1,
                        Math.clamp(source - hall.pool(), 3, 192), Direction.NORTH, hall.top() - hall.pool()));
            }
        }

        /** Pillars and islands, never before a fall and never in the river's way out. */
        private void rocks(Hall hall, UndergroundRiver.Points placed, int[] span, List<Rock> rocks) {
            double size = hall.rim().radius();
            int count = random.nextInt(hall.theme() == UndergroundTheme.LIMESTONE || hall.theme() == UndergroundTheme.DEEP
                    || hall.theme() == UndergroundTheme.LAVA ? 6 : 4) + (size > 18 ? 1 : 0);
            for (int i = 0; i < count; i++) {
                double angle = between(0, 6.28);
                boolean pillar = size > 12 && random.nextDouble() < 0.55;
                double away = pillar ? hall.rim().at(angle) * between(0.45, 0.85) : hall.lakeAt(angle) * between(0, 0.7);
                double px = hall.x() + Math.cos(angle) * away;
                double pz = hall.z() + Math.sin(angle) * away;
                double radius = pillar ? between(0.9, 2.8) * between(1, big(hall)) : between(1.6, 2 + size * 0.2);
                if (beforeFall(hall, placed, px, pz, 9 + radius)) continue;
                // Nothing stands between the hole a colossal fall comes down and the hall.
                if (pit != null && hall == halls.getFirst() && Math.hypot(px - hall.x() + pit.ox * ColossalFalls.HALL * 0.85,
                        pz - hall.z() + pit.oz * ColossalFalls.HALL * 0.85) < pit.hole + radius + (pillar ? 14 : 5)) continue;
                boolean blocks = false;
                // A lake whose flooded way out was given up again still counts that way, beyond the river's last point.
                for (int k = Math.max(0, span[0]); k <= Math.min(span[1], placed.x.length - 1); k++) {
                    blocks |= Math.hypot(placed.x[k] - px, placed.z[k] - pz) < radius + (pillar ? 2.5 : 1);
                }
                if (blocks) continue;
                rocks.add(new Rock(px, pz, radius, pillar ? -1 : 1 + random.nextInt(4)));
            }
        }

        /** Natural bridges across a hall, or giant crystals leaning through a geode. */
        private void beams(Hall hall, List<Beam> beams) {
            int room = hall.top() - hall.pool();
            if (hall.theme() == UndergroundTheme.CRYSTAL) {
                int count = 2 + random.nextInt(6);
                for (int i = 0; i < count; i++) {
                    double angle = between(0, 6.28);
                    double foot = hall.rim().at(angle) * between(0.75, 0.98);
                    double lean = angle + Math.PI + between(-0.9, 0.9);
                    double length = between(5, 9 + hall.rim().radius() * 0.7);
                    double pitch = between(0.25, 1.2);
                    double fx = hall.x() + Math.cos(angle) * foot;
                    double fz = hall.z() + Math.sin(angle) * foot;
                    double fy = hall.pool() + between(-1, room * 0.55);
                    beams.add(new Beam(fx, fy, fz, fx + Math.cos(lean) * Math.cos(pitch) * length,
                            fy + Math.sin(pitch) * length * (random.nextInt(4) == 0 ? -0.5 : 1),
                            fz + Math.sin(lean) * Math.cos(pitch) * length, between(0.9, 1.9) * between(1, big(hall)),
                            0, true));
                }
                return;
            }
            if (room < 13 || random.nextDouble() > 0.45) return;
            int count = random.nextInt(4) == 0 ? 2 : 1;
            for (int i = 0; i < count; i++) {
                double angle = between(0, 6.28);
                double other = angle + Math.PI + between(-0.9, 0.9);
                double height = hall.pool() + between(5, room * 0.6);
                double a = hall.rim().at(angle) * 1.02;
                double b = hall.rim().at(other) * 1.02;
                beams.add(new Beam(hall.x() + Math.cos(angle) * a, height, hall.z() + Math.sin(angle) * a,
                        hall.x() + Math.cos(other) * b, height + between(-3, 3), hall.z() + Math.sin(other) * b,
                        between(1.3, 2.6) * between(1, big(hall)), between(0, 4), false));
            }
        }
    }
}
