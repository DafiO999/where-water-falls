package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.Fluids;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Plate 04: a single curtain inside a horseshoe of undercut basalt columns. */
record BasaltAmphitheaterFeature() implements Feature {
    static final MapCodec<BasaltAmphitheaterFeature> CODEC = MapCodec.unit(new BasaltAmphitheaterFeature());
    private static final int DROP = 28;
    private static final int CURTAIN = -10;
    private static final int HEAD = -20;
    private static final int TAIL = 21;
    private static final int RADIUS = 22;
    private static final int HALF_LIP = 2;
    private static final int INVALID = Integer.MIN_VALUE;
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final List<Direction> HORIZONTAL = Direction.Plane.HORIZONTAL.stream().toList();

    @Override
    public MapCodec<BasaltAmphitheaterFeature> codec() {
        return CODEC;
    }

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) return false;
        ChunkPos chunk = ChunkPos.containing(origin);
        BlockPos center = new BlockPos(chunk.getMiddleBlockX(), 0, chunk.getMiddleBlockZ());
        var biome = level.getBiome(center.atY(surface(level, center)));
        if (!WaterfallBiomes.rockySlope(biome)) return false;

        List<Site> sites = new ArrayList<>();
        long seed = random.nextLong();
        for (Direction down : HORIZONTAL) {
            Site axis = new Site(center, down, 0);
            int head = ground(level, axis.column(0, -16));
            int foot = ground(level, axis.column(0, 17));
            int left = ground(level, axis.column(-17, -5));
            int right = ground(level, axis.column(17, -5));
            if (head == INVALID || foot == INVALID || left == INVALID || right == INVALID) continue;
            int shoulder = Math.min(left, right);
            int pool = Math.max(level.getSeaLevel() + 1, Math.max(foot - 16, Math.min(head, shoulder + 5) - 29));
            if (head < pool + DROP - 5 || shoulder < pool + 14 || foot < pool - 4) continue;
            if (head - foot < 9 || head > pool + 52 || pool - 6 <= level.getMinY()) continue;
            BlockPos feeder = axis.column(0, -15).atY(pool + DROP);
            if (level.getBiome(feeder).value().coldEnoughToSnow(feeder, level.getSeaLevel())) continue;
            double cost = Math.abs(foot - pool - 5) + Math.abs(head - pool - 29)
                    + Math.abs(shoulder - pool - 23) * 0.7 + random.nextDouble();
            sites.add(new Site(center.atY(pool), down, cost));
        }
        if (sites.isEmpty()) return false;
        sites.sort(Comparator.comparingDouble(Site::cost));
        List<BoundingBox> reserved = new ArrayList<>(SculptedFallFeature.protectedAreas(level, chunk, 1));
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                reserved.addAll(WaterfallEffects.footprints(level.getChunk(chunk.x() + x, chunk.z() + z)));
            }
        }
        for (Site site : sites) {
            // A spring or cave can sit behind the lip. In that case retain the back wall
            // and use the shallower recesses already formed by the side columns.
            if (new Builder(level, site, seed, true).build(reserved)
                    || new Builder(level, site, seed, false).build(reserved)) return WaterfallSpacing.claim(level, chunk);
        }
        return false;
    }

    private record Site(BlockPos foot, Direction down, double cost) {
        BlockPos column(int side, int row) {
            return foot.relative(down, row).relative(down.getCounterClockWise(), side);
        }
    }

    private static int surface(WorldGenLevel level, BlockPos pos) {
        Heightmap.Types map = level instanceof Level ? Heightmap.Types.WORLD_SURFACE : Heightmap.Types.WORLD_SURFACE_WG;
        return level.getHeight(map, pos.getX(), pos.getZ()) - 1;
    }

    private static int ground(WorldGenLevel level, BlockPos column) {
        int top = surface(level, column);
        for (int y = top; y > Math.max(top - 30, level.getMinY()); y--) {
            BlockState state = level.getBlockState(column.atY(y));
            if (terrain(state)) return y;
            if (!(state.isAir() || state.is(BlockTags.LOGS) || SculptedFallFeature.isVegetation(state))) break;
        }
        return INVALID;
    }

    private static boolean terrain(BlockState state) {
        return SpringWaterfallFeature.isTerrain(state) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL)
                || state.is(Blocks.BASALT) || state.is(Blocks.POLISHED_BASALT) || state.is(Blocks.SMOOTH_BASALT)
                || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.INFESTED_STONE)
                || state.is(Blocks.COAL_ORE) || state.is(Blocks.EMERALD_ORE) || state.is(Blocks.COPPER_ORE)
                || state.is(BlockTags.IRON_ORES);
    }

    private static double squared(double value) {
        return value * value;
    }

    private static boolean feeder(int side, int row) {
        return Math.abs(side) <= HALF_LIP && row >= HEAD && row < CURTAIN;
    }

    private static final class Builder {
        private final WorldGenLevel level;
        private final Site site;
        private final long seed;
        private final boolean recessedCurtain;
        private final Map<BlockPos, BlockState> edits = new HashMap<>();
        private final List<BlockPos> water = new ArrayList<>();
        private final List<BlockPos> falls = new ArrayList<>();
        private final List<BlockPos> greenLedges = new ArrayList<>();
        private final Set<BlockPos> shapedRock = new HashSet<>();

        Builder(WorldGenLevel level, Site site, long seed, boolean recessedCurtain) {
            this.level = level;
            this.site = site;
            this.seed = seed;
            this.recessedCurtain = recessedCurtain;
        }

        boolean build(List<BoundingBox> reserved) {
            for (int side = -RADIUS; side <= RADIUS; side++) {
                for (int row = HEAD - 1; row <= TAIL; row++) {
                    if (!planColumn(side, row)) return false;
                }
            }
            if (!removeDetachedRock()) return false;
            dressLedges();
            BoundingBox bounds = BoundingBox.encapsulatingPositions(edits.keySet()).orElse(null);
            if (bounds == null || reserved.stream().anyMatch(bounds.inflatedBy(1)::intersects)
                    || !edits.keySet().stream().allMatch(level::ensureCanWrite)
                    || !water.stream().allMatch(this::contained)) return false;

            edits.forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS));
            WaterfallCanopy.record(level, edits);
            falls.forEach(pos -> level.scheduleTick(pos, Fluids.FLOWING_WATER, 0));
            for (int side = -HALF_LIP; side <= HALF_LIP; side++) {
                level.scheduleTick(site.column(side, CURTAIN - 1).above(DROP), Fluids.WATER, 0);
            }
            BlockPos impact = site.column(0, CURTAIN).above();
            WaterfallEffects.addImpacts(level.getChunk(impact),
                    List.of(new WaterfallEffects.Impact(impact, 2 * HALF_LIP + 1, DROP, site.down)));
            for (int cx = bounds.minX() >> 4; cx <= bounds.maxX() >> 4; cx++) {
                for (int cz = bounds.minZ() >> 4; cz <= bounds.maxZ() >> 4; cz++) {
                    WaterfallEffects.addFootprint(level.getChunk(cx, cz), bounds);
                }
            }
            if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                LogUtils.getLogger().info("Generated basalt amphitheater facing {} at {}{}", site.down,
                        site.foot.toShortString(), recessedCurtain ? " with an open recess behind the curtain" : "");
            }
            return true;
        }

        private boolean planColumn(int side, int row) {
            BlockPos column = site.column(side, row);
            int pool = site.foot.getY();
            int ground = ground(level, column);
            int depth = poolDepth(side, row);
            boolean wet = depth > 0 || feeder(side, row);
            boolean nearBowl = row >= CURTAIN - 4 && row <= TAIL
                    && (bowl(side, row, 3) || bowl(side, row, 16) || nearWall(side, row, 3) || nearWall(side, row, 16));
            if (ground == INVALID) return !wet && !nearBowl;
            int natural = ground - pool;
            if (depth > 0 && (natural < -4 || natural > 46)) return false;
            if (feeder(side, row) && (natural < DROP - 6 || natural > DROP + 22)) return false;
            int rim = 29 + columnRoll(side, row, 3) - Math.max(0, row - 1);
            int top = Math.max(natural + 2, DROP + 1);
            for (int y = -7; y <= top; y++) {
                BlockState state = shape(side, row, y, natural, rim, depth);
                if (state == null) continue;
                BlockPos pos = column.atY(pool + y);
                if (pos.getY() <= level.getMinY() || pos.getY() >= level.getMaxY()) return false;
                if (state.isSolidRender()) shapedRock.add(pos);
                BlockState old = level.getBlockState(pos);
                if (old.equals(state)) continue;
                if (!old.getFluidState().isEmpty()
                        || !(old.isAir() || terrain(old) || SculptedFallFeature.isVegetation(old))) return false;
                if (state.isAir() && !old.isAir()) {
                    for (Direction direction : Direction.values()) {
                        if (!level.getFluidState(pos.relative(direction)).isEmpty()) return false;
                    }
                }
                edits.put(pos, state);
                if (state == WATER) water.add(pos);
                if (state == FALL) falls.add(pos);
                if (state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.GRASS_BLOCK)) greenLedges.add(pos);
            }
            return true;
        }

        private BlockState shape(int side, int row, int y, int natural, int rim, int depth) {
            if (row == CURTAIN && Math.abs(side) <= HALF_LIP && y > 0 && y <= DROP) return FALL;
            if (feeder(side, row) && y == DROP - 1) return Blocks.BASALT.defaultBlockState();
            if (depth > 0 && y >= -depth && y <= 2 && shoreBoulder(side, row, y)) return rubble(side, row, y);
            if (open(side, row, y, depth)) {
                if (y <= 0 || feeder(side, row) && y == DROP) return WATER;
                return AIR;
            }
            if (depth > 0 && y == -depth) {
                return (broadRoll(side, row, 4, 5) < 3 ? Blocks.GRAVEL : Blocks.COBBLED_DEEPSLATE)
                        .defaultBlockState();
            }
            if (depth > 0 && y == -depth - 1) return Blocks.COBBLED_DEEPSLATE.defaultBlockState();

            boolean wall = nearWall(side, row, y);
            boolean seal = touchesWater(side, row, y);
            int crown = Math.min(rim, natural + 7);
            if (seal || wall && y <= crown) {
                if (!seal && y == crown) {
                    int cover = broadRoll(side, row, 7, 7);
                    if (cover < 2) return Blocks.GRASS_BLOCK.defaultBlockState();
                    if (cover < 5) return Blocks.MOSS_BLOCK.defaultBlockState();
                }
                if (row > 5 && y <= 4) return rubble(side, row, y);
                if (!seal && y > 2 && y < 23 && broadRoll(side, row, y / 2 + 17, 13) == 0
                        && columnRoll(side, row, 7) < 4) {
                    return Blocks.MOSS_BLOCK.defaultBlockState();
                }
                if (!seal && chippedCourse(side, row, y)) {
                    if (columnRoll(side, row, 5) == 0) return Blocks.TUFF.defaultBlockState();
                    if (columnRoll(side, row, 5) <= 2) return Blocks.SMOOTH_BASALT.defaultBlockState();
                    Direction.Axis grain = columnRoll(side, row, 4) < 2 ? Direction.Axis.X : Direction.Axis.Z;
                    return Blocks.BASALT.defaultBlockState().setValue(BlockStateProperties.AXIS, grain);
                }
                int grain = rockRoll((int) Math.floor(columnCenter(side) * 2), Math.floorDiv(row, 2), 4, 5);
                return (grain < 3 ? Blocks.BASALT : Blocks.POLISHED_BASALT).defaultBlockState();
            }
            if (wall && y > rim && y <= natural + 2) return AIR;
            return null;
        }

        private boolean shoreBoulder(int side, int row, int y) {
            double left = squared((side + 13) / 2.9) + squared((row - 13) / 2.8);
            double right = squared((side - 14) / 2.5) + squared((row - 10) / 3.0);
            double fragment = squared((side + 9) / 1.7) + squared((row - 16) / 1.8);
            double scatter = Math.min(Math.min(left, right), fragment + 0.43);
            return scatter + squared(Math.max(0, y) / 2.8) < 0.94 + columnRoll(side, row, 7) * 0.025;
        }

        private BlockState rubble(int side, int row, int y) {
            int piece = broadRoll(side, row, y / 2 + 53, 9);
            if (y >= 1 && piece < 2) return Blocks.MOSS_BLOCK.defaultBlockState();
            if (piece < 4) return Blocks.TUFF.defaultBlockState();
            if (piece == 4) return Blocks.SMOOTH_BASALT.defaultBlockState();
            return Blocks.COBBLED_DEEPSLATE.defaultBlockState();
        }

        private boolean open(int side, int row, int y, int depth) {
            if (y <= 0) return depth > 0 && y > -depth;
            if (feeder(side, row) && y >= DROP) return true;
            if (Math.abs(side) <= HALF_LIP + 1) {
                if (row > CURTAIN && row <= CURTAIN + 3) return true;
                // Cut a gap behind the curtain while leaving the lip thick enough to hold the feeder.
                if (recessedCurtain && (row == CURTAIN - 1 && y <= DROP - 3 || row == CURTAIN - 2 && y <= 12)) {
                    return true;
                }
            }
            return bowl(side, row, y);
        }

        private boolean bowl(int side, int row, int y) {
            if (row < CURTAIN - 3 || row > TAIL || Math.abs(side) >= RADIUS) return false;
            double s = columnCenter(side);
            double r = 2 * Math.floorDiv(row, 2) + 0.5;
            int end = 7 + columnRoll(side, row, 8);
            double radius = 0.98 + columnRoll(side, row, 4) * 0.017 + (y < end ? 0.13 : 0);
            // Shallow joints break a few columns without changing the rim or the shape of the bowl.
            if (chippedCourse(side, row, y)) radius += 0.035;
            radius += 0.052 * TerrainBlend.bedding(seed, side, row, y);
            double curve = squared(s / 18.7) + squared(Math.min(0, r - 3) / 12.5);
            if (curve >= radius * radius) return false;
            int bank = row > 5 ? (int) (Math.max(0, Math.abs(side) - 12) * (row - 5) / 9.0) : 0;
            int beach = Math.max(0, row - 18);
            return y > Math.max(bank, beach * beach);
        }

        private double columnCenter(int side) {
            int group = Math.floorDiv(side, 6);
            int start = group * 6;
            int offset = side - start;
            int split = rockRoll(group, 0, 59, 7);
            // Mix narrow and broad columns among the original pairs, keeping each cluster the same width.
            int first = split == 0 ? 1 : split <= 2 ? 3 : 2;
            int second = first == 1 ? 3 : first == 3 ? 1 : 2;
            if (offset < first) return start + (first - 1) * 0.5;
            if (offset < first + second) return start + first + (second - 1) * 0.5;
            return start + 4.5;
        }

        private boolean chippedCourse(int side, int row, int y) {
            if (y < 3 || y > 24) return false;
            int joint = y + columnRoll(side, row, 7);
            return (joint % 9 == 0 || joint % 9 == 1)
                    && broadRoll(side, row, joint / 9 + 31, 5) < 2;
        }

        private boolean nearWall(int side, int row, int y) {
            if (y <= 0 || bowl(side, row, y)) return false;
            return bowl(side - 1, row, y) || bowl(side + 1, row, y)
                    || bowl(side, row - 1, y) || bowl(side, row + 1, y);
        }

        private int poolDepth(int side, int row) {
            double shape = squared((side + 0.5) / 19) + squared((row - 3) / 15.7);
            if (row < CURTAIN || row > 18 || shape >= 1) return 0;
            return Math.clamp((int) Math.round(2 + 3 * Math.exp(-(side * side + squared(row + 8)) / 115)), 2, 5);
        }

        private boolean touchesWater(int side, int row, int y) {
            if (y == DROP) {
                return feeder(side - 1, row) || feeder(side + 1, row)
                        || feeder(side, row - 1) || feeder(side, row + 1);
            }
            if (y > 0) return false;
            return poolDepth(side - 1, row) > -y || poolDepth(side + 1, row) > -y
                    || poolDepth(side, row - 1) > -y || poolDepth(side, row + 1) > -y;
        }

        private int columnRoll(int side, int row, int limit) {
            return rockRoll(Math.floorDiv(side, 2), Math.floorDiv(row, 2), 0, limit);
        }

        private int broadRoll(int side, int row, int salt, int limit) {
            return rockRoll(Math.floorDiv(side + 2, 4), Math.floorDiv(row - 1, 4), salt, limit);
        }

        private int rockRoll(int x, int z, int salt, int limit) {
            long hash = seed ^ x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL
                    ^ salt * 0x165667B19E3779F9L;
            hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
            return Math.floorMod(hash ^ (hash >>> 27), limit);
        }

        private void dressLedges() {
            for (BlockPos pos : greenLedges) {
                BlockPos plant = pos.above();
                if (!planned(plant).isAir() || plant.getY() >= level.getMaxY()) continue;
                int cover = rockRoll(pos.getX(), pos.getZ(), pos.getY(), 9);
                if (cover > 2) continue;
                if (planned(pos).is(Blocks.MOSS_BLOCK)) {
                    edits.put(plant, Blocks.MOSS_CARPET.defaultBlockState());
                } else if (planned(pos).is(Blocks.GRASS_BLOCK)) {
                    edits.put(plant, (cover == 0 ? Blocks.FERN : Blocks.SHORT_GRASS).defaultBlockState());
                }
            }
        }

        private boolean removeDetachedRock() {
            Set<BlockPos> detached = new HashSet<>(shapedRock);
            ArrayDeque<BlockPos> supported = new ArrayDeque<>();
            for (BlockPos rock : shapedRock) {
                for (Direction direction : Direction.values()) {
                    BlockPos neighbor = rock.relative(direction);
                    if (!shapedRock.contains(neighbor) && planned(neighbor).isSolidRender()) {
                        detached.remove(rock);
                        supported.add(rock);
                        break;
                    }
                }
            }
            while (!supported.isEmpty()) {
                BlockPos rock = supported.removeFirst();
                for (Direction direction : Direction.values()) {
                    BlockPos neighbor = rock.relative(direction);
                    if (detached.remove(neighbor)) supported.add(neighbor);
                }
            }
            for (BlockPos pos : detached) {
                if (!level.getBlockState(pos).isAir()) {
                    for (Direction direction : Direction.values()) {
                        if (!level.getFluidState(pos.relative(direction)).isEmpty()) return false;
                    }
                }
                edits.put(pos, AIR);
            }
            return true;
        }

        private BlockState planned(BlockPos pos) {
            BlockState state = edits.get(pos);
            return state != null ? state : level.getBlockState(pos);
        }

        private boolean contained(BlockPos pos) {
            if (!holds(planned(pos.below()))) return false;
            for (Direction direction : HORIZONTAL) {
                if (!holds(planned(pos.relative(direction)))) return false;
            }
            return true;
        }

        private static boolean holds(BlockState state) {
            return state.is(Blocks.WATER) || state.isSolidRender();
        }
    }
}
