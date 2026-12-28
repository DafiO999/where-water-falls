package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps the trees and plants beside watercourses whole once their land is complete. A tree is never cut: its crown
 * hangs over the water as it grew, and a tree that took root in the water or in the path of a fall is taken out
 * altogether, as if it had never started there. Plants whose ground is gone go with it.
 */
final class WatercourseTrees {
    /** Marks a column {@link #tidy} leaves alone. */
    static final int SKIP = Integer.MAX_VALUE;
    /** The most trunk blocks looked at for one tree; trees grown into each other are told apart by their roots. */
    private static final int TRUNKS = 1500;
    /** How far a leaf can be from the trunk it grows on. */
    private static final int LEAF_REACH = 7;
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");

    private WatercourseTrees() {}

    /** A block that belongs to the trunk, the branches or the roots of a tree. */
    private static boolean trunk(BlockState state) {
        return state.is(BlockTags.LOGS) || state.getBlock() instanceof HugeMushroomBlock
                || stilts(state);
    }

    /** Roots a tree stands on in open water, which flows through them. */
    private static boolean stilts(BlockState state) {
        return state.is(Blocks.MANGROVE_ROOTS);
    }

    private static boolean upright(BlockState state) {
        return !state.hasProperty(RotatedPillarBlock.AXIS) || state.getValue(RotatedPillarBlock.AXIS) == Direction.Axis.Y;
    }

    /** The block that is left where a tree's or a plant's block goes: the water it stood in, or air. */
    private static BlockState without(BlockState state) {
        return state.getFluidState().createLegacyBlock();
    }

