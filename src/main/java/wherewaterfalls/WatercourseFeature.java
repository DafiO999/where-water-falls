package wherewaterfalls;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.ScheduledTick;

import java.util.ArrayList;
import java.util.List;

/**
 * Carves each chunk's share of every planned watercourse. The chunk works out the course around it, one block beyond
 * its edges, from the shapes alone, so neighbouring chunks agree on every water level and bank whatever order they
 * generate in. It then writes only its own columns:
 * <ul>
 *     <li>water from the bed up to the column's level, with the channel open to the sky above;</li>
 *     <li>below a step, the falling water that pours from the higher neighbour down to this column's level;</li>
 *     <li>behind a recess, a hollow under the pool above, roofed with solid rock, holding the pool below's water;</li>
 *     <li>solid ground wherever a neighbouring column's water would otherwise run out, and banks above it: sloped,
 *     or left standing as sheer walls along a slot.</li>
 * </ul>
 *
 * <p>Vanilla turns flowing water with two source neighbours and something solid or a source below into a new source.
 * The lowest block of a fall sits on its pool, so a pool column that touches two pools above it at that height, as
 * at the corners of a round lip, is left as a rock instead.
 */
record WatercourseFeature() implements Feature {
    static final MapCodec<WatercourseFeature> CODEC = MapCodec.unit(new WatercourseFeature());

    /** How far from the edge the banks are built up where they stand in water another place holds. */
    private static final int LEVEE = 3;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final BlockState SPILL = Fluids.FLOWING_WATER.getFlowing(7, false).createLegacyBlock();

    enum Kind { NONE, BANK, WATER, OUTLET }

    /**
     * What the course makes of one column.
     *
     * @param level  the water surface, or for a bank the level of the water it belongs to
     * @param bed    the solid block under the water
     * @param excess for a bank, how far it lies beyond the water's edge; for a spring's cave, beyond the open water
     * @param ease   for a bank, how much of its width still lies further out, from 1 at the water down to 0 at its outer edge;
     *               for water, 1 in a cove
     * @param foot   for a bank, the height it rises from: the water beside it, but between the two beside a fall; for
     *               water in a cave, the highest open block above it, and otherwise its surface
     * @param stand  for a bank, the height low ground is built up to; for a shaft, the surface of the pool over it
     * @param top    for a bank, the height high ground is cut down to, and for a spring's cave that of the hill over it
     * @param sheer  how much of a wall a bank is left standing as, from 0 for a slope to 1, or below 0 for low ground that
     *               is filled up to {@code stand}
     * @param roof   for a recess, the highest block of its hollow, under the pool's rock roof; otherwise
     *               {@link Integer#MIN_VALUE}
     * @param under  for a recess, the surface of the water in its hollow
     * @param floor  for a recess, the solid block under the water in its hollow
     * @param theme  the theme of the course here
     * @param wide   for water, whether it is a pool or lake rather than a narrow channel
     * @param course the key of the course's cell, so a feature that spans chunks is dressed the same in each
     * @param face   for water, what the relief of a fall makes of this column, or null
     */
    record Column(Kind kind, int level, int bed, double excess, double ease, double foot, double stand, double top, double sheer, int roof,
                  int under, int floor, WatercourseTheme theme, boolean wide, long course, FallRelief.Face face) {
        Column(Kind kind, int level, int bed, double excess, double ease, double foot, double stand, double sheer, int roof, int under,
               int floor, WatercourseTheme theme, boolean wide, long course) {
            this(kind, level, bed, excess, ease, foot, stand, stand, sheer, roof, under, floor, theme, wide, course, null);
        }

        /** This column with the relief of a fall. */
        Column with(FallRelief.Face face) {
            return new Column(kind, level, bed, excess, ease, foot, stand, top, sheer, roof, under, floor, theme, wide, course, face);
        }

        /** This column with low ground built up to one height and high ground cut down to another. */
        Column between(double stand, double top) {
            return new Column(kind, level, bed, excess, ease, foot, stand, top, sheer, roof, under, floor, theme, wide, course, face);
        }

        static final Column NONE = new Column(Kind.NONE, 0, 0, 0, 0, 0, 0, 0, Integer.MIN_VALUE, 0, 0,
                WatercourseTheme.TEMPERATE, false, 0);

        static Column water(int level, int bed, WatercourseTheme theme, boolean wide, long course) {
            return new Column(Kind.WATER, level, bed, 0, 0, level, level, 0, Integer.MIN_VALUE, 0, 0, theme, wide, course);
        }

        /** A bank whose ground is built up and cut down to one height, but for what {@link #between} makes of it. */
        static Column bank(int level, double excess, double ease, double foot, double stand, double sheer,
                           WatercourseTheme theme, long course) {
            return new Column(Kind.BANK, level, 0, excess, ease, foot, stand, sheer, Integer.MIN_VALUE, 0, 0, theme, false,
                    course);
        }

        /** Low ground filled up to a height, which nothing is cut from. */
        static Column filled(int to, double excess, WatercourseTheme theme, long course) {
            return bank(to, excess, 1, to, to, -1, theme, course);
        }

        /** Whether this is such ground. */
        boolean filled() {
            return kind == Kind.BANK && sheer < 0;
        }

        /** A column right beside the water, made of rock to hold it. */
        static Column rim(int level, double sheer, WatercourseTheme theme, long course) {
            return bank(level, 0, 1, level, level, sheer, theme, course);
        }

        /** Low ground that the water beside it goes on into, down to the ground that is there. */
        static Column cove(int level, int bed, WatercourseTheme theme, long course) {
            return new Column(Kind.WATER, level, bed, 0, 1, level, level, 0, Integer.MIN_VALUE, 0, 0, theme, true, course);
        }

        /** Whether this is such ground, which the land around holds water in as it is. */
        boolean cove() {
            return kind == Kind.WATER && ease > 0;
        }

        boolean wet() {
            return kind == Kind.WATER || kind == Kind.OUTLET;
        }

        boolean recessed() {
            return roof != Integer.MIN_VALUE;
        }

        /**
         * A column of the shaft a course drains down. The pool above, whose surface {@code stand} then holds, goes on
         * over it as still water down to {@code floor}, and from there its water falls.
         */
        static Column shaft(int level, int bed, int pool, int still, WatercourseTheme theme, long course) {
            return new Column(Kind.WATER, level, bed, 0, 0, level, pool, 0, Integer.MIN_VALUE, 0, still, theme, false, course);
        }

        boolean shaft() {
            return kind == Kind.WATER && stand > level;
        }

        /** Whether this is a column of the hole of a {@link CircleFalls}, whose water and bed belong to the hall below. */
        boolean hole() {
            return kind == Kind.WATER && excess == CircleFalls.HOLE;
        }

        /** The surface of the water that falls down this column, given the highest beside it. */
        int spill(int beside) {
            return shaft() ? Math.max(beside, (int) stand) : beside;
        }

        /** The water at a height above this column's own surface, where a fall from {@code spill} comes down. */
        BlockState falling(int y, int spill) {
            return shaft() && y > floor ? WATER : y == spill ? SPILL : FALLING;
        }

        /** The lowest block this column's water reaches. */
        int lowestWater() {
            return kind == Kind.OUTLET ? Integer.MIN_VALUE : recessed() ? floor + 1 : bed + 1;
        }

        /** Adds the heights this column needs solid ground beside: its own water, and what a fall runs down. */
        void wetRanges(List<int[]> ranges) {
            if (hole()) return;
            still(ranges);
            if (kind == Kind.WATER && face != null) face.held(ranges);
        }

        /** Adds the heights this column holds still water at. */
        void still(List<int[]> ranges) {
            if (kind == Kind.OUTLET && bed < level - 1) ranges.add(new int[]{bed + 1, level});
            if (kind != Kind.WATER || hole()) return;
            ranges.add(new int[]{bed + 1, level});
            if (recessed()) ranges.add(new int[]{floor + 1, under});
        }
    }

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");

    /** Marks a carved chunk to be checked once it is complete. */
    private static final WaterfallPlatform.Attachment<Boolean> REPAIR =
            WaterfallPlatform.attachment("watercourse_repair", Codec.BOOL);

    /**
     * Marks for good every chunk that carved courses. A neighbouring chunk the courses reach that has been decorated
     * without the mark was generated before the mod was added or before 1.0.0, and holds none of their banks.
     */
    private static final WaterfallPlatform.Attachment<Boolean> CARVED =
            WaterfallPlatform.attachment("watercourse_carved", Codec.BOOL);

    /** Whether courses reach into a chunk, with their water or only their banks. */
    static boolean carved(ChunkAccess chunk) {
        return CARVED.get(chunk) != null;
    }

    /** Whether any work on the courses of a chunk was done. */
    static boolean begun(ChunkAccess chunk) {
        return CARVED.get(chunk) != null || AHEAD.get(chunk) != null;
    }

    /** Courses built on request since the game started, so the debug commands can check them too. */
    private static final java.util.Map<ServerLevel, List<WatercourseShape>> PLACED =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /** How far from a course's water and banks lava is turned to rock. */
    private static final int LAVA_REACH = 4;

    /** Half width from which water counts as a pool rather than a channel, for decoration. */
    private static final float WIDE = 2.5F;

    /**
     * How far around the chunk columns are worked out: one ring to carve against, one more to guard lips, and one to
     * hold the pools above them.
     */
    private static final int RING = 3;

