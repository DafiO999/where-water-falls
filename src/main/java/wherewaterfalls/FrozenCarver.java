package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.ticks.ScheduledTick;
import wherewaterfalls.FrozenFalls.Fall;

import java.util.Arrays;
import java.util.List;
import java.util.function.BiConsumer;

/** Puts {@link FrozenFalls} into the land, each chunk its own share, and sees to them once the land around is complete. */
final class FrozenCarver {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    /** How much of the far side of a neighbouring chunk is left to it. */
    private static final int FAR_SIDE = 2;
    /** How far around and over a fall springs of the game are looked for, which would run down over its ice. */
    private static final int SPRINGS = 14;
    private static final int SPRINGS_OVER = 24;

    /** Which columns of a chunk waiting for its features were made ahead of time, one bit for each. */
    private static final WaterfallPlatform.Attachment<List<Long>> AHEAD =
            WaterfallPlatform.attachment("frozen_ahead", Codec.LONG.listOf());
    /** Marks a chunk to be looked at once it and those around it are complete. */
    private static final WaterfallPlatform.Attachment<Boolean> REPAIR =
            WaterfallPlatform.attachment("frozen_repair", Codec.BOOL);

    private FrozenCarver() {}

    static void register() {
        LoadedChunks.whenSurrounded(REPAIR, FrozenCarver::restore);
    }

    /** Whether any part of a fall was made in a chunk. */
    static boolean begun(ChunkAccess chunk) {
        return AHEAD.get(chunk) != null || REPAIR.get(chunk) != null;
    }

    private static List<Fall> near(ServerLevel level, ChunkPos chunk) {
        int x0 = chunk.getMinBlockX();
        int z0 = chunk.getMinBlockZ();
        return FrozenFalls.of(level).touching(x0 - SPRINGS, z0 - SPRINGS, x0 + 15 + SPRINGS, z0 + 15 + SPRINGS);
    }

    /** Works out what the repair of a chunk will ask for. */
    static void plan(ServerLevel level, ChunkPos chunk) {
        near(level, chunk);
    }

