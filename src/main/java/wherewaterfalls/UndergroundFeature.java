package wherewaterfalls;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.ScheduledTick;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * Carves each chunk's share of the underground river that crosses it. The chunk works out every column of its own and
 * a ring around it from the plan alone, so neighbouring chunks agree whatever order they generate in, and writes only
 * its own columns.
 *
 * <p>A column holds at most one stretch of cavern: ground or a bed at the bottom, water where the river runs, and air
 * up to the roof. Behind some falls it has a second, dry hollow below the bed. Water always meets solid ground: every
 * column beside a wet one is filled wherever that water would otherwise run out, whether or not it is part of the
 * river. Natural water and lava beside a cavern is walled off, and natural caves stay open to it.
 */
record UndergroundFeature() implements Feature {
    static final MapCodec<UndergroundFeature> CODEC = MapCodec.unit(new UndergroundFeature());

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final BlockState SPILL = Fluids.FLOWING_WATER.getFlowing(7, false).createLegacyBlock();
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    static final int NONE = Integer.MIN_VALUE;
    /** How far around a watercourse falling in from above the lake is kept open. */
    private static final double SINK_POOL = 4;

    /** Columns worked out around a chunk: one ring to carve against, and one more to work that ring out from. */
    private static final int RING = 2;
    /** Air a cavern needs above ground and above water. */
    static final int HEADROOM = 2;
    /** How far above and below a cavern lava is turned to rock. */
    private static final int LAVA_REACH = 4;
    /** Solid blocks under a bed or a floor. */
    static final int FOOTING = 2;
    private static final long SHAPE_SALT = 0x5368617065L;
    private static final long WAY_SALT = 0x57617973L;
    private static final long ROCK_SALT = 0x526F636BL;
    private static final long GROWTH_SALT = 0x47726F77L;
    private static final long MOUTH_SALT = 0x4D6F757468L;

    static final LongAdder CARVED = new LongAdder();
    static final LongAdder CARVE_NANOS = new LongAdder();
    /** Time spent asking for the surface courses nearby, most of it planning ones the chunk needs anyway. */
    static final LongAdder SURFACE_NANOS = new LongAdder();
    static final LongAdder CHUNKS = new LongAdder();
    static final LongAdder REPAIRED = new LongAdder();

    private static final WaterfallPlatform.Attachment<Boolean> REPAIR =
            WaterfallPlatform.attachment("underground_repair", Codec.BOOL);
    /** Marks every chunk a river was carved into, to tell it from chunks generated before the rivers existed. */
    private static final WaterfallPlatform.Attachment<Boolean> DONE =
            WaterfallPlatform.attachment("underground_carved", Codec.BOOL);

    /** Whether an underground river runs through a chunk. */
    static boolean carved(ChunkAccess chunk) {
        return DONE.get(chunk) != null;
    }

    /**
     * How high a cavern may open in a chunk whose land another mod drew water on. It stands here with the others, which
     * are registered at start-up: a chunk that is read before its marks are known loses them.
     */
    static final WaterfallPlatform.Attachment<List<Integer>> DRAWN_WATER =
            WaterfallPlatform.attachment("underground_drawn_water", Codec.INT.listOf());

    /**
     * One column of the river.
     *
     * @param solid  whether nothing is opened here, only filled where water beside it needs holding
     * @param floor  the highest solid block under the cavern: the bed under water, the ground elsewhere
     * @param water  the water surface, or {@link #NONE}
     * @param spill  the surface of higher water beside this column that falls into it, or {@link #NONE}
     * @param roof   the highest open block
     * @param behind the highest open block of the dry hollow behind a fall, or {@link #NONE}
     * @param ledge  the ground of that hollow
     * @param spring the height of a source in the roof whose water falls through this column, or {@link #NONE}
     * @param low    the lowest block of rock crossing the open space, such as an arch, or {@link #NONE}
     * @param high   the highest block of that rock
     * @param gem    whether that rock is a giant crystal
     * @param natural the height above which walls keep the land's own rock and little grows
     * @param outside whether this is the mouth of a gallery, where nothing is filled in under the open air
     * @param sunk    whether a watercourse of the surface falls through this column, down a shaft of its own that goes
     *                on above the roof; where it is {@code outside} too, it is the hole of a colossal fall
     * @param face    what the relief of a fall makes of this column, or null
     */
    record Column(boolean solid, int floor, int water, int spill, int roof, int behind, int ledge, int spring,
                  int low, int high, boolean gem, UndergroundTheme.Look look, int natural, boolean outside,
                  boolean sunk, FallRelief.Face face) {
        Column(boolean solid, int floor, int water, int spill, int roof, int behind, int ledge, int spring, int low,
               int high, boolean gem, UndergroundTheme.Look look, int natural, boolean outside, boolean sunk) {
            this(solid, floor, water, spill, roof, behind, ledge, spring, low, high, gem, look, natural, outside, sunk,
                    null);
        }

        Column(boolean solid, int floor, int water, int spill, int roof, int behind, int ledge, int spring,
               UndergroundTheme.Look look) {
            this(solid, floor, water, spill, roof, behind, ledge, spring, NONE, 0, false, look, Integer.MAX_VALUE, false, false);
        }

        /** This column with what another says about the land around it. */
        Column near(Column other) {
            return new Column(solid, floor, water, spill, roof, behind, ledge, spring, low, high, gem, look,
                    other.natural, other.outside, false);
        }

        /** This column open up to a height, in the land's own rock above {@code natural}. */
        Column raised(int top, int natural) {
            return new Column(solid, floor, water, spill, Math.max(roof, top), behind, ledge, spring, low, high, gem,
                    look, natural, outside, false, face);
        }

        Column crossed(int low, int high, boolean gem) {
            return new Column(solid, floor, water, spill, roof, behind, ledge, spring, low, high, gem, look, natural, outside,
                    false);
        }

        /** This column with the relief of a fall whose water comes from {@code above}. */
        Column with(FallRelief.Face face, int above) {
            int crest = face.crest();
            // Rock that stays dry is ground like any other, and is dressed and grown over as such.
            if (face.dry() && crest != NONE) {
                return new Column(false, crest, NONE, NONE, roof, behind, ledge, NONE, NONE, 0, false, look, natural,
                        outside, false, face);
            }
            return new Column(false, water == above && crest != NONE ? Math.min(floor, crest) : floor, water,
                    Math.max(spill, above), roof, behind, ledge, NONE, NONE, 0, false, look, natural, outside, false, face);
        }

        boolean band(int y) {
            return low != NONE && y >= low && y <= high;
        }

        boolean wet() {
            return !solid && water != NONE;
        }

        /** Whether the cavern is open here, to air or water. */
        boolean open(int y) {
            if (face != null && face.covers(y)) return !face.rock(y) && y <= roof;
            return !solid && !band(y) && (y > floor && y <= roof || behind != NONE && y > ledge && y <= behind);
        }

        boolean still(int y) {
            if (face != null && face.covers(y)) return false;
            return wet() && y > floor && y <= water && !band(y) || y == spring;
        }

        boolean falling(int y) {
            if (face != null && face.covers(y)) return face.flows(y);
            return wet() && !(sunk && outside) && y > water && !band(y) && (y <= spill || y < spring || sunk && y <= roof);
        }
    }

    @Override
    public MapCodec<UndergroundFeature> codec() {
        return CODEC;
    }

