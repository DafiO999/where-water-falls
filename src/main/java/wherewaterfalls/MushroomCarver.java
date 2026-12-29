package wherewaterfalls;

import com.mojang.serialization.Codec;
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
 * Puts {@link MushroomFalls} into the land, each chunk its own share: the ground with its cover of mycelium, the water, the
 * giant mushrooms and shelves, and small mushrooms along the banks.
 */
final class MushroomCarver {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALLING = MushroomGiants.FALLING;
    private static final BlockState SPILL = MushroomGiants.SPILL;
    private static final long WALL_SALT = 60;
    private static final long BED_SALT = 62;
    private static final long PLANT_SALT = 64;
    /** How deep soil lies on the ground. */
    private static final int SOIL = 3;
    /** How much of the far side of a neighbouring chunk is left to it. */
    private static final int FAR_SIDE = 2;

    /** Which columns of a chunk waiting for its features were made ahead of time, one bit for each. */
    private static final WaterfallPlatform.Attachment<List<Long>> AHEAD =
            WaterfallPlatform.attachment("mushroom_ahead", Codec.LONG.listOf());
    /** Marks a chunk to be checked once it and those around it are complete. */
    private static final WaterfallPlatform.Attachment<Boolean> REPAIR =
            WaterfallPlatform.attachment("mushroom_repair", Codec.BOOL);

    private MushroomCarver() {}

    /** Whether any part of a mushroom fall was made in a chunk. */
    static boolean begun(ChunkAccess chunk) {
        return AHEAD.get(chunk) != null || REPAIR.get(chunk) != null;
    }

    /** Works out what the repair of a chunk will ask for. */
    static void plan(ServerLevel level, ChunkPos chunk) {
        near(level, chunk);
    }

    private static List<MushroomBrook> near(ServerLevel level, ChunkPos chunk) {
        int x = chunk.getMinBlockX();
        int z = chunk.getMinBlockZ();
        return MushroomFalls.of(level).touching(x - 16, z - 16, x + 31, z + 31);
    }

    static void register() {
        LoadedChunks.whenSurrounded(REPAIR, MushroomCarver::restore);
    }

