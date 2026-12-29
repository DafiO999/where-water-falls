package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Puts {@link SulfurSprings} into the land, each chunk its own share: the ground and its colours, the water, vents and
 * geysers, and what little grows there.
 */
final class SulfurSpringCarver {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final BlockState SPILL = Fluids.FLOWING_WATER.getFlowing(7, false).createLegacyBlock();
    private static final BlockState SHEET = Fluids.FLOWING_WATER.getFlowing(6, false).createLegacyBlock();
    private static final long FADE_SALT = 60;
    private static final long PLANT_SALT = 62;
    private static final long SPIKE_SALT = 63;
    private static final long BOIL_SALT = 64;
    /** How deep the colours reach into the ground. */
    private static final int CRUST = 3;
    private static final int FAR_SIDE = 2;
    /** The game's own sulfur caves, whose water is green. */
    private static final ResourceKey<Biome> CAVES = ResourceKey.create(Registries.BIOME, Identifier.withDefaultNamespace("sulfur_caves"));

    /** Which columns of a chunk waiting for its features were made ahead of time, one bit for each. */
    private static final WaterfallPlatform.Attachment<List<Long>> AHEAD =
            WaterfallPlatform.attachment("sulfur_ahead", Codec.LONG.listOf());
    /** Marks a chunk to be checked once it and those around it are complete. */
    private static final WaterfallPlatform.Attachment<Boolean> REPAIR =
            WaterfallPlatform.attachment("sulfur_repair", Codec.BOOL);

    private SulfurSpringCarver() {}

    /** Whether any part of a spring was made in a chunk. */
    static boolean begun(ChunkAccess chunk) {
        return AHEAD.get(chunk) != null || REPAIR.get(chunk) != null;
    }

    /** Works out what the repair of a chunk will ask for. */
    static void plan(ServerLevel level, ChunkPos chunk) {
        near(level, chunk);
    }

    private static List<SulfurSpring> near(ServerLevel level, ChunkPos chunk) {
        int x = chunk.getMinBlockX();
        int z = chunk.getMinBlockZ();
        return SulfurSprings.of(level).touching(x - 16, z - 16, x + 31, z + 31);
    }

    static void register() {
        LoadedChunks.whenSurrounded(REPAIR, SulfurSpringCarver::restore);
    }

