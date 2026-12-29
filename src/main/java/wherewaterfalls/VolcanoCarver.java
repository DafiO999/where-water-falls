package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.ScheduledTick;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Puts a {@link Volcano} into its mountain, each chunk its own share: the ground, the dark rock, the lava, and burnt trees.
 * Once the land is complete it takes away whatever could burn near the lava, and water that could run into it.
 */
final class VolcanoCarver {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    /** How much of the far side of a neighbouring chunk is left to it. */
    private static final int FAR_SIDE = 2;
    /** How deep its rock lies on the ground, and the most of a cliff it covers. */
    private static final int THICK = 4;
    private static final int CLIFF = 44;
    /** How far from lava nothing that burns may be: fire catches three blocks from it at most. */
    static final int FIREPROOF = 7;
    /** How far from lava snow and loose springs are taken away. */
    private static final int SNOWLESS = 13;
    private static final int SPRINGLESS = 34;
    /** How far under the ground pools of lava are looked for that aren't part of it. */
    private static final int POOLS = 8;

    /** Which columns of a chunk waiting for its features were made ahead of time, one bit for each. */
    private static final WaterfallPlatform.Attachment<List<Long>> AHEAD =
            WaterfallPlatform.attachment("volcano_ahead", Codec.LONG.listOf());
    /** Marks a chunk to be checked once it and those around it are complete. */
    private static final WaterfallPlatform.Attachment<Boolean> REPAIR =
            WaterfallPlatform.attachment("volcano_repair", Codec.BOOL);

    private VolcanoCarver() {}

    /** Whether any part of a volcano was made in a chunk. */
    static boolean begun(ChunkAccess chunk) {
        return AHEAD.get(chunk) != null || REPAIR.get(chunk) != null;
    }

    /** Works out what the repair of a chunk will ask for. */
    static void plan(ServerLevel level, ChunkPos chunk) {
        near(level, chunk);
    }

    private static List<Volcano> near(ServerLevel level, ChunkPos chunk) {
        int x = chunk.getMinBlockX();
        int z = chunk.getMinBlockZ();
        return VolcanoFalls.of(level).touching(x - 16, z - 16, x + 31, z + 31);
    }

    static void register() {
        LoadedChunks.whenSurrounded(REPAIR, VolcanoCarver::restore);
        VolcanoEffects.register();
    }

