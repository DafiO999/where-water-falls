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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Plate 03: separate streams on a mossy flight of ledges, sharing a shallow basin. */
record CloudForestVeilFeature() implements Feature {
    static final MapCodec<CloudForestVeilFeature> CODEC = MapCodec.unit(new CloudForestVeilFeature());

    // The drop is anchored at the owning chunk's center. Leave a margin inside its writable neighborhood.
    private static final int RADIUS = 22;
    private static final int SIDE_LENGTH = 2 * RADIUS + 1;
    private static final int UNKNOWN = Integer.MIN_VALUE;
    private static final List<Direction> HORIZONTAL = Direction.Plane.HORIZONTAL.stream().toList();
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FLOW = SpringWaterfallFeature.flowingWater(7);
    private static final BlockState FALL = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();

    private record Lane(int left, int right, int crest) {}

    private static final List<Lane> LANES = List.of(
            new Lane(-17, -15, 10), new Lane(-12, -11, 12), new Lane(-8, -6, 14),
            new Lane(-3, -3, 16), new Lane(1, 2, 18), new Lane(6, 7, 20), new Lane(10, 16, 22));

    private record Wet(int surface, int bed, boolean source, boolean lake) {}

    private record Layout(Wet[][] cells) {
        Wet at(int side, int row) {
            if (Math.abs(side) > RADIUS || Math.abs(row) > RADIUS) return null;
            return cells[side + RADIUS][row + RADIUS];
        }

        void put(int side, int row, Wet wet) {
            cells[side + RADIUS][row + RADIUS] = wet;
        }
    }

    private record Site(BlockPos foot, Direction down, double cost, List<Lane> lanes, Layout layout) {
        BlockPos column(int side, int row) {
            // Positive sides are to the viewer's right when looking upstream.
            return foot.relative(down.getCounterClockWise(), side).relative(down, row);
        }
    }