    /**
     * Takes out the trees of a complete chunk that stand in a course's water or over it, or grew into one of its
     * falls. The chunks around it have to be complete too.
     */
    static int uproot(ServerLevel level, LevelChunk chunk, Column[][] field, FallenTrees.Share wood) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int gone = 0;
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                if (column.kind() != Kind.WATER) continue;
                int water = column.level();
                int top = Math.max(water, spill(field, dx + 1, dz + 1));
                int surface = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, dx, dz);
                pos.set(x0 + dx, 0, z0 + dz);
                BlockState below = chunk.getBlockState(pos.setY(column.bed()));
                for (int y = column.bed() + 1; y <= surface; y++) {
                    BlockState state = chunk.getBlockState(pos.setY(y));
                    // Above the water only a trunk that stands there counts, on the earth trees put under
                    // themselves; branches may reach out over it.
                    boolean standing = trunk(state) && !stilts(state) && (y <= water || y > top && upright(state)
                            && !trunk(below) && (y == top + 1 || Waterscape.isSoil(below)));
                    boolean falling = y > water && y <= top && (trunk(state) || state.is(BlockTags.LEAVES));
                    // What fell long ago and lies here on purpose is no tree.
                    if ((standing || falling) && !wood.laid(pos)) {
                        int blocks;
                        // Leaves can belong to several trees at once.
                        do {
                            blocks = uproot(level, chunk, pos.immutable(), wood);
                            gone += blocks;
                            state = chunk.getBlockState(pos);
                        } while (blocks > 0 && state.is(BlockTags.LEAVES));
                    }
                    below = state;
                }
            }
        }
        return gone;
    }

    /** Fells the trees of a complete chunk that stand where a course is about to change the ground. */
    static void makeWay(ServerLevel level, ChunkPos chunk, Column[][] field) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                if (column.kind() != Kind.WATER && column.kind() != Kind.BANK) continue;
                int x = chunk.getMinBlockX() + dx;
                int z = chunk.getMinBlockZ() + dz;
                int ground = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                BlockState state = level.getBlockState(pos.set(x, ground, z));
                while (ground > level.getMinY() && state.getFluidState().isEmpty()
                        && (!WatercourseFeature.holds(state) || WaterfallCanopy.foliage(state))) {
                    state = level.getBlockState(pos.setY(--ground));
                }
                if (column.kind() == Kind.BANK
                        && WatercourseBanks.raise(column, ground) == ground
                        && WatercourseBanks.cut(column, ground) >= ground) {
                    continue;
                }
                WaterfallCanopy.fell(level, new BlockPos(x, ground + 1, z));
            }
        }
    }

    /** The highest water beside a column. */
    private static int spill(Column[][] field, int fx, int fz) {
        int spill = Integer.MIN_VALUE;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            Column neighbour = field[fx + side.getStepX()][fz + side.getStepZ()];
            if (neighbour.wet()) spill = Math.max(spill, neighbour.level());
        }
        return spill;
    }

    /** Takes out the whole tree a trunk block or a leaf belongs to, and returns how many trunk blocks it had. */
    private static int uproot(ServerLevel level, LevelChunk chunk, BlockPos part, FallenTrees.Share wood) {
        BlockPos start = trunk(level.getBlockState(part)) ? part : holder(level, chunk, part);
        if (start != null && wood.laid(start)) return 0;
        if (start == null) return 0;
        Set<BlockPos> trunks = trunks(level, chunk, start, wood);
        Set<BlockPos> tree = tree(level, trunks, start);
        if (LOG_PLACEMENTS) {
            LOGGER.info("Took out a tree of {} blocks for its {} at {}", tree.size(), level.getBlockState(part), part);
        }
        List<BlockPos> gone = WaterfallCanopy.remove(level, tree);
        for (BlockPos log : tree) {
            // Trees put earth under each corner of their trunk, even where it stands over a drop.
            BlockPos under = log.below();
            if (tree.contains(under) || !Waterscape.isSoil(level.getBlockState(under))) continue;
            BlockState deeper = level.getBlockState(under.below());
            if (deeper.isAir() || !deeper.getFluidState().isEmpty()) {
                level.setBlock(under, Blocks.AIR.defaultBlockState(), FLAGS);
            }
        }
        // What grew on the tree goes with it, and whatever hung from that in turn.
        ArrayDeque<BlockPos> open = new ArrayDeque<>(gone);
        while (!open.isEmpty()) {
            BlockPos at = open.poll();
            for (Direction side : Direction.values()) {
                BlockPos near = at.relative(side);
                if (level.getChunkSource().getChunkNow(near.getX() >> 4, near.getZ() >> 4) == null) continue;
                BlockState state = level.getBlockState(near);
                if (!loose(level, state, near)) continue;
                level.setBlock(near, without(state), FLAGS);
                open.add(near);
            }
        }
        return tree.size();
    }

    /** The trunk block that holds a leaf, or null when none does. */
    private static BlockPos holder(ServerLevel level, LevelChunk chunk, BlockPos leaf) {
        Set<BlockPos> seen = new HashSet<>(Set.of(leaf));
        List<BlockPos> edge = List.of(leaf);
        for (int distance = 0; distance < LEAF_REACH && !edge.isEmpty(); distance++) {
            List<BlockPos> next = new ArrayList<>();
            for (BlockPos at : edge) {
                for (Direction side : Direction.values()) {
                    BlockPos near = at.relative(side);
                    if (!within(chunk, near) || !seen.add(near)) continue;
                    BlockState state = level.getBlockState(near);
                    if (trunk(state)) return near;
                    if (state.is(BlockTags.LEAVES)) next.add(near);
                }
            }
            edge = next;
        }
        return null;
    }

    /** Every trunk block grown together with one, as far as the chunks around are known to be complete. */
    private static Set<BlockPos> trunks(ServerLevel level, LevelChunk chunk, BlockPos start, FallenTrees.Share wood) {
        Set<BlockPos> found = new HashSet<>(Set.of(start));
        ArrayDeque<BlockPos> open = new ArrayDeque<>(found);
        while (!open.isEmpty() && found.size() < TRUNKS) {
            BlockPos at = open.poll();
            for (BlockPos near : BlockPos.betweenClosed(at.offset(-1, -1, -1), at.offset(1, 1, 1))) {
                if (found.contains(near) || !within(chunk, near) || !trunk(level.getBlockState(near)) || wood.laid(near)) continue;
                BlockPos log = near.immutable();
                found.add(log);
                open.add(log);
            }
        }
        return found;
    }

    /** The part of trunks grown together that belongs to the same tree as one of them: that nearest to its foot. */
    private static Set<BlockPos> tree(ServerLevel level, Set<BlockPos> trunks, BlockPos start) {
        Map<BlockPos, Integer> owner = new HashMap<>();
        ArrayDeque<BlockPos> open = new ArrayDeque<>();
        int trees = 0;
        for (BlockPos log : trunks) {
            if (owner.containsKey(log) || !foot(level, log)) continue;
            // The four corners of a thick trunk are one foot.
            ArrayDeque<BlockPos> corners = new ArrayDeque<>(List.of(log));
            owner.put(log, trees);
            while (!corners.isEmpty()) {
                BlockPos at = corners.poll();
                open.add(at);
                for (BlockPos near : BlockPos.betweenClosed(at.offset(-1, -1, -1), at.offset(1, 1, 1))) {
                    if (owner.containsKey(near) || !trunks.contains(near) || !foot(level, near)) continue;
                    BlockPos corner = near.immutable();
                    owner.put(corner, trees);
                    corners.add(corner);
                }
            }
            trees++;
        }
        if (trees < 2) return trunks;
        while (!open.isEmpty()) {
            BlockPos at = open.poll();
            for (BlockPos near : BlockPos.betweenClosed(at.offset(-1, -1, -1), at.offset(1, 1, 1))) {
                if (!trunks.contains(near) || owner.containsKey(near)) continue;
                BlockPos log = near.immutable();
                owner.put(log, owner.get(at));
                open.add(log);
            }
        }
        Integer own = owner.get(start);
        Set<BlockPos> tree = new HashSet<>();
        for (BlockPos log : trunks) {
            if (java.util.Objects.equals(owner.get(log), own)) tree.add(log);
        }
        return tree;
    }

    /** Whether a trunk block is where a tree stands on its ground or on its stilts. */
    private static boolean foot(ServerLevel level, BlockPos log) {
        BlockState state = level.getBlockState(log);
        BlockState under = level.getBlockState(log.below());
        return upright(state) && !stilts(state) && (Waterscape.isSoil(under) || stilts(under));
    }

    /** Whether a position lies in a chunk or one of the eight around it. */
    private static boolean within(LevelChunk chunk, BlockPos pos) {
        return Math.abs(SectionPos.blockToSectionCoord(pos.getX()) - chunk.getPos().x()) <= 1
                && Math.abs(SectionPos.blockToSectionCoord(pos.getZ()) - chunk.getPos().z()) <= 1;
    }

    /** Takes away the plants beside a course that nothing holds up any more. */
    static int tidy(ServerLevel level, LevelChunk chunk, Column[][] field) {
        int[] from = new int[256];
        Arrays.fill(from, SKIP);
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                if (column.kind() == Kind.NONE) continue;
                from[dx << 4 | dz] = column.kind() == Kind.WATER ? column.lowestWater() : column.level() - 1;
            }
        }
        return tidy(level, chunk, from);
    }

    /**
     * Takes away what grows or lies in a chunk with nothing to hold it: plants over ground that was cut away or
     * turned into something they don't grow on, halves of tall plants, and vines let go by what they hung from.
     *
     * @param from the height to look from in each column, or {@link #SKIP}
     */
    static int tidy(ServerLevel level, LevelChunk chunk, int[] from) {
        int gone = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 256; i++) {
            if (from[i] == SKIP) continue;
            int dx = i >> 4;
            int dz = i & 15;
            pos.set(chunk.getPos().getMinBlockX() + dx, 0, chunk.getPos().getMinBlockZ() + dz);
            int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, dx, dz);
            // Upwards for what stands on the block below it, then downwards for what hangs from the one above.
            for (int y = from[i]; y <= top; y++) gone += drop(level, chunk, pos.setY(y));
            for (int y = top; y >= from[i]; y--) gone += drop(level, chunk, pos.setY(y));
        }
        return gone;
    }

    /** Takes a plant away that nothing holds. */
    static int drop(ServerLevel level, LevelChunk chunk, BlockPos pos) {
        BlockState state = chunk.getBlockState(pos);
        if (!loose(level, state, pos)) return 0;
        chunk.setBlockState(pos, without(state), Block.UPDATE_SKIP_ON_PLACE);
        return 1;
    }

    /** Whether nothing holds this block here, or it is the lower half of a plant that lost its upper one. */
    static boolean loose(ServerLevel level, BlockState state, BlockPos pos) {
        if (state.isAir() || state.isSolidRender()) return false;
        if (!state.canSurvive(level, pos)) return true;
        return state.getBlock() instanceof DoublePlantBlock
                && state.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER
                && !level.getBlockState(pos.above()).is(state.getBlock());
    }

    /**
     * Looks over the trees and plants of the courses around a place, for the debug command: plants nothing holds,
     * trees standing in water or over a drop, and leaves in the water or without a trunk near enough to live.
     */
    static List<String> audit(ServerLevel level, List<WatercourseShape> shapes, int x, int z, int radius) {
        var terrain = WatercoursePlanner.of(level).terrain();
        var wood = FallenTrees.Share.of(WatercoursePlanner.of(level), shapes, x - radius, z - radius, x + radius, z + radius);
        Map<String, List<String>> found = new java.util.TreeMap<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int columns = 0;
        int leaves = 0;
        for (int cx = x - radius; cx <= x + radius; cx++) {
            for (int cz = z - radius; cz <= z + radius; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx >> 4, cz >> 4);
                if (chunk == null) continue;
                Column column = WatercourseFeature.classify(shapes, terrain, cx, cz);
                if (column.kind() == Kind.NONE) continue;
                columns++;
                boolean water = column.kind() == Kind.WATER;
                int surface = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, cx & 15, cz & 15);
                for (int y = water ? column.lowestWater() : column.level() - 1; y <= surface; y++) {
                    BlockState state = chunk.getBlockState(pos.set(cx, y, cz));
                    if (state.isAir() || wood.laid(pos)) continue;
                    String fault = null;
                    if (loose(level, state, pos)) fault = "floating";
                    else if (trunk(state)) {
                        BlockState under = level.getBlockState(pos.below());
                        BlockState deeper = level.getBlockState(pos.below(2));
                        if (stilts(state)) continue;
                        if (water && y <= column.level()) fault = "trunk in water";
                        else if (water && y == column.level() + 1 && upright(state) && !stilts(under)) fault = "trunk on water";
                        else if (Waterscape.isSoil(under) && upright(state) && !under.is(Blocks.MOSS_BLOCK)
                                && (deeper.isAir() || !deeper.getFluidState().isEmpty())) {
                            fault = water ? "trunk over water" : "trunk corner over a drop";
                        }
                    } else if (state.is(BlockTags.LEAVES)) {
                        leaves++;
                        if (water && y <= column.level()) fault = "leaves in water";
                        else if (!state.getValueOrElse(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, false)
                                && holder(level, chunk, pos.immutable()) == null) {
                            fault = "leaves without a trunk";
                        }
                    }
                    if (fault == null) continue;
                    found.computeIfAbsent(fault, key -> new ArrayList<>()).add(state.getBlock().getDescriptionId()
                            .replace("block.minecraft.", "") + " " + cx + " " + y + " " + cz);
                }
            }
        }
        List<String> report = new ArrayList<>();
        report.add(shapes.size() + " courses, " + columns + " columns, " + leaves + " leaves over them; "
                + (found.isEmpty() ? "no faults" : found.entrySet().stream()
                .map(entry -> entry.getKey() + ": " + entry.getValue().size())
                .collect(java.util.stream.Collectors.joining(", "))));
        found.forEach((fault, places) -> places.stream().limit(6).forEach(place -> report.add(fault + ": " + place)));
        return report;
    }
}
