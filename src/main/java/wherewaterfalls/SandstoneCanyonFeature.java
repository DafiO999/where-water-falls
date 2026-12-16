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

/** Plate 02: a high feeder slot and undercut lip in the walls of a red sandstone canyon. */
record SandstoneCanyonFeature() implements Feature {
    static final MapCodec<SandstoneCanyonFeature> CODEC = MapCodec.unit(new SandstoneCanyonFeature());

    private static final int DROP = 16;
    private static final int HALF_LIP = 2;
    private static final int RIM = 34;
    private static final int HEAD = -17;
    private static final int TAIL = 22;
    private static final int SIDE = 21;
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final List<Direction> WALLS = Direction.Plane.HORIZONTAL.stream().toList();

    @Override
    public MapCodec<SandstoneCanyonFeature> codec() {
        return CODEC;
    }

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) return false;
        ChunkPos chunk = ChunkPos.containing(origin);
        BlockPos center = new BlockPos(chunk.getMiddleBlockX(), 0, chunk.getMiddleBlockZ());
        if (!WaterfallBiomes.canyon(level.getBiome(center.atY(ground(level, center))))) return false;

        List<Site> sites = new ArrayList<>();
        for (Direction down : WALLS) {
            Direction across = down.getClockWise();
            int head = ground(level, center.relative(down, -10));
            int foot = ground(level, center.relative(down, 15));
            int left = ground(level, center.relative(across, -12).relative(down, 8));
            int right = ground(level, center.relative(across, 12).relative(down, 8));
            int shoulders = Math.min(left, right);
            int pool = Math.max(level.getSeaLevel() + 2, Math.max(shoulders - RIM, foot - 23));
            if (head < pool + DROP + 3 || shoulders < pool + 20 || foot < pool - 2 || head > pool + 48) continue;

            // Prefer high shoulders and a natural downhill approach into the canyon.
            double score = Math.abs(shoulders - pool - RIM) + Math.abs(foot - pool - 8) * 0.6
                    + Math.max(0, foot - head) + random.nextDouble();
            sites.add(new Site(center.atY(pool), down, score));
        }
        if (sites.isEmpty()) return false;
        sites.sort(Comparator.comparingDouble(Site::score));
        List<BoundingBox> reserved = new ArrayList<>(SculptedFallFeature.protectedAreas(level, chunk, 1));
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                reserved.addAll(WaterfallEffects.footprints(level.getChunk(chunk.x() + dx, chunk.z() + dz)));
            }
        }
        long seed = random.nextLong();
        for (Site site : sites) {
            if (new Canyon(level, site, seed).build(reserved)) return WaterfallSpacing.claim(level, chunk);
        }
        return false;
    }

    private static int ground(WorldGenLevel level, BlockPos column) {
        Heightmap.Types type = level instanceof Level ? Heightmap.Types.WORLD_SURFACE : Heightmap.Types.WORLD_SURFACE_WG;
        return level.getHeight(type, column.getX(), column.getZ()) - 1;
    }

    private record Site(BlockPos lip, Direction down, double score) {
        BlockPos column(int side, int row) {
            return lip.relative(down, row).relative(down.getClockWise(), side);
        }
    }

    private static double bend(int row) {
        return 1.7 * Math.sin(row * 0.26);
    }

    private static boolean boulder(int side, int row, int y) {
        return square((side + 8.5) / 3.5) + square((row - 14) / 4.2) + square((y + 0.5) / 3.6) < 1
                || submergedStone(y, square((side - 7.2) / 1.9) + square((row - 10) / 2.4))
                || submergedStone(y, square((side - 6.1) / 1.4) + square((row - 13) / 1.6));
    }

    private static boolean submergedStone(int y, double outline) {
        return y >= -6 && outline < 1 && y <= -3 + Math.round(2 * Math.sqrt(1 - outline));
    }

    private static double square(double value) {
        return value * value;
    }

    private static final class Canyon {
        private final WorldGenLevel level;
        private final Site site;
        private final long seed;
        private final double phase;
        private final Map<BlockPos, BlockState> edits = new HashMap<>();
        private final List<BlockPos> sources = new ArrayList<>();
        private final List<BlockPos> curtain = new ArrayList<>();

        Canyon(WorldGenLevel level, Site site, long seed) {
            this.level = level;
            this.site = site;
            this.seed = seed;
            phase = (seed & 511) * Math.PI / 256;
        }

        boolean build(List<BoundingBox> reserved) {
            for (int row = HEAD - 2; row <= TAIL; row++) {
                for (int side = -SIDE; side <= SIDE; side++) {
                    if (!planColumn(side, row)) return false;
                }
            }
            BoundingBox bounds = BoundingBox.encapsulatingPositions(edits.keySet()).orElse(null);
            if (bounds == null || reserved.stream().anyMatch(bounds.inflatedBy(1)::intersects)
                    || !edits.keySet().stream().allMatch(level::ensureCanWrite)
                    || !sources.stream().allMatch(this::contained)) return false;

            edits.forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS));
            WaterfallCanopy.record(level, edits);
            for (BlockPos pos : curtain) level.scheduleTick(pos, Fluids.FLOWING_WATER, 0);
            for (int side = -HALF_LIP; side <= HALF_LIP; side++) {
                level.scheduleTick(site.column(side, -1).above(DROP), Fluids.WATER, 0);
            }
            BlockPos landing = site.lip.above();
            WaterfallEffects.addImpacts(level.getChunk(landing),
                    List.of(new WaterfallEffects.Impact(landing, 2 * HALF_LIP + 1, DROP, site.down)));
            for (int cx = bounds.minX() >> 4; cx <= bounds.maxX() >> 4; cx++) {
                for (int cz = bounds.minZ() >> 4; cz <= bounds.maxZ() >> 4; cz++) {
                    WaterfallEffects.addFootprint(level.getChunk(cx, cz), bounds);
                }
            }
            if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                LogUtils.getLogger().info("Generated sandstone canyon facing {} at {}", site.down, site.lip.toShortString());
            }
            return true;
        }

        private boolean planColumn(int side, int row) {
            BlockPos column = site.column(side, row);
            int poolY = site.lip.getY();
            int top = ground(level, column) - poolY;
            if (top < -2 && row >= 0 && basinOutline(side, row, 1.5) < 1) return false;
            if (headDepth(side, row) > 0 && top < DROP - 2) return false;
            // Worldgen heightmaps can omit low vegetation placed after terrain shaping.
            int last = Math.max(top + 2, DROP + 2);
            for (int y = -7; y <= last; y++) {
                BlockState target = target(side, row, y, top);
                if (target == null) continue;
                BlockPos pos = column.atY(poolY + y);
                if (pos.getY() <= level.getMinY() || pos.getY() >= level.getMaxY()) return false;
                BlockState old = level.getBlockState(pos);
                if (!old.getFluidState().isEmpty() || !(old.isAir() || SpringWaterfallFeature.isTerrain(old)
                        || SculptedFallFeature.isVegetation(old)
                        || old.is(Blocks.DEAD_BUSH)
                        || old.is(Blocks.COAL_ORE) || old.is(BlockTags.GOLD_ORES) || old.is(BlockTags.COPPER_ORES)
                        || old.is(BlockTags.IRON_ORES))) return false;
                if (target.isAir()) {
                    // Reject cuts that would expose an adjacent aquifer or lava pocket.
                    for (Direction direction : Direction.values()) {
                        if (!level.getFluidState(pos.relative(direction)).isEmpty()) return false;
                    }
                }
                if (!target.equals(old)) edits.put(pos, target);
                if (target == WATER) sources.add(pos);
                if (target == FALLING) curtain.add(pos);
            }
            return true;
        }

        private BlockState target(int side, int row, int y, int top) {
            if (open(side, row, y)) {
                if (row < 0 && y >= DROP - 3 && y <= DROP) return WATER;
                if (row == 0 && y >= 1 && y <= DROP && Math.abs(side) <= HALF_LIP) return FALLING;
                if (y <= 0) return WATER;
                // Sparse vines on the sheltered left side. The shell puts solid rock behind every attachment.
                if (row >= 4 && row <= 13 && y >= 5 && y <= 22 && y <= top
                        && !open(side - 1, row, y) && Math.floorMod(row * 7 + y * 13 + seed, 11) <= 1) {
                    return Blocks.VINE.defaultBlockState()
                            .setValue(VineBlock.getPropertyForFace(site.down.getClockWise().getOpposite()), true);
                }
                return Blocks.AIR.defaultBlockState();
            }

            boolean wall = open(side - 1, row, y) || open(side + 1, row, y)
                    || open(side, row - 1, y) || open(side, row + 1, y);
            boolean floor = open(side, row, y + 1);
            boolean bed = wet(side, row, y + 1);
            // Give both ponds a solid lining even where a cave passes beneath the excavation.
            boolean foundation = wet(side, row, y + 2);
            boolean wetBank = wet(side - 1, row, y) || wet(side + 1, row, y)
                    || wet(side, row - 1, y) || wet(side, row + 1, y);
            if (y > top && !wetBank && !floor && !foundation && !boulder(side, row, y)) return null;
            if (bed && !boulder(side, row, y)) return bedMaterial(side, row, y);
            if (wall || floor || foundation || boulder(side, row, y)) return rock(side, row, y);
            return null;
        }

        private boolean open(int side, int row, int y) {
            if (row < HEAD - 1 || row > TAIL) return false;
            if (wet(side, row, y)) return true;
            if (row < 0) {
                if (y > DROP) {
                    double height = y - DROP;
                    double shelf = 0.58 * Math.sin((height + 1.3 * Math.sin(side * 0.31)) * 0.86);
                    // Set the back wall farther from the water as it rises, with benches at bedding seams.
                    double flare = Math.max(0, Math.min(height * 0.23, 3.8) + shelf);
                    return headOutline(side, row, flare) < 1
                            || row >= -11 && Math.abs(side - inletCenter(row)) < 2.55 + flare;
                }
                return row >= -3 && y > -5 && y <= 8
                        && square(side / 3.8) + square((y - 2) / 7.2) < 1;
            }
            if (y <= 0) return false;
            if (row == 0 && y <= DROP && Math.abs(side) <= HALF_LIP) return true;
            double undercut = 1.9 * Math.exp(-square((y - 4) / 4.1));
            double lean = (side < 0 ? 2.9 : 2.2) * Math.exp(-square((y - 13) / 5.8));
            double flare = Math.clamp((y - 16) * 0.34, 0, 6);
            double bedding = Math.min(y * 0.2, 0.8) * Math.sin(y * 0.93 + row * 0.37 + side * 0.16);
            return basinOutline(side, row, undercut - lean + flare + bedding) < 1 && !boulder(side, row, y);
        }

        private boolean wet(int side, int row, int y) {
            if (row < 0) return y <= DROP && y > DROP - headDepth(side, row);
            return y <= 0 && y > -poolDepth(side, row) && !boulder(side, row, y);
        }

        private int headDepth(int side, int row) {
            if (row < HEAD || row >= 0) return 0;
            double outline = headOutline(side, row, 0);
            if (outline < 1) return Math.clamp(1 + (int) Math.round(3 * (1 - outline)), 1, 4);
            if (row >= -11 && Math.abs(side - inletCenter(row)) < 2.6) return row >= -3 ? 1 : 2;
            return 0;
        }

        private double headOutline(int side, int row, double flare) {
            double center = 0.95 + 0.65 * Math.sin(row * 0.33 + phase);
            return square((side - center) / (5.5 + flare)) + square((row + 10.7) / (5.5 + flare * 0.44))
                    + 0.105 * Math.sin(side * 0.63 + row * 0.28 + phase)
                    + 0.061 * Math.cos(row * 0.74 - side * 0.39);
        }

        private double inletCenter(int row) {
            return 0.75 * Math.sin(-row * 0.26) * Math.clamp((-row - 3) / 3.0, 0, 1);
        }

        private int poolDepth(int side, int row) {
            int depth = rawPoolDepth(side, row);
            if (depth != 1) return depth;
            // Leave diagonal tips and pockets isolated by rocks as exposed sand at the shoreline.
            for (Direction offset : WALLS) {
                int nearSide = side + offset.getStepX(), nearRow = row + offset.getStepZ();
                if (rawPoolDepth(nearSide, nearRow) > 0 && !boulder(nearSide, nearRow, 0)) return 1;
            }
            return 0;
        }

        private int rawPoolDepth(int side, int row) {
            if (row < 0 || row > TAIL) return 0;
            double outline = basinOutline(side, row, 0);
            if (row <= 3 && Math.abs(side) <= HALF_LIP) return 6;
            return outline < 1 ? Math.clamp(1 + (int) Math.round(5 * (1 - outline)), 1, 6) : 0;
        }

        private double basinOutline(int side, int row, double flare) {
            double meander = bend(row) + 0.66 * Math.sin(row * 0.39 + phase);
            return square((side - meander) / (9.7 + flare)) + square((row - 8) / (10.6 + flare * 0.40))
                    + 0.114 * Math.sin(side * 0.40 + row * 0.17 + phase)
                    + 0.068 * Math.cos(row * 0.56 - side * 0.48);
        }

        private BlockState bedMaterial(int side, int row, int y) {
            // Contiguous sandy shelves and darker sediment patches are visible through the shallow water.
            double patch = Math.sin(side * 0.47 + row * 0.36 + phase) + 0.54 * Math.cos(row * 0.67 - side * 0.31);
            int depth = row < 0 ? DROP - y : -y;
            if ((depth <= 2 && patch > -0.35) || patch > 0.8) return Blocks.RED_SAND.defaultBlockState();
            if (patch < -0.55) return Blocks.TERRACOTTA.defaultBlockState();
            if (depth >= 4) return Blocks.DYED_TERRACOTTA.orange().defaultBlockState();
            return Blocks.SMOOTH_RED_SANDSTONE.defaultBlockState();
        }

        private BlockState rock(int side, int row, int y) {
            int wave = (int) Math.round(1.4 * Math.sin(side * 0.19 + row * 0.14 + phase)
                    + 0.8 * Math.cos(row * 0.39 - side * 0.12));
            return switch (Math.floorMod(y + wave, 14)) {
                case 0, 1, 2 -> Blocks.DYED_TERRACOTTA.orange().defaultBlockState();
                case 5, 6 -> Blocks.TERRACOTTA.defaultBlockState();
                case 9 -> Blocks.CUT_RED_SANDSTONE.defaultBlockState();
                case 12 -> Blocks.DYED_TERRACOTTA.brown().defaultBlockState();
                default -> Blocks.RED_SANDSTONE.defaultBlockState();
            };
        }

        private BlockState planned(BlockPos pos) {
            BlockState state = edits.get(pos);
            return state != null ? state : level.getBlockState(pos);
        }

        private boolean contained(BlockPos pos) {
            BlockState bottom = planned(pos.below());
            if (!bottom.is(Blocks.WATER) && !bottom.isSolidRender()) return false;
            for (Direction side : WALLS) {
                BlockState neighbor = planned(pos.relative(side));
                if (!neighbor.is(Blocks.WATER) && !neighbor.isSolidRender()) return false;
            }
            return true;
        }
    }
}
