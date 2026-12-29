package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.entity.BrushableBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.LootTable;
import wherewaterfalls.settings.Setting;

import java.util.Arrays;
import java.util.List;

/**
 * Puts {@link DryRivers} into the land, each chunk its own share: the bed and its banks, the rock where it shows, the old
 * water lines, what lies in the bed, and the dry plants that have come back.
 */
final class DryCarver {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final long PLANT_SALT = 60;
    private static final long LOOT_SALT = 0x4472794C6F6F74L;
    /** How deep the ground under a bed is made firm, where a cave or anything loose lies there. */
    private static final int FIRM = 4;
    /** How much of the far side of a neighbouring chunk is left to it. */
    private static final int FAR_SIDE = 2;

    /** Which columns of a chunk waiting for its features were made ahead of time, one bit for each. */
    private static final WaterfallPlatform.Attachment<List<Long>> AHEAD =
            WaterfallPlatform.attachment("dry_ahead", Codec.LONG.listOf());
    /** Marks a chunk to be checked once it and those around it are complete. */
    private static final WaterfallPlatform.Attachment<Boolean> REPAIR =
            WaterfallPlatform.attachment("dry_repair", Codec.BOOL);

    /** Marks a chunk of the land around, whose springs could run down into a dry bed. */
    private static final WaterfallPlatform.Attachment<Boolean> SLOPE =
            WaterfallPlatform.attachment("dry_slope", Codec.BOOL);
    /** How far from a bed springs are closed, and how deep under the top of a column they are looked for. */
    private static final int SLOPES = 64;
    private static final int OVERHANG = 48;

    private DryCarver() {}

    /** Whether any part of a dry river was made in a chunk. */
    static boolean begun(ChunkAccess chunk) {
        return AHEAD.get(chunk) != null || REPAIR.get(chunk) != null;
    }

    /** Works out what the repair of a chunk will ask for. */
    static void plan(ServerLevel level, ChunkPos chunk) {
        near(level, chunk, SLOPES);
    }

    private static List<DryRiver> near(ServerLevel level, ChunkPos chunk, int around) {
        int x = chunk.getMinBlockX();
        int z = chunk.getMinBlockZ();
        return DryRivers.of(level).touching(x - around, z - around, x + 15 + around, z + 15 + around);
    }

    static void register() {
        LoadedChunks.whenSurrounded(REPAIR, DryCarver::restore);
        LoadedChunks.whenSurrounded(SLOPE, DryCarver::drain);
    }

