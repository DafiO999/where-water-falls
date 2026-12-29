package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.ScheduledTick;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WeepingWalls.Wall;

import java.util.Arrays;
import java.util.List;

/**
 * Puts {@link WeepingWalls} into the land, each chunk its own share, and dresses them: the rock of the land's theme,
 * moss where water runs, and a few vines and small plants where the climate lets them grow.
 */
final class WeepingWallCarver {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final BlockState SPILL = Fluids.FLOWING_WATER.getFlowing(7, false).createLegacyBlock();
    private static final long MOSS_SALT = 0x576565704D6F7373L;
    private static final long PLANT_SALT = 0x57656570506C6E74L;
    private static final long VINE_SALT = 0x5765657056696E65L;
    /** How far from running water rock is wet. */
    private static final int DAMP = 3;
    /** How deep soil lies on ground that was cut or built up. */
    private static final int SOIL = 3;
    /** How far around a wall, and how far over it, springs of the game are closed. */
    private static final int SPRINGS = 16;
    private static final int SPRINGS_OVER = 32;
    /** How much of the far side of a neighbouring chunk is left to it. */
    private static final int FAR_SIDE = 2;

    /** Which columns of a chunk waiting for its features were made ahead of time, one bit for each. */
    private static final WaterfallPlatform.Attachment<List<Long>> AHEAD =
            WaterfallPlatform.attachment("weeping_ahead", Codec.LONG.listOf());
    /** Marks a chunk to be checked once it and those around it are complete. */
    private static final WaterfallPlatform.Attachment<Boolean> REPAIR =
            WaterfallPlatform.attachment("weeping_repair", Codec.BOOL);

    private WeepingWallCarver() {}

    /** Whether any part of a wall was made in a chunk. */
    static boolean begun(ChunkAccess chunk) {
        return AHEAD.get(chunk) != null || REPAIR.get(chunk) != null;
    }

    /** Works out what the repair of a chunk will ask for. */
    static void plan(ServerLevel level, ChunkPos chunk) {
        int x0 = chunk.getMinBlockX();
        int z0 = chunk.getMinBlockZ();
        WeepingWalls.of(level).touching(x0 - SPRINGS, z0 - SPRINGS, x0 + 15 + SPRINGS, z0 + 15 + SPRINGS);
    }

    static void register() {
        LoadedChunks.whenSurrounded(REPAIR, WeepingWallCarver::restore);
    }

