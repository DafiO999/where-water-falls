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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Plate 08: a broad plateau river divided by rock promontories above a gorge. */
record SavannaTerracesFeature() implements Feature {
    static final MapCodec<SavannaTerracesFeature> CODEC = MapCodec.unit(new SavannaTerracesFeature());
    private static final int RADIUS = 22;
    private static final int HEAD = -19;
    private static final int UPPER = 22;
    private static final int TERRACE = 18;
    private static final int LOWER = 11;
    private static final int NONE = Integer.MIN_VALUE;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final List<Block> STRATA = List.of(Blocks.TERRACOTTA, Blocks.DYED_TERRACOTTA.orange(),
            Blocks.RED_SANDSTONE, Blocks.DYED_TERRACOTTA.orange(), Blocks.TERRACOTTA, Blocks.RED_SANDSTONE);
    private static final List<Direction> HORIZONTAL = Direction.Plane.HORIZONTAL.stream().toList();

    @Override
    public MapCodec<SavannaTerracesFeature> codec() {
        return CODEC;
    }

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) return false;
        ChunkPos chunk = ChunkPos.containing(origin);
        BlockPos center = new BlockPos(chunk.getMiddleBlockX(), 0, chunk.getMiddleBlockZ());
        var biome = level.getBiome(center.atY(surface(level, center)));
        if (!WaterfallBiomes.savanna(biome)) return false;

        int size = 2 * RADIUS + 1;
        int[][] heights = new int[size][size];
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int z = -RADIUS; z <= RADIUS; z++) {
                heights[x + RADIUS][z + RADIUS] = ground(level, center.offset(x, 0, z));
            }
        }

        Layout layout = new Layout(random.nextLong());
        List<Site> sites = new ArrayList<>();
        for (Direction down : HORIZONTAL) {
            Site axis = new Site(center, down, 0);
            int head = height(heights, axis, 0, -14);
            int foot = height(heights, axis, 0, 9);
            if (head == NONE || foot == NONE || head - foot < 8 || head - foot > 39) continue;
            int target = (2 * (head - UPPER + 1) + foot + 1) / 3;
            for (int pool = target - 3; pool <= target + 3; pool += 2) {
                if (pool <= level.getSeaLevel() + 1) continue;
                double cost = fit(heights, axis, pool, layout);
                if (cost <= 14) sites.add(new Site(center.atY(pool), down, cost + random.nextDouble() * 0.15));
            }
        }
        if (sites.isEmpty()) return false;
        sites.sort(Comparator.comparingDouble(Site::cost));
        List<BoundingBox> reserved = new ArrayList<>(SculptedFallFeature.protectedAreas(level, chunk, 1));
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                reserved.addAll(WaterfallEffects.footprints(level.getChunk(chunk.x() + x, chunk.z() + z)));
            }
        }
        for (int i = 0; i < Math.min(6, sites.size()); i++) {
            if (new Builder(level, sites.get(i), heights, layout).build(reserved)) return WaterfallSpacing.claim(level, chunk);
        }
        return false;
    }

    private record Site(BlockPos pool, Direction down, double cost) {
        BlockPos at(int side, int row) {
            return pool.relative(down, row).relative(down.getCounterClockWise(), side);
        }
    }

    private record Reach(int surface, int bed) {}

    private static double fit(int[][] heights, Site axis, int pool, Layout layout) {
        double error = 0;
        int count = 0;
        for (int side = -20; side <= 20; side += 2) {
            for (int row = HEAD; row <= 17; row += 2) {
                Reach water = layout.water(side, row);
                if (water == null) continue;
                int ground = height(heights, axis, side, row);
                if (ground == NONE) return Double.POSITIVE_INFINITY;
                int delta = pool + water.bed - ground;
                if (delta > 17 || delta < -37) return Double.POSITIVE_INFINITY;
                error += delta > 0 ? delta * 1.7 : -delta;
                count++;
            }
        }
        return error / count;
    }

    private static int height(int[][] heights, Site site, int side, int row) {
        BlockPos col = site.at(side, row);
        return heights[col.getX() - site.pool.getX() + RADIUS][col.getZ() - site.pool.getZ() + RADIUS];
    }

    private static int surface(WorldGenLevel level, BlockPos column) {
        Heightmap.Types type = level instanceof Level ? Heightmap.Types.WORLD_SURFACE : Heightmap.Types.WORLD_SURFACE_WG;
        return level.getHeight(type, column.getX(), column.getZ()) - 1;
    }

    private static int ground(WorldGenLevel level, BlockPos column) {
        int top = surface(level, column);
        for (int y = top; y >= Math.max(level.getMinY(), top - 20); y--) {
            BlockState state = level.getBlockState(column.atY(y));
            if (terrain(state)) return y;
            if (!(state.isAir() || state.is(BlockTags.LOGS) || SculptedFallFeature.isVegetation(state))) break;
        }
        return NONE;
    }

    private static boolean terrain(BlockState state) {
        return SpringWaterfallFeature.isTerrain(state) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.CLAY)
                || state.is(Blocks.COBBLESTONE) || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.COAL_ORE)
                || state.is(Blocks.EMERALD_ORE) || state.is(Blocks.INFESTED_STONE)
                || state.is(BlockTags.IRON_ORES) || state.is(BlockTags.COPPER_ORES);
    }

    private static final class Layout {
        private final long seed;
        private final Reach[][] reaches = new Reach[2 * RADIUS + 1][2 * RADIUS + 1];
        private final int[][] rocks = new int[2 * RADIUS + 1][2 * RADIUS + 1];
        private final int[] upper = new int[2 * RADIUS + 1];
        private final int[] middle = new int[2 * RADIUS + 1];

        Layout(long seed) {
            this.seed = seed;
            double phase = Math.floorMod(seed, 32);
            for (int side = -RADIUS; side <= RADIUS; side++) {
                int tooth = roll(Math.floorDiv(side + 2, 4), 11, 4) - 2;
                int rim = -1 + (int) Math.round(1.5 * Math.sin(side * 0.32 + phase)) + tooth;
                middle[side + RADIUS] = rim;
                upper[side + RADIUS] = rim - 5 - roll(Math.floorDiv(side, 5), 24, 2);
                for (int row = -RADIUS; row <= RADIUS; row++) {
                    int rock = landform(side, row);
                    rocks[side + RADIUS][row + RADIUS] = rock;
                    if (rock == NONE) reaches[side + RADIUS][row + RADIUS] = reach(side, row);
                }
            }
        }

        Reach water(int side, int row) {
            return Math.abs(side) <= RADIUS && Math.abs(row) <= RADIUS ? reaches[side + RADIUS][row + RADIUS] : null;
        }

        int rock(int side, int row) {
            return rocks[side + RADIUS][row + RADIUS];
        }

        private int lowerLip(int side) {
            int rim = middle[side + RADIUS];
            boolean ledge = side < -8 || side >= -4 && side <= 1 || side >= 11;
            return ledge ? rim + 3 + roll(Math.floorDiv(side, 4), 18, 2) : rim;
        }

        private int outerBank(int side) {
            return 12 + (int) Math.round(1.4 * Math.sin(side * 0.25)) - Math.max(0, Math.abs(side) - 16) / 2;
        }

        private Reach reach(int side, int row) {
            int rim = middle[side + RADIUS];
            int low = lowerLip(side);
            if (Math.abs(side) <= 17 && row >= HEAD) {
                if (row < upper[side + RADIUS]) {
                    int half = Math.min(17, 10 + (row - HEAD) * 2);
                    return Math.abs(side) <= half ? new Reach(UPPER, UPPER - (row < -16 ? 2 : 1)) : null;
                }
                if (row < rim) return new Reach(TERRACE, TERRACE - 2);
                if (row < low) return new Reach(LOWER, LOWER - 1);
            }
            if (Math.abs(side) > 20 || row < low || row > outerBank(side)) return null;
            if (Math.abs(side) >= 19 && row < low + 2) return null;
            int surface = side <= 15 ? 0 : side <= 18 ? -1 : -2;
            return new Reach(surface, surface - 3);
        }

        private int landform(int side, int row) {
            int rim = middle[side + RADIUS];
            int crest = upper[side + RADIUS];
            boolean ridge = Math.abs(side + 10) <= 1 || Math.abs(side) <= 1 || Math.abs(side - 10) <= 1;
            if (ridge && row >= crest - 1 && row <= rim + 1) {
                return UPPER + 1 + roll(Math.floorDiv(side + 1, 3), Math.floorDiv(row, 3), 3);
            }
            if (row >= HEAD + 1 && row < crest - 1) {
                double island = Math.min(ellipse(side, row, -6, -14, 2.6, 2.4),
                        ellipse(side, row, 7, -16, 2.9, 1.9));
                if (island < 1) return UPPER + 1 + (island < 0.36 ? 1 : 0);
            }
            if (row >= lowerLip(side) + 2 && row <= outerBank(side)) {
                double boulder = Math.min(ellipse(side, row, 6, 7, 1.8, 2.3),
                        Math.min(ellipse(side, row, -12, 9, 1.8, 1.6), ellipse(side, row, 16, 8, 1.6, 1.6)));
                if (boulder < 1) return boulder < 0.32 ? 2 : 1;
            }
            return NONE;
        }

        private static double ellipse(int side, int row, int x, int z, double rx, double rz) {
            double a = (side - x) / rx;
            double b = (row - z) / rz;
            return a * a + b * b;
        }

        int roll(int side, int row, int limit) {
            long hash = seed ^ side * 0x9E3779B97F4A7C15L ^ row * 0xC2B2AE3D27D4EB4FL;
            hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
            return Math.floorMod(hash ^ (hash >>> 27), limit);
        }
    }

    private static final class Builder {
        private final WorldGenLevel level;
        private final Site site;
        private final int[][] heights;
        private final Layout layout;
        private final Map<BlockPos, BlockState> edits = new HashMap<>();
        private final List<BlockPos> sources = new ArrayList<>();
        private final List<BlockPos> curtains = new ArrayList<>();
        private final List<BlockPos> grass = new ArrayList<>();

        Builder(WorldGenLevel level, Site site, int[][] heights, Layout layout) {
            this.level = level;
            this.site = site;
            this.heights = heights;
            this.layout = layout;
        }

        boolean build(List<BoundingBox> reserved) {
            for (int side = -RADIUS; side <= RADIUS; side++) {
                for (int row = -RADIUS; row <= RADIUS; row++) {
                    if (!planColumn(side, row)) return false;
                }
            }
            if (!sources.stream().allMatch(this::contained)) return false;
            dress();
            BoundingBox bounds = BoundingBox.encapsulatingPositions(edits.keySet()).orElse(null);
            if (bounds == null || reserved.stream().anyMatch(bounds.inflatedBy(1)::intersects)
                    || !edits.keySet().stream().allMatch(level::ensureCanWrite)) return false;

            edits.forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS));
            WaterfallCanopy.record(level, edits);
            curtains.forEach(pos -> level.scheduleTick(pos, Fluids.FLOWING_WATER, 0));
            sources.forEach(pos -> level.scheduleTick(pos, Fluids.WATER, 0));
            for (int side : new int[]{-15, -5, 5, 14}) {
                int row = layout.lowerLip(side);
                Reach water = layout.water(side, row);
                if (water == null) continue;
                int drop = neighboringTop(side, row, water.surface) - water.surface;
                if (drop >= 3) {
                    BlockPos impact = site.at(side, row).above(water.surface + 1);
                    WaterfallEffects.addImpacts(level.getChunk(impact),
                            List.of(new WaterfallEffects.Impact(impact, 5, drop, site.down)));
                }
            }
            for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++) {
                for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++) {
                    WaterfallEffects.addFootprint(level.getChunk(x, z), bounds);
                }
            }
            if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                LogUtils.getLogger().info("Generated savanna terraces facing {} at {}",
                        site.down, site.pool.toShortString());
            }
            return true;
        }

        private boolean planColumn(int side, int row) {
            Reach water = layout.water(side, row);
            int rock = layout.rock(side, row);
            int distance = 4;
            int bank = NONE;
            if (water == null) {
                for (int ds = -3; ds <= 3; ds++) {
                    for (int dr = -3; dr <= 3; dr++) {
                        int d = Math.abs(ds) + Math.abs(dr);
                        if (d > distance) continue;
                        Reach neighbor = layout.water(side + ds, row + dr);
                        if (neighbor == null) continue;
                        bank = d < distance ? neighbor.surface : Math.max(bank, neighbor.surface);
                        distance = d;
                    }
                }
                if (bank == NONE && rock == NONE) return true;
            }
            int oldHeight = height(heights, site, side, row);
            if (oldHeight == NONE) return water == null && distance > 1 && rock == NONE;
            int natural = oldHeight - site.pool.getY();
            int floor = natural;
            int highWater = NONE;
            if (water != null) {
                floor = water.bed;
                highWater = neighboringTop(side, row, water.surface);
                if (floor - natural > 19 || natural - floor > 39) return false;
            } else if (bank != NONE) {
                int shore = bank + 1 + layout.roll(Math.floorDiv(side, 3), Math.floorDiv(row, 3), 3);
                if (row > layout.outerBank(side) && bank <= 0) shore += 2;
                if (distance > 1) shore += (int) Math.round(2.4 * TerrainBlend.bedding(layout.seed, side, row, shore));
                double blend = TerrainBlend.falloff(layout.seed, side, row, (4 - distance) / 3.0);
                floor = TerrainBlend.height(natural, shore, blend);
                if (distance == 1) floor = Math.max(floor, bank);
            }
            if (rock != NONE) floor = Math.max(rock, distance == 1 ? bank : rock);

            BlockPos column = site.at(side, row);
            int start = Math.min(natural + 1, floor - 1);
            int top = Math.max(Math.max(natural + 2, floor + 1), highWater + 1);
            for (int y = start; y <= top; y++) {
                BlockPos pos = column.above(y);
                BlockState state = shape(side, row, y, floor, water, highWater, rock);
                if (!plan(pos, state)) return false;
            }
            return true;
        }

        private int neighboringTop(int side, int row, int fallback) {
            int top = fallback;
            for (Direction dir : HORIZONTAL) {
                Reach other = layout.water(side + dir.getStepX(), row + dir.getStepZ());
                if (other != null) top = Math.max(top, other.surface);
            }
            return top;
        }

        private BlockState shape(int side, int row, int y, int floor, Reach water, int highWater, int rock) {
            if (water != null && y > floor) {
                if (y <= water.surface) return WATER;
                if (y <= highWater) return FALL;
                return AIR;
            }
            if (y > floor) return AIR;
            if (water == null && y == floor) {
                int cover = layout.roll(Math.floorDiv(side, 2), Math.floorDiv(row, 2), 10);
                if (floor >= 3 && cover < 7) return Blocks.GRASS_BLOCK.defaultBlockState();
                if (floor >= 3 && cover < 9) return Blocks.COARSE_DIRT.defaultBlockState();
                if (rock != NONE && floor < 3 && cover < 6) return Blocks.COBBLESTONE.defaultBlockState();
                if (floor < 3 && cover < 2) return Blocks.GRAVEL.defaultBlockState();
            }
            if (water == null && y == floor - 1 && floor > 3) return Blocks.COARSE_DIRT.defaultBlockState();
            if (water != null && y == floor && floor < 2 && layout.roll(side, row, 5) < 2) {
                return Blocks.COBBLESTONE.defaultBlockState();
            }
            int seam = (int) Math.round(Math.sin(side * 0.21 + row * 0.14));
            return STRATA.get(Math.floorMod(Math.floorDiv(y + seam, 3), STRATA.size())).defaultBlockState();
        }

        private boolean plan(BlockPos pos, BlockState state) {
            if (!level.isInsideBuildHeight(pos)) return false;
            BlockState old = level.getBlockState(pos);
            if (!old.getFluidState().isEmpty()
                    || !(old.isAir() || terrain(old) || SculptedFallFeature.isVegetation(old))) return false;
            if (state.isAir() && !old.isAir()) {
                for (Direction direction : Direction.values()) {
                    if (!level.getFluidState(pos.relative(direction)).isEmpty()) return false;
                }
            }
            if (state == WATER) sources.add(pos);
            else if (state == FALL) curtains.add(pos);
            else if (state.is(Blocks.GRASS_BLOCK)) grass.add(pos);
            if (!old.equals(state)) edits.put(pos, state);
            return true;
        }

        private BlockState planned(BlockPos pos) {
            BlockState block = edits.get(pos);
            return block == null ? level.getBlockState(pos) : block;
        }

        private boolean contained(BlockPos pos) {
            if (!holds(planned(pos.below()))) return false;
            for (Direction side : HORIZONTAL) {
                if (!holds(planned(pos.relative(side)))) return false;
            }
            return true;
        }

        private static boolean holds(BlockState state) {
            return state.isSolidRender() || state.is(Blocks.WATER);
        }

        private void dress() {
            acacia(-19, -14, -1);
            acacia(19, -14, -1);
            acacia(-10, layout.middle[-10 + RADIUS], 1);
            acacia(10, layout.middle[10 + RADIUS], 1);
            for (BlockPos pos : grass) {
                BlockPos plant = pos.above();
                int cover = layout.roll(pos.getX(), pos.getZ(), 13);
                if (cover < 3 && planned(plant).isAir()) {
                    edits.put(plant, (cover == 0 ? Blocks.SHORT_DRY_GRASS : Blocks.SHORT_GRASS).defaultBlockState());
                }
            }
        }

        private void acacia(int side, int row, int lean) {
            BlockPos col = site.at(side, row);
            BlockPos root = null;
            for (int y = UPPER + 5; y >= TERRACE; y--) {
                BlockPos pos = col.above(y);
                if (planned(pos).is(Blocks.GRASS_BLOCK) && planned(pos.above()).isAir()) {
                    root = pos;
                    break;
                }
                if (!planned(pos).isAir()) return;
            }
            if (root == null) return;
            Map<BlockPos, BlockState> tree = new HashMap<>();
            BlockState log = Blocks.ACACIA_LOG.defaultBlockState();
            BlockState leaves = Blocks.ACACIA_LEAVES.defaultBlockState().setValue(BlockStateProperties.PERSISTENT, true);
            Direction bend = lean > 0 ? site.down : site.down.getOpposite();
            for (int y = 1; y <= 3; y++) tree.put(root.above(y), log);
            BlockPos fork = root.relative(bend).above(3);
            tree.put(fork, log.setValue(BlockStateProperties.AXIS, bend.getAxis()));
            tree.put(fork.above(), log);
            BlockPos crown = fork.relative(bend).above(2);
            for (int x = -2; x <= 2; x++) {
                for (int z = -2; z <= 2; z++) {
                    if (Math.abs(x) + Math.abs(z) < 4) tree.put(crown.offset(x, 0, z), leaves);
                    if (Math.abs(x) + Math.abs(z) < 2) tree.put(crown.offset(x, 1, z), leaves);
                }
            }
            if (tree.keySet().stream().allMatch(pos -> level.isInsideBuildHeight(pos) && planned(pos).isAir())) {
                edits.putAll(tree);
            }
        }
    }
}
