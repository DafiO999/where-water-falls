package wherewaterfalls;

import com.mojang.serialization.Codec;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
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
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.ScheduledTick;

import java.util.Arrays;
import java.util.List;

/**
 * Puts {@link PaleFalls} into the land, each chunk its own share: the ground and the rock, the water, the trees and the moss that
 * hangs from them, and what grows on the ground.
 *
 * <p>Nothing here tells the mod where the water lands, as other falls do: it falls without the roar and the spray that come from that.
 */
final class PaleCarver {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final BlockState SPILL = Fluids.FLOWING_WATER.getFlowing(7, false).createLegacyBlock();
    private static final long FACE_SALT = 60;
    private static final long GROUND_SALT = 61;
    private static final long CARPET_SALT = 63;
    private static final long EYE_SALT = 65;
    /** How deep soil lies on ground that was cut or built up. */
    private static final int SOIL = 3;
    /** How much of the far side of a neighbouring chunk is left to it. */
    private static final int FAR_SIDE = 2;
    /** How far from the water moss covers the ground, and flowers stand. */
    private static final double DRESSED = 14;

    /** Which columns of a chunk waiting for its features were made ahead of time, one bit for each. */
    private static final WaterfallPlatform.Attachment<List<Long>> AHEAD =
            WaterfallPlatform.attachment("pale_ahead", Codec.LONG.listOf());
    /** Marks a chunk to be checked once it and those around it are complete. */
    private static final WaterfallPlatform.Attachment<Boolean> REPAIR =
            WaterfallPlatform.attachment("pale_repair", Codec.BOOL);

    private PaleCarver() {}

    /** Whether any part of such a place was made in a chunk. */
    static boolean begun(ChunkAccess chunk) {
        return AHEAD.get(chunk) != null || REPAIR.get(chunk) != null;
    }

    /** Works out what the repair of a chunk will ask for. */
    static void plan(ServerLevel level, ChunkPos chunk) {
        near(level, chunk).forEach(PaleHollow::grove);
    }

    private static List<PaleHollow> near(ServerLevel level, ChunkPos chunk) {
        int x = chunk.getMinBlockX();
        int z = chunk.getMinBlockZ();
        return PaleFalls.of(level).touching(x - 16, z - 16, x + 31, z + 31);
    }

    static void register() {
        LoadedChunks.whenSurrounded(REPAIR, PaleCarver::restore);
    }