    /**
     * Makes a chunk's share of the volcanoes that reach into it, and before it what lies within reach of its trees in the
     * chunks around it, so that everything grows on finished land.
     */
    static boolean place(WorldGenLevel level, ChunkPos chunk) {
        List<Volcano> found = near(level.getLevel(), chunk);
        if (found.isEmpty()) return false;
        // Pools of the game's own reach into the chunks around the one they belong to.
        Era era = Era.of(level.getLevel());
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                ChunkAccess access = level.getChunk(chunk.x() + dx, chunk.z() + dz);
                if (!era.strange(access)) for (Volcano volcano : found) pools(access, volcano);
            }
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0) make(level, found, chunk.x() + dx, chunk.z() + dz, dx, dz);
        }
        boolean made = make(level, found, chunk.x(), chunk.z(), 0, 0);
        ChunkAccess access = level.getChunk(chunk.x(), chunk.z());
        // Springs further out are looked for as well.
        REPAIR.set(access, true);
        if (!made) return false;
        for (Volcano volcano : found) {
            for (Volcano.Snag snag : volcano.snags) if (snag.x() >> 4 == chunk.x() && snag.z() >> 4 == chunk.z()) snag(level, volcano, snag);
            VolcanoEffects.add(access, volcano.smokes.stream()
                    .filter(smoke -> smoke.pos().getX() >> 4 == chunk.x() && smoke.pos().getZ() >> 4 == chunk.z()).toList());
        }
        return true;
    }

    private static boolean make(WorldGenLevel level, List<Volcano> volcanoes, int cx, int cz, int dx, int dz) {
        ChunkAccess access = level.getChunk(cx, cz);
        boolean own = dx == 0 && dz == 0;
        Era era = Era.of(level.getLevel());
        if (!own && (access.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES) || era.strange(access))) return false;
        long[] done = AHEAD.getOrElse(access, List.of(0L, 0L, 0L, 0L)).stream().mapToLong(Long::longValue).toArray();
        boolean made = false;
        for (Volcano volcano : volcanoes) {
            for (int x = dx < 0 ? FAR_SIDE : 0; x < (dx > 0 ? 16 - FAR_SIDE : 16); x++) {
                for (int z = dz < 0 ? FAR_SIDE : 0; z < (dz > 0 ? 16 - FAR_SIDE : 16); z++) {
                    int c = volcano.index((cx << 4) + x, (cz << 4) + z);
                    if (c < 0 || !volcano.touched(c)) continue;
                    made = true;
                    int column = x << 4 | z;
                    long bit = 1L << (column & 63);
                    if ((done[column >> 6] & bit) != 0) continue;
                    done[column >> 6] |= bit;
                    column(level, volcano, c, (cx << 4) + x, (cz << 4) + z);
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

    // --- one column ---

    /** The lowest ground around a column, its own included. */
    private static int foot(Volcano volcano, int c, int own) {
        int foot = own;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int n = volcano.beside(c, new int[]{dx, dz});
                if (n >= 0) foot = Math.min(foot, volcano.ground(n));
            }
        }
        return foot;
    }

    /** Whether lava of the plan belongs at a place. */
    private static boolean planned(Volcano volcano, int c, int y) {
        return c >= 0 && volcano.wet(c) && y > volcano.bed[c] && y <= Math.max(volcano.level[c], volcano.spill[c]);
    }

    private static void column(WorldGenLevel level, Volcano volcano, int c, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
        boolean wet = volcano.wet(c);
        boolean cooled = volcano.cooled[c];
        boolean holding = !wet && volcano.off[c] < 1.5F;
        int to = wet ? volcano.bed[c] : Math.max(volcano.low[c], Math.min(top, volcano.high[c]));
        int foot = foot(volcano, c, to);
        for (int y = Math.max(top, wet ? volcano.level[c] : 0); y > to; y--) {
            // What the plan doesn't know of may stand in the rock beside.
            for (int[] side : CoralFalls.SIDES) stop(level, volcano, x + side[0], y, z + side[1]);
            BlockState now = level.getBlockState(pos.setY(y));
            if (wet && y <= volcano.level[c]) level.setBlock(pos, LavaFalls.STILL, Block.UPDATE_CLIENTS);
            else if (!now.isAir()) level.setBlock(pos, AIR, Block.UPDATE_CLIENTS);
        }
        double heat = volcano.heat[c];
        double off = volcano.off[c];
        VolcanoRock rock = volcano.rock;
        boolean steep = to - foot > 2;
        int from = Math.max(to - CLIFF, Math.min(foot - 2, to - THICK));
        if (to > top) from = Math.min(from, Math.max(top - 2, to - CLIFF));
        for (int y = from; y <= to; y++) {
            BlockState now = level.getBlockState(pos.setY(y));
            boolean gone = now.isAir() || !now.getFluidState().isEmpty() || now.canBeReplaced();
            // Under a stream it is closed as far down as the lava below its fall.
            boolean needed = y > top || holding || wet || cooled || y == to;
            if (gone ? !needed : !plain(now)) {
                // Ores stay, but what would let the lava through or fall doesn't.
                if (gone || !(wet || holding) || WatercourseFeature.holds(now) && !(now.getBlock() instanceof FallingBlock)) continue;
            }
            BlockState laid = cooled ? rock.cooled(x, y, z, off) : y == to && !steep && !wet && !holding ? rock.top(x, y, z, heat, off) : rock.at(x, y, z, heat, off);
            // Loose stones need something to lie on.
            if (laid.getBlock() instanceof FallingBlock && !WatercourseFeature.holds(level.getBlockState(pos.setY(y - 1)))) laid = rock.at(x, y, z, heat, off);
            level.setBlock(pos.setY(y), laid, Block.UPDATE_CLIENTS);
        }
        if (volcano.spill[c] == Volcano.NONE) return;
        for (int y = volcano.level[c] + 1; y <= volcano.spill[c]; y++) {
            level.setBlock(pos.setY(y), y == volcano.spill[c] ? LavaFalls.SPILL : LavaFalls.FALLING, Block.UPDATE_CLIENTS);
            level.scheduleTick(pos.immutable(), Fluids.FLOWING_LAVA, 0);
        }
    }

    /** Closes water or lava off that stands beside a place that is being opened and is none of the plan's. */
    private static void stop(WorldGenLevel level, Volcano volcano, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        int c = volcano.index(x, z);
        if (planned(volcano, c, y) || level.getFluidState(pos).isEmpty()) return;
        if (level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) <= y) return;
        level.setBlock(pos, volcano.rock.at(x, y, z, 1, 9), Block.UPDATE_CLIENTS);
    }

    /** Ground that its rock may take the place of: never ore, and nothing built. */
    private static boolean plain(BlockState state) {
        return Waterscape.isBandable(state) || Waterscape.isSoil(state) || state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA) || state.is(BlockTags.ICE)
                || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.SANDSTONE) || state.is(Blocks.RED_SANDSTONE) || state.is(Blocks.GRAVEL)
                || state.is(Blocks.CALCITE) || state.is(Blocks.CLAY) || state.is(Blocks.COBBLESTONE) || state.canBeReplaced();
    }

    // --- burnt trees ---

    /** A bare, black trunk that broke off some way up, with a stump of a branch or two. */
    private static void snag(WorldGenLevel level, Volcano volcano, Volcano.Snag snag) {
        int ground = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, snag.x(), snag.z()) - 1;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(snag.x(), ground, snag.z());
        if (!WatercourseFeature.holds(level.getBlockState(pos)) || !level.getFluidState(pos.setY(ground + 1)).isEmpty()) return;
        BlockState trunk = Blocks.DARK_OAK_LOG.defaultBlockState();
        level.setBlock(pos.setY(ground), Blocks.COARSE_DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
        for (int up = 1; up <= snag.tall(); up++) {
            if (!level.getBlockState(pos.setY(ground + up)).canBeReplaced()) return;
            level.setBlock(pos, trunk, Block.UPDATE_CLIENTS);
        }
        for (int k = 0; k < 2; k++) {
            int part = (int) (snag.roll() >>> 40 + 8 * k & 255);
            int up = snag.tall() - 1 - k * 2;
            if (part > 150 || up < 2) continue;
            Direction way = Direction.from2DDataValue(part & 3);
            BlockPos end = new BlockPos(snag.x() + way.getStepX(), ground + up, snag.z() + way.getStepZ());
            if (level.getBlockState(end).isAir()) level.setBlock(end, trunk.setValue(RotatedPillarBlock.AXIS, way.getAxis()), Block.UPDATE_CLIENTS);
        }
    }

    // --- once the land is complete ---

    /** Puts back what features of the chunks around cut into the lava, and takes away what could burn or cool it. Returns how many blocks that took. */
    static int restore(ServerLevel level, LevelChunk chunk) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        int restored = 0;
        for (Volcano volcano : VolcanoFalls.of(level).touching(x0, z0, x0 + 15, z0 + 15)) {
            int[] from = new int[256];
            Arrays.fill(from, WatercourseTrees.SKIP);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < 256; i++) {
                int x = x0 + (i >> 4);
                int z = z0 + (i & 15);
                int c = volcano.index(x, z);
                if (c < 0) continue;
                pos.set(x, 0, z);
                if (volcano.off[c] < SPRINGLESS) restored += springs(level, chunk, volcano, c, pos);
                if (volcano.wet(c)) {
                    from[i] = volcano.level[c] + 1;
                    restored += lava(level, chunk, volcano, c, pos);
                }
                if (volcano.off[c] < 1.5F) restored += hold(chunk, volcano, c, pos);
                if (volcano.touched(c) && !volcano.wet(c)) restored += shore(level, chunk, volcano, c, pos);
            }
            restored += WatercourseTrees.tidy(level, chunk, from);
            restored += pools(chunk, volcano) + fireproof(chunk, volcano, x0, z0);
            // Last, for snow may have lain under the trees that are gone now.
            for (int i = 0; i < 256; i++) {
                int x = x0 + (i >> 4);
                int z = z0 + (i & 15);
                int c = volcano.index(x, z);
                if (c >= 0 && volcano.off[c] < snowless(volcano, x, z)) restored += thaw(chunk, volcano, c, pos.set(x, 0, z));
            }
        }
        return restored;
    }

    private static int lava(ServerLevel level, LevelChunk chunk, Volcano volcano, int c, BlockPos.MutableBlockPos pos) {
        int restored = 0;
        for (int y = volcano.bed[c] - 1; y <= volcano.bed[c]; y++) restored += firm(chunk, pos.setY(y), volcano);
        for (int y = volcano.bed[c] + 1; y <= Math.max(volcano.level[c], volcano.spill[c]); y++) {
            BlockState wanted = y <= volcano.level[c] ? LavaFalls.STILL : y == volcano.spill[c] ? LavaFalls.SPILL : LavaFalls.FALLING;
            if (chunk.getBlockState(pos.setY(y)) == wanted) continue;
            chunk.setBlockState(pos, wanted, Block.UPDATE_SKIP_ON_PLACE);
            if (y > volcano.level[c]) {
                chunk.getFluidTicks().schedule(new ScheduledTick<>(Fluids.FLOWING_LAVA, pos.immutable(), level.getGameTime(), level.nextSubTickCount()));
            }
            restored++;
        }
        return restored;
    }

    private static int firm(LevelChunk chunk, BlockPos.MutableBlockPos pos, Volcano volcano) {
        BlockState now = chunk.getBlockState(pos);
        if (WatercourseFeature.holds(now) && !(now.getBlock() instanceof FallingBlock) && !now.ignitedByLava()) return 0;
        chunk.setBlockState(pos, volcano.rock.at(pos.getX(), pos.getY(), pos.getZ(), 1, 0), Block.UPDATE_SKIP_ON_PLACE);
        return 1;
    }

    /** Closes the side of a column wherever lava stands beside its ground. */
    private static int hold(LevelChunk chunk, Volcano volcano, int c, BlockPos.MutableBlockPos pos) {
        int closed = 0;
        for (int[] side : CoralFalls.SIDES) {
            int n = volcano.beside(c, side);
            if (n < 0 || !volcano.wet(n)) continue;
            for (int y = volcano.bed[n] + 1; y <= (volcano.wet(c) ? Math.min(volcano.level[n], volcano.bed[c]) : volcano.level[n]); y++) closed += firm(chunk, pos.setY(y), volcano);
        }
        return closed;
    }

    /** Keeps a lake or the sea out of land that was cut down beside it. */
    private static int shore(ServerLevel level, LevelChunk chunk, Volcano volcano, int c, BlockPos.MutableBlockPos pos) {
        int closed = 0;
        for (int y = volcano.ground(c) + 1; y <= level.getSeaLevel() - 1; y++) {
            var fluid = chunk.getFluidState(pos.setY(y));
            if (fluid.isSource() || !chunk.getBlockState(pos).canBeReplaced()) continue;
            boolean beside = false;
            for (Direction side : Direction.Plane.HORIZONTAL) beside |= level.getFluidState(pos.relative(side)).is(FluidTags.WATER);
            if (!beside) continue;
            chunk.setBlockState(pos, volcano.rock.at(pos.getX(), y, pos.getZ(), volcano.heat[c], volcano.off[c]), Block.UPDATE_SKIP_ON_PLACE);
            closed++;
        }
        return closed;
    }

    /** How far from lava snow is gone at a place: it thins out in patches instead of ending at a line. */
    private static double snowless(Volcano volcano, int x, int z) {
        double patch = 7 * WatercourseBanks.noise(volcano.seed + 40, x / 9.0, z / 9.0) + 5 * WatercourseBanks.noise(volcano.seed + 41, x / 2.7, z / 2.7);
        return Math.max(5, SNOWLESS + patch);
    }

    /** Takes snow and ice off warm ground: it would melt there, and ice would leave water. */
    private static int thaw(LevelChunk chunk, Volcano volcano, int c, BlockPos.MutableBlockPos pos) {
        int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX() & 15, pos.getZ() & 15);
        int gone = 0;
        for (int y = top; y >= top - 3; y--) {
            BlockState now = chunk.getBlockState(pos.setY(y));
            if (now.is(Blocks.SNOW) || now.is(Blocks.POWDER_SNOW)) chunk.setBlockState(pos, AIR, Block.UPDATE_SKIP_ON_PLACE);
            else if (now.is(Blocks.ICE) || now.is(Blocks.SNOW_BLOCK)) chunk.setBlockState(pos, volcano.rock.at(pos.getX(), y, pos.getZ(), 1, 9), Block.UPDATE_SKIP_ON_PLACE);
            else continue;
            gone++;
        }
        return gone;
    }

    /** Closes lone springs around the lava, and lets what ran out of them dry up. */
    private static int springs(ServerLevel level, LevelChunk chunk, Volcano volcano, int c, BlockPos.MutableBlockPos pos) {
        int closed = 0;
        int x = pos.getX();
        int z = pos.getZ();
        int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
        for (int y = Math.max(volcano.bottom(), volcano.ground(c) - 24); y <= top; y++) {
            var section = chunk.getSection(chunk.getSectionIndex(y));
            if ((y & 15) == 0 && !section.maybeHas(state -> !state.getFluidState().isEmpty())) {
                y += 15;
                continue;
            }
            var fluid = chunk.getFluidState(pos.setY(y));
            if (fluid.isEmpty() || planned(volcano, c, y)) continue;
            if (!fluid.isSource()) {
                level.scheduleTick(pos.immutable(), fluid.getType(), 5);
                continue;
            }
            boolean alone = true;
            for (Direction side : Direction.values()) {
                var beside = level.getFluidState(pos.relative(side));
                alone &= beside.isEmpty() || !beside.isSource() || beside.is(FluidTags.LAVA) != fluid.is(FluidTags.LAVA);
            }
            if (!alone) continue;
            BlockState now = chunk.getBlockState(pos);
            chunk.setBlockState(pos, now.hasProperty(BlockStateProperties.WATERLOGGED) ? now.setValue(BlockStateProperties.WATERLOGGED, false)
                    : volcano.dark[c] ? volcano.rock.at(x, y, z, volcano.heat[c], 9) : Blocks.STONE.defaultBlockState(), Block.UPDATE_SKIP_ON_PLACE);
            closed++;
        }
        return closed;
    }

    /** Lets the game's own pools of lava near the ground cool to rock all around: trees stand close to them, and would burn. */
    private static int pools(ChunkAccess chunk, Volcano volcano) {
        int cooled = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        var sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            if (!sections[i].maybeHas(state -> state.getFluidState().is(FluidTags.LAVA))) continue;
            int bottom = chunk.getMinY() + (i << 4);
            for (int k = 0; k < 4096; k++) {
                if (!sections[i].getBlockState(k & 15, k >> 8, k >> 4 & 15).getFluidState().is(FluidTags.LAVA)) continue;
                pos.set(chunk.getPos().getMinBlockX() + (k & 15), bottom + (k >> 8), chunk.getPos().getMinBlockZ() + (k >> 4 & 15));
                int c = volcano.index(pos.getX(), pos.getZ());
                if (c < 0 || planned(volcano, c, pos.getY()) || pos.getY() < Math.min(volcano.natural[c], volcano.ground(c)) - POOLS) continue;
                chunk.setBlockState(pos, volcano.rock.cooled(pos.getX(), pos.getY(), pos.getZ(), 0), Block.UPDATE_SKIP_ON_PLACE);
                cooled++;
            }
        }
        return cooled;
    }

    /** Takes away what could catch fire near the lava: leaves of trees further out, and the wood of an old mine. */
    private static int fireproof(LevelChunk chunk, Volcano volcano, int x0, int z0) {
        int gone = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        var sections = chunk.getSections();
        int low = volcano.bottom() - 4;
        for (int i = Math.max(0, chunk.getSectionIndex(low)); i < sections.length; i++) {
            if (!sections[i].maybeHas(BlockState::ignitedByLava)) continue;
            int bottom = chunk.getMinY() + (i << 4);
            for (int k = 0; k < 4096; k++) {
                BlockState now = sections[i].getBlockState(k & 15, k >> 8, k >> 4 & 15);
                int c = volcano.index(x0 + (k & 15), z0 + (k >> 4 & 15));
                if (c < 0 || volcano.off[c] > FIREPROOF || !now.ignitedByLava() || now.hasBlockEntity()) continue;
                pos.set(x0 + (k & 15), bottom + (k >> 8), z0 + (k >> 4 & 15));
                boolean inside = pos.getY() <= volcano.ground(c);
                chunk.setBlockState(pos, inside && now.isSolidRender() ? volcano.rock.at(pos.getX(), pos.getY(), pos.getZ(), 1, 9) : AIR, Block.UPDATE_SKIP_ON_PLACE);
                gone++;
            }
        }
        return gone;
    }

    // --- for the audit ---

    /** Blocks beside a lava block that it could run into. */
    static List<Direction> open(ServerLevel level, BlockPos pos) {
        List<Direction> open = new ArrayList<>();
        for (Direction side : Direction.values()) {
            if (side == Direction.UP) continue;
            BlockState state = level.getBlockState(pos.relative(side));
            if (state.getFluidState().isEmpty() && state.canBeReplaced(Fluids.LAVA)) open.add(side);
        }
        return open;
    }
}
