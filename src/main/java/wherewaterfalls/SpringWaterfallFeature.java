package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.Fluids;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.function.Predicate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

record SpringWaterfallFeature(SpringWaterfallFeature.Shape shape) implements Feature {
    static final MapCodec<SpringWaterfallFeature> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            StringRepresentable.fromEnum(Shape::values).optionalFieldOf("shape", Shape.LARGE)
                    .forGetter(SpringWaterfallFeature::shape)
    ).apply(instance, SpringWaterfallFeature::new));

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");
    private static final int MAX_TREAD_LENGTH = 3;
    private static final int MAX_TREAD_BANK_BLOCKS = 2;
    private static final int MAX_BASIN_BANK_BLOCKS = 2;
    private static final List<Integer> LIP_OFFSETS = List.of(0, -1, 1, -2, 2);
    private static final List<Integer> CLIFF_OFFSETS = List.of(0, -1, 1);

    @Override
    public MapCodec<SpringWaterfallFeature> codec() {
        return CODEC;
    }

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) {
            return false;
        }

        ChunkPos chunk = ChunkPos.containing(origin);
        // Keep the source, flow, and the terrain that contains them inside the owning chunk.
        int sampleWidth = 16 - 2 * shape.chunkMargin;
        int[] columns = new int[sampleWidth * sampleWidth];
        for (int i = 0; i < columns.length; i++) {
            columns[i] = i;
        }
        boolean allowDrySpring = random.nextInt(4) == 0;
        int maxSourceDepth = shape == Shape.LARGE ? 6 : 4;
        List<Boolean> stepModes = List.of(true, false);
        List<BoundingBox> protectedAreas = null;
        Plan best = null;
        for (int attempt = 0; attempt < Math.min(shape.attempts, columns.length); attempt++) {
            // Sample each column at most once, even when the terrain offers very few sites.
            int index = attempt + random.nextInt(columns.length - attempt);
            int column = columns[index];
            columns[index] = columns[attempt];
            int x = chunk.getBlockX(column % sampleWidth + shape.chunkMargin);
            int z = chunk.getBlockZ(column / sampleWidth + shape.chunkMargin);
            int surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);

            for (int depth = 1; depth <= maxSourceDepth; depth++) {
                Feed feed = findFeed(level, new BlockPos(x, surface - depth, z), allowDrySpring);
                if (feed == null) {
                    continue;
                }
                for (boolean stepped : stepModes) {
                    Lane lane = findLane(level, chunk, feed, stepped);
                    if (lane == null) {
                        continue;
                    }
                    List<Lane> lanes = widen(level, chunk, lane, allowDrySpring);
                    if (lanes.size() < shape.minWidth) {
                        continue;
                    }
                    if (protectedAreas == null) {
                        protectedAreas = findProtectedAreas(level, chunk);
                    }
                    for (int width = lanes.size(); width >= shape.minWidth; width--) {
                        List<Lane> span = lanes.subList(0, width);
                        int score = score(span);
                        if (best != null && score <= best.score()) {
                            break;
                        }
                        Plan plan = planFall(level, chunk, span, protectedAreas, score);
                        if (plan != null) {
                            best = plan;
                            break;
                        }
                    }
                    if (best != null && shape != Shape.LARGE) {
                        placeFall(level, chunk, best);
                        return WaterfallSpacing.claim(level, chunk);
                    }
                }
            }
        }
        if (best == null) {
            return false;
        }
        placeFall(level, chunk, best);
        return WaterfallSpacing.claim(level, chunk);
    }

    private static int score(List<Lane> lanes) {
        Lane center = lanes.getFirst();
        int relief = center.first().outlet().getY() - center.finalDrop().landing().getY();
        int branches = center.step() == null ? 0 : 1 + center.step().branches().size();
        return relief + (lanes.size() - 1) * 4 + branches * 5;
    }

    static boolean fitsChunk(ChunkPos chunk, BlockPos pos, int margin) {
        return pos.getX() >= chunk.getMinBlockX() + margin && pos.getX() <= chunk.getMaxBlockX() - margin
                && pos.getZ() >= chunk.getMinBlockZ() + margin && pos.getZ() <= chunk.getMaxBlockZ() - margin;
    }

    private static Feed findFeed(WorldGenLevel level, BlockPos lip, boolean allowDrySpring) {
        BlockState roof = level.getBlockState(lip.above());
        if (!isTerrain(level.getBlockState(lip)) || !isTerrain(level.getBlockState(lip.below()))
                || roof.getBlock() instanceof FallingBlock) {
            return null;
        }

        Direction outlet = null;
        Direction pool = null;
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            BlockPos neighbor = lip.relative(direction);
            BlockState state = level.getBlockState(neighbor);
            if (outlet == null && state.isAir()) {
                outlet = direction;
            } else if (pool == null && isWaterSource(state) && level.isEmptyBlock(neighbor.above())) {
                pool = direction;
            } else if (!isTerrain(state)) {
                return null;
            }
        }

        if (outlet == null || (pool != null && pool != outlet.getOpposite())) {
            return null;
        }
        Feed feed = new Feed(lip, outlet, pool != null);
        BlockPos supply = feed.supply();
        Biome biome = level.getBiome(supply).value();
        if ((!feed.poolFed() && !allowDrySpring && !biome.hasPrecipitation())
                || (biome.coldEnoughToSnow(supply, level.getSeaLevel())
                && !isTerrain(level.getBlockState(supply.above())))) {
            return null;
        }
        return feed;
    }

    private Lane findLane(WorldGenLevel level, ChunkPos chunk, Feed feed, boolean stepped) {
        Drop first = findDrop(level, feed.lip().relative(feed.direction()),
                shape == Shape.LARGE ? 3 : shape.minDrop, shape.maxDrop);
        if (first == null) {
            return null;
        }

        if (stepped) {
            Step step = findStep(level, chunk, feed.direction(), first);
            return step == null ? null : new Lane(feed, first, step, step.lower().basin());
        }
        if (shape == Shape.LARGE && first.height() <= shape.minDrop) {
            return null;
        }
        Basin basin = findBasin(level, first.landing());
        return basin == null ? null : new Lane(feed, first, null, basin);
    }

    private static Drop findDrop(WorldGenLevel level, BlockPos outlet, int minDrop, int maxDrop) {
        if (!level.isEmptyBlock(outlet) || level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                outlet.getX(), outlet.getZ()) > outlet.getY()) {
            return null;
        }

        for (int height = 0; height <= maxDrop; height++) {
            BlockPos landing = outlet.below(height + 1);
            if (!level.isEmptyBlock(landing)) {
                return height >= minDrop ? new Drop(outlet, landing) : null;
            }
        }
        return null;
    }

    private Step findStep(WorldGenLevel level, ChunkPos chunk, Direction forward, Drop first) {
        boolean allowBranches = shape == Shape.LARGE;
        int minDrop = allowBranches ? Math.max(3, 12 - first.height()) : Math.max(2, 6 - first.height());
        int maxDrop = allowBranches ? shape.maxDrop - first.height() : shape.maxDrop;
        BlockPos start = first.landing();
        BlockState ledge = level.getBlockState(start);
        Map<BlockPos, BlockState> banks = new LinkedHashMap<>();
        if (minDrop > maxDrop || !isTerrain(ledge) || !fitBank(level, start.relative(forward.getOpposite()), ledge, banks,
                MAX_TREAD_BANK_BLOCKS)) {
            return null;
        }

        List<BlockPos> tread = new ArrayList<>(MAX_TREAD_LENGTH);
        BlockPos next = start;
        List<LowerDrop> branches = new ArrayList<>(2);
        for (int length = 1; length <= MAX_TREAD_LENGTH; length++) {
            if (!fitsChunk(chunk, next, 1)) {
                return null;
            }
            BlockState ground = level.getBlockState(next);
            if (!isTerrain(ground) || !isTerrain(level.getBlockState(next.below()))
                    || !level.isEmptyBlock(next.above())) {
                return null;
            }

            BlockPos ahead = next.relative(forward);
            if (!fitsChunk(chunk, ahead, 1)) {
                return null;
            }
            boolean atEdge = level.isEmptyBlock(ahead);
            for (Direction side : List.of(forward.getClockWise(), forward.getCounterClockWise())) {
                BlockPos edge = next.relative(side);
                if (fitBank(level, edge, ground, banks, MAX_TREAD_BANK_BLOCKS)) {
                    continue;
                }
                // Vanilla water splits at a fork when each outlet drops immediately past the ledge.
                LowerDrop branch = allowBranches && atEdge && fitsChunk(chunk, edge, 1)
                        ? findLowerDrop(level, edge, 2, maxDrop) : null;
                if (branch == null) {
                    return null;
                }
                branches.add(branch);
            }

            tread.add(next);
            next = ahead;
            if (!atEdge) {
                continue;
            }

            LowerDrop lower = findLowerDrop(level, next, minDrop, maxDrop);
            return lower == null ? null : new Step(tread, banks, lower, branches);
        }
        return null;
    }

    static LowerDrop findLowerDrop(WorldGenLevel level, BlockPos outlet, int minDrop, int maxDrop) {
        Drop drop = findDrop(level, outlet, minDrop, maxDrop);
        if (drop == null) {
            return null;
        }
        Basin basin = findBasin(level, drop.landing());
        return basin == null ? null : new LowerDrop(drop, basin);
    }

    static boolean fitBank(WorldGenLevel level, BlockPos pos, BlockState material,
                           Map<BlockPos, BlockState> banks, int limit) {
        BlockState state = level.getBlockState(pos);
        if (isTerrain(state)) {
            return true;
        }
        // A supported block can close a shallow gap in the ledge without building a new wall.
        if (!state.isAir() || banks.size() >= limit || !isTerrain(level.getBlockState(pos.below()))) {
            return false;
        }
        banks.put(pos, material);
        return true;
    }

    private List<Lane> widen(WorldGenLevel level, ChunkPos chunk, Lane center, boolean allowDrySpring) {
        int maxWidth = center.step() == null ? shape.maxWidth : Math.min(7, shape.maxWidth);
        List<Lane> lanes = new ArrayList<>(maxWidth);
        lanes.add(center);
        Feed feed = center.feed();
        Direction forward = feed.direction();
        List<Direction> sides = List.of(forward.getClockWise(), forward.getCounterClockWise());
        Lane[] edges = {center, center};
        while (lanes.size() < maxWidth && (edges[0] != null || edges[1] != null)) {
            for (int side = 0; side < sides.size() && lanes.size() < maxWidth; side++) {
                Lane edge = edges[side];
                if (edge == null) {
                    continue;
                }
                BlockPos lip = edge.feed().lip().relative(sides.get(side));
                Lane lane = findSideLane(level, chunk, center, lip, allowDrySpring);
                edges[side] = lane;
                if (lane == null) {
                    continue;
                }
                lanes.add(lane);
            }
        }
        return lanes;
    }

    private Lane findSideLane(WorldGenLevel level, ChunkPos chunk, Lane center, BlockPos lip, boolean allowDrySpring) {
        Direction forward = center.feed().direction();
        BlockPos centerLip = center.feed().lip();
        int currentSetback = (lip.getX() - centerLip.getX()) * forward.getStepX()
                + (lip.getZ() - centerLip.getZ()) * forward.getStepZ();
        List<Integer> setbacks = center.step() == null ? CLIFF_OFFSETS : List.of(0);
        for (int setback : setbacks) {
            BlockPos column = lip.relative(forward, setback);
            if (Math.abs(currentSetback + setback) > 1 || !fitsChunk(chunk, column, 1)) {
                continue;
            }
            for (int offset : LIP_OFFSETS) {
                BlockPos candidate = column.above(offset);
                if (Math.abs(candidate.getY() - centerLip.getY()) > 3) {
                    continue;
                }
                Feed neighbor = findFeed(level, candidate, allowDrySpring);
                if (neighbor == null || neighbor.direction() != forward || neighbor.poolFed() != center.feed().poolFed()) {
                    continue;
                }
                Lane lane = findLane(level, chunk, neighbor, center.step() != null);
                if (lane != null && lane.basin().carve() == center.basin().carve() && matchesLanding(center, lane)) {
                    return lane;
                }
            }
        }
        return null;
    }

    private static boolean matchesLanding(Lane center, Lane side) {
        int firstHeight = center.first().landing().getY() - side.first().landing().getY();
        if (center.step() == null) {
            return Math.abs(firstHeight) <= 1;
        }
        return firstHeight == 0 && center.step().tread().size() == side.step().tread().size()
                && Math.abs(center.finalDrop().landing().getY() - side.finalDrop().landing().getY()) <= 1;
    }

    private Plan planFall(WorldGenLevel level, ChunkPos chunk, List<Lane> lanes, List<BoundingBox> protectedAreas,
                          int score) {
        Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
        Map<BlockPos, BlockState> banks = new LinkedHashMap<>();
        BlockState sourceWater = Blocks.WATER.defaultBlockState();
        for (Lane lane : lanes) {
            Feed feed = lane.feed();
            Step step = lane.step();
            Basin basin = lane.basin();
            banks.putAll(basin.banks());
            if (step != null) {
                banks.putAll(step.banks());
            }
            blocks.put(feed.lip(), feed.poolFed() ? flowingWater(7) : sourceWater);
            writeDrop(blocks, lane.first(), step != null || basin.carve(), feed.poolFed() ? 6 : 7);
            if (step != null) {
                for (int i = 1; i < step.tread().size(); i++) {
                    blocks.put(step.tread().get(i), flowingWater(8 - i));
                }
                int amount = 8 - step.tread().size();
                writeDrop(blocks, step.lower().drop(), basin.carve(), amount);
                for (LowerDrop branch : step.branches()) {
                    banks.putAll(branch.basin().banks());
                    writeDrop(blocks, branch.drop(), branch.basin().carve(), amount);
                }
            }
        }

        Lane center = lanes.getFirst();
        if (shape == Shape.LARGE && center.step() == null && center.basin().carve()) {
            extendBasin(level, chunk, lanes, blocks, sourceWater);
        }
        String reservoir = "pool";
        if (!center.feed().poolFed()) {
            Map<BlockPos, BlockState> reservoirBanks = new LinkedHashMap<>(banks);
            reservoir = planReservoir(level, chunk, lanes, blocks, reservoirBanks);
            if (reservoir != null) {
                banks = reservoirBanks;
            } else if (shape == Shape.HILLSIDE
                    && lanes.stream().allMatch(lane -> isTerrain(level.getBlockState(lane.feed().lip().above())))) {
                // A short spring can emerge directly from a supported cliff face.
                reservoir = "rock spring";
            }
        }
        if (reservoir == null) {
            return null;
        }

        if (banks.keySet().stream().anyMatch(blocks::containsKey)) {
            return null;
        }
        banks.putAll(blocks);
        BoundingBox footprint = BoundingBox.encapsulatingPositions(banks.keySet()).orElseThrow();
        if (protectedAreas.stream().anyMatch(footprint::intersects)
                || WaterfallEffects.overlapsFootprint(level.getChunk(chunk.x(), chunk.z()), footprint)
                || !banks.keySet().stream().allMatch(pos -> fitsChunk(chunk, pos, 0) && level.ensureCanWrite(pos))) {
            return null;
        }
        return new Plan(lanes, banks, score, reservoir);
    }

    /**
     * Gives a spring its own body of water behind the brink: a rounded pond where the ground above is clear, or a
     * cave pool under a rock roof where the spring leaves a hillside. The pond is shallow at its rim and deeper in the
     * middle, and both kinds are dressed with plants or cave growth. Returns how it was built, or null if the ground
     * cannot hold it.
     */
    private String planReservoir(WorldGenLevel level, ChunkPos chunk, List<Lane> lanes, Map<BlockPos, BlockState> blocks,
                                 Map<BlockPos, BlockState> banks) {
        Feed feed = lanes.getFirst().feed();
        int y = feed.lip().getY();
        if (lanes.stream().anyMatch(lane -> lane.feed().lip().getY() != y || lane.feed().poolFed())) {
            return null;
        }
        // Derive the decoration stream from the site so it does not disturb the feature's own sampling.
        RandomSource random = RandomSource.create(feed.lip().asLong() * 31 + level.getSeed());
        Direction back = feed.direction().getOpposite();
        Direction side = feed.direction().getClockWise();
        BlockPos origin = feed.lip();
        Set<BlockPos> lips = new HashSet<>();
        int low = 0;
        int high = 0;
        for (Lane lane : lanes) {
            lips.add(lane.feed().lip());
            int offset = offset(lane.feed().lip(), origin, side);
            low = Math.min(low, offset);
            high = Math.max(high, offset);
        }

        // An irregular ellipse behind the springs, touching every lip.
        boolean hillside = shape == Shape.HILLSIDE;
        double length = hillside ? 3 + random.nextInt(2) : 4 + random.nextInt(3);
        double backRadius = length / 2 + 0.35;
        double sideRadius = (high - low) / 2.0 + (hillside ? 1.5 : 2.0) + random.nextDouble() * 1.2;
        double middle = (low + high) / 2.0;
        double wobble = random.nextDouble() * Math.PI * 2;
        Set<BlockPos> cells = new LinkedHashSet<>();
        for (int d = 1; d <= length + 1; d++) {
            for (int u = (int) Math.floor(middle - sideRadius) - 1; u <= Math.ceil(middle + sideRadius) + 1; u++) {
                double du = (u - middle) / sideRadius;
                double dd = (d - backRadius) / backRadius;
                double angle = Math.atan2(dd, du);
                double edge = 1 + 0.18 * Math.sin(angle * 3 + wobble);
                if (du * du + dd * dd <= edge * edge) {
                    BlockPos cell = origin.relative(side, u).relative(back, d);
                    if (!lips.contains(cell)) {
                        cells.add(cell);
                    }
                }
            }
        }
        for (BlockPos lip : lips) {
            cells.add(lip.relative(back));
        }

        BlockState material = level.getBlockState(feed.lip().below());
        BlockState roofRock = material.getBlock() instanceof FallingBlock || !isTerrain(material)
                ? Blocks.STONE.defaultBlockState() : material;
        var biome = level.getBiome(feed.lip()).value();
        boolean freezing = biome.coldEnoughToSnow(feed.lip(), level.getSeaLevel());
        boolean wet = biome.hasPrecipitation() && !freezing;
        Map<BlockPos, BlockState> reservoir = new LinkedHashMap<>();
        BlockState source = Blocks.WATER.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        List<BlockPos> caveAir = new ArrayList<>();
        List<BlockPos> openSurface = new ArrayList<>();
        for (BlockPos cell : cells) {
            BlockState state = level.getBlockState(cell);
            if (!fitsChunk(chunk, cell, 1) || blocks.containsKey(cell) || !state.getFluidState().isEmpty()
                    || !(SculptedFallFeature.isGround(state) || SculptedFallFeature.isVegetation(state) || state.isAir())
                    || !SculptedFallFeature.isGround(level.getBlockState(cell.below()))) {
                return null;
            }
            int roof = 0;
            while (roof < 7 && SculptedFallFeature.isGround(level.getBlockState(cell.above(roof + 1)))) {
                roof++;
            }
            if (roof >= 4) {
                // Inside the hill: an air space over the water, up to three blocks high, under two blocks of rock.
                int gap = Math.min(3, roof - 2);
                for (int k = 1; k <= gap; k++) {
                    reservoir.put(cell.above(k), air);
                    caveAir.add(cell.above(k));
                }
                BlockPos ceiling = cell.above(gap + 1);
                BlockState top = level.getBlockState(ceiling);
                if (top.getBlock() instanceof FallingBlock || !isTerrain(top)) {
                    reservoir.put(ceiling, roofRock);
                }
            } else {
                // Open to the sky: trim a thin crust of ground and any plants over the pond.
                if (freezing) {
                    return null;
                }
                for (int k = 1; k <= roof + 2; k++) {
                    BlockState above = level.getBlockState(cell.above(k));
                    if (k <= roof || SculptedFallFeature.isVegetation(above)) {
                        if (above.is(BlockTags.LEAVES) && k > roof) {
                            continue;
                        }
                        reservoir.put(cell.above(k), air);
                    } else if (!above.isAir()) {
                        return null;
                    }
                }
                openSurface.add(cell);
            }
            reservoir.put(cell, source);
        }

        // Depth grows from one block at the rim to as much as three in the middle, with uneven hollows.
        for (BlockPos cell : cells) {
            int depth = 1;
            if (Direction.Plane.HORIZONTAL.stream().allMatch(d -> cells.contains(cell.relative(d))
                    || lips.contains(cell.relative(d)))) {
                depth = 2;
                boolean inner = true;
                for (int dx = -1; dx <= 1 && inner; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        BlockPos next = cell.offset(dx, 0, dz);
                        if (!cells.contains(next) || lips.contains(next.relative(feed.direction()))) {
                            inner = false;
                            break;
                        }
                    }
                }
                if (inner && random.nextFloat() < 0.7F) {
                    depth = 3;
                }
                if (random.nextFloat() < 0.15F) {
                    depth--;
                }
            }
            int carved = 0;
            for (int k = 1; k < depth && SculptedFallFeature.isGround(level.getBlockState(cell.below(k + 1))); k++) {
                reservoir.put(cell.below(k), source);
                carved = k;
            }
            BlockPos floor = cell.below(carved + 1);
            boolean supported = SculptedFallFeature.isGround(level.getBlockState(floor.below()));
            reservoir.put(floor, Waterscape.bed(random, supported, roofCovered(caveAir, cell)));
        }

        int bankLimit = banks.size() + 6;
        for (Map.Entry<BlockPos, BlockState> entry : List.copyOf(reservoir.entrySet())) {
            if (!entry.getValue().is(Blocks.WATER)) {
                continue;
            }
            for (Direction direction : List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST,
                    Direction.DOWN)) {
                BlockPos next = entry.getKey().relative(direction);
                BlockState planned = reservoir.containsKey(next) ? reservoir.get(next) : blocks.get(next);
                if (lips.contains(next) || (planned != null && !planned.getFluidState().isEmpty())) {
                    continue;
                }
                BlockState state = planned != null ? planned : level.getBlockState(next);
                if (SculptedFallFeature.isHolder(state)) {
                    continue;
                }
                if (direction == Direction.DOWN || !fitBank(level, next, material, banks, bankLimit)
                        || reservoir.containsKey(next)) {
                    return null;
                }
            }
        }
        for (Map.Entry<BlockPos, BlockState> entry : reservoir.entrySet()) {
            if (!entry.getValue().isAir()) {
                continue;
            }
            for (Direction direction : List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST,
                    Direction.UP)) {
                BlockPos next = entry.getKey().relative(direction);
                if (!reservoir.containsKey(next) && !blocks.containsKey(next)
                        && !level.getBlockState(next).getFluidState().isEmpty()) {
                    return null;
                }
            }
        }

        Waterscape.Editor editor = new Waterscape.Editor() {
            @Override
            public BlockState get(BlockPos pos) {
                BlockState state = reservoir.get(pos);
                if (state == null) {
                    state = banks.get(pos);
                }
                if (state == null) {
                    state = blocks.get(pos);
                }
                return state != null ? state : level.getBlockState(pos);
            }

            @Override
            public void set(BlockPos pos, BlockState state) {
                reservoir.put(pos.immutable(), state);
            }

            @Override
            public boolean editable(BlockPos pos) {
                return fitsChunk(chunk, pos, 0) && !lips.contains(pos) && !blocks.containsKey(pos)
                        && !banks.containsKey(pos) && !lips.contains(pos.relative(back.getOpposite()).below())
                        && lanes.stream().noneMatch(lane -> lane.first().outlet().equals(pos)
                        || lane.first().outlet().equals(pos.below()));
            }
        };
        // The row beside the springs stays clear so plants never crowd the outflow.
        Predicate<BlockPos> calm = pos -> lips.stream().noneMatch(lip -> lip.distManhattan(pos) <= 1);
        Waterscape.dressPond(editor, random, openSurface, calm, wet);
        for (BlockPos cell : cells) {
            if (!openSurface.contains(cell)) {
                Waterscape.plantSeagrass(editor, random, cell);
            }
        }
        if (!caveAir.isEmpty()) {
            Waterscape.dressCave(editor, random, caveAir,
                    wet && random.nextFloat() < 0.5F ? Waterscape.CaveStyle.LUSH : Waterscape.CaveStyle.DRIPSTONE);
        }
        blocks.putAll(reservoir);
        return caveAir.size() > openSurface.size() ? "cave pool" : "pond";
    }

    private static boolean roofCovered(List<BlockPos> caveAir, BlockPos cell) {
        return caveAir.contains(cell.above());
    }

    private static int offset(BlockPos pos, BlockPos origin, Direction side) {
        return (pos.getX() - origin.getX()) * side.getStepX() + (pos.getZ() - origin.getZ()) * side.getStepZ();
    }

    private void placeFall(WorldGenLevel level, ChunkPos chunk, Plan plan) {
        plan.blocks().forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS));
        WaterfallCanopy.record(level, plan.blocks());
        for (Lane lane : plan.lanes()) {
            level.scheduleTick(lane.feed().supply(), Fluids.WATER, 0);
        }
        Lane center = plan.lanes().getFirst();
        Direction direction = center.feed().direction();
        List<WaterfallEffects.Impact> impacts = new ArrayList<>();
        List<Lane> acrossCliff = plan.lanes().stream().sorted(Comparator.comparingInt(lane ->
                direction.getAxis() == Direction.Axis.X ? lane.first().outlet().getZ() : lane.first().outlet().getX()))
                .toList();
        Lane middle = acrossCliff.get(acrossCliff.size() / 2);
        addImpact(impacts, middle.first(), plan.lanes().size(), direction);
        if (center.step() != null) {
            addImpact(impacts, middle.finalDrop(), plan.lanes().size(), direction);
            for (Lane lane : plan.lanes()) {
                for (LowerDrop branch : lane.step().branches()) {
                    addImpact(impacts, branch.drop(), 1, direction);
                }
            }
        }
        WaterfallEffects.addImpacts(level.getChunk(chunk.x(), chunk.z()), impacts);
        WaterfallEffects.addFootprint(level.getChunk(chunk.x(), chunk.z()),
                BoundingBox.encapsulatingPositions(plan.blocks().keySet()).orElseThrow());

        if (LOG_PLACEMENTS) {
            LOGGER.info("Generated {} {}-wide waterfall ({}, {}) from {} via {} to {}{}. Outlets {}", shape.id, plan.lanes().size(),
                    center.feed().poolFed() ? "pool-fed" : "spring-fed", plan.reservoir(),
                    center.feed().supply().toShortString(),
                    center.first().outlet().toShortString(), center.finalDrop().landing().toShortString(),
                    center.step() == null ? "" : " after a second drop at "
                            + center.step().lower().drop().outlet().toShortString()
                            + (center.step().branches().isEmpty() ? "" : " with " + center.step().branches().size()
                            + " side drops"), acrossCliff.stream().map(lane -> lane.first().outlet().toShortString())
                            .toList());
        }
    }

    private static void addImpact(List<WaterfallEffects.Impact> impacts, Drop drop, int width, Direction direction) {
        if (drop.height() >= 3) {
            impacts.add(new WaterfallEffects.Impact(drop.landing().above(), width, drop.height(), direction));
        }
    }

    static List<BoundingBox> findProtectedAreas(WorldGenLevel level, ChunkPos chunk) {
        if (level.getChunk(chunk.x(), chunk.z()).getAllReferences().isEmpty()) {
            return List.of();
        }
        StructureManager structures = level.getLevel().structureManager();
        if (level instanceof WorldGenRegion region) {
            structures = structures.forWorldGenRegion(region);
        }
        return structures.startsForStructure(chunk.x(), chunk.z(), structure -> true).stream()
                .map(start -> start.getBoundingBox().inflatedBy(1)).toList();
    }

    private static void extendBasin(WorldGenLevel level, ChunkPos chunk, List<Lane> lanes, Map<BlockPos, BlockState> blocks,
                                    BlockState sourceWater) {
        for (int distance = 1; distance <= 2; distance++) {
            List<BlockPos> row = new ArrayList<>(lanes.size());
            for (Lane lane : lanes) {
                BlockPos cell = lane.first().landing().relative(lane.feed().direction(), distance);
                if (!fitsChunk(chunk, cell, 1)) {
                    return;
                }
                Basin basin = findBasin(level, cell);
                if (!level.isEmptyBlock(cell.above()) || basin == null || !basin.carve()
                        || !basin.banks().isEmpty()
                        || level.getBiome(cell).value().coldEnoughToSnow(cell, level.getSeaLevel())) {
                    return;
                }
                row.add(cell);
            }
            row.forEach(cell -> blocks.put(cell, sourceWater));
        }
    }

    static void writeDrop(Map<BlockPos, BlockState> blocks, Drop drop, boolean carve, int startAmount) {
        BlockPos outlet = drop.outlet();
        int bottomY = drop.landing().getY() + (carve ? 0 : 1);
        BlockState fallingWater = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
        blocks.put(outlet, flowingWater(startAmount));
        for (int y = outlet.getY() - 1; y >= bottomY; y--) {
            blocks.put(outlet.atY(y), fallingWater);
        }
    }

    private static Basin findBasin(WorldGenLevel level, BlockPos pos) {
        BlockState ground = level.getBlockState(pos);
        if (isWaterSource(ground)) {
            return new Basin(false, Map.of());
        }
        if (!isTerrain(ground) || !isTerrain(level.getBlockState(pos.below()))) {
            return null;
        }
        Map<BlockPos, BlockState> banks = new LinkedHashMap<>();
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            if (!fitBank(level, pos.relative(direction), ground, banks, MAX_BASIN_BANK_BLOCKS)) {
                return null;
            }
        }
        return new Basin(true, banks);
    }

    static BlockState flowingWater(int amount) {
        return Fluids.FLOWING_WATER.getFlowing(amount, false).createLegacyBlock();
    }

    static boolean isWaterSource(BlockState state) {
        return state.is(Blocks.WATER) && state.getFluidState().isSource();
    }

    /** Rock that modded terrain is made of, such as volcanic basalt or other mods' stones and sandstones. */
    static final TagKey<Block> NATURAL_ROCK = TagKey.create(Registries.BLOCK,
            Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, "natural_rock"));
    /** Loose or soft natural ground from other mods, such as their grass blocks and salt flats. */
    static final TagKey<Block> NATURAL_SOIL = TagKey.create(Registries.BLOCK,
            Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, "natural_soil"));

    static boolean isTerrain(BlockState state) {
        return state.getFluidState().isEmpty() && (state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.DIRT)
                || state.is(BlockTags.TERRACOTTA) || state.is(Blocks.SANDSTONE) || state.is(Blocks.RED_SANDSTONE)
                || state.is(BlockTags.SAND) && state.isSolidRender() || state.is(Blocks.GRAVEL)
                || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.PACKED_ICE) || state.is(Blocks.CALCITE)
                || state.is(NATURAL_ROCK) || state.is(NATURAL_SOIL));
    }

    enum Shape implements StringRepresentable {
        LARGE("large", 80, 2, 8, 63, 3, 13),
        HILLSIDE("hillside", 144, 2, 3, 23, 1, 4);

        private final String id;
        private final int attempts;
        private final int chunkMargin;
        private final int minDrop;
        private final int maxDrop;
        private final int minWidth;
        private final int maxWidth;

        Shape(String id, int attempts, int chunkMargin, int minDrop, int maxDrop, int minWidth, int maxWidth) {
            this.id = id;
            this.attempts = attempts;
            this.chunkMargin = chunkMargin;
            this.minDrop = minDrop;
            this.maxDrop = maxDrop;
            this.minWidth = minWidth;
            this.maxWidth = maxWidth;
        }

        @Override
        public String getSerializedName() {
            return id;
        }
    }

    private record Feed(BlockPos lip, Direction direction, boolean poolFed) {
        BlockPos supply() {
            return poolFed ? lip.relative(direction.getOpposite()) : lip;
        }
    }

    record Drop(BlockPos outlet, BlockPos landing) {
        int height() {
            return outlet.getY() - landing.getY();
        }
    }

    private record Step(List<BlockPos> tread, Map<BlockPos, BlockState> banks, LowerDrop lower,
                        List<LowerDrop> branches) {}

    record Basin(boolean carve, Map<BlockPos, BlockState> banks) {}

    record LowerDrop(Drop drop, Basin basin) {}

    private record Lane(Feed feed, Drop first, Step step, Basin basin) {
        Drop finalDrop() {
            return step == null ? first : step.lower().drop();
        }
    }

    private record Plan(List<Lane> lanes, Map<BlockPos, BlockState> blocks, int score, String reservoir) {}
}
