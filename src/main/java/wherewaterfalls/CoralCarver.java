package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.ScheduledTick;

import java.util.Arrays;
import java.util.List;

/**
 * Puts {@link CoralFalls} into the land, each chunk its own share: the ground, the rock of an old reef where it shows, the
 * water, the reef in it, and a few plants along the shore.
 */
final class CoralCarver {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final BlockState SPILL = Fluids.FLOWING_WATER.getFlowing(7, false).createLegacyBlock();
    private static final long BEACH_SALT = 60;
    private static final long PLANT_SALT = 61;
    private static final long VINE_SALT = 62;
    /** How deep soil and sand lie on ground that was cut or built up. */
    private static final int SOIL = 3;
    /** How much of the far side of a neighbouring chunk is left to it. */
    private static final int FAR_SIDE = 2;
    /** How far below its surface the sea of a lagoon has the colour of a warm one. */
    private static final int TINTED = 12;

    /** Which columns of a chunk waiting for its features were made ahead of time, one bit for each. */
    private static final WaterfallPlatform.Attachment<List<Long>> AHEAD =
            WaterfallPlatform.attachment("coral_ahead", Codec.LONG.listOf());
    /** Marks a chunk to be checked once it and those around it are complete. */
    private static final WaterfallPlatform.Attachment<Boolean> REPAIR =
            WaterfallPlatform.attachment("coral_repair", Codec.BOOL);

    private CoralCarver() {}

    /** Whether any part of a lagoon was made in a chunk. */
    static boolean begun(ChunkAccess chunk) {
        return AHEAD.get(chunk) != null || REPAIR.get(chunk) != null;
    }

    /** Works out what the repair of a chunk will ask for. */
    static void plan(ServerLevel level, ChunkPos chunk) {
        near(level, chunk);
    }

    private static List<CoralLagoon> near(ServerLevel level, ChunkPos chunk) {
        int x = chunk.getMinBlockX();
        int z = chunk.getMinBlockZ();
        return CoralFalls.of(level).touching(x - 16, z - 16, x + 31, z + 31);
    }

    static void register() {
        LoadedChunks.whenSurrounded(REPAIR, CoralCarver::restore);
    }

