package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.ScheduledTick;
import wherewaterfalls.WetlandFalls.Kind;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

import java.util.Arrays;
import java.util.List;

/**
 * Puts {@link WetlandFalls} into the land, each chunk its own share: the pools, the mud and roots that hold them, the
 * water, and what grows around it.
 */
final class WetlandCarver {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final BlockState SPILL = Fluids.FLOWING_WATER.getFlowing(7, false).createLegacyBlock();
    /** Nothing grows on it. It lies on the ground until all trees around stand, and then becomes mud. */
    private static final BlockState FIRM = Blocks.PACKED_MUD.defaultBlockState();
    private static final BlockState WET_ROOTS = Blocks.MANGROVE_ROOTS.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
    private static final BlockState FIREFLIES = BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace("firefly_bush"))
            .map(Block::defaultBlockState).orElse(null);
    private static final long GROUND_SALT = 60;
    private static final long FACE_SALT = 62;
    private static final long PLANT_SALT = 64;
    private static final long LILY_SALT = 66;
    /** How much of the far side of a neighbouring chunk is left to it. */
    private static final int FAR_SIDE = 2;

    /** Which columns of a chunk waiting for its features were made ahead of time, one bit for each. */
    private static final WaterfallPlatform.Attachment<List<Long>> AHEAD =
            WaterfallPlatform.attachment("wetland_ahead", Codec.LONG.listOf());
    /** Marks a chunk to be checked once it and those around it are complete. */
    private static final WaterfallPlatform.Attachment<Boolean> REPAIR =
            WaterfallPlatform.attachment("wetland_repair", Codec.BOOL);

    private WetlandCarver() {}

    /** Whether any part of a place was made in a chunk. */
    static boolean begun(ChunkAccess chunk) {
        return AHEAD.get(chunk) != null || REPAIR.get(chunk) != null;
    }

    /** Works out what the repair of a chunk will ask for. */
    static void plan(ServerLevel level, ChunkPos chunk) {
        near(level, chunk);
    }

    private static List<WetlandSteps> near(ServerLevel level, ChunkPos chunk) {
        int x = chunk.getMinBlockX();
        int z = chunk.getMinBlockZ();
        return WetlandFalls.of(level).touching(x - 16, z - 16, x + 31, z + 31);
    }

    static void register() {
        LoadedChunks.whenSurrounded(REPAIR, WetlandCarver::restore);
    }

    /**
     * Makes a chunk's share of the places that reach into it, and before it what lies within reach of its trees in the
     * chunks around it, so that everything grows on finished land.
     */
    static boolean place(WorldGenLevel level, ChunkPos chunk) {
        List<WetlandSteps> found = near(level.getLevel(), chunk);
        if (found.isEmpty()) return false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0) make(level, found, chunk.x() + dx, chunk.z() + dz, dx, dz);
        }
        if (!make(level, found, chunk.x(), chunk.z(), 0, 0)) return false;
        ChunkAccess access = level.getChunk(chunk.x(), chunk.z());
        REPAIR.set(access, true);
        for (WetlandSteps steps : found) {
            dress(level, steps, chunk.getMinBlockX(), chunk.getMinBlockZ());
            var impact = steps.impact;
            if (impact != null && impact.base().getX() >> 4 == chunk.x() && impact.base().getZ() >> 4 == chunk.z()) {
                WaterfallEffects.addImpacts(access, List.of(impact));
            }
        }
        return true;
    }

    private static boolean make(WorldGenLevel level, List<WetlandSteps> places, int cx, int cz, int dx, int dz) {
        ChunkAccess access = level.getChunk(cx, cz);
        boolean own = dx == 0 && dz == 0;
        Era era = Era.of(level.getLevel());
        if (!own && (access.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES) || era.strange(access))) return false;
        long[] done = AHEAD.getOrElse(access, List.of(0L, 0L, 0L, 0L)).stream().mapToLong(Long::longValue).toArray();
        boolean made = false;
        for (WetlandSteps steps : places) {
            for (int x = dx < 0 ? FAR_SIDE : 0; x < (dx > 0 ? 16 - FAR_SIDE : 16); x++) {
                for (int z = dz < 0 ? FAR_SIDE : 0; z < (dz > 0 ? 16 - FAR_SIDE : 16); z++) {
                    int c = steps.index((cx << 4) + x, (cz << 4) + z);
                    if (c < 0 || !steps.touched(c)) continue;
                    made = true;
                    int column = x << 4 | z;
                    long bit = 1L << (column & 63);
                    if ((done[column >> 6] & bit) != 0) continue;
                    done[column >> 6] |= bit;
                    column(level, steps, c, (cx << 4) + x, (cz << 4) + z);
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

    // --- what it is made of ---

    /** The lowest ground beside a column, its own included. */
    private static int foot(WetlandSteps steps, int c, int own) {
        int foot = own;
        for (int[] side : CoralFalls.SIDES) {
            int n = steps.beside(c, side);
            if (n >= 0) foot = Math.min(foot, steps.ground(n));
        }
        return foot;
    }

    private static int roll(long seed, int x, int z, int most) {
        return (int) ((WatercoursePlanner.mix(seed, x, z) >>> 1) % most);
    }

    /** Whether a column lies so near a step that no tree may take root in it. */
    private static boolean firm(WetlandSteps steps, int c) {
        double reach = steps.kind == Kind.MANGROVE ? 7.5 : steps.level[c] > steps.sea ? 4.5 : 3;
        return steps.lip[c] < reach + 1.5 * steps.patches(GROUND_SALT + 6, c, 4);
    }

    /** The floor of a pool: mud, with firmer ground by the edges as long as trees grow, so that none takes root there and shuts them. */
    private static BlockState floor(WetlandSteps steps, int c) {
        return firm(steps, c) ? FIRM : bed(steps, c);
    }

    private static BlockState bed(WetlandSteps steps, int c) {
        double patch = steps.patches(GROUND_SALT, c, 7);
        if (steps.kind == Kind.MANGROVE) return (patch > 0.5 ? Blocks.CLAY : Blocks.MUD).defaultBlockState();
        return (patch > 0.5 ? Blocks.CLAY : patch > -0.25 ? Blocks.MUD : Blocks.DIRT).defaultBlockState();
    }

    /** What shows under an edge and in a bank: roots with water in them, roots in mud, and mud. */
    private static BlockState face(WetlandSteps steps, int c, int y) {
        double patch = 0.6 * WatercourseBanks.noise(steps.seed + FACE_SALT, steps.x(c) / 3.6, y / 2.4, steps.z(c) / 3.6)
                + 0.4 * WatercourseBanks.noise(steps.seed + FACE_SALT + 1, steps.x(c) / 1.7, y / 1.7, steps.z(c) / 1.7);
        if (steps.kind == Kind.MANGROVE) {
            return patch > 0.1 ? WET_ROOTS : (patch > -0.28 ? Blocks.MUDDY_MANGROVE_ROOTS : Blocks.MUD).defaultBlockState();
        }
        return (patch > 0.3 ? Blocks.MOSS_BLOCK : patch > -0.05 ? Blocks.MUDDY_MANGROVE_ROOTS : patch > -0.4 ? Blocks.MUD : Blocks.ROOTED_DIRT).defaultBlockState();
    }

    /** What stands in an edge at the height of the water. */
    private static BlockState edge(WetlandSteps steps, int c) {
        if (steps.kind == Kind.MANGROVE) return WET_ROOTS;
        double patch = steps.patches(FACE_SALT + 3, c, 3.4);
        return patch > 0.28 ? Blocks.MOSS_BLOCK.defaultBlockState() : patch > -0.12 ? Blocks.OAK_WOOD.defaultBlockState() : WET_ROOTS;
    }

    /** The top of ground that stays dry, or null for what grew there before. */
    private static BlockState cover(WetlandSteps steps, int c, int y, int foot) {
        double patch = steps.patches(GROUND_SALT + 2, c, 5.5);
        double moss = steps.patches(GROUND_SALT + 4, c, 5);
        double off = steps.off[c];
        boolean mangrove = steps.kind == Kind.MANGROVE;
        if (mangrove && (steps.bank[c] || off < 4) && firm(steps, c) && moss < 0.36) {
            return FIRM;
        }
        if (steps.bank[c]) {
            if (moss > 0.36) return Blocks.MOSS_BLOCK.defaultBlockState();
            if (steps.lip[c] < 2.5 && patch > 0.05) return Blocks.MUDDY_MANGROVE_ROOTS.defaultBlockState();
            return (mangrove || patch > -0.1 || steps.lip[c] < 2.5 ? Blocks.MUD : Blocks.GRASS_BLOCK).defaultBlockState();
        }
        if (off < 1.5 && y - foot >= 2) return face(steps, c, y).is(Blocks.MANGROVE_ROOTS) ? Blocks.MUDDY_MANGROVE_ROOTS.defaultBlockState() : face(steps, c, y);
        if (moss > 0.3 + 0.09 * off) return Blocks.MOSS_BLOCK.defaultBlockState();
        if (patch > (mangrove ? -0.4 : -0.05) + 0.2 * off) return Blocks.MUD.defaultBlockState();
        return null;
    }

    // --- one column ---

    private static boolean source(BlockState state) {
        return state.getFluidState().isSourceOfType(Fluids.WATER);
    }

    /** Whether a block keeps water beside it and over it: roots do, with water in them or without. */
    private static boolean holds(BlockState state) {
        return state.is(Blocks.MANGROVE_ROOTS) || state.is(BlockTags.LOGS) || WatercourseFeature.holds(state);
    }

    private static void column(WorldGenLevel level, WetlandSteps steps, int c, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
        BlockState surface = level.getBlockState(pos.setY(top));
        boolean wet = steps.wet(c);
        // The swamp's own water goes over into its lowest pool.
        boolean open = !wet && steps.low[c] <= steps.sea && top < steps.sea && source(level.getBlockState(pos.setY(steps.sea)));
        if (open && !steps.bank[c]) return;
        int to = wet ? Math.min(steps.bed[c], steps.level[c] == steps.sea ? Math.max(top, steps.sea - 5) : steps.bed[c])
                : Math.max(steps.low[c], Math.min(top, steps.high[c]));
        int foot = foot(steps, c, to);
        boolean holding = !wet && steps.off[c] < 1.5F;
        for (int y = Math.max(top, wet ? steps.level[c] : 0); y > to; y--) {
            for (int[] side : CoralFalls.SIDES) stop(level, steps, x + side[0], y, z + side[1]);
            boolean under = wet && y <= steps.level[c];
            BlockState now = level.getBlockState(pos.setY(y));
            if (under ? !now.is(Blocks.WATER) || !source(now) : !now.isAir()) level.setBlock(pos, under ? WATER : AIR, Block.UPDATE_CLIENTS);
        }
        if (wet) {
            for (int y = Math.min(top + 1, to - 2); y <= to; y++) {
                BlockState now = level.getBlockState(pos.setY(y));
                if (y == to) level.setBlock(pos, floor(steps, c), Block.UPDATE_CLIENTS);
                else if (!holds(now) || now.getBlock() instanceof FallingBlock) level.setBlock(pos, Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            // What shows under the edge, down to what the water lands on.
            for (int y = to; y > foot; y--) if (y < to || to - foot >= 1) if (plain(level.getBlockState(pos.setY(y)))) level.setBlock(pos, face(steps, c, y), Block.UPDATE_CLIENTS);
            if (steps.root[c]) level.setBlock(pos.setY(steps.level[c]), edge(steps, c), Block.UPDATE_CLIENTS);
            if (steps.spill[c] != WetlandSteps.NONE) {
                for (int y = steps.level[c] + 1; y <= steps.spill[c]; y++) {
                    level.setBlock(pos.setY(y), y == steps.spill[c] ? SPILL : FALLING, Block.UPDATE_CLIENTS);
                    level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
                }
            }
        } else dry(level, steps, c, pos, top, to, foot, holding, surface);
        for (int y = to + 1; y <= steps.top() + 7; y++) {
            byte code = steps.growth.get(WetlandSteps.key(c, y));
            if (code != 0) level.setBlock(pos.setY(y), WetlandGrowth.state(steps.kind, code, wet && y <= steps.level[c]), Block.UPDATE_CLIENTS);
        }
    }

    /** Ground that stays dry: mud and moss by the water, roots where its side shows, and else what lay there before. */
    private static void dry(WorldGenLevel level, WetlandSteps steps, int c, BlockPos.MutableBlockPos pos, int top, int to, int foot, boolean holding,
                            BlockState surface) {
        int from = Math.min(Math.min(foot + 1, to), to > top ? top + 1 : to);
        for (int y = Math.max(from, to - 12); y <= to; y++) {
            BlockState now = level.getBlockState(pos.setY(y));
            boolean gone = now.isAir() || !now.getFluidState().isEmpty() || now.canBeReplaced();
            if (!gone && !plain(now)) continue;
            BlockState laid;
            if (y == to) {
                laid = cover(steps, c, y, foot);
                if (laid == null) {
                    if (!gone && y == top) continue;
                    laid = soil(surface) && !surface.is(Blocks.DIRT) ? surface : Blocks.GRASS_BLOCK.defaultBlockState();
                }
            } else if (holding && y > foot) laid = face(steps, c, y);
            else if (gone || y > top) laid = (steps.kind == Kind.MANGROVE ? Blocks.MUD : Blocks.DIRT).defaultBlockState();
            else continue;
            level.setBlock(pos, laid, Block.UPDATE_CLIENTS);
        }
        // Earth right under a cut keeps no grass.
        if (level.getBlockState(pos.setY(to - 1)).is(Blocks.GRASS_BLOCK)) level.setBlock(pos, Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
    }

    /** Closes water or lava off that stands beside a place that is being opened and is none of the plan's. */
    private static void stop(WorldGenLevel level, WetlandSteps steps, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        if (level.getFluidState(pos).isEmpty()) return;
        int c = steps.index(x, z);
        if (c >= 0 && steps.wet(c) && y > steps.bed[c] && y <= Math.max(steps.level[c], steps.spill[c])) return;
        if (c >= 0 && steps.growth.get(WetlandSteps.key(c, y)) != 0 || level.getBlockState(pos).is(Blocks.MANGROVE_ROOTS)) return;
        if (y <= steps.sea && level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) <= y) return;
        level.setBlock(pos, Blocks.MUD.defaultBlockState(), Block.UPDATE_CLIENTS);
    }

    /** Ground that mud and roots may take the place of: never ore, and nothing built. */
    private static boolean plain(BlockState state) {
        return Waterscape.isBandable(state) || soil(state) || state.is(BlockTags.SAND) || state.is(Blocks.SANDSTONE) || state.is(Blocks.GRAVEL)
                || state.is(Blocks.CLAY) || state.is(Blocks.PACKED_MUD) || state.canBeReplaced() || state.isAir();
    }

    private static boolean soil(BlockState state) {
        return Waterscape.isSoil(state) || state.is(Blocks.MUDDY_MANGROVE_ROOTS) || state.is(Blocks.ROOTED_DIRT);
    }

    // --- what grows around it ---

    private static void dress(WorldGenLevel level, WetlandSteps steps, int x0, int z0) {
        Settings settings = Era.of(level.getLevel()).settings;
        if (!settings.on(Setting.PLANTS)) return;
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                int c = steps.index(x, z);
                if (c < 0 || !steps.touched(c) || !Wanted.at(settings, Setting.PLANTS_AMOUNT, level.getSeed(), x, z)) continue;
                if (steps.wet(c)) {
                    lily(level, steps, c, x, z);
                    hang(level, steps, c, x, z);
                    continue;
                }
                BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, Math.max(steps.ground(c), steps.sea) + 3, z);
                while (pos.getY() > steps.sea - 1 && level.getBlockState(pos).isAir()) pos.move(0, -1, 0);
                if (holds(level.getBlockState(pos))) plant(level, steps, c, pos.above().immutable());
            }
        }
    }

    /** Lily pads in groups on the still parts. */
    private static void lily(WorldGenLevel level, WetlandSteps steps, int c, int x, int z) {
        if (steps.lip[c] < 4 || steps.spill[c] != WetlandSteps.NONE || steps.patches(LILY_SALT, c, 6) < 0.2) return;
        if (roll(steps.seed + LILY_SALT, x, z, 100) >= (steps.kind == Kind.SWAMP ? 38 : 16)) return;
        BlockPos above = new BlockPos(x, steps.level[c] + 1, z);
        if (level.getBlockState(above).isAir() && level.getBlockState(above.below()).is(Blocks.WATER)) level.setBlock(above, Blocks.LILY_PAD.defaultBlockState(), Block.UPDATE_CLIENTS);
    }

    /** Vines and hanging roots over the edge of a step, where no water runs. */
    private static void hang(WorldGenLevel level, WetlandSteps steps, int c, int x, int z) {
        if (steps.spill[c] != WetlandSteps.NONE || steps.lip[c] > 3 && steps.in[c] > 1.5) return;
        int roll = roll(steps.seed + PLANT_SALT + 7, x, z, 100);
        if (steps.patches(PLANT_SALT + 7, c, 4) < -0.1 || roll > 62) return;
        for (int[] side : CoralFalls.SIDES) {
            int n = steps.beside(c, side);
            if (n < 0) continue;
            int over = steps.root[n] ? steps.level[n] : steps.wet(n) ? steps.bed[n] : steps.ground(n);
            if (over - steps.level[c] < 2) continue;
            BlockState vine = Blocks.VINE.defaultBlockState()
                    .setValue(VineBlock.getPropertyForFace(Direction.getApproximateNearest(side[0], 0, side[1])), true);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
            for (int y = over; y > steps.level[c] + roll % 2; y--) {
                if (!level.getBlockState(pos.setY(y)).isAir() || !vine.canSurvive(level, pos)) break;
                level.setBlock(pos, vine, Block.UPDATE_CLIENTS);
            }
            return;
        }
    }

    private static void plant(WorldGenLevel level, WetlandSteps steps, int c, BlockPos pos) {
        if (!level.getBlockState(pos).isAir()) return;
        int x = pos.getX();
        int z = pos.getZ();
        boolean mangrove = steps.kind == Kind.MANGROVE;
        double thick = steps.patches(PLANT_SALT, c, 5);
        double blooms = steps.patches(PLANT_SALT + 2, c, 4.4);
        double off = steps.off[c];
        int roll = roll(steps.seed + PLANT_SALT, x, z, 100);
        BlockState ground = level.getBlockState(pos.below());
        // Reeds stand together right by the still water.
        if (off < 1.2 && steps.lip[c] > 3 && steps.patches(PLANT_SALT + 4, c, 4.6) > (mangrove ? 0.42 : 0.18) && roll < 62) {
            BlockState cane = Blocks.SUGAR_CANE.defaultBlockState();
            int tall = 1 + roll(steps.seed + PLANT_SALT + 1, x, z, 3);
            boolean grown = false;
            for (int up = 0; up < tall && level.getBlockState(pos.above(up)).isAir() && cane.canSurvive(level, pos.above(up)); up++) {
                level.setBlock(pos.above(up), cane, Block.UPDATE_CLIENTS);
                grown = true;
            }
            if (grown) return;
        }
        if (FIREFLIES != null && off < 4 && roll >= 96 && thick > -0.1 && set(level, pos, FIREFLIES)) return;
        if (!mangrove && blooms > 0.38 && roll < 24 && set(level, pos, Blocks.BLUE_ORCHID.defaultBlockState())) return;
        if (mangrove && steps.lip[c] > 6 && off < 3 && roll > 95 && set(level, pos, Blocks.MANGROVE_PROPAGULE.defaultBlockState())) return;
        if ((ground.is(Blocks.MOSS_BLOCK) || ground.is(Blocks.MUDDY_MANGROVE_ROOTS)) && roll < 22) {
            set(level, pos, Blocks.MOSS_CARPET.defaultBlockState());
            return;
        }
        if (thick < 0 || ground.is(Blocks.MUD) && roll > 14 || roll > 36) return;
        if (roll < 7 && level.getBlockState(pos.above()).isAir()) {
            BlockState tall = Blocks.TALL_GRASS.defaultBlockState();
            if (set(level, pos, tall)) level.setBlock(pos.above(), tall.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER), Block.UPDATE_CLIENTS);
        } else set(level, pos, Blocks.SHORT_GRASS.defaultBlockState());
    }

    private static boolean set(WorldGenLevel level, BlockPos pos, BlockState plant) {
        if (!plant.canSurvive(level, pos)) return false;
        level.setBlock(pos, plant, Block.UPDATE_CLIENTS);
        return true;
    }

    // --- once the land is complete ---

    /** Puts back what features of the chunks around changed in the water and beside it, and returns how many blocks that took. */
    static int restore(ServerLevel level, LevelChunk chunk) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        int restored = 0;
        for (WetlandSteps steps : WetlandFalls.of(level).touching(x0, z0, x0 + 15, z0 + 15)) {
            int[] from = new int[256];
            Arrays.fill(from, WatercourseTrees.SKIP);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < 256; i++) {
                int c = steps.index(x0 + (i >> 4), z0 + (i & 15));
                if (c < 0 || !steps.touched(c)) continue;
                pos.set(x0 + (i >> 4), 0, z0 + (i & 15));
                if (chunk.getBlockState(pos.setY(steps.ground(c))) == FIRM) {
                    BlockState soft = steps.wet(c) ? bed(steps, c) : (steps.patches(GROUND_SALT + 2, c, 5.5) > 0.25 ? Blocks.MUDDY_MANGROVE_ROOTS : Blocks.MUD).defaultBlockState();
                    chunk.setBlockState(pos, soft, Block.UPDATE_SKIP_ON_PLACE);
                }
                if (!steps.wet(c)) {
                    from[i] = Math.max(steps.sea, foot(steps, c, steps.ground(c)));
                    if (steps.off[c] < 1.5F) restored += hold(chunk, steps, c, pos);
                    continue;
                }
                from[i] = steps.level[c] + 1;
                for (int y = steps.bed[c] - 1; y <= steps.bed[c]; y++) restored += firm(chunk, steps, c, pos.setY(y));
                restored += clean(chunk, steps, c, pos);
                for (int y = steps.level[c] + 1; y <= steps.spill[c]; y++) {
                    BlockState falling = y == steps.spill[c] ? SPILL : FALLING;
                    if (chunk.getBlockState(pos.setY(y)) == falling) continue;
                    chunk.setBlockState(pos, falling, Block.UPDATE_SKIP_ON_PLACE);
                    chunk.getFluidTicks().schedule(new ScheduledTick<>(Fluids.FLOWING_WATER, pos.immutable(), level.getGameTime(), level.nextSubTickCount()));
                    restored++;
                }
            }
            restored += WatercourseTrees.tidy(level, chunk, from);
            clearing(chunk, steps, x0, z0);
        }
        return restored;
    }

    /** Takes away the leaves and vines that hang down right over a step, so that it is seen from some way off. */
    private static void clearing(LevelChunk chunk, WetlandSteps steps, int x0, int z0) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 256; i++) {
            int c = steps.index(x0 + (i >> 4), z0 + (i & 15));
            if (c < 0 || !(steps.lip[c] < 5.5) || !steps.wet(c) && steps.off[c] > 2) continue;
            int from = steps.wet(c) ? steps.level[c] : steps.ground(c);
            // Higher over the step than some way from it, like the inside of an arch.
            int to = from + (int) Math.round(7.5 - 0.6 * steps.lip[c] + steps.patches(PLANT_SALT + 9, c, 5));
            pos.set(x0 + (i >> 4), 0, z0 + (i & 15));
            for (int y = from + 1; y <= to; y++) {
                BlockState now = chunk.getBlockState(pos.setY(y));
                boolean over = steps.wet(c) && steps.beyond(c, y);
                if (!(now.is(BlockTags.LEAVES) || now.is(Blocks.MANGROVE_PROPAGULE) && now.getValue(BlockStateProperties.HANGING)
                        || now.is(Blocks.VINE) && over)) continue;
                boolean soaked = !now.getFluidState().isEmpty();
                chunk.setBlockState(pos, soaked && y <= steps.level[c] ? WATER : AIR, Block.UPDATE_SKIP_ON_PLACE);
            }
        }
    }

    private static int firm(LevelChunk chunk, WetlandSteps steps, int c, BlockPos.MutableBlockPos pos) {
        if (holds(chunk.getBlockState(pos))) return 0;
        chunk.setBlockState(pos, face(steps, c, pos.getY()), Block.UPDATE_SKIP_ON_PLACE);
        return 1;
    }

    /** Closes the side of a dry column wherever water stands beside it. */
    private static int hold(LevelChunk chunk, WetlandSteps steps, int c, BlockPos.MutableBlockPos pos) {
        int closed = 0;
        for (int[] side : CoralFalls.SIDES) {
            int n = steps.beside(c, side);
            if (n < 0 || !steps.wet(n)) continue;
            for (int y = steps.bed[n] + 1; y <= steps.level[n]; y++) {
                if (y <= steps.sea && source(chunk.getBlockState(pos.setY(y)))) continue;
                closed += firm(chunk, steps, c, pos.setY(y));
            }
        }
        return closed;
    }

    /** Takes out what grew or fell into the way of the water, but leaves trees that stand in the still parts. */
    private static int clean(LevelChunk chunk, WetlandSteps steps, int c, BlockPos.MutableBlockPos pos) {
        int changed = 0;
        for (int y = steps.bed[c] + 1; y <= steps.level[c]; y++) {
            byte code = steps.growth.get(WetlandSteps.key(c, y));
            boolean rooted = steps.root[c] && y == steps.level[c];
            BlockState now = chunk.getBlockState(pos.setY(y));
            if (rooted || WetlandGrowth.solid(code)) {
                if (holds(now)) continue;
                chunk.setBlockState(pos, rooted ? edge(steps, c) : WetlandGrowth.state(steps.kind, code, true), Block.UPDATE_SKIP_ON_PLACE);
            } else {
                boolean edge = steps.lip[c] < 1.5;
                if (source(now) && !now.is(BlockTags.LEAVES) && !(edge && now.is(Blocks.MANGROVE_ROOTS)) || !edge && holds(now)) continue;
                chunk.setBlockState(pos, WATER, Block.UPDATE_SKIP_ON_PLACE);
            }
            changed++;
        }
        return changed;
    }
}
