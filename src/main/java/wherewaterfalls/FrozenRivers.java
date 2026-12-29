package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.settings.Setting;

import java.util.List;
import java.util.function.BiConsumer;

/**
 * Rivers and brooks in the snow that froze, falls and all. Such a course is planned and carved like any other, and its
 * water is turned to ice once everything along it is done. Of the water that came down a fall only the top is left: ice
 * that juts out under the lip like a roof, with icicles hanging from it, before the rock the water ran down.
 *
 * <p>Few courses are drawn, and only those that lie in the snow from their source to their end and meet no other running
 * water, which would run out over the ice.
 */
final class FrozenRivers {
    private static final long SALT = 0x46726F7A656E5276L;
    /** Share of the courses that could freeze which did. */
    static final double CHANCE = 0.25;
    /** Path points from one look at the snow to the next. */
    private static final int LOOK = 4;
    /** The least a course has to fall somewhere. */
    static final int LEAST_FALL = 4;
    /** How far other running water has to stay away. */
    private static final double APART = 7;
    /** The most ice that is left at the top of a fall, from its lip down. */
    private static final int THICKEST = 3;
    private static final int LONGEST = 8;
    /** How far below the lip water that comes from it may first show. */
    private static final int BELOW_LIP = 3;
    /** How far around a chunk with a frozen course and how far above it springs are closed. */
    private static final int SPRINGS = 14;
    private static final int SPRINGS_OVER = 16;
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private FrozenRivers() {}

    // --- which ones

    /** Whether a course froze. */
    static boolean froze(WatercoursePlanner planner, WatercourseShape shape) {
        Boolean known = shape.frozen;
        if (known != null) return known;
        boolean frozen = drawn(planner, shape) && refusal(planner, shape) == null;
        shape.frozen = frozen;
        return frozen;
    }

    private static boolean drawn(WatercoursePlanner planner, WatercourseShape shape) {
        double most = CHANCE * planner.settings().common(Setting.FROZEN, Setting.FROZEN_COMMON);
        long key = shape.course.cell().key();
        return FrozenIce.roll(planner.terrain().seed() ^ SALT, (int) (key >> 32), 0, (int) key) < most;
    }