    /**
     * Makes a chunk's share of the lagoons that reach into it, and before it what lies within reach of its trees in the
     * chunks around it, so that everything grows on finished land.
     */
    static boolean place(WorldGenLevel level, ChunkPos chunk) {
        List<CoralLagoon> found = near(level.getLevel(), chunk);
        if (found.isEmpty()) return false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0) make(level, found, chunk.x() + dx, chunk.z() + dz, dx, dz);
        }
        if (!make(level, found, chunk.x(), chunk.z(), 0, 0)) return false;
        ChunkAccess access = level.getChunk(chunk.x(), chunk.z());
        REPAIR.set(access, true);
        for (CoralLagoon lagoon : found) {
            dress(level, lagoon, chunk.getMinBlockX(), chunk.getMinBlockZ());
            var impact = lagoon.impact;
            if (impact != null && impact.base().getX() >> 4 == chunk.x() && impact.base().getZ() >> 4 == chunk.z()) {
                WaterfallEffects.addImpacts(access, List.of(impact));
            }
        }
        return true;
    }

    private static boolean make(WorldGenLevel level, List<CoralLagoon> lagoons, int cx, int cz, int dx, int dz) {
        ChunkAccess access = level.getChunk(cx, cz);
        boolean own = dx == 0 && dz == 0;
        Era era = Era.of(level.getLevel());
        if (!own && (access.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES) || era.strange(access))) return false;
        long[] done = AHEAD.getOrElse(access, List.of(0L, 0L, 0L, 0L)).stream().mapToLong(Long::longValue).toArray();
        boolean made = false;
        for (CoralLagoon lagoon : lagoons) {
            for (int x = dx < 0 ? FAR_SIDE : 0; x < (dx > 0 ? 16 - FAR_SIDE : 16); x++) {
                for (int z = dz < 0 ? FAR_SIDE : 0; z < (dz > 0 ? 16 - FAR_SIDE : 16); z++) {
                    int c = lagoon.index((cx << 4) + x, (cz << 4) + z);
                    if (c < 0 || !touched(lagoon, c)) continue;
                    made = true;
                    int column = x << 4 | z;
                    long bit = 1L << (column & 63);
                    if ((done[column >> 6] & bit) != 0) continue;
                    done[column >> 6] |= bit;
                    column(level, lagoon, c, (cx << 4) + x, (cz << 4) + z);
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
    static boolean touched(CoralLagoon lagoon, int c) {
        return lagoon.changed(c) || lagoon.off[c] < 1.5F;
    }

    /** The lowest ground beside a column, its own included. */
    private static int foot(CoralLagoon lagoon, int c, int own) {
        int foot = own;
        for (int[] side : CoralFalls.SIDES) {
            int n = lagoon.beside(c, side);
            if (n >= 0) foot = Math.min(foot, lagoon.ground(n));
        }
        return foot;
    }

    /** Whether the lagoon's own water, or that of the sea, belongs at a place. */
    private static boolean planned(CoralLagoon lagoon, int c, int y) {
        if (c < 0) return false;
        if (lagoon.wet(c)) return y > lagoon.bed[c] && y <= Math.max(lagoon.level[c], lagoon.spill[c]);
        return lagoon.open(c) && y <= lagoon.sea;
    }

    // --- one column ---

    private static void column(WorldGenLevel level, CoralLagoon lagoon, int c, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
        BlockState surface = level.getBlockState(pos.setY(top));
        boolean wet = lagoon.wet(c);
        boolean open = lagoon.open(c);
        int to = wet ? lagoon.bed[c] : Math.max(lagoon.low[c], Math.min(top, lagoon.high[c]));
        int foot = foot(lagoon, c, to);
        boolean holding = !wet && lagoon.off[c] < 1.5F;
        for (int y = Math.max(top, wet ? lagoon.level[c] : 0); y > to; y--) {
            // What the plan doesn't know of may stand in the rock beside.
            for (int[] side : CoralFalls.SIDES) stop(level, lagoon, x + side[0], y, z + side[1]);
            boolean under = wet ? y <= lagoon.level[c] : open && y <= lagoon.sea;
            BlockState now = level.getBlockState(pos.setY(y));
            if (under ? !now.is(Blocks.WATER) || !now.getFluidState().isSource() : !now.isAir()) level.setBlock(pos, under ? WATER : AIR, Block.UPDATE_CLIENTS);
        }
        if (open && !wet) {
            // Air beside the lagoon at the height of the sea would drain it.
            for (int y = lagoon.sea; y > Math.max(top, to); y--) if (level.getBlockState(pos.setY(y)).isAir()) level.setBlock(pos, WATER, Block.UPDATE_CLIENTS);
        }
        CoralRock look = lagoon.look;
        if (wet || open) {
            boolean steep = to - foot >= 2;
            for (int y = Math.min(top + 1, to - 3); y <= to; y++) {
                BlockState now = level.getBlockState(pos.setY(y));
                boolean firm = WatercourseFeature.holds(now) && !(now.getBlock() instanceof FallingBlock);
                if (lagoon.level[c] > lagoon.sea) {
                    if (y == to && to - foot < 2) {
                        BlockState bed = WatercourseBeds.bed(level, pos, lagoon.theme, true);
                        level.setBlock(pos, bed, Block.UPDATE_CLIENTS);
                    } else if (!firm || to - foot >= 2) level.setBlock(pos, look.rock(x, y, z), Block.UPDATE_CLIENTS);
                    continue;
                }
                if (y == to && !steep) level.setBlock(pos, look.sand.defaultBlockState(), Block.UPDATE_CLIENTS);
                else if (steep || !firm || y > top) level.setBlock(pos, steep ? look.under(x, y, z) : look.sandstone.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            // The face a fall runs down, all the way to what it lands on.
            for (int y = to - 4; wet && y >= foot - 1; y--) if (plain(level.getBlockState(pos.setY(y)))) level.setBlock(pos, look.rock(x, y, z), Block.UPDATE_CLIENTS);
            grow(level, lagoon, c, pos, to);
        } else dry(level, lagoon, c, pos, top, to, foot, holding, surface);
        if (lagoon.spill[c] == CoralLagoon.NONE) return;
        for (int y = lagoon.level[c] + 1; y <= lagoon.spill[c]; y++) {
            level.setBlock(pos.setY(y), y == lagoon.spill[c] ? SPILL : FALLING, Block.UPDATE_CLIENTS);
            level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }
    }

    /** Ground that stays dry: rock where its side shows, sand near the water where it is low, and else what lay there before. */
    private static void dry(WorldGenLevel level, CoralLagoon lagoon, int c, BlockPos.MutableBlockPos pos, int top, int to, int foot, boolean holding,
                            BlockState surface) {
        int x = pos.getX();
        int z = pos.getZ();
        CoralRock look = lagoon.look;
        double uneven = WatercourseBanks.noise(lagoon.seed + BEACH_SALT, x / 5.0, z / 5.0);
        // Further out the rock of the reef goes over into that of the land.
        double fades = Math.min(lagoon.off[c], lagoon.shore[c]) / CoralLagoon.AROUND + 0.4 * WatercourseBanks.noise(lagoon.seed + BEACH_SALT + 1, x / 6.0, z / 6.0);
        // Bare rock comes through in broad patches near the water.
        boolean bare = to - foot >= 1 && fades < 0.5
                && WatercourseBanks.noise(lagoon.seed + BEACH_SALT + 2, x / 7.0, z / 7.0) > 0.35 - 0.2 * (to - foot);
        boolean face = to - foot >= 3 || bare;
        boolean beach = lagoon.bar[c] || !face && lagoon.shore[c] < 4.2 + 2.6 * uneven && to <= lagoon.sea + 2 + (int) Math.round(uneven);
        if (to == top && !holding && !face && !beach) return;
        boolean own = fades < 0.72;
        int from = Math.min(Math.min(foot, to) - 2, to > top ? top + 1 : to);
        for (int y = Math.max(from, to - 40); y <= to; y++) {
            BlockState now = level.getBlockState(pos.setY(y));
            boolean gone = now.isAir() || !now.getFluidState().isEmpty() || now.canBeReplaced();
            if (!gone && !plain(now)) continue;
            if (gone && y <= top && !holding && !face && y < to - 1) continue;
            BlockState laid;
            if (beach && y > to - SOIL) laid = (y == to - SOIL + 1 ? look.sandstone : look.sand).defaultBlockState();
            else if (face || holding && y < to || lagoon.bar[c]) laid = lagoon.bar[c] ? look.under(x, y, z) : own ? rock(lagoon, x, y, z) : stone(now, surface);
            else if (y == to) laid = cover(lagoon, surface, x, y, z);
            else if (y > to - SOIL && soft(surface)) laid = surface.is(BlockTags.SAND) ? look.sandstone.defaultBlockState() : Blocks.DIRT.defaultBlockState();
            else if (gone || y > top) laid = own ? rock(lagoon, x, y, z) : stone(now, surface);
            else continue;
            level.setBlock(pos, laid, Block.UPDATE_CLIENTS);
        }
    }

    /** The top of ground: what grew there before, but for bare rock with moss on it right beside running water. */
    private static BlockState cover(CoralLagoon lagoon, BlockState surface, int x, int y, int z) {
        if (soft(surface) && !surface.is(BlockTags.SAND)) return surface.is(Blocks.DIRT) ? Blocks.GRASS_BLOCK.defaultBlockState() : surface;
        return surface.is(BlockTags.SAND) ? surface : rock(lagoon, x, y, z);
    }

    private static BlockState rock(CoralLagoon lagoon, int x, int y, int z) {
        CoralRock look = lagoon.look;
        if (look.green) {
            int c = lagoon.index(x, z);
            double damp = c < 0 ? 0 : Math.clamp(1 - lagoon.fall[c] / 15, 0, 1);
            double patch = 0.6 * WatercourseBanks.noise(lagoon.seed + 70, x / 4.0, y / 3.4, z / 4.0) + 0.4 * WatercourseBanks.noise(lagoon.seed + 71, x / 2.0, y / 2.2, z / 2.0);
            if (y > lagoon.sea && patch + 0.4 * damp > 0.52) return (patch > 0.36 ? Blocks.MOSS_BLOCK : Blocks.MOSSY_COBBLESTONE).defaultBlockState();
        }
        return look.rock(x, y, z);
    }

    /** Closes water or lava off that stands beside a place that is being opened and is none of the plan's. */
    private static void stop(WorldGenLevel level, CoralLagoon lagoon, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        if (planned(lagoon, lagoon.index(x, z), y) || level.getFluidState(pos).isEmpty()) return;
        if (y <= lagoon.sea && level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) <= y) return;
        level.setBlock(pos, lagoon.look.rock(x, y, z), Block.UPDATE_CLIENTS);
    }

    /** Puts the reef on the floor of a column. */
    private static void grow(WorldGenLevel level, CoralLagoon lagoon, int c, BlockPos.MutableBlockPos pos, int floor) {
        for (int y = floor; y <= lagoon.sea; y++) {
            byte code = lagoon.reef.get(CoralLagoon.key(c, y));
            if (code != 0 && (y > floor || CoralReef.rock(code))) level.setBlock(pos.setY(y), CoralReef.state(code), Block.UPDATE_CLIENTS);
        }
    }

    /** Ground that rock may take the place of: never ore, and nothing built. */
    private static boolean plain(BlockState state) {
        return Waterscape.isBandable(state) || Waterscape.isSoil(state) || state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA)
                || state.is(Blocks.SANDSTONE) || state.is(Blocks.RED_SANDSTONE) || state.is(Blocks.GRAVEL) || state.is(Blocks.CALCITE)
                || state.canBeReplaced();
    }

    private static boolean soft(BlockState state) {
        return Waterscape.isSoil(state) || state.is(BlockTags.SAND) || state.is(Blocks.GRAVEL);
    }

    /** The land's own rock at a place that shows or is filled. */
    private static BlockState stone(BlockState now, BlockState surface) {
        if (Waterscape.isBandable(now) || now.is(BlockTags.TERRACOTTA) || now.is(Blocks.SANDSTONE) || now.is(Blocks.RED_SANDSTONE)) return now;
        return (surface.is(Blocks.RED_SAND) ? Blocks.RED_SANDSTONE : surface.is(Blocks.SAND) ? Blocks.SANDSTONE : Blocks.STONE).defaultBlockState();
    }

    // --- what grows along the shore ---

    private static void dress(WorldGenLevel level, CoralLagoon lagoon, int x0, int z0) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                int c = lagoon.index(x, z);
                if (c < 0 || lagoon.wet(c) || lagoon.open(c) || !touched(lagoon, c) || lagoon.off[c] > 9) continue;
                int ground = Math.max(lagoon.low[c], Math.min(level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1, lagoon.high[c]));
                if (!level.getBlockState(pos.set(x, ground + 1, z)).isAir() || !WatercourseFeature.holds(level.getBlockState(pos.setY(ground)))) continue;
                plant(level, lagoon, c, new BlockPos(x, ground + 1, z));
                if (lagoon.look.green) vines(level, lagoon, c, x, z, ground);
            }
        }
    }

    private static int roll(long seed, int x, int z, int most) {
        return (int) ((WatercoursePlanner.mix(seed, x, z) >>> 1) % most);
    }

    /** Small plants in groups: green ones on earth, dry ones on sand, cane at the water, and old fans of coral on rock. */
    private static void plant(WorldGenLevel level, CoralLagoon lagoon, int c, BlockPos pos) {
        int x = pos.getX();
        int z = pos.getZ();
        double thick = WatercourseBanks.noise(lagoon.seed + PLANT_SALT, x / 4.6, z / 4.6);
        int roll = roll(lagoon.seed + PLANT_SALT, x, z, 100);
        BlockState ground = level.getBlockState(pos.below());
        boolean soil = Waterscape.isSoil(ground);
        boolean sand = ground.is(BlockTags.SAND);
        if ((soil || sand) && !lagoon.bar[c] && lagoon.off[c] < 1.2F && thick > 0.3 && roll < 55) {
            BlockState cane = Blocks.SUGAR_CANE.defaultBlockState();
            int tall = 1 + roll(lagoon.seed + PLANT_SALT + 1, x, z, 3);
            for (int up = 0; up < tall && level.getBlockState(pos.above(up)).isAir() && cane.canSurvive(level, pos.above(up)); up++) {
                level.setBlock(pos.above(up), cane, Block.UPDATE_CLIENTS);
            }
        } else if (soil && thick > -0.1 && roll < (lagoon.look.dry ? 16 : 34)) {
            set(level, pos, roll % 5 == 0 ? Blocks.FERN : Blocks.SHORT_GRASS);
        } else if (sand && !lagoon.bar[c] && lagoon.look.dry && roll < 5) {
            set(level, pos, roll < 3 ? Blocks.SHORT_DRY_GRASS : Blocks.DEAD_BUSH);
        } else if (!soil && !sand && pos.getY() <= lagoon.sea + 4 && roll < 9) {
            BlockState fan = (roll < 5 ? Blocks.DEAD_TUBE_CORAL_FAN : Blocks.DEAD_HORN_CORAL_FAN).defaultBlockState();
            if (fan.canSurvive(level, pos)) level.setBlock(pos, fan.setValue(BlockStateProperties.WATERLOGGED, false), Block.UPDATE_CLIENTS);
        } else if (lagoon.look.green && !soil && !sand && thick > 0 && roll < 30) set(level, pos, Blocks.MOSS_CARPET);
    }

    private static void set(WorldGenLevel level, BlockPos pos, Block plant) {
        if (plant.defaultBlockState().canSurvive(level, pos)) level.setBlock(pos, plant.defaultBlockState(), Block.UPDATE_CLIENTS);
    }

    /** Vines down the rock beside a column. */
    private static void vines(WorldGenLevel level, CoralLagoon lagoon, int c, int x, int z, int ground) {
        double much = WatercourseBanks.noise(lagoon.seed + VINE_SALT, x / 3.8, z / 3.8);
        int roll = roll(lagoon.seed + VINE_SALT, x, z, 100);
        if (much < 0.2 || roll > 60) return;
        for (int[] side : CoralFalls.SIDES) {
            int n = lagoon.beside(c, side);
            if (n < 0 || lagoon.wet(n) || lagoon.ground(n) - ground < 4) continue;
            BlockState vine = Blocks.VINE.defaultBlockState()
                    .setValue(VineBlock.getPropertyForFace(Direction.getApproximateNearest(side[0], 0, side[1])), true);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
            int from = lagoon.ground(n) - roll % 2;
            for (int y = from; y > from - 2 - roll % 5 && y > ground + 1; y--) {
                if (!level.getBlockState(pos.setY(y)).isAir() || !WatercourseFeature.holds(level.getBlockState(new BlockPos(x + side[0], y, z + side[1])))) break;
                level.setBlock(pos, vine, Block.UPDATE_CLIENTS);
            }
            return;
        }
    }

    // --- once the land is complete ---

    /** Puts back what features of the chunks around cut into the water and the reef, and returns how many blocks that took. */
    static int restore(ServerLevel level, LevelChunk chunk) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        int restored = 0;
        for (CoralLagoon lagoon : CoralFalls.of(level).touching(x0, z0, x0 + 15, z0 + 15)) {
            int[] from = new int[256];
            Arrays.fill(from, WatercourseTrees.SKIP);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < 256; i++) {
                int c = lagoon.index(x0 + (i >> 4), z0 + (i & 15));
                if (c < 0 || !touched(lagoon, c)) continue;
                pos.set(x0 + (i >> 4), 0, z0 + (i & 15));
                if (!lagoon.wet(c)) {
                    if (!lagoon.open(c)) from[i] = Math.max(lagoon.sea, foot(lagoon, c, lagoon.ground(c)));
                    if (lagoon.off[c] < 1.5F) restored += hold(level, chunk, lagoon, c, pos);
                    if (lagoon.open(c)) restored += clean(chunk, lagoon, c, pos, lagoon.ground(c));
                    continue;
                }
                from[i] = lagoon.level[c] + 1;
                for (int y = lagoon.bed[c] - 1; y <= lagoon.bed[c]; y++) restored += firm(chunk, pos.setY(y), lagoon);
                restored += clean(chunk, lagoon, c, pos, lagoon.bed[c]);
                for (int y = lagoon.level[c] + 1; y <= lagoon.spill[c]; y++) {
                    BlockState falling = y == lagoon.spill[c] ? SPILL : FALLING;
                    if (chunk.getBlockState(pos.setY(y)) == falling) continue;
                    chunk.setBlockState(pos, falling, Block.UPDATE_SKIP_ON_PLACE);
                    chunk.getFluidTicks().schedule(new ScheduledTick<>(Fluids.FLOWING_WATER, pos.immutable(), level.getGameTime(), level.nextSubTickCount()));
                    restored++;
                }
            }
            restored += WatercourseTrees.tidy(level, chunk, from);
            for (int i = 0; i < 256; i++) {
                int c = lagoon.index(x0 + (i >> 4), z0 + (i & 15));
                if (c >= 0 && lagoon.wet(c) && lagoon.level[c] > lagoon.sea) {
                    LipSlabs.lay(level, chunk, i >> 4, i & 15, lagoon.bed[c], lagoon.level[c] + 1);
                }
            }
            tint(level, chunk, lagoon);
        }
        return restored;
    }

    private static int firm(LevelChunk chunk, BlockPos.MutableBlockPos pos, CoralLagoon lagoon) {
        if (WatercourseFeature.holds(chunk.getBlockState(pos)) || LipSlabs.wet(chunk.getBlockState(pos))) return 0;
        chunk.setBlockState(pos, lagoon.look.rock(pos.getX(), pos.getY(), pos.getZ()), Block.UPDATE_SKIP_ON_PLACE);
        return 1;
    }

    /** Closes the side of a dry column wherever water stands beside it. */
    private static int hold(ServerLevel level, LevelChunk chunk, CoralLagoon lagoon, int c, BlockPos.MutableBlockPos pos) {
        int closed = 0;
        for (int[] side : CoralFalls.SIDES) {
            int n = lagoon.beside(c, side);
            if (n < 0 || !lagoon.wet(n)) continue;
            for (int y = lagoon.bed[n] + 1; y <= lagoon.level[n]; y++) {
                if (lagoon.open(c) && y <= lagoon.sea) continue;
                closed += firm(chunk, pos.setY(y), lagoon);
            }
        }
        return closed;
    }

    /** Takes kelp and whatever else grew or fell into a lagoon out again, and puts its reef and water back. */
    private static int clean(LevelChunk chunk, CoralLagoon lagoon, int c, BlockPos.MutableBlockPos pos, int floor) {
        int changed = 0;
        for (int y = floor + 1; y <= (lagoon.wet(c) ? lagoon.level[c] : lagoon.sea); y++) {
            byte code = lagoon.reef.get(CoralLagoon.key(c, y));
            BlockState wanted = code == 0 ? WATER : CoralReef.state(code);
            BlockState now = chunk.getBlockState(pos.setY(y));
            if (now == wanted) continue;
            boolean planted = now.is(Blocks.KELP) || now.is(Blocks.KELP_PLANT);
            boolean wet = now.getFluidState().isSourceOfType(Fluids.WATER) && !now.is(BlockTags.LEAVES);
            // Land the plan had a little lower than it is stays as it is.
            if (code == 0 && (wet && !planted || !lagoon.wet(c) && WatercourseFeature.holds(now))) continue;
            if (code != 0 && !lagoon.wet(c) && WatercourseFeature.holds(now)) continue;
            chunk.setBlockState(pos, wanted, Block.UPDATE_SKIP_ON_PLACE);
            changed++;
        }
        return changed;
    }

    /** Gives a lagoon the clear water of a warm sea, and the fish that come with it. */
    private static void tint(ServerLevel level, LevelChunk chunk, CoralLagoon lagoon) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        boolean[] warm = new boolean[16];
        boolean any = false;
        for (int i = 0; i < 16; i++) {
            int water = 0;
            for (int k = 0; k < 16; k++) {
                int c = lagoon.index(x0 + 4 * (i >> 2) + (k >> 2), z0 + 4 * (i & 3) + (k & 3));
                if (c >= 0 && lagoon.level[c] == lagoon.sea) water++;
            }
            warm[i] = water >= 7;
            any |= warm[i];
        }
        if (!any) return;
        Holder<Biome> sea = level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.WARM_OCEAN);
        int from = lagoon.sea - TINTED >> 2;
        int to = lagoon.sea >> 2;
        WaterTint.fill(level, chunk, (x, y, z) -> y >= from && y <= to && warm[(x & 3) << 2 | z & 3] ? sea : chunk.getNoiseBiome(x, y, z));
    }
}
