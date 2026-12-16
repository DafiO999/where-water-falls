package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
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

/** Plate 06: two streams falling from a grassy headland into the ocean. */
record CoastalCliffFeature() implements Feature {
    static final MapCodec<CoastalCliffFeature> CODEC = MapCodec.unit(new CoastalCliffFeature());
    private static final int MAIN = 5;
    private static final int THIN = -10;
    private static final int RADIUS = 20;
    private static final int INLAND = -20;
    private static final int OFFSHORE = 21;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState SOURCE = Blocks.WATER.defaultBlockState();
    private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final List<Direction> HORIZONTAL = Direction.Plane.HORIZONTAL.stream().toList();
    private static final List<Block> STRATA = List.of(Blocks.COBBLED_DEEPSLATE, Blocks.TUFF,
            Blocks.ANDESITE, Blocks.STONE, Blocks.ANDESITE, Blocks.TUFF);

    @Override
    public MapCodec<CoastalCliffFeature> codec() {
        return CODEC;
    }

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) return false;
        ChunkPos chunk = ChunkPos.containing(origin);
        int sea = level.getSeaLevel() - 1;
        BlockPos center = new BlockPos(chunk.getMiddleBlockX(), sea, chunk.getMiddleBlockZ());
        // Coastal and ocean biomes can straddle the waterline. Require real ocean water beyond the falls.
        List<Site> candidates = new ArrayList<>();
        for (Direction down : HORIZONTAL) {
            Shore shore = new Shore(center, down);
            BlockPos open = shore.at(0, OFFSHORE);
            if (!SpringWaterfallFeature.isWaterSource(level.getBlockState(open))
                    || !level.getBiome(open).is(BiomeTags.IS_OCEAN)
                    || oceanFloor(level, open) > sea - 3) continue;
            int main = firstWater(level, shore, MAIN, 1, -8, 8);
            if (main == 9) continue;
            int lastThin = Math.min(9, main + 6);
            int thin = firstWater(level, shore, THIN, 0, Math.max(-9, main - 6), lastThin);
            if (thin > lastThin) continue;

            int head = oceanFloor(level, shore.at(MAIN, -15)) - sea;
            int shoulder = oceanFloor(level, shore.at(THIN, -15)) - sea;
            int rim = oceanFloor(level, shore.at(MAIN, main - 5)) - sea;
            if (head < 12 || shoulder < 9 || rim < 5 || head > 48 || shoulder > 48) continue;
            int drop = Math.clamp((2 * head + rim) / 3, 16, 35);
            int minorDrop = Math.clamp(shoulder - 1, Math.max(12, drop - 7), drop + 2);
            BlockPos spring = shore.at(MAIN, -16).above(drop);
            if (level.getBiome(spring).value().coldEnoughToSnow(spring, level.getSeaLevel())) continue;

            Channel mainChannel = new Channel(MAIN, 1, -16, main, drop);
            Channel thinChannel = new Channel(THIN, 0, -15, thin, minorDrop);
            double cost = Math.abs(head - drop) + 0.4 * Math.abs(shoulder - minorDrop)
                    + 0.5 * Math.abs(main - thin) + random.nextDouble();
            candidates.add(new Site(shore, mainChannel, thinChannel, cost));
        }
        if (candidates.isEmpty()) return false;
        candidates.sort(Comparator.comparingDouble(Site::cost));

        List<BoundingBox> reserved = new ArrayList<>(SculptedFallFeature.protectedAreas(level, chunk, 1));
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                reserved.addAll(WaterfallEffects.footprints(level.getChunk(chunk.x() + x, chunk.z() + z)));
            }
        }
        long seed = random.nextLong();
        for (Site site : candidates) {
            if (new Builder(level, site, seed).build(reserved)) return WaterfallSpacing.claim(level, chunk);
        }
        return false;
    }

    private static int firstWater(WorldGenLevel level, Shore shore, int side, int half, int first, int last) {
        for (int row = first; row <= last; row++) {
            boolean wet = true;
            for (int lane = side - half; lane <= side + half; lane++) {
                BlockPos pos = shore.at(lane, row);
                if (!SpringWaterfallFeature.isWaterSource(level.getBlockState(pos))
                        || !SpringWaterfallFeature.isWaterSource(level.getBlockState(pos.relative(shore.down, 2)))) {
                    wet = false;
                    break;
                }
            }
            if (wet) return row;
        }
        return last + 1;
    }

    private static int oceanFloor(WorldGenLevel level, BlockPos pos) {
        Heightmap.Types type = level instanceof Level ? Heightmap.Types.OCEAN_FLOOR : Heightmap.Types.OCEAN_FLOOR_WG;
        return level.getHeight(type, pos.getX(), pos.getZ()) - 1;
    }

    private static int surface(WorldGenLevel level, BlockPos pos) {
        Heightmap.Types type = level instanceof Level ? Heightmap.Types.WORLD_SURFACE : Heightmap.Types.WORLD_SURFACE_WG;
        return level.getHeight(type, pos.getX(), pos.getZ()) - 1;
    }

    private static boolean terrain(BlockState block) {
        return SpringWaterfallFeature.isTerrain(block) || block.is(Blocks.GRASS_BLOCK)
                || block.is(Blocks.MOSS_BLOCK) || block.is(Blocks.CLAY)
                || block.is(Blocks.INFESTED_STONE) || block.is(Blocks.COAL_ORE) || block.is(Blocks.EMERALD_ORE)
                || block.is(BlockTags.IRON_ORES) || block.is(BlockTags.COPPER_ORES);
    }

    private record Shore(BlockPos center, Direction down) {
        BlockPos at(int side, int row) {
            return center.relative(down, row).relative(down.getCounterClockWise(), side);
        }
    }

    private record Channel(int side, int half, int head, int lip, int drop) {
        boolean acrossLip(int lane) {
            return Math.abs(lane - side) <= half;
        }

        boolean feeds(int lane, int row) {
            if (row < head || row >= lip) return false;
            int turn = half == 0 ? 0 : row < lip - 7 ? -2 : row < lip - 4 ? -1 : 0;
            int width = half == 1 && row <= head + 2 && row > head ? 2 : half;
            return Math.abs(lane - side - turn) <= width;
        }
    }

    private record Site(Shore shore, Channel main, Channel thin, double cost) {
        private Channel feeder(int side, int row) {
            if (main.feeds(side, row)) return main;
            return thin.feeds(side, row) ? thin : null;
        }

        private Channel besideFeeder(int side, int row) {
            for (Channel channel : List.of(main, thin)) {
                if (channel.feeds(side - 1, row) || channel.feeds(side + 1, row)
                        || channel.feeds(side, row - 1) || channel.feeds(side, row + 1)) return channel;
            }
            return null;
        }

        private Channel fallLane(int side) {
            if (main.acrossLip(side)) return main;
            return thin.acrossLip(side) ? thin : null;
        }
    }

    private static final class Builder {
        private final WorldGenLevel level;
        private final Site site;
        private final long seed;
        private final Map<BlockPos, BlockState> edits = new HashMap<>();
        private final List<BlockPos> springs = new ArrayList<>();
        private final List<BlockPos> curtains = new ArrayList<>();
        private final List<BlockPos> greens = new ArrayList<>();

        Builder(WorldGenLevel level, Site site, long seed) {
            this.level = level;
            this.site = site;
            this.seed = seed;
        }

        boolean build(List<BoundingBox> reserved) {
            for (int side = -RADIUS; side <= RADIUS; side++) {
                for (int row = INLAND; row <= OFFSHORE; row++) {
                    if (!planColumn(side, row)) return false;
                }
            }
            dress();
            BoundingBox bounds = BoundingBox.encapsulatingPositions(edits.keySet()).orElse(null);
            if (bounds == null || reserved.stream().anyMatch(bounds.inflatedBy(1)::intersects)
                    || !edits.keySet().stream().allMatch(level::ensureCanWrite)
                    || !springs.stream().allMatch(this::contained)) return false;

            edits.forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS));
            WaterfallCanopy.record(level, edits);
            springs.forEach(pos -> level.scheduleTick(pos, Fluids.WATER, 0));
            curtains.forEach(pos -> level.scheduleTick(pos, Fluids.FLOWING_WATER, 0));
            for (Channel channel : List.of(site.main, site.thin)) {
                BlockPos base = site.shore.at(channel.side, channel.lip).above();
                WaterfallEffects.addImpacts(level.getChunk(base),
                        List.of(new WaterfallEffects.Impact(base, 2 * channel.half + 1, channel.drop, site.shore.down)));
            }
            for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++) {
                for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++) {
                    WaterfallEffects.addFootprint(level.getChunk(x, z), bounds);
                }
            }
            if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                LogUtils.getLogger().info("Generated coastal cliff facing {} at {} (main lip {}, drop {}, thin lip {}, drop {})",
                        site.shore.down, site.shore.center.toShortString(),
                        site.main.lip, site.main.drop, site.thin.lip, site.thin.drop);
            }
            return true;
        }

        private boolean planColumn(int side, int row) {
            BlockPos column = site.shore.at(side, row);
            int sea = column.getY();
            int front = coast(side);
            Channel lane = site.fallLane(side);
            Channel feeder = site.feeder(side, row);
            Channel bank = site.besideFeeder(side, row);
            boolean curtain = lane != null && row == lane.lip;
            int reef = reef(side, row);
            if (row > front + 6 && !curtain && reef < 0) return true;

            int floor = oceanFloor(level, column) - sea;
            int natural = Math.max(0, floor);
            int rawTop = surface(level, column) - sea;
            double blend = TerrainBlend.rounded(seed, side, row, (RADIUS - Math.abs(side)) / 7.0,
                    (row - INLAND) / 8.0);
            if (blend == 0 && reef < 0 && !curtain && feeder == null && bank == null) return true;

            int cliffHeight = (int) Math.round(site.main.drop + (site.thin.drop - site.main.drop)
                    * Math.clamp((MAIN - side) / (double) (MAIN - THIN), 0, 1));
            int grassTop = cliffHeight + Math.clamp((front - row) / 5, 0, 3)
                    + roll(Math.floorDiv(side, 4), Math.floorDiv(row, 4), 3) - 1;
            int cap = TerrainBlend.height(natural, grassTop, blend);
            if (feeder != null) cap = feeder.drop;
            else if (bank != null && !curtain) cap = Math.max(cap, bank.drop);
            int retained = (int) Math.round(natural * (1 - blend));
            boolean foundation = !curtain && (row <= face(side, 0, front, lane)
                    || feeder != null || bank != null && row < bank.lip || reef >= 0);

            // The cliff and stacks can build out of shallow seawater, but never excavate it.
            if (foundation && floor < -18) return false;
            int start = foundation ? Math.min(0, floor + 1) : 1;
            int end = Math.max(Math.max(cap + 1, rawTop + 1), reef + 1);
            for (int y = start; y <= end; y++) {
                BlockState target = shape(side, row, y, front, floor, natural, cap, retained, reef, lane, feeder, bank);
                if (target == null) continue;
                BlockPos pos = column.above(y);
                boolean waterway = curtain || feeder != null && y >= feeder.drop - 1 || bank != null && y == bank.drop;
                if (!planBlock(pos, target, sea, waterway)) return false;
            }
            return true;
        }

        private BlockState shape(int side, int row, int y, int front, int floor, int natural, int cap,
                                 int retained, int reef, Channel lane, Channel feeder, Channel bank) {
            if (lane != null && row >= lane.lip && y > 0) {
                if (row == lane.lip && y <= lane.drop) return FALL;
                if (row <= lane.lip + 1 && y > retained) return AIR;
            }
            if (feeder != null && y >= feeder.drop - 1) {
                if (y == feeder.drop - 1) return Blocks.ANDESITE.defaultBlockState();
                return y == feeder.drop ? SOURCE : AIR;
            }

            int face = face(side, Math.max(0, y), front, lane);
            boolean holdsFeeder = bank != null && y == bank.drop;
            boolean cliff = y <= cap && (row <= face || feeder != null || bank != null && row < bank.lip);
            boolean outcrop = y <= reef && y > floor;
            if (holdsFeeder) return Blocks.STONE.defaultBlockState();
            if (cliff || outcrop) {
                if (y <= floor - 1 && row < face - 4) return null;
                if (y > 2 && cliff && y >= cap - 1) {
                    return (y == cap ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState();
                }
                int aboveFace = face(side, y + 1, front, lane);
                if (y > 0 && (row > aboveFace || outcrop && y == reef)
                        && roll(Math.floorDiv(side, 2), Math.floorDiv(y, 2), 6) < 3) {
                    return Blocks.MOSS_BLOCK.defaultBlockState();
                }
                int band = band(side, y);
                return STRATA.get(Math.floorMod(band, STRATA.size())).defaultBlockState();
            }
            if (y <= 0 || y <= retained && y <= natural) return null;
            return AIR;
        }

        private int coast(int side) {
            double along = (side - THIN) / (double) (MAIN - THIN);
            double line = site.thin.lip + (site.main.lip - site.thin.lip) * Math.clamp(along, -0.4, 1.4);
            int breakwater = roll(Math.floorDiv(side, 3), 11, 3) - 1;
            return (int) Math.round(line - 1 + 1.8 * Math.sin(side * 0.39) + breakwater);
        }

        private int face(int side, int y, int front, Channel lane) {
            int shelf = Math.clamp(4 - y, 0, 4);
            int ledge = roll(Math.floorDiv(side, 4), band(side, y) + 31, 4) - 2;
            int face = front + ledge + shelf + (int) Math.round(2 * TerrainBlend.bedding(seed, side, front, y));
            if (lane != null) return Math.min(face, lane.lip - 1);
            return face;
        }

        private int band(int side, int y) {
            return Math.floorDiv(y + Math.floorDiv(side, 9), 4);
        }

        private int reef(int side, int row) {
            int relative = row - site.main.lip;
            double point = 6.6 * (1 - ellipse(side, relative, 14, 3, 5.5, 5.3));
            double stack = 5.5 * (1 - ellipse(side, relative, 15, 11, 2.8, 2.8));
            double rock = 2.7 * (1 - ellipse(side, relative, 10, 15, 2.1, 2.3));
            double top = Math.max(point, Math.max(stack, rock));
            return top < 0 ? -1 : (int) Math.floor(top + 0.2 * roll(side, row, 5));
        }

        private static double ellipse(int side, int row, int center, int distance, double width, double length) {
            double x = (side - center) / width;
            double z = (row - distance) / length;
            return x * x + z * z;
        }

        private int roll(int side, int row, int limit) {
            long hash = seed ^ side * 0x9E3779B97F4A7C15L ^ row * 0xC2B2AE3D27D4EB4FL;
            hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
            return Math.floorMod(hash ^ (hash >>> 27), limit);
        }

        private boolean planBlock(BlockPos pos, BlockState target, int sea, boolean waterway) {
            if (pos.getY() <= level.getMinY() || pos.getY() >= level.getMaxY()) return false;
            BlockState old = level.getBlockState(pos);
            if (old.equals(target)) return true;
            if (!old.getFluidState().isEmpty()) {
                // Leave natural seeps and their banks in place where the new streams do not need the space.
                if (pos.getY() > sea && !waterway && old.getFluidState().is(FluidTags.WATER)) return true;
                if (pos.getY() > sea || !target.isSolidRender() || !old.getFluidState().is(FluidTags.WATER)
                        || !old.getFluidState().isSource()
                        || !(old.is(Blocks.WATER) || old.is(Blocks.KELP) || old.is(Blocks.KELP_PLANT)
                        || old.is(Blocks.SEAGRASS) || old.is(Blocks.TALL_SEAGRASS))) return false;
            } else if (!(old.isAir() || terrain(old) || SculptedFallFeature.isVegetation(old))) {
                return false;
            }
            if (target.isAir() && !old.isAir()) {
                for (Direction direction : Direction.values()) {
                    BlockPos neighbor = pos.relative(direction);
                    if (neighbor.getY() > sea && !level.getFluidState(neighbor).isEmpty()) {
                        return !waterway && level.getFluidState(neighbor).is(FluidTags.WATER);
                    }
                }
            }
            edits.put(pos, target);
            if (target == SOURCE) springs.add(pos);
            if (target == FALL) curtains.add(pos);
            if (target.is(Blocks.GRASS_BLOCK) || target.is(Blocks.MOSS_BLOCK)) greens.add(pos);
            return true;
        }

        private BlockState planned(BlockPos pos) {
            BlockState state = edits.get(pos);
            return state == null ? level.getBlockState(pos) : state;
        }

        private boolean contained(BlockPos pos) {
            if (!planned(pos.below()).isSolidRender()) return false;
            for (Direction direction : HORIZONTAL) {
                BlockState neighbor = planned(pos.relative(direction));
                if (!neighbor.isSolidRender() && !neighbor.is(Blocks.WATER)) return false;
            }
            return true;
        }

        private void dress() {
            for (BlockPos pos : greens) {
                BlockPos plant = pos.above();
                if (!planned(plant).isAir() || roll(pos.getX(), pos.getZ() + pos.getY() * 4, 9) >= 2) continue;
                edits.put(plant, (planned(pos).is(Blocks.MOSS_BLOCK) ? Blocks.MOSS_CARPET : Blocks.SHORT_GRASS)
                        .defaultBlockState());
            }
        }
    }
}