    /**
     * Makes a chunk's share of the dry rivers that reach into it, and before it what lies within reach of its trees in the
     * chunks around it, so that everything grows on finished land.
     */
    static boolean place(WorldGenLevel level, ChunkPos chunk) {
        List<DryRiver> found = near(level.getLevel(), chunk, SLOPES);
        if (found.isEmpty()) return false;
        SLOPE.set(level.getChunk(chunk.x(), chunk.z()), true);
        found = near(level.getLevel(), chunk, 16);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0) make(level, found, chunk.x() + dx, chunk.z() + dz, dx, dz);
        }
        if (!make(level, found, chunk.x(), chunk.z(), 0, 0)) return false;
        REPAIR.set(level.getChunk(chunk.x(), chunk.z()), true);
        for (DryRiver river : found) {
            finds(level, river, chunk);
            dress(level, river, chunk.getMinBlockX(), chunk.getMinBlockZ());
        }
        return true;
    }

    private static boolean make(WorldGenLevel level, List<DryRiver> rivers, int cx, int cz, int dx, int dz) {
        ChunkAccess access = level.getChunk(cx, cz);
        boolean own = dx == 0 && dz == 0;
        Era era = Era.of(level.getLevel());
        if (!own && (access.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES) || era.strange(access))) return false;
        long[] done = AHEAD.getOrElse(access, List.of(0L, 0L, 0L, 0L)).stream().mapToLong(Long::longValue).toArray();
        boolean made = false;
        for (DryRiver river : rivers) {
            for (int x = dx < 0 ? FAR_SIDE : 0; x < (dx > 0 ? 16 - FAR_SIDE : 16); x++) {
                for (int z = dz < 0 ? FAR_SIDE : 0; z < (dz > 0 ? 16 - FAR_SIDE : 16); z++) {
                    int c = river.index((cx << 4) + x, (cz << 4) + z);
                    if (c < 0 || river.out[c] > DryRiver.AROUND) continue;
                    made = true;
                    int column = x << 4 | z;
                    long bit = 1L << (column & 63);
                    if ((done[column >> 6] & bit) != 0) continue;
                    done[column >> 6] |= bit;
                    column(level, river, c, (cx << 4) + x, (cz << 4) + z);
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

    /** The lowest ground beside a column, its own included. */
    static int foot(DryRiver river, int c, int own) {
        int foot = own;
        for (int[] side : CoralFalls.SIDES) {
            int n = river.beside(c, side[0], side[1]);
            if (n >= 0) foot = Math.min(foot, river.ground[n]);
        }
        return foot;
    }

    private static void column(WorldGenLevel level, DryRiver river, int c, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
        boolean bed = river.inBed(c);
        boolean shaped = bed || river.ground[c] < river.natural[c];
        BlockState surface = level.getBlockState(pos.setY(top));
        // Where the plan leaves the land alone, it stays as it is, whatever the plan took it for.
        int to = bed ? river.ground[c] : shaped ? Math.min(top, river.ground[c]) : top;
        for (int y = top; y > to; y--) {
            for (int[] side : CoralFalls.SIDES) stop(level, river, x + side[0], y, z + side[1]);
            if (!level.getBlockState(pos.setY(y)).isAir()) level.setBlock(pos, AIR, Block.UPDATE_CLIENTS);
        }
        if (bed) for (int y = top + 1; y <= top + 2; y++) if (!level.getFluidState(pos.setY(y)).isEmpty()) level.setBlock(pos, AIR, Block.UPDATE_CLIENTS);
        int foot = foot(river, c, to);
        if (shaped) {
            for (int y = to; y > to - FIRM; y--) firm(level, river, c, pos.setY(y), y == to);
            if (river.made[c] != DryRiver.LAND || bed) level.setBlock(pos.setY(to), ground(river, c, x, to, z, surface), Block.UPDATE_CLIENTS);
            else if (to < top) level.setBlock(pos.setY(to), cover(river, c, surface, x, to, z, foot), Block.UPDATE_CLIENTS);
        }
        else if (river.touched(c)) hold(level, river, c, pos, to);
        if (shaped || to - foot > 1) face(level, river, c, pos, to, foot);
        lines(level, river, c, pos, to, foot);
        hollow(level, river, c, pos);
        if (river.puddle[c] != DryRiver.NONE) level.setBlock(pos.setY(river.puddle[c]), WATER, Block.UPDATE_CLIENTS);
        remains(level, river, c, pos, to);
    }

    /** Closes a hole in the ground and holds loose blocks up. */
    private static void firm(WorldGenLevel level, DryRiver river, int c, BlockPos pos, boolean top) {
        BlockState now = level.getBlockState(pos);
        if (WatercourseFeature.holds(now) && (top || !(now.getBlock() instanceof FallingBlock))) return;
        level.setBlock(pos, river.look(c).under(), Block.UPDATE_CLIENTS);
    }

    /** Puts rock under loose ground that has nothing below it, in a column that is left as it is otherwise. */
    private static void hold(LevelAccessor level, DryRiver river, int c, BlockPos.MutableBlockPos pos, int top) {
        // The roof of a hollow may lie deeper.
        int low = river.hollowTo[c] == DryRiver.NONE ? top - FIRM : Math.min(top - FIRM, river.hollowTo[c]);
        for (int y = top; y > low; y--) {
            if (!(level.getBlockState(pos.setY(y)).getBlock() instanceof FallingBlock) || !level.getBlockState(pos.setY(y - 1)).canBeReplaced()) continue;
            level.setBlock(pos, river.look(c).under(), Block.UPDATE_CLIENTS);
        }
    }

    /** What the bed is made of at its surface. */
    private static BlockState ground(DryRiver river, int c, int x, int y, int z, BlockState surface) {
        DryRock look = river.look(c);
        return switch (river.made[c]) {
            case DryRiver.GRAVEL -> Blocks.GRAVEL.defaultBlockState();
            case DryRiver.SILT -> look.silt();
            case DryRiver.MUD -> look.mud(x, z);
            case DryRiver.ROCK -> look.worn(x, y, z);
            case DryRiver.EARTH -> look.earth(soft(surface) ? surface : look.sand.defaultBlockState());
            default -> look.sand.defaultBlockState();
        };
    }

    /** The top of a bank: what grew there before, or bare rock where it is steep. */
    private static BlockState cover(DryRiver river, int c, BlockState surface, int x, int y, int z, int foot) {
        if (y - foot > 2 || !soft(surface)) return river.look(c).rock(x, y, z, surface);
        return surface.is(Blocks.DIRT) ? Blocks.GRASS_BLOCK.defaultBlockState() : surface;
    }

    /** Rock where the side of a column shows, with the streaks that falling water left on it. */
    private static void face(WorldGenLevel level, DryRiver river, int c, BlockPos.MutableBlockPos pos, int to, int foot) {
        int x = pos.getX();
        int z = pos.getZ();
        boolean curtain = false;
        for (DryRiver.Lip lip : river.lips) {
            if (river.flow[c] >= lip.at() - 8 && river.flow[c] <= lip.at() + 14 && river.foot[c] < 100 | river.made[c] == DryRiver.ROCK) curtain |= river.out[c] < 0;
        }
        boolean stained = curtain && to - foot >= 4 && river.look(c).stained(river.side[c]);
        // A low step in soil or sand stays one.
        int from = to - foot >= 3 ? to - 1 : to - 2;
        for (int y = from; y >= foot - 1; y--) {
            BlockState now = level.getBlockState(pos.setY(y));
            if (!plain(now) && WatercourseFeature.holds(now)) continue;
            BlockState rock = stained && y > foot + 1 ? river.look(c).crust() : river.look(c).rock(x, y, z, now);
            if (to - foot >= 3 || Waterscape.isBandable(now) || !WatercourseFeature.holds(now)) level.setBlock(pos, rock, Block.UPDATE_CLIENTS);
        }
    }

    /** The pale crust around an old pool, at the heights where its water stood for long. */
    private static void lines(WorldGenLevel level, DryRiver river, int c, BlockPos.MutableBlockPos pos, int to, int foot) {
        if (foot == to || river.pool[c] == 0 || river.puddle[c] != DryRiver.NONE) return;
        for (int mark : river.pools.get(river.pool[c] - 1).marks()) {
            if (mark > to || mark <= foot) continue;
            BlockState line = river.look(c).line(pos.getX(), pos.getZ());
            if (line != null && WatercourseFeature.holds(level.getBlockState(pos.setY(mark)))) level.setBlock(pos, line, Block.UPDATE_CLIENTS);
        }
    }

    /** Opens the hollow behind a fall, and closes the rock around it. */
    private static void hollow(WorldGenLevel level, DryRiver river, int c, BlockPos.MutableBlockPos pos) {
        int x = pos.getX();
        int z = pos.getZ();
        for (int[] side : CoralFalls.SIDES) {
            int n = river.beside(c, side[0], side[1]);
            if (n < 0 || river.hollowFrom[n] == DryRiver.NONE) continue;
            for (int y = river.hollowFrom[n]; y <= Math.min(river.hollowTo[n], river.ground[c]); y++) {
                if (river.hollowFrom[c] != DryRiver.NONE && y >= river.hollowFrom[c] && y <= river.hollowTo[c]) continue;
                rock(level, river, c, pos.setY(y), x, y, z);
            }
        }
        if (river.hollowFrom[c] == DryRiver.NONE) return;
        for (int y = river.hollowTo[c] + 1; y < river.ground[c]; y++) rock(level, river, c, pos.setY(y), x, y, z);
        for (int y = river.hollowFrom[c] - 1; y > river.hollowFrom[c] - FIRM; y--) rock(level, river, c, pos.setY(y), x, y, z);
        for (int y = river.hollowFrom[c]; y <= river.hollowTo[c]; y++) {
            for (int[] side : CoralFalls.SIDES) stop(level, river, x + side[0], y, z + side[1]);
            level.setBlock(pos.setY(y), AIR, Block.UPDATE_CLIENTS);
        }
    }

    private static void rock(WorldGenLevel level, DryRiver river, int c, BlockPos pos, int x, int y, int z) {
        BlockState now = level.getBlockState(pos);
        if (!plain(now) && WatercourseFeature.holds(now)) return;
        level.setBlock(pos, river.look(c).rock(x, y, z, now), Block.UPDATE_CLIENTS);
    }

    private static void remains(WorldGenLevel level, DryRiver river, int c, BlockPos.MutableBlockPos pos, int to) {
        // Everything lies within a few blocks of the ground, or hangs in a hollow.
        int from = river.hollowFrom[c] != DryRiver.NONE ? river.hollowFrom[c] : to - 6;
        for (int y = from; y <= to + 9; y++) {
            byte code = river.remains.at(c, y);
            if (code == 0) continue;
            // On a bank the land may be a little lower than it was taken for.
            for (int under = to + 1; under < y && !DryRemains.hangs(code) && !DryRemains.grows(code); under++) {
                if (level.getBlockState(pos.setY(under)).canBeReplaced()) level.setBlock(pos, river.look(c).under(), Block.UPDATE_CLIENTS);
            }
            level.setBlock(pos.setY(y), river.remains.state(code), Block.UPDATE_CLIENTS);
        }
    }

    /** Closes water or lava off that stands beside a place that is being opened. */
    private static void stop(WorldGenLevel level, DryRiver river, int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        if (level.getFluidState(pos).isEmpty()) return;
        int c = river.index(x, z);
        if (c >= 0 && river.puddle[c] == y) return;
        level.setBlock(pos, (c < 0 ? river.look : river.look(c)).rock(x, y, z), Block.UPDATE_CLIENTS);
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

    // --- small finds ---

    private static void finds(WorldGenLevel level, DryRiver river, ChunkPos chunk) {
        var settings = Era.of(level.getLevel()).settings;
        for (DryRemains.Dig dig : river.remains.digs) {
            int x = river.x0 + dig.c() / river.deep;
            int z = river.z0 + dig.c() % river.deep;
            if (x >> 4 != chunk.x() || z >> 4 != chunk.z()) continue;
            long seed = WatercoursePlanner.mix(level.getSeed() ^ LOOT_SALT, x, z);
            if ((seed >>> 11) * 0x1.0p-53 >= settings.common(Setting.OPEN_TREASURE, Setting.OPEN_TREASURE_COMMON)) continue;
            BlockPos at = new BlockPos(x, dig.y(), z);
            boolean sand = river.made[dig.c()] == DryRiver.LOOSE && river.look(dig.c()).sand == Blocks.SAND;
            level.setBlock(at, (sand ? Blocks.SUSPICIOUS_SAND : Blocks.SUSPICIOUS_GRAVEL).defaultBlockState(), Block.UPDATE_CLIENTS);
            if (level.getBlockEntity(at) instanceof BrushableBlockEntity hidden) hidden.setLootTable(table("archaeology/fall_dig"), seed);
            if (dig.pot() < 0) continue;
            BlockPos pot = new BlockPos(river.x0 + dig.pot() / river.deep, dig.potY(), river.z0 + dig.pot() % river.deep);
            // The chunk beside may not be there yet.
            if (pot.getX() >> 4 != chunk.x() || pot.getZ() >> 4 != chunk.z() || !level.getBlockState(pot).isAir()) continue;
            level.setBlock(pot, Blocks.DECORATED_POT.defaultBlockState(), Block.UPDATE_CLIENTS);
            RandomizableContainer.setBlockEntityLootTable(level, net.minecraft.util.RandomSource.create(seed + 1), pot, table("chests/fall_pot_dry"));
        }
    }

    private static ResourceKey<LootTable> table(String path) {
        return ResourceKey.create(Registries.LOOT_TABLE, Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, path));
    }

    // --- what grows there ---

    private static final BlockState SHORT_DRY = plant("short_dry_grass");
    private static final BlockState TALL_DRY = plant("tall_dry_grass");

    /** A plant that older versions don't have. */
    private static BlockState plant(String name) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).orElse(Blocks.DEAD_BUSH).defaultBlockState();
    }

    /** Dry plants in groups, most of them along the edges of the bed. */
    private static void dress(WorldGenLevel level, DryRiver river, int x0, int z0) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                int c = river.index(x, z);
                if (c < 0 || river.out[c] > 4 || river.hollowFrom[c] != DryRiver.NONE || river.puddle[c] != DryRiver.NONE) continue;
                byte made = river.made[c];
                if (made == DryRiver.ROCK || river.foot[c] < 3) continue;
                double thick = WatercourseBanks.noise(river.seed + PLANT_SALT, x / 5.2, z / 5.2);
                int roll = (int) ((WatercoursePlanner.mix(river.seed + PLANT_SALT, x, z) >>> 1) % 100);
                // Hardly anything takes root where the ground burst, and most of it near the edge.
                double much = (made == DryRiver.MUD ? 2 : river.out[c] < -2.5 ? 6 : 15) * Math.clamp(1 + 1.4 * thick, 0.1, 2.2);
                if (roll >= much) continue;
                int ground = river.inBed(c) ? river.ground[c] : level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
                if (!river.inBed(c)) ground = Math.min(ground, river.ground[c]);
                pos.set(x, ground + 1, z);
                if (!level.getBlockState(pos).isAir()) continue;
                boolean green = river.look(c).kind == DryRock.Kind.SAVANNA && Waterscape.isSoil(level.getBlockState(pos.below()));
                BlockState plant = green && roll % 3 != 0 ? Blocks.SHORT_GRASS.defaultBlockState()
                        : thick > 0.35 && roll % 4 == 0 ? TALL_DRY : roll % 5 < 2 ? Blocks.DEAD_BUSH.defaultBlockState() : SHORT_DRY;
                if (plant.canSurvive(level, pos)) level.setBlock(pos, plant, Block.UPDATE_CLIENTS);
            }
        }
    }

    // --- once the land is complete ---

    /**
     * Closes the game's own springs on the slopes over a dry bed, which would run down into it: single sources that lie open
     * to the sky. Water of the mod, and any that is more than one block, stays.
     */
    private static void drain(ServerLevel level, LevelChunk chunk) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        Era era = Era.of(level);
        List<WatercourseShape> shapes = null;
        WatercourseTerrain terrain = null;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (DryRiver river : near(level, chunk.getPos(), SLOPES)) {
            int lowest = (int) river.bed[river.count - 1];
            for (int i = 0; i < 256; i++) {
                int x = x0 + (i >> 4);
                int z = z0 + (i & 15);
                // A spring may lie under an overhang, but not far below the open land.
                int top = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                for (int y = top; y >= Math.max(lowest, top - OVERHANG); y--) {
                    var fluid = chunk.getFluidState(pos.set(x, y, z));
                    if (fluid.isEmpty() || !fluid.isSource() || !chunk.getBlockState(pos).liquid() || !spring(level, pos)) continue;
                    int c = river.index(x, z);
                    if (c >= 0 && river.puddle[c] == y) continue;
                    if (shapes == null) {
                        if (era.walls().covers(x0, z0, x0 + 15, z0 + 15) || !era.lagoons().touching(x0, z0, x0 + 15, z0 + 15).isEmpty()
                                || era.owned(Era.Rank.DRY, x0, z0, x0 + 15, z0 + 15)) return;
                        shapes = era.rivers().shapesTouching(x0 - 1, z0 - 1, x0 + 16, z0 + 16);
                        terrain = new WatercourseTerrain(WatercourseTerrain.World.of(level, era.settings));
                    }
                    if (WatercourseFeature.classify(shapes, terrain, x, z).kind() != WatercourseFeature.Kind.NONE) continue;
                    BlockState below = chunk.getBlockState(pos.setY(y - 1));
                    chunk.setBlockState(pos.setY(y), Waterscape.isBandable(below) || below.is(BlockTags.TERRACOTTA) ? below : river.look.under(), Block.UPDATE_SKIP_ON_PLACE);
                }
            }
        }
    }

    /** Whether a source stands alone and can run out into the open. */
    private static boolean spring(ServerLevel level, BlockPos pos) {
        boolean open = false;
        for (Direction side : Direction.values()) {
            BlockPos beside = pos.relative(side);
            BlockState state = level.getBlockState(beside);
            if (state.getFluidState().isSource()) return false;
            open |= side != Direction.UP && (state.isAir() || state.liquid() || state.canBeReplaced()) && level.getBrightness(LightLayer.SKY, beside) > 0;
        }
        return open;
    }

    /** Closes what features of the chunks around opened, takes water out that came from outside, and returns how many blocks that took. */
    static int restore(ServerLevel level, LevelChunk chunk) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        int restored = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (DryRiver river : DryRivers.of(level).touching(x0, z0, x0 + 15, z0 + 15)) {
            int[] from = new int[256];
            Arrays.fill(from, WatercourseTrees.SKIP);
            for (int i = 0; i < 256; i++) {
                int x = x0 + (i >> 4);
                int z = z0 + (i & 15);
                int c = river.index(x, z);
                if (c < 0 || !river.touched(c)) continue;
                int to = river.ground[c];
                int foot = foot(river, c, to);
                from[i] = foot;
                pos.set(x, 0, z);
                boolean shaped = river.inBed(c) || to < river.natural[c];
                for (int y = Math.min(foot, to - 1) - 1; y <= to; y++) {
                    if (river.hollowFrom[c] != DryRiver.NONE && y >= river.hollowFrom[c] && y <= river.hollowTo[c]) continue;
                    BlockState now = chunk.getBlockState(pos.setY(y));
                    boolean wet = !now.getFluidState().isEmpty();
                    if (!wet && (!shaped || WatercourseFeature.holds(now) || river.remains.at(c, y) != 0)) continue;
                    if (!wet && !river.inBed(c) && y == to) continue;
                    chunk.setBlockState(pos, y == to && river.inBed(c) ? ground(river, c, x, y, z, river.look(c).sand.defaultBlockState()) : river.look(c).rock(x, y, z),
                            Block.UPDATE_SKIP_ON_PLACE);
                    restored++;
                }
                int low = river.hollowFrom[c] != DryRiver.NONE ? river.hollowFrom[c] : to + 1;
                for (int y = low; y <= Math.max(to, river.natural[c]) + 3; y++) {
                    if (y == river.puddle[c]) {
                        if (chunk.getBlockState(pos.setY(y)).getFluidState().isSourceOfType(Fluids.WATER)) continue;
                        chunk.setBlockState(pos, WATER, Block.UPDATE_SKIP_ON_PLACE);
                        restored++;
                        continue;
                    }
                    BlockState now = chunk.getBlockState(pos.setY(y));
                    if (now.getFluidState().isEmpty()) continue;
                    chunk.setBlockState(pos, now.hasProperty(BlockStateProperties.WATERLOGGED) ? now.setValue(BlockStateProperties.WATERLOGGED, false) : AIR,
                            Block.UPDATE_SKIP_ON_PLACE);
                    restored++;
                }
            }
            for (int i = 0; i < 256; i++) {
                int x = x0 + (i >> 4);
                int z = z0 + (i & 15);
                int c = river.index(x, z);
                if (c < 0) continue;
                // Veins of dirt and gravel take the stones and bones for rock.
                for (int y = river.ground[c] - 6; y <= river.ground[c] + 9; y++) {
                    byte code = river.remains.at(c, y);
                    if (code == 0 || DryRemains.hangs(code) || DryRemains.grows(code)) continue;
                    BlockState wanted = river.remains.state(code);
                    BlockState now = chunk.getBlockState(pos.set(x, y, z));
                    if (now.is(wanted.getBlock()) || !WatercourseFeature.holds(now)) continue;
                    chunk.setBlockState(pos, wanted, Block.UPDATE_SKIP_ON_PLACE);
                    restored++;
                }
                if (river.touched(c)) hold(level, river, c, pos.set(x, 0, z), chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z));
            }
            restored += WatercourseTrees.tidy(level, chunk, from);
        }
        return restored;
    }
}