    /**
     * Makes a chunk's share of the falls that reach into it, and before it what lies within reach of its trees in the
     * chunks around it, so that everything grows on finished land.
     */
    static boolean place(WorldGenLevel level, ChunkPos chunk) {
        int x = chunk.getMinBlockX();
        int z = chunk.getMinBlockZ();
        List<Fall> found = FrozenFalls.of(level.getLevel()).touching(x - 16, z - 16, x + 31, z + 31);
        if (found.isEmpty()) return false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0) make(level, found, chunk.x() + dx, chunk.z() + dz, dx, dz);
        }
        REPAIR.set(level.getChunk(chunk.x(), chunk.z()), true);
        return make(level, found, chunk.x(), chunk.z(), 0, 0);
    }

    private static boolean make(WorldGenLevel level, List<Fall> falls, int cx, int cz, int dx, int dz) {
        ChunkAccess access = level.getChunk(cx, cz);
        boolean own = dx == 0 && dz == 0;
        Era era = Era.of(level.getLevel());
        if (!own && (access.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES) || era.strange(access))) return false;
        long[] done = AHEAD.getOrElse(access, List.of(0L, 0L, 0L, 0L)).stream().mapToLong(Long::longValue).toArray();
        boolean made = false;
        for (Fall fall : falls) {
            for (int x = dx < 0 ? FAR_SIDE : 0; x < (dx > 0 ? 16 - FAR_SIDE : 16); x++) {
                for (int z = dz < 0 ? FAR_SIDE : 0; z < (dz > 0 ? 16 - FAR_SIDE : 16); z++) {
                    int c = fall.index((cx << 4) + x, (cz << 4) + z);
                    if (c < 0 || !fall.changed(c)) continue;
                    made = true;
                    int column = x << 4 | z;
                    long bit = 1L << (column & 63);
                    if ((done[column >> 6] & bit) != 0) continue;
                    done[column >> 6] |= bit;
                    column(level, fall, c, (cx << 4) + x, (cz << 4) + z);
                }
            }
        }
        if (own) AHEAD.remove(access);
        else if (made) {
            era.claim(access);
            AHEAD.set(access, Arrays.stream(done).boxed().toList());
        }
        return made;
    }

    /** Makes one column from the top down, so that nothing loose is left hanging over it. */
    private static void column(WorldGenLevel level, Fall fall, int c, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        // The plan knows the land from every fourth block only, and not the snow on it.
        int top = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
        BlockState surface = level.getBlockState(pos.setY(top));
        BlockState cover = Waterscape.isSoil(surface) || Waterscape.isTerrain(surface) ? surface : FrozenIce.SNOW;
        byte upmost = fall.blocks.get(Fall.key(c, fall.high[c]));
        if (upmost != FrozenFalls.SOIL && upmost != FrozenFalls.HOLD) {
            for (int y = top; y > fall.high[c] && y <= fall.high[c] + 6; y--) clear(level, pos.setY(y));
        }
        for (int y = fall.high[c]; y >= fall.low[c]; y--) {
            byte kind = fall.blocks.get(Fall.key(c, y));
            if (kind == 0) continue;
            BlockState now = level.getBlockState(pos.setY(y));
            if (kind == FrozenCurtain.OPEN) clear(level, pos);
            else if (kind == FrozenFalls.HOLD) {
                if (!WatercourseFeature.holds(now) || now.getBlock() instanceof FallingBlock) set(level, pos, FrozenIce.PACKED);
            } else if (kind == FrozenFalls.SOIL) {
                boolean open = fall.blocks.get(Fall.key(c, y + 1)) == 0;
                if (!WatercourseFeature.holds(now)) set(level, pos, open ? cover : under(cover));
            } else if (FrozenIce.replaceable(now) || !now.getFluidState().isEmpty()) {
                set(level, pos, state(kind));
            }
        }
        // Ground that was cut keeps what lay on it.
        int y = fall.low[c] - 1;
        if (fall.blocks.get(Fall.key(c, y + 1)) == FrozenCurtain.OPEN) {
            BlockState bare = level.getBlockState(pos.setY(y));
            if (WatercourseFeature.holds(bare) && UndergroundTheme.replaceable(bare) && !(cover.getBlock() instanceof FallingBlock)) set(level, pos, cover);
        }
    }

    private static BlockState under(BlockState cover) {
        return Waterscape.isSoil(cover) ? Blocks.DIRT.defaultBlockState() : cover;
    }

    static BlockState state(byte kind) {
        return switch (kind) {
            case FrozenCurtain.PACKED -> FrozenIce.PACKED;
            case FrozenCurtain.BLUE -> FrozenIce.BLUE;
            case FrozenCurtain.SNOW -> FrozenIce.SNOW;
            case FrozenFalls.WATER -> WATER;
            case FrozenFalls.BRITTLE -> FrozenIce.brittle();
            default -> AIR;
        };
    }

    /** Opens a block, unless water of the land lies beside it and would run in. */
    private static void clear(WorldGenLevel level, BlockPos.MutableBlockPos pos) {
        BlockState now = level.getBlockState(pos);
        if (now.isAir()) return;
        boolean wet = !now.getFluidState().isEmpty() && now.getFluidState().isSource();
        for (Direction side : Direction.Plane.HORIZONTAL) wet |= level.getFluidState(pos.relative(side)).isSource();
        wet |= level.getFluidState(pos.above()).isSource();
        if (wet) set(level, pos, FrozenIce.PACKED);
        else if (FrozenIce.replaceable(now) || !Waterscape.isTerrain(now) && now.getFluidState().isEmpty()) set(level, pos, AIR);
    }

    private static void set(WorldGenLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, Block.UPDATE_CLIENTS);
    }

    // --- once the land is complete

    /** Puts back what features cut into, hangs the icicles, sweeps some of the ice free of snow and stops springs over it. */
    private static void restore(ServerLevel level, LevelChunk chunk) {
        mend(level, chunk);
    }

    static int mend(ServerLevel level, LevelChunk chunk) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        BiConsumer<BlockPos, BlockState> writer = (at, state) -> chunk.setBlockState(at, state, Block.UPDATE_SKIP_ON_PLACE);
        int mended = 0;
        for (Fall fall : near(level, chunk.getPos())) {
            for (int i = 0; i < 256; i++) {
                int x = x0 + (i >> 4);
                int z = z0 + (i & 15);
                int c = fall.index(x, z);
                mended += stop(level, chunk, fall, c, x, z);
                if (c < 0 || !fall.changed(c)) continue;
                pos.set(x, 0, z);
                for (int y = fall.low[c]; y <= fall.high[c]; y++) {
                    byte kind = fall.blocks.get(Fall.key(c, y));
                    BlockState now = chunk.getBlockState(pos.setY(y));
                    if (kind == FrozenFalls.WATER) {
                        if (now.is(Blocks.WATER) && now.getFluidState().isSource()) continue;
                        writer.accept(pos, WATER);
                    } else if (kind == FrozenFalls.HOLD) {
                        if (WatercourseFeature.holds(now)) continue;
                        writer.accept(pos, FrozenIce.PACKED);
                    } else if (kind > FrozenCurtain.OPEN && kind != FrozenFalls.SOIL) {
                        // Ore and whatever was built there stay.
                        if (now == state(kind) || !FrozenIce.replaceable(now) && now.getFluidState().isEmpty()) continue;
                        writer.accept(pos, state(kind));
                    } else continue;
                    mended++;
                }
                sweep(chunk, writer, fall, c, pos);
            }
            for (FrozenFalls.Icicle icicle : fall.icicles) {
                int x = fall.x0 + icicle.c() / fall.deep;
                int z = fall.z0 + icicle.c() % fall.deep;
                if (x >> 4 != chunk.getPos().x() || z >> 4 != chunk.getPos().z()) continue;
                hang(level, writer, x, icicle.y(), z, icicle.length());
            }
        }
        return mended;
    }

    /** The wind keeps the ice of pools and ledges clear in broad patches; the rest is snowed over. */
    private static void sweep(LevelChunk chunk, BiConsumer<BlockPos, BlockState> writer, Fall fall, int c, BlockPos.MutableBlockPos pos) {
        if (fall.drifted[c]) return;
        for (int y = fall.high[c]; y >= fall.low[c]; y--) {
            byte kind = fall.blocks.get(Fall.key(c, y));
            if (!Fall.ice(kind) && kind != FrozenFalls.BRITTLE) continue;
            if (chunk.getBlockState(pos.setY(y + 1)).is(Blocks.SNOW)) writer.accept(pos, AIR);
        }
    }

    /**
     * Hangs an icicle from a block over a place, as long as there is room and no light that would melt it.
     *
     * @return how long it became
     */
    static int hang(BlockGetter level, BiConsumer<BlockPos, BlockState> writer, int x, int y, int z, int length) {
        if (!FrozenIce.icicles()) return 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, y + 1, z);
        BlockState over = level.getBlockState(pos);
        if (!WatercourseFeature.holds(over) || over.getBlock() instanceof FallingBlock) return 0;
        int room = 0;
        while (room < length + 1 && level.getBlockState(pos.setY(y - room)).isAir()) room++;
        // It never touches what lies under it.
        length = Math.min(length, room - 1);
        for (int k = 1; k < length; k++) if (lit(level, x, y - k, z)) length = k;
        for (int k = 0; k < length; k++) writer.accept(new BlockPos(x, y - k, z), FrozenIce.icicle(k, length));
        return Math.max(0, length);
    }

    /** Whether lichen or anything else that glows is close enough to melt an icicle. */
    private static boolean lit(BlockGetter level, int x, int y, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    int away = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
                    if (away <= 2 && level.getBlockState(pos.set(x + dx, y + dy, z + dz)).getLightEmission() - away > FrozenIce.DIM) return true;
                }
            }
        }
        return false;
    }

    /** Closes springs the game opened over and beside a fall, and takes away what already ran out of them. */
    private static int stop(ServerLevel level, LevelChunk chunk, Fall fall, int c, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int stopped = 0;
        for (int y = fall.base; y <= fall.top + SPRINGS_OVER; y++) {
            var fluid = chunk.getBlockState(pos.setY(y)).getFluidState();
            if (fluid.isEmpty() || c >= 0 && fall.blocks.get(Fall.key(c, y)) == FrozenFalls.WATER) continue;
            if (fluid.isSource()) {
                if (!WeepingWallCarver.spring(level, pos.immutable())) continue;
                chunk.setBlockState(pos, WatercourseFeature.fill(chunk, pos), Block.UPDATE_SKIP_ON_PLACE);
                pos.setY(y);
            } else if (c >= 0) {
                chunk.setBlockState(pos, AIR, Block.UPDATE_SKIP_ON_PLACE);
            } else {
                // What ran on past the fall dries up by itself once the game looks at it.
                chunk.getFluidTicks().schedule(new ScheduledTick<>(fluid.getType(), pos.immutable(), level.getGameTime() + 1, level.nextSubTickCount()));
                continue;
            }
            stopped++;
        }
        return stopped;
    }
}