    static void register() {
        LoadedChunks.whenSurrounded(REPAIR, UndergroundFeature::restore);
        UndergroundBracing.register();
    }

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) return false;
        CHUNKS.increment();
        ChunkPos chunk = ChunkPos.containing(origin);
        LoadedChunks.planned(level.getLevel(), chunk);
        try (Era.Work ignored = Era.make(level.getLevel(), level.getChunk(origin))) {
            return place(level, chunk);
        }
    }

    private static boolean place(WorldGenLevel level, ChunkPos chunk) {
        UndergroundPlanner planner = UndergroundPlanner.of(level.getLevel());
        WatercoursePlanner.of(level.getLevel()).foresee(chunk.getMinBlockX(), chunk.getMinBlockZ(), chunk.getMaxBlockX(), chunk.getMaxBlockZ());
        // First, so that what they find is still as the land was.
        lost(level, planner, chunk);
        UndergroundRiver river = planner.at(chunk.getMinBlockX(), chunk.getMinBlockZ()).orElse(null);
        if (river == null) return TravertineFalls.skylight(level, null, chunk);
        long start = System.nanoTime();
        Column[][] field = field(planner, river, chunk, (cx, cz) -> level.getChunk(cx, cz, ChunkStatus.EMPTY, false),
                SURFACE_NANOS);
        ChunkAccess access = level.getChunk(chunk.x(), chunk.z());
        if (field == null) {
            UndergroundBracing.note(river, chunk, access);
            if (LavaFalls.wards(river, chunk.getMinBlockX(), chunk.getMinBlockZ())) REPAIR.set(access, true);
            return TravertineFalls.skylight(level, river, chunk);
        }
        var bracing = UndergroundBracing.of(river, field, chunk, access,
                (cx, cz) -> level.getChunk(cx, cz, ChunkStatus.EMPTY, false));
        new Carver(level, field, chunk, river, (pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS),
                pos -> level.scheduleTick(pos, river.lava() ? Fluids.FLOWING_LAVA : Fluids.FLOWING_WATER, 0)).carve();
        UndergroundBracing.fill(access, bracing, (pos, state) -> level.setBlock(pos,
                river.lava() ? LavaFalls.carrier(state) : state, Block.UPDATE_CLIENTS));
        TravertineFalls.skylight(level, river, chunk);
        WaterfallEffects.addImpacts(access, impacts(river, field, chunk));
        UndergroundLife.remember(access, river);
        HotSpringHalls.remember(access, river, field);
        DONE.set(access, true);
        REPAIR.set(access, true);
        CARVED.increment();
        CARVE_NANOS.add(System.nanoTime() - start);
        return true;
    }

    /** Carves the caves of brooks that get lost, see {@link LostRivers}, which lie well above the river of the cell. */
    private static void lost(WorldGenLevel level, UndergroundPlanner planner, ChunkPos chunk) {
        for (UndergroundRiver river : WatercoursePlanner.of(level.getLevel()).lost.rivers(chunk)) {
            Neighbours neighbours = (cx, cz) -> level.getChunk(cx, cz, ChunkStatus.EMPTY, false);
            Column[][] field = field(planner, river, chunk, neighbours, SURFACE_NANOS);
            ChunkAccess access = level.getChunk(chunk.x(), chunk.z());
            if (field == null) {
                UndergroundBracing.note(river, chunk, access);
                continue;
            }
            var bracing = river.inflow.lost().yield(UndergroundBracing.of(river, field, chunk, access, neighbours));
            new Carver(level, field, chunk, river, (pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS),
                    pos -> level.scheduleTick(pos, Fluids.FLOWING_WATER, 0)).carve();
            UndergroundBracing.fill(access, bracing, (pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS));
            WaterfallEffects.addImpacts(access, impacts(river, field, chunk));
            UndergroundLife.remember(access, river);
            DONE.set(access, true);
            REPAIR.set(access, true);
        }
    }

    /** Puts back the water of the caves of lost brooks and the ground holding it. */
    private static int restoreLost(ServerLevel level, LevelChunk chunk) {
        int restored = 0;
        for (UndergroundRiver river : WatercoursePlanner.of(level).lost.rivers(chunk.getPos())) {
            Column[][] field = loaded(level, river, chunk.getPos());
            if (field == null) continue;
            restored += new Carver(level, field, chunk.getPos(), river, (pos, state) -> chunk.setBlockState(pos, state, Block.UPDATE_SKIP_ON_PLACE),
                    pos -> chunk.getFluidTicks().schedule(new ScheduledTick<>(Fluids.FLOWING_WATER, pos, level.getGameTime(), level.nextSubTickCount()))).repair(Era.of(level).seams(level, chunk.getPos()));
            restored += cool(level, chunk) + WatercourseTrees.tidy(level, chunk, mouths(field));
            SharpDetails.sharpen(level, chunk, field);
            RockSlabs.lay(level, chunk, river, field);
            LipSlabs.lay(level, chunk, river, field);
            restored += CaveFlora.tidy(level, chunk, river, field);
        }
        REPAIRED.add(restored);
        return restored;
    }

    /** The river at a place: that of its cell, or the cave of a lost brook, which lies well above it wherever both are. */
    static UndergroundRiver river(ServerLevel level, BlockPos at) {
        for (UndergroundRiver lost : WatercoursePlanner.of(level).lost.rivers(ChunkPos.containing(at))) {
            if (at.getY() >= lost.points.level[lost.points.size() - 1] - 8) return lost;
        }
        return UndergroundPlanner.of(level).at(at.getX(), at.getZ()).orElse(null);
    }

    static Column[][] loaded(ServerLevel level, UndergroundRiver river, ChunkPos chunk) {
        return field(UndergroundPlanner.of(level), river, chunk, (cx, cz) -> level.getChunkSource().getChunkNow(cx, cz), new LongAdder());
    }

    private static List<WaterfallEffects.Impact> impacts(UndergroundRiver river, Column[][] field, ChunkPos chunk) {
        List<WaterfallEffects.Impact> found = new ArrayList<>();
        for (WaterfallEffects.Impact planned : river.impacts) {
            WaterfallEffects.Impact impact = FallRelief.landing(river.reliefs.values(), planned);
            int dx = impact.base().getX() - chunk.getMinBlockX();
            int dz = impact.base().getZ() - chunk.getMinBlockZ();
            if (dx < 0 || dx > 15 || dz < 0 || dz > 15) continue;
            Column column = field[dx + 1][dz + 1];
            if (column != null && column.wet() && column.water >= impact.base().getY()) {
                // It lands in a basin above the lake.
                impact = new WaterfallEffects.Impact(impact.base().atY(column.water + 1), impact.width(),
                        Math.max(3, impact.height() - (column.water + 1 - impact.base().getY())), impact.direction(), impact.cavern());
            }
            if (column != null && column.falling(impact.base().getY())) found.add(impact);
        }
        return found;
    }

    /** Finds a chunk around the one being worked out, or null if it isn't there. */
    interface Neighbours {
        ChunkAccess at(int x, int z);
    }

    /**
     * The river's columns in a chunk and the ring around it, or null when it leaves the chunk alone.
     * {@code field[1][1]} is the chunk's first column.
     */
    static Column[][] field(UndergroundPlanner planner, UndergroundRiver river, ChunkPos chunk, Neighbours neighbours,
                            LongAdder waited) {
        int x0 = chunk.getMinBlockX() - RING;
        int z0 = chunk.getMinBlockZ() - RING;
        int size = 16 + 2 * RING;
        if (!river.intersects(x0, z0, x0 + size - 1, z0 + size - 1)) return null;
        int[][] points = river.pointsNear(x0, z0, x0 + size - 1, z0 + size - 1);
        List<UndergroundRiver.Way> ways = river.waysNear(x0, z0, x0 + size - 1, z0 + size - 1);
        Column[][] raw = new Column[size][size];
        boolean touched = false;
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                raw[i][j] = shape(river, points, x0 + i, z0 + j);
                if (raw[i][j] != null && !raw[i][j].solid) raw[i][j] = cross(river, raw[i][j], x0 + i, z0 + j);
                raw[i][j] = remains(ways, way(river, ways, raw[i][j], x0 + i, z0 + j), x0 + i, z0 + j);
                if (river.inflow != null && river.inflow.circle() != null && river.inflow.contains(x0 + i, z0 + j)) raw[i][j] = pool(river, raw[i][j]);
                touched |= raw[i][j] != null;
            }
        }
        if (!touched) return null;
        long start = System.nanoTime();
        int[][] limits = planner.surface().limits(x0, z0, size, river.inflow);
        waited.add(System.nanoTime() - start);
        planner.surface().giveWay(limits, chunk, neighbours);
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                Column column = raw[i][j];
                if (column == null || column.solid) continue;
                int needed = (column.wet() ? column.water : column.floor) + HEADROOM + 1;
                if (limits[i][j] < needed) raw[i][j] = solid(column);
                else if (limits[i][j] < column.roof) raw[i][j] = lower(column, limits[i][j]);
            }
        }
        seal(planner.era(), raw, chunk, neighbours);
        sinkPosts(raw);

        Column[][] field = new Column[18][18];
        boolean own = false;
        for (int i = 0; i < 18; i++) {
            for (int j = 0; j < 18; j++) {
                field[i][j] = settle(raw, i + RING - 1, j + RING - 1, limits[i + RING - 1][j + RING - 1]);
                own |= field[i][j] != null && i > 0 && i < 17 && j > 0 && j < 17;
            }
        }
        if (!own) return null;
        springs(river, field, limits, chunk);
        trickles(ways, field, limits, chunk);
        if (river.inflow != null && river.inflow.pit() == null) sink(river.inflow, raw, field, x0 + RING - 1, z0 + RING - 1);
        relieve(planner, river, field, x0 + RING - 1, z0 + RING - 1);
        if (river.inflow != null && river.inflow.lost() != null) river.inflow.lost().yield(field, chunk);
        return field;
    }

    private static final long RELIEF_SALT = 0x52656C696566556EL;

    /** Puts the reliefs of the falls around a chunk into its columns; {@code field[0][0]} lies at x0, z0. */
    private static void relieve(UndergroundPlanner planner, UndergroundRiver river, Column[][] field, int x0, int z0) {
        var points = river.points;
        for (var strand : river.strands) {
            for (int i = strand.from(); i <= strand.to(); i++) {
                double reach = points.half[i] + 20;
                if (points.x[i] + reach < x0 || points.x[i] - reach > x0 + 17 || points.z[i] + reach < z0
                        || points.z[i] - reach > z0 + 17) {
                    continue;
                }
                FallRelief relief = relief(planner, river, strand, i);
                if (relief == null) continue;
                for (int dx = 0; dx < 18; dx++) {
                    for (int dz = 0; dz < 18; dz++) {
                        FallRelief.Face face = relief.face(x0 + dx, z0 + dz);
                        Column column = field[dx][dz];
                        if (face == null || column == null || !column.wet() || column.sunk || column.spring != NONE || column.face != null
                                || column.water != relief.above() && column.water != relief.below()) {
                            continue;
                        }
                        field[dx][dz] = column.with(face, relief.above());
                    }
                }
            }
        }
    }

    /** The relief of the fall past a point of a strand, or null where there is none. */
    private static FallRelief relief(UndergroundPlanner planner, UndergroundRiver river, UndergroundRiver.Strand strand,
                                     int i) {
        var points = river.points;
        int above = points.level[i];
        UndergroundRiver.Drop drop = points.drop[i] < 0 ? null : river.drops.get(points.drop[i]);
        int below = i < strand.to() ? points.level[i + 1] : strand.open() && drop != null ? drop.pool() : above;
        if (above - below < FallRelief.LEAST || FrozenHalls.froze(river, i)) return null;
        return river.reliefs.computeIfAbsent(i, key -> java.util.Optional.ofNullable(
                relief(planner, river, i, drop, above, below))).orElse(null);
    }

    /** Whether the falls of the same river, planned twice, get the same reliefs. */
    static boolean sameReliefs(UndergroundPlanner planner, UndergroundRiver a, UndergroundRiver b) {
        for (int k = 0; k < a.strands.size(); k++) {
            for (int i = a.strands.get(k).from(); i <= a.strands.get(k).to(); i++) {
                if (!FallRelief.same(relief(planner, a, a.strands.get(k), i), relief(planner, b, b.strands.get(k), i))) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Columns looked at beyond the ends of a lip, and above and below the furthest it bends. */
    private static final int RELIEF_SIDE = 4;
    private static final int RELIEF_BACK = 5;
    private static final int RELIEF_FRONT = 8;

    /** Draws the relief of the fall past point {@code lip} from the plan alone, so every chunk finds the same one. */
    private static FallRelief relief(UndergroundPlanner planner, UndergroundRiver river, int lip, UndergroundRiver.Drop drop,
                                     int above, int below) {
        var points = river.points;
        double half = points.half[lip] + RELIEF_SIDE;
        // How far the lip bends up and down the river from its usual place.
        double back = 0;
        double front = 0;
        if (drop != null) {
            for (double side = -half; side <= half; side += 1) {
                back = Math.max(back, drop.shift(side, points.half[drop.lip()], 1));
                front = Math.max(front, -drop.shift(side, points.half[drop.lip()], -1));
            }
        }
        back += RELIEF_BACK;
        front += RELIEF_FRONT;
        double dx = points.dx[lip];
        double dz = points.dz[lip];
        double lowX = Math.min(-back * dx, front * dx) - Math.abs(dz) * half;
        double highX = Math.max(-back * dx, front * dx) + Math.abs(dz) * half;
        double lowZ = Math.min(-back * dz, front * dz) - Math.abs(dx) * half;
        double highZ = Math.max(-back * dz, front * dz) + Math.abs(dx) * half;
        int x0 = (int) Math.floor(points.x[lip] + lowX) - 2;
        int z0 = (int) Math.floor(points.z[lip] + lowZ) - 2;
        int width = (int) Math.ceil(points.x[lip] + highX) + 2 - x0;
        int length = (int) Math.ceil(points.z[lip] + highZ) + 2 - z0;
        int size = Math.max(width, length);
        int[][] near = river.pointsNear(x0, z0, x0 + width, z0 + length);
        List<UndergroundRiver.Way> ways = river.waysNear(x0, z0, x0 + width, z0 + length);
        int[][] limits = planner.surface().limits(x0, z0, size, river.inflow);
        Column[][] raw = new Column[width][length];
        boolean[][] seen = new boolean[width][length];
        for (int i = 0; i < width; i++) {
            for (int j = 0; j < length; j++) {
                double ax = x0 + i + 0.5 - points.x[lip];
                double az = z0 + j + 0.5 - points.z[lip];
                double along = ax * dx + az * dz;
                // One column more all round, to work the outer ones out from.
                if (along < -back - 1.5 || along > front + 1.5 || Math.abs(az * dx - ax * dz) > half + 1.5) continue;
                seen[i][j] = true;
                Column column = shape(river, near, x0 + i, z0 + j);
                if (column != null && !column.solid) column = cross(river, column, x0 + i, z0 + j);
                column = remains(ways, way(river, ways, column, x0 + i, z0 + j), x0 + i, z0 + j);
                if (column != null && !column.solid) {
                    int needed = (column.wet() ? column.water : column.floor) + HEADROOM + 1;
                    if (limits[i][j] < needed) column = solid(column);
                    else if (limits[i][j] < column.roof) column = lower(column, limits[i][j]);
                }
                raw[i][j] = column;
            }
        }
        sinkPosts(raw);
        FallRelief.Site site = new FallRelief.Site(x0, z0, width, length, above, below);
        site.lava = river.lava();
        boolean[] known = new boolean[site.water.length];
        for (int i = 1; i < width - 1; i++) {
            for (int j = 1; j < length - 1; j++) {
                if (!seen[i][j] || !seen[i - 1][j] || !seen[i + 1][j] || !seen[i][j - 1] || !seen[i][j + 1]) continue;
                Column column = settle(raw, i, j, limits[i][j]);
                int c = i * length + j;
                known[c] = true;
                if (column == null || column.solid) {
                    // The rock around the cavern, which is filled in wherever it has to hold water.
                    site.holds[c] = Integer.MAX_VALUE;
                } else if (!column.wet()) {
                    site.holds[c] = column.low == NONE ? column.floor : NONE;
                } else {
                    site.water[c] = column.water;
                    site.bed[c] = column.floor;
                    site.roof[c] = column.roof;
                    site.fixed[c] = column.low != NONE || column.outside || column.face != null;
                    if (column.behind != NONE) {
                        site.hollowLow[c] = column.ledge + 1;
                        site.hollowHigh[c] = column.behind;
                    }
                }
            }
        }
        for (int c = length; c < known.length - length; c++) {
            // Beside columns that weren't worked out nothing may change.
            site.fixed[c] |= !known[c - 1] || !known[c + 1] || !known[c - length] || !known[c + length];
        }
        for (UndergroundRiver.Spring spring : river.springs) {
            if (site.inside(spring.x(), spring.z())) site.fixed[site.at(spring.x(), spring.z())] = true;
        }
        if (river.inflow != null) {
            for (int c = 0; c < site.fixed.length; c++) {
                site.fixed[c] |= river.inflow.contains(x0 + c / length, z0 + c % length);
            }
        }
        FallRelief.Taste taste = drop == null ? new FallRelief.Taste(0.9, 0.5, 0.4, 0.5) : switch (drop.kind()) {
            case CURTAIN -> new FallRelief.Taste(1.0, 0.6, 0.7, 0.6);
            case TWIN -> new FallRelief.Taste(1.0, 0.5, 0.3, 0.7);
            case TIERS -> new FallRelief.Taste(1.1, 0.5, 0.4, 0.4);
            case VEIL -> new FallRelief.Taste(0.7, 0.8, 0.75, 0.7);
            default -> new FallRelief.Taste(1.0, 0.6, 0.5, 0.6);
        };
        if (river.look(points.hall[lip]).theme() == UndergroundTheme.LUSH) taste = JungleFalls.lush(taste);
        return FallRelief.of(site, taste, WatercoursePlanner.mix(river.key ^ RELIEF_SALT, lip, above));
    }

    /** The river's columns in a square of land as the plan alone has them, the same for every chunk that asks. */
    static Column[][] planned(UndergroundRiver river, int x0, int z0, int size) {
        int[][] points = river.pointsNear(x0, z0, x0 + size - 1, z0 + size - 1);
        List<UndergroundRiver.Way> ways = river.waysNear(x0, z0, x0 + size - 1, z0 + size - 1);
        Column[][] columns = new Column[size][size];
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                Column column = way(river, ways, shape(river, points, x0 + i, z0 + j), x0 + i, z0 + j);
                columns[i][j] = remains(ways, column, x0 + i, z0 + j);
            }
        }
        return columns;
    }

    /**
     * One column as the plan alone has it, with the rock that crosses it, for {@link UndergroundFinds}.
     *
     * @param near the river's points around it, see {@link UndergroundRiver#pointsNear}
     */
    static Column planned(UndergroundRiver river, int[][] near, List<UndergroundRiver.Way> ways, int x, int z) {
        Column column = shape(river, near, x, z);
        if (column != null && !column.solid) column = cross(river, column, x, z);
        return remains(ways, way(river, ways, column, x, z), x, z);
    }

    /** The highest block a river means to open in each column of a chunk, or null when it opens none. */
    static int[][] tops(UndergroundRiver river, int x0, int z0) {
        if (!river.intersects(x0, z0, x0 + 15, z0 + 15)) return null;
        int[][] points = river.pointsNear(x0, z0, x0 + 15, z0 + 15);
        List<UndergroundRiver.Way> ways = river.waysNear(x0, z0, x0 + 15, z0 + 15);
        int[][] tops = new int[16][16];
        boolean any = false;
        for (int i = 0; i < 16; i++) {
            for (int j = 0; j < 16; j++) {
                Column column = way(river, ways, shape(river, points, x0 + i, z0 + j), x0 + i, z0 + j);
                tops[i][j] = column == null || column.solid ? NONE : column.roof;
                any |= tops[i][j] != NONE;
            }
        }
        return any ? tops : null;
    }

    private static Column solid(Column column) {
        return new Column(true, column.floor, NONE, NONE, column.roof, NONE, 0, NONE, column.look).near(column);
    }

    private static Column lower(Column column, int roof) {
        return new Column(false, column.floor, column.water, column.face == null ? NONE : column.spill, roof, column.behind, column.ledge,
                NONE, column.low, column.high, column.gem, column.look, column.natural, column.outside, false, column.face);
    }

    /**
     * Closes a river along each neighbouring chunk that was generated before rivers existed, or with other settings: it holds none of the
     * river's ground, so water carved up to it would run out into its caves.
     */
    private static void seal(Era era, Column[][] raw, ChunkPos chunk, Neighbours neighbours) {
        for (int[] side : SIDES) {
            ChunkAccess neighbour = neighbours.at(chunk.x() + side[0], chunk.z() + side[1]);
            if (neighbour == null || !era.strange(neighbour) && (!neighbour.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES)
                    || DONE.get(neighbour) != null)) {
                continue;
            }
            for (int i = 0; i < raw.length; i++) {
                for (int beyond = 0; beyond <= RING; beyond++) {
                    // From the last ring outside the chunk to the first column inside it.
                    int a = side[0] + side[1] < 0 ? beyond : raw.length - 1 - beyond;
                    int x = side[0] != 0 ? a : i;
                    int z = side[0] != 0 ? i : a;
                    if (raw[x][z] != null) raw[x][z] = solid(raw[x][z]);
                }
            }
        }
    }

    /**
     * The place of a column along one strand of the river.
     *
     * @param index  the point whose water it belongs to
     * @param behind the point nearest to it, which lies on the other side of a lip where that bends
     */
    private record Place(int index, double distance, double side, UndergroundRiver.Drop drop, int toLip, int behind) {
        /** Whether a lip that bends back leaves this place below it, beside the river above. */
        boolean bitten() {
            return drop != null && drop.hall() >= 0 && behind <= drop.lip() && index > drop.lip();
        }
    }

    /**
     * Finds a column's place along a strand, bent by the shape of the lips near it, or null where the strand has
     * nothing to say, such as beyond the open end of a side stream.
     */
    private static Place place(UndergroundRiver river, int strand, int[] near, double cx, double cz, double jag) {
        var points = river.points;
        int index = -1;
        double nearest = Double.MAX_VALUE;
        for (int i : near) {
            double dx = points.x[i] - cx;
            double dz = points.z[i] - cz;
            double square = dx * dx + dz * dz;
            if (square < nearest) {
                nearest = square;
                index = i;
            }
        }
        if (index < 0) return null;
        var line = river.strands.get(strand);
        double dx = cx - points.x[index];
        double dz = cz - points.z[index];
        double side = dz * points.dx[index] - dx * points.dz[index];
        double along = dx * points.dx[index] + dz * points.dz[index];
        // Which side of a lip a column lies on follows the lip's own line; anywhere else the bend changes nothing.
        double at = index + (index == line.to() ? Math.max(0, along) : 0);
        UndergroundRiver.Drop drop = points.drop[index] < 0 ? null : river.drops.get(points.drop[index]);
        if (drop != null) at += drop.shift(side, points.half[drop.lip()], jag);
        if (line.open() && at > line.to() + 0.5) return null;
        int moved = Math.clamp((int) Math.round(at), line.from(), line.to());
        int toLip = 9;
        if (drop != null && moved <= drop.lip()) {
            toLip = drop.lip() - moved;
            // The steps of a tiered fall have lips of their own.
            for (int i = moved; i < Math.min(line.to(), moved + 9); i++) {
                if (points.level[i + 1] < points.level[i]) {
                    toLip = Math.min(toLip, i - moved);
                    break;
                }
            }
        }
        return new Place(moved, Math.sqrt(nearest), side, drop, toLip, index);
    }

    /** What the plan makes of a column on its own, before the water beside it is looked at. */
    private static Column shape(UndergroundRiver river, int[][] near, int x, int z) {
        Column column = drawn(river, near, x, z);
        for (CaveFalls.Form form : river.forms) column = form.column(river, column, x, z);
        for (FrozenHalls.Frozen frozen : river.frozen) column = frozen.column(river, column, x, z);
        ColossalFalls.Fall pit = river.inflow == null ? null : river.inflow.pit();
        if (pit == null) return column;
        if (pit.hole(x, z)) {
            return new Column(false, pit.bed(x, z), pit.below, NONE, pit.sky(x, z), NONE, 0, NONE, NONE, 0, false, river.look(0),
                    Integer.MAX_VALUE, true, true);
        }
        // The river leaves on the other side, so only the hall itself ends at the rock under the lake above.
        if (column == null || column.solid) return column;
        if (pit.carries(x, z) && Math.hypot(x - pit.site.x(), z - pit.site.z()) < 90) return solid(column);
        // The roof rises towards the hole, so it opens into the hall like a bell.
        double away = pit.toHole(x, z);
        if (away > BELL || !column.wet() && !column.outside && column.floor < pit.below - 1) return column;
        int roof = pit.crust - 7 - (int) Math.round(away * away / 14 + 1.6 * UndergroundRiver.noise(river.key ^ SHAPE_SALT, x / 7.0, 7, z / 7.0));
        return roof <= column.roof ? column : new Column(false, column.floor, column.water, column.spill, roof, column.behind,
                column.ledge, column.spring, column.low, column.high, column.gem, column.look, column.natural, column.outside,
                column.sunk, column.face);
    }

    /** How far from the hole of a colossal fall the roof of its hall is raised. */
    private static final double BELL = 18;

    /** The noise that frays the lips of the falls. */
    static double fine(UndergroundRiver river, int x, int z) {
        return UndergroundRiver.noise((river.key ^ SHAPE_SALT) + 1, x / 3.5, 0, z / 3.5);
    }

    /** What the river's points and halls make of a column, without the falls that were made anew. */
    static Column drawn(UndergroundRiver river, int[][] near, int x, int z) {
        double cx = x + 0.5;
        double cz = z + 0.5;
        var points = river.points;
        long seed = river.key ^ SHAPE_SALT;
        double broad = UndergroundRiver.noise(seed, x / 9.0, 0, z / 9.0);
        double fine = UndergroundRiver.noise(seed + 1, x / 3.5, 0, z / 3.5);

        // The strand whose water comes closest. A side stream only counts within its own banks.
        Place place = null;
        double margin = Double.MAX_VALUE;
        for (int s = 0; s < near.length; s++) {
            if (near[s].length == 0) continue;
            Place found = place(river, s, near[s], cx, cz, fine);
            if (found == null) continue;
            double beyond = found.distance - points.half[found.bitten() ? found.behind : found.index];
            if (s > 0 && found.distance > points.wall[found.index] + UndergroundRiver.SHELL) continue;
            if (beyond < margin) {
                margin = beyond;
                place = found;
            }
        }

        UndergroundRiver.Hall hall = null;
        double share = Double.MAX_VALUE;
        double angle = 0;
        double away = 0;
        boolean shell = false;
        for (UndergroundRiver.Hall other : river.halls) {
            double hx = cx - other.x();
            double hz = cz - other.z();
            double distance = Math.hypot(hx, hz);
            if (distance > other.rim().reach() + UndergroundRiver.SHELL + 3) continue;
            double way = Math.atan2(hz, hx);
            double rim = other.rim().at(way);
            double bent = Math.max(0, distance + broad * 2 + fine * 0.8);
            shell |= bent < rim + UndergroundRiver.SHELL;
            if (bent < rim && bent / rim < share) {
                hall = other;
                share = bent / rim;
                angle = way;
                away = bent;
            }
        }

        double wall = 0;
        boolean passage = false;
        if (place != null) {
            // A lip that bends back into the rock takes its width along, or the rock would close its ends.
            int wide = place.bitten() ? place.behind : place.index;
            wall = Math.max(points.half[wide] + 1.2, points.wall[wide] + broad * 1.6 + fine * 0.6);
            passage = place.distance < wall;
            shell |= place.distance < wall + UndergroundRiver.SHELL;
        }
        UndergroundRiver.Drop landing = landing(river, cx, cz, fine);
        if (landing != null && !(passage && points.level[place.index] != landing.pool())) {
            // Whatever the hall is like there, the water of a side stream has a pool to fall into and a way to the lake.
            hall = river.halls.get(landing.hall());
            double hx = cx - hall.x();
            double hz = cz - hall.z();
            angle = Math.atan2(hz, hx);
            away = Math.hypot(hx, hz);
            share = Math.min(0.9, away / hall.rim().at(angle));
            UndergroundTheme.Look stone = look(river, place, hall, share, x, z);
            int top = Math.max(hall.roof(angle, share), landing.upper() + points.roof[landing.lip()]);
            return lake(river, hall, place, 0, share, angle, away, top, fine, broad, cx, cz, stone,
                    new Column(true, hall.pool(), NONE, NONE, hall.pool() + 1, NONE, 0, NONE, stone));
        }
        if (!shell || place == null && hall == null) return null;
        UndergroundTheme.Look look = look(river, place, hall, share, x, z);
        int level = place == null ? hall.pool() : points.level[place.index];
        Column rock = new Column(true, level, NONE, NONE, level + 1, NONE, 0, NONE, look);
        if (hall == null && !passage) return rock;

        int roof = NONE;
        boolean flooded = false;
        if (passage) {
            int height = points.roof[place.index];
            double t = place.distance / wall;
            flooded = height == 0 && hall == null;
            roof = level + (int) Math.round(height * Math.sqrt(1 - t * t) + (height == 0 ? 0 : fine * 1.2));
            if (place.bitten()) {
                roof = points.level[place.behind]
                        + (int) Math.round(points.roof[place.behind] * Math.sqrt(1 - t * t) + fine * 1.2);
            }
        }
        if (hall != null) {
            int dome = hall.roof(angle, share) + (int) Math.round(fine * (look.ledge() > 1 ? 0.4 : 1.5));
            roof = Math.max(roof, look.ledge(hall.pool(), dome, broad * 1.5));
        }

        // Above its fall the river runs on a promontory or a cliff; everywhere else in a hall the lake decides.
        boolean above = place != null && level > (hall == null ? level : hall.pool())
                && (passage || !hall.wraps() && place.drop != null && place.drop.hall() >= 0
                && river.halls.get(place.drop.hall()) == hall && place.index <= place.drop.lip());
        if (hall == null || above || passage && level != hall.pool()) {
            return flooded ? tunnel(points, place, level, look, rock) : passage(river, place, level, roof, wall, fine, broad, look, rock);
        }
        return lake(river, hall, place, passage || place != null && level == hall.pool() ? margin : Double.MAX_VALUE,
                share, angle, away, roof, fine, broad, cx, cz, look, rock);
    }

    /** A passage filled with water to its roof. */
    private static Column tunnel(UndergroundRiver.Points points, Place place, int level, UndergroundTheme.Look look,
                                 Column rock) {
        double t = place.distance / points.half[place.index];
        if (t >= 1) return rock;
        int deep = 2 + (int) Math.round(points.depth[place.index] * (1 - t * t));
        return new Column(false, level - deep, level, NONE, level, NONE, 0, NONE, look);
    }

    /** A column of a passage, or of the river above a fall. */
    private static Column passage(UndergroundRiver river, Place place, int level, int roof, double wall, double fine,
                                  double broad, UndergroundTheme.Look look, Column rock) {
        var points = river.points;
        int index = place.index;
        double half = points.half[place.bitten() ? place.behind : index];
        double distance = place.distance;
        int toLip = place.toLip;
        UndergroundRiver.Drop fall = place.drop != null && place.drop.hall() >= 0 && index <= place.drop.lip()
                ? place.drop : null;
        boolean twin = fall != null && fall.kind() == UndergroundRiver.Fall.TWIN && toLip <= 3
                && distance < Math.max(1.4, half * 0.22);
        boolean isle = distance < points.isle[index] + fine * 0.5 && points.isle[index] > 0;
        boolean boulder = toLip > 1 && points.rough[index] > 0 && fine > 1 - points.rough[index] * 2.2
                && !runs(river, place);
        // Shores wander, except beside a lip, where they frame the fall.
        double edge = distance - half - (toLip < 4 ? 0 : fine * 0.7);
        // However narrow, the water stays in one piece where it runs slanting across the blocks.
        if (distance < THREAD) edge = Math.min(edge, 0);
        boolean veil = fall != null && fall.kind() == UndergroundRiver.Fall.VEIL && toLip < 4;
        if (edge <= 0 && !twin && !isle && !boulder) {
            double across = Math.min(1, distance / half);
            int deep = 1 + (int) ((points.depth[index] - 1) * (1 - across * across) + 0.5);
            if (toLip < 5) deep = 1;
            int behind = NONE;
            if (veil) {
                int top = Math.min(fall.pool() + 5 + hollow(fall) - toLip / 2, level - 4);
                if (top >= fall.pool() + 2) behind = top;
            }
            return new Column(false, level - deep, level, NONE, Math.max(roof, level + HEADROOM), behind,
                    behind == NONE ? 0 : fall.pool(), NONE, look);
        }
        double shore = Math.max(1, wall - half);
        double excess = Math.max(0, edge);
        double rise = twin ? 1.3 : isle ? 0.6 + (points.isle[index] - distance) * 0.7 : boulder ? fine
                : excess * 0.22 + Math.pow(Math.max(0, excess - shore), 1.6)
                + Math.max(0, broad) * Math.min(1.5, excess * 0.5);
        int floor = level + (int) rise;
        if (roof < floor + HEADROOM) return rock;
        // The hollow behind a veil opens at both sides of the sheet.
        if (veil && edge < 2.5) {
            int top = Math.min(fall.pool() + 4 + hollow(fall) - toLip / 2, level - 4);
            if (top >= fall.pool() + 2) {
                return new Column(false, floor, NONE, NONE, roof, top, fall.pool(), NONE, look);
            }
        }
        return new Column(false, floor, NONE, NONE, roof, NONE, 0, NONE, look);
    }

    /** How far below a lip its falling water needs open water to land in. */
    private static final int LANDING = 3;
    /** Half the width the water keeps at the least. */
    private static final double THREAD = 0.95;
    private static final long THREAD_SALT = 0x546872656164L;

    /**
     * Whether rapids keep a place clear of boulders: right below a lip, where a boulder would be raised to hold the
     * water above it and close the fall, and along a thread that winds through them, so they never dam the river.
     */
    private static boolean runs(UndergroundRiver river, Place place) {
        var points = river.points;
        int index = place.index;
        for (int i = index; i > Math.max(0, index - LANDING); i--) {
            if (points.level[i - 1] > points.level[i]) return true;
        }
        double half = points.half[index];
        double middle = half * 0.45 * UndergroundRiver.noise(river.key ^ THREAD_SALT, index / 6.0, 0, 0);
        return Math.abs(place.side - middle) < Math.max(1.1, half * 0.35);
    }

    /** How much higher than usual the hollow behind a great veil is. */
    private static int hollow(UndergroundRiver.Drop fall) {
        return Math.max(0, fall.height() - 24) / 7;
    }

    /** A column of a hall's floor: its lake, terraces, islands, pillars and shore. */
    private static Column lake(UndergroundRiver river, UndergroundRiver.Hall hall, Place place, double channel,
                               double share, double angle, double away, int roof, double fine, double broad, double cx,
                               double cz, UndergroundTheme.Look look, Column rock) {
        double raised = 0;
        double flare = 0;
        for (UndergroundRiver.Rock stone : river.rocks) {
            double beyond = Math.hypot(stone.x() - cx, stone.z() - cz) - stone.radius() + fine * 0.6;
            if (stone.pillar()) {
                if (beyond <= 0) return rock;
                if (beyond < 3) flare = Math.max(flare, (3 - beyond) * (3 - beyond) * 0.5);
            } else if (beyond < 0) {
                raised = Math.max(raised, river.lava() ? LavaFalls.crag(stone, beyond)
                        : 1 + stone.height() * Math.min(1, -beyond / stone.radius() * 1.4));
            }
        }
        roof -= (int) flare;
        int pool = hall.pool();
        double shore = hall.lakeAt(angle);
        double landing = river.pools.beyond(cx, cz, fine);
        // An island gives way to the pool a stair of basins runs down to, or its water would end there.
        if (landing <= 0) raised = 0;
        double basin = Math.min(basin(river, hall, cx, cz, fine), landing);
        UndergroundPools.Spot spot = river.pools.at(cx, cz, fine);
        if (spot != null && spot.depth() > 0) {
            if (roof < spot.level() + HEADROOM + 1) return rock;
            return new Column(false, spot.level() - spot.depth(), spot.level(), NONE, roof, NONE, 0, NONE, look);
        }
        boolean mound = spot != null && spot.level() > pool;
        channel = Math.min(channel, basin);
        double edge = Math.min(away - shore - fine * 0.7, channel);

        // Steps of shallow pools climb one side, clear of the river's own way through.
        if (hall.terraces() > 0 && !mound && channel > 3.5 && raised == 0 && flare < 1 && share < 0.93) {
            double climb = Math.cos(angle - hall.terraceAngle()) * share * 1.25 + broad * 0.22 + fine * 0.08;
            int step = Math.min(hall.terraces(), (int) Math.floor((climb - 0.18) * 5));
            if (step > 0) {
                int level = pool + 2 * step;
                // Rims of rock hold some of each step's edge, so it spills in several places instead of all along.
                double part = (climb - 0.18) * 5 - Math.floor((climb - 0.18) * 5);
                boolean rim = step < hall.terraces() && part > 0.8 || part < 0.2 && broad + fine * 0.6 > 0;
                if (roof < level + HEADROOM + 1) return rock;
                return rim ? new Column(false, level, NONE, NONE, roof, NONE, 0, NONE, look)
                        : new Column(false, level - 1 - (part > 0.35 && part < 0.7 ? 1 : 0), level, NONE, roof, NONE, 0,
                        NONE, look);
            }
        }

        if (edge <= 0 && raised == 0 && flare < 2 && !mound) {
            double t = Math.min(1, away / Math.max(1, shore));
            int most = 3 + (int) (hall.rim().radius() / 7);
            int deep = 1 + (int) Math.round(Math.max(channel <= 0 ? 1 : 0, (most - 1) * (1 - t * t) + broad * 0.8));
            if (basin < -1.5) deep = Math.max(deep, 3);
            return new Column(false, pool - Math.max(1, deep), pool, NONE, Math.max(roof, pool + HEADROOM), NONE, 0,
                    NONE, look);
        }
        double excess = Math.max(0, edge);
        double steep = Math.max(0, share - 0.86) * hall.rim().radius();
        double rise = raised + flare + (raised > 0 ? 0 : excess * 0.2 + Math.pow(steep, 1.5)
                + Math.max(0, broad) * Math.min(2.5, excess * 0.45));
        if (look.theme() == UndergroundTheme.LIMESTONE && raised == 0 && !mound && channel > 3.5) {
            rise += TravertineFalls.flowstone(river.key, (1 - share) * hall.rim().radius(), excess, cx, cz);
        }
        int floor = look.ledge(pool, pool + (int) rise, fine);
        if (mound) floor = Math.max(floor, spot.level());
        return roof < floor + HEADROOM ? rock : new Column(false, floor, NONE, NONE, roof, NONE, 0, NONE, look);
    }

    /**
     * How far a place in a hall lies outside the water its falls land in, negative inside it: under each lip a pool as
     * wide as the sheet, or dry ground would stand up in its place, and from there a channel on to the lake.
     */
    private static double basin(UndergroundRiver river, UndergroundRiver.Hall hall, double cx, double cz, double fine) {
        double nearest = Double.MAX_VALUE;
        for (UndergroundRiver.Drop drop : river.drops) {
            if (drop.hall() < 0 || river.halls.get(drop.hall()) != hall) continue;
            int lip = drop.lip();
            double dx = cx - river.points.x[lip];
            double dz = cz - river.points.z[lip];
            double along = dx * river.points.dx[lip] + dz * river.points.dz[lip];
            if (along < -9 || along > 60) continue;
            double side = Math.abs(dz * river.points.dx[lip] - dx * river.points.dz[lip]);
            double half = river.points.half[lip] + 1;
            // Straight out from the lip for as far as it bends, then rounded off.
            double past = Math.max(0, along - 3) / (2 + half * 0.8);
            double pool = past < 1 ? side - half * Math.sqrt(1 - past * past) : Double.MAX_VALUE;
            double brook = along < 0 ? Double.MAX_VALUE : side - Math.min(half, 1.3 + half * 0.25) + fine * 0.6;
            double toMiddle = Math.hypot(cx - hall.x(), cz - hall.z());
            // The channel ends in the lake, not on its far shore.
            if (brook < pool && toMiddle > Math.hypot(river.points.x[lip] - hall.x(), river.points.z[lip] - hall.z())) {
                brook = Double.MAX_VALUE;
            }
            nearest = Math.min(nearest, Math.min(pool, brook));
        }
        if (river.inflow != null && hall == river.halls.getFirst()) {
            nearest = Math.min(nearest, river.inflow.away(cx, cz) - SINK_POOL + fine * 0.6);
        }
        return nearest;
    }

    /** How far before the lip of a side stream its landing begins, and how far beyond it that can reach. */
    private static final double BEFORE_LIP = 0.5;
    private static final double LANDING_REACH = 40;

    /**
     * The side stream whose water lands at a place or runs on from there to the lake, or null. A hall's ragged wall,
     * or the cliff the river itself runs on, can stand right in front of such a stream.
     */
    private static UndergroundRiver.Drop landing(UndergroundRiver river, double cx, double cz, double fine) {
        var points = river.points;
        for (int s = 1; s < river.strands.size(); s++) {
            var strand = river.strands.get(s);
            if (!strand.open()) continue;
            int lip = strand.to();
            double dx = cx - points.x[lip];
            double dz = cz - points.z[lip];
            if (Math.abs(dx) > LANDING_REACH || Math.abs(dz) > LANDING_REACH) continue;
            UndergroundRiver.Drop drop = river.drops.get(points.drop[lip]);
            double side = dz * points.dx[lip] - dx * points.dz[lip];
            double along = dx * points.dx[lip] + dz * points.dz[lip]
                    + drop.shift(side, points.half[lip], fine) - BEFORE_LIP;
            if (along <= 0) continue;
            UndergroundRiver.Hall hall = river.halls.get(drop.hall());
            // Past the lake its water has long been reached.
            if (Math.hypot(cx - hall.x(), cz - hall.z())
                    > Math.hypot(points.x[lip] - hall.x(), points.z[lip] - hall.z()) + 2) {
                continue;
            }
            double half = points.half[lip] + 1;
            double past = Math.max(0, along - 3) / (2 + half * 0.8);
            if (past < 1 && Math.abs(side) < half * Math.sqrt(1 - past * past)) return drop;
            if (Math.abs(side) < Math.min(half, 1.3 + half * 0.25) - fine * 0.4
                    && Math.hypot(cx - hall.x(), cz - hall.z()) > hall.lakeAt(Math.atan2(cz - hall.z(), cx - hall.x())) - 1) {
                return drop;
            }
        }
        return null;
    }

    /** Opens the galleries and skylights that lead in from the land. */
    private static Column way(UndergroundRiver river, List<UndergroundRiver.Way> ways, Column column, int x, int z) {
        double cx = x + 0.5;
        double cz = z + 0.5;
        if (column != null && !column.solid) {
            for (UndergroundRiver.Shaft shaft : river.shafts) {
                double away = Math.hypot(cx - shaft.x(), cz - shaft.z());
                if (away < 12 && away < shaft.rim().at(Math.atan2(cz - shaft.z(), cx - shaft.x()))) {
                    column = column.raised(shaft.top(), shaft.natural());
                }
            }
        }
        for (UndergroundRiver.Way way : ways) {
            int index = -1;
            double nearest = Double.MAX_VALUE;
            for (int i = 0; i < way.size(); i++) {
                double dx = way.x()[i] - cx;
                double dz = way.z()[i] - cz;
                double square = dx * dx + dz * dz;
                if (square < nearest) {
                    nearest = square;
                    index = i;
                }
            }
            double distance = Math.sqrt(nearest);
            if (way.mouth() != null && distance <= way.reach(index)) {
                Column mouth = way.mouth().column(way, river.seeps, column, index, x, z, river.look(way.hall()));
                boolean shaped = mouth != column;
                column = mouth;
                if (shaped || index >= way.mouth().from()) continue;
            }
            if (distance > way.half()[index] + 5) continue;
            long seed = river.key ^ WAY_SALT;
            double broad = UndergroundRiver.noise(seed, x / 7.0, way.floor()[index] / 9.0, z / 7.0);
            double fine = UndergroundRiver.noise(seed + 1, x / 3.0, way.floor()[index] / 5.0, z / 3.0);
            double wall = Math.max(1.6, way.half()[index] + broad * 1.3 + fine * 0.6);
            UndergroundTheme.Look look = river.look(way.hall());
            int natural = index < way.inner() ? Integer.MAX_VALUE : NONE;
            if (distance >= wall) {
                // Walls beside the hall wear its rock too.
                if (column == null && natural != NONE && distance < wall + 2) {
                    column = new Column(true, way.floor()[index], NONE, NONE, way.floor()[index] + 1, NONE, 0, NONE, look);
                }
                continue;
            }
            double t = distance / wall;
            int floor = way.floor()[index] + (t > 0.7 ? (int) Math.round((t - 0.7) * 5 + Math.max(0, fine)) : 0);
            boolean sky = way.sky()[index] != NONE;
            int roof = sky ? way.sky()[index] : way.floor()[index] + Math.max(t < 0.6 ? 3 : 2,
                    (int) Math.round(way.height()[index] * Math.sqrt(1 - t * t) + fine));
            if (roof < floor + HEADROOM) continue;
            if (column == null || column.solid) {
                double bent = 0;
                UndergroundRiver.Seep pool = null;
                for (UndergroundRiver.Seep seep : river.seeps) {
                    if (Math.abs(way.floor()[index] - seep.level()) > 1 || floor > seep.level()) continue;
                    double rim = seep.rim().at(Math.atan2(cz - seep.z(), cx - seep.x()));
                    bent = (Math.hypot(cx - seep.x(), cz - seep.z()) + fine * 0.5) / rim;
                    if (bent < 1) pool = seep;
                    if (bent < 1) break;
                }
                if (pool != null) {
                    column = new Column(false, pool.level() - (bent < 0.55 ? 2 : 1), pool.level(), NONE,
                            Math.max(roof, pool.level() + HEADROOM), NONE, 0, NONE, NONE, 0, false, look, natural, sky,
                            false);
                    continue;
                }
                column = new Column(false, floor, NONE, NONE, roof, NONE, 0, NONE, NONE, 0, false, look, natural, sky, false);
            } else if (column.wet()) {
                column = column.raised(roof, column.natural);
            } else {
                column = new Column(false, Math.min(column.floor, floor), NONE, NONE, Math.max(column.roof, roof),
                        column.behind, column.ledge, NONE, column.low, column.high, column.gem, column.look,
                        column.natural, column.outside, false);
            }
        }
        return UndergroundFinds.level(river, UndergroundRooms.shape(river, UndergroundTreasure.level(river, column, x, z), x, z), x, z);
    }

    /** Sinks what is left of a gallery's old water into its ground. */
    private static Column remains(List<UndergroundRiver.Way> ways, Column column, int x, int z) {
        if (column == null || column.solid || column.wet() || column.behind != NONE || column.low != NONE) return column;
        // Out under the open sky a puddle looks like stray water.
        if (column.outside) return column;
        for (UndergroundRiver.Way way : ways) {
            if (way.mouth() == null) continue;
            for (var puddle : way.mouth().remains()) {
                if (puddle.x() != x || puddle.z() != z) continue;
                return new Column(false, column.floor - 1, column.floor, NONE, column.roof, NONE, 0, NONE, column.look)
                        .near(column);
            }
        }
        return column;
    }

    /** Puts a source in the rock over some of the puddles of a gallery, high enough that rock closes it in. */
    private static void trickles(List<UndergroundRiver.Way> ways, Column[][] field, int[][] limits, ChunkPos chunk) {
        for (UndergroundRiver.Way way : ways) {
            if (way.mouth() == null) continue;
            for (var puddle : way.mouth().remains()) {
                int i = puddle.x() - chunk.getMinBlockX() + 1;
                int j = puddle.z() - chunk.getMinBlockZ() + 1;
                if (puddle.spring() == NONE || i < 0 || i > 17 || j < 0 || j > 17) continue;
                Column column = field[i][j];
                if (column == null || !column.wet() || column.outside || column.spill != NONE || column.low != NONE
                        || column.spring != NONE || column.behind != NONE || column.roof >= puddle.spring()
                        || puddle.spring() > column.water + 14
                        || limits[i + RING - 1][j + RING - 1] < puddle.spring() + 2) {
                    continue;
                }
                field[i][j] = new Column(false, column.floor, column.water, NONE, puddle.spring() - 1, NONE, 0,
                        puddle.spring(), column.look).near(column);
            }
        }
    }

    /** Puts an arch or a giant crystal across a column's open space. */
    private static Column cross(UndergroundRiver river, Column column, int x, int z) {
        if (column.face != null) return column;
        for (UndergroundRiver.Beam beam : river.beams) {
            double dx = beam.x1() - beam.x0();
            double dz = beam.z1() - beam.z0();
            double length = dx * dx + dz * dz;
            double at = Math.clamp(((x + 0.5 - beam.x0()) * dx + (z + 0.5 - beam.z0()) * dz) / length, 0, 1);
            double beside = Math.hypot(beam.x0() + dx * at - x - 0.5, beam.z0() + dz * at - z - 0.5);
            // An arch is thickest where it meets the walls; a crystal narrows to its tip.
            double radius = beam.radius() * (beam.crystal() ? 1 - 0.55 * at : 0.8 + 1.1 * Math.abs(at - 0.5));
            if (beside >= radius) continue;
            double slope = (beam.y1() - beam.y0()) / Math.sqrt(length);
            double thick = Math.sqrt(radius * radius - beside * beside) * Math.sqrt(1 + slope * slope);
            if (!beam.crystal()) thick *= 0.75;
            double middle = beam.y0() + (beam.y1() - beam.y0()) * at + beam.rise() * 4 * at * (1 - at);
            int low = (int) Math.round(middle - thick);
            int high = (int) Math.round(middle + thick);
            if (high <= column.floor || low > column.roof || column.behind != NONE) continue;
            // Water keeps its surface: a crystal may stand in a lake, but nothing lies just over it.
            if (column.wet() && low > column.water && low <= column.water + HEADROOM) continue;
            // Nor does anything dam the river on its way or stop it from pouring over a lip.
            if (column.wet() && low <= column.water && high >= column.water && onItsWay(river, x, z)) continue;
            return column.crossed(Math.max(low, column.floor + 1), Math.min(high, column.roof), beam.crystal());
        }
        CaveRings rings = river.rings;
        return rings == null ? column : rings.across(column, x, z);
    }

    /** Whether a place lies in the river's own channel, not off to a side in a lake it runs through. */
    static boolean onItsWay(UndergroundRiver river, int x, int z) {
        var points = river.points;
        for (int i = 0; i < points.size(); i++) {
            double reach = points.half[i] + 1;
            double dx = x + 0.5 - points.x[i];
            double dz = z + 0.5 - points.z[i];
            if (dx * dx + dz * dz < reach * reach) return true;
        }
        return false;
    }

    /** The look of a column; two looks meet in ragged patches rather than along a line. */
    private static UndergroundTheme.Look look(UndergroundRiver river, Place place, UndergroundRiver.Hall hall, double share,
                                          int x, int z) {
        double shift = UndergroundRiver.noise(river.key ^ ROCK_SALT, x / 5.0, 0, z / 5.0);
        if (place == null || hall != null && share < 0.9 + shift * 0.2) return river.look(river.halls.indexOf(hall));
        var line = river.strands.getFirst();
        for (var strand : river.strands) if (place.index >= strand.from() && place.index <= strand.to()) line = strand;
        return river.look(river.points.hall[Math.clamp(place.index + (int) (shift * 14), line.from(), line.to())]);
    }

    /**
     * Gives a column of water that stands alone, with a fall on all four sides, the level of the water around it. Where
     * the edge of a lip is uneven it would be left as a post of rock with one block of water on top.
     */
    private static void sinkPosts(Column[][] raw) {
        for (int i = 1; i < raw.length - 1; i++) {
            for (int j = 1; j < raw[i].length - 1; j++) {
                Column column = raw[i][j];
                if (column == null || !column.wet() || column.face != null) continue;
                Column around = null;
                int falls = 0;
                for (int[] side : SIDES) {
                    Column beside = raw[i + side[0]][j + side[1]];
                    if (beside == null || !beside.wet() || beside.water > column.water - 2) break;
                    if (around == null || beside.water > around.water) around = beside;
                    falls++;
                }
                if (falls < SIDES.length) continue;
                raw[i][j] = new Column(false, around.floor, around.water, NONE, column.roof, NONE, 0, NONE,
                        column.look).near(column);
            }
        }
    }

    /** Fits a column to the water beside it: beds stay above lower water, shores hold it, falls have room to pour. */
    private static Column settle(Column[][] raw, int i, int j, int limit) {
        Column column = raw[i][j];
        // Water that runs down a slope of rock was settled when that was drawn.
        if (column != null && column.face != null) return column;
        int highest = NONE;
        int lowest = Integer.MAX_VALUE;
        Column beside = null;
        for (int[] side : SIDES) {
            Column neighbour = raw[i + side[0]][j + side[1]];
            if (neighbour == null || !neighbour.wet()) continue;
            beside = neighbour;
            highest = Math.max(highest, neighbour.water);
            if (neighbour.face != null && (column == null || !column.wet())) highest = Math.max(highest, neighbour.face.hold());
            lowest = Math.min(lowest, neighbour.water);
        }
        // Natural ground beside the water, which may need filling to hold it.
        if (column == null) return beside == null ? null : solid(beside);
        if (column.solid || beside == null) return column;
        // The hollow behind a veil closes beside a pool that stands higher than its ground, or it would drain it.
        if (column.behind != NONE && highest > column.ledge && drains(raw, i, j, column)) {
            column = new Column(false, column.floor, column.water, column.spill, column.roof, NONE, 0, column.spring,
                    column.low, column.high, column.gem, column.look, column.natural, column.outside, false);
        }
        if (column.wet()) {
            int bed = lowest < column.water ? Math.max(column.floor, lowest + 1) : column.floor;
            // A pool spills over rock a block under its surface, and never stands open to the side deeper than that.
            if (lowest < column.water - 1) bed = Math.max(bed, column.water - 1);
            if (highest <= column.water) {
                // Two surfaces a single block apart leave no room for a fall between them.
                if (bed >= column.water) return dry(column, column.water);
                return new Column(false, bed, column.water, NONE, column.roof, column.behind, column.ledge, NONE,
                        column.low, column.high, column.gem, column.look, column.natural, column.outside, false);
            }
            if (highest == column.water + 1 || !pours(raw, i, j, highest)) return dry(column, highest);
            if (limit < highest + HEADROOM) return solid(column);
            return new Column(false, Math.min(bed, column.water - 1), column.water, highest,
                    Math.max(column.roof, highest + HEADROOM), NONE, 0, NONE, column.look).near(column);
        }
        return dry(column, Math.max(column.floor, highest));
    }

    /** Whether higher water beside a column is open at its surface, not under an arch that stands in it. */
    private static boolean pours(Column[][] raw, int i, int j, int surface) {
        for (int[] side : SIDES) {
            Column neighbour = raw[i + side[0]][j + side[1]];
            if (neighbour != null && neighbour.wet() && neighbour.water == surface && neighbour.still(surface)) return true;
        }
        return false;
    }

    private static boolean drains(Column[][] raw, int i, int j, Column column) {
        for (int[] side : SIDES) {
            Column neighbour = raw[i + side[0]][j + side[1]];
            if (neighbour != null && neighbour.wet() && neighbour.water > column.ledge
                    && neighbour.floor < column.behind) {
                return true;
            }
        }
        return false;
    }

    /** A column of plain ground up to a height. */
    private static Column dry(Column column, int floor) {
        if (column.roof < floor + HEADROOM) return solid(column);
        // Ground raised beside a lip keeps its hollow: the water it holds stands well above that.
        Column ground = new Column(false, floor, NONE, NONE, column.roof, column.behind, column.ledge, NONE,
                column.look).near(column);
        return column.low == NONE || column.high <= floor ? ground
                : ground.crossed(Math.max(column.low, floor + 1), column.high, column.gem);
    }

    /** Opens the chimneys of the thin falls and closes the rock around their sources. */
    private static void springs(UndergroundRiver river, Column[][] field, int[][] limits, ChunkPos chunk) {
        for (UndergroundRiver.Spring spring : river.springs) {
            int i = spring.x() - chunk.getMinBlockX() + 1;
            int j = spring.z() - chunk.getMinBlockZ() + 1;
            if (i < 0 || i > 17 || j < 0 || j > 17) continue;
            Column column = field[i][j];
            if (column == null || !column.wet() || column.spill != NONE || column.water < spring.pool()
                    || limits[i + RING - 1][j + RING - 1] < spring.y() + 2 || column.roof >= spring.y()
                    || column.low != NONE) {
                continue;
            }
            field[i][j] = new Column(false, column.floor, column.water, NONE, spring.y() - 1, column.behind,
                    column.ledge, spring.y(), column.look).near(column);
        }
    }

    /** How deep the water under a circle fall is at least: enough to fall into from any height. */
    private static final int CIRCLE_POOL = 4;

    /** The lake of the first hall under the hole of a circle fall, where nothing else may stand. */
    private static Column pool(UndergroundRiver river, Column column) {
        int water = river.halls.getFirst().pool();
        int floor = column == null || !column.wet() || column.water != water ? water - CIRCLE_POOL : Math.min(column.floor, water - CIRCLE_POOL);
        int roof = column == null || column.solid ? water + HEADROOM + 1 : Math.max(column.roof, water + HEADROOM + 1);
        return new Column(false, floor, water, NONE, roof, NONE, 0, NONE, river.look(0));
    }

    /** Lets the watercourse that feeds the river from above fall through the hall to its lake. */
    private static void sink(UndergroundRiver.Inflow inflow, Column[][] raw, Column[][] field, int x0, int z0) {
        for (int i = 0; i < field.length; i++) {
            for (int j = 0; j < field.length; j++) {
                Column column = field[i][j];
                if (!inflow.contains(x0 + i, z0 + j) || column == null || !column.wet()
                        || column.water != inflow.sink().floor()) {
                    continue;
                }
                if (inflow.circle() != null) {
                    // The surface makes all there is over the water.
                    field[i][j] = new Column(false, column.floor, column.water, NONE, column.water,
                            NONE, 0, NONE, NONE, 0, false, column.look, column.natural, column.outside, true);
                    continue;
                }
                // Open as high as the hall beside it, whose roof would otherwise be closed against the falling water.
                int roof = column.roof;
                for (int[] side : SIDES) {
                    Column beside = raw[i + RING - 1 + side[0]][j + RING - 1 + side[1]];
                    if (beside != null && !beside.solid) roof = Math.max(roof, beside.roof);
                }
                // The bed the watercourse itself lays under its shaft.
                field[i][j] = new Column(false, column.water - 2, column.water, NONE, Math.min(roof, inflow.top() - 1),
                        NONE, 0, NONE, NONE, 0, false, column.look, column.natural, column.outside,
                        inflow.sink().pours(x0 + i, z0 + j));
            }
        }
    }

    /** Writes the columns of one chunk, into a world being generated or back into a complete chunk. */
    private static final class Carver implements SulfurFalls.Site {
        private final BlockGetter level;
        private final Column[][] field;
        private final int x0;
        private final int z0;
        private final UndergroundRiver river;
        private final List<UndergroundRiver.Way> ways;
        private final java.util.function.BiConsumer<BlockPos, BlockState> writer;
        private final java.util.function.Consumer<BlockPos> ticker;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private final BlockPos.MutableBlockPos other = new BlockPos.MutableBlockPos();
        private final BlockState source;
        private final BlockState falling;
        private final BlockState spill;
        /** How close the lava is, while a chunk of a river of lava is carved, or null. */
        private LavaFalls.Heat heat;
        private int written;

        Carver(BlockGetter level, Column[][] field, ChunkPos chunk, UndergroundRiver river,
               java.util.function.BiConsumer<BlockPos, BlockState> writer,
               java.util.function.Consumer<BlockPos> ticker) {
            this.level = level;
            this.field = field;
            this.river = river;
            this.writer = writer;
            this.ticker = ticker;
            x0 = chunk.getMinBlockX();
            z0 = chunk.getMinBlockZ();
            ways = river.waysNear(x0, z0, x0 + 15, z0 + 15);
            source = river.lava() ? LavaFalls.STILL : WATER;
            falling = river.lava() ? LavaFalls.FALLING : FALLING;
            spill = river.lava() ? LavaFalls.SPILL : SPILL;
        }

        @Override
        public void set(int x, int y, int z, BlockState state) {
            writer.accept(pos.set(x, y, z), state);
            written++;
        }

        @Override
        public BlockState get(int x, int y, int z) {
            return level.getBlockState(pos.set(x, y, z));
        }

        void carve() {
            if (river.lava()) {
                heat = new LavaFalls.Heat(river, x0, z0);
                // All of the water goes before any of the lava comes.
                for (int i = 0; i < 256; i++) if (field[(i >> 4) + 1][(i & 15) + 1] != null) quench(i >> 4, i & 15);
            }
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    dam(dx, dz);
                    if (field[dx + 1][dz + 1] == null) continue;
                    if (pit(dx, dz)) {
                        // Its bed ends over the deeper water of the hall in places.
                        hold(dx, dz);
                        continue;
                    }
                    quench(dx, dz);
                    open(dx, dz);
                    hold(dx, dz);
                }
            }
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    if (field[dx + 1][dz + 1] == null || pit(dx, dz)) continue;
                    dress(dx, dz);
                    grow(dx, dz);
                    overgrow(dx, dz);
                }
            }
            SharpDetails.lay(river, ways, field, x0, z0, level, writer);
            UndergroundTreasure.furnish(river, field, x0, z0, level, writer, false);
            UndergroundRooms.furnish(river, field, x0, z0, level, writer, false);
            UndergroundFinds.furnish(river, field, x0, z0, level, writer, false);
            FrozenHalls.paint(this, river, field, x0, z0);
            if (level instanceof WorldGenLevel land) CaveFlora.grow(Era.of(land.getLevel()).settings, river, field, this, this::onPath, x0, z0);
        }

        /** Whether a column is the hole of a colossal fall, which the watercourse on the surface makes and mends. */
        private boolean pit(int dx, int dz) {
            return river.inflow != null && river.inflow.pit(x0 + dx, z0 + dz);
        }

        /** Closes the ground water that the hole of a colossal fall cuts into, which would run out of its walls. */
        private void dam(int dx, int dz) {
            if (river.inflow == null || river.inflow.pit() == null) return;
            // The rocks that stand in the hole are land it left, with the ground water that was in it.
            boolean beside = river.inflow.pit().stands(x0 + dx, z0 + dz);
            if (pit(dx, dz) && !beside) return;
            for (int[] side : SIDES) beside |= pit(dx + side[0], dz + side[1]);
            if (!beside) return;
            Column column = field[dx + 1][dz + 1];
            ColossalFalls.Fall fall = river.inflow.pit();
            int x = x0 + dx;
            int z = z0 + dz;
            int top = fall.above - (fall.upper(x, z) ? ColossalFalls.UNDER_LAKE : 1);
            // Nor is the great lake behind it ground water.
            if (GreatSources.over(level, fall.cell, x, z)) top = fall.above - GreatSources.DEEPEST - 1;
            for (int y = fall.below + 1; y <= top; y++) {
                if ((column == null || pit(dx, dz) || !column.open(y)) && get(x, y, z).getFluidState().isSource()) fill(x, y, z);
            }
        }

        /**
         * Puts back what later features cut into: water, falls and the ground that holds them. Everything else they
         * added belongs to the cave.
         *
         * @param seams the sides on which the chunk ends against land made with other settings
         */
        int repair(int seams) {
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    Column column = field[dx + 1][dz + 1];
                    dam(dx, dz);
                    if (column == null) continue;
                    if (column.solid && Era.last(seams, dx, dz)) shut(dx, dz);
                    if (pit(dx, dz)) {
                        hold(dx, dz);
                        continue;
                    }
                    quench(dx, dz);
                    hold(dx, dz);
                    int x = x0 + dx;
                    int z = z0 + dz;
                    // Gravel that later came into the roof would drop into the lake.
                    int above = Math.max(column.roof, column.spring) + 1;
                    if (!column.solid && !column.sunk && get(x, above, z).getBlock() instanceof FallingBlock) fill(x, above, z);
                    if (!column.wet()) continue;
                    for (int y = column.floor + 1; y <= Math.max(column.roof, column.spring); y++) {
                        BlockState state = get(x, y, z);
                        if (column.still(y)) {
                            // A vein or lichen in the water with no rock left to cling to turns to air, not water, later.
                            boolean loose = state.getBlock() instanceof MultifaceBlock && (y > column.floor + 1
                                    || !state.getValue(MultifaceBlock.getFaceProperty(Direction.DOWN)));
                            if (loose || !state.getFluidState().isSourceOfType(source.getFluidState().getType())) set(x, y, z, source);
                        } else if (column.falling(y)) {
                            // Dripstone that grew into a fall holds a source, which would spread beside the sheet.
                            if (!state.is(source.getBlock()) || state.getFluidState().isSource()) pour(column, x, y, z);
                        } else if (column.spill != NONE && y > column.spill && (state.is(Blocks.POINTED_DRIPSTONE) || SulfurFalls.isSpike(state))) {
                            set(x, y, z, AIR);
                        }
                    }
                }
            }
            written += SharpDetails.lay(river, ways, field, x0, z0, level, writer);
            UndergroundTreasure.furnish(river, field, x0, z0, level, writer, true);
            UndergroundRooms.furnish(river, field, x0, z0, level, writer, true);
            UndergroundFinds.furnish(river, field, x0, z0, level, writer, true);
            FrozenHalls.paint(this, river, field, x0, z0);
            FrozenHalls.deck(this, level, river, field, x0, z0);
            return written;
        }

        /** Fills a column that was open before the land beyond it was made with other settings. */
        private void shut(int dx, int dz) {
            Column column = field[dx + 1][dz + 1];
            for (int y = column.floor + 1; y <= column.roof; y++) {
                if (!get(x0 + dx, y, z0 + dz).getFluidState().isEmpty()) fill(x0 + dx, y, z0 + dz);
            }
        }

        /** Turns lava within reach of the cavern to rock, and water too where the river is lava. */
        private void quench(int dx, int dz) {
            Column column = field[dx + 1][dz + 1];
            int from = Math.min(column.floor, column.behind == NONE ? column.floor : column.ledge);
            int to = Math.max(column.roof, column.spring);
            // A spring in the wall opens into the column beside it, which may reach higher or lower.
            for (int[] side : SIDES) {
                Column neighbour = field[dx + 1 + side[0]][dz + 1 + side[1]];
                if (neighbour == null || neighbour.solid) continue;
                from = Math.min(from, neighbour.behind == NONE ? neighbour.floor : neighbour.ledge);
                to = Math.max(to, neighbour.roof);
            }
            for (int y = from - LAVA_REACH; y <= to + LAVA_REACH; y++) {
                var fluid = get(x0 + dx, y, z0 + dz).getFluidState();
                if (!fluid.is(FluidTags.LAVA) && (!river.lava() || column.outside || fluid.isEmpty())) continue;
                // The river's own.
                if (river.lava() && fluid.is(FluidTags.LAVA) && (column.still(y) || column.falling(y))) continue;
                if (column.open(y)) set(x0 + dx, y, z0 + dz, AIR);
                else fill(x0 + dx, y, z0 + dz);
            }
        }

        private void open(int dx, int dz) {
            Column column = field[dx + 1][dz + 1];
            if (column.solid) return;
            int x = x0 + dx;
            int z = z0 + dz;
            BlockState land = null;
            int top = 0;
            if (column.face != null) {
                for (int y = column.face.from(); y <= column.face.top(); y++) if (column.face.rock(y)) foot(x, y, z);
            }
            for (int y = column.floor + 1; y <= column.roof; y++) {
                if (column.face != null && column.face.rock(y)) continue;
                if (column.outside && !column.wet()) {
                    BlockState cut = get(x, y, z);
                    if (Waterscape.isTerrain(cut) || Waterscape.isSoil(cut)) {
                        land = cut;
                        top = y;
                    }
                }
                if (column.band(y)) bar(column, x, y, z);
                else if (column.still(y)) set(x, y, z, source);
                else if (column.falling(y)) pour(column, x, y, z);
                else clear(dx, dz, y);
            }
            if (land != null) weather(dx, dz, land, top);
            if (column.spring != NONE) set(x, column.spring, z, source);
            if (column.behind != NONE) {
                for (int y = column.ledge + 1; y <= column.behind; y++) clear(dx, dz, y);
                foot(x, column.ledge, z);
                foot(x, column.behind + 1, z);
            }
            // The bed, or the ground with a footing that keeps a thin floor over a cave from looking like a sheet.
            for (int y = column.floor - FOOTING + 1; y <= column.floor && !column.outside; y++) foot(x, y, z);
            if (column.sunk) return;
            // Water or loose ground right above the roof would come down.
            int above = Math.max(column.roof, column.spring) + 1;
            BlockState state = get(x, above, z);
            if (!state.getFluidState().isEmpty() || state.getBlock() instanceof FallingBlock
                    || (column.spring != NONE || column.wet() && column.roof == column.water)
                    && !WatercourseFeature.holds(state)) {
                fill(x, above, z);
            }
        }

        /** Turns the ground of a mouth, cut out of the land {@code cut} was the top of, to what would lie there. */
        private void weather(int dx, int dz, BlockState cut, int top) {
            Column column = field[dx + 1][dz + 1];
            int x = x0 + dx;
            int z = z0 + dz;
            boolean gentle = true;
            for (int[] side : SIDES) {
                Column beside = field[dx + 1 + side[0]][dz + 1 + side[1]];
                gentle &= beside == null || beside.solid || beside.floor <= column.floor + 1;
            }
            foot(x, column.floor - 1, z);
            foot(x, column.floor, z);
            BlockState ground = UndergroundMouth.ground(river.key, cut, get(x, column.floor, z), top - column.floor, gentle,
                    WatercourseFeature.holds(get(x, column.floor - 1, z)), humid(x, column.floor, z), x, column.floor, z);
            if (column.look.theme() == UndergroundTheme.SULFUR) ground = SulfurFalls.outside(river.key, ground, x, column.floor, z);
            if (ground != null) set(x, column.floor, z, ground);
        }

        /** Whether moss grows in the open here. */
        private boolean humid(int x, int y, int z) {
            if (!(level instanceof WorldGenLevel world)) return false;
            var biome = world.getBiome(other.set(x, y, z)).value();
            return biome.hasPrecipitation() && !biome.coldEnoughToSnow(other, world.getSeaLevel());
        }

        /** Weathers the sides of a mouth and lets roots and vines hang from its overhang. */
        private void overgrow(int dx, int dz) {
            Column column = field[dx + 1][dz + 1];
            int x = x0 + dx;
            int z = z0 + dz;
            boolean mouth = column.outside;
            for (int a = Math.max(0, dx - 1); a <= Math.min(17, dx + 3) && !mouth; a++) {
                for (int b = Math.max(0, dz - 1); b <= Math.min(17, dz + 3) && !mouth; b++) {
                    mouth = field[a][b] != null && field[a][b].outside && !field[a][b].solid;
                }
            }
            if (!mouth) return;
            boolean humid = humid(x, column.floor, z);
            if (column.wet() && column.outside) set(x, column.floor, z, UndergroundMouth.bed(river.key, humid, x, column.floor, z));
            if (column.wet() && column.outside && column.look.theme() == UndergroundTheme.SULFUR) {
                set(x, column.floor, z, column.look.theme().bed(river.key, x, column.floor, z));
            }
            RandomSource random = RandomSource.create(WatercoursePlanner.mix(river.key ^ MOUTH_SALT, x, z));
            for (int[] side : SIDES) {
                Column beside = field[dx + 1 + side[0]][dz + 1 + side[1]];
                if (beside == null || beside.solid || beside.natural != NONE) continue;
                int bottom = beside.wet() ? beside.water : beside.floor;
                for (int y = bottom + 1; y <= beside.roof && !column.open(y); y++) {
                    BlockState now = get(x, y, z);
                    if (now.isAir()) break;
                    BlockState face = UndergroundMouth.face(river.key, now, humid, x, y, z);
                    if (column.look.theme() == UndergroundTheme.SULFUR && Waterscape.isBandable(now)) {
                        face = SulfurFalls.outside(river.key, face, x, y, z);
                    }
                    if (face != null) set(x, y, z, face);
                }
            }
            if (!humid || column.solid || column.wet()) return;
            // Under the edge of the overhang roots come through, and vines trail down its face.
            if (!column.outside && random.nextFloat() < 0.3F && column.roof - column.floor >= 3
                    && solid(x, column.roof + 1, z) && get(x, column.roof, z).isAir()) {
                set(x, column.roof, z, Blocks.HANGING_ROOTS.defaultBlockState());
            }
            if (!column.outside) return;
            for (int[] side : SIDES) {
                if (random.nextFloat() >= 0.16F) continue;
                Direction to = Direction.getApproximateNearest(side[0], 0, side[1]);
                int y = column.roof;
                while (y > column.floor + 2 && !solid(x + side[0], y, z + side[1])) y--;
                for (int left = 2 + random.nextInt(4); left > 0 && y > column.floor + 1 && get(x, y, z).isAir()
                        && solid(x + side[0], y, z + side[1]); left--, y--) {
                    set(x, y, z, Blocks.VINE.defaultBlockState()
                            .setValue(net.minecraft.world.level.block.VineBlock.getPropertyForFace(to), true));
                }
            }
        }

        /** Rock that crosses the open space. */
        private void bar(Column column, int x, int y, int z) {
            if (column.gem) {
                set(x, y, z, Blocks.AMETHYST_BLOCK.defaultBlockState());
                return;
            }
            BlockState own = river.rings == null ? null : river.rings.rock(x, y, z);
            BlockState stone = y < 0 ? Blocks.DEEPSLATE.defaultBlockState() : Blocks.STONE.defaultBlockState();
            set(x, y, z, own != null ? own : column.look.rock(river.key, x, y, z, stone));
        }

        private void pour(Column column, int x, int y, int z) {
            boolean drawn = column.face != null && column.face.covers(y);
            set(x, y, z, !drawn ? y == column.spill ? spill : falling
                    : river.lava() ? LavaFalls.flow(column.face, y) : WatercourseFeature.flow(column.face, y));
            ticker.accept(new BlockPos(x, y, z));
        }

        /** Clears a block to air, or leaves rock where natural water beside or in it would run into the cavern. */
        private void clear(int dx, int dz, int y) {
            int x = x0 + dx;
            int z = z0 + dz;
            for (int[] side : SIDES) {
                Column neighbour = field[dx + 1 + side[0]][dz + 1 + side[1]];
                // What falls from the surface may be there already, and is no ground water to be sealed off.
                if (neighbour != null && (neighbour.open(y) || neighbour.sunk || FrozenHalls.iced(river, neighbour, y))) continue;
                if (!level.getFluidState(other.set(x + side[0], y, z + side[1])).isEmpty()) {
                    if (neighbour != null && y == neighbour.spring) continue;
                    fill(x, y, z);
                    return;
                }
            }
            set(x, y, z, AIR);
        }

        /** Makes solid whatever the water beside this column needs held. */
        private void hold(int dx, int dz) {
            Column column = field[dx + 1][dz + 1];
            int x = x0 + dx;
            int z = z0 + dz;
            for (int[] side : SIDES) {
                Column neighbour = field[dx + 1 + side[0]][dz + 1 + side[1]];
                if (neighbour == null || !neighbour.wet()) continue;
                for (int y = neighbour.floor + 1; y <= neighbour.water; y++) {
                    if (column.open(y)) continue;
                    if (neighbour.outside && !neighbour.sunk) bank(x, y, z, y == neighbour.water);
                    else foot(x, y, z);
                }
                if (neighbour.face != null && neighbour.face.hold() != NONE) {
                    for (int y = neighbour.face.pool() + 1; y <= neighbour.face.hold(); y++) {
                        if (!column.open(y)) foot(x, y, z);
                    }
                }
                // Ground water in the rock beside a fall would make its sheet thicker there. A cave behind the wall lets
                // lava run out from every ledge it lands on.
                for (int y = neighbour.water + 1; y <= neighbour.spill; y++) {
                    if (column.open(y)) continue;
                    if (river.lava() && neighbour.falling(y)) foot(x, y, z);
                    else if (!get(x, y, z).getFluidState().isEmpty()) fill(x, y, z);
                }
                if (neighbour.spring != NONE) {
                    foot(x, neighbour.spring, z);
                    // The chimney's sides, so its water isn't seen through a gap.
                    if (!column.open(neighbour.spring - 1)) foot(x, neighbour.spring - 1, z);
                }
            }
            if (column.face != null) {
                for (int y = column.face.from(); y <= column.face.top(); y++) if (column.face.rock(y)) foot(x, y, z);
            }
            if (column.wet()) {
                foot(x, column.floor, z);
                if (column.spring != NONE) foot(x, column.spring + 1, z);
            }
        }

        /** Solid rock that doesn't fall, keeping what already is. */
        private void foot(int x, int y, int z) {
            BlockState state = get(x, y, z);
            if (!WatercourseFeature.holds(state) || state.getBlock() instanceof FallingBlock) fill(x, y, z);
        }

        /** Holds a pool in the open with the soil of the land around it. */
        private void bank(int x, int y, int z, boolean top) {
            BlockState state = get(x, y, z);
            if (WatercourseFeature.holds(state) && !(state.getBlock() instanceof FallingBlock)) return;
            BlockState below = get(x, y - 1, z);
            boolean turf = below.is(Blocks.GRASS_BLOCK);
            if (turf || below.is(Blocks.DIRT)) {
                if (turf) set(x, y - 1, z, Blocks.DIRT.defaultBlockState());
                set(x, y, z, top ? Blocks.GRASS_BLOCK.defaultBlockState() : turf ? below : Blocks.DIRT.defaultBlockState());
            } else if (below.is(Blocks.SAND) || below.is(Blocks.SANDSTONE)) {
                set(x, y, z, Blocks.SANDSTONE.defaultBlockState());
            } else if (below.is(Blocks.RED_SAND) || below.is(Blocks.RED_SANDSTONE)) {
                set(x, y, z, Blocks.RED_SANDSTONE.defaultBlockState());
            } else {
                fill(x, y, z);
            }
        }

        private void fill(int x, int y, int z) {
            set(x, y, z, y < 0 ? Blocks.DEEPSLATE.defaultBlockState() : Blocks.STONE.defaultBlockState());
        }

        /** Gives the bed, ground, roof and walls of the cavern the theme's rock. */
        private void dress(int dx, int dz) {
            Column column = field[dx + 1][dz + 1];
            int x = x0 + dx;
            int z = z0 + dz;
            if (!column.solid && column.floor < column.natural) {
                BlockState warm = column.look.theme() != UndergroundTheme.HOT_SPRING ? null
                        : HotSpringHalls.ground(river, column, around(dx, dz), x, z, onPath(x, z));
                if (warm != null) rock(x, column.floor, z, warm);
                else if (column.wet()) rock(x, column.floor, z, column.look.theme().bed(river.key, x, column.floor, z));
                else if (column.look.theme() == UndergroundTheme.SULFUR) rock(x, column.floor, z, SulfurFalls.rim(column, around(dx, dz)));
                else rock(x, column.floor, z, null);
                if (column.roof < column.natural) {
                    rock(x, column.roof + 1, z, null);
                    rock(x, column.roof + 2, z, null);
                }
                if (column.behind != NONE) {
                    rock(x, column.ledge, z, null);
                    rock(x, column.behind + 1, z, null);
                }
            }
            for (int[] side : SIDES) {
                Column neighbour = field[dx + 1 + side[0]][dz + 1 + side[1]];
                if (neighbour == null || neighbour.solid) continue;
                int from = Math.min(neighbour.floor, neighbour.behind == NONE ? neighbour.floor : neighbour.ledge) + 1;
                for (int y = from; y <= Math.min(neighbour.roof, neighbour.natural); y++) {
                    if (neighbour.open(y) && !column.open(y)) rock(x, y, z, null);
                }
            }
        }

        private Column[] around(int dx, int dz) {
            Column[] around = new Column[SIDES.length];
            for (int i = 0; i < around.length; i++) around[i] = field[dx + 1 + SIDES[i][0]][dz + 1 + SIDES[i][1]];
            return around;
        }

        private void rock(int x, int y, int z, BlockState block) {
            BlockState state = get(x, y, z);
            if (!UndergroundTheme.replaceable(state) || river.rings != null && river.rings.rock(x, y, z) != null) return;
            UndergroundTheme.Look look = field[x - x0 + 1][z - z0 + 1].look;
            if (block == null && look.theme() == UndergroundTheme.HOT_SPRING && !onPath(x, z)) block = HotSpringHalls.wall(river, x, y, z);
            BlockState rock = block != null ? block : heat == null ? look.rock(river.key, x, y, z, state)
                    // Nobody has to walk over glowing rock on the way in.
                    : LavaFalls.rock(river, look, onPath(x, z) ? 0 : heat.at(x - x0, y, z - z0), x, y, z, state);
            if (rock != state) set(x, y, z, rock);
        }

        /** Hangs, grows and lights what the theme has in it. Only air next to solid ground changes, never water levels. */
        private void grow(int dx, int dz) {
            Column column = field[dx + 1][dz + 1];
            if (column.solid || column.outside) return;
            int x = x0 + dx;
            int z = z0 + dz;
            RandomSource random = RandomSource.create(WatercoursePlanner.mix(river.key ^ GROWTH_SALT, x, z));
            boolean spray = spray(dx, dz);
            if (river.lava()) {
                LavaFalls.grow(river, column, x, z, !spray, !onPath(x, z), this::get, this::set);
                return;
            }
            boolean falls = column.spill != NONE || column.spring != NONE || column.sunk;
            // The rock around a fall glows most, so the water is seen from across a dark hall.
            float lichen = (float) Math.min(0.4, column.look.theme().lichen * column.look.glow() * (spray ? 4 : 1));
            int bottom = column.wet() ? column.water : column.floor;
            int height = column.roof - bottom;
            // Nothing hangs over an arch or grows into one.
            boolean crossed = column.low != NONE;
            if (crossed) height = Math.max(0, column.low - 1 - bottom);
            if (!falls && !crossed && height >= 4 && column.roof < column.natural && solid(x, column.roof + 1, z) && get(x, column.roof, z).isAir()) {
                hang(column, x, z, height, random);
            }
            if (!falls && height >= HEADROOM && !column.wet() && column.floor < column.natural && solid(x, column.floor, z) && get(x, column.floor + 1, z).isAir()) {
                plant(column, x, z, height, spray, random);
            }
            if (column.look.theme() == UndergroundTheme.HOT_SPRING) {
                if (column.wet() && !falls && !crossed && column.floor < column.natural) {
                    HotSpringHalls.pool(this, river, column, around(dx, dz), x, z, spray);
                }
            } else if (column.wet() && !falls && !crossed && column.floor < column.natural && !(column.look.theme() == UndergroundTheme.SULFUR
                    && SulfurFalls.pool(this, column, river.key, x, z, spray, random))) {
                double patch = UndergroundRiver.noise(river.key ^ GROWTH_SALT, x / 6.0, 0, z / 6.0);
                // Thickest under a fall, which then glows from its foot up.
                if ((spray ? random.nextFloat() < 0.35F : patch > 0.1 && random.nextFloat() < column.look.theme().pickles * column.look.glow())
                        && solid(x, column.floor, z) && FrozenHalls.of(river, column) == null) {
                    set(x, column.floor + 1, z, Blocks.SEA_PICKLE.defaultBlockState()
                            .setValue(BlockStateProperties.PICKLES, spray ? 4 : 1 + random.nextInt(4))
                            .setValue(BlockStateProperties.WATERLOGGED, true));
                }
            }
            boolean frozen = FrozenHalls.of(river, column) != null;
            for (int[] side : SIDES) {
                Column neighbour = field[dx + 1 + side[0]][dz + 1 + side[1]];
                Direction direction = Direction.getApproximateNearest(side[0], 0, side[1]);
                // The hollow behind a fall is lit as brightly as its foot, so the sheet glows from within.
                int from = column.behind == NONE ? bottom : column.ledge;
                for (int y = from + 1; y <= column.roof; y++) {
                    if (neighbour != null && neighbour.open(y) || random.nextFloat() >= (y <= bottom ? 0.4F : lichen)
                            || !get(x, y, z).isAir() || !solid(x + side[0], y, z + side[1])
                            || frozen && FrozenHalls.bare(neighbour, x, y, z)) {
                        continue;
                    }
                    set(x, y, z, Blocks.GLOW_LICHEN.defaultBlockState()
                            .setValue(MultifaceBlock.getFaceProperty(direction), true));
                }
            }
        }

        /** Whether falling water lands close by; read from the plan, so it doesn't stop at the chunk's edge. */
        private boolean spray(int dx, int dz) {
            if (river.inflow != null && river.inflow.away(x0 + dx + 0.5, z0 + dz + 0.5) < 6) return true;
            for (UndergroundRiver.Drop drop : river.drops) {
                if (drop.height() < 3) continue;
                for (int lip : new int[]{drop.firstLip(), drop.lip()}) {
                    double reach = river.points.half[lip] + 3.5 + drop.height() * 0.12;
                    double ax = river.points.x[lip] - x0 - dx - 0.5;
                    double az = river.points.z[lip] - z0 - dz - 0.5;
                    if (ax * ax + az * az < reach * reach) return true;
                }
            }
            return false;
        }

        private boolean solid(int x, int y, int z) {
            return level.getBlockState(other.set(x, y, z)).isSolidRender();
        }

        private void hang(Column column, int x, int z, int height, RandomSource random) {
            float roll = random.nextFloat() / (float) column.look.hanging();
            double patch = UndergroundRiver.noise(river.key ^ GROWTH_SALT, x / 5.0, 7, z / 5.0);
            int longest = Math.max(1, Math.min(height - 3, 2 + height / 4));
            switch (column.look.theme()) {
                case LIMESTONE -> {
                    int curtain = TravertineFalls.curtain(river, x, z, longest, column.look.hanging());
                    if (curtain > 0) {
                        for (int y = column.roof; y > column.roof - curtain; y--) {
                            set(x, y, z, column.look.rock(river.key, x, y, z, Blocks.DRIPSTONE_BLOCK.defaultBlockState()));
                        }
                        return;
                    }
                    if (roll < 0.10 + Math.max(0, patch) * 0.35) {
                        set(x, column.roof + 1, z, Blocks.DRIPSTONE_BLOCK.defaultBlockState());
                        Waterscape.hangDripstone((at, state) -> set(at.getX(), at.getY(), at.getZ(), state),
                                new BlockPos(x, column.roof, z), 1 + random.nextInt(longest));
                    }
                }
                case LUSH -> {
                    if (roll < 0.10 + Math.max(0, patch) * 0.3) {
                        set(x, column.roof + 1, z, Blocks.MOSS_BLOCK.defaultBlockState());
                        int length = 1 + random.nextInt(longest + 1);
                        for (int k = 0; k < length; k++) {
                            Block vine = k == length - 1 ? Blocks.CAVE_VINES : Blocks.CAVE_VINES_PLANT;
                            set(x, column.roof - k, z, vine.defaultBlockState()
                                    .setValue(BlockStateProperties.BERRIES, random.nextFloat() < 0.45F));
                        }
                    } else if (random.nextFloat() > 0.985F) {
                        set(x, column.roof, z, Blocks.SPORE_BLOSSOM.defaultBlockState());
                    } else if (patch < -0.25 && roll < 0.35) {
                        set(x, column.roof, z, Blocks.HANGING_ROOTS.defaultBlockState());
                    }
                }
                case CRYSTAL -> {
                    if (roll < 0.06 + Math.max(0, patch) * 0.4) crystal(x, column.roof, z, Direction.DOWN, height, random);
                }
                case DEEP -> {
                    if (roll < 0.05) {
                        set(x, column.roof, z, Blocks.GLOW_LICHEN.defaultBlockState()
                                .setValue(MultifaceBlock.getFaceProperty(Direction.UP), true));
                    } else if (roll < 0.05 + Math.max(0, patch) * 0.25) {
                        spike(x, column.roof, z, -1, Math.min(longest, 1 + random.nextInt(4)),
                                Blocks.DEEPSLATE.defaultBlockState());
                    }
                }
                case ICE -> {
                    // A frozen hall has icicles, where there are any.
                    if (roll < 0.05 + Math.max(0, patch) * 0.35 && (!FrozenIce.icicles() || FrozenHalls.of(river, column) == null)) {
                        spike(x, column.roof, z, -1, Math.min(longest, 1 + random.nextInt(5)),
                                random.nextInt(4) == 0 ? Blocks.BLUE_ICE.defaultBlockState()
                                        : Blocks.PACKED_ICE.defaultBlockState());
                    }
                }
                case SULFUR -> SulfurFalls.hang(this, column.look, river.key, x, column.roof, z, height, random);
                case HOT_SPRING -> {
                    if (roll < 0.02 + Math.max(0, patch) * 0.18) {
                        set(x, column.roof + 1, z, Blocks.DRIPSTONE_BLOCK.defaultBlockState());
                        Waterscape.hangDripstone((at, state) -> set(at.getX(), at.getY(), at.getZ(), state),
                                new BlockPos(x, column.roof, z), 1 + random.nextInt(Math.min(3, longest)));
                    }
                }
            }
        }

        private void plant(Column column, int x, int z, int height, boolean spray, RandomSource random) {
            int y = column.floor + 1;
            float roll = random.nextFloat() / (float) column.look.standing();
            if (column.look.theme() == UndergroundTheme.SULFUR) {
                if (!spray && !onPath(x, z)) SulfurFalls.stand(this, column.look, river.key, x, column.floor, z, height, 0, random);
                return;
            }
            if (column.look.theme() == UndergroundTheme.HOT_SPRING) {
                BlockState boulder = spray || onPath(x, z) ? null : HotSpringHalls.boulder(river, x, z);
                if (boulder != null) set(x, y, z, boulder);
                return;
            }
            double patch = UndergroundRiver.noise(river.key ^ GROWTH_SALT, x / 5.0, 3, z / 5.0);
            boolean moss = get(x, y - 1, z).is(Blocks.MOSS_BLOCK);
            if (spray && roll < 0.3 && column.look.theme() != UndergroundTheme.ICE && column.look.theme() != UndergroundTheme.CRYSTAL) {
                set(x, y, z, Blocks.MOSS_CARPET.defaultBlockState());
                return;
            }
            if (onPath(x, z)) return;
            switch (column.look.theme()) {
                case LIMESTONE -> {
                    if (height >= 6 && patch > 0.15 && roll < 0.3) {
                        set(x, y - 1, z, Blocks.DRIPSTONE_BLOCK.defaultBlockState());
                        stalagmite(x, y, z, 1 + random.nextInt(Math.min(4, height / 3)));
                    }
                }
                case LUSH -> {
                    if (moss && patch > 0.3 && roll < 0.4 && height >= 5 && y - 1 <= shore(x, z)) {
                        int stem = random.nextInt(3);
                        for (int k = 0; k <= stem; k++) {
                            set(x, y + k, z, (k == stem ? Blocks.BIG_DRIPLEAF : Blocks.BIG_DRIPLEAF_STEM).defaultBlockState());
                        }
                    } else if (roll < 0.25) set(x, y, z, Blocks.MOSS_CARPET.defaultBlockState());
                    else if (moss && roll < 0.30) set(x, y, z, Blocks.AZALEA.defaultBlockState());
                    else if (moss && roll < 0.34) set(x, y, z, Blocks.FLOWERING_AZALEA.defaultBlockState());
                    else if (moss && roll < 0.55) set(x, y, z, Blocks.SHORT_GRASS.defaultBlockState());
                }
                case CRYSTAL -> {
                    if (roll < 0.05 + Math.max(0, patch) * 0.3) crystal(x, y, z, Direction.UP, height, random);
                }
                case DEEP -> {
                    if (patch > 0.35) set(x, y - 1, z, Blocks.SCULK.defaultBlockState());
                    else if (roll < 0.05 && height >= 6) {
                        spike(x, y, z, 1, 1 + random.nextInt(2), Blocks.DEEPSLATE.defaultBlockState());
                    }
                }
                case ICE -> {
                    if (roll < 0.35) set(x, y, z, Blocks.SNOW.defaultBlockState());
                    else if (roll < 0.40 && height >= 6) {
                        spike(x, y, z, 1, 1 + random.nextInt(3), Blocks.PACKED_ICE.defaultBlockState());
                    }
                }
            }
        }

        /** The highest water within two blocks of a place, and a block more, or {@link #NONE} without any. */
        private int shore(int x, int z) {
            int shore = NONE;
            for (int[] side : SIDES) {
                for (int far = 1; far <= 2; far++) {
                    int fx = x - x0 + 1 + side[0] * far;
                    int fz = z - z0 + 1 + side[1] * far;
                    if (fx < 0 || fz < 0 || fx > 17 || fz > 17 || field[fx][fz] == null || !field[fx][fz].wet()) continue;
                    shore = Math.max(shore, field[fx][fz].water + 1);
                }
            }
            return shore;
        }

        /** Whether a place lies on the way in from the land, which nothing may grow across. */
        private boolean onPath(int x, int z) {
            if (UndergroundTreasure.near(river, x, z)) return true;
            for (UndergroundRiver.Way way : ways) {
                for (int i = 0; i < way.size(); i++) {
                    double dx = way.x()[i] - x - 0.5;
                    double dz = way.z()[i] - z - 0.5;
                    if (dx * dx + dz * dz < 1.6 * 1.6) return true;
                }
            }
            return false;
        }

        /** A thin column of rock or ice from the roof down or the ground up. */
        private void spike(int x, int y, int z, int step, int length, BlockState state) {
            for (int k = 0; k < length; k++) set(x, y + k * step, z, state);
        }

        /** A shard of amethyst with a glowing cluster at its tip. */
        private void crystal(int x, int y, int z, Direction out, int height, RandomSource random) {
            int length = random.nextInt(Math.max(1, Math.min(4, height / 4)));
            int step = out.getStepY();
            set(x, y - step, z, Blocks.AMETHYST_BLOCK.defaultBlockState());
            spike(x, y, z, step, length, Blocks.AMETHYST_BLOCK.defaultBlockState());
            set(x, y + length * step, z, Blocks.AMETHYST_CLUSTER.defaultBlockState()
                    .setValue(BlockStateProperties.FACING, out));
        }

        private void stalagmite(int x, int y, int z, int length) {
            // The same spike as from a roof, turned over.
            int top = y + length - 1;
            Waterscape.hangDripstone((at, state) -> set(x, y + (top - at.getY()), z,
                    state.setValue(BlockStateProperties.VERTICAL_DIRECTION, Direction.UP)),
                    new BlockPos(x, top, z), length);
        }
    }

    /** Works out what the repair of a chunk will ask for. */
    static void plan(ServerLevel level, ChunkPos chunk) {
        WatercoursePlanner.of(level).lost.rivers(chunk);
        UndergroundPlanner.of(level).at(chunk.getMinBlockX(), chunk.getMinBlockZ());
    }

    /** Puts back the river's water and the ground holding it in a complete chunk; returns how many blocks it took. */
    static int restore(ServerLevel level, LevelChunk chunk) {
        int lost = restoreLost(level, chunk);
        Column[][] field = loaded(level, chunk.getPos());
        UndergroundRiver river = UndergroundPlanner.of(level).at(chunk.getPos().getMinBlockX(),
                chunk.getPos().getMinBlockZ()).orElse(null);
        if (river != null && field == null && river.lava()) return lost + LavaFalls.tend(level, chunk, river, null);
        if (field == null) return lost;
        int restored = new Carver(level, field, chunk.getPos(), river,
                (pos, state) -> chunk.setBlockState(pos, state, Block.UPDATE_SKIP_ON_PLACE),
                pos -> chunk.getFluidTicks().schedule(new ScheduledTick<>(river.lava() ? Fluids.FLOWING_LAVA : Fluids.FLOWING_WATER, pos,
                        level.getGameTime(), level.nextSubTickCount()))).repair(Era.of(level).seams(level, chunk.getPos()));
        restored += river.lava() ? LavaFalls.tend(level, chunk, river, field) : cool(level, chunk);
        restored += WatercourseTrees.tidy(level, chunk, mouths(field));
        SharpDetails.sharpen(level, chunk, field);
        RockSlabs.lay(level, chunk, river, field);
        LipSlabs.lay(level, chunk, river, field);
        restored += CaveFlora.tidy(level, chunk, river, field);
        REPAIRED.add(restored);
        return restored + lost;
    }

    /**
     * Where the plants of a chunk have to be looked over: in the mouths cut into its open ground, which plants of
     * neighbouring chunks can already have grown on.
     */
    private static int[] mouths(Column[][] field) {
        int[] from = new int[256];
        for (int i = 0; i < 256; i++) {
            Column column = field[(i >> 4) + 1][(i & 15) + 1];
            from[i] = column != null && column.outside && !column.solid ? column.floor + 1 : WatercourseTrees.SKIP;
        }
        return from;
    }

    /**
     * Closes single springs of lava in the rock of a river's chunk. They come after the caverns, and one high above can
     * run down through natural caves and turn a lake to stone. Pools of lava stay as they are.
     */
    private static int cool(ServerLevel level, LevelChunk chunk) {
        List<BlockPos> springs = new ArrayList<>();
        var sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            if (!sections[i].maybeHas(state -> state.getFluidState().is(FluidTags.LAVA))) continue;
            int bottom = level.getMinY() + (i << 4);
            for (int dy = 0; dy < 16; dy++) {
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        var fluid = sections[i].getFluidState(dx, dy, dz);
                        if (!fluid.is(FluidTags.LAVA) || !fluid.isSource()) continue;
                        BlockPos pos = new BlockPos(chunk.getPos().getMinBlockX() + dx, bottom + dy,
                                chunk.getPos().getMinBlockZ() + dz);
                        boolean alone = true;
                        for (Direction side : Direction.values()) {
                            var beside = level.getFluidState(pos.relative(side));
                            alone &= !beside.is(FluidTags.LAVA) || !beside.isSource();
                        }
                        if (alone) springs.add(pos);
                    }
                }
            }
        }
        for (BlockPos pos : springs) {
            chunk.setBlockState(pos, (pos.getY() < 0 ? Blocks.DEEPSLATE : Blocks.STONE).defaultBlockState(),
                    Block.UPDATE_SKIP_ON_PLACE);
        }
        return springs.size();
    }

    /**
     * Takes the water of an underground river out of a reading of the land's open water. Through a skylight or a mouth
     * its lakes and springs lie open to the sky, but nothing on the surface runs into them.
     */
    static void hide(ServerLevel level, LevelChunk chunk, int[] water, int at, int stride) {
        if (DONE.get(chunk) == null) return;
        boolean any = false;
        for (int i = 0; i < 256 && !any; i++) any = water[at + (i >> 4) * stride + (i & 15)] != RiverReader.DRY;
        if (!any) return;
        for (UndergroundRiver lost : WatercoursePlanner.of(level).lost.rivers(chunk.getPos())) hide(loaded(level, lost, chunk.getPos()), water, at, stride);
        hide(loaded(level, chunk.getPos()), water, at, stride);
    }

    private static void hide(Column[][] field, int[] water, int at, int stride) {
        if (field == null) return;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                Column column = field[x + 1][z + 1];
                int i = at + z * stride + x;
                if (column != null && !column.solid && water[i] != RiverReader.DRY && water[i] <= column.roof) {
                    water[i] = RiverReader.DRY;
                }
            }
        }
    }

    /** The river's columns in a chunk of the loaded world, or null when it has none. */
    static Column[][] loaded(ServerLevel level, ChunkPos chunk) {
        UndergroundPlanner planner = UndergroundPlanner.of(level);
        UndergroundRiver river = planner.at(chunk.getMinBlockX(), chunk.getMinBlockZ()).orElse(null);
        return river == null ? null
                : field(planner, river, chunk, (cx, cz) -> level.getChunkSource().getChunkNow(cx, cz), new LongAdder());
    }
}