    /**
     * Makes a chunk's share of the walls that reach into it, and before it what lies within reach of its trees in the
     * chunks around it, so that everything grows on finished land.
     */
    static boolean place(WorldGenLevel level, ChunkPos chunk) {
        WeepingWalls walls = WeepingWalls.of(level.getLevel());
        int x = chunk.getMinBlockX();
        int z = chunk.getMinBlockZ();
        List<Wall> found = walls.touching(x - 16, z - 16, x + 31, z + 31);
        if (found.isEmpty()) return false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) if (dx != 0 || dz != 0) make(level, found, chunk.x() + dx, chunk.z() + dz, dx, dz);
        }
        REPAIR.set(level.getChunk(chunk.x(), chunk.z()), true);
        boolean made = make(level, found, chunk.x(), chunk.z(), 0, 0);
        // These may lie a little beyond the land the wall changes.
        for (Wall wall : found) FallTreasures.build(level, FallTreasures.of(WatercoursePlanner.of(level.getLevel()).terrain(), wall), x, z);
        if (!made) return false;
        for (Wall wall : found) dress(level, wall, x, z);
        return true;
    }

    private static boolean make(WorldGenLevel level, List<Wall> walls, int cx, int cz, int dx, int dz) {
        ChunkAccess access = level.getChunk(cx, cz);
        boolean own = dx == 0 && dz == 0;
        Era era = Era.of(level.getLevel());
        if (!own && (access.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES) || era.strange(access))) return false;
        long[] done = AHEAD.getOrElse(access, List.of(0L, 0L, 0L, 0L)).stream().mapToLong(Long::longValue).toArray();
        boolean made = false;
        for (Wall wall : walls) {
            for (int x = dx < 0 ? FAR_SIDE : 0; x < (dx > 0 ? 16 - FAR_SIDE : 16); x++) {
                for (int z = dz < 0 ? FAR_SIDE : 0; z < (dz > 0 ? 16 - FAR_SIDE : 16); z++) {
                    int c = wall.index((cx << 4) + x, (cz << 4) + z);
                    if (c < 0) continue;
                    boolean part = wall.changed(c) || holds(wall, c);
                    boolean snow = wall.cold && wall.ground[c] != WeepingWalls.OUTSIDE && (part || wall.share[c] > 0.15);
                    if (!part && !snow) continue;
                    made = true;
                    int column = x << 4 | z;
                    long bit = 1L << (column & 63);
                    if ((done[column >> 6] & bit) != 0) continue;
                    done[column >> 6] |= bit;
                    if (part) column(level, wall, c, (cx << 4) + x, (cz << 4) + z);
                    if (snow) roof(level, wall, c, (cx << 4) + x, (cz << 4) + z);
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

    private static boolean holds(Wall wall, int c) {
        if (wall.ground[c] == WeepingWalls.OUTSIDE) return false;
        for (int[] side : WeepingWalls.SIDES) {
            int i = c / wall.deep + side[0];
            int j = c % wall.deep + side[1];
            if (i >= 0 && j >= 0 && i < wall.wide && j < wall.deep && wall.wet[i * wall.deep + j]) return true;
        }
        return false;
    }

    /** The lowest ground beside a column, its own included. */
    private static int foot(Wall wall, int c) {
        int foot = wall.ground[c];
        for (int[] side : WeepingWalls.SIDES) {
            int n = wall.index(wall.x0 + c / wall.deep + side[0], wall.z0 + c % wall.deep + side[1]);
            if (n >= 0 && wall.ground[n] != WeepingWalls.OUTSIDE) foot = Math.min(foot, wall.ground[n]);
        }
        return foot;
    }

    /** Makes one column: its ground, the rock it shows, and its water. */
    private static void column(WorldGenLevel level, Wall wall, int c, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
        BlockState surface = level.getBlockState(pos.setY(top));
        boolean near = wall.wet[c] || holds(wall, c);
        // The plan knows the land from every fourth block, so further out only what it changes is taken from it.
        double sure = near ? 1 : WatercourseBanks.fade(Math.clamp((wall.share[c] - 0.15) / 0.5, 0, 1));
        int to = (int) Math.round(top + (1 - sure) * (wall.ground[c] - wall.natural[c]) + sure * (wall.ground[c] - top));
        if (to < top) to = dry(level, wall, c, x, z, to, top);
        int foot = foot(wall, c);
        boolean face = to - foot >= 3;
        if (to < top) {
            for (int y = top; y > to; y--) clear(level, pos.setY(y));
        } else if (to > top) {
            for (int y = top + 1; y <= to; y++) level.setBlock(pos.setY(y), rock(level, wall, x, y, z, stone(surface)), Block.UPDATE_CLIENTS);
        }
        // Rock where the side of the column shows and under water, up to a layer of the land's own soil.
        boolean covered = !wall.wet[c] && !face && soft(surface);
        if (to != top || near || face) {
            for (int y = Math.min(foot, to) - 2; y <= to; y++) {
                BlockState state = level.getBlockState(pos.setY(y));
                boolean holding = wall.held.contains(Wall.key(c, y));
                if (!state.isAir() && state.getFluidState().isEmpty() && !plain(state)) continue;
                if (state.isAir() && !holding && y < to && (!near && !face || y < foot)) continue;
                if (covered && !holding && y > to - SOIL) {
                    boolean loose = surface.getBlock() instanceof FallingBlock;
                    level.setBlock(pos, y == to || loose ? loose && y == to - SOIL + 1 ? stone(surface) : surface
                            : Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
                    continue;
                }
                BlockState shown = FallGround.shows(face || near ? 1 : wall.share[c], wall.seed, x, y, z)
                        ? rock(level, wall, x, y, z, stone(state)) : stone(state);
                level.setBlock(pos, shown, Block.UPDATE_CLIENTS);
            }
        }
        // Water runs into powder snow.
        for (int y = to; y >= to - 4; y--) {
            if (level.getBlockState(pos.setY(y)).is(Blocks.POWDER_SNOW)) level.setBlock(pos, Blocks.SNOW_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        hold(level, wall, c, pos);
        if (!wall.wet[c]) return;
        int still = wall.ground[c];
        for (int y = wall.lowest(); y <= wall.highest(); y++) {
            byte kind = wall.water.get(Wall.key(c, y));
            if (kind == 0 || kind == WeepingWalls.LAKE) continue;
            level.setBlock(pos.setY(y), state(kind), Block.UPDATE_CLIENTS);
            if (kind == WeepingWalls.STILL) continue;
            level.scheduleTick(pos.immutable(), Fluids.FLOWING_WATER, 0);
        }
        if (wall.pool(c)) {
            pos.setY(still);
            level.setBlock(pos, WatercourseBeds.bed(level, pos, wall.theme, WatercourseFeature.holds(level.getBlockState(pos.below()))),
                    Block.UPDATE_CLIENTS);
        }
    }

    /** Takes away snow that hangs in the air or over water where the ground under it was cut, by the wall or by a cave. */
    private static void roof(WorldGenLevel level, Wall wall, int c, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        // Powder snow doesn't count as ground, so cutting that leaves it.
        int top = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
        int y = top;
        while (level.getBlockState(pos.setY(y)).is(Blocks.SNOW_BLOCK) || level.getBlockState(pos).is(Blocks.POWDER_SNOW)) y--;
        BlockState under = level.getBlockState(pos);
        if (y == top || !under.isAir() && under.getFluidState().isEmpty() || dry(level, wall, c, x, z, y, top) != y) return;
        for (int k = top; k > y; k--) clear(level, pos.setY(k));
    }

    /** How far a column may be cut without letting water of the land into the cut. */
    private static int dry(WorldGenLevel level, Wall wall, int c, int x, int z, int to, int top) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int sea = level.getSeaLevel() - 1;
        for (int y = top; y > to; y--) {
            if (wall.water.get(Wall.key(c, y)) != 0) continue;
            if (y <= sea && !wall.wet[c]) return y;
            for (int[] side : WeepingWalls.SIDES) {
                int n = wall.index(x + side[0], z + side[1]);
                byte kind = n < 0 ? 0 : wall.water.get(Wall.key(n, y));
                if (kind != 0 && kind != WeepingWalls.LAKE) continue;
                if (level.getFluidState(pos.set(x + side[0], y, z + side[1])).isSource()) return y;
            }
        }
        return to;
    }

    private static BlockState state(byte kind) {
        return kind == WeepingWalls.STILL ? WATER : kind == WeepingWalls.SPILL ? SPILL : FALLING;
    }

    /** Makes the blocks solid that hold water in a column. */
    private static void hold(WorldGenLevel level, Wall wall, int c, BlockPos.MutableBlockPos pos) {
        int x = pos.getX();
        int z = pos.getZ();
        for (int y = wall.lowest() - 1; y <= wall.highest() + 1; y++) {
            if (!wall.held.contains(Wall.key(c, y))) continue;
            BlockState state = level.getBlockState(pos.setY(y));
            if (WatercourseFeature.holds(state) && !(state.getBlock() instanceof FallingBlock)) continue;
            level.setBlock(pos, rock(level, wall, x, y, z, Blocks.STONE.defaultBlockState()), Block.UPDATE_CLIENTS);
        }
    }

    /** Opens a block. */
    private static void clear(WorldGenLevel level, BlockPos.MutableBlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return;
        level.setBlock(pos, AIR, Block.UPDATE_CLIENTS);
    }

    /** Ground that rock may take the place of: never ore, and nothing built. */
    private static boolean plain(BlockState state) {
        return Waterscape.isBandable(state) || Waterscape.isSoil(state) || state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA)
                || state.is(Blocks.SANDSTONE) || state.is(Blocks.RED_SANDSTONE) || state.is(Blocks.GRAVEL)
                || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.CALCITE) || state.is(BlockTags.ICE)
                || state.canBeReplaced();
    }

    private static boolean soft(BlockState state) {
        return Waterscape.isSoil(state) || state.is(BlockTags.SAND) || state.is(Blocks.GRAVEL) || state.is(Blocks.SNOW_BLOCK);
    }

    /** The land's own rock under a block of its surface. */
    private static BlockState stone(BlockState state) {
        if (state.is(Blocks.SAND)) return Blocks.SANDSTONE.defaultBlockState();
        if (state.is(Blocks.RED_SAND)) return Blocks.RED_SANDSTONE.defaultBlockState();
        return soft(state) || !Waterscape.isTerrain(state) || state.is(BlockTags.ICE) ? Blocks.STONE.defaultBlockState() : state;
    }

    // --- rock and moss ---

    /** The rock of a wall at a place, green or dark where water runs over it. */
    private static BlockState rock(WorldGenLevel level, Wall wall, int x, int y, int z, BlockState natural) {
        long seed = level.getSeed();
        double wet = damp(wall, x, y, z);
        double patch = 0.5 * WatercourseBanks.noise(seed ^ MOSS_SALT, x / 3.4, y / 3.8, z / 3.4)
                + 0.5 * WatercourseBanks.noise(seed ^ MOSS_SALT + 1, x / 2.1, y / 2.4, z / 2.1);
        if (wall.green && wall.theme != WatercourseTheme.CLOUD_FOREST || wall.dry && wall.moss > 0.35) {
            // Dry country is green only right beside its water.
            double green = wall.dry ? patch + 0.5 * wet - 0.45 : patch + 0.4 * wet + 0.2 * wall.moss - 0.2;
            if (green > 0.34) return Blocks.MOSS_BLOCK.defaultBlockState();
            if (green > 0.2 && !wall.dry) return Blocks.MOSSY_COBBLESTONE.defaultBlockState();
        }
        Column column = Column.bank(wall.lowest(), 6 * (1 - wet), 1, 0, 0, 1, wall.theme, wall.key);
        return switch (wall.theme) {
            case CLOUD_FOREST -> JungleFalls.wall(seed, column, true, x, y, z, natural);
            case SANDSTONE, OASIS -> DesertFalls.wall(seed, column, x, y, z, natural);
            case SAVANNA -> SavannaGround.look(seed, wall.key).rock(x, y, z);
            case ALPINE, GLACIER -> IceFalls.face(column, seed, x, y, z, natural);
            case TRAVERTINE, CAVERN -> TravertineFalls.rock(TravertineFalls.look(seed, wall.key), seed, x, y, z);
            case BASALT, COASTAL -> BasaltFalls.rock(column, x, z, wall.lowest() - 4, seed).at(y);
            default -> TemperateLook.of(seed, wall.key).rock(seed, x, y, z, WatercourseTheme.drift(seed, x, z));
        };
    }

    /** How wet the rock is, from 1 beside running water down to 0 some blocks away from it. */
    private static double damp(Wall wall, int x, int y, int z) {
        double wet = 0;
        for (int dx = -DAMP; dx <= DAMP; dx++) {
            for (int dz = -DAMP; dz <= DAMP; dz++) {
                int c = wall.index(x + dx, z + dz);
                if (c < 0 || !wall.wet[c]) continue;
                double away = Math.hypot(dx, dz);
                if (away > DAMP + 0.5 || 1 - (away - 1) / DAMP <= wet) continue;
                // Water that runs down here, or stands a little above.
                if (wall.water.get(Wall.key(c, y)) != 0 || wall.water.get(Wall.key(c, y + 1)) != 0) wet = Math.min(1, 1 - (away - 1) / DAMP);
            }
        }
        return wet;
    }

    // --- what grows on it ---

    private static void dress(WorldGenLevel level, Wall wall, int x0, int z0) {
        long seed = level.getSeed();
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                int c = wall.index(x, z);
                if (c < 0 || wall.ground[c] == WeepingWalls.OUTSIDE || wall.share[c] < 0.3) continue;
                if (wall.green) vines(level, wall, c, x, z, seed);
                if (!wall.wet[c] && !wall.cold && (wall.changed(c) || holds(wall, c))) plant(level, wall, c, x, z, seed);
            }
        }
    }

    /** Vines and lichen on the rock beside a column no water falls in. */
    private static void vines(WorldGenLevel level, Wall wall, int c, int x, int z, long seed) {
        double much = WatercourseBanks.noise(seed ^ VINE_SALT, x / 3.6, z / 3.6);
        int roll = roll(seed ^ VINE_SALT, x, z);
        for (int s = 0; s < 4; s++) {
            int[] side = WeepingWalls.SIDES[s + roll & 3];
            int n = wall.index(x + side[0], z + side[1]);
            if (n < 0 || wall.ground[n] == WeepingWalls.OUTSIDE || wall.ground[n] - wall.ground[c] < 4) continue;
            Direction rock = Direction.getApproximateNearest(side[0], 0, side[1]);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
            if (much > 0.42 - 0.3 * wall.growth && roll < 55) {
                BlockState vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(rock), true);
                int from = wall.ground[n] - roll % 3;
                for (int y = from; y > from - 2 - roll % 6 && y > wall.ground[c] + 1; y--) {
                    if (!level.getBlockState(pos.setY(y)).isAir()) break;
                    level.setBlock(pos, vine, Block.UPDATE_CLIENTS);
                }
            } else if (roll > 93) {
                int y = wall.ground[c] + 2 + roll % 5;
                BlockState lichen = Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(rock), true);
                if (y <= wall.ground[n] && level.getBlockState(pos.setY(y)).isAir() && lichen.canSurvive(level, pos)) {
                    level.setBlock(pos, lichen, Block.UPDATE_CLIENTS);
                }
            }
            return;
        }
    }

    /** Small plants on ledges and beside the pool, in groups. */
    private static void plant(WorldGenLevel level, Wall wall, int c, int x, int z, long seed) {
        BlockPos ground = new BlockPos(x, wall.ground[c], z);
        if (!level.getBlockState(ground.above()).isAir() || !WatercourseFeature.holds(level.getBlockState(ground))) return;
        double thick = WatercourseBanks.noise(seed ^ PLANT_SALT, x / 4.4, z / 4.4);
        int roll = roll(seed ^ PLANT_SALT, x, z);
        boolean ledge = foot(wall, c) <= wall.ground[c] - 3 || damp(wall, x, wall.ground[c], z) > 0;
        if (!ledge) return;
        if (wall.dry) {
            if (roll < 10 && thick > 0) grow(level, ground.above(), Blocks.FERN.defaultBlockState());
            else if (roll < 16) grow(level, ground.above(), Blocks.SHORT_DRY_GRASS.defaultBlockState());
            return;
        }
        double much = 14 + 30 * wall.growth;
        if (thick < -0.1 || roll > much) {
            if (roll > 90 && Waterscape.isBandable(level.getBlockState(ground))) grow(level, ground.above(), Blocks.MOSS_CARPET.defaultBlockState());
            return;
        }
        BlockState plant = (roll == 1 ? Blocks.AZALEA : roll % 3 == 0 ? Blocks.SHORT_GRASS : roll % 3 == 1 ? Blocks.FERN : Blocks.MOSS_CARPET)
                .defaultBlockState();
        grow(level, ground.above(), plant);
    }

    private static void grow(WorldGenLevel level, BlockPos pos, BlockState plant) {
        if (plant.canSurvive(level, pos)) level.setBlock(pos, plant, Block.UPDATE_CLIENTS);
    }

    /** A number from 0 to 99 for a position. */
    private static int roll(long seed, int x, int z) {
        return (int) ((WatercoursePlanner.mix(seed, x, z) >>> 1) % 100);
    }

    // --- once the land is complete ---

    /**
     * Closes springs that the game opened in the rock on and around a wall, which would spread over it, and takes away
     * what already ran out of them.
     */
    private static int stop(ServerLevel level, LevelChunk chunk, Wall wall, int x, int z) {
        int c = wall.index(x, z);
        boolean known = c >= 0 && wall.ground[c] != WeepingWalls.OUTSIDE;
        if (known && wall.water.get(Wall.key(c, wall.ground[c] + 1)) == WeepingWalls.LAKE) return 0;
        int stopped = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        for (int y = wall.lowest(); y <= wall.highest() + SPRINGS_OVER; y++) {
            var fluid = chunk.getBlockState(pos.setY(y)).getFluidState();
            if (fluid.isEmpty() || known && wall.water.get(Wall.key(c, y)) != 0) continue;
            if (fluid.isSource() && spring(level, pos.immutable())) {
                chunk.setBlockState(pos, WatercourseFeature.fill(chunk, pos), Block.UPDATE_SKIP_ON_PLACE);
            } else if (known && !fluid.isSource() && y > wall.ground[c]) {
                chunk.setBlockState(pos, AIR, Block.UPDATE_SKIP_ON_PLACE);
            } else {
                // What ran on past the wall dries up by itself once the game looks at it.
                if (!fluid.isSource()) {
                    chunk.getFluidTicks().schedule(new ScheduledTick<>(fluid.getType(), pos.immutable(), level.getGameTime() + 1,
                            level.nextSubTickCount()));
                }
                continue;
            }
            stopped++;
        }
        return stopped;
    }

    /** Whether water or lava lies in rock that is open to one side, as the springs of the game do, and is not the mod's own. */
    static boolean spring(ServerLevel level, BlockPos pos) {
        if (!WatercourseFeature.holds(level.getBlockState(pos.above())) || !WatercourseFeature.holds(level.getBlockState(pos.below()))) return false;
        int closed = 0;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockState next = level.getBlockState(pos.relative(side));
            if (next.getFluidState().isSource()) return false;
            if (WatercourseFeature.holds(next)) closed++;
        }
        if (closed != 3 || Era.of(level).owned(null, pos.getX(), pos.getZ(), pos.getX(), pos.getZ())) return false;
        var planner = WatercoursePlanner.of(level);
        var shapes = planner.shapesTouching(pos.getX(), pos.getZ(), pos.getX(), pos.getZ());
        if (shapes.isEmpty()) return true;
        var kind = WatercourseFeature.classify(shapes, planner.terrain(), pos.getX(), pos.getZ()).kind();
        return kind == WatercourseFeature.Kind.NONE || kind == WatercourseFeature.Kind.BANK;
    }

    /** Puts back what features of the chunks around cut into a wall's water, and returns how many blocks that took. */
    static int restore(ServerLevel level, LevelChunk chunk) {
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        int restored = 0;
        for (Wall wall : WeepingWalls.of(level).touching(x0 - SPRINGS, z0 - SPRINGS, x0 + 15 + SPRINGS, z0 + 15 + SPRINGS)) {
            FallTreasures.uncover(chunk, wall.treasures);
            int[] from = new int[256];
            Arrays.fill(from, WatercourseTrees.SKIP);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < 256; i++) {
                int c = wall.index(x0 + (i >> 4), z0 + (i & 15));
                restored += stop(level, chunk, wall, x0 + (i >> 4), z0 + (i & 15));
                if (c < 0 || !wall.changed(c) && !holds(wall, c)) continue;
                pos.set(x0 + (i >> 4), 0, z0 + (i & 15));
                from[i] = foot(wall, c);
                for (int y = wall.lowest() - 1; y <= wall.highest() + 1; y++) {
                    BlockState state = chunk.getBlockState(pos.setY(y));
                    byte kind = wall.water.get(Wall.key(c, y));
                    if (wall.held.contains(Wall.key(c, y))) {
                        if (WatercourseFeature.holds(LipSlabs.instead(level, pos))) continue;
                        chunk.setBlockState(pos, WatercourseFeature.fill(chunk, pos), Block.UPDATE_SKIP_ON_PLACE);
                    } else if (kind == WeepingWalls.STILL) {
                        // Leaves can hold water, but let none out of it.
                        if (state.getFluidState().isSourceOfType(Fluids.WATER) && !state.is(BlockTags.LEAVES) || state.is(BlockTags.ICE)) continue;
                        chunk.setBlockState(pos, WATER, Block.UPDATE_SKIP_ON_PLACE);
                    } else if (kind == WeepingWalls.SPILL || kind == WeepingWalls.FALLING) {
                        if (state == state(kind)) continue;
                        chunk.setBlockState(pos, state(kind), Block.UPDATE_SKIP_ON_PLACE);
                        chunk.getFluidTicks().schedule(new ScheduledTick<>(Fluids.FLOWING_WATER, pos.immutable(), level.getGameTime(),
                                level.nextSubTickCount()));
                    } else continue;
                    restored++;
                }
            }
            restored += WatercourseTrees.tidy(level, chunk, from);
            for (int i = 0; i < 256; i++) {
                int c = wall.index(x0 + (i >> 4), z0 + (i & 15));
                if (c >= 0 && wall.wet[c]) LipSlabs.lay(level, chunk, i >> 4, i & 15, wall.lowest(), wall.highest() + 1);
            }
        }
        return restored;
    }
}