    @Override
    public MapCodec<CloudForestVeilFeature> codec() {
        return CODEC;
    }

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) return false;
        ChunkPos chunk = ChunkPos.containing(origin);
        BlockPos center = new BlockPos(chunk.getMiddleBlockX(), 0, chunk.getMiddleBlockZ());
        if (!WaterfallBiomes.jungle(level.getBiome(center.atY(height(level, center))))) return false;

        int[][] terrain = new int[SIDE_LENGTH][SIDE_LENGTH];
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int z = -RADIUS; z <= RADIUS; z++) {
                terrain[x + RADIUS][z + RADIUS] = ground(level, center.offset(x, 0, z));
            }
        }
        long seed = random.nextLong();
        List<Site> sites = new ArrayList<>();
        for (Direction down : HORIZONTAL) {
            Site axis = new Site(center, down, 0, LANES, null);
            int low = ground(terrain, axis, 0, 5);
            int high = Math.max(ground(terrain, axis, 13, -15), ground(terrain, axis, 0, -13));
            if (low == UNKNOWN || high == UNKNOWN || high - low < 7) continue;
            int lakeGround = lakeGround(terrain, axis);
            if (lakeGround == UNKNOWN) continue;
            for (int y = low - 5; y <= low + 4; y++) {
                int lake = Math.min(26, lakeGround - y);
                if (y < level.getSeaLevel() - 2 || lake < 9) continue;
                List<Lane> lanes = fitLanes(terrain, axis, y, lake);
                Layout layout = layout(lanes, lake, seed);
                double cost = fit(terrain, axis, layout, y);
                if (cost <= 10) sites.add(new Site(center.atY(y), down, cost + random.nextDouble() * 0.1, lanes, layout));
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
        for (Site site : sites) {
            if (new Builder(level, site, terrain, seed).build(reserved)) return WaterfallSpacing.claim(level, chunk);
        }
        return false;
    }

    private static int lakeGround(int[][] terrain, Site axis) {
        List<Integer> heights = new ArrayList<>();
        for (int row : new int[]{-20, -16}) {
            for (int side = -16; side <= 16; side += 4) {
                int y = ground(terrain, axis, side, row);
                if (y != UNKNOWN) heights.add(y);
            }
        }
        if (heights.size() < 12) return UNKNOWN;
        heights.sort(null);
        return heights.get(heights.size() / 2);
    }

    private static List<Lane> fitLanes(int[][] terrain, Site axis, int pool, int lake) {
        List<Lane> lanes = new ArrayList<>();
        for (Lane lane : LANES) {
            int head = ground(terrain, axis, (lane.left + lane.right) / 2, -lane.crest / 2 - 3);
            int crest = head == UNKNOWN ? 5 : Math.clamp(head - pool + 1, 5, lane.crest + 2);
            if (!lanes.isEmpty()) crest = Math.max(crest, lanes.getLast().crest);
            lanes.add(new Lane(lane.left, lane.right, Math.min(lake - 2, crest)));
        }
        return lanes;
    }

    private static int rimHeight(List<Lane> lanes, int side) {
        Lane left = lanes.getFirst();
        for (Lane right : lanes) {
            if (side < right.left) {
                if (left == right) return left.crest;
                return left.crest + (right.crest - left.crest) * (side - left.right) / (right.left - left.right);
            }
            if (side <= right.right) return right.crest;
            left = right;
        }
        return left.crest + Math.min(3, side - left.right);
    }

    private static double fit(int[][] terrain, Site axis, Layout layout, int pool) {
        int cells = 0;
        double cost = 0;
        for (int side = -19; side <= 19; side++) {
            for (int row = -21; row <= 19; row++) {
                Wet wet = layout.at(side, row);
                if (wet == null) continue;
                int original = ground(terrain, axis, side, row);
                if (original == UNKNOWN) return Double.POSITIVE_INFINITY;
                int fill = pool + wet.bed - original;
                if (fill > (wet.lake ? 7 : 11) || fill < -25) return Double.POSITIVE_INFINITY;
                cost += fill > 0 ? fill * 2.0 : -fill;
                cells++;
            }
        }
        return cost / cells;
    }

    private static int height(WorldGenLevel level, BlockPos column) {
        Heightmap.Types map = level instanceof Level ? Heightmap.Types.WORLD_SURFACE : Heightmap.Types.WORLD_SURFACE_WG;
        return level.getHeight(map, column.getX(), column.getZ()) - 1;
    }

    private static int ground(WorldGenLevel level, BlockPos column) {
        int top = height(level, column);
        for (int y = top; y > Math.max(level.getMinY(), top - 40); y--) {
            BlockState state = level.getBlockState(column.atY(y));
            if (natural(state)) return y;
            if (!(state.isAir() || plant(state) || state.is(BlockTags.LOGS))) return UNKNOWN;
        }
        return UNKNOWN;
    }

    private static int ground(int[][] terrain, Site site, int side, int row) {
        BlockPos column = site.column(side, row);
        return terrain[column.getX() - site.foot.getX() + RADIUS][column.getZ() - site.foot.getZ() + RADIUS];
    }

    private static boolean natural(BlockState state) {
        return SpringWaterfallFeature.isTerrain(state) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL)
                || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.CLAY) || state.is(Blocks.MUD) || state.is(Blocks.COAL_ORE) || state.is(BlockTags.COPPER_ORES)
                || state.is(BlockTags.IRON_ORES);
    }

    private static boolean plant(BlockState state) {
        return SculptedFallFeature.isVegetation(state) || state.is(Blocks.VINE) || state.is(Blocks.BAMBOO)
                || state.is(Blocks.BAMBOO_SAPLING) || state.is(Blocks.MELON) || state.is(Blocks.COCOA)
                || state.is(Blocks.SUGAR_CANE) || state.is(Blocks.BROWN_MUSHROOM) || state.is(Blocks.RED_MUSHROOM);
    }

    private static Layout layout(List<Lane> lanes, int lake, long seed) {
        Layout layout = new Layout(new Wet[SIDE_LENGTH][SIDE_LENGTH]);
        int[] front = new int[SIDE_LENGTH];
        double phase = Math.floorMod(seed, 512) * Math.PI / 256;
        for (int side = -19; side <= 19; side++) {
            double x = (side - 0.5) / 20.5;
            double center = -17.2 + 0.8 * Math.sin(side / 4.2 + phase);
            double depth = 4.2 + 0.65 * Math.cos(side / 2.8 - phase);
            for (int row = -21; row <= -12; row++) {
                double z = (row - center) / depth;
                double edge = x * x + z * z;
                if (edge >= 1) continue;
                int bed = lake - 1 - (int) (3.8 * (1 - edge));
                layout.put(side, row, new Wet(lake, bed, true, true));
                front[side + RADIUS] = row;
            }
        }

        // The feeder enters around a bend in the upstream shore. The rear bank hides its spring.
        for (int side = -15; side <= -14; side++) {
            for (int row = -21; row <= -17 && layout.at(side, row) == null; row++) {
                int surface = row == -21 ? lake + 1 : lake;
                layout.put(side, row, new Wet(surface, surface - 1, row == -21, false));
            }
        }

        for (Lane lane : lanes) {
            int saddle = -22;
            for (int side = lane.left; side <= lane.right; side++) {
                saddle = Math.max(saddle, front[side + RADIUS] + 1);
            }
            int[] profile = feederProfile(lane, lake, saddle);
            for (int side = lane.left; side <= lane.right; side++) {
                for (int row = front[side + RADIUS] + 1; row < 0; row++) {
                    int surface = row < saddle ? lake : profile[row - saddle];
                    layout.put(side, row, new Wet(surface, surface - 1, false, false));
                }
            }
        }
        for (int side = -17; side <= 17; side++) {
            for (int row = 0; row <= 19; row++) {
                Wet wet = lowerBasin(side, row);
                if (wet != null) layout.put(side, row, wet);
            }
        }
        return layout;
    }

    private static int[] feederProfile(Lane lane, int lake, int saddle) {
        int[] profile = new int[-saddle];
        int shoulder = -(lane.crest + 1) / 2;
        int span = shoulder - saddle;
        int downstream = 3;
        int flat = 0;
        for (int row = -1; row >= saddle; row--) {
            int ideal = Math.min(lane.crest, row == -1 ? 3 : -2 * row);
            if (row < shoulder) {
                ideal = lane.crest + ((lake - 1 - lane.crest) * (shoulder - row) + span / 2) / span;
            }
            // Vanilla water runs out along a flat bed. Reserve a drop for each five blocks
            // between the saddle and the foot so every branch can run from the lake alone.
            int ceiling = lake - 1 - (row - saddle) / 5;
            int surface = Math.min(ceiling, Math.max(ideal, downstream + (flat >= 5 ? 1 : 0)));
            profile[row - saddle] = surface;
            flat = surface == downstream ? flat + 1 : 1;
            downstream = surface;
        }
        return profile;
    }

    private static Wet lowerBasin(int side, int row) {
        if (row > 19) return null;
        if (row < 9) {
            int half = 17 - row;
            if (Math.abs(side) > half) return null;
            return new Wet(0, row < 6 && Math.abs(side) < half - 1 ? -2 : -1, true, false);
        }
        int center = -(row - 9) / 2;
        int half = row < 12 ? 7 - (row - 9) * 2 : 3;
        if (Math.abs(side - center) > half) return null;
        // The outflow drops over a low rock sill into a narrow lower reach.
        int surface = row < 13 ? 0 : -1;
        return new Wet(surface, surface - 1, true, false);
    }

    private static final class Builder {
        private final WorldGenLevel level;
        private final Site site;
        private final int[][] terrain;
        private final long seed;
        private final Map<BlockPos, BlockState> edits = new HashMap<>();
        private final Map<BlockPos, BlockState> fluids = new HashMap<>();

        Builder(WorldGenLevel level, Site site, int[][] terrain, long seed) {
            this.level = level;
            this.site = site;
            this.terrain = terrain;
            this.seed = seed;
        }

        boolean build(List<BoundingBox> reserved) {
            for (int row = -RADIUS; row <= RADIUS; row++) {
                for (int side = -RADIUS; side <= RADIUS; side++) {
                    if (!planColumn(side, row)) return false;
                }
            }
            plantShore();
            BoundingBox bounds = BoundingBox.encapsulatingPositions(edits.keySet()).orElse(null);
            if (bounds == null || reserved.stream().anyMatch(bounds.inflatedBy(1)::intersects)
                    || !edits.keySet().stream().allMatch(level::ensureCanWrite)) return false;
            for (Map.Entry<BlockPos, BlockState> entry : fluids.entrySet()) {
                if (entry.getValue() != FALL && !contained(entry.getKey())) return false;
            }

            edits.forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS));
            WaterfallCanopy.record(level, edits);
            fluids.forEach((pos, state) -> level.scheduleTick(pos, state.getFluidState().getType(), 0));
            List<WaterfallEffects.Impact> impacts = new ArrayList<>();
            for (Lane lane : site.lanes) {
                // Two blocks of falling water above the pool let the existing spray effect find each landing.
                impacts.add(new WaterfallEffects.Impact(site.column((lane.left + lane.right) / 2, 0).above(),
                        lane.right - lane.left + 1, lane.crest, site.down));
            }
            WaterfallEffects.addImpacts(level.getChunk(site.foot), impacts);
            for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++) {
                for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++) {
                    WaterfallEffects.addFootprint(level.getChunk(x, z), bounds);
                }
            }
            if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                LogUtils.getLogger().info("Generated cloud forest veil facing {} at {}", site.down, site.foot.toShortString());
            }
            return true;
        }

        private boolean planColumn(int side, int row) {
            Wet water = site.layout.at(side, row);
            int oldY = ground(terrain, site, side, row);
            int pool = site.foot.getY();
            int distance = 4;
            int bank = UNKNOWN;
            boolean lakeBank = false;
            for (int ds = -3; ds <= 3; ds++) {
                for (int dr = -3; dr <= 3; dr++) {
                    Wet neighbor = site.layout.at(side + ds, row + dr);
                    if (neighbor == null) continue;
                    int d = Math.abs(ds) + Math.abs(dr);
                    if (d < distance) {
                        bank = neighbor.surface;
                        distance = d;
                        lakeBank = neighbor.lake;
                    } else if (d == distance) {
                        bank = Math.max(bank, neighbor.surface);
                        lakeBank |= neighbor.lake;
                    }
                }
            }
            boolean face = row < 0 && row >= -17 && side >= -20 && side <= 19;
            if (!face && distance > 3) return true;
            if (oldY == UNKNOWN) return water == null && distance >= 2;

            int surface = oldY - pool;
            if (face) {
                int crest = rimHeight(site.lanes, side);
                int ripple = Math.floorMod(row / 2 * 7 + side / 2 * 17 + seed, 3) - 1;
                int slope = Math.min(crest, -row * 2) + ripple;
                if (water == null && distance > 1) {
                    slope += (int) Math.round(2.2 * TerrainBlend.bedding(seed, side, row, slope));
                }
                double across = Math.min(side + 21, 20 - side) / 6.0;
                double fade = TerrainBlend.rounded(seed, side, row, across, (row + 18) / 6.0);
                surface = TerrainBlend.height(surface, slope, fade);
            }
            if (water == null && distance <= 3) {
                int shore = bank + 1 + (distance - 1) * 2;
                if (distance == 1) {
                    surface = lakeBank ? Math.max(surface, bank) : Math.clamp(surface, bank, shore + (face ? 1 : 0));
                } else if (!face) {
                    surface += (shore - surface) / (distance + 1);
                }
            }

            int floor = water == null ? surface : water.bed;
            if (water == null && distance == 1 && Math.abs(floor + pool - oldY) > 18) return false;
            Wet upstream = site.layout.at(side, row - 1);
            int wetTop = water == null ? floor : water.surface;
            if (water != null && upstream != null) wetTop = Math.max(wetTop, upstream.surface);
            if (water != null && !water.lake && row < 0) {
                for (int d : new int[]{-1, 1}) {
                    Wet neighbor = site.layout.at(side + d, row);
                    if (neighbor != null && neighbor.lake) wetTop = Math.max(wetTop, neighbor.surface);
                }
            }

            BlockPos column = site.column(side, row);
            boolean boulder = water == null && row > 2 && distance == 1 && pick(side, row, 17) < 2;
            int bottom = Math.min(oldY + 1, floor + pool - 1);
            int top = Math.max(oldY + 2, wetTop + pool + 2);
            BlockState cap = cap(side, row, face, water, boulder);
            for (int y = bottom; y <= top; y++) {
                BlockPos pos = column.atY(y);
                if (!inside(pos)) return false;
                int offset = y - pool;
                BlockState state = AIR;
                if (offset == floor) {
                    state = cap;
                } else if (offset < floor) {
                    state = Blocks.STONE.defaultBlockState();
                } else if (water != null && offset <= wetTop) {
                    state = offset > water.surface ? FALL : water.source ? WATER : FLOW;
                } else if (water == null && offset == floor + 1 && boulder) {
                    state = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
                } else if (water == null && cap.is(Blocks.GRASS_BLOCK) && offset == floor + 1 && pick(side, row, 11) < 3) {
                    state = Blocks.FERN.defaultBlockState();
                }
                if (!planBlock(pos, state)) return false;
            }
            return true;
        }

        private BlockState cap(int side, int row, boolean face, Wet water, boolean boulder) {
            int mix = pick(side, row, 11);
            if (water != null && water.lake) {
                if (water.surface - water.bed == 1) {
                    return (mix < 6 ? Blocks.GRAVEL : Blocks.SAND).defaultBlockState();
                }
                return (mix < 5 ? Blocks.CLAY : mix < 9 ? Blocks.ANDESITE : Blocks.MOSSY_COBBLESTONE).defaultBlockState();
            }
            if (face || boulder) {
                if (mix < 4) return Blocks.MOSS_BLOCK.defaultBlockState();
                if (mix < 9) return Blocks.MOSSY_COBBLESTONE.defaultBlockState();
                return Blocks.ANDESITE.defaultBlockState();
            }
            if (water != null) {
                return (mix < 3 ? Blocks.GRAVEL : mix < 7 ? Blocks.COBBLESTONE : Blocks.MOSSY_COBBLESTONE).defaultBlockState();
            }
            return Blocks.GRASS_BLOCK.defaultBlockState();
        }

        private void plantShore() {
            for (int side = -19; side <= 19; side++) {
                for (int row = -21; row <= -16; row++) {
                    Wet lake = site.layout.at(side, row);
                    if (lake == null || !lake.lake || site.layout.at(side, row - 1) != null || pick(side, row, 7) != 0) continue;
                    BlockPos shore = site.column(side, row - 1).above(lake.surface);
                    if (!get(shore).is(Blocks.GRASS_BLOCK) || !get(shore.above()).isAir()) continue;
                    edits.put(shore.above(), Blocks.SUGAR_CANE.defaultBlockState());
                }
            }
        }

        private int pick(int side, int row, int count) {
            return Math.floorMod(seed + side * 37531L + row * 23743L + (side * row * 397L), count);
        }

        private boolean planBlock(BlockPos pos, BlockState target) {
            BlockState old = get(pos);
            if (old.equals(target)) return true;
            if (old.is(BlockTags.LOGS) && !removeTree(pos)) return false;
            if (old.is(Blocks.BAMBOO) || old.is(Blocks.BAMBOO_SAPLING)) {
                // Its stem can extend well above the ground edits. Clear it from the cut upward.
                BlockPos stem = pos.above();
                while (stem.getY() < level.getMaxY() && get(stem).is(Blocks.BAMBOO)) {
                    edits.put(stem, AIR);
                    stem = stem.above();
                }
            }
            if (!old.getFluidState().isEmpty() || !(old.isAir() || natural(old) || plant(old)
                    || old.is(BlockTags.LOGS))) return false;
            if (target.isAir() && !old.isAir()) {
                for (Direction direction : Direction.values()) {
                    if (!level.getFluidState(pos.relative(direction)).isEmpty()) return false;
                }
            }
            edits.put(pos, target);
            if (target.is(Blocks.WATER)) fluids.put(pos, target);
            return true;
        }

        private boolean removeTree(BlockPos start) {
            Set<BlockPos> logs = new HashSet<>();
            ArrayDeque<BlockPos> queue = new ArrayDeque<>();
            logs.add(start);
            queue.add(start);
            while (!queue.isEmpty()) {
                BlockPos log = queue.removeFirst();
                for (BlockPos near : BlockPos.betweenClosed(log.offset(-1, -1, -1), log.offset(1, 1, 1))) {
                    if (logs.contains(near) || !get(near).is(BlockTags.LOGS)) continue;
                    if (!inside(near) || logs.size() >= 256) return false;
                    BlockPos next = near.immutable();
                    logs.add(next);
                    queue.add(next);
                }
            }
            logs.forEach(log -> edits.put(log, AIR));
            return true;
        }

        private boolean inside(BlockPos pos) {
            return Math.abs(pos.getX() - site.foot.getX()) <= RADIUS
                    && Math.abs(pos.getZ() - site.foot.getZ()) <= RADIUS
                    && pos.getY() > level.getMinY() && pos.getY() < level.getMaxY();
        }

        private BlockState get(BlockPos pos) {
            BlockState state = edits.get(pos);
            return state != null ? state : level.getBlockState(pos);
        }

        private boolean contained(BlockPos pos) {
            if (!holdsWater(get(pos.below()))) return false;
            for (Direction direction : HORIZONTAL) {
                if (!holdsWater(get(pos.relative(direction)))) return false;
            }
            return true;
        }

        private static boolean holdsWater(BlockState state) {
            return state.is(Blocks.WATER) || state.isSolidRender();
        }
    }
}