    /**
     * Makes a chunk's share of the places that reach into it, and before it what lies within reach of its own mushrooms in the
     * chunks around it, so that everything the game grows finds finished land.
     */
    static boolean place(WorldGenLevel level, ChunkPos chunk) {
        List<MushroomBrook> found = near(level.getLevel(), chunk);
        if (found.isEmpty()) return false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0) make(level, found, chunk.x() + dx, chunk.z() + dz, dx, dz);
        }
        if (!make(level, found, chunk.x(), chunk.z(), 0, 0)) return false;
        ChunkAccess access = level.getChunk(chunk.x(), chunk.z());
        REPAIR.set(access, true);
        for (MushroomBrook brook : found) {
            plants(level, brook, chunk.getMinBlockX(), chunk.getMinBlockZ());
            var impact = brook.impact;
            if (impact.base().getX() >> 4 == chunk.x() && impact.base().getZ() >> 4 == chunk.z()) WaterfallEffects.addImpacts(access, List.of(impact));
        }
        return true;
    }

    private static boolean make(WorldGenLevel level, List<MushroomBrook> brooks, int cx, int cz, int dx, int dz) {
        ChunkAccess access = level.getChunk(cx, cz);
        boolean own = dx == 0 && dz == 0;
        Era era = Era.of(level.getLevel());
        if (!own && (access.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES) || era.strange(access))) return false;
        long[] done = AHEAD.getOrElse(access, List.of(0L, 0L, 0L, 0L)).stream().mapToLong(Long::longValue).toArray();
        boolean made = false;
        for (MushroomBrook brook : brooks) {
            for (int x = dx < 0 ? FAR_SIDE : 0; x < (dx > 0 ? 16 - FAR_SIDE : 16); x++) {
                for (int z = dz < 0 ? FAR_SIDE : 0; z < (dz > 0 ? 16 - FAR_SIDE : 16); z++) {
                    int c = brook.index((cx << 4) + x, (cz << 4) + z);
                    if (c < 0 || !brook.touched(c) && !brook.shaded[c]) continue;
                    made = true;
                    int column = x << 4 | z;
                    long bit = 1L << (column & 63);
                    if ((done[column >> 6] & bit) != 0) continue;
                    done[column >> 6] |= bit;
                    if (brook.touched(c)) column(level, brook, c);
                    if (brook.shaded[c]) grow(level, brook, c);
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

    /** The lowest ground beside a column, its own included. */
    private static int foot(MushroomBrook brook, int c, int own) {
        int foot = own;
        for (int[] side : CoralFalls.SIDES) {
            int n = brook.beside(c, side);
            if (n >= 0) foot = Math.min(foot, brook.ground(n));
        }
        return foot;
    }

    /** Whether the brook's own water, or that of the sea, belongs at a place. */
    static boolean planned(MushroomBrook brook, int c, int y) {
        if (c < 0) return false;
        if (brook.wet(c)) return y > brook.bed[c] && y <= Math.max(brook.level[c], brook.spill[c]);
        return brook.open(c) && y <= brook.sea;
    }

    // --- one column ---

    private static void column(WorldGenLevel level, MushroomBrook brook, int c) {
        int x = brook.x(c);
        int z = brook.z(c);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
        boolean wet = brook.wet(c);
        if (brook.open(c)) {
            // Air beside its water at the height of the sea would drain it.
            for (int y = brook.sea; y > top; y--) if (level.getBlockState(pos.setY(y)).isAir()) level.setBlock(pos, WATER, Block.UPDATE_CLIENTS);
            return;
        }
        int to = wet ? brook.bed[c] : Math.max(brook.low[c], Math.min(top, brook.high[c]));
        int foot = foot(brook, c, to);
        for (int y = Math.max(top, wet ? brook.level[c] : 0); y > to; y--) {
            // What the plan doesn't know of may stand in the rock beside.
            for (int[] side : CoralFalls.SIDES) stop(level, brook, x + side[0], y, z + side[1]);
            boolean under = wet && y <= brook.level[c];
            BlockState now = level.getBlockState(pos.setY(y));
            if (under ? !now.is(Blocks.WATER) || !now.getFluidState().isSource() : !now.isAir()) level.setBlock(pos, under ? WATER : AIR, Block.UPDATE_CLIENTS);
        }
        // The ground has to be whole as deep as the lowest beside it shows of it, and a little further.
        int whole = Math.min(foot, to) - 2;
        for (int y = Math.max(Math.min(top + 1, whole), to - 40); y <= to; y++) {
            BlockState now = level.getBlockState(pos.setY(y));
            boolean firm = WatercourseFeature.holds(now) && !(now.getBlock() instanceof FallingBlock);
            if (firm && !plain(now)) continue;
            BlockState laid;
            boolean face = y > foot && y < to || wet && y > foot;
            if (wet) laid = face ? wall(brook, x, y, z) : y == to ? floor(brook, x, z) : firm ? null : wall(brook, x, y, z);
            else if (y == to) laid = brook.grown.containsKey(BlockPos.asLong(x, y + 1, z)) || y < brook.sea ? Blocks.DIRT.defaultBlockState() : Blocks.MYCELIUM.defaultBlockState();
            else if (y > to - SOIL) laid = face && !brook.earthen && y < to - 1 ? wall(brook, x, y, z) : Blocks.DIRT.defaultBlockState();
            else laid = face ? wall(brook, x, y, z) : firm ? null : Blocks.STONE.defaultBlockState();
            if (laid != null && laid != now) level.setBlock(pos, laid, Block.UPDATE_CLIENTS);
        }
        for (int y = brook.level[c] + 1; wet && y <= brook.spill[c]; y++) {
            level.setBlock(pos.setY(y), y == brook.spill[c] ? SPILL : FALLING, Block.UPDATE_CLIENTS);
            level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }
    }

    /** What grows in or over a column. */
    private static void grow(WorldGenLevel level, MushroomBrook brook, int c) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(brook.x(c), 0, brook.z(c));
        for (int y = Math.min(brook.ground(c), brook.bottom()); y <= brook.top() + ROOM; y++) {
            BlockState state = brook.grown.get(pos.setY(y).asLong());
            if (state == null) continue;
            level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            if (!state.getFluidState().isEmpty() && !state.getFluidState().isSource()) level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }
    }

    /** How far over its highest water anything of it may reach, on the high ground beside the spring. */
    static final int ROOM = 32;

    private static double noise(MushroomBrook brook, long salt, int x, int y, int z, double size) {
        return WatercourseBanks.noise(brook.seed + salt, x / size, y / (0.7 * size), z / size);
    }

    /** What shows where the ground breaks off: earth, or rock, each with a second kind in broad patches. */
    static BlockState wall(MushroomBrook brook, int x, int y, int z) {
        double patch = 0.75 * noise(brook, WALL_SALT, x, y, z, 6) + 0.25 * noise(brook, WALL_SALT + 1, x, y, z, 2.4);
        if (brook.earthen) return (patch > 0.3 ? Blocks.PACKED_MUD : patch < -0.42 ? Blocks.ROOTED_DIRT : Blocks.DIRT).defaultBlockState();
        return (patch > 0.18 ? Blocks.TUFF : Blocks.STONE).defaultBlockState();
    }

    private static BlockState floor(MushroomBrook brook, int x, int z) {
        double patch = WatercourseBanks.noise(brook.seed + BED_SALT, x / 5.0, z / 5.0);
        if (brook.earthen) return (patch > 0.35 ? Blocks.CLAY : Blocks.MUD).defaultBlockState();
        return (patch > 0.35 ? Blocks.CLAY : patch < -0.2 ? Blocks.STONE : Blocks.GRAVEL).defaultBlockState();
    }

    /** Closes water or lava off that stands beside a place that is being opened and is none of the plan's. */
    private static void stop(WorldGenLevel level, MushroomBrook brook, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        // Water that runs off a cap is the plan's too.
        if (planned(brook, brook.index(x, z), y) || brook.grown.containsKey(pos.asLong()) || level.getFluidState(pos).isEmpty()) return;
        if (y <= brook.sea && level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) <= y) return;
        level.setBlock(pos, wall(brook, x, y, z), Block.UPDATE_CLIENTS);
    }

    /** Ground that other ground may take the place of: never ore, and nothing built. */
    private static boolean plain(BlockState state) {
        return Waterscape.isBandable(state) || Waterscape.isSoil(state) || state.is(BlockTags.SAND) || state.is(Blocks.GRAVEL) || state.is(Blocks.CLAY)
                || state.canBeReplaced();
    }

    // --- small mushrooms ---

    /** Small mushrooms in groups along the banks, one kind to a group. */
    private static void plants(WorldGenLevel level, MushroomBrook brook, int x0, int z0) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                int c = brook.index(x, z);
                if (c < 0 || brook.wet(c) || brook.open(c) || brook.off[c] > 8) continue;
                double thick = WatercourseBanks.noise(brook.seed + PLANT_SALT, x / 4.2, z / 4.2);
                long hash = WatercoursePlanner.mix(brook.seed + PLANT_SALT, x, z);
                if (RiverFlora.part(hash, 0) > (thick > 0.25 ? 0.3 : 0.025)) continue;
                int ground = brook.touched(c) ? Math.max(brook.low[c], Math.min(level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1, brook.high[c]))
                        : level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
                if (!level.getBlockState(pos.set(x, ground, z)).is(Blocks.MYCELIUM) || !level.getBlockState(pos.setY(ground + 1)).isAir()) continue;
                boolean red = 0.5 + 0.62 * WatercourseBanks.noise(brook.seed + PLANT_SALT + 1, x / 9.0, z / 9.0) < brook.red;
                level.setBlock(pos, (red ? Blocks.RED_MUSHROOM : Blocks.BROWN_MUSHROOM).defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        }
    }

    // --- once the land is complete ---

    /** Puts back what features of the chunks around cut into the water and the mushrooms, and returns how many blocks that took. */
    static int restore(ServerLevel level, LevelChunk chunk) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        int restored = 0;
        for (MushroomBrook brook : MushroomFalls.of(level).touching(x0, z0, x0 + 15, z0 + 15)) {
            int[] from = new int[256];
            Arrays.fill(from, WatercourseTrees.SKIP);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < 256; i++) {
                int c = brook.index(x0 + (i >> 4), z0 + (i & 15));
                if (c < 0 || !brook.touched(c) && !brook.shaded[c]) continue;
                pos.set(brook.x(c), 0, brook.z(c));
                if (brook.wet(c)) {
                    from[i] = brook.level[c] + 1;
                    for (int y = brook.bed[c] - 1; y <= brook.bed[c]; y++) restored += firm(chunk, pos.setY(y), brook);
                    for (int y = brook.bed[c] + 1; y <= brook.level[c]; y++) {
                        BlockState now = chunk.getBlockState(pos.setY(y));
                        if (brook.grown.containsKey(pos.asLong()) || now.getFluidState().isSourceOfType(Fluids.WATER) && !now.is(BlockTags.LEAVES)) continue;
                        chunk.setBlockState(pos, WATER, Block.UPDATE_SKIP_ON_PLACE);
                        restored++;
                    }
                    for (int y = brook.level[c] + 1; y <= brook.spill[c]; y++) restored += runs(level, chunk, pos.setY(y), y == brook.spill[c] ? SPILL : FALLING);
                } else if (brook.touched(c) && !brook.open(c)) {
                    from[i] = foot(brook, c, brook.ground(c));
                    for (int[] side : CoralFalls.SIDES) {
                        int n = brook.beside(c, side);
                        if (n < 0 || !brook.wet(n)) continue;
                        for (int y = brook.bed[n] + 1; y <= brook.level[n]; y++) restored += firm(chunk, pos.setY(y), brook);
                    }
                }
                if (!brook.shaded[c]) continue;
                for (int y = Math.min(brook.ground(c), brook.bottom()); y <= brook.top() + ROOM; y++) {
                    BlockState state = brook.grown.get(pos.setY(y).asLong());
                    if (state == null) continue;
                    if (!state.getFluidState().isEmpty() && !state.getFluidState().isSource()) restored += runs(level, chunk, pos, state);
                    else if (chunk.getBlockState(pos) != state) {
                        chunk.setBlockState(pos, state, Block.UPDATE_SKIP_ON_PLACE);
                        restored++;
                    }
                }
            }
            restored += WatercourseTrees.tidy(level, chunk, from);
            for (int i = 0; i < 256 && !brook.earthen; i++) {
                int c = brook.index(x0 + (i >> 4), z0 + (i & 15));
                if (c >= 0 && brook.wet(c) && !joins(brook, c)) LipSlabs.lay(level, chunk, i >> 4, i & 15, brook.bed[c], brook.level[c] + 1);
            }
        }
        return restored;
    }

    private static int runs(ServerLevel level, LevelChunk chunk, BlockPos pos, BlockState water) {
        if (chunk.getBlockState(pos) == water) return 0;
        chunk.setBlockState(pos, water, Block.UPDATE_SKIP_ON_PLACE);
        chunk.getFluidTicks().schedule(new ScheduledTick<>(Fluids.FLOWING_WATER, pos.immutable(), level.getGameTime(), level.nextSubTickCount()));
        return 1;
    }

    private static int firm(LevelChunk chunk, BlockPos.MutableBlockPos pos, MushroomBrook brook) {
        if (WatercourseFeature.holds(chunk.getBlockState(pos)) || LipSlabs.wet(chunk.getBlockState(pos))) return 0;
        chunk.setBlockState(pos, wall(brook, pos.getX(), pos.getY(), pos.getZ()), Block.UPDATE_SKIP_ON_PLACE);
        return 1;
    }

    /**
     * Whether a slab with water in the bed of a column would make water beside it still: that of a fall of two blocks, right
     * over the ledge it lands on, where the bed of another column is beside it too.
     */
    private static boolean joins(MushroomBrook brook, int c) {
        int y = brook.bed[c];
        for (int[] side : CoralFalls.SIDES) {
            int n = brook.beside(c, side);
            if (n < 0 || !brook.wet(n) || brook.level[n] != y - 1 || brook.spill[n] < y) continue;
            int sources = 0;
            for (int[] other : CoralFalls.SIDES) {
                int m = brook.beside(n, other);
                if (m >= 0 && brook.wet(m) && brook.bed[m] <= y && brook.level[m] > y) sources++;
            }
            if (sources > 1) return true;
        }
        return false;
    }
}