    @Override
    public MapCodec<WatercourseFeature> codec() {
        return CODEC;
    }

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) return false;
        long start = System.nanoTime();
        try (Era.Work ignored = Era.make(level.getLevel(), level.getChunk(origin))) {
            boolean carved = carve(level, origin);
            carved |= WeepingWallCarver.place(level, ChunkPos.containing(origin));
            carved |= CoralCarver.place(level, ChunkPos.containing(origin));
            carved |= VolcanoCarver.place(level, ChunkPos.containing(origin));
            carved |= SulfurSpringCarver.place(level, ChunkPos.containing(origin));
            carved |= WetlandCarver.place(level, ChunkPos.containing(origin));
            carved |= PaleCarver.place(level, ChunkPos.containing(origin));
            carved |= DryCarver.place(level, ChunkPos.containing(origin));
            carved |= MushroomCarver.place(level, ChunkPos.containing(origin));
            (carved ? WatercoursePlanner.Stats.CARVED : WatercoursePlanner.Stats.CHUNKS).add(System.nanoTime() - start);
            return carved;
        }
    }

    private static boolean carve(WorldGenLevel level, BlockPos origin) {
        ChunkPos chunk = ChunkPos.containing(origin);
        WatercoursePlanner planner = WatercoursePlanner.of(level.getLevel());
        if (planner.shared()) {
            // Another mod draws this world's rivers. Falls are added to them once the land is complete.
            SharedLand.mark(level.getChunk(chunk.x(), chunk.z()));
            return false;
        }
        // Its courses may still be led together with water that is not in the noise.
        SharedLand.mark(level.getChunk(chunk.x(), chunk.z()));
        if (!carveAround(level, planner, chunk)) return false;
        ChunkAccess access = level.getChunk(chunk.x(), chunk.z());
        CARVED.set(access, true);
        // Features of neighbouring chunks may still cut into this water; the chunk checks it once it is complete.
        REPAIR.set(access, true);
        return true;
    }

    /**
     * Which columns of a chunk waiting for its features were carved ahead of time, by the chunks around it: one bit
     * for each, row by row.
     */
    private static final WaterfallPlatform.Attachment<List<Long>> AHEAD =
            WaterfallPlatform.attachment("watercourse_ahead", Codec.LONG.listOf());

    /** How much of the far side of a neighbouring chunk is left to it: carving a column reads the ones around it. */
    private static final int FAR_SIDE = 2;

    /** What courses make of a chunk about to be carved, or null for its field when none touches it. */
    private record Ready(List<WatercourseShape> shapes, Column[][] field) {}

    /** The most chunks whose field is kept until all the chunks around them are carved. */
    private static final int READY_CHUNKS = 1024;
    private static final java.util.Map<WatercoursePlanner, java.util.Map<Long, Ready>> READY =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * Carves a chunk, and before it what lies within reach of its trees and plants in the chunks around it. Trees and
     * plants grow out over the edges of their chunk, and one grown over land that was carved later would lose half
     * its crown or the ground under it. This way everything grows on land that is already finished.
     */
    private static boolean carveAround(WorldGenLevel level, WatercoursePlanner planner, ChunkPos chunk) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx != 0 || dz != 0) carveAhead(level, planner, chunk.x() + dx, chunk.z() + dz, dx, dz);
            }
        }
        Ready ready = carveAhead(level, planner, chunk.x(), chunk.z(), 0, 0);
        if (ready.field() == null) return false;
        TravertineFalls.bare(level, ready.shapes(), ready.field(), chunk.getMinBlockX(), chunk.getMinBlockZ());
        WatercourseDecoration.decorate(level, ready.shapes(), ready.field(), chunk.getMinBlockX(), chunk.getMinBlockZ());
        SavannaGround.decorate(level, ready.shapes(), ready.field(), chunk.getMinBlockX(), chunk.getMinBlockZ());
        HotSprings.decorate(level, ready.shapes(), ready.field(), chunk.getMinBlockX(), chunk.getMinBlockZ());
        PondLife.decorate(level, ready.shapes(), ready.field(), chunk.getMinBlockX(), chunk.getMinBlockZ());
        RockArcs.build(level, ready.shapes(), ready.field(), chunk.getMinBlockX(), chunk.getMinBlockZ());
        CircleFalls.decorate(level, ready.shapes(), ready.field(), chunk.getMinBlockX(), chunk.getMinBlockZ());
        FallenTrees.build(level, ready.shapes(), chunk.getMinBlockX(), chunk.getMinBlockZ());
        FallTreasures.build(level, ready.shapes(), chunk.getMinBlockX(), chunk.getMinBlockZ());
        RiverFlora.decorate(level, ready.shapes(), ready.field(), chunk.getMinBlockX(), chunk.getMinBlockZ());
        FrozenRivers.freeze(level, planner, ready.shapes(), ready.field(), chunk.getMinBlockX(), chunk.getMinBlockZ());
        impacts(level, chunk, ready.shapes(), ready.field());
        return true;
    }

    /** Carves the columns of a chunk that are still to be carved, but for its far side when it is a neighbour. */
    private static Ready carveAhead(WorldGenLevel level, WatercoursePlanner planner, int cx, int cz, int dx, int dz) {
        ChunkAccess access = level.getChunk(cx, cz);
        boolean own = dx == 0 && dz == 0;
        // A chunk with its features already carved itself, or is from before the mod was added.
        if (!own && (access.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES) || planner.era().strange(access))) return null;
        ChunkPos chunk = new ChunkPos(cx, cz);
        Ready ready = ready(level, planner, chunk, own);
        if (ready.field() == null) return ready;
        List<Long> before = AHEAD.getOrElse(access, List.of(0L, 0L, 0L, 0L));
        long[] done = before.stream().mapToLong(Long::longValue).toArray();
        List<BlockPos> flowing = new ArrayList<>();
        WatercourseTerrain land = planner.terrain();
        boolean carved = false;
        for (int x = dx < 0 ? FAR_SIDE : 0; x < (dx > 0 ? 16 - FAR_SIDE : 16); x++) {
            for (int z = dz < 0 ? FAR_SIDE : 0; z < (dz > 0 ? 16 - FAR_SIDE : 16); z++) {
                int column = x << 4 | z;
                long bit = 1L << (column & 63);
                if ((done[column >> 6] & bit) != 0) continue;
                done[column >> 6] |= bit;
                carved = true;
                make(level, land, ready.shapes(), ready.field(), x + 1, z + 1, chunk.getMinBlockX() + x,
                        chunk.getMinBlockZ() + z, flowing);
            }
        }
        flowing.forEach(pos -> level.scheduleTick(pos, Fluids.FLOWING_WATER, 0));
        if (own) AHEAD.remove(access);
        else if (carved) {
            planner.era().claim(access);
            AHEAD.set(access, java.util.Arrays.stream(done).boxed().toList());
        }
        return ready;
    }

    /** What the courses make of a chunk, worked out once for all the chunks that carve some of it. */
    private static Ready ready(WorldGenLevel level, WatercoursePlanner planner, ChunkPos chunk, boolean last) {
        java.util.Map<Long, Ready> fields = READY.computeIfAbsent(planner, key -> java.util.Collections.synchronizedMap(
                new java.util.LinkedHashMap<>() {
                    @Override
                    protected boolean removeEldestEntry(java.util.Map.Entry<Long, Ready> eldest) {
                        return size() > READY_CHUNKS;
                    }
                }));
        long key = ChunkPos.pack(chunk.x(), chunk.z());
        Ready ready = last ? fields.remove(key) : fields.get(key);
        if (ready != null) return ready;
        List<WatercourseShape> shapes = shapes(planner, chunk.getMinBlockX(), chunk.getMinBlockZ());
        Column[][] field = copy(Plan.kept(planner, shapes, chunk.x(), chunk.z()));
        if (field != null) seal(planner.era(), field, chunk, (cx, cz) -> level.getChunk(cx, cz, ChunkStatus.EMPTY, false));
        ready = new Ready(shapes, field);
        if (!last) fields.put(key, ready);
        return ready;
    }

    /**
     * Carves a course built on request into the loaded world at once, chunk by chunk, or carves nothing and returns
     * false when a chunk it reaches, or one next to it, isn't loaded.
     */
    static boolean carveNow(ServerLevel level, WatercourseShape shape) {
        // The shape's bounds already hold its banks.
        int fromX = SectionPos.blockToSectionCoord(shape.minX - RING);
        int toX = SectionPos.blockToSectionCoord(shape.maxX + RING);
        int fromZ = SectionPos.blockToSectionCoord(shape.minZ - RING);
        int toZ = SectionPos.blockToSectionCoord(shape.maxZ + RING);
        for (int cx = fromX - 1; cx <= toX + 1; cx++) {
            for (int cz = fromZ - 1; cz <= toZ + 1; cz++) {
                if (level.getChunkSource().getChunkNow(cx, cz) == null) return false;
            }
        }
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        shape.alone = true;
        boolean carved = false;
        for (int cx = fromX; cx <= toX; cx++) {
            for (int cz = fromZ; cz <= toZ; cz++) {
                carved |= carve(level, planner, new ChunkPos(cx, cz), List.of(shape));
            }
        }
        if (carved) PLACED.computeIfAbsent(level, key -> new java.util.concurrent.CopyOnWriteArrayList<>()).add(shape);
        return carved;
    }

    /** What courses make of a chunk, worked out ahead of carving it. */
    record Plan(Column[][] field) {
        /** Reads only the planner, so any thread may ask. Null when none of the courses touches the chunk. */
        static Plan of(WatercoursePlanner planner, List<WatercourseShape> shapes, int cx, int cz) {
            Column[][] field = WatercourseFeature.field(planner, shapes, SectionPos.sectionToBlockCoord(cx),
                    SectionPos.sectionToBlockCoord(cz));
            return field == null ? null : new Plan(field);
        }

        /** Chunks kept that are worked out more than once: for the wood that lies there, to carve them, and to check them. */
        private static final int KEPT = 768;
        private static final Plan UNTOUCHED = new Plan(null);

        /** What all courses a planner knows of make of a chunk, or null when none touches it. Kept for when the chunk is finished. */
        static Plan whole(WatercoursePlanner planner, int cx, int cz) {
            Column[][] field = kept(planner, shapes(planner, cx << 4, cz << 4), cx, cz);
            return field == null ? null : new Plan(field);
        }

        /** Fells the trees of a complete chunk that are in the way. */
        void makeWay(ServerLevel level, LevelChunk chunk) {
            WatercourseTrees.makeWay(level, chunk.getPos(), field);
        }

        /** Closes the caves in the ground right beside still water, once all of it is carved, so none of it runs into them. */
        void close(ServerLevel level, LevelChunk chunk, java.util.function.IntBinaryOperator grounds) {
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int dx = 1; dx <= 16; dx++) {
                for (int dz = 1; dz <= 16; dz++) {
                    Column column = field[dx][dz];
                    if (column.kind() != Kind.WATER || column.recessed()) continue;
                    int bed = column.level();
                    pos.set(chunk.getPos().getMinBlockX() + dx - 1, bed, chunk.getPos().getMinBlockZ() + dz - 1);
                    while (level.getFluidState(pos.setY(bed)).isSource()) bed--;
                    for (int[] side : CoralFalls.SIDES) {
                        int x = chunk.getPos().getMinBlockX() + dx - 1 + side[0];
                        int z = chunk.getPos().getMinBlockZ() + dz - 1 + side[1];
                        Column next = field[dx + side[0]][dz + side[1]];
                        int ground = grounds.applyAsInt(x, z);
                        int top = next.kind() == Kind.WATER ? Math.min(ground, next.bed() - 1)
                                : next.kind() == Kind.BANK ? WatercourseBanks.cut(next, ground) : ground;
                        for (int y = bed + 1; y <= Math.min(top, column.level()); y++) {
                            if (level.getBlockState(pos.set(x, y, z)).isAir()) {
                                level.setBlock(pos, fill(level, pos), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                            }
                        }
                    }
                }
            }
        }

        /**
         * Carves the courses into a complete chunk, but for what grows and lies on them.
         *
         * @param flowing gets the water that has to be set going once the chunks around are carved as well
         */
        void columns(ServerLevel level, LevelChunk chunk, List<WatercourseShape> shapes, List<BlockPos> flowing) {
            WatercourseFeature.columns(level, chunk.getPos(), shapes, field, flowing);
            CARVED.set(chunk, true);
        }

        /** Adds what grows and lies on them, once the chunks around it are carved as well. */
        void dress(ServerLevel level, LevelChunk chunk, List<WatercourseShape> shapes) {
            WatercourseFeature.dress(level, chunk.getPos(), shapes, field);
            WatercourseTrees.tidy(level, chunk, field);
        }
        private static final java.util.Map<WatercoursePlanner, java.util.Map<Long, Plan>> PLANS =
                java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

        /** The same for all planned courses of a chunk, from what is kept if it is there. Nobody may change it. */
        static Column[][] kept(WatercoursePlanner planner, List<WatercourseShape> shapes, int cx, int cz) {
            java.util.Map<Long, Plan> plans = PLANS.computeIfAbsent(planner, key -> java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<>(256, 0.75F, true) {
                        @Override
                        protected boolean removeEldestEntry(java.util.Map.Entry<Long, Plan> eldest) {
                            return size() > KEPT;
                        }
                    }));
            long key = ChunkPos.pack(cx, cz);
            Plan plan = plans.get(key);
            if (plan == null) {
                plan = of(planner, shapes, cx, cz);
                plans.put(key, plan == null ? UNTOUCHED : plan);
            }
            return plan == null ? null : plan.field();
        }

        /**
         * Makes a complete chunk ready for a fall on a river that is already there: the river's old water above the
         * new is gone, its old bed beside the new is ground again, and no tree is left standing on air. Every chunk
         * of a fall is cleared before the first is carved, so none of them meets the old water of another.
         */
        void clear(ServerLevel level, LevelChunk chunk, List<WatercourseShape> shapes) {
            clear(level, chunk, shapes.getFirst()::oldGround, shapes.getFirst()::oldWater, (x, z) -> true);
        }

        /** The same for some columns of land known in another way. */
        void clear(ServerLevel level, LevelChunk chunk, java.util.function.IntBinaryOperator grounds, java.util.function.IntBinaryOperator waters,
                   java.util.function.BiPredicate<Integer, Integer> which) {
            int x0 = chunk.getPos().getMinBlockX();
            int z0 = chunk.getPos().getMinBlockZ();
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    Column column = field[dx + 1][dz + 1];
                    if (column.kind() != Kind.WATER && column.kind() != Kind.BANK) continue;
                    int x = x0 + dx;
                    int z = z0 + dz;
                    if (!which.test(x, z)) continue;
                    int ground = grounds.applyAsInt(x, z);
                    int old = waters.applyAsInt(x, z);
                    if (column.kind() == Kind.BANK && old == RiverReader.DRY
                            && WatercourseBanks.raise(column, ground) == ground
                            && WatercourseBanks.cut(column, ground) >= ground) {
                        continue;
                    }
                    WaterfallCanopy.fell(level, pos.set(x, ground + 1, z));
                    int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                    for (int y = top; y > ground; y--) {
                        BlockState state = level.getBlockState(pos.setY(y));
                        if (state.isAir() || WaterfallCanopy.foliage(state)) continue;
                        BlockState now = column.kind() == Kind.BANK && y <= old ? fill(level, pos)
                                : y > column.level() || column.kind() == Kind.BANK || state.getFluidState().isEmpty()
                                ? AIR : WATER;
                        level.setBlock(pos.setY(y), now, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                    }
                    if (column.kind() == Kind.BANK) continue;
                    // A lip's straight line can carry its pool out over lower ground, which then needs rock under it.
                    for (int y = ground + 1; y < (column.recessed() ? column.floor() : column.bed()); y++) {
                        level.setBlock(pos.setY(y), fill(level, pos), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                    }
                }
            }
        }

        /** Carves the courses into a complete chunk. */
        void carve(ServerLevel level, LevelChunk chunk, List<WatercourseShape> shapes) {
            WatercourseFeature.carve(level, chunk.getPos(), shapes, field);
            WatercourseTrees.tidy(level, chunk, field);
            CARVED.set(chunk, true);
        }
    }

    /** Remembers a course built after its land was generated, for the debug commands. */
    static void remember(ServerLevel level, WatercourseShape shape) {
        PLACED.computeIfAbsent(level, key -> new java.util.concurrent.CopyOnWriteArrayList<>()).add(shape);
    }

    /** The courses built on request in a level since the game started. */
    static List<WatercourseShape> placed(ServerLevel level) {
        return PLACED.getOrDefault(level, List.of());
    }

    /** Carves a course built on request into a complete chunk. */
    private static boolean carve(ServerLevel level, WatercoursePlanner planner, ChunkPos chunk,
                                 List<WatercourseShape> shapes) {
        int x0 = chunk.getMinBlockX();
        int z0 = chunk.getMinBlockZ();
        Column[][] field = field(planner, shapes, x0, z0);
        if (field == null) return false;
        WatercourseTrees.makeWay(level, chunk, field);
        carve(level, chunk, shapes, field);
        WatercourseTrees.tidy(level, level.getChunk(chunk.x(), chunk.z()), field);
        return true;
    }

    private static void carve(WorldGenLevel level, ChunkPos chunk, List<WatercourseShape> shapes, Column[][] field) {
        List<BlockPos> flowing = new ArrayList<>();
        columns(level, chunk, shapes, field, flowing);
        flowing.forEach(pos -> level.scheduleTick(pos, Fluids.FLOWING_WATER, 0));
        dress(level, chunk, shapes, field);
    }

    private static void columns(WorldGenLevel level, ChunkPos chunk, List<WatercourseShape> shapes, Column[][] field, List<BlockPos> flowing) {
        int x0 = chunk.getMinBlockX();
        int z0 = chunk.getMinBlockZ();
        WatercourseTerrain land = WatercoursePlanner.of(level.getLevel()).terrain();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                make(level, land, shapes, field, dx + 1, dz + 1, x0 + dx, z0 + dz, flowing);
            }
        }
    }

    private static void dress(WorldGenLevel level, ChunkPos chunk, List<WatercourseShape> shapes, Column[][] field) {
        int x0 = chunk.getMinBlockX();
        int z0 = chunk.getMinBlockZ();
        WatercourseDecoration.decorate(level, shapes, field, x0, z0);
        SavannaGround.decorate(level, shapes, field, x0, z0);
        HotSprings.decorate(level, shapes, field, x0, z0);
        RiverFlora.decorate(level, shapes, field, x0, z0);
        impacts(level, chunk, shapes, field);
    }

    /** The rock a column needs under its water, from one height to another, or null: that of a lip and under the big lakes. */
    private static int[] footing(List<WatercourseShape> shapes, Column[][] field, int fx, int fz, int x, int z) {
        Column column = field[fx][fz];
        int[] face = WatercourseRims.face(shapes, field, fx, fz, x, z);
        for (WatercourseShape shape : shapes) {
            if (shape.great != null) face = join(face, shape.great.footing(x, z, column));
            if (shape.tiered != null) face = join(face, shape.tiered.footing(x, z, column));
            if (shape.spiral != null) face = join(face, shape.spiral.footing(x, z));
            if (shape.colossal != null) face = join(face, shape.colossal.footing(x, z, column));
            if (shape.circle != null) face = join(face, shape.circle.footing(x, z, column));
            if (shape.swallow != null && shape.swallow.near(x, z)) face = join(face, shape.swallow.footing(x, z, column));
        }
        GreatSources.Lake lake = column.kind() == Kind.WATER ? GreatSources.of(shapes, column) : null;
        return lake == null ? face : join(face, lake.footing(x, z, column));
    }

    private static int[] join(int[] a, int[] b) {
        return a == null ? b : b == null ? a : new int[]{Math.min(a[0], b[0]), Math.max(a[1], b[1])};
    }

    /** Makes all of a column: the rock a fall runs down, the course itself, and the rock at the rim of its pool. */
    private static void make(WorldGenLevel level, WatercourseTerrain land, List<WatercourseShape> shapes, Column[][] field,
                             int fx, int fz, int x, int z, List<BlockPos> flowing) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int[] face = footing(shapes, field, fx, fz, x, z);
        if (face != null) rock(level, pos, face[0], face[1]);
        double near = FallGround.near(shapes, field[fx][fz], x, z);
        carve(level, land, shapes, field, fx, fz, x, z, near, flowing,
                CliffRivers.owns(shapes, field[fx][fz]) || ColossalFalls.owns(shapes, field[fx][fz]));
        if (SlideFalls.owns(field[fx][fz])) return;
        ColossalFalls.finish(level, shapes, field[fx][fz], pos);
        KeyholeFalls.finish(level, shapes, field, fx, fz, x, z, near, pos);
        DesertFalls.finish(level, shapes, field, fx, fz, x, z, near);
        KeyholeFalls.sandstone(level, shapes, field[fx][fz], x, z, pos);
        WatercourseRims.crown(level, field[fx][fz], pos);
        WatercourseRims.weather(level, field[fx][fz], pos, near);
        JungleFalls.brow(level, shapes, field[fx][fz], pos);
    }

    private static Column[][] copy(Column[][] field) {
        if (field == null) return null;
        Column[][] copy = new Column[field.length][];
        for (int i = 0; i < field.length; i++) copy[i] = field[i].clone();
        return copy;
    }

    private static List<WatercourseShape> shapes(WatercoursePlanner planner, int x0, int z0) {
        long start = System.nanoTime();
        List<WatercourseShape> shapes = planner.shapesTouching(x0 - 1, z0 - 1, x0 + 16, z0 + 16);
        WatercoursePlanner.Stats.LOOKUPS.add(System.nanoTime() - start);
        return shapes;
    }

    /** Saves where the falls of the chunk land, so their spray and sound play there. */
    private static void impacts(WorldGenLevel level, ChunkPos chunk, List<WatercourseShape> shapes, Column[][] field) {
        List<WaterfallEffects.Impact> impacts = new ArrayList<>();
        WatercoursePlanner planner = WatercoursePlanner.of(level.getLevel());
        for (WatercourseShape shape : shapes) {
            if (FrozenRivers.froze(planner, shape)) continue;
            for (WaterfallEffects.Impact planned : shape.impacts) {
                WaterfallEffects.Impact impact = FallRelief.landing(shape.reliefs.values(), planned);
                int fx = impact.base().getX() - chunk.getMinBlockX() + 1;
                int fz = impact.base().getZ() - chunk.getMinBlockZ() + 1;
                if (fx < 1 || fx > 16 || fz < 1 || fz > 16) continue;
                // Only where this chunk really carved the pool the fall lands in.
                Column column = field[fx][fz];
                if (column.kind() == Kind.WATER && column.level() == impact.base().getY() - 1) impacts.add(impact);
            }
        }
        WaterfallEffects.addImpacts(level.getChunk(chunk.x(), chunk.z()), impacts);
    }

    /**
     * What the courses make of a chunk's columns and the ring around them, with lip corners turned to rock, or null
     * when no course touches the chunk itself. {@code field[1][1]} is the chunk's first column.
     */
    private static Column[][] field(WatercoursePlanner planner, List<WatercourseShape> shapes, int x0, int z0) {
        if (shapes.isEmpty()) return null;

        var terrain = planner.terrain();
        Column[][] raw = raw(shapes, terrain, x0, z0, 16, 16);
        boolean touched = false;
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) touched |= raw[dx + RING][dz + RING].kind() != Kind.NONE;
        }
        if (!touched) return null;
        Column[][] field = finish(shapes, terrain, raw, x0, z0);
        WatercourseStrays.fill(planner, shapes, field, x0, z0, true);
        WatercourseRelief.apply(planner, shapes, field, x0 - 1, z0 - 1);
        SlideFalls.keep(raw, field, RING - 1);
        RockArcs.stand(planner, shapes, field, x0 - 1, z0 - 1);
        return field;
    }

    /** The columns of a piece of land as the shapes alone make them, {@link #RING} further out on every side. */
    private static Column[][] raw(List<WatercourseShape> shapes, WatercourseTerrain terrain, int x0, int z0, int width,
                                  int length) {
        Column[][] raw = new Column[width + 2 * RING][length + 2 * RING];
        for (int rx = 0; rx < raw.length; rx++) {
            for (int rz = 0; rz < raw[rx].length; rz++) {
                raw[rx][rz] = classify(shapes, terrain, x0 + rx - RING, z0 + rz - RING);
            }
        }
        return raw;
    }

    /** Those columns, one further out than the land, once rock holds the pools in them. */
    private static Column[][] finish(List<WatercourseShape> shapes, WatercourseTerrain terrain, Column[][] raw, int x0,
                                     int z0) {
        int wide = raw.length;
        int deep = raw[0].length;
        Column[][] held = new Column[wide][deep];
        for (int rx = 1; rx < wide - 1; rx++) {
            for (int rz = 1; rz < deep - 1; rz++) {
                held[rx][rz] = WatercourseRims.hold(shapes, raw, rx, rz, x0 + rx - RING, z0 + rz - RING, terrain.seed());
            }
        }
        Column[][] field = new Column[wide - 2 * RING + 2][deep - 2 * RING + 2];
        for (int fx = 0; fx < field.length; fx++) {
            for (int fz = 0; fz < field[fx].length; fz++) {
                field[fx][fz] = DesertFalls.fallen(shapes, held, fx + RING - 1, fz + RING - 1,
                        guard(held, fx + RING - 1, fz + RING - 1), x0 + fx - 1, z0 + fz - 1, terrain.seed());
            }
        }
        WatercourseRims.lean(shapes, terrain, raw, RING, field, x0, z0);
        SlideFalls.keep(raw, field, RING - 1);
        return field;
    }

    /**
     * The columns of any piece of land just as each chunk there works them out, one further out than the land, but
     * without the reliefs of falls: those are made from these.
     */
    static Column[][] columns(List<WatercourseShape> shapes, WatercourseTerrain terrain, int x0, int z0, int width,
                              int length) {
        return finish(shapes, terrain, raw(shapes, terrain, x0, z0, width, length), x0, z0);
    }

    static void register() {
        LoadedChunks.whenSurrounded(REPAIR, WatercourseFeature::repair);
    }

    /** Finds a chunk around the one being carved, or null if it isn't there. */
    private interface Neighbours {
        ChunkAccess at(int x, int z);
    }

    /**
     * Walls a chunk's water off from each neighbouring chunk the courses reach that was generated before the mod was
     * added, or before 1.0.0: that chunk has none of the courses' channels and banks, so water carved up to it would
     * run out into it. The water beside it becomes bank, and the course ends against it. The same goes for one that was
     * made with other settings, whose courses run elsewhere.
     */
    private static void seal(Era era, Column[][] field, ChunkPos chunk, Neighbours neighbours) {
        int[][] sides = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
        for (int[] side : sides) {
            ChunkAccess neighbour = neighbours.at(chunk.x() + side[0], chunk.z() + side[1]);
            if (neighbour == null || !era.strange(neighbour) && (!neighbour.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES)
                    || CARVED.get(neighbour) != null)) {
                continue;
            }
            for (int i = 1; i <= 16; i++) {
                // The column inside the chunk, and the one beyond it in the old chunk.
                int fx = side[0] < 0 ? 1 : side[0] > 0 ? 16 : i;
                int fz = side[1] < 0 ? 1 : side[1] > 0 ? 16 : i;
                int ox = fx + side[0];
                int oz = fz + side[1];
                if (field[ox][oz].kind() == Kind.NONE) continue;
                field[ox][oz] = Column.NONE;
                Column inside = field[fx][fz];
                if (inside.kind() == Kind.WATER) {
                    field[fx][fz] = Column.rim(inside.level(), 0, inside.theme(), inside.course());
                }
            }
        }
    }

    /** Works out what the repair of a chunk will ask for. */
    static void plan(ServerLevel level, ChunkPos chunk) {
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        if (planner.shared()) return;
        int x0 = chunk.getMinBlockX();
        int z0 = chunk.getMinBlockZ();
        Plan.kept(planner, shapes(planner, x0, z0), chunk.x(), chunk.z());
        FallenTrees.around(planner, x0, z0);
    }

    /**
     * Puts back the course's water, falls and holding ground where features of neighbouring chunks generated later
     * cut into them, such as a dungeon opening onto a recess or glow lichen growing into a fall. Nothing generates
     * into a chunk once it is complete, so this runs once, when the chunk first loads, and clears nothing else.
     */
    private static void repair(ServerLevel level, LevelChunk chunk) {
        if (LOG_PLACEMENTS) LOGGER.info("Checking watercourses in chunk {}", chunk.getPos());
        WatercoursePlanner.Stats.CHECKED.add(0);
        restore(level, chunk);
    }

    /** Puts back what is missing of the courses in a complete chunk, and returns how many blocks that took. */
    static int restore(ServerLevel level, LevelChunk chunk) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        if (planner.shared()) return 0;
        List<WatercourseShape> shapes = shapes(planner, x0, z0);
        Column[][] field = copy(Plan.kept(planner, shapes, chunk.getPos().x(), chunk.getPos().z()));
        if (field == null) return 0;
        seal(planner.era(), field, chunk.getPos(), (cx, cz) -> level.getChunkSource().getChunkNow(cx, cz));
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        FallenTrees.Share wood = FallenTrees.around(planner, x0, z0);
        var frozen = FrozenRivers.among(planner, shapes);
        int restored = WatercourseTrees.uproot(level, chunk, field, wood);
        for (WatercourseShape shape : shapes) FallTreasures.uncover(chunk, shape.treasures);
        restored += quench(chunk, field, x0, z0, pos);
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                if (column.kind() == Kind.NONE) continue;
                pos.set(x0 + dx, 0, z0 + dz);
                if (CliffRivers.wall(column)) restored += CliffRivers.scour(chunk, pos, column);
                restored += PunchbowlFalls.scour(chunk, pos, column);
                if (column.kind() == Kind.WATER) restored += RingFalls.scour(shapes, chunk, pos, column);
                int spill = Integer.MIN_VALUE;
                List<int[]> held = new ArrayList<>();
                int[][] offsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                for (int[] offset : offsets) {
                    Column neighbour = field[dx + 1 + offset[0]][dz + 1 + offset[1]];
                    if (!neighbour.wet()) continue;
                    spill = Math.max(spill, neighbour.level());
                    neighbour.wetRanges(held);
                }
                spill = column.spill(spill);
                if (column.kind() == Kind.WATER && !column.recessed() && CliffRivers.owns(shapes, column)) {
                    restored += CliffRivers.drain(chunk, pos, column, spill);
                }
                int below = column.kind() == Kind.WATER ? column.lowestWater() - 1 : Integer.MAX_VALUE;
                for (int[] range : held) {
                    restored += mend(chunk, pos, range[0], Math.min(range[1], below - 1));
                }
                if (column.kind() != Kind.WATER) continue;
                // Bamboo growing under an overhang puts its top into the rock above it, which can be a pool's bed.
                if (!column.hole()) restored += mend(chunk, pos, column.recessed() ? column.roof() + 1 : column.bed(), column.bed());
                if (column.recessed()) {
                    int footing = column.under() == column.floor() ? WatercourseHollows.FOOTING : 0;
                    restored += mend(chunk, pos, column.floor() - footing, column.floor());
                    for (int[] range : held) {
                        restored += mend(chunk, pos, Math.max(range[0], column.under() + 1),
                                Math.min(range[1], column.roof()));
                    }
                }
                int[] face = footing(shapes, field, dx + 1, dz + 1, x0 + dx, z0 + dz);
                if (face != null) restored += mend(chunk, pos, face[0], face[1]);
                boolean froze = frozen.containsKey(column.course());
                if (column.face() != null) restored += mendFace(level, chunk, pos, column, wood, froze);
                List<int[]> own = new ArrayList<>();
                column.still(own);
                for (int[] range : own) {
                    for (int y = range[0]; y <= range[1]; y++) {
                        if (column.face() != null && (y > column.level() || column.face().covers(y))) continue;
                        if (wood.at(pos.setY(y))) continue;
                        BlockState state = chunk.getBlockState(pos);
                        // Seagrass and kelp hold water too, and in cold biomes the surface freezes; neither is put back.
                        // Leaves a tree grew into the water are, before they decay and leave it to refill.
                        if (!state.getFluidState().isSourceOfType(Fluids.WATER) && !state.is(BlockTags.ICE)
                                || WaterfallCanopy.foliage(state)) {
                            if (LOG_PLACEMENTS) LOGGER.info("Restored water at {} over {}", pos, state);
                            chunk.setBlockState(pos, WATER, Block.UPDATE_SKIP_ON_PLACE);
                            restored++;
                        }
                    }
                }
                for (int y = column.level() + 1; y <= spill && column.face() == null && !froze; y++) {
                    if (wood.at(pos.setY(y))) continue;
                    BlockState state = chunk.getBlockState(pos);
                    BlockState water = column.falling(y, spill);
                    // Dripstone of a neighbouring chunk grows into a hole with water in it, and leaves a source when it breaks.
                    boolean source = column.hole() && state.getFluidState().isSource();
                    if ((state.getFluidState().isEmpty() || source) && !(water == WATER && state.is(BlockTags.ICE))) {
                        chunk.setBlockState(pos, water, Block.UPDATE_SKIP_ON_PLACE);
                        chunk.getFluidTicks().schedule(new ScheduledTick<>(Fluids.FLOWING_WATER, pos.immutable(),
                                level.getGameTime(), level.nextSubTickCount()));
                        restored++;
                    }
                }
            }
        }
        restored += wood.mend(level, chunk);
        restored += WatercourseTrees.tidy(level, chunk, field);
        restored += FrozenRivers.finish(level, chunk, planner, shapes, field);
        SharpDetails.sharpen(level, chunk, field);
        RockSlabs.lay(level, chunk, field);
        LipSlabs.lay(level, chunk, field, wood);
        if (restored > 0) WatercoursePlanner.Stats.REPAIRS.add(restored);
        return restored;
    }

    /** The columns of a complete chunk as {@link #restore} works them out, or null when no course touches it. */
    static Column[][] loaded(ServerLevel level, ChunkPos chunk) {
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        return field(planner, shapes(planner, chunk.getMinBlockX(), chunk.getMinBlockZ()), chunk.getMinBlockX(), chunk.getMinBlockZ());
    }

    /** Fills what no longer holds water between two heights of a column, and returns how many blocks that took. */
    private static int mend(LevelChunk chunk, BlockPos.MutableBlockPos pos, int from, int to) {
        int mended = 0;
        for (int y = from; y <= to; y++) {
            BlockState state = chunk.getBlockState(pos.setY(y));
            if (!state.getFluidState().isEmpty() || holds(state)) continue;
            chunk.setBlockState(pos, fill(chunk, pos), Block.UPDATE_SKIP_ON_PLACE);
            if (LOG_PLACEMENTS) LOGGER.info("Restored ground at {} over {}", pos, state);
            mended++;
        }
        return mended;
    }

    /**
     * Turns a pool column into rock when the bottom of its fall would touch two pools above it, so it can never
     * become a new source. Only the unguarded neighbours decide, so every chunk guards a column the same way.
     */
    private static Column guard(Column[][] raw, int rx, int rz) {
        Column column = raw[rx][rz];
        if (column.kind() == Kind.NONE) {
            // Where a fall on a river ends, the ground beside its last water only has to hold it.
            for (int[] offset : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                Column neighbour = raw[rx + offset[0]][rz + offset[1]];
                if (neighbour.kind() == Kind.WATER && !neighbour.cove()) {
                    return Column.rim(neighbour.level(), 1, neighbour.theme(), neighbour.course());
                }
            }
        }
        if (column.kind() != Kind.WATER) return column;
        int touching = 0;
        int highest = column.level();
        int[][] offsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] offset : offsets) {
            Column neighbour = raw[rx + offset[0]][rz + offset[1]];
            if (!neighbour.wet() || neighbour.level() <= column.level()) continue;
            int top = column.level() + 1;
            boolean reaches = neighbour.kind() == Kind.OUTLET || neighbour.bed() + 1 <= top;
            if (reaches) {
                touching++;
                highest = Math.max(highest, neighbour.level());
            }
        }
        return touching >= 2 ? Column.rim(highest, 0, column.theme(), column.course()) : column;
    }

    /** Decides a column from the shapes, the still water along them and the low ground beside them. */
    static Column classify(List<WatercourseShape> shapes, WatercourseTerrain terrain, int x, int z) {
        return RiverPonds.apply(shapes, terrain, x, z, course(shapes, terrain, x, z));
    }

    /** The same without what {@link RiverPonds} adds, for everything that has to be planned before that. */
    static Column course(List<WatercourseShape> shapes, WatercourseTerrain terrain, int x, int z) {
        Column hot = HotSprings.column(shapes, terrain, x, z);
        return hot != null ? hot : cold(shapes, terrain, x, z);
    }

    /** The same without the pools of {@link HotSprings}. */
    static Column cold(List<WatercourseShape> shapes, WatercourseTerrain terrain, int x, int z) {
        return WatercourseBasins.apply(shapes, terrain, x, z,
                WatercourseCoves.apply(shapes, terrain, x, z, shaped(shapes, terrain, x, z)));
    }

    /** Decides a column from the shapes alone; the nearest course wins where two meet. */
    static Column shaped(List<WatercourseShape> shapes, WatercourseTerrain terrain, int x, int z) {
        WatercourseShape best = null;
        WatercourseShape.Probe probe = null;
        double inside = Double.MAX_VALUE;
        for (WatercourseShape shape : shapes) {
            WatercourseShape.Probe candidate = shape.nearest(x, z);
            if (candidate == null) continue;
            double margin = candidate.inside();
            if (margin < inside) {
                inside = margin;
                best = shape;
                probe = candidate;
            }
        }
        if (best == null) return Column.NONE;
        int index = probe.index();
        WatercourseTheme theme = HotSprings.theme(best, index, x, z, inside);
        long course = best.course.cell().key();
        if (best.spiral != null && probe.source() && best.spiral.owns(x, z)) return best.spiral.column(x, z, theme, course);
        if (best.swallow != null && probe.source() && best.swallow.owns(x, z)) return best.swallow.column(terrain, x, z, best.theme[Math.max(0, probe.index() - 40)], course);
        // The shaft in the last pool of a course that drains underground: its water falls to the pool in the cave.
        if (inside <= -1 && best.sinkAt(x, z)) {
            // Two blocks of still water at least, or ice on the pool would cut the fall off.
            int pool = best.level[index];
            return Column.shaft(best.sink.floor(), best.sink.floor() - 2, pool,
                    pool - Math.max(2, best.spot(index, x, z).depth()), theme, course);
        }
        if (best.circle != null) return best.circle.column(x, z, theme, course);
        if (best.sea != null) return GreatSources.column(shapes, best.sea, terrain, x, z);
        if (best.great != null) {
            Column standing = best.great.standing(terrain, x, z, theme, course);
            if (standing != null) return standing;
            if (probe.source()) return best.great.column(terrain, x, z, theme, course);
        }
        if (best.tiered != null && probe.source()) return best.tiered.column(terrain, x, z, theme, course);
        if (best.colossal != null) {
            Column standing = best.colossal.standing(terrain, x, z, theme, course);
            if (standing != null) return standing;
            if (probe.source()) return best.colossal.column(terrain, x, z, theme, course);
        }
        if (best.keyhole != null && probe.source()) return best.keyhole.column(best, terrain, x, z, theme, course);
        if (probe.source()) {
            Column column = best.source.column(x, z, theme, course);
            boolean cave = column.kind() == Kind.WATER && column.foot() > column.level();
            if (!cave && column.kind() != Kind.BANK) return column;
            WatercourseShape.Lie lie = best.lie(terrain, column.level(), x, z, column.excess());
            if (cave) return column.between(column.stand(), lie.high());
            double stand = Math.max(column.stand(), lie.low());
            return column.between(stand, Math.max(stand, lie.high()));
        }
        // Where a course meets the water it flows into, or leaves the lake it overflows from, that water stays.
        if (best.nearEnd(index)) {
            int surface = best.existingWater(index, x, z, terrain);
            if (surface != Integer.MIN_VALUE) {
                return BasaltFalls.surf(best, terrain, index, x, z, inside, surface, new Column(Kind.OUTLET, surface, surface - 1,
                        0, 0, surface, surface, 0, Integer.MIN_VALUE, 0, 0, theme, true, course));
            }
        }
        WatercourseShape.Spot spot = best.spot(index, x, z, inside);
        int water = spot.level();
        if (best.reworked()) {
            // Away from its falls a river that was already there stays as it is, and so does other water beside it.
            int old = best.oldWater(x, z);
            if (old != RiverReader.DRY && (best.kept(index) || best.stays(index, inside, old, water))) {
                return new Column(Kind.OUTLET, old, Math.min(old - 1, best.oldGround(x, z)), 0, 0, old, old, 0,
                        Integer.MIN_VALUE, 0, 0, theme, true, course);
            }
            if (best.kept(index)) {
                // Only the hollow in front of a fall stays open there too.
                WatercourseShape.Bank open = best.hollow(terrain, index, x, z, inside);
                return open == null ? Column.NONE : Column.bank(open.level(), Math.max(1, inside), 0, open.foot(), open.low(), 0, theme, course)
                        .between(open.low(), open.high());
            }
        }
        if (best.slide != null && inside <= 0) {
            Column slide = best.slide.column(index, x, z, inside <= -1 ? spot.depth() : 1, theme, course);
            if (slide != null) return slide;
        }
        double off = inside <= 0 && !best.sinkAt(x, z) ? WatercourseRims.offArm(best, index, x, z, terrain.seed()) : 0;
        if (off > 0) {
            WatercourseShape.Bank bank = best.bank(terrain, index, x, z, off);
            // An arm is part of the pool's rim, so it comes down to the pool and the cliff only begins behind it.
            return Column.bank(bank.level(), off, 1, bank.foot(), bank.foot(), spot.sheer(), theme, course)
                    .between(bank.foot(), Math.max(bank.foot(), bank.high()));
        }
        if (inside <= 0 && !best.sinkAt(x, z) && (WatercourseRims.shore(best, index, x, z, terrain.seed())
                || best.cherry != null && best.cherry.shelf(index, x, z, inside))) {
            return Column.rim(water, 0, theme, course);
        }
        if (inside <= 0) {
            int depth = inside <= -1 ? spot.depth() : 1;
            int bed = water - depth;
            WatercourseShape.Step step = spot.recess();
            if (step != null) {
                // A hollow under a rock roof, with the water of the pool below or dry ground on its floor.
                WatercourseHollows.Open open = WatercourseHollows.of(step, x, z, bed, terrain.seed());
                if (open != null) {
                    return new Column(Kind.WATER, water, bed, 0, 0, water, water, 0, open.roof(), open.under(), open.floor(),
                            theme, false, course);
                }
            }
            return Column.water(water, bed, theme, best.half[index] >= WIDE, course);
        }
        double ease = WatercourseBanks.ease(inside, best.bankAt(index));
        WatercourseShape.Bank bank = best.bank(terrain, index, x, z, inside);
        if (best.cliff != null) {
            Column cliff = best.cliff.bank(index, x, z, inside, bank, theme, course);
            if (cliff != null) return cliff;
        }
        if (best.twin != null) {
            Column rock = best.twin.ground(index, x, z, inside, theme, course);
            if (rock != null) return rock;
        }
        Column bowl = PunchbowlFalls.bank(best, index, x, z, inside, bank, theme, course);
        if (bowl != null) return bowl;
        if (best.keyhole != null) bank = best.keyhole.bank(bank, x, z);
        Column wall = BasaltFalls.bank(best, terrain, index, x, z, inside, bank.level(), spot.sheer());
        if (wall != null) return wall;
        double roof = best.source == null ? Integer.MIN_VALUE : best.source.beside(x, z, bank.level(), inside);
        return Column.bank(bank.level(), inside, ease, bank.foot(), bank.low(), spot.sheer(), theme, course)
                .between(Math.max(bank.low(), roof - WatercourseBanks.dyke(inside)), Math.max(bank.high(), roof));
    }

    /** @param near how close the column is to a fall, see {@link FallGround#near} */
    private static void carve(WorldGenLevel level, WatercourseTerrain land, List<WatercourseShape> shapes, Column[][] field,
                              int fx, int fz, int x, int z, double near, List<BlockPos> flowing, boolean cliff) {
        Column column = field[fx][fz];
        if (column.kind() == Kind.NONE) return;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        // A complete chunk, for a course built on request, keeps only the heightmap of the finished world.
        int top = level.getHeight(level instanceof ServerLevel ? Heightmap.Types.WORLD_SURFACE
                : Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
        BlockState surface = level.getBlockState(pos.setY(top));

        // The highest water beside this column, and the heights its neighbours' water needs held.
        int spill = Integer.MIN_VALUE;
        List<int[]> held = new ArrayList<>();
        int[][] offsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] offset : offsets) {
            Column neighbour = field[fx + offset[0]][fz + offset[1]];
            if (!neighbour.wet()) continue;
            spill = Math.max(spill, neighbour.level());
            neighbour.wetRanges(held);
        }
        spill = column.spill(spill);
        if (!column.hole()) {
            for (int[] offset : offsets) {
                Column hole = field[fx + offset[0]][fz + offset[1]];
                if (hole.hole()) CircleFalls.seal(level, pos, hole.level() + 1, column.wet() ? column.bed() - 1 : column.level());
            }
        }

        switch (column.kind()) {
            case WATER -> {
                int water = column.level();
                int bed = column.bed();
                int lowest = column.recessed() ? column.floor() : bed;
                // Neighbouring water that reaches lower than this column's own must still meet solid ground here.
                // Still water may already stand there: under a sinkhole, that of the cave or hall its shaft falls into.
                for (int[] range : held) {
                    for (int y = range[0]; y <= Math.min(range[1], lowest - 1); y++) {
                        if (!level.getFluidState(pos.setY(y)).isSourceOfType(Fluids.WATER)) holdRange(level, pos, y, y);
                    }
                }
                if (column.recessed()) {
                    if (column.under() == column.floor()) {
                        rock(level, pos, column.floor() - WatercourseHollows.FOOTING, column.floor() - 1);
                    }
                    bed(level, pos.setY(column.floor()), column.theme());
                    for (int y = column.floor() + 1; y <= column.under(); y++) {
                        level.setBlock(pos.setY(y), WATER, Block.UPDATE_CLIENTS);
                    }
                    clearAbove(level, pos, column.under() + 1, column.roof());
                    // Water beside the hollow above its own surface would run into it.
                    for (int[] range : held) {
                        holdRange(level, pos, Math.max(range[0], column.under() + 1), Math.min(range[1], column.roof()));
                    }
                    rock(level, pos, column.roof() + 1, bed - 1);
                    Column[] beside = new Column[offsets.length];
                    for (int i = 0; i < offsets.length; i++) beside[i] = field[fx + offsets[i][0]][fz + offsets[i][1]];
                    for (int y = column.under() + 1; y <= column.roof(); y++) {
                        if (WatercourseHollows.boss(column, beside, x, y, z, level.getSeed())) rock(level, pos, y, y);
                    }
                }
                // A shoal can lie higher than the land it is laid on, or than other water there.
                if (!column.recessed() && !column.shaft() && !column.hole() && top < bed) {
                    int ground = bed - 1;
                    while (ground > bed - SHOAL && !holds(level.getBlockState(pos.setY(ground)))) ground--;
                    if (ground > bed - SHOAL) holdRange(level, pos, ground + 1, bed - 1);
                }
                if (column.cove()) {
                    // The land around holds this water but for caves that open into it.
                    for (int[] offset : offsets) {
                        if (field[fx + offset[0]][fz + offset[1]].kind() != Kind.NONE) continue;
                        for (int y = bed + 1; y <= water; y++) {
                            if (level.getFluidState(pos.set(x + offset[0], y, z + offset[1])).isEmpty()) holdRange(level, pos, y, y);
                        }
                    }
                    pos.set(x, bed, z);
                }
                if (!column.hole()) bed(level, pos.setY(bed), column.theme());
                for (int y = bed + 1; y <= water && !column.hole(); y++) level.setBlock(pos.setY(y), WATER, Block.UPDATE_CLIENTS);
                int fallTop = water;
                if (spill > water) {
                    // Below a lip: the higher water spills over at the top and falls to this column's surface.
                    fallTop = spill;
                    for (int y = water + 1; y <= spill; y++) {
                        level.setBlock(pos.setY(y), column.falling(y, spill), Block.UPDATE_CLIENTS);
                        flowing.add(pos.immutable());
                    }
                }
                int open = top;
                if (column.foot() > water) {
                    int cover = holds(surface) ? WatercourseBanks.cover(column, top) : top;
                    open = caveTop(level, pos, water, (int) column.foot(), cover);
                    if (cover < top && open < cover) {
                        clearAbove(level, pos, cover + 1, top);
                        resurface(level, pos.setY(cover), surface, true);
                    } else if (open == cover) open = top;
                }
                if (column.hole()) CircleFalls.clear(level, pos, fallTop + 1, open);
                else if (cliff) CliffRivers.open(level, field, fx, fz, pos, fallTop + 1, open);
                else clearAbove(level, pos, fallTop + 1, open);
                if (column.face() != null) face(level, pos, column, x, z, near, flowing);
                WatercourseDecoration.dress(level, field, fx, fz, pos, top, near);
            }
            case OUTLET -> {
                int water = column.level();
                // The water this joins has a floor of its own; the course's deeper pools must still meet ground below it.
                for (int[] range : held) {
                    for (int y = range[0]; y <= range[1]; y++) {
                        BlockState state = level.getBlockState(pos.setY(y));
                        if (state.getFluidState().isEmpty() && !holds(state)) {
                            level.setBlock(pos, fill(level, pos), Block.UPDATE_CLIENTS);
                        }
                    }
                }
                if (spill > water) {
                    for (int y = water + 1; y <= spill; y++) {
                        level.setBlock(pos.setY(y), y == spill ? SPILL : FALLING, Block.UPDATE_CLIENTS);
                        flowing.add(pos.immutable());
                    }
                }
            }
            case BANK -> {
                if (SpiralFalls.ground(column)) {
                    SpiralFalls.build(level, field, fx, fz, pos, top, held);
                    return;
                }
                // A complete chunk can have plants standing on its ground.
                int ground = top;
                // An island stands on the bed of any water the land has there.
                boolean island = HorseshoeLakes.island(column) || ColossalFalls.wall(column) || GreatSources.over(level, column, x, z, top);
                while ((island || surface.getFluidState().isEmpty()) && (!holds(surface) || WaterfallCanopy.foliage(surface))
                        && ground > level.getMinY()) {
                    surface = level.getBlockState(pos.setY(--ground));
                }
                if (island) surface = HorseshoeLakes.soil(surface);
                int solidTo = Integer.MIN_VALUE;
                for (int[] range : held) solidTo = Math.max(solidTo, range[1]);
                // Low ground beside the water is built up into an apron that eases down to the land around it. Water
                // already standing there keeps its place but for what holds this water apart from it.
                int raised;
                if (surface.getFluidState().isEmpty()) {
                    raised = Math.max(solidTo, WatercourseBanks.raise(column, ground));
                    int closed = WatercourseBanks.closed(shapes, land, column, x, z, raised);
                    // The floor of a cave is no ground to build with where the land around is green.
                    if ((column.filled() || closed > raised) && Math.max(closed, raised) > ground
                            && (surface.is(BlockTags.BASE_STONE_OVERWORLD) || surface.is(Blocks.DIRT))) {
                        surface = turf(level.getBiome(pos.setY(Math.max(closed, raised))), surface);
                    }
                    raised = Math.max(raised, closed);
                    if (raised > ground) build(level, pos, ground, raised, GreatSources.shore(column) ? LakeShores.ground(level, pos, column, IceFalls.ground(surface, true), ground)
                            : IceFalls.ground(surface, true));
                    else raised = Integer.MIN_VALUE;
                } else {
                    raised = column.excess() <= LEVEE ? column.level() - (int) column.excess() : Integer.MIN_VALUE;
                    holdRange(level, pos, ground + 1, raised);
                }
                for (int[] range : held) holdRange(level, pos, range[0], range[1]);
                int newTop = Math.max(top, raised);
                int floor = Math.max(WatercourseBanks.cut(column, Math.max(ground, raised)),
                        Math.max(solidTo, raised)) + 1;
                if (CliffRivers.wall(column)) {
                    floor = Math.max(CliffRivers.firm(level, pos, column, Math.min(floor - 1, newTop)), Math.max(solidTo, raised)) + 1;
                }
                if (cliff && surface.getFluidState().isEmpty()) {
                    CliffRivers.plug(level, pos, column.level() + 1, Math.min(floor - 1, newTop));
                }
                if (floor <= newTop) {
                    if (cliff) {
                        CliffRivers.open(level, field, fx, fz, pos, floor, newTop);
                    } else {
                        clearAbove(level, pos, floor, newTop);
                        cover(level, pos, column, floor - 1, surface);
                    }
                    resurface(level, pos.setY(floor - 1), surface,
                            CliffRivers.wall(column) ? CliffRivers.keepsSoil(column, Math.max(ground, raised))
                                    : WatercourseBanks.keepsSoil(column, floor - 1) && !FallWalls.bare(level.getSeed(), column, x, floor - 1, z));
                }
                niches(level, pos, column, x, z, Math.min(newTop, floor - 1), held);
                // Ground the course left as it was further out keeps its own rock and soil too.
                boolean shaped = floor <= newTop || raised != Integer.MIN_VALUE;
                if (!CliffRivers.wall(column) && (shaped || column.excess() <= DRESSED || BasaltFalls.bare(field, fx, fz))) {
                    WatercourseDecoration.dress(level, field, fx, fz, pos, newTop, near);
                }
            }
            default -> {
            }
        }
    }

    /**
     * Turns to rock the lava that springs opened in the walls of a course's cut, within reach of its water: lava runs
     * up to three blocks out of a wall before it falls.
     */
    private static int quench(LevelChunk chunk, Column[][] field, int x0, int z0, BlockPos.MutableBlockPos pos) {
        int quenched = 0;
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                int lowest = Integer.MAX_VALUE;
                for (int fx = Math.max(0, dx + 1 - LAVA_REACH); fx <= Math.min(17, dx + 1 + LAVA_REACH); fx++) {
                    for (int fz = Math.max(0, dz + 1 - LAVA_REACH); fz <= Math.min(17, dz + 1 + LAVA_REACH); fz++) {
                        Column near = field[fx][fz];
                        if (near.kind() == Kind.WATER
                                || near.kind() == Kind.BANK && near.excess() <= WatercourseShape.BANK) {
                            lowest = Math.min(lowest, near.level() - LAVA_REACH);
                        }
                    }
                }
                if (lowest == Integer.MAX_VALUE) continue;
                pos.set(x0 + dx, 0, z0 + dz);
                int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, dx, dz);
                for (int y = lowest; y <= top; y++) {
                    if (chunk.getBlockState(pos.setY(y)).getFluidState().is(FluidTags.LAVA)) {
                        chunk.setBlockState(pos, fill(chunk, pos), Block.UPDATE_SKIP_ON_PLACE);
                        quenched++;
                    }
                }
            }
        }
        return quenched;
    }

    /** Makes every block from {@code from} to {@code to} solid enough to hold water, keeping what already is. */
    private static void holdRange(WorldGenLevel level, BlockPos.MutableBlockPos pos, int from, int to) {
        for (int y = from; y <= to; y++) {
            BlockState state = level.getBlockState(pos.setY(y));
            if (!holds(state)) level.setBlock(pos, fill(level, pos), Block.UPDATE_CLIENTS);
        }
    }

    /** Solid rock that never falls, such as the roof over a recess. */
    private static void rock(WorldGenLevel level, BlockPos.MutableBlockPos pos, int from, int to) {
        for (int y = from; y <= to; y++) {
            BlockState state = level.getBlockState(pos.setY(y));
            if (!holds(state) || state.getBlock() instanceof FallingBlock) {
                level.setBlock(pos, fill(level, pos), Block.UPDATE_CLIENTS);
            }
        }
    }

    /** How far below the bed of a course the ground may lie for it to be filled up to the bed. */
    private static final int SHOAL = 7;

    /** Rock left over the cave a spring runs out of. */
    private static final int CAVE_ROOF = 2;

    /**
     * How high to clear a column of a spring's cave: up to its roof, which is made solid and comes down with the
     * ground, or to the sky where the ground over the water is too thin for one.
     */
    private static int caveTop(WorldGenLevel level, BlockPos.MutableBlockPos pos, int water, int arch, int top) {
        int open = Math.min(arch, top - CAVE_ROOF - 1);
        if (open < water + 2) return top;
        rock(level, pos, open + 1, open + CAVE_ROOF);
        return open;
    }

    /** Writes what the relief of a fall makes of a column over the plain fall carved there. */
    private static void face(WorldGenLevel level, BlockPos.MutableBlockPos pos, Column column, int x, int z, double near,
                             List<BlockPos> flowing) {
        FallRelief.Face face = column.face();
        boolean moss = WatercourseDecoration.lush(level, column.theme(), pos.set(x, column.level() + 1, z));
        TemperateLook look = column.theme() == WatercourseTheme.TEMPERATE ? TemperateLook.of(level.getSeed(), column.course()) : null;
        BasaltFalls.Rock rock = BasaltFalls.rock(column, x, z, column.level(), level.getSeed());
        TravertineFalls.Look karst = TravertineFalls.dresses(column.theme())
                ? TravertineFalls.look(level.getSeed(), column.course()) : null;
        for (int y = face.from(); y <= face.top(); y++) {
            pos.set(x, y, z);
            if (face.rock(y)) {
                BlockState state = level.getBlockState(pos);
                BlockState natural = WatercourseDecoration.natural(state);
                level.setBlock(pos, near <= 0 ? natural : look != null ? look.face(level.getSeed(), x, y, z, moss)
                        : column.theme() == WatercourseTheme.SAVANNA
                        ? SavannaGround.look(level.getSeed(), column.course()).rock(x, y, z)
                        : IceFalls.wears(column.theme()) ? IceFalls.face(column, level.getSeed(), x, y, z, natural)
                        : rock != null ? rock.face(y, moss)
                        : karst != null ? TravertineFalls.face(karst, level.getSeed(), x, y, z, moss)
                        : column.theme().face(level.getSeed(), x, y, z, natural, moss), Block.UPDATE_CLIENTS);
            } else if (face.flows(y)) {
                level.setBlock(pos, flow(face, y), Block.UPDATE_CLIENTS);
                flowing.add(pos.immutable());
            } else if (!level.getBlockState(pos).isAir()) {
                level.setBlock(pos, AIR, Block.UPDATE_CLIENTS);
            }
        }
    }

    /** The water of a relief at a height where it flows. */
    static BlockState flow(FallRelief.Face face, int y) {
        int amount = face.amount(y);
        return amount == 8 ? FALLING : Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 8 - amount);
    }

    /** Puts back what later features cut into the relief of a fall, and returns how many blocks that took. */
    private static int mendFace(ServerLevel level, LevelChunk chunk, BlockPos.MutableBlockPos pos, Column column,
                                FallenTrees.Share wood, boolean froze) {
        FallRelief.Face face = column.face();
        int mended = 0;
        for (int y = face.from(); y <= face.top(); y++) {
            if (wood.at(pos.setY(y))) continue;
            BlockState state = chunk.getBlockState(pos);
            if (face.rock(y)) {
                mended += mend(chunk, pos, y, y);
            } else if (!froze && face.flows(y) && (state.getFluidState().isEmpty() || state.getFluidState().isSource())) {
                chunk.setBlockState(pos, flow(face, y), Block.UPDATE_SKIP_ON_PLACE);
                chunk.getFluidTicks().schedule(new ScheduledTick<>(Fluids.FLOWING_WATER, pos.immutable(),
                        level.getGameTime(), level.nextSubTickCount()));
                mended++;
            }
        }
        return mended;
    }

    private static void bed(WorldGenLevel level, BlockPos.MutableBlockPos pos, WatercourseTheme theme) {
        BlockState state = level.getBlockState(pos);
        // Natural beds of anything but soil and plain stone are kept; those take the theme's bed.
        if (holds(state) && !Waterscape.isSoil(state) && !WatercourseTheme.bandable(state)) return;
        boolean supported = holds(level.getBlockState(pos.below()));
        level.setBlock(pos, WatercourseBeds.bed(level, pos, theme, supported), Block.UPDATE_CLIENTS);
    }

    static void clearAbove(WorldGenLevel level, BlockPos.MutableBlockPos pos, int from, int to) {
        for (int y = from; y <= to; y++) {
            BlockState state = level.getBlockState(pos.setY(y));
            // Over land that is already complete, the crowns of trees beside the cut stay whole.
            if (state.isAir() || level instanceof ServerLevel && WaterfallCanopy.foliage(state)) continue;
            // Where the cut passes through a flooded cave, its water or lava is walled off in rock instead of left
            // to spill into the cut.
            level.setBlock(pos, bordersFluid(level, pos, state) ? fill(level, pos) : AIR, Block.UPDATE_CLIENTS);
        }
    }

    /**
     * Whether a block is still water or lava, or has some beside or above it that would run out if it were cleared.
     * Falling water is left out: the course's own falls run beside open air.
     */
    static boolean bordersFluid(WorldGenLevel level, BlockPos pos, BlockState state) {
        if (state.getFluidState().isSource()) return true;
        if (level.getFluidState(pos.above()).isSource()) return true;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            if (level.getFluidState(pos.relative(side)).isSource()) return true;
        }
        return false;
    }

    /** How far from the water ground that wasn't shaped takes the theme's rock all the same. */
    private static final double DRESSED = 4;

    /** How far from the water a rock face is hollowed out. */
    private static final double NICHES = 2.2;

    /** Hollows out niches and ledges in the face of a wall, where rock above them stays up and no water is near. */
    private static void niches(WorldGenLevel level, BlockPos.MutableBlockPos pos, Column column, int x, int z, int top,
                               List<int[]> held) {
        if (CliffRivers.wall(column) || ColossalFalls.wall(column)) return;
        if (PunchbowlFalls.wall(column)) {
            PunchbowlFalls.hollow(level, pos, column, x, z, top, held);
            return;
        }
        boolean wall = BasaltFalls.wall(column);
        BasaltFalls.Hollow hollow = BasaltFalls.hollow(column, x, z, level.getSeed());
        if (wall ? hollow == null : column.excess() > NICHES || top - column.level() < 4) return;
        for (int y = column.level() + 2; y <= top - 2; y++) {
            if (!(wall ? hollow.at(y)
                    : WatercourseBanks.niche(x, y, z, column.excess(), level.getSeed()))) continue;
            boolean holding = false;
            for (int[] range : held) holding |= y >= range[0] && y <= range[1];
            if (holding) continue;
            BlockState state = level.getBlockState(pos.setY(y));
            BlockState roof = level.getBlockState(pos.setY(y + 1));
            if (!holds(state) || bordersFluid(level, pos.setY(y), state)
                    || !roof.isAir() && roof.getBlock() instanceof FallingBlock) continue;
            level.setBlock(pos, AIR, Block.UPDATE_CLIENTS);
        }
    }

    /**
     * What covers ground that is filled in over bare rock: soil where the land is green, and otherwise the rock. Taken
     * from the biome, as the blocks around may have been changed already, depending on which chunk came first.
     */
    private static BlockState turf(Holder<Biome> biome, BlockState rock) {
        if (biome.is(Biomes.MUSHROOM_FIELDS)) return Blocks.MYCELIUM.defaultBlockState();
        boolean bare = !biome.value().hasPrecipitation() && !biome.is(BiomeTags.IS_SAVANNA) || biome.is(BiomeTags.IS_BADLANDS)
                || biome.is(BiomeTags.IS_BEACH) || biome.is(BiomeTags.IS_OCEAN) || biome.is(Biomes.STONY_SHORE)
                || biome.is(Biomes.STONY_PEAKS) || biome.is(Biomes.JAGGED_PEAKS) || biome.is(Biomes.FROZEN_PEAKS)
                || biome.is(Biomes.SNOWY_SLOPES) || biome.is(Biomes.GROVE) || biome.is(Biomes.ICE_SPIKES)
                || biome.is(Biomes.WINDSWEPT_GRAVELLY_HILLS);
        return bare ? rock : Blocks.GRASS_BLOCK.defaultBlockState();
    }

    /** How thick the ground is made over a cave that a cut would open. */
    private static final int COVER = 3;

    /** Closes a cave whose roof a bank's cut took off, where it goes on below the water beside the bank. */
    private static void cover(WorldGenLevel level, BlockPos.MutableBlockPos pos, Column column, int top, BlockState surface) {
        int low = top;
        while (low > column.level() - SHOAL && !holds(level.getBlockState(pos.setY(low)))) low--;
        if (low < top && low < column.level()) build(level, pos, Math.max(low, top - COVER), top, IceFalls.ground(surface, true));
    }

    /** How deep soil lies on a shaped bank, its surface included. */
    private static final int SOIL_DEPTH = 3;

    /** Builds a column of ground up to a height out of what the land around is made of, with its surface on top. */
    private static void build(WorldGenLevel level, BlockPos.MutableBlockPos pos, int ground, int to,
                              BlockState surface) {
        if (to <= ground) return;
        boolean firm = holds(surface);
        boolean blanket = Waterscape.isSoil(surface) || surface.is(Blocks.SNOW_BLOCK);
        BlockState core = Waterscape.isSoil(surface) ? Blocks.DIRT.defaultBlockState()
                : surface.is(Blocks.SAND) ? Blocks.SANDSTONE.defaultBlockState()
                : surface.is(Blocks.RED_SAND) ? Blocks.RED_SANDSTONE.defaultBlockState()
                : firm && Waterscape.isTerrain(surface) && !(surface.getBlock() instanceof FallingBlock) ? surface
                : Blocks.STONE.defaultBlockState();
        // What grew on the old surface now lies under new ground.
        if (Waterscape.isSoil(surface)) level.setBlock(pos.setY(ground), core, Block.UPDATE_CLIENTS);
        for (int y = ground + 1; y <= to; y++) {
            // Under a few blocks of soil or snow lies rock, as in the hills around, so a high side isn't a wall of either.
            if (blanket && y <= to - SOIL_DEPTH) {
                level.setBlock(pos.setY(y), Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
                continue;
            }
            BlockState state = y == to || y > to - SOIL_DEPTH && surface.getBlock() instanceof FallingBlock ? surface
                    : core;
            level.setBlock(pos.setY(y), firm ? state : core, Block.UPDATE_CLIENTS);
        }
    }

    /**
     * Gives a lowered bank the surface it had, so cut slopes stay grassy, sandy or snowy as the ground was. Where the
     * bank is gentle the soil goes with it over rock the cut has reached; steep banks show that rock.
     */
    private static void resurface(WorldGenLevel level, BlockPos.MutableBlockPos pos, BlockState surface,
                                  boolean gentle) {
        BlockState state = level.getBlockState(pos);
        boolean soil = Waterscape.isSoil(surface);
        if (!soil && !surface.is(BlockTags.SAND) && !surface.is(Blocks.GRAVEL) && !surface.is(Blocks.SNOW_BLOCK)) return;
        if (!holds(state) || !gentle && !Waterscape.isSoil(state)) return;
        BlockState under = soil ? Blocks.DIRT.defaultBlockState() : surface;
        int top = pos.getY();
        for (int y = top; y > top - SOIL_DEPTH; y--) {
            state = level.getBlockState(pos.setY(y));
            boolean replace = y == top || gentle && WatercourseTheme.bandable(state);
            if (!replace) continue;
            // Loose ground needs something under it that stays.
            if (surface.getBlock() instanceof FallingBlock && !holds(level.getBlockState(pos.setY(y - 1)))) break;
            level.setBlock(pos.setY(y), y == top ? surface : under, Block.UPDATE_CLIENTS);
        }
        pos.setY(top);
    }

    /** Ground for a block that must hold water: the nearest natural ground below it in the same column. */
    static BlockState fill(BlockGetter level, BlockPos.MutableBlockPos pos) {
        int y = pos.getY();
        BlockState found = Blocks.STONE.defaultBlockState();
        for (int depth = 1; depth <= 8; depth++) {
            BlockState below = level.getBlockState(pos.setY(y - depth));
            if (Waterscape.isTerrain(below) || Waterscape.isSoil(below)) {
                found = Waterscape.isSoil(below) ? Blocks.DIRT.defaultBlockState()
                        : below.getBlock() instanceof FallingBlock ? Blocks.STONE.defaultBlockState()
                        : IceFalls.ground(below, false);
                break;
            }
        }
        pos.setY(y);
        return found;
    }

    /** Whether water beside or above this block stays put. */
    static boolean holds(BlockState state) {
        return state.getFluidState().isEmpty() && !state.canBeReplaced()
                && (state.isSolidRender() || Waterscape.isTerrain(state));
    }
}
