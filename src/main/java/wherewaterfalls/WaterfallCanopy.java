package wherewaterfalls;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.ticks.ScheduledTick;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Clears the water columns once neighbouring worldgen decorations have landed. */
final class WaterfallCanopy {
    private static final int OPEN_SKYLIGHT = 16;
    private static final WaterfallPlatform.Attachment<List<Channel>> CHANNELS = WaterfallPlatform.attachment(
            "waterfall_canopy_cleanup", Channel.CODEC.listOf());

    private WaterfallCanopy() {}

    static void register() {
        WaterfallPlatform.onChunkLoad(WaterfallCanopy::clear, CHANNELS);
    }

    static void record(WorldGenLevel level, Map<BlockPos, BlockState> edits) {
        Recorder recorder = new Recorder();
        edits.forEach(recorder::note);
        recorder.commit(level);
    }

    static final class Recorder {
        private final Map<BlockPos, Int2IntOpenHashMap> columns = new HashMap<>();

        void note(BlockPos pos, BlockState state) {
            if (state.is(Blocks.WATER)) {
                noteLevel(pos, state.getValue(LiquidBlock.LEVEL));
            }
        }

        void skylight(BlockPos pos) {
            noteLevel(pos, OPEN_SKYLIGHT);
        }

        private void noteLevel(BlockPos pos, int level) {
            columns.computeIfAbsent(pos.atY(0), key -> new Int2IntOpenHashMap()).put(pos.getY(), level);
        }

        void commit(WorldGenLevel level, ChunkAccess chunk) {
            if (columns.isEmpty()) return;
            List<Channel> channels = new ArrayList<>(CHANNELS.getOrElse(chunk, List.of()));
            columns.forEach((pos, states) -> channels.add(new Channel(pos, spans(states))));
            CHANNELS.set(chunk, List.copyOf(channels));
            if (level instanceof ServerLevel server && chunk instanceof LevelChunk loaded) clear(server, loaded);
        }

        private void commit(WorldGenLevel level) {
            Map<ChunkPos, Recorder> chunks = new HashMap<>();
            columns.forEach((pos, states) -> chunks.computeIfAbsent(ChunkPos.containing(pos), key -> new Recorder())
                    .columns.put(pos, states));
            chunks.forEach((pos, recorder) -> recorder.commit(level, level.getChunk(pos.x(), pos.z())));
        }

        private static List<Span> spans(Int2IntOpenHashMap water) {
            int[] heights = water.keySet().toIntArray();
            Arrays.sort(heights);
            List<Span> runs = new ArrayList<>();
            int bottom = heights[0];
            int top = bottom;
            int level = water.get(bottom);
            for (int i = 1; i < heights.length; i++) {
                int y = heights[i];
                if (y != top + 1 || water.get(y) != level) {
                    runs.add(new Span(bottom, top, level));
                    bottom = y;
                    level = water.get(y);
                }
                top = y;
            }
            runs.add(new Span(bottom, top, level));
            return List.copyOf(runs);
        }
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

    private static boolean foliage(BlockState state) {
        return state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS) || state.is(Blocks.VINE)
                || state.is(Blocks.BAMBOO) || state.is(Blocks.BAMBOO_SAPLING);
    }

    /** Hanging and trailing plants, including modded ones, recognised by the tags mods use for them. */
    private static boolean hanging(BlockState state) {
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