    /**
     * Makes a chunk's share of the places that reach into it, and before it what lies within reach of its trees in the chunks around
     * it, so that everything grows on finished land.
     */
    static boolean place(WorldGenLevel level, ChunkPos chunk) {
        List<PaleHollow> found = near(level.getLevel(), chunk);
        if (found.isEmpty()) return false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0) make(level, found, chunk.x() + dx, chunk.z() + dz, dx, dz);
        }
        boolean made = make(level, found, chunk.x(), chunk.z(), 0, 0);
        int x0 = chunk.getMinBlockX();
        int z0 = chunk.getMinBlockZ();
        for (PaleHollow hollow : found) {
            made |= grow(level, hollow, x0, z0);
            dress(level, hollow, x0, z0);
        }
        if (made) REPAIR.set(level.getChunk(chunk.x(), chunk.z()), true);
        return made;
    }

    private static boolean make(WorldGenLevel level, List<PaleHollow> hollows, int cx, int cz, int dx, int dz) {
        ChunkAccess access = level.getChunk(cx, cz);
        boolean own = dx == 0 && dz == 0;
        Era era = Era.of(level.getLevel());
        if (!own && (access.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES) || era.strange(access))) return false;
        long[] done = AHEAD.getOrElse(access, List.of(0L, 0L, 0L, 0L)).stream().mapToLong(Long::longValue).toArray();
        boolean made = false;
        for (PaleHollow hollow : hollows) {
            for (int x = dx < 0 ? FAR_SIDE : 0; x < (dx > 0 ? 16 - FAR_SIDE : 16); x++) {
                for (int z = dz < 0 ? FAR_SIDE : 0; z < (dz > 0 ? 16 - FAR_SIDE : 16); z++) {
                    int c = hollow.index((cx << 4) + x, (cz << 4) + z);
                    if (c < 0 || !touched(hollow, c)) continue;
                    made = true;
                    int column = x << 4 | z;
                    long bit = 1L << (column & 63);
                    if ((done[column >> 6] & bit) != 0) continue;
                    done[column >> 6] |= bit;
                    column(level, hollow, c);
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

    /** Whether a column is changed, or has to hold water beside it. */
    static boolean touched(PaleHollow hollow, int c) {
        return hollow.changed(c) || hollow.off[c] < 1.5F;
    }

    /** The lowest ground beside a column, its own included. */
    private static int foot(PaleHollow hollow, int c, int own) {
        int foot = own;
        for (int[] side : PaleFalls.SIDES) {
            int n = hollow.beside(c, side);
            if (n >= 0) foot = Math.min(foot, hollow.under[n] == PaleHollow.NONE ? hollow.ground(n) : hollow.under[n] - 1);
        }
        return foot;
    }

    /** Whether the water of a place belongs somewhere. */
    static boolean planned(PaleHollow hollow, int c, int y) {
        return c >= 0 && hollow.wet(c) && y > hollow.bed[c] && y <= Math.max(hollow.level[c], hollow.spill[c]);
    }

    // --- one column ---

    private static void column(WorldGenLevel level, PaleHollow hollow, int c) {
        int x = hollow.x(c);
        int z = hollow.z(c);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
        BlockState surface = level.getBlockState(pos.setY(top));
        boolean wet = hollow.wet(c);
        int to = wet ? hollow.bed[c] : Math.max(hollow.low[c], Math.min(top, hollow.high[c]));
        int foot = foot(hollow, c, to);
        for (int y = Math.max(top, wet ? hollow.level[c] : 0); y > to; y--) {
            // What the plan doesn't know of may stand in the rock beside.
            for (int[] side : PaleFalls.SIDES) stop(level, hollow, x + side[0], y, z + side[1]);
            boolean under = wet && y <= hollow.level[c];
            BlockState now = level.getBlockState(pos.setY(y));
            if (under ? !now.is(Blocks.WATER) || !now.getFluidState().isSource() : !now.isAir()) level.setBlock(pos, under ? WATER : AIR, Block.UPDATE_CLIENTS);
        }
        if (wet) {
            for (int y = Math.min(top + 1, to - 3); y <= to; y++) level.setBlock(pos.setY(y), under(hollow, x, y, z, hollow.level[c] - y), Block.UPDATE_CLIENTS);
            // The rock behind a fall, all the way to what it lands on.
            for (int y = to - 4; y >= foot - 1; y--) if (plain(level.getBlockState(pos.setY(y)))) level.setBlock(pos, rock(hollow, c, y), Block.UPDATE_CLIENTS);
        } else dry(level, hollow, c, pos, top, to, foot, surface);
        if (hollow.under[c] != PaleHollow.NONE) open(level, hollow, c, pos);
        if (hollow.stone[c] != PaleHollow.NONE) stone(level, hollow, c, pos);
        if (hollow.spill[c] == PaleHollow.NONE) return;
        for (int y = hollow.level[c] + 1; y <= hollow.spill[c]; y++) {
            level.setBlock(pos.setY(y), y == hollow.spill[c] ? SPILL : FALLING, Block.UPDATE_CLIENTS);
            level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }
    }

    private static BlockState under(PaleHollow hollow, int x, int y, int z, int under) {
        return PaleRock.bed(hollow.seed, x, y, z, under);
    }

    /** The rock of a place: mossy where it is damp and near the top, bare lower down. */
    private static BlockState rock(PaleHollow hollow, int c, int y) {
        double near = Math.clamp(1.3 - hollow.fall[c] / 12, 0, 1);
        double high = Math.clamp((y - hollow.site.lip() + 3.5) / 5.0, 0, 1);
        return PaleRock.rock(hollow.seed, hollow.x(c), y, hollow.z(c), 0.12 + 0.2 * near + 0.42 * high);
    }

    /** Ground that stays dry: rock where its side shows, and else what lay there before. */
    private static void dry(WorldGenLevel level, PaleHollow hollow, int c, BlockPos.MutableBlockPos pos, int top, int to, int foot, BlockState surface) {
        boolean holding = hollow.off[c] < 1.5F;
        int x = pos.getX();
        int z = pos.getZ();
        // Bare rock right by the water, and in broad patches further out.
        boolean face = to - foot >= 2 && WatercourseBanks.noise(hollow.seed + FACE_SALT, x / 8.0, z / 8.0) > 1.7 * hollow.off[c] / PaleHollow.AROUND - 0.75;
        if (to == top && !holding && !face) return;
        int from = Math.min(Math.min(foot, to) - 2, to > top ? top + 1 : to);
        for (int y = Math.max(from, to - 32); y <= to; y++) {
            BlockState now = level.getBlockState(pos.setY(y));
            boolean gone = now.isAir() || !now.getFluidState().isEmpty() || now.canBeReplaced();
            if (!gone && !plain(now)) continue;
            if (gone && y <= top && !holding && !face && y < to - 1) continue;
            BlockState laid;
            if (y == to) laid = soft(surface) ? surface.is(Blocks.DIRT) ? Blocks.GRASS_BLOCK.defaultBlockState() : surface : rock(hollow, c, y);
            else if (y > to - SOIL && soft(surface) && !face) laid = Blocks.DIRT.defaultBlockState();
            else if (face || holding || gone || y > top) laid = rock(hollow, c, y);
            else continue;
            level.setBlock(pos, laid, Block.UPDATE_CLIENTS);
        }
    }

    /** Opens the hollow below rock that hangs over. */
    private static void open(WorldGenLevel level, PaleHollow hollow, int c, BlockPos.MutableBlockPos pos) {
        for (int y = hollow.roof[c]; y >= hollow.under[c]; y--) {
            for (int[] side : PaleFalls.SIDES) stop(level, hollow, pos.getX() + side[0], y, pos.getZ() + side[1]);
            level.setBlock(pos.setY(y), AIR, Block.UPDATE_CLIENTS);
        }
        for (int y : new int[]{hollow.under[c] - 1, hollow.under[c] - 2, hollow.roof[c] + 1, hollow.roof[c] + 2}) {
            BlockState now = level.getBlockState(pos.setY(y));
            if (plain(now) || !WatercourseFeature.holds(now)) level.setBlock(pos, rock(hollow, c, y), Block.UPDATE_CLIENTS);
        }
    }

    /** A stone that reaches out from the lip, with moss on it. */
    private static void stone(WorldGenLevel level, PaleHollow hollow, int c, BlockPos.MutableBlockPos pos) {
        for (int y = hollow.stone[c]; y <= hollow.stoneTop[c]; y++) level.setBlock(pos.setY(y), stone(hollow, c, y), Block.UPDATE_CLIENTS);
    }

    private static BlockState stone(PaleHollow hollow, int c, int y) {
        return y == hollow.stoneTop[c] ? PaleRock.moss() : PaleRock.rock(hollow.seed, hollow.x(c), y, hollow.z(c), 0.5);
    }

    /** Closes water or lava off that stands beside a place that is being opened and is none of the plan's. */
    private static void stop(WorldGenLevel level, PaleHollow hollow, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        int c = hollow.index(x, z);
        if (planned(hollow, c, y) || level.getFluidState(pos).isEmpty()) return;
        level.setBlock(pos, PaleRock.bare(hollow.seed, x, y, z), Block.UPDATE_CLIENTS);
    }

    /** Ground that rock may take the place of: never ore, and nothing built. */
    private static boolean plain(BlockState state) {
        return Waterscape.isBandable(state) || soft(state) || state.is(BlockTags.SAND) || state.canBeReplaced();
    }

    /** Since 26.1 not all earth counts as such, see {@link Waterscape#isSoil}. */
    private static boolean soft(BlockState state) {
        return Waterscape.isSoil(state) || PaleRock.isMoss(state) || state.is(Blocks.GRAVEL);
    }

    // --- what grows there ---

    /** Builds a chunk's share of the trees, the hanging moss and the fallen wood. */
    private static boolean grow(WorldGenLevel level, PaleHollow hollow, int x0, int z0) {
        boolean any = false;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (Long2ObjectMap.Entry<BlockState> entry : hollow.grove().blocks.long2ObjectEntrySet()) {
            pos.set(entry.getLongKey());
            if ((pos.getX() ^ x0) >> 4 != 0 || (pos.getZ() ^ z0) >> 4 != 0) continue;
            any = true;
            BlockState wanted = entry.getValue();
            if (fits(level.getBlockState(pos), wanted) && wanted.canSurvive(level, pos)) level.setBlock(pos, wanted, Block.UPDATE_CLIENTS);
        }
        return any;
    }

    private static boolean fits(BlockState now, BlockState wanted) {
        if (now.isAir()) return true;
        if (!now.getFluidState().isEmpty()) return false;
        boolean light = now.canBeReplaced() || now.is(BlockTags.FLOWERS) || PaleRock.isStrand(now) || now.is(BlockTags.LEAVES);
        return light && (wanted.is(BlockTags.LOGS) || wanted.is(BlockTags.LEAVES) && !now.is(BlockTags.LEAVES));
    }

    /** Moss over the ground and the stones, a carpet of it in patches, and a few eyeblossoms together here and there. */
    private static void dress(WorldGenLevel level, PaleHollow hollow, int x0, int z0) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                int c = hollow.index(x, z);
                if (c < 0 || hollow.wet(c) && hollow.stone[c] == PaleHollow.NONE || hollow.off[c] > DRESSED) continue;
                double fade = 1 - (hollow.wet(c) ? 0 : hollow.off[c]) / DRESSED;
                int ground = hollow.stone[c] != PaleHollow.NONE ? hollow.stoneTop[c]
                        : Math.max(hollow.low[c], Math.min(level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1, hollow.high[c]));
                int shows = shows(hollow, c, ground);
                for (int y = ground; y > shows; y--) {
                    BlockState now = level.getBlockState(pos.set(x, y, z));
                    if (plain(now) && !now.canBeReplaced() && !PaleRock.isMoss(now)) level.setBlock(pos, step(hollow, c, y, ground), Block.UPDATE_CLIENTS);
                }
                floor(level, hollow, pos.set(x, ground, z), fade);
                if (hollow.under[c] != PaleHollow.NONE) floor(level, hollow, pos.set(x, hollow.under[c] - 1, z), 0.35 * fade);
            }
        }
    }

    /** The highest block of a column whose sides don't show, because the ground beside it is as high. */
    private static int shows(PaleHollow hollow, int c, int ground) {
        int least = ground;
        for (int[] side : PaleFalls.SIDES) {
            int n = hollow.beside(c, side);
            if (n < 0) continue;
            least = Math.min(least, hollow.wet(n) ? hollow.level[n] : hollow.ground(n));
            if (hollow.under[n] != PaleHollow.NONE) least = Math.min(least, hollow.under[n] - 1);
        }
        return least;
    }

    /** What a step in the ground is made of: no earth, whose brown would be the only colour here. */
    private static BlockState step(PaleHollow hollow, int c, int y, int ground) {
        return y < ground ? rock(hollow, c, y) : PaleRock.rock(hollow.seed, hollow.x(c), y, hollow.z(c), 0.8);
    }

    private static void floor(WorldGenLevel level, PaleHollow hollow, BlockPos.MutableBlockPos at, double fade) {
        BlockPos ground = at.immutable();
        BlockPos above = ground.above();
        BlockState now = level.getBlockState(ground);
        if (!level.getBlockState(above).isAir() || !WatercourseFeature.holds(now)) return;
        int x = ground.getX();
        int z = ground.getZ();
        double moss = WatercourseBanks.noise(hollow.seed + GROUND_SALT, x / 6.0, z / 6.0) + 0.4 * WatercourseBanks.noise(hollow.seed + GROUND_SALT + 1, x / 2.3, z / 2.3);
        boolean soil = soft(now);
        if (moss > 0.75 - 1.5 * fade && (soil || plain(now))) {
            level.setBlock(ground, PaleRock.moss(), Block.UPDATE_CLIENTS);
            soil = true;
        }
        long hash = WatercoursePlanner.mix(hollow.seed + EYE_SALT, x, z);
        double group = WatercourseBanks.noise(hollow.seed + EYE_SALT, x / 4.3, z / 4.3);
        if (soil && group > 0.47 && RiverFlora.part(hash, 0) < 0.42 && fade < 0.93) {
            set(level, above, PaleRock.eye());
            return;
        }
        double carpet = WatercourseBanks.noise(hollow.seed + CARPET_SALT, x / 3.4, z / 3.4) + 0.3 * WatercourseBanks.noise(hollow.seed + CARPET_SALT + 1, x / 1.7, z / 1.7);
        if (carpet > 0.42 - 0.35 * fade && RiverFlora.part(hash, 1) < 0.85) set(level, above, Block.updateFromNeighbourShapes(PaleRock.carpet(), level, above));
    }

    private static void set(WorldGenLevel level, BlockPos pos, BlockState plant) {
        if (!plant.isAir() && plant.canSurvive(level, pos)) level.setBlock(pos, plant, Block.UPDATE_CLIENTS);
    }

    // --- once the land is complete ---

    /** Puts back what features of the chunks around cut into the water, the rock and the trees, and returns how many blocks that took. */
    static int restore(ServerLevel level, LevelChunk chunk) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        int restored = 0;
        for (PaleHollow hollow : PaleFalls.of(level).touching(x0, z0, x0 + 15, z0 + 15)) {
            restored += clear(level, chunk, hollow);
            int[] from = new int[256];
            Arrays.fill(from, WatercourseTrees.SKIP);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < 256; i++) {
                int c = hollow.index(x0 + (i >> 4), z0 + (i & 15));
                if (c < 0) continue;
                if (hollow.off[c] <= DRESSED) from[i] = hollow.under[c] != PaleHollow.NONE ? hollow.under[c] : foot(hollow, c, hollow.ground(c));
                pos.set(x0 + (i >> 4), 0, z0 + (i & 15));
                if (!hollow.wet(c) && hollow.off[c] <= DRESSED) {
                    // The chunks around lay veins of earth into the rock.
                    int ground = hollow.ground(c);
                    int shows = shows(hollow, c, ground);
                    for (int y = ground; y > shows; y--) {
                        if (!brown(chunk.getBlockState(pos.setY(y)))) continue;
                        chunk.setBlockState(pos, step(hollow, c, y, ground), Block.UPDATE_SKIP_ON_PLACE);
                        restored++;
                    }
                }
                if (!touched(hollow, c)) continue;
                if (!hollow.wet(c)) {
                    if (hollow.off[c] < 1.5F) restored += hold(chunk, hollow, c, pos);
                    continue;
                }
                from[i] = hollow.level[c] + 1;
                for (int y = hollow.bed[c] - 1; y <= hollow.bed[c]; y++) restored += firm(chunk, pos.setY(y), hollow);
                // The game lays magma on the ground under water, whose bubbles have no place in a still pool, and sand and clay.
                BlockState bed = under(hollow, pos.getX(), hollow.bed[c], pos.getZ(), hollow.level[c] - hollow.bed[c]);
                BlockState lies = chunk.getBlockState(pos);
                if (hollow.level[c] == hollow.pool && lies != bed && !LipSlabs.wet(lies)) {
                    chunk.setBlockState(pos, bed, Block.UPDATE_SKIP_ON_PLACE);
                    restored++;
                }
                for (int y = hollow.bed[c] + 1; y <= hollow.level[c]; y++) {
                    if (chunk.getBlockState(pos.setY(y)) == WATER) continue;
                    chunk.setBlockState(pos, WATER, Block.UPDATE_SKIP_ON_PLACE);
                    restored++;
                }
                for (int y = hollow.level[c] + 1; y <= hollow.spill[c]; y++) {
                    BlockState falling = y == hollow.spill[c] ? SPILL : FALLING;
                    if (chunk.getBlockState(pos.setY(y)) == falling) continue;
                    chunk.setBlockState(pos, falling, Block.UPDATE_SKIP_ON_PLACE);
                    chunk.getFluidTicks().schedule(new ScheduledTick<>(Fluids.FLOWING_WATER, pos.immutable(), level.getGameTime(), level.nextSubTickCount()));
                    restored++;
                }
            }
            for (Long2ObjectMap.Entry<BlockState> entry : hollow.grove().blocks.long2ObjectEntrySet()) {
                pos.set(entry.getLongKey());
                if ((pos.getX() ^ x0) >> 4 != 0 || (pos.getZ() ^ z0) >> 4 != 0) continue;
                BlockState wanted = entry.getValue();
                BlockState now = chunk.getBlockState(pos);
                if (now.is(wanted.getBlock()) || !fits(now, wanted) || !wanted.canSurvive(level, pos)) continue;
                chunk.setBlockState(pos, wanted, Block.UPDATE_SKIP_ON_PLACE);
                restored++;
            }
            restored += WatercourseTrees.tidy(level, chunk, from);
            for (int i = 0; i < 256; i++) {
                int c = hollow.index(x0 + (i >> 4), z0 + (i & 15));
                if (c >= 0 && hollow.wet(c) && hollow.level[c] > hollow.pool) LipSlabs.lay(level, chunk, i >> 4, i & 15, hollow.bed[c], hollow.level[c] + 1);
            }
        }
        return restored;
    }

    /** Takes out the trees of the garden that took root in the water or in the path of the fall, or grew into it. */
    private static int clear(ServerLevel level, LevelChunk chunk, PaleHollow hollow) {
        var field = new WatercourseFeature.Column[18][18];
        boolean any = false;
        int x0 = chunk.getPos().getMinBlockX() - 1;
        int z0 = chunk.getPos().getMinBlockZ() - 1;
        for (int i = 0; i < 18; i++) {
            for (int j = 0; j < 18; j++) {
                int c = hollow.index(x0 + i, z0 + j);
                boolean wet = c >= 0 && hollow.wet(c);
                any |= wet;
                field[i][j] = wet ? WatercourseFeature.Column.water(hollow.level[c], hollow.bed[c], WatercourseTheme.TEMPERATE, true, 0) : WatercourseFeature.Column.NONE;
            }
        }
        return any ? WatercourseTrees.uproot(level, chunk, field, FallenTrees.Share.of(hollow.grove().blocks)) : 0;
    }

    private static boolean brown(BlockState state) {
        return Waterscape.isSoil(state) && !PaleRock.isMoss(state) || state.is(Blocks.GRAVEL) || state.is(Blocks.GRANITE);
    }

    private static int firm(LevelChunk chunk, BlockPos.MutableBlockPos pos, PaleHollow hollow) {
        boolean magma = chunk.getBlockState(pos).is(Blocks.MAGMA_BLOCK);
        if (!magma && WatercourseFeature.holds(chunk.getBlockState(pos)) || LipSlabs.wet(chunk.getBlockState(pos))) return 0;
        chunk.setBlockState(pos, PaleRock.bare(hollow.seed, pos.getX(), pos.getY(), pos.getZ()), Block.UPDATE_SKIP_ON_PLACE);
        return 1;
    }

    /** Closes the side of a dry column wherever water stands beside it. */
    private static int hold(LevelChunk chunk, PaleHollow hollow, int c, BlockPos.MutableBlockPos pos) {
        int closed = 0;
        for (int[] side : PaleFalls.SIDES) {
            int n = hollow.beside(c, side);
            if (n < 0 || !hollow.wet(n)) continue;
            for (int y = hollow.bed[n] + 1; y <= hollow.level[n]; y++) closed += firm(chunk, pos.setY(y), hollow);
        }
        return closed;
    }
}