    /** Why a course can't freeze, or null if it can. */
    static String refusal(WatercoursePlanner planner, WatercourseShape shape) {
        if (shape.alone || shape.reworked() || shape.count == 0) return "not a planned course";
        if (shape.sink != null || shape.circle != null || shape.spiral != null || shape.swallow != null
                || shape.course.outlet().type() == Watercourse.OutletType.UNDERGROUND) {
            return "runs into the ground";
        }
        if (shape.course.outlet().type() == Watercourse.OutletType.TRIBUTARY || shape.twin != null) return "joins another";
        int highest = 0;
        for (var step : shape.steps) highest = Math.max(highest, step.above() - step.below());
        if (highest < LEAST_FALL) return "no fall";
        WatercourseTerrain terrain = planner.terrain();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < shape.count; i = i == shape.count - 1 ? shape.count : Math.min(shape.count - 1, i + LOOK)) {
            pos.set((int) Math.floor(shape.xs[i]), shape.level[i] + 1, (int) Math.floor(shape.zs[i]));
            if (!terrain.biome(pos.getX(), pos.getY(), pos.getZ()).value().coldEnoughToSnow(pos, terrain.seaLevel())) return "leaves the snow";
        }
        if (HotSprings.of(shape, terrain) != null) return "hot spring";
        for (WatercourseShape other : planner.shapesTouching(shape.minX, shape.minZ, shape.maxX, shape.maxZ)) {
            if (!same(shape, other) && meets(shape, other)) return "meets another";
        }
        return null;
    }

    private static boolean same(WatercourseShape a, WatercourseShape b) {
        return a == b || a.count == b.count && a.course.cell().equals(b.course.cell()) && a.xs[0] == b.xs[0] && a.zs[0] == b.zs[0]
                && a.xs[a.count - 1] == b.xs[b.count - 1] && a.zs[a.count - 1] == b.zs[b.count - 1];
    }

    private static boolean meets(WatercourseShape a, WatercourseShape b) {
        // A great lake is all there is to its course.
        if (b.count == 0 || b.sea != null) return true;
        for (int i = 0; i < a.count; i++) {
            for (int j = 0; j < b.count; j++) {
                double reach = a.half[i] + b.half[j] + APART;
                double dx = a.xs[i] - b.xs[j];
                double dz = a.zs[i] - b.zs[j];
                if (dx * dx + dz * dz < reach * reach) return true;
            }
        }
        return false;
    }

    /** Those of some courses that froze, by their keys. */
    static Long2ObjectMap<WatercourseShape> among(WatercoursePlanner planner, List<WatercourseShape> shapes) {
        Long2ObjectMap<WatercourseShape> frozen = Long2ObjectMaps.emptyMap();
        for (WatercourseShape shape : shapes) {
            if (!froze(planner, shape)) continue;
            if (frozen.isEmpty()) frozen = new Long2ObjectOpenHashMap<>();
            frozen.put(shape.course.cell().key(), shape);
        }
        return frozen;
    }

    // --- their ice

    /**
     * What the frost makes of the water of one column.
     *
     * @param spill the highest water that comes down here, or the column's own
     * @param roof  the lowest ice left of what came down, or above {@code spill} where there is none
     */
    record Frost(Column column, int spill, int roof) {
        /** Whether water at a height is ice now. What came down lower is gone. */
        boolean ice(int y) {
            return y <= column.level() && (!column.recessed() || y > column.bed() || y <= column.under()) || y >= roof;
        }
    }

    /** Null for a column without frozen water. {@code field} reaches one column further than the chunk. */
    static Frost frost(Long2ObjectMap<WatercourseShape> frozen, Column[][] field, int fx, int fz, int x, int z, long seed) {
        Column column = field[fx][fz];
        if (!column.wet()) return null;
        boolean own = frozen.containsKey(column.course()) && column.kind() == Kind.WATER;
        int spill = Integer.MIN_VALUE;
        boolean beside = own;
        WatercourseShape shape = frozen.get(column.course());
        for (int[] side : SIDES) {
            Column next = field[fx + side[0]][fz + side[1]];
            if (!next.wet()) continue;
            spill = Math.max(spill, next.level());
            if (!frozen.containsKey(next.course()) || next.kind() != Kind.WATER) continue;
            beside = true;
            if (shape == null) shape = frozen.get(next.course());
        }
        // Where the course runs out into other water, what comes down there is its own, and the surface it comes down on: the
        // game leaves water open that something juts out over.
        if (!own && (column.kind() != Kind.OUTLET || !beside && !frozen.containsKey(column.course()))) return null;
        spill = Math.max(column.level(), column.spill(spill));
        if (column.face() != null) {
            // The rock here decides where the water ran. What broke on a ledge further down left no ice.
            int run = column.face().top();
            while (run > column.level() && !column.face().flows(run)) run--;
            spill = Math.max(column.level(), run);
            if (spill < lip(shape, column.level()) - BELOW_LIP) return new Frost(column, spill, Integer.MAX_VALUE);
        }
        int high = spill - column.level();
        int thick = high <= 3 ? 1 : 1 + (int) (0.6 + (Math.min(THICKEST, high / 4.0) - 0.4) * (0.5 + 0.8 * FrozenIce.noise(seed ^ SALT, x / 3.4, spill, z / 3.4)));
        return new Frost(column, spill, Math.max(column.level() + 1, spill + 1 - Math.clamp(thick, 1, THICKEST)));
    }

    /** The height the fall into water at this height comes from, or that height itself. */
    private static int lip(WatercourseShape shape, int level) {
        int lip = Integer.MAX_VALUE;
        for (var step : shape.steps) if (step.below() <= level && step.above() > level) lip = Math.min(lip, step.above());
        return lip == Integer.MAX_VALUE ? level : lip;
    }

    private static BlockState ice(long seed, int x, int y, int z) {
        return FrozenIce.noise(seed ^ SALT + 1, x / 6.5, y / 5.0, z / 6.5) > 0.24 ? FrozenIce.BLUE : FrozenIce.PACKED;
    }

    /** Turns the water of a chunk's frozen courses to ice. */
    static void freeze(WorldGenLevel level, WatercoursePlanner planner, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        freeze(level, (pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS), among(planner, shapes), field, x0, z0, level.getSeed());
    }

    private static int freeze(BlockGetter level, BiConsumer<BlockPos, BlockState> writer, Long2ObjectMap<WatercourseShape> frozen, Column[][] field, int x0, int z0, long seed) {
        if (frozen.isEmpty()) return 0;
        int changed = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                int x = x0 + dx;
                int z = z0 + dz;
                Frost frost = frost(frozen, field, dx + 1, dz + 1, x, z, seed);
                if (frost == null) continue;
                boolean outlet = column.kind() == Kind.OUTLET;
                int lowest = outlet ? column.level() : column.lowestWater();
                int highest = Math.max(column.level() + 1, frost.spill());
                if (column.face() != null) highest = Math.max(highest, column.face().top());
                int thin = outlet ? Integer.MIN_VALUE : thin(field, dx + 1, dz + 1, x, z, seed);
                for (int y = lowest; y <= highest; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    BlockState next = state;
                    if (y == thin) next = FrozenIce.brittle();
                    else if (y == thin - 1) next = WATER;
                    else if (!state.getFluidState().isEmpty()) {
                        boolean ice = frost.ice(y);
                        // Slabs and wood that stood in the water stay.
                        boolean stays = state.hasProperty(BlockStateProperties.WATERLOGGED) && !state.is(Blocks.LIGHT) && !state.canBeReplaced();
                        next = stays ? state.setValue(BlockStateProperties.WATERLOGGED, false) : ice ? ice(seed, x, y, z) : AIR;
                    } else if (y == column.level() + 1 && state.is(Blocks.LILY_PAD)) next = AIR;
                    if (next == state) continue;
                    writer.accept(pos.immutable(), next);
                    changed++;
                }
            }
        }
        return changed;
    }

    /**
     * The surface of a pool where its ice is thin, with a little water under it, or {@link Integer#MIN_VALUE}. Only where the
     * pool goes on at the same height all around, so that whatever breaks, nothing runs.
     */
    private static int thin(Column[][] field, int fx, int fz, int x, int z, long seed) {
        Column column = field[fx][fz];
        if (!FrozenIce.breaks() || !pool(column) || column.level() - column.bed() < 3) return Integer.MIN_VALUE;
        for (int[] side : SIDES) {
            Column next = field[fx + side[0]][fz + side[1]];
            if (!pool(next) || next.level() != column.level() || next.level() - next.bed() < 3) return Integer.MIN_VALUE;
        }
        return FrozenIce.noise(seed ^ SALT + 2, x / 3.6, 0, z / 3.6) > 0.34 ? column.level() : Integer.MIN_VALUE;
    }

    private static boolean pool(Column column) {
        return column.kind() == Kind.WATER && column.wide() && !column.recessed() && !column.cove() && column.face() == null;
    }

    /** Sees to the ice of a chunk once the land around it is complete, hangs the icicles and sweeps some of the ice free of snow. */
    static int finish(ServerLevel level, LevelChunk chunk, WatercoursePlanner planner, List<WatercourseShape> shapes, Column[][] field) {
        Long2ObjectMap<WatercourseShape> frozen = among(planner, shapes);
        if (frozen.isEmpty()) return 0;
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        long seed = level.getSeed();
        BiConsumer<BlockPos, BlockState> writer = (pos, state) -> chunk.setBlockState(pos, state, Block.UPDATE_SKIP_ON_PLACE);
        int changed = freeze(chunk, writer, frozen, field, x0, z0, seed);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                int x = x0 + dx;
                int z = z0 + dz;
                Frost frost = frost(frozen, field, dx + 1, dz + 1, x, z, seed);
                if (frost == null) continue;
                Column column = frost.column();
                // The wind keeps the ice clear in broad patches; the rest is snowed over.
                int top = Math.max(column.level(), frost.spill());
                if (FrozenIce.noise(seed ^ SALT + 3, x / 7.0, 0, z / 7.0) < 0.2) {
                    for (int y = column.level() + 1; y <= top + 1; y++) if (chunk.getBlockState(pos.set(x, y, z)).is(Blocks.SNOW)) writer.accept(pos.immutable(), AIR);
                }
                if (frost.roof() <= frost.spill() && frost.spill() - column.level() >= 2) hang(level, chunk, writer, frost, x, z, seed);
            }
        }
        return changed + stop(level, chunk, writer, frozen, field, x0, z0);
    }

    /**
     * Closes the springs the game opened in the rock around a course: they would run down over the ice. The chunks around are
     * complete too, and what already ran out of a spring there dries up by itself.
     */
    private static int stop(ServerLevel level, LevelChunk chunk, BiConsumer<BlockPos, BlockState> writer, Long2ObjectMap<WatercourseShape> frozen, Column[][] field, int x0, int z0) {
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (Column[] row : field) {
            for (Column column : row) {
                if (!column.wet() || !frozen.containsKey(column.course())) continue;
                low = Math.min(low, column.level());
                high = Math.max(high, column.level() + SPRINGS_OVER);
            }
        }
        int stopped = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int cx = -1; cx <= 1 && low <= high; cx++) {
            for (int cz = -1; cz <= 1; cz++) {
                boolean own = cx == 0 && cz == 0;
                LevelChunk near = own ? chunk : level.getChunkSource().getChunkNow(chunk.getPos().x() + cx, chunk.getPos().z() + cz);
                if (near == null) continue;
                for (int x = Math.max(x0 + 16 * cx, x0 - SPRINGS); x <= Math.min(x0 + 16 * cx + 15, x0 + 15 + SPRINGS); x++) {
                    for (int z = Math.max(z0 + 16 * cz, z0 - SPRINGS); z <= Math.min(z0 + 16 * cz + 15, z0 + 15 + SPRINGS); z++) {
                        for (int y = low; y <= high; y++) {
                            BlockState state = near.getBlockState(pos.set(x, y, z));
                            if (!state.is(Blocks.WATER) || !state.getFluidState().isSource() || !WeepingWallCarver.spring(level, pos.immutable())) continue;
                            BlockState rock = WatercourseFeature.fill(near, pos);
                            if (own) writer.accept(pos.immutable(), rock);
                            else level.setBlock(pos.immutable(), rock, Block.UPDATE_ALL);
                            stopped++;
                        }
                    }
                }
            }
        }
        return stopped;
    }

    private static void hang(ServerLevel level, LevelChunk chunk, BiConsumer<BlockPos, BlockState> writer, Frost frost, int x, int z, long seed) {
        int high = frost.roof() - 1 - frost.column().level();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, frost.roof(), z);
        if (high < 1 || !ice(chunk.getBlockState(pos)) || !chunk.getBlockState(pos.setY(frost.roof() - 1)).isAir()) return;
        double group = FrozenIce.noise(seed ^ SALT + 4, x / 2.9, frost.spill(), z / 2.9);
        double roll = FrozenIce.roll(seed ^ SALT + 5, x, frost.spill(), z);
        int most = (int) Math.min(LONGEST, 1 + high * 0.55);
        int length = Math.clamp((int) Math.round(most * (0.3 + 0.45 * group + 0.5 * roll)), 1, Math.max(1, most));
        if (FrozenIce.icicles()) {
            if (roll > 0.12) FrozenIce.hang(level, writer, x, frost.roof() - 1, z, length);
            return;
        }
        // Without icicles the ice itself hangs down here and there.
        if (roll < 0.5) return;
        for (int k = 1; k <= Math.min(length, high - 1) && chunk.getBlockState(pos.setY(frost.roof() - k)).isAir(); k++) writer.accept(pos.immutable(), ice(seed, x, frost.roof() - k, z));
    }

    static boolean ice(BlockState state) {
        return state.is(Blocks.PACKED_ICE) || state.is(Blocks.BLUE_ICE) || FrozenIce.isBrittle(state);
    }
}
