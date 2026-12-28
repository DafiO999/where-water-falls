package wherewaterfalls;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.ticks.ScheduledTick;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Clears the water columns of falls from before 1.0.0 once neighbouring worldgen decorations have landed: an old
 * world can hold chunks generated next to an old fall that have not loaded yet. Also says which blocks are trees
 * and hanging plants, for the watercourses.
 */
final class WaterfallCanopy {
    private static final int OPEN_SKYLIGHT = 16;
    private static final WaterfallPlatform.Attachment<List<Channel>> CHANNELS = WaterfallPlatform.attachment(
            "waterfall_canopy_cleanup", Channel.CODEC.listOf());

    private WaterfallCanopy() {}

    static void register() {
        WaterfallPlatform.onChunkLoad(WaterfallCanopy::clear, CHANNELS);
    }

    private static void clear(ServerLevel level, LevelChunk chunk) {
        List<Channel> channels = CHANNELS.get(chunk);
        if (channels == null) return;
        for (Channel channel : channels) {
            BlockPos.MutableBlockPos pos = channel.column().mutable();
            for (Span span : channel.runs()) {
                boolean dry = span.level() == OPEN_SKYLIGHT;
                BlockState expected = dry ? Blocks.AIR.defaultBlockState()
                        : Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, span.level());
                for (int y = span.bottom(); y <= span.top(); y++) {
                    pos.setY(y);
                    BlockState old = chunk.getBlockState(pos);
                    // Dry skylight shafts keep the growth the cavern framed them with.
                    if (!foliage(old) && (dry || !hanging(old))) continue;
                    // World callbacks can request adjacent full chunks while this chunk is loading.
                    chunk.setBlockState(pos, expected, Block.UPDATE_SKIP_ON_PLACE);
                    if (!dry) {
                        chunk.getFluidTicks().schedule(new ScheduledTick<>(expected.getFluidState().getType(), pos.immutable(),
                                level.getGameTime(), level.nextSubTickCount()));
                    }
                }
            }
            int top = channel.runs().getLast().top();
            int surface = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX() & 15, pos.getZ() & 15);
            // Under open sky nothing should hang into the fall; under a roof, hanging growth belongs to the cave.
            boolean open = true;
            for (int y = top + 1; y <= surface && y < level.getMaxY() && open; y++) {
                pos.setY(y);
                BlockState above = chunk.getBlockState(pos);
                open = !above.isSolidRender() || foliage(above);
            }
            for (int y = top + 1; y <= surface && y < level.getMaxY(); y++) {
                pos.setY(y);
                BlockState state = chunk.getBlockState(pos);
                if (foliage(state) || open && hanging(state)) {
                    chunk.setBlockState(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_SKIP_ON_PLACE);
                } else if (state.isSolidRender()) {
                    break; // Preserve the canopy above an intact cave roof or a rock overhang.
                }
            }
        }
        CHANNELS.remove(chunk);
    }

    /** The most blocks of trunk felled as one tree; more is a forest grown together, and only part of it goes. */
    private static final int TRUNK_BLOCKS = 400;
    /** How far leaves live from a log. */
    private static final int LEAF_REACH = 6;

    private static boolean trunk(BlockState state) {
        return state.is(BlockTags.LOGS) || state.getBlock() instanceof HugeMushroomBlock;
    }

    /**
     * Fells the tree standing on a column whose ground is about to be cut away: its trunk and branches, the leaves
     * no other tree holds, and what hangs from them. Trees that lean over from beside the cut stay whole.
     */
    static void fell(ServerLevel level, BlockPos foot) {
        BlockPos start = null;
        for (int up = 0; up < 3 && start == null; up++) {
            if (trunk(level.getBlockState(foot.above(up)))) start = foot.above(up).immutable();
        }
        if (start == null) return;
        Set<BlockPos> logs = new HashSet<>();
        ArrayDeque<BlockPos> open = new ArrayDeque<>();
        logs.add(start);
        open.add(start);
        while (!open.isEmpty() && logs.size() < TRUNK_BLOCKS) {
            BlockPos at = open.poll();
            for (BlockPos near : BlockPos.betweenClosed(at.offset(-1, -1, -1), at.offset(1, 1, 1))) {
                if (near.getY() < foot.getY() || logs.contains(near) || !trunk(level.getBlockState(near))) continue;
                BlockPos log = near.immutable();
                logs.add(log);
                open.add(log);
            }
        }
        remove(level, logs);
    }

    /** Takes out a tree, given every block of its trunk and branches, and returns every place it stood in. */
    static List<BlockPos> remove(ServerLevel level, Set<BlockPos> logs) {
        ArrayDeque<BlockPos> open = new ArrayDeque<>();
        // The crown is every leaf within reach of the trunk; those another trunk holds up as well stay.
        Map<BlockPos, Integer> crown = new HashMap<>();
        Set<BlockPos> others = new HashSet<>();
        for (BlockPos log : logs) {
            crown.put(log, 0);
            open.add(log);
        }
        spread(level, open, crown, logs, others);
        Map<BlockPos, Integer> held = new HashMap<>();
        open.clear();
        for (BlockPos log : others) {
            held.put(log, 0);
            open.add(log);
        }
        spread(level, open, held, logs, new HashSet<>());
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        BlockState air = Blocks.AIR.defaultBlockState();
        List<BlockPos> gone = new java.util.ArrayList<>();
        for (BlockPos pos : crown.keySet()) {
            if (logs.contains(pos) || !held.containsKey(pos)) gone.add(pos);
        }
        // Leaves that hung into still water leave it as it was.
        for (BlockPos pos : gone) {
            level.setBlock(pos, level.getBlockState(pos).getFluidState().createLegacyBlock(), flags);
        }
        for (BlockPos pos : gone) {
            // Snow on the crown, vines down its sides, and nests and pods on its trunk go with it.
            BlockPos above = pos.above();
            if (level.getBlockState(above).is(Blocks.SNOW)) level.setBlock(above, air, flags);
            for (Direction side : Direction.values()) {
                BlockPos.MutableBlockPos hung = pos.relative(side).mutable();
                BlockState state = level.getBlockState(hung);
                if (state.is(Blocks.BEE_NEST) || state.is(Blocks.COCOA)) level.setBlock(hung, air, flags);
                while (level.getBlockState(hung).is(Blocks.VINE)
                        && !level.getBlockState(hung).canSurvive(level, hung)) {
                    level.setBlock(hung, air, flags);
                    hung.move(Direction.DOWN);
                }
            }
        }
        return gone;
    }

    /** Walks out from trunks through leaves as far as leaves live from a log. */
    private static void spread(ServerLevel level, ArrayDeque<BlockPos> open, Map<BlockPos, Integer> reached,
                               Set<BlockPos> felled, Set<BlockPos> others) {
        while (!open.isEmpty()) {
            BlockPos at = open.poll();
            int distance = reached.get(at);
            if (distance == LEAF_REACH) continue;
            for (Direction side : Direction.values()) {
                BlockPos near = at.relative(side);
                // Nothing here may make a chunk load or generate.
                if (reached.containsKey(near) || level.getChunkSource().getChunkNow(near.getX() >> 4, near.getZ() >> 4) == null) {
                    continue;
                }
                BlockState state = level.getBlockState(near);
                if (trunk(state) && !felled.contains(near)) others.add(near);
                if (!state.is(BlockTags.LEAVES) || state.hasProperty(LeavesBlock.PERSISTENT)
                        && state.getValue(LeavesBlock.PERSISTENT)) {
                    continue;
                }
                reached.put(near, distance + 1);
                open.add(near);
            }
        }
    }

    static boolean foliage(BlockState state) {
        return state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS) || state.is(Blocks.VINE)
                || state.is(Blocks.BAMBOO) || state.is(Blocks.BAMBOO_SAPLING);
    }

    /** Hanging and trailing plants, including modded ones, recognised by the tags mods use for them. */
    static boolean hanging(BlockState state) {
        if (state.isAir() || !state.getFluidState().isEmpty() || state.isSolidRender()) return false;
        if (state.is(Blocks.LADDER) || state.is(Blocks.SCAFFOLDING)) return false;
        return state.is(BlockTags.CLIMBABLE) || state.is(BlockTags.CAVE_VINES) || state.is(Blocks.HANGING_ROOTS)
                || state.is(BlockTags.REPLACEABLE_BY_TREES) || state.canBeReplaced();
    }

    private record Span(int bottom, int top, int level) {
        private static final Codec<Span> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.INT.fieldOf("bottom").forGetter(Span::bottom), Codec.INT.fieldOf("top").forGetter(Span::top),
                Codec.intRange(0, OPEN_SKYLIGHT).fieldOf("level").forGetter(Span::level)).apply(instance, Span::new));
    }

    private record Channel(BlockPos column, List<Span> runs) {
        private static final Codec<Channel> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.fieldOf("column").forGetter(Channel::column),
                Span.CODEC.listOf(1, 384).fieldOf("runs").forGetter(Channel::runs)).apply(instance, Channel::new));
    }
}