    /**
     * Makes a chunk's share of the springs that reach into it, and before it what lies within reach of its trees in the
     * chunks around it, so that everything grows on finished land.
     */
    static boolean place(WorldGenLevel level, ChunkPos chunk) {
        List<SulfurSpring> found = near(level.getLevel(), chunk);
        if (found.isEmpty()) return false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0) make(level, found, chunk.x() + dx, chunk.z() + dz, dx, dz);
        }
        if (!make(level, found, chunk.x(), chunk.z(), 0, 0)) return false;
        ChunkAccess access = level.getChunk(chunk.x(), chunk.z());
        REPAIR.set(access, true);
        for (SulfurSpring spring : found) {
            dress(level, spring, chunk.getMinBlockX(), chunk.getMinBlockZ());
            tell(access, spring, chunk);
        }
        return true;
    }

    private static boolean make(WorldGenLevel level, List<SulfurSpring> springs, int cx, int cz, int dx, int dz) {
        ChunkAccess access = level.getChunk(cx, cz);
        boolean own = dx == 0 && dz == 0;
        Era era = Era.of(level.getLevel());
        if (!own && (access.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES) || era.strange(access))) return false;
        long[] done = AHEAD.getOrElse(access, List.of(0L, 0L, 0L, 0L)).stream().mapToLong(Long::longValue).toArray();
        boolean made = false;
        for (SulfurSpring spring : springs) {
            for (int x = dx < 0 ? FAR_SIDE : 0; x < (dx > 0 ? 16 - FAR_SIDE : 16); x++) {
                for (int z = dz < 0 ? FAR_SIDE : 0; z < (dz > 0 ? 16 - FAR_SIDE : 16); z++) {
                    int c = spring.index((cx << 4) + x, (cz << 4) + z);
                    if (c < 0 || !spring.touched(c)) continue;
                    made = true;
                    int column = x << 4 | z;
                    long bit = 1L << (column & 63);
                    if ((done[column >> 6] & bit) != 0) continue;
                    done[column >> 6] |= bit;
                    column(level, spring, c);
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

    /** What belongs at a height over the ground of a column. */
    private static BlockState over(SulfurSpring spring, int c, int y) {
        if (spring.wet(c) && y <= spring.level[c]) return WATER;
        if (spring.spill[c] != SulfurSpring.NONE && y <= spring.spill[c]) return y == spring.spill[c] ? SPILL : FALLING;
        if (spring.film[c] == SulfurSpring.RIM && y == spring.low[c] + 1) return SPILL;
        return spring.film[c] == SulfurSpring.SHEET && y == spring.level[c] + 1 ? SHEET : AIR;
    }

    private static boolean runs(BlockState state) {
        return state == SPILL || state == FALLING || state == SHEET;
    }

    /** The lowest ground beside a column, its own included. */
    private static int foot(SulfurSpring spring, int c, int own) {
        int foot = own;
        for (int[] side : CoralFalls.SIDES) {
            int n = spring.beside(c, side);
            if (n >= 0) foot = Math.min(foot, spring.ground(n));
        }
        return foot;
    }

    private static void column(WorldGenLevel level, SulfurSpring spring, int c) {
        int x = spring.x(c);
        int z = spring.z(c);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
        BlockState surface = level.getBlockState(pos.setY(top));
        boolean wet = spring.wet(c);
        int to = wet ? spring.bed[c] : Math.max(spring.low[c], Math.min(top, spring.high[c]));
        int water = spring.top(c);
        for (int y = Math.max(top, water); y > to; y--) {
            // What the plan doesn't know of may stand in the rock beside.
            if (y <= top) for (int[] side : CoralFalls.SIDES) stop(level, spring, new BlockPos(x + side[0], y, z + side[1]));
            BlockState wanted = over(spring, c, y);
            if (level.getBlockState(pos.setY(y)) != wanted) level.setBlock(pos, wanted, Block.UPDATE_CLIENTS);
            if (runs(wanted)) level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }
        ground(level, spring, c, pos, top, to, surface);
        if (spring.geysers.contains(c)) vent(level, pos.setY(to), true);
        else if (spring.vents.contains(c)) vent(level, pos.setY(to), false);
    }

    /** Lays the coloured crust, and fills what was raised. */
    private static void ground(WorldGenLevel level, SulfurSpring spring, int c, BlockPos.MutableBlockPos pos, int top, int to, BlockState surface) {
        boolean ours = spring.wet(c) || spring.of[c] != -1;
        BlockState rock = crust(spring, c);
        int foot = Math.min(to, foot(spring, c, to));
        if (rock == null && !ours && to == top) return;
        int from = Math.max(to - 40, Math.min(foot - CRUST + 1, top + 1));
        for (int y = Math.min(from, to); y <= to; y++) {
            BlockState now = level.getBlockState(pos.setY(y));
            boolean gone = now.isAir() || !now.getFluidState().isEmpty() || now.canBeReplaced();
            // Holes far below the ground stay what they are; ore and whatever was built stay too.
            if (!gone && !plain(now) && !(now.getBlock() instanceof FallingBlock)) continue;
            BlockState laid;
            if (rock != null) laid = rock;
            else if (y == to) laid = soft(surface) ? surface : spring.look.gray.defaultBlockState();
            else if (y > to - CRUST && Waterscape.isSoil(surface)) laid = Blocks.DIRT.defaultBlockState();
            else if (gone || y > top) laid = spring.look.gray.defaultBlockState();
            else continue;
            if (now != laid) level.setBlock(pos, laid, Block.UPDATE_CLIENTS);
        }
    }

    /**
     * What the ground of a column is covered with, or null for what lies there: the rock of its ring, and further out loose
     * ground and patches of the last ring that get fewer.
     */
    static BlockState crust(SulfurSpring spring, int c) {
        SulfurSpringRock look = spring.look;
        double stain = spring.stain[c];
        BlockState rock = look.rock(spring.of[c] == -1 ? stain : Math.min(stain, look.ends[1] - 0.01));
        if (rock != null || stain >= SulfurSpringRock.LAST) return rock;
        double out = (stain - look.ends[3]) / (SulfurSpringRock.LAST - look.ends[3]);
        double patch = spring.noise(FADE_SALT, c, 4.4) + 0.35 * spring.noise(FADE_SALT + 1, c, 2.1);
        if (patch > 0.15 + 0.75 * out) return look.gray.defaultBlockState();
        return patch < 0.28 - 0.95 * out ? look.loose.defaultBlockState() : null;
    }

    /** Puts what the gas comes from into the bed of a pool, or over magma, where it erupts now and then. */
    private static void vent(WorldGenLevel level, BlockPos.MutableBlockPos pos, boolean geyser) {
        if (SulfurSpringRock.KNOWN) {
            level.setBlock(pos, SulfurFalls.gas(geyser), Block.UPDATE_CLIENTS);
            pos.move(0, -1, 0);
        }
        if (geyser) level.setBlock(pos, Blocks.MAGMA_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
    }

    /** Closes water or lava off that stands beside a place that is being opened and is none of the plan's. */
    private static void stop(WorldGenLevel level, SulfurSpring spring, BlockPos pos) {
        if (level.getFluidState(pos).isEmpty()) return;
        int c = spring.index(pos.getX(), pos.getZ());
        if (c >= 0 && pos.getY() > spring.ground(c) && pos.getY() <= spring.top(c)) return;
        level.setBlock(pos, spring.look.gray.defaultBlockState(), Block.UPDATE_CLIENTS);
    }

    /** Ground that rock may take the place of: never ore, and nothing built. */
    private static boolean plain(BlockState state) {
        return Waterscape.isBandable(state) || soft(state) || state.is(BlockTags.TERRACOTTA) || state.is(Blocks.SANDSTONE)
                || state.is(Blocks.RED_SANDSTONE) || state.is(Blocks.CALCITE) || state.canBeReplaced();
    }

    private static boolean soft(BlockState state) {
        return Waterscape.isSoil(state) || state.is(BlockTags.SAND) || state.is(Blocks.GRAVEL);
    }

    // --- what grows and rises there ---

    private static int roll(long seed, int x, int z, int most) {
        return (int) ((WatercoursePlanner.mix(seed, x, z) >>> 1) % most);
    }

    /** Small spikes of sulfur in groups by the hottest water, and dry plants where the ground has cooled down. */
    private static void dress(WorldGenLevel level, SulfurSpring spring, int x0, int z0) {
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                int c = spring.index(x, z);
                if (c < 0 || spring.wet(c) || spring.film[c] != 0 || !spring.touched(c)) continue;
                int ground = Math.max(spring.low[c], Math.min(level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1, spring.high[c]));
                BlockPos pos = new BlockPos(x, ground + 1, z);
                if (!level.getBlockState(pos).isAir() || !WatercourseFeature.holds(level.getBlockState(pos.below()))) continue;
                int ring = spring.look.ring(spring.stain[c]);
                int roll = roll(spring.seed + PLANT_SALT, x, z, 100);
                if (ring == 0) {
                    if (SulfurSpringRock.KNOWN && spring.off[c] > 1.2F && spring.noise(SPIKE_SALT, c, 3.6) > 0.5 && roll < 45) {
                        level.setBlock(pos, SulfurFalls.point(), Block.UPDATE_CLIENTS);
                    }
                } else if (ring >= 3 && roll < (ring == 3 ? 2 : 5)) {
                    BlockState bush = Blocks.DEAD_BUSH.defaultBlockState();
                    if (bush.canSurvive(level, pos)) level.setBlock(pos, bush, Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    /** Notes which water of a chunk is hot, where it boils, and where it falls. */
    private static void tell(ChunkAccess access, SulfurSpring spring, ChunkPos chunk) {
        List<BlockPos> hot = new ArrayList<>();
        List<Long> boils = new ArrayList<>();
        List<HotSprings.Geyser> geysers = new ArrayList<>();
        List<WaterfallEffects.Impact> impacts = new ArrayList<>();
        for (int x = chunk.getMinBlockX(); x < chunk.getMinBlockX() + 16; x++) {
            for (int z = chunk.getMinBlockZ(); z < chunk.getMinBlockZ() + 16; z++) {
                int c = spring.index(x, z);
                if (c < 0 || !spring.wet(c)) continue;
                BlockPos pos = new BlockPos(x, spring.level[c], z);
                hot.add(pos);
                if (spring.of[c] < 0) {
                    // The game's own geysers are the blocks below.
                    if (!SulfurSpringRock.KNOWN) geysers.add(new HotSprings.Geyser(pos, 4 + roll(spring.seed, x, z, 4)));
                    continue;
                }
                if (spring.noise(BOIL_SALT, c, 2.6) > 0.3 + 0.35 * spring.pools.get(spring.of[c]).cool()) boils.add(pos.asLong());
                int drop = spring.spill[c] == SulfurSpring.NONE ? 0 : spring.spill[c] - spring.level[c];
                if (drop >= 3 && impacts.stream().noneMatch(other -> other.base().closerThan(pos, 7))) {
                    impacts.add(new WaterfallEffects.Impact(pos.above(), 2, drop, way(spring)));
                }
            }
        }
        if (hot.isEmpty()) return;
        HotSpringEffects.add(access, hot, geysers);
        SulfurSpringEffects.add(access, boils);
        if (!impacts.isEmpty()) WaterfallEffects.addImpacts(access, impacts);
    }

    private static Direction way(SulfurSpring spring) {
        double cos = Math.cos(spring.site.way());
        double sin = Math.sin(spring.site.way());
        return Math.abs(cos) > Math.abs(sin) ? cos > 0 ? Direction.EAST : Direction.WEST : sin > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    // --- once the land is complete ---

    /** Puts back what features of the chunks around changed at the water, and returns how many blocks that took. */
    static int restore(ServerLevel level, LevelChunk chunk) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        int restored = 0;
        for (SulfurSpring spring : SulfurSprings.of(level).touching(x0, z0, x0 + 15, z0 + 15)) {
            int[] from = new int[256];
            Arrays.fill(from, WatercourseTrees.SKIP);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < 256; i++) {
                int c = spring.index(x0 + (i >> 4), z0 + (i & 15));
                if (c < 0 || !spring.changed(c)) continue;
                pos.set(x0 + (i >> 4), 0, z0 + (i & 15));
                boolean wet = spring.wet(c) || spring.film[c] == SulfurSpring.RIM;
                int ground = spring.ground(c);
                from[i] = wet ? spring.top(c) + 1 : foot(spring, c, ground);
                restored += hold(chunk, spring, c, pos);
                if (!wet) continue;
                for (int y = ground - 1; y <= ground; y++) restored += firm(chunk, pos.setY(y), spring, c);
                for (int y = ground + 1; y <= spring.top(c); y++) {
                    BlockState wanted = over(spring, c, y);
                    if (chunk.getBlockState(pos.setY(y)) == wanted) continue;
                    chunk.setBlockState(pos, wanted, Block.UPDATE_SKIP_ON_PLACE);
                    if (runs(wanted)) {
                        chunk.getFluidTicks().schedule(new ScheduledTick<>(Fluids.FLOWING_WATER, pos.immutable(), level.getGameTime(), level.nextSubTickCount()));
                    }
                    restored++;
                }
            }
            restored += WatercourseTrees.tidy(level, chunk, from);
            for (int i = 0; i < 256; i++) {
                int c = spring.index(x0 + (i >> 4), z0 + (i & 15));
                if (c >= 0 && lip(spring, c)) LipSlabs.lay(level, chunk, i >> 4, i & 15, spring.bed[c], spring.level[c] + 1);
            }
            tint(level, chunk, spring);
        }
        return restored;
    }

    /** Whether water runs over the edge of a column and falls more than two blocks, so that its edge may be made thin. */
    private static boolean lip(SulfurSpring spring, int c) {
        if (!spring.wet(c) || spring.of[c] < 0) return false;
        boolean falls = false;
        for (int[] side : CoralFalls.SIDES) {
            int n = spring.beside(c, side);
            if (!spring.wet(n) || spring.level[n] >= spring.level[c]) continue;
            // A slab with water in it right over the water below would make what runs between them still.
            if (spring.level[c] - spring.level[n] < 3) return false;
            falls = true;
        }
        return falls;
    }

    private static int firm(LevelChunk chunk, BlockPos.MutableBlockPos pos, SulfurSpring spring, int c) {
        if (WatercourseFeature.holds(chunk.getBlockState(pos)) || LipSlabs.wet(chunk.getBlockState(pos))) return 0;
        BlockState rock = crust(spring, c);
        chunk.setBlockState(pos, rock == null ? spring.look.gray.defaultBlockState() : rock, Block.UPDATE_SKIP_ON_PLACE);
        return 1;
    }

    /** Closes the side of a column wherever water beside it would run out. */
    private static int hold(LevelChunk chunk, SulfurSpring spring, int c, BlockPos.MutableBlockPos pos) {
        int closed = 0;
        for (int[] side : CoralFalls.SIDES) {
            int n = spring.beside(c, side);
            if (n < 0 || !spring.wet(n) && spring.film[n] != SulfurSpring.RIM) continue;
            int to = spring.wet(n) ? spring.level[n] : spring.low[n] + 1;
            for (int y = spring.ground(n) + 1; y <= Math.min(to, spring.ground(c)); y++) closed += firm(chunk, pos.setY(y), spring, c);
        }
        return closed;
    }

    /**
     * Gives the pools the green water of the game's sulfur caves, and the land around them nothing of it. Before Minecraft 26.2
     * they get the pale blue water of cherry groves instead.
     */
    private static void tint(ServerLevel level, LevelChunk chunk, SulfurSpring spring) {
        var biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        Holder<Biome> caves = biomes.get(CAVES).or(() -> biomes.get(Biomes.CHERRY_GROVE)).orElse(null);
        if (caves == null) return;
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        // The heights between which a square of four by four blocks has water in it or near it: the game blurs the edges of
        // biomes by two blocks and mixes the colors of two more, and the pools shouldn't turn blue there.
        int[] from = new int[16];
        int[] to = new int[16];
        boolean any = false;
        for (int i = 0; i < 16; i++) {
            from[i] = Integer.MAX_VALUE;
            to[i] = Integer.MIN_VALUE;
            for (int k = 0; k < 144; k++) {
                int c = spring.index(x0 + 4 * (i >> 2) + k / 12 - 4, z0 + 4 * (i & 3) + k % 12 - 4);
                if (c < 0 || !spring.wet(c) && spring.film[c] == 0) continue;
                from[i] = Math.min(from[i], spring.ground(c));
                to[i] = Math.max(to[i], spring.top(c));
            }
            any |= to[i] != Integer.MIN_VALUE;
        }
        if (!any) return;
        WaterTint.fill(level, chunk, (x, y, z) -> {
            int i = x & 12 | (z & 12) >> 2;
            return to[i] != Integer.MIN_VALUE && y + 5 >= from[i] && y <= to[i] + 2 ? caves : null;
        });
    }
}
