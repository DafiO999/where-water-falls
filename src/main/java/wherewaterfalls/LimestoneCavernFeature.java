package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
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

/** Plate 07: a skylight waterfall over a limestone chamber and deep cave pool. */
record LimestoneCavernFeature() implements Feature {
    static final MapCodec<LimestoneCavernFeature> CODEC = MapCodec.unit(new LimestoneCavernFeature());
    private static final int RADIUS = 22;
    private static final int DROP = 25;
    private static final int HEAD = -19;
    private static final int LIP = -8;
    private static final int INVALID = Integer.MIN_VALUE;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final BlockState LIMESTONE = Blocks.DRIPSTONE_BLOCK.defaultBlockState();
    private static final List<Direction> HORIZONTAL = Direction.Plane.HORIZONTAL.stream().toList();

    @Override
    public MapCodec<LimestoneCavernFeature> codec() {
        return CODEC;
    }

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) return false;
        ChunkPos chunk = ChunkPos.containing(origin);
        BlockPos center = new BlockPos(chunk.getMiddleBlockX(), 0, chunk.getMiddleBlockZ());
        int ground = ground(level, center);
        if (ground < level.getSeaLevel() + 10) return false;
        BlockPos surface = center.atY(ground);
        var biome = level.getBiome(surface);
        if (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_RIVER)
                || biome.value().coldEnoughToSnow(surface, level.getSeaLevel())) return false;

        List<Site> sites = new ArrayList<>();
        for (Direction down : HORIZONTAL) {
            Site axis = new Site(center, down, 0);
            int rim = ground(level, axis.column(0, LIP - 2));
            int head = ground(level, axis.column(-2, HEAD + 2));
            if (rim == INVALID || head == INVALID || Math.abs(head - rim) > 8) continue;
            int crest = Math.min(head + 1, rim);
            int pool = crest - DROP;
            if (pool < level.getMinY() + 9 || ground < pool + 22) continue;
            int left = ground(level, axis.column(-13, 2));
            int right = ground(level, axis.column(13, 2));
            int far = ground(level, axis.column(0, 14));
            if (Math.min(far, Math.min(left, right)) < pool + 18) continue;
            double fit = Math.abs(head - crest) + Math.abs(rim - crest) + 0.4 * Math.abs(ground - crest);
            sites.add(new Site(center.atY(pool), down, fit + random.nextDouble()));
        }
        if (sites.isEmpty()) return false;
        sites.sort(Comparator.comparingDouble(Site::cost));

        List<BoundingBox> reserved = new ArrayList<>(SculptedFallFeature.protectedAreas(level, chunk, 1));
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                reserved.addAll(WaterfallEffects.footprints(level.getChunk(chunk.x() + x, chunk.z() + z)));
            }
        }
        long seed = random.nextLong();
        for (Site site : sites) {
            if (new Builder(level, site, seed).build(reserved)) return WaterfallSpacing.claim(level, chunk);
        }
        return false;
    }

    private record Site(BlockPos pool, Direction down, double cost) {
        BlockPos column(int side, int row) {
            return pool.relative(down, row).relative(down.getCounterClockWise(), side);
        }
    }

    private record Chamber(int floor, int ceiling, boolean shaft) {
        boolean open(int y) {
            return y > floor && (shaft || y <= ceiling);
        }
    }

    private static int surface(WorldGenLevel level, BlockPos pos) {
        Heightmap.Types type = level instanceof Level ? Heightmap.Types.WORLD_SURFACE : Heightmap.Types.WORLD_SURFACE_WG;
        return level.getHeight(type, pos.getX(), pos.getZ()) - 1;
    }

    private static int ground(WorldGenLevel level, BlockPos pos) {
        int top = surface(level, pos);
        for (int y = top; y >= Math.max(level.getMinY(), top - 18); y--) {
            BlockState block = level.getBlockState(pos.atY(y));
            if (terrain(block)) return y;
            if (!(block.isAir() || block.is(BlockTags.LOGS) || vegetation(block))) break;
        }
        return INVALID;
    }

    private static boolean terrain(BlockState block) {
        return SpringWaterfallFeature.isTerrain(block) || block.is(Blocks.GRASS_BLOCK) || block.is(Blocks.MOSS_BLOCK)
                || block.is(Blocks.DRIPSTONE_BLOCK) || block.is(Blocks.CLAY) || block.is(Blocks.INFESTED_STONE)
                || block.is(Blocks.COAL_ORE) || block.is(Blocks.EMERALD_ORE) || block.is(Blocks.LAPIS_ORE)
                || block.is(Blocks.DEEPSLATE_COAL_ORE) || block.is(Blocks.DEEPSLATE_EMERALD_ORE)
                || block.is(Blocks.DEEPSLATE_LAPIS_ORE) || block.is(BlockTags.IRON_ORES) || block.is(BlockTags.COPPER_ORES);
    }

    private static boolean vegetation(BlockState block) {
        return SculptedFallFeature.isVegetation(block) || block.is(Blocks.GLOW_LICHEN)
                || block.is(Blocks.POINTED_DRIPSTONE) || block.is(Blocks.VINE)
                || block.is(Blocks.CAVE_VINES) || block.is(Blocks.CAVE_VINES_PLANT);
    }

    private static boolean feeds(int side, int row) {
        if (row < HEAD || row >= LIP) return false;
        int turn = row < -14 ? -2 : row < -11 ? -1 : 0;
        int poolEdge = row == HEAD + 1 || row == HEAD + 2 ? 1 : 0;
        return side >= turn - 1 - poolEdge && side <= turn + 2 + poolEdge;
    }

    private static boolean falls(int side, int row) {
        return row == LIP && side >= -1 && side <= 2;
    }

    private static boolean bank(int side, int row) {
        return feeds(side - 1, row) || feeds(side + 1, row) || feeds(side, row - 1) || feeds(side, row + 1);
    }

    private static double square(double x) {
        return x * x;
    }

    private static final class Builder {
        private final WorldGenLevel level;
        private final Site site;
        private final long seed;
        private final Chamber[][] chambers = new Chamber[2 * RADIUS + 1][2 * RADIUS + 1];
        private final Map<BlockPos, BlockState> edits = new HashMap<>();
        private final List<BlockPos> water = new ArrayList<>();
        private final List<BlockPos> curtain = new ArrayList<>();

        Builder(WorldGenLevel level, Site site, long seed) {
            this.level = level;
            this.site = site;
            this.seed = seed;
            for (int side = -RADIUS; side <= RADIUS; side++) {
                for (int row = -RADIUS; row <= RADIUS; row++) {
                    chambers[side + RADIUS][row + RADIUS] = profile(side, row);
                }
            }
        }

        boolean build(List<BoundingBox> reserved) {
            for (int side = -RADIUS; side <= RADIUS; side++) {
                for (int row = -RADIUS; row <= RADIUS; row++) {
                    if (!planColumn(side, row)) return false;
                }
            }
            for (BlockPos pos : water) {
                if (!contain(pos)) return false;
            }
            dress();

            BoundingBox bounds = BoundingBox.encapsulatingPositions(edits.keySet()).orElse(null);
            if (bounds == null || reserved.stream().anyMatch(bounds.inflatedBy(1)::intersects)
                    || !edits.keySet().stream().allMatch(level::ensureCanWrite)) return false;
            edits.forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS));
            WaterfallCanopy.record(level, edits);
            curtain.forEach(pos -> level.scheduleTick(pos, Fluids.FLOWING_WATER, 0));
            for (int side = -1; side <= 2; side++) {
                level.scheduleTick(site.column(side, LIP - 1).above(DROP), Fluids.WATER, 0);
            }

            BlockPos impact = site.column(0, LIP).above();
            WaterfallEffects.addImpacts(level.getChunk(impact),
                    List.of(new WaterfallEffects.Impact(impact, 4, DROP, site.down)));
            for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++) {
                for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++) {
                    WaterfallEffects.addFootprint(level.getChunk(x, z), bounds);
                }
            }
            if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                LogUtils.getLogger().info("Generated limestone cavern facing {} at {}",
                        site.down, site.pool.toShortString());
            }
            return true;
        }

        private Chamber profile(int side, int row) {
            double phase = Math.floorMod(seed, 31);
            double bowl = Math.sqrt(square(side / 19.7) + square((row - 2.5) / 16.2));
            bowl += 0.033 * Math.sin(side * 0.57 + row * 0.22 + phase)
                    + 0.035 * Math.sin(row * 0.50 - side * 0.25 - phase);
            if (bowl >= 1) {
                // A few shallow pockets interrupt the waterline below the main dome.
                if (bowl < 1.063 && roll(Math.floorDiv(side, 4), Math.floorDiv(row, 4), 8) < 3) {
                    return new Chamber(-1, 2 + roll(side, row, 2), false);
                }
                return null;
            }
            double impact = square(side - 0.5) + square(row - LIP);
            int floor = -(2 + (int) Math.round(4.7 * Math.exp(-impact / 39) + 0.7 * (1 - bowl)));
            double shelf = Math.min((-side - 7.0) / 3, (row - 1.0) / 3);
            if (shelf > 0) floor = Math.clamp((int) Math.floor(shelf * 2.2), -1, 3);
            int dome = 10 + (int) Math.round(10 * (1 - bowl * bowl))
                    + roll(Math.floorDiv(side, 3), Math.floorDiv(row, 3), 3) - 1;
            double oval = square((side - 0.5) / 6.1) + square((row + 4.0) / 4.8);
            boolean shaft = row >= LIP && (oval < 1 + 0.10 * Math.sin(side * 1.3 + row + phase) || falls(side, row));
            return new Chamber(floor, dome, shaft);
        }

        private Chamber get(int side, int row) {
            if (Math.abs(side) > RADIUS || Math.abs(row) > RADIUS) return null;
            return chambers[side + RADIUS][row + RADIUS];
        }

        private boolean planColumn(int side, int row) {
            BlockPos column = site.column(side, row);
            Chamber chamber = get(side, row);
            boolean feeder = feeds(side, row);
            boolean isBank = bank(side, row) && !falls(side, row);
            if (chamber == null && !feeder && !isBank) return true;
            int grade = ground(level, column);
            if (chamber != null && !chamber.shaft && grade < column.getY() + chamber.ceiling + 3) return false;
            if ((feeder || isBank) && grade == INVALID) return false;
            int natural = feeder || isBank ? grade - column.getY() : 0;
            if (feeder && (natural < DROP - 5 || natural > DROP + 8)) return false;
            if (isBank && natural < DROP - 5) return false;
            BlockPos streamSurface = column.above(DROP);
            if (feeder && level.getBiome(streamSurface).value().coldEnoughToSnow(streamSurface, level.getSeaLevel())) {
                return false;
            }
            int top = chamber != null && chamber.shaft || feeder
                    ? Math.max(surface(level, column) - column.getY() + 1, DROP) : DROP;

            for (int y = -7; y <= top; y++) {
                BlockState state = shape(side, row, y, chamber, feeder, isBank, natural);
                if (state == null) continue;
                BlockPos pos = column.above(y);
                if (!level.isInsideBuildHeight(pos)) return false;
                BlockState old = level.getBlockState(pos);
                if (!old.getFluidState().isEmpty()
                        || !(old.isAir() || terrain(old) || vegetation(old))) return false;
                if (state.isAir() && !clearOfNaturalFluids(pos)) return false;
                if (state == WATER) water.add(pos);
                else if (state == FALL) curtain.add(pos);
                if (!old.equals(state)) edits.put(pos, state);
            }
            return true;
        }

        private BlockState shape(int side, int row, int y, Chamber chamber, boolean feeder, boolean isBank,
                                 int natural) {
            if (falls(side, row) && y > 0 && y <= DROP) return FALL;
            if (feeder && y >= Math.min(natural + 1, DROP - 1)) {
                if (y < DROP) return LIMESTONE;
                return y == DROP ? WATER : AIR;
            }
            if (isBank && y > natural && y <= DROP) {
                return (y == DROP ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState();
            }
            if (chamber != null && chamber.open(y)) return y <= 0 ? WATER : AIR;
            if (chamber != null && y == chamber.floor) {
                if (y > 0) {
                    return (roll(side, row, 6) < 4 ? Blocks.SMOOTH_SANDSTONE : Blocks.DRIPSTONE_BLOCK).defaultBlockState();
                }
                return (roll(Math.floorDiv(side, 2), Math.floorDiv(row, 3), 6) < 2
                        ? Blocks.CLAY : Blocks.DRIPSTONE_BLOCK).defaultBlockState();
            }
            return null;
        }

        private boolean clearOfNaturalFluids(BlockPos pos) {
            for (Direction direction : Direction.values()) {
                if (!level.getFluidState(pos.relative(direction)).isEmpty()) return false;
            }
            return true;
        }

        private BlockState planned(BlockPos pos) {
            BlockState state = edits.get(pos);
            return state == null ? level.getBlockState(pos) : state;
        }

        private boolean contain(BlockPos pos) {
            if (!seal(pos.below())) return false;
            for (Direction side : HORIZONTAL) {
                if (!seal(pos.relative(side))) return false;
            }
            return true;
        }

        private boolean seal(BlockPos pos) {
            BlockState block = planned(pos);
            if (block.isSolidRender() || block.is(Blocks.WATER)) return true;
            if (!block.isAir() || edits.containsKey(pos) || !level.ensureCanWrite(pos)) return false;
            // Seal the pool where an existing dry cavity touches its bed or bank.
            edits.put(pos, LIMESTONE);
            return true;
        }

        private void dress() {
            for (int side = -RADIUS + 1; side < RADIUS; side++) {
                for (int row = -RADIUS + 1; row < RADIUS; row++) {
                    Chamber chamber = get(side, row);
                    if (chamber == null) continue;
                    BlockPos column = site.column(side, row);
                    for (int y = Math.max(0, chamber.floor); y <= chamber.ceiling; y++) {
                        if (!chamber.open(y)) continue;
                        for (Direction direction : HORIZONTAL) {
                            BlockPos wall = column.above(y).relative(direction);
                            if (terrain(planned(wall))) edits.put(wall, wallRock(side, row, y));
                        }
                    }
                    if (chamber.shaft) {
                        if (!falls(side, row) && roll(side, row, 8) < 4) hangVine(side, row, chamber, column);
                    } else {
                        dressCeiling(side, row, chamber, column);
                    }
                    int cover = roll(side, row, 17);
                    if (chamber.floor > 0 && cover < 3 && planned(column.above(chamber.floor + 1)).isAir()) {
                        edits.put(column.above(chamber.floor + 1), cover == 0
                                ? lichen(Direction.DOWN) : Blocks.MOSS_CARPET.defaultBlockState());
                    }
                }
            }
        }

        private void dressCeiling(int side, int row, Chamber chamber, BlockPos column) {
            BlockPos top = column.above(chamber.ceiling);
            if (!planned(top).isAir() || !terrain(planned(top.above()))) return;
            int cover = roll(side, row, 18);
            edits.put(top.above(), wallRock(side, row, chamber.ceiling + 1));
            if (chamber.ceiling - chamber.floor >= 5 && cover < 4) {
                int length = Math.min(chamber.ceiling - Math.max(1, chamber.floor) - 1, 1 + roll(side + 53, row, 4));
                if (length > 0) Waterscape.hangDripstone(edits::put, top, length);
            } else if (cover == 4) {
                edits.put(top, lichen(Direction.UP));
            }
        }

        private void hangVine(int side, int row, Chamber chamber, BlockPos column) {
            for (int y = DROP + 1; y >= chamber.ceiling - 1; y--) {
                BlockPos top = column.above(y);
                if (!planned(top).isAir()) continue;
                for (Direction direction : HORIZONTAL) {
                    if (!terrain(planned(top.relative(direction))) || !planned(top.relative(direction)).isSolidRender()) continue;
                    BlockState vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(direction), true);
                    int length = 2 + roll(side + 13, row - 18, 6);
                    for (int i = 0; i < length && top.getY() - i > column.getY() + 2 && planned(top.below(i)).isAir(); i++) {
                        edits.put(top.below(i), vine);
                    }
                    return;
                }
            }
        }

        private BlockState wallRock(int side, int row, int y) {
            int tilt = (int) Math.round(1.8 * Math.sin(side * 0.24 + row * 0.12)
                    + 2.3 * TerrainBlend.bedding(seed, side, row, y));
            int band = Math.floorMod(y + tilt, 10);
            if (band <= 1 || band == 2 && roll(side / 2, row / 2, 5) < 2) return Blocks.CALCITE.defaultBlockState();
            return (roll(Math.floorDiv(side, 3), Math.floorDiv(row, 3) + y / 5, 7) < 2
                    ? Blocks.STONE : Blocks.DRIPSTONE_BLOCK).defaultBlockState();
        }

        private static BlockState lichen(Direction face) {
            return Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(face), true);
        }

        private int roll(int side, int row, int limit) {
            long hash = seed ^ side * 0x9E3779B97F4A7C15L ^ row * 0xC2B2AE3D27D4EB4FL;
            hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
            return Math.floorMod(hash ^ (hash >>> 27), limit);
        }
    }
}
