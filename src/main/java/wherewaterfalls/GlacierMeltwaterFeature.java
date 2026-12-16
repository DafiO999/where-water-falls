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

/** Plate 05: a meltwater sheet below a scalloped ice shelf and a braided moraine channel. */
record GlacierMeltwaterFeature() implements Feature {
    static final MapCodec<GlacierMeltwaterFeature> CODEC = MapCodec.unit(new GlacierMeltwaterFeature());
    private static final int RADIUS = 22;
    private static final int STREAM = -8;
    private static final int HALF_LIP = 3;
    private static final int HEAD = -17;
    private static final int LIP = -5;
    private static final int DROP = 12;
    private static final int TAIL = 19;
    private static final int UNKNOWN = Integer.MIN_VALUE;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState STILL = Blocks.WATER.defaultBlockState();
    private static final BlockState FLOW = SpringWaterfallFeature.flowingWater(7);
    private static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    private static final List<Direction> HORIZONTAL = Direction.Plane.HORIZONTAL.stream().toList();

    @Override
    public MapCodec<GlacierMeltwaterFeature> codec() {
        return CODEC;
    }

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) return false;
        ChunkPos chunk = ChunkPos.containing(origin);
        BlockPos center = new BlockPos(chunk.getMiddleBlockX(), 0, chunk.getMiddleBlockZ());
        BlockPos surface = center.atY(height(level, center));
        var biome = level.getBiome(surface);
        if (!WaterfallBiomes.mountain(biome) || !biome.value().coldEnoughToSnow(surface, level.getSeaLevel())) return false;

        int size = 2 * RADIUS + 1;
        int[][] ground = new int[size][size];
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int z = -RADIUS; z <= RADIUS; z++) {
                ground[x + RADIUS][z + RADIUS] = groundHeight(level, center.offset(x, 0, z));
            }
        }

        List<Site> sites = new ArrayList<>();
        for (Direction down : HORIZONTAL) {
            Site axis = new Site(center, down, 0);
            int head = ground(ground, axis, STREAM, -13);
            int foot = ground(ground, axis, STREAM, 1);
            int tail = ground(ground, axis, 5, 18);
            if (head == UNKNOWN || foot == UNKNOWN || tail == UNKNOWN || head - foot < 5) continue;
            for (int pool = foot - 4; pool <= foot + 1; pool++) {
                if (pool <= level.getSeaLevel() + 4 || head < pool + 7 || tail > pool + 10) continue;
                double cost = fit(ground, axis, pool);
                if (cost <= 9) sites.add(new Site(center.atY(pool), down, cost + random.nextDouble() * 0.2));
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
        long seed = random.nextLong();
        for (int i = 0; i < Math.min(8, sites.size()); i++) {
            if (new Builder(level, sites.get(i), ground, seed).build(reserved)) return WaterfallSpacing.claim(level, chunk);
        }
        return false;
    }

    private record Site(BlockPos outlet, Direction down, double cost) {
        BlockPos column(int side, int row) {
            return outlet.relative(down, row).relative(down.getCounterClockWise(), side);
        }
    }

    private record Water(int surface, int floor, boolean still) {}

    private static Water channel(int side, int row) {
        if (row < LIP) {
            return row < HEAD || Math.abs(side - STREAM) > HALF_LIP ? null : new Water(DROP, DROP - 2, true);
        }
        if (row > TAIL) return null;
        int center = STREAM + Math.max(0, (row - 1) * 3 / 4);
        int half = row < 3 ? 4 + Math.min(2, (row - LIP) / 2) : Math.min(7, 4 + (row - 3) / 3);
        if (row > 16) half -= row - 16;
        if (Math.abs(side - center) > half) return null;
        // Gravel bars leave a branch on each side. The spreads rejoin before the next step.
        boolean upperBar = row >= 6 && row <= 10 && Math.abs(side - center) <= (row == 8 ? 1 : 0);
        boolean lowerBar = row >= 13 && row <= 16 && Math.abs(side - center + 2) <= (row == 14 ? 1 : 0);
        if (upperBar || lowerBar) return null;
        int y = row <= 2 ? 0 : -(1 + (row - 3) / 4);
        // Leave the last riffle flowing. A row of exposed sources here freezes across the channel.
        boolean pools = row <= 2 || row == TAIL;
        int depth = pools && Math.abs(side - center) < half - 1 ? 2 : 1;
        return new Water(y, y - depth, pools);
    }

    private static double fit(int[][] heights, Site site, int pool) {
        int samples = 0;
        double cost = 0;
        for (int s = -15; s <= 15; s++) {
            for (int r = HEAD; r <= TAIL; r++) {
                Water channel = channel(s, r);
                if (channel == null) continue;
                int ground = ground(heights, site, s, r);
                if (ground == UNKNOWN) return Double.POSITIVE_INFINITY;
                int delta = pool + channel.floor - ground;
                if (delta > 7 || delta < -17) return Double.POSITIVE_INFINITY;
                cost += delta > 0 ? delta * 2 : -delta;
                samples++;
            }
        }
        return cost / samples;
    }

    private static int ground(int[][] heights, Site site, int side, int row) {
        BlockPos column = site.column(side, row);
        return heights[column.getX() - site.outlet.getX() + RADIUS][column.getZ() - site.outlet.getZ() + RADIUS];
    }

    private static int height(WorldGenLevel level, BlockPos column) {
        Heightmap.Types map = level instanceof Level ? Heightmap.Types.WORLD_SURFACE : Heightmap.Types.WORLD_SURFACE_WG;
        return level.getHeight(map, column.getX(), column.getZ()) - 1;
    }

    private static int groundHeight(WorldGenLevel level, BlockPos column) {
        int top = height(level, column);
        for (int y = top; y > Math.max(top - 30, level.getMinY()); y--) {
            BlockState state = level.getBlockState(column.atY(y));
            if (terrain(state)) return y;
            if (!(state.isAir() || state.is(BlockTags.LOGS) || plant(state))) return UNKNOWN;
        }
        return UNKNOWN;
    }

    private static boolean plant(BlockState state) {
        return SculptedFallFeature.isVegetation(state) || state.is(Blocks.POWDER_SNOW);
    }

    private static boolean terrain(BlockState state) {
        return SpringWaterfallFeature.isTerrain(state) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL)
                || state.is(Blocks.ICE) || state.is(Blocks.BLUE_ICE) || state.is(Blocks.COBBLED_DEEPSLATE)
                || state.is(Blocks.INFESTED_STONE) || state.is(Blocks.COAL_ORE) || state.is(Blocks.EMERALD_ORE)
                || state.is(BlockTags.IRON_ORES) || state.is(BlockTags.COPPER_ORES);
    }

    private static boolean fall(int side, int row) {
        return row == LIP && Math.abs(side - STREAM) <= HALF_LIP;
    }

    private static final class Builder {
        private final WorldGenLevel level;
        private final Site site;
        private final int[][] heights;
        private final long seed;
        private final Map<BlockPos, BlockState> edits = new HashMap<>();
        private final Map<BlockPos, BlockState> fluids = new HashMap<>();

        Builder(WorldGenLevel level, Site site, int[][] heights, long seed) {
            this.level = level;
            this.site = site;
            this.heights = heights;
            this.seed = seed;
        }

        boolean build(List<BoundingBox> reserved) {
            for (int side = -RADIUS; side <= RADIUS; side++) {
                for (int row = -21; row <= 22; row++) {
                    if (!planColumn(side, row)) return false;
                }
            }
            BoundingBox bounds = BoundingBox.encapsulatingPositions(edits.keySet()).orElse(null);
            if (bounds == null || reserved.stream().anyMatch(bounds.inflatedBy(1)::intersects)
                    || !edits.keySet().stream().allMatch(level::ensureCanWrite)) return false;
            for (Map.Entry<BlockPos, BlockState> fluid : fluids.entrySet()) {
                if (fluid.getValue() != FALLING && !contained(fluid.getKey())) return false;
            }

            edits.forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS));
            WaterfallCanopy.record(level, edits);
            fluids.forEach((pos, state) -> level.scheduleTick(pos, state.getFluidState().getType(), 0));
            BlockPos splash = site.column(STREAM, LIP).above();
            WaterfallEffects.addImpacts(level.getChunk(splash),
                    List.of(new WaterfallEffects.Impact(splash, 2 * HALF_LIP + 1, DROP, site.down)));
            for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++) {
                for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++) {
                    WaterfallEffects.addFootprint(level.getChunk(x, z), bounds);
                }
            }
            if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                LogUtils.getLogger().info("Generated glacier meltwater facing {} at {}", site.down, site.outlet.toShortString());
            }
            return true;
        }

        private boolean planColumn(int side, int row) {
            Water flow = channel(side, row);
            int distance = 5;
            int bank = UNKNOWN;
            for (int dx = -3; dx <= 3; dx++) {
                for (int dr = -3; dr <= 3; dr++) {
                    Water near = channel(side + dx, row + dr);
                    if (near == null || dr + row < LIP) continue;
                    int d = Math.abs(dx) + Math.abs(dr);
                    if (d < distance) {
                        distance = d;
                        bank = near.surface;
                    } else if (d == distance) {
                        bank = Math.max(bank, near.surface);
                    }
                }
            }
            boolean ice = Math.abs(side) <= 19 && row >= -20 && row <= -1;
            boolean feederEdge = Math.abs(side - STREAM) <= HALF_LIP + 1 && row >= HEAD - 1 && row < LIP;
            if (flow == null && !ice && !feederEdge && distance > 3) return true;
            int original = ground(heights, site, side, row);
            if (original == UNKNOWN) return flow == null && distance > 1 && !feederEdge;
            int pool = site.outlet.getY();
            int natural = original - pool;

            int floor = natural;
            if (distance <= 3) {
                int shore = bank + Math.max(0, distance - 1);
                floor = distance <= 1 ? shore : (shore + natural) / 2;
                if (roll(Math.floorDiv(side, 3), Math.floorDiv(row, 3), 7) < 2) floor++;
            } else if (ice) {
                floor = Math.min(2 + Math.abs(side) / 6, natural);
            }
            if (flow != null) floor = flow.floor;
            if (flow == null && feederEdge) floor = Math.max(DROP + 1, Math.min(natural, DROP + 3));
            int iceHeight = iceHeight(side, row, natural);
            int tongueHeight = ice && flow == null && side > STREAM + HALF_LIP + 1
                    ? tongueHeight(side, row, floor, iceHeight) : floor - 1;
            int rubble = flow == null && row >= LIP ? rubbleHeight(side, row, distance) : 0;
            int bottom = Math.min(natural + 1, floor - 1);
            int top = Math.max(natural + 2, Math.max(Math.max(iceHeight, DROP + 3), floor + rubble + 1));
            for (int y = bottom; y <= top; y++) {
                BlockState target = state(side, row, y, floor, iceHeight, tongueHeight, flow, ice, rubble);
                if (target == null) continue;
                BlockPos pos = site.column(side, row).atY(pool + y);
                if (pos.getY() <= level.getMinY() || pos.getY() >= level.getMaxY()) return false;
                BlockState old = level.getBlockState(pos);
                if (old.equals(target)) continue;
                if (!old.getFluidState().isEmpty() || !(old.isAir() || terrain(old) || plant(old))) return false;
                if (target.isAir() && !old.isAir()) {
                    for (Direction direction : Direction.values()) {
                        if (!level.getFluidState(pos.relative(direction)).isEmpty()) return false;
                    }
                }
                edits.put(pos, target);
                if (target.is(Blocks.WATER)) fluids.put(pos, target);
            }
            return true;
        }

        private BlockState state(int side, int row, int y, int floor, int iceHeight, int tongueHeight, Water flow,
                                 boolean ice, int rubble) {
            if (fall(side, row) && y > 0 && y <= DROP) return FALLING;
            if (flow != null) {
                if (row < LIP) {
                    // The spring and feeder stay under an ice roof so the source does not freeze.
                    if (y >= DROP + 1 && y <= DROP + 2) {
                        boolean lipUnderside = row >= LIP - 2 && y == DROP + 1;
                        return (lipUnderside ? Blocks.BLUE_ICE : Blocks.PACKED_ICE).defaultBlockState();
                    }
                    if (y > DROP + 2 && y <= iceHeight) return iceRock(side, row, y, iceHeight);
                }
                int surface = flow.surface;
                if (y > surface && y <= upstreamLevel(side, row, surface)) return FALLING;
                if (y > floor && y <= surface) return flow.still || y < surface ? STILL : FLOW;
                if (y == floor) return (row < LIP ? Blocks.PACKED_ICE : Blocks.GRAVEL).defaultBlockState();
                if (y < floor) return Blocks.STONE.defaultBlockState();
                return AIR;
            }

            if (Math.abs(side - STREAM) == HALF_LIP + 1 && row >= LIP - 3 && row < LIP && y >= 2 && y <= floor) {
                if (row == LIP - 1 && y <= DROP - 5 - roll(side, row, 3)) return AIR;
                return (y < DROP - 2 ? Blocks.BLUE_ICE : Blocks.PACKED_ICE).defaultBlockState();
            }
            if (ice && y >= floor && y <= iceHeight) {
                if (y <= tongueHeight) {
                    int layer = Math.floorMod(y + Math.floorDiv(side, 4) - Math.floorDiv(row, 5), 6);
                    return (layer < 2 ? Blocks.BLUE_ICE : Blocks.PACKED_ICE).defaultBlockState();
                }
                if (row <= iceFace(side, y, iceHeight)) return iceRock(side, row, y, iceHeight);
            }
            if (y < floor) return Blocks.STONE.defaultBlockState();
            if (y <= floor + rubble) return rubble > 0 ? erratic(side, row, y, floor + rubble) : moraine(side, row);
            return AIR;
        }

        private static int upstreamLevel(int side, int row, int surface) {
            if (row <= LIP) return surface;
            Water behind = channel(side, row - 1);
            return behind == null ? surface : Math.max(surface, behind.surface);
        }

        private int iceHeight(int side, int row, int natural) {
            int cap = 12 - side / 4 + roll(Math.floorDiv(side, 4), Math.floorDiv(row, 5), 4) - 1;
            if (roll(Math.floorDiv(side + 1, 3), Math.floorDiv(row + 2, 4), 11) < 2) cap--;
            if (Math.abs(side - STREAM) <= HALF_LIP + 1 && row < LIP) cap = Math.max(DROP + 2, cap);
            double blend = TerrainBlend.rounded(seed, side, row, (20 - Math.abs(side)) / 6.0, (row + 21) / 6.0);
            return TerrainBlend.height(natural, cap, blend);
        }

        private static int tongueHeight(int side, int row, int floor, int cap) {
            // Extend the ice into the hollow beside the shelf, tapering into the moraine.
            double center = 8 + 1.3 * Math.sin((row + 14) * 0.33);
            double halfWidth = 13 - Math.max(0, row + 11) * 0.3;
            double across = (side - center) / halfWidth;
            double flank = 1 - across * across;
            double downhill = (1 - row) / 12.0;
            double thickness = Math.min(1, Math.min(flank * 1.65, downhill));
            return thickness > 0 ? floor + (int) Math.round((cap - floor) * thickness) : floor - 1;
        }

        private double iceFace(int side, int y, int top) {
            double phase = Math.floorMod(seed, 32);
            double scallop = 2.25 + 1.25 * Math.sin(side * 0.61 + phase)
                    + 0.65 * Math.sin(side * 1.07 - phase);
            double fraction = Math.clamp(y / (double) Math.max(1, top), 0, 1);
            double recess = scallop * Math.max(0, 1 - fraction * 1.9);
            double shelf = fraction > 0.62
                    ? (1.55 + 0.45 * Math.sin(side * 0.4 - phase)) * Math.sin((fraction - 0.62) * Math.PI / 0.5)
                    : 0;
            double beds = 1.55 * TerrainBlend.bedding(seed, side, LIP, y) * Math.sin(fraction * Math.PI);
            return LIP - 2 - (side - STREAM) * 0.19 - recess + shelf + beds;
        }

        private BlockState iceRock(int side, int row, int y, int top) {
            if (y == top) {
                boolean supportedGravel = row <= iceFace(side, y - 1, top)
                        && roll(Math.floorDiv(side, 3), Math.floorDiv(row - 1, 3), 8) < 3;
                return (supportedGravel ? Blocks.GRAVEL : Blocks.SNOW_BLOCK).defaultBlockState();
            }
            if (y < top * 0.68 && row + 1.8 > iceFace(side, y, top)) return Blocks.BLUE_ICE.defaultBlockState();
            return Blocks.PACKED_ICE.defaultBlockState();
        }

        private int rubbleHeight(int side, int row, int distance) {
            double mound = Math.max(rockFootprint(side, row, -13, -3, 3, 3),
                    rockFootprint(side, row, -1, 1, 2.6, 2.4));
            mound = Math.max(mound, rockFootprint(side, row, -9, 11, 2.5, 2.7));
            mound = Math.max(mound, rockFootprint(side, row, 8, 11, 3.0, 3.6));
            if (mound > 0) return 1 + (int) Math.floor(mound * 3);
            if (distance == 1 && roll(Math.floorDiv(side, 2), Math.floorDiv(row, 2), 11) < 3) return 1;
            return 0;
        }

        private double rockFootprint(int side, int row, int center, int station, double width, double length) {
            double x = (side - center) / width;
            double z = (row - station) / length;
            return 0.87 + roll(side, row, 7) * 0.04 - x * x - z * z;
        }

        private BlockState erratic(int side, int row, int y, int top) {
            int mix = roll(side, row, 13);
            if (y == top && mix == 0) return Blocks.SNOW_BLOCK.defaultBlockState();
            return (mix < 3 ? Blocks.TUFF : Blocks.COBBLED_DEEPSLATE).defaultBlockState();
        }

        private BlockState moraine(int side, int row) {
            int mix = roll(Math.floorDiv(side, 2), Math.floorDiv(row, 2), 11);
            if (mix == 0) return Blocks.SNOW_BLOCK.defaultBlockState();
            if (mix < 6) return Blocks.GRAVEL.defaultBlockState();
            return (mix < 7 ? Blocks.TUFF : Blocks.COBBLED_DEEPSLATE).defaultBlockState();
        }

        private int roll(int side, int row, int limit) {
            long h = seed ^ side * 0x9E3779B97F4A7C15L ^ row * 0xC2B2AE3D27D4EB4FL;
            h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
            return Math.floorMod(h ^ (h >>> 27), limit);
        }

        private BlockState planned(BlockPos pos) {
            BlockState edit = edits.get(pos);
            return edit == null ? level.getBlockState(pos) : edit;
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
