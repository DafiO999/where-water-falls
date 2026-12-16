package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static wherewaterfalls.SpringWaterfallFeature.findProtectedAreas;
import static wherewaterfalls.SpringWaterfallFeature.flowingWater;
import static wherewaterfalls.SpringWaterfallFeature.isTerrain;

/**
 * Builds a complete waterfall landform: an upper river pool, a shaped lip (concave horseshoe, convex fan or straight
 * curtain), an undercut cliff with a walk-behind alcove, a plunge pool, graded banks and weathered rock around the spray.
 * Ordinary falls read and edit only the owning chunk, so their placement does not depend on the order in which
 * neighboring chunks generate. Giant falls use the 3x3 chunk neighborhood and always pour into existing water.
 */
record SculptedFallFeature(SculptedFallFeature.Lip lip, boolean giant) implements Feature {
    static final MapCodec<SculptedFallFeature> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            StringRepresentable.fromEnum(Lip::values).optionalFieldOf("lip", Lip.CONCAVE)
                    .forGetter(SculptedFallFeature::lip),
            Codec.BOOL.optionalFieldOf("giant", false).forGetter(SculptedFallFeature::giant)
    ).apply(instance, SculptedFallFeature::new));

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");
    private static final int MAX_ATTEMPTS = 8;
    /** Share of chunks where an ordinary fall may land on dry ground when no site reaches existing water. */
    private static final float DRY_SITE_CHANCE = 0.12F;
    private static final int NONE = Integer.MIN_VALUE;
    private static final List<Direction> SIDES_AND_DOWN = List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH,
            Direction.WEST, Direction.DOWN);
    private static final List<Direction> SIDES_AND_UP = List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH,
            Direction.WEST, Direction.UP);

    @Override
    public MapCodec<SculptedFallFeature> codec() {
        return CODEC;
    }

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) {
            return false;
        }
        ChunkPos chunk = ChunkPos.containing(origin);
        long decorationSeed = random.nextLong();
        int firstDirection = random.nextInt(4);
        boolean allowDry = !giant && random.nextFloat() < DRY_SITE_CHANCE;
        // Ordinary falls stay inside their chunk. Giant falls use the full 3x3 chunk neighborhood that feature
        // placement may write to, centered on the owning chunk.
        int reach = giant ? 1 : 0;
        Area area = Area.around(chunk, giant);
        List<BoundingBox> occupied = new ArrayList<>();
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                occupied.addAll(WaterfallEffects.footprints(level.getChunk(chunk.x() + dx, chunk.z() + dz)));
            }
        }
        Terrain terrain = Terrain.scan(level, area, chunk);

        List<Candidate> candidates = new ArrayList<>();
        List<Direction> directions = new ArrayList<>(Direction.Plane.HORIZONTAL.stream().toList());
        java.util.Collections.rotate(directions, firstDirection);
        for (Template template : templates(lip, giant)) {
            for (Direction forward : directions) {
                evaluateAll(terrain, area, chunk, template, forward, candidates);
            }
        }
        candidates.removeIf(candidate -> !candidate.connected() && !allowDry);
        if (candidates.isEmpty()) {
            return false;
        }
        // Falls that pour into a river, lake or the sea come first; the score orders them within each group.
        candidates.sort(Comparator.comparing(Candidate::connected).thenComparingDouble(Candidate::score).reversed());

        List<BoundingBox> protectedAreas = null;
        for (int i = 0; i < Math.min(MAX_ATTEMPTS, candidates.size()); i++) {
            Candidate candidate = candidates.get(i);
            Plan plan = new Sculptor(level, area, terrain, candidate, RandomSource.create(decorationSeed)).sculpt();
            if (plan == null) {
                continue;
            }
            if (protectedAreas == null) {
                protectedAreas = protectedAreas(level, chunk, reach);
            }
            BoundingBox footprint = BoundingBox.encapsulatingPositions(plan.edits().keySet()).orElseThrow();
            if (protectedAreas.stream().anyMatch(footprint::intersects)
                    || occupied.stream().anyMatch(box -> box.inflatedBy(1).intersects(footprint))
                    || !plan.edits().keySet().stream().allMatch(level::ensureCanWrite)) {
                continue;
            }
            build(level, chunk, plan, footprint);
            return WaterfallSpacing.claim(level, chunk);
        }
        return false;
    }

    /**
     * Structure bounds are only readable for starts the owning chunk references. A neighbor that references any
     * other structure is protected as a whole.
     */
    static List<BoundingBox> protectedAreas(WorldGenLevel level, ChunkPos chunk, int reach) {
        List<BoundingBox> areas = new ArrayList<>(findProtectedAreas(level, chunk));
        var own = level.getChunk(chunk.x(), chunk.z()).getAllReferences();
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                ChunkPos neighbor = new ChunkPos(chunk.x() + dx, chunk.z() + dz);
                boolean foreign = level.getChunk(neighbor.x(), neighbor.z()).getAllReferences().entrySet().stream()
                        .anyMatch(entry -> own.get(entry.getKey()) == null
                                || !own.get(entry.getKey()).containsAll(entry.getValue()));
                if (foreign) {
                    areas.add(new BoundingBox(neighbor.getMinBlockX(), level.getMinY(), neighbor.getMinBlockZ(),
                            neighbor.getMaxBlockX(), level.getMaxY(), neighbor.getMaxBlockZ()));
                }
            }
        }
        return areas;
    }

    // ------------------------------------------------------------------------------------------------------------
    // Site evaluation from cached column heights.
    // ------------------------------------------------------------------------------------------------------------

    private static void evaluateAll(Terrain terrain, Area area, ChunkPos chunk, Template t, Direction forward,
                                    List<Candidate> out) {
        Direction side = forward.getClockWise();
        int minDx = Integer.MAX_VALUE, maxDx = Integer.MIN_VALUE, minDz = Integer.MAX_VALUE, maxDz = Integer.MIN_VALUE;
        for (int s : new int[]{t.minS, t.maxS}) {
            for (int a : new int[]{t.minA, t.maxA}) {
                int dx = s * side.getStepX() + a * forward.getStepX();
                int dz = s * side.getStepZ() + a * forward.getStepZ();
                minDx = Math.min(minDx, dx);
                maxDx = Math.max(maxDx, dx);
                minDz = Math.min(minDz, dz);
                maxDz = Math.max(maxDz, dz);
            }
        }
        // The brink center always lies in the owning chunk, so each fall belongs to exactly one chunk.
        int step = t.giant ? 2 : 1;
        for (int lz = 0; lz < 16; lz += step) {
            for (int lx = 0; lx < 16; lx += step) {
                int cx = chunk.getMinBlockX() + lx;
                int cz = chunk.getMinBlockZ() + lz;
                if (!area.editable(cx + minDx, cz + minDz) || !area.editable(cx + maxDx, cz + maxDz)) {
                    continue;
                }
                Candidate best = null;
                // Insets 1-2 set the rim from the whole lake; 3-4 from the brink, so a lake behind a hillside
                // can sit inside the hill.
                for (int inset = 1; inset <= 4; inset++) {
                    Candidate candidate = evaluate(terrain, area, t, forward, side, cx, cz, inset);
                    if (candidate != null && (best == null || candidate.score() > best.score())) {
                        best = candidate;
                    }
                }
                if (best != null) {
                    out.add(best);
                }
            }
        }
    }

    private static Candidate evaluate(Terrain terrain, Area area, Template t, Direction forward, Direction side,
                                      int cx, int cz, int inset) {
        // Giant falls must reach existing water; skip sites whose plunge pool lies far from any.
        if (t.giant && terrain.waterDistance[area.index(t.poolCenter, forward, side, cx, cz)] > t.reach + t.half) {
            return null;
        }
        // A natural lake already lying where the upper pool goes becomes the fall's source, at its own level.
        int existingLake = NONE;
        int dryCells = 0;
        for (Cell cell : t.lake) {
            int index = area.index(cell, forward, side, cx, cz);
            int water = terrain.water[index];
            if (terrain.blocked[index] || (water != NONE && existingLake != NONE && water != existingLake)) {
                return null;
            }
            if (water != NONE) {
                existingLake = water;
            } else {
                dryCells++;
            }
        }
        if (existingLake != NONE && inset > 1) {
            return null;
        }
        int[] lakeGround = new int[dryCells];
        long lakeSum = 0;
        for (int i = 0, d = 0; i < t.lake.size(); i++) {
            int index = area.index(t.lake.get(i), forward, side, cx, cz);
            if (terrain.water[index] == NONE) {
                lakeGround[d++] = terrain.ground[index];
            }
            lakeSum += terrain.water[index] != NONE ? terrain.water[index] : terrain.ground[index];
        }
        int rimY;
        if (existingLake != NONE) {
            rimY = existingLake;
        } else if (inset <= 2 || dryCells == 0) {
            rimY = median(lakeGround) - inset;
        } else {
            int[] brink = new int[t.lips.size()];
            for (int i = 0; i < brink.length; i++) {
                int index = area.index(t.lips.get(i), forward, side, cx, cz);
                brink[i] = terrain.water[index] != NONE ? terrain.water[index] : terrain.ground[index];
            }
            int brinkLevel = median(brink);
            // Only worth trying where the ground behind the brink clearly rises into a hill.
            if (brinkLevel > median(lakeGround) - 4) {
                return null;
            }
            rimY = brinkLevel - (inset - 2);
        }

        // The plunge pool joins existing water when there is any; otherwise it sits at its lowest natural bank.
        Map<Integer, Integer> levels = new HashMap<>();
        int[] poolGround = new int[t.fall.size()];
        // Relief is measured in front of the curve: a horseshoe bay is carved out of high ground by design.
        long poolSurfaceSum = 0;
        int poolSurfaceCount = 0;
        for (int i = 0; i < t.fall.size(); i++) {
            int index = area.index(t.fall.get(i), forward, side, cx, cz);
            if (terrain.blocked[index]) {
                return null;
            }
            poolGround[i] = terrain.ground[index];
            int water = terrain.water[index];
            if (t.fall.get(i).a() > t.maxEdge || t.lip != Lip.CONCAVE) {
                poolSurfaceSum += water != NONE ? water : terrain.ground[index];
                poolSurfaceCount++;
            }
            if (water != NONE) {
                levels.merge(water, 1, Integer::sum);
            }
        }
        int minShore = Integer.MAX_VALUE;
        for (Cell cell : t.poolBanks) {
            int index = area.index(cell, forward, side, cx, cz);
            int water = terrain.water[index];
            if (water != NONE) {
                if (t.role(cell.s(), cell.a()) == Role.CLIFF) {
                    return null;
                }
                levels.merge(water, 1, Integer::sum);
            } else if (t.role(cell.s(), cell.a()) == Role.SHORE) {
                minShore = Math.min(minShore, terrain.ground[index]);
            }
        }
        boolean connected = !levels.isEmpty();
        int poolY;
        if (connected) {
            poolY = levels.entrySet().stream().max(Map.Entry.<Integer, Integer>comparingByValue()
                    .thenComparing(Map.Entry.comparingByKey(Comparator.reverseOrder()))).orElseThrow().getKey();
        } else {
            poolY = Math.min(median(poolGround) - 1, minShore);
        }
        int drop = rimY - poolY;
        if ((t.giant && !connected) || drop < t.minDrop || drop > t.maxDrop) {
            return null;
        }
        double relief = (double) lakeSum / t.lake.size() - (double) poolSurfaceSum / Math.max(1, poolSurfaceCount);
        if (relief < Math.max(3, drop * 0.5)) {
            return null;
        }

        int fill = 0;
        int cut = 0;
        for (int g : lakeGround) {
            if (g < rimY - (t.giant ? 6 : 4)) {
                return null;
            }
            // Under high ground the lake stays in a cave beneath a rock roof instead of an open cut.
            cut += g >= rimY + t.coverDepth() ? t.caveHeight : Math.max(0, g - rimY);
            fill += Math.max(0, rimY - 1 - g);
        }
        for (Cell cell : t.lakeBanks) {
            int index = area.index(cell, forward, side, cx, cz);
            if (terrain.water[index] == rimY && existingLake != NONE) {
                continue;
            }
            if (terrain.water[index] != NONE) {
                return null;
            }
            int g = terrain.ground[index];
            if (rimY - g > (t.giant ? 5 : 3)) {
                return null;
            }
            fill += Math.max(0, rimY + 1 - g);
        }
        for (int i = 0; i < t.fall.size(); i++) {
            int g = poolGround[i];
            if (g > rimY + (t.giant ? 4 : 1)) {
                return null;
            }
            // Away from the foot of the curtain the valley must already be low; carving a pool out of a hillside
            // leaves a box-shaped pit. Only a horseshoe bay is cut back into the cliff on purpose.
            Cell cell = t.fall.get(i);
            boolean bay = t.lip == Lip.CONCAVE && cell.a() <= t.maxEdge;
            if (!bay && t.distance(cell.s(), cell.a()) > 1.5 && g > poolY + (t.giant ? 9 : 6)) {
                return null;
            }
            cut += Math.max(0, g - poolY);
        }
        // The ground around the pool must fall toward it at least as gently as the graded shore will, so grading
        // blends into the hillside instead of leaving sheer walls.
        for (int i = 0; i < t.ring.size(); i++) {
            Cell cell = t.ring.get(i);
            int x = cx + cell.s() * side.getStepX() + cell.a() * forward.getStepX();
            int z = cz + cell.s() * side.getStepZ() + cell.a() * forward.getStepZ();
            if (!area.contains(x, z)) {
                continue;
            }
            int index = area.index(x, z);
            if (terrain.water[index] != NONE) {
                if (terrain.water[index] > poolY) {
                    return null;
                }
                continue;
            }
            int cap = shoreCap(poolY, t.ringDistance.get(i));
            int g = terrain.ground[index];
            if (g > cap + (t.giant ? 6 : 4)) {
                return null;
            }
            if (area.editable(x, z)) {
                cut += Math.max(0, g - cap);
            }
        }
        for (Cell cell : t.poolBanks) {
            int index = area.index(cell, forward, side, cx, cz);
            if (terrain.water[index] == NONE) {
                int missing = poolY - terrain.ground[index];
                if (missing > 2) {
                    return null;
                }
                fill += Math.max(0, missing);
            } else if (terrain.water[index] != poolY) {
                return null;
            }
        }
        for (int i = 0; i < t.fall.size(); i++) {
            int index = area.index(t.fall.get(i), forward, side, cx, cz);
            int water = terrain.water[index];
            if (water != NONE && water != poolY) {
                return null;
            }
        }
        if (fill > t.maxFill || cut > t.maxCut) {
            return null;
        }
        double score = t.width() * 6 + Math.min(drop, t.giant ? 40 : 20) * 7 + (connected ? 40 : 0)
                + (t.curve == t.half ? 6 : 0) - fill * 0.8 - cut / (t.giant ? 120.0 : 30.0);
        return new Candidate(t, forward, cx, cz, rimY, poolY, connected, existingLake != NONE, score);
    }

    /** Height of the graded shore at a distance from the plunge pool: a beach, then two blocks per step. */
    static int shoreCap(int poolY, int distance) {
        return poolY + 2 * distance - 1;
    }

    private static int median(int[] values) {
        int[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    // ------------------------------------------------------------------------------------------------------------
    // Placement.
    // ------------------------------------------------------------------------------------------------------------

    private void build(WorldGenLevel level, ChunkPos chunk, Plan plan, BoundingBox footprint) {
        plan.edits().forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS));
        WaterfallCanopy.record(level, plan.edits());
        plan.suppliers().forEach(source -> level.scheduleTick(source, Fluids.WATER, 0));

        List<WaterfallEffects.Impact> impacts = new ArrayList<>();
        List<Outlet> curtain = plan.curtain();
        int spacing = curtain.size() >= 10 ? 4 : 3;
        for (int i = Math.min(curtain.size() - 1, spacing / 2); i < curtain.size(); i += spacing) {
            Outlet outlet = curtain.get(i);
            impacts.add(new WaterfallEffects.Impact(outlet.pos().atY(plan.poolY() + 1), 3,
                    Math.min(64, plan.rimY() - plan.poolY()), outlet.facing()));
        }
        WaterfallEffects.addImpacts(level.getChunk(chunk.x(), chunk.z()), impacts);
        // Record the footprint in every chunk it reaches, so falls generated there later keep clear of it.
        for (int x = footprint.minX() >> 4; x <= footprint.maxX() >> 4; x++) {
            for (int z = footprint.minZ() >> 4; z <= footprint.maxZ() >> 4; z++) {
                WaterfallEffects.addFootprint(level.getChunk(x, z), footprint);
            }
        }
        if (LOG_PLACEMENTS) {
            LOGGER.info("Generated sculpted {}{} waterfall {} blocks across, {} blocks high, facing {}, at {}. "
                            + "Pool at {}{},{}{}. Curtain {}", giant ? "giant " : "", lip.getSerializedName(), plan.width(),
                    plan.rimY() - plan.poolY(), plan.forward(), plan.center().toShortString(), plan.poolY(),
                    plan.joined() ? " joining existing water" : "",
                    plan.source(),
                    plan.ribs() > 0 ? " with " + plan.ribs() + " rock ribs" : "",
                    curtain.stream().map(outlet -> outlet.pos().atY(plan.rimY()).toShortString()).toList());
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Terrain shaping.
    // ------------------------------------------------------------------------------------------------------------

    private static final class Sculptor {
        private final WorldGenLevel level;
        private final Area area;
        private final Terrain terrain;
        private final Candidate c;
        private final Template t;
        private final RandomSource random;
        private final Direction forward;
        private final Direction side;
        private final int rimY;
        private final int poolY;
        private final int drop;
        private final Map<BlockPos, BlockState> edits = new LinkedHashMap<>();
        private final Role[] roles = new Role[MAX_CELLS];
        private final double[] outletDistance = new double[MAX_CELLS];
        private final int[] lakeDepth = new int[MAX_CELLS];
        private final int[] poolDepth = new int[MAX_CELLS];
        private final boolean[] lip = new boolean[MAX_CELLS];
        private final int[] top = new int[MAX_CELLS];
        private final boolean[] graded = new boolean[MAX_CELLS];
        private final boolean[] covered = new boolean[MAX_CELLS];
        private final Set<BlockPos> caveAir = new HashSet<>();
        private int caveLake;
        private final Set<BlockPos> carved = new HashSet<>();
        private final Set<BlockPos> water = new LinkedHashSet<>();
        private final List<BlockPos> outlets = new ArrayList<>();
        private final List<BlockPos> lips = new ArrayList<>();
        private final List<Face> faces = new ArrayList<>();
        private final List<BlockPos> ledges = new ArrayList<>();
        private Palette palette;
        private int fill;
        private int cut;
        private boolean failed;

        Sculptor(WorldGenLevel level, Area area, Terrain terrain, Candidate candidate, RandomSource random) {
            this.level = level;
            this.area = area;
            this.terrain = terrain;
            this.c = candidate;
            this.t = candidate.template();
            this.random = random;
            this.forward = candidate.forward();
            this.side = forward.getClockWise();
            this.rimY = candidate.rimY();
            this.poolY = candidate.poolY();
            this.drop = rimY - poolY;
            System.arraycopy(terrain.ground, 0, top, 0, area.cells());
        }

        private BlockPos column(int s, int a) {
            return new BlockPos(c.x() + s * side.getStepX() + a * forward.getStepX(), 0,
                    c.z() + s * side.getStepZ() + a * forward.getStepZ());
        }

        private boolean inChunk(BlockPos pos) {
            return area.editable(pos.getX(), pos.getZ());
        }

        private int index(BlockPos pos) {
            return area.index(pos.getX(), pos.getZ());
        }

        private Role role(BlockPos pos) {
            return inChunk(pos) ? roles[index(pos)] : null;
        }

        private boolean isFall(BlockPos pos) {
            Role role = role(pos);
            return role == Role.OUTLET || role == Role.POOL;
        }

        private BlockState get(BlockPos pos) {
            BlockState state = edits.get(pos);
            return state != null ? state : level.getBlockState(pos);
        }

        private void set(BlockPos pos, BlockState state) {
            if (!inChunk(pos) || pos.getY() <= level.getMinY() || pos.getY() > level.getMaxY()) {
                failed = true;
                return;
            }
            edits.put(pos.immutable(), state);
        }

        /** Removes a block that is in the way, rejecting anything that is not natural ground or vegetation. */
        private void clear(BlockPos pos) {
            BlockState state = get(pos);
            if (state.isAir()) {
                return;
            }
            if (state.is(BlockTags.LOGS)) {
                if (!removeTree(pos)) {
                    failed = true;
                }
                return;
            }
            if (!state.getFluidState().isEmpty() || !isClearable(state)) {
                failed = true;
                return;
            }
            set(pos, Blocks.AIR.defaultBlockState());
            cut++;
        }

        /**
         * Fells a whole tree standing in the way: every connected log and the leaves that no other trunk holds up.
         * Trees reaching past the editable area are left alone and the plan is dropped instead.
         */
        private boolean removeTree(BlockPos start) {
            Set<BlockPos> logs = new HashSet<>();
            java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
            logs.add(start.immutable());
            queue.add(start.immutable());
            while (!queue.isEmpty()) {
                BlockPos pos = queue.poll();
                for (BlockPos next : BlockPos.betweenClosed(pos.offset(-1, -1, -1), pos.offset(1, 1, 1))) {
                    if (logs.contains(next) || !get(next).is(BlockTags.LOGS)) {
                        continue;
                    }
                    if (!inChunk(next) || logs.size() >= 300) {
                        return false;
                    }
                    BlockPos log = next.immutable();
                    logs.add(log);
                    queue.add(log);
                }
            }
            for (BlockPos log : logs) {
                set(log, Blocks.AIR.defaultBlockState());
                cut++;
            }
            for (BlockPos log : logs) {
                for (BlockPos leaf : BlockPos.betweenClosed(log.offset(-3, -1, -3), log.offset(3, 3, 3))) {
                    if (inChunk(leaf) && get(leaf).is(BlockTags.LEAVES) && !nearLog(leaf)) {
                        set(leaf.immutable(), Blocks.AIR.defaultBlockState());
                    }
                }
            }
            return true;
        }

        private boolean nearLog(BlockPos leaf) {
            for (BlockPos pos : BlockPos.betweenClosed(leaf.offset(-2, -2, -2), leaf.offset(2, 2, 2))) {
                if (readable(pos) && get(pos).is(BlockTags.LOGS)) {
                    return true;
                }
            }
            return false;
        }

        /** Giant falls may read only their neighborhood; ordinary falls may read one chunk beyond their own. */
        private boolean readable(BlockPos pos) {
            return area.contains(pos.getX(), pos.getZ());
        }

        private void clearVegetationAbove(BlockPos column, int y) {
            for (int up = y + 1; up <= y + 2; up++) {
                BlockPos pos = column.atY(up);
                BlockState state = get(pos);
                if (isVegetation(state) && !state.is(BlockTags.LEAVES)) {
                    set(pos, Blocks.AIR.defaultBlockState());
                }
            }
        }

        Plan sculpt() {
            mapRoles();
            Biome biome = level.getBiome(column(0, -1).atY(rimY)).value();
            Biome poolBiome = level.getBiome(column(0, t.maxEdge + 2).atY(poolY)).value();
            if (biome.coldEnoughToSnow(column(0, -1).atY(rimY), level.getSeaLevel())
                    || poolBiome.coldEnoughToSnow(column(0, t.maxEdge + 2).atY(poolY), level.getSeaLevel())
                    || freezes(column(-t.half, t.edge(-t.half)).atY(rimY))
                    || freezes(column(t.half, t.edge(t.half)).atY(rimY))) {
                return null;
            }
            palette = choosePalette(biome.hasPrecipitation() && poolBiome.hasPrecipitation());

            clearFallZone();
            shapePool();
            shapeLake();
            if (failed) {
                return null;
            }
            pourCurtain();
            raiseLakeBanks();
            gradeLakeSurroundings();
            gradeShore();
            smoothValley();
            if (drop >= 6) {
                undercut();
            }
            int ribs = t.lip == Lip.STRAIGHT || t.giant ? splitCurtain() : 0;
            dressCliffFace();
            if (failed || !contain() || failed || fill > t.maxFill * 2 || cut > t.maxCut * 2) {
                return null;
            }
            weather();
            dressLake();
            scatterBoulders();
            plant();
            if (failed || !contain() || !airIsSafe()) {
                return null;
            }

            List<BlockPos> suppliers = new ArrayList<>();
            for (BlockPos lipColumn : lips) {
                BlockPos source = lipColumn.atY(rimY);
                if (get(source).getFluidState().isSource()) {
                    suppliers.add(source);
                }
            }
            List<Outlet> curtain = new ArrayList<>();
            for (BlockPos outlet : outlets) {
                if (!get(outlet.atY(rimY)).getFluidState().isEmpty()) {
                    curtain.add(new Outlet(outlet, facingOf(outlet)));
                }
            }
            if (curtain.size() < 3) {
                return null;
            }
            String source = c.drainsLake() ? " fed by an existing lake"
                    : caveLake * 2 >= t.lake.size() ? " fed by a cave lake under the hill"
                    : caveLake > 0 ? " fed by a lake reaching into a cave" : " fed by its own lake";
            return new Plan(edits, suppliers, curtain, rimY, poolY, t.width(), forward, column(0, 0).atY(rimY), ribs,
                    c.connected(), source);
        }

        private boolean freezes(BlockPos pos) {
            return level.getBiome(pos).value().coldEnoughToSnow(pos, level.getSeaLevel());
        }

        private Direction facingOf(BlockPos outlet) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                BlockPos behind = outlet.relative(direction.getOpposite());
                if (role(behind) == Role.LAKE) {
                    return direction;
                }
            }
            return forward;
        }

        private void mapRoles() {
            for (int s = t.minS - 4; s <= t.maxS + 4; s++) {
                for (int a = t.minA - 4; a <= t.maxA + 4; a++) {
                    BlockPos column = column(s, a);
                    if (!inChunk(column)) {
                        continue;
                    }
                    int i = index(column);
                    Role role = t.role(s, a);
                    roles[i] = role;
                    if (role == Role.OUTLET || role == Role.POOL) {
                        outletDistance[i] = t.distance(s, a);
                    }
                }
            }
            for (Cell cell : t.outlets) {
                outlets.add(column(cell.s(), cell.a()));
            }
            for (Cell cell : t.lips) {
                BlockPos column = column(cell.s(), cell.a());
                lips.add(column);
                lip[index(column)] = true;
            }
        }

        // ---------------------------------------------------------------- palette

        private Palette choosePalette(boolean wet) {
            Map<Block, Integer> rocks = new HashMap<>();
            Map<BlockState, Integer> tops = new HashMap<>();
            Map<BlockState, Integer> soils = new HashMap<>();
            for (int i = 0; i < area.cells(); i++) {
                Role role = roles[i];
                if (role == null) {
                    continue;
                }
                BlockPos column = area.column(i);
                if (terrain.water[i] == NONE) {
                    tops.merge(level.getBlockState(column.atY(terrain.ground[i])), 1, Integer::sum);
                    soils.merge(level.getBlockState(column.atY(terrain.ground[i] - 1)), 1, Integer::sum);
                }
                if (role == Role.CLIFF || role == Role.LAKE) {
                    for (int y = poolY - 2; y <= Math.min(rimY, terrain.ground[i] - 1); y++) {
                        BlockState state = level.getBlockState(column.atY(y));
                        if (isTerrain(state) && !isSoft(state)) {
                            rocks.merge(state.getBlock(), 1, Integer::sum);
                        }
                    }
                }
            }
            BlockState top = dominant(tops, Blocks.GRASS_BLOCK.defaultBlockState());
            if (!isTerrain(top)) {
                // Loose sands such as quicksand cannot hold a shore; plain sand keeps the beach.
                top = (top.is(BlockTags.SAND) ? Blocks.SAND : Blocks.GRASS_BLOCK).defaultBlockState();
            }
            BlockState soil;
            if (top.is(Blocks.GRASS_BLOCK) || top.is(Blocks.PODZOL) || top.is(Blocks.MYCELIUM)
                    || top.is(Blocks.COARSE_DIRT) || top.is(Blocks.ROOTED_DIRT)) {
                soil = Blocks.DIRT.defaultBlockState();
            } else if (top.is(BlockTags.SAND)) {
                soil = top;
            } else {
                soil = dominant(soils, top);
                if (!isTerrain(soil)) {
                    soil = top;
                }
            }
            boolean sandy = top.is(BlockTags.SAND);
            BlockState beach = sandy ? top : Blocks.GRAVEL.defaultBlockState();

            Block rock = rocks.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey)
                    .orElse(sandy ? sandstoneFor(top.getBlock()) : Blocks.STONE);
            Map<Integer, BlockState> bands = new HashMap<>();
            BlockState base;
            BlockState cap;
            boolean banded;
            if (rock == Blocks.DEEPSLATE || rock == Blocks.TUFF) {
                base = Blocks.DEEPSLATE.defaultBlockState();
                cap = base;
                banded = true;
                layer(bands, new Block[]{Blocks.DEEPSLATE, Blocks.TUFF}, new int[]{70, 30});
            } else if (rock == Blocks.STONE || rock == Blocks.ANDESITE || rock == Blocks.DIORITE
                    || rock == Blocks.GRANITE || rock == Blocks.CALCITE || rock == Blocks.COBBLESTONE) {
                base = Blocks.STONE.defaultBlockState();
                cap = base;
                banded = true;
                layer(bands, new Block[]{Blocks.STONE, Blocks.ANDESITE, Blocks.TUFF}, new int[]{55, 30, 15});
            } else {
                base = rock.defaultBlockState();
                cap = base;
                banded = false;
            }
            // The resistant caprock forms a uniform ledge above the softer, layered cliff.
            bands.put(rimY - 1, cap);
            bands.put(rimY - 2, cap);
            return new Palette(cap, base, top, soil, beach, banded, wet, bands);
        }

        /** The sandstone matching a sand, by the usual naming of sand and sandstone pairs, as in red sand. */
        private static Block sandstoneFor(Block sand) {
            Identifier id = BuiltInRegistries.BLOCK.getKey(sand);
            if (!id.getPath().endsWith("sand")) return Blocks.SANDSTONE;
            return BuiltInRegistries.BLOCK.getOptional(id.withPath(id.getPath() + "stone")).orElse(Blocks.SANDSTONE);
        }

        private void layer(Map<Integer, BlockState> bands, Block[] blocks, int[] weights) {
            int total = Arrays.stream(weights).sum();
            int y = poolY - 8;
            while (y <= rimY + 10) {
                int roll = random.nextInt(total);
                int pick = 0;
                while (roll >= weights[pick]) {
                    roll -= weights[pick++];
                }
                int run = 1 + random.nextInt(3);
                for (int i = 0; i < run; i++) {
                    bands.put(y++, blocks[pick].defaultBlockState());
                }
            }
        }

        private static BlockState dominant(Map<BlockState, Integer> counts, BlockState fallback) {
            return counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(fallback);
        }

        private BlockState rock(int y) {
            return palette.band(y);
        }

        // ---------------------------------------------------------------- water bodies

        private void clearFallZone() {
            for (int i = 0; i < area.cells(); i++) {
                if (roles[i] != Role.OUTLET && roles[i] != Role.POOL) {
                    continue;
                }
                BlockPos column = columnAt(i);
                int upper = Math.max(terrain.ground[i] + 2, rimY + 1);
                for (int y = poolY + 1; y <= upper; y++) {
                    clear(column.atY(y));
                }
            }
        }

        private BlockPos columnAt(int i) {
            return area.column(i);
        }

        private void shapePool() {
            int deep = Math.clamp(2 + drop / 6, 2, t.giant ? 6 : 4);
            for (int i = 0; i < area.cells(); i++) {
                if (roles[i] != Role.OUTLET && roles[i] != Role.POOL) {
                    continue;
                }
                BlockPos column = columnAt(i);
                double distance = outletDistance[i];
                int depth = distance < 1.5 ? deep : distance < 2.6 ? Math.min(deep, 2) : 1;
                poolDepth[i] = depth;
                for (int k = 0; k < depth; k++) {
                    BlockPos pos = column.atY(poolY - k);
                    BlockState state = get(pos);
                    FluidState fluid = state.getFluidState();
                    if (fluid.is(FluidTags.WATER) && fluid.isSource()) {
                        water.add(pos);
                        continue;
                    }
                    if (fluid.is(FluidTags.LAVA) || (fluid.isEmpty() && !isClearable(state) && !state.isAir())) {
                        failed = true;
                        return;
                    }
                    set(pos, Blocks.WATER.defaultBlockState());
                    water.add(pos);
                }
                BlockPos floor = column.atY(poolY - depth);
                if (get(floor).getFluidState().is(FluidTags.WATER)) {
                    top[i] = poolY - depth;
                    continue;
                }
                support(floor.below(), 4);
                double roll = random.nextDouble();
                BlockState bed = roll < 0.55 ? Blocks.GRAVEL.defaultBlockState()
                        : roll < 0.75 ? palette.beach()
                        : roll < 0.9 && distance < 2.6 ? Blocks.CLAY.defaultBlockState() : rock(floor.getY());
                if (!isClearable(get(floor)) && !get(floor).isAir()) {
                    failed = true;
                    return;
                }
                set(floor, bed);
                top[i] = poolY - depth;
            }
        }

        /** Fills open space under a block so loose floors and banks stay put. */
        private void support(BlockPos start, int limit) {
            BlockPos pos = start;
            for (int i = 0; i < limit; i++, pos = pos.below()) {
                BlockState state = get(pos);
                if (isHolder(state)) {
                    return;
                }
                if (state.getFluidState().is(FluidTags.LAVA)) {
                    failed = true;
                    return;
                }
                set(pos, rock(pos.getY()));
                fill++;
            }
            if (!isHolder(get(pos))) {
                failed = true;
            }
        }

        private void shapeLake() {
            Set<Integer> lakeIndices = new HashSet<>();
            for (Cell cell : t.lake) {
                lakeIndices.add(index(column(cell.s(), cell.a())));
            }
            int deepest = t.giant ? 5 : 3;
            for (Cell cell : t.lake) {
                BlockPos column = column(cell.s(), cell.a());
                int i = index(column);
                boolean natural = terrain.water[i] != NONE;
                int depth;
                if (lip[i]) {
                    depth = 1;
                } else if (natural || nearLip(column, 2)) {
                    depth = 2;
                } else {
                    // The basin deepens away from its shore.
                    float roll = random.nextFloat();
                    int jitter = roll < 0.25F ? -1 : roll < 0.45F ? 1 : 0;
                    depth = Math.clamp(1 + shoreDistance(column, lakeIndices, deepest) + jitter, 2, deepest);
                }
                lakeDepth[i] = depth;
                if (!natural && terrain.ground[i] >= rimY + t.coverDepth()) {
                    hollowCave(column);
                } else {
                    int upper = Math.max(terrain.ground[i] + 2, rimY + 1);
                    for (int y = rimY + 1; y <= upper; y++) {
                        clear(column.atY(y));
                    }
                }
                for (int k = 0; k < depth; k++) {
                    BlockPos pos = column.atY(rimY - k);
                    BlockState state = get(pos);
                    if (state.getFluidState().is(FluidTags.WATER) && state.getFluidState().isSource()) {
                        water.add(pos);
                        continue;
                    }
                    if (!state.getFluidState().isEmpty() || (!state.isAir() && !isClearable(state))) {
                        failed = true;
                        return;
                    }
                    set(pos, Blocks.WATER.defaultBlockState());
                    water.add(pos);
                }
                BlockPos floor = column.atY(rimY - depth);
                if (get(floor).getFluidState().is(FluidTags.WATER)) {
                    top[i] = rimY - depth;
                    continue;
                }
                support(floor.below(), 5);
                BlockState current = get(floor);
                if (!current.isAir() && !current.getFluidState().isEmpty()) {
                    failed = true;
                    return;
                }
                BlockState bed;
                if (lip[i]) {
                    bed = palette.cap();
                } else {
                    bed = Waterscape.bed(random, isHolder(get(floor.below())), covered[i]);
                }
                set(floor, bed);
                top[i] = rimY - depth;
            }
        }

        /** Opens the air space over a lake cell under a mountain and makes sure a sound rock roof stays above it. */
        private void hollowCave(BlockPos column) {
            covered[index(column)] = true;
            caveLake++;
            for (int y = rimY + 1; y <= rimY + t.caveHeight; y++) {
                BlockPos pos = column.atY(y);
                clear(pos);
                caveAir.add(pos);
            }
            for (int y = rimY + t.caveHeight + 1; y <= rimY + t.caveHeight + 2; y++) {
                BlockPos roof = column.atY(y);
                BlockState state = get(roof);
                if (!state.getFluidState().isEmpty()) {
                    failed = true;
                } else if (!isHolder(state) || isSoft(state) || state.getBlock() instanceof FallingBlock) {
                    set(roof, rock(y));
                    fill++;
                }
            }
        }

        private boolean nearLip(BlockPos column, int distance) {
            for (int dx = -distance; dx <= distance; dx++) {
                for (int dz = -distance; dz <= distance; dz++) {
                    BlockPos next = column.offset(dx, 0, dz);
                    if (inChunk(next) && lip[index(next)]) {
                        return true;
                    }
                }
            }
            return false;
        }

        private int shoreDistance(BlockPos column, Set<Integer> lakeIndices, int limit) {
            for (int d = 1; d <= limit; d++) {
                for (int dx = -d; dx <= d; dx++) {
                    for (int dz = -d; dz <= d; dz++) {
                        BlockPos next = column.offset(dx, 0, dz);
                        if (!inChunk(next) || !lakeIndices.contains(index(next))) {
                            return d - 1;
                        }
                    }
                }
            }
            return limit;
        }

        private boolean surroundedAwayFromLip(BlockPos column, Set<Integer> lakeIndices) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos neighbor = column.offset(dx, 0, dz);
                    if (!inChunk(neighbor) || !lakeIndices.contains(index(neighbor)) || lip[index(neighbor)]) {
                        return false;
                    }
                }
            }
            return true;
        }

        private void pourCurtain() {
            BlockState falling = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
            for (BlockPos outlet : outlets) {
                set(outlet.atY(rimY), flowingWater(7));
                for (int y = rimY - 1; y > poolY; y--) {
                    set(outlet.atY(y), falling);
                }
            }
        }

        // ---------------------------------------------------------------- banks and grading

        private void raiseLakeBanks() {
            for (Cell cell : t.lakeBanks) {
                BlockPos column = column(cell.s(), cell.a());
                int i = index(column);
                if (terrain.water[i] != NONE) {
                    continue;
                }
                for (int y = rimY - 3; y <= Math.min(top[i], rimY); y++) {
                    BlockPos pos = column.atY(y);
                    BlockState state = get(pos);
                    if (state.getFluidState().is(FluidTags.LAVA)) {
                        failed = true;
                    } else if (!isHolder(state)) {
                        set(pos, rock(y));
                        fill++;
                    }
                }
                raiseTo(column, rimY + 1);
            }
        }

        /** Builds a column up to the given height with a natural soil profile. */
        private void raiseTo(BlockPos column, int target) {
            int i = index(column);
            if (top[i] >= target) {
                return;
            }
            for (int y = top[i] + 1; y <= target; y++) {
                BlockPos pos = column.atY(y);
                BlockState state = get(pos);
                if (!state.getFluidState().isEmpty()) {
                    failed = true;
                    return;
                }
                if (state.is(BlockTags.LOGS) && !removeTree(pos)) {
                    failed = true;
                    return;
                }
                if (isHolder(get(pos))) {
                    continue;
                }
                BlockState material = y == target ? palette.top() : y >= target - 2 ? palette.soil() : rock(y);
                set(pos, material);
                fill++;
            }
            top[i] = target;
            graded[i] = true;
            clearVegetationAbove(column, target);
        }

        /** Lowers a column to the given height and re-tops it. Columns holding trees are left as they are. */
        private boolean lowerTo(BlockPos column, int target, BlockState surface) {
            int i = index(column);
            int upper = top[i] + 2;
            for (int y = target + 1; y <= upper; y++) {
                BlockState state = get(column.atY(y));
                if (!state.isAir() && ((!isClearable(state) && !state.is(BlockTags.LOGS))
                        || !state.getFluidState().isEmpty())) {
                    return false;
                }
            }
            for (int y = target + 1; y <= upper; y++) {
                clear(column.atY(y));
            }
            BlockPos surfacePos = column.atY(target);
            BlockState below = get(surfacePos);
            if (isSoft(below) || below.isAir()) {
                set(surfacePos, surface);
                if (!isHolder(get(surfacePos.below()))) {
                    support(surfacePos.below(), 3);
                }
            }
            top[i] = target;
            graded[i] = true;
            return true;
        }

        private void gradeLakeSurroundings() {
            for (int i = 0; i < area.cells(); i++) {
                if (roles[i] != Role.CLIFF || terrain.water[i] != NONE) {
                    continue;
                }
                BlockPos column = columnAt(i);
                int distance = chebyshev(column, Role.LAKE, 3);
                if (distance < 1 || distance > 3) {
                    continue;
                }
                int floor = rimY + 2 - distance;
                if (top[i] < floor && top[i] >= floor - 3 && fill < t.maxFill) {
                    raiseTo(column, floor);
                }
                int cap = rimY + 1 + 2 * distance;
                if (top[i] > cap && cut < t.maxCut && !nearFall(column) && !nearCave(column)) {
                    lowerTo(column, cap, palette.top());
                }
            }
        }

        /** The mountain over a cave lake keeps its full height. */
        private boolean nearCave(BlockPos column) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    BlockPos next = column.offset(dx, 0, dz);
                    if (inChunk(next) && covered[index(next)]) {
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean nearFall(BlockPos column) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                if (isFall(column.relative(direction))) {
                    return true;
                }
            }
            return false;
        }

        private int chebyshev(BlockPos column, Role target, int limit) {
            for (int d = 1; d <= limit; d++) {
                for (int dx = -d; dx <= d; dx++) {
                    for (int dz = -d; dz <= d; dz++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != d) {
                            continue;
                        }
                        Role role = role(column.offset(dx, 0, dz));
                        if (role == target || (target == Role.POOL && role == Role.OUTLET)) {
                            return d;
                        }
                    }
                }
            }
            return Integer.MAX_VALUE;
        }

        private void gradeShore() {
            for (int i = 0; i < area.cells(); i++) {
                if (roles[i] != Role.SHORE || terrain.water[i] != NONE) {
                    continue;
                }
                BlockPos column = columnAt(i);
                // True distance rounds the graded steps around the pool; a jittered height breaks up the rings.
                double reach = poolReach(column, t.ringRadius + 1);
                int distance = (int) Math.ceil(reach - 0.25);
                if (distance > t.ringRadius) {
                    continue;
                }
                int cap = shoreCap(poolY, Math.max(1, distance)) + (distance > 1 && random.nextFloat() < 0.35F ? 1 : 0);
                if (distance > 1) {
                    double fold = TerrainBlend.bedding(c.x() * 31L + c.z(), column.getX(), column.getZ(), cap);
                    cap += (int) Math.round(1.7 * fold);
                }
                BlockState surface = distance == 1 ? palette.beach() : palette.top();
                if (top[i] > cap) {
                    if (!lowerTo(column, cap, surface) && distance == 1 && top[i] > poolY + 3) {
                        failed = true;
                    }
                } else if (distance == 1 && top[i] < poolY) {
                    raiseTo(column, poolY);
                    set(column.atY(poolY), palette.beach());
                } else if (distance == 1 && top[i] <= poolY + 1 && random.nextFloat() < 0.7F) {
                    BlockPos surfacePos = column.atY(top[i]);
                    if (isSoft(get(surfacePos)) && isHolder(get(surfacePos.below()))) {
                        set(surfacePos, palette.beach());
                        clearVegetationAbove(column, top[i]);
                    }
                }
            }
        }

        private double poolReach(BlockPos column, int limit) {
            double best = Double.MAX_VALUE;
            for (int dx = -limit; dx <= limit; dx++) {
                for (int dz = -limit; dz <= limit; dz++) {
                    if (isFall(column.offset(dx, 0, dz))) {
                        best = Math.min(best, Math.sqrt(dx * dx + dz * dz));
                    }
                }
            }
            return best;
        }

        /**
         * Spreads the graded shore outward so no column on the valley side stands more than two blocks above its
         * lowered neighbor. Without it a pool cut into rising ground is boxed in by sheer walls.
         */
        private void smoothValley() {
            java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
            for (int i = 0; i < area.cells(); i++) {
                if (graded[i] || roles[i] == Role.POOL || roles[i] == Role.OUTLET) {
                    queue.add(columnAt(i));
                }
            }
            int budget = t.giant ? 900 : 260;
            while (!queue.isEmpty() && !failed) {
                BlockPos column = queue.poll();
                int base = isFall(column) ? poolY : top[index(column)];
                for (Direction direction : Direction.Plane.HORIZONTAL) {
                    BlockPos next = column.relative(direction);
                    if (!area.contains(next.getX(), next.getZ()) || !valleySide(next)) {
                        continue;
                    }
                    int i = area.index(next.getX(), next.getZ());
                    if (terrain.water[i] != NONE) {
                        continue;
                    }
                    int limit = base + 2;
                    int height = inChunk(next) ? top[i] : terrain.ground[i];
                    if (height <= limit) {
                        continue;
                    }
                    if (!inChunk(next)) {
                        // Past the editable area only a modest step may remain.
                        if (height > limit + 2) {
                            failed = true;
                        }
                        continue;
                    }
                    if (--budget < 0 || !lowerTo(next, limit, palette.top())) {
                        failed = true;
                        return;
                    }
                    queue.add(next);
                }
            }
        }

        /** Columns in front of the cliff line, outside the lake and the pool itself. */
        private boolean valleySide(BlockPos pos) {
            int dx = pos.getX() - c.x();
            int dz = pos.getZ() - c.z();
            int s = dx * side.getStepX() + dz * side.getStepZ();
            int a = dx * forward.getStepX() + dz * forward.getStepZ();
            Role role = t.role(s, a);
            return role == Role.SHORE;
        }

        // ---------------------------------------------------------------- undercut and ribs

        /** Hollows the softer rock under the caprock, leaving the curtain free and a ledge to walk behind it. */
        private void undercut() {
            int ledgeY = poolY;
            for (BlockPos lipColumn : lips) {
                for (int y = ledgeY + 1; y <= rimY - 2; y++) {
                    BlockPos pos = lipColumn.atY(y);
                    clear(pos);
                    carved.add(pos);
                }
                ledge(lipColumn.atY(ledgeY));
            }
            if (drop < 9) {
                return;
            }
            int caveHeight = Math.clamp(drop / 3, 2, t.giant ? 6 : 4);
            for (BlockPos lipColumn : lips) {
                for (Direction direction : Direction.Plane.HORIZONTAL) {
                    BlockPos behind = lipColumn.relative(direction);
                    if (role(behind) != Role.LAKE || lip[index(behind)]) {
                        continue;
                    }
                    int ceiling = Math.min(ledgeY + caveHeight, rimY - lakeDepth[index(behind)] - 2);
                    for (int y = ledgeY + 1; y <= ceiling; y++) {
                        BlockPos pos = behind.atY(y);
                        clear(pos);
                        carved.add(pos);
                    }
                    if (ceiling > ledgeY) {
                        ledge(behind.atY(ledgeY));
                        BlockPos roof = behind.atY(ceiling + 1);
                        if (!isHolder(get(roof)) || isSoft(get(roof))) {
                            set(roof, rock(roof.getY()));
                        }
                    }
                }
            }
        }

        private void ledge(BlockPos pos) {
            if (!isHolder(get(pos.below()))) {
                support(pos.below(), 3);
            }
            double roll = random.nextDouble();
            set(pos, roll < 0.45 ? Blocks.GRAVEL.defaultBlockState() : rock(pos.getY()));
            ledges.add(pos);
        }

        /**
         * Breaks a long curtain into strands with buttresses of rock, as on most wide real falls. A rib only replaces
         * a brink block that feeds no other outlet, so the neighboring strands keep their supply.
         */
        private int splitCurtain() {
            if (t.width() < 9 || random.nextFloat() < (t.giant ? 0.15F : 0.35F)) {
                return 0;
            }
            int wanted = t.giant ? 2 + random.nextInt(1 + t.width() / 9) : t.width() >= 13 ? 1 + random.nextInt(2) : 1;
            double spacing = t.giant ? 5 : 3;
            List<BlockPos> choices = new ArrayList<>();
            for (Cell cell : t.outlets) {
                if (Math.abs(cell.s()) <= t.half - 2) {
                    choices.add(column(cell.s(), cell.a()));
                }
            }
            List<BlockPos> chosen = new ArrayList<>();
            for (int tries = 0; tries < 24 && chosen.size() < wanted && !choices.isEmpty(); tries++) {
                BlockPos rib = choices.get(random.nextInt(choices.size()));
                List<BlockPos> brinks = soleSuppliers(rib);
                if (brinks.isEmpty() || !chosen.stream().allMatch(other -> other.distSqr(rib) >= spacing * spacing)) {
                    continue;
                }
                chosen.add(rib);
                for (int y = poolY; y <= rimY; y++) {
                    set(rib.atY(y), y >= rimY - 1 ? palette.cap() : rock(y));
                    water.remove(rib.atY(y));
                }
                for (BlockPos column : brinks) {
                    BlockPos brink = column.atY(rimY);
                    set(brink, palette.cap());
                    water.remove(brink);
                    if (random.nextBoolean() && get(brink.above()).isAir()) {
                        set(brink.above(), random.nextBoolean() ? Blocks.MOSSY_COBBLESTONE.defaultBlockState()
                                : palette.cap());
                    }
                }
            }
            return chosen.size();
        }

        /** The lake blocks that feed this outlet, provided none of them feeds any other outlet. */
        private List<BlockPos> soleSuppliers(BlockPos outlet) {
            List<BlockPos> suppliers = new ArrayList<>();
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                BlockPos lake = outlet.relative(direction);
                if (role(lake) != Role.LAKE) {
                    continue;
                }
                for (Direction other : Direction.Plane.HORIZONTAL) {
                    BlockPos next = lake.relative(other);
                    if (!next.equals(outlet) && role(next) == Role.OUTLET) {
                        return List.of();
                    }
                }
                suppliers.add(lake);
            }
            return suppliers;
        }

        // ---------------------------------------------------------------- cliff face

        /** Turns the soil exposed around the fall into layered rock and closes cave openings in the face. */
        private void dressCliffFace() {
            for (int i = 0; i < area.cells(); i++) {
                if (roles[i] != Role.OUTLET && roles[i] != Role.POOL) {
                    continue;
                }
                BlockPos column = columnAt(i);
                for (int y = poolY + 1; y <= rimY + 24; y++) {
                    for (Direction direction : Direction.Plane.HORIZONTAL) {
                        dressFace(column.atY(y), direction);
                    }
                }
            }
            exposeOutcrops();
            for (BlockPos open : List.copyOf(carved)) {
                for (Direction direction : Direction.Plane.HORIZONTAL) {
                    dressFace(open, direction);
                }
                BlockPos roof = open.above();
                if (!carved.contains(roof) && !isFall(roof) && isSoft(get(roof))) {
                    set(roof, rock(roof.getY()));
                }
            }
        }

        /**
         * Steep banks near the fall show bare rock where the soil has slumped away; only the top block of each step
         * keeps its grass.
         */
        private void exposeOutcrops() {
            for (int i = 0; i < area.cells(); i++) {
                Role role = roles[i];
                if (role == null || role == Role.LAKE || role == Role.OUTLET || role == Role.POOL) {
                    continue;
                }
                BlockPos column = columnAt(i);
                if (chebyshev(column, Role.POOL, 4) > 4) {
                    continue;
                }
                for (int y = poolY + 1; y < top[i]; y++) {
                    BlockPos pos = column.atY(y);
                    BlockState state = get(pos);
                    if (!isSoft(state) || state.is(Blocks.GRAVEL)) {
                        continue;
                    }
                    for (Direction direction : Direction.Plane.HORIZONTAL) {
                        BlockPos next = pos.relative(direction);
                        BlockState beside = get(next);
                        if (inChunk(next) && !isFall(next) && beside.getFluidState().isEmpty()
                                && (beside.isAir() || isVegetation(beside))) {
                            set(pos, rock(y));
                            faces.add(new Face(pos, direction));
                            break;
                        }
                    }
                }
            }
        }

        private void dressFace(BlockPos open, Direction direction) {
            BlockPos pos = open.relative(direction);
            if (!inChunk(pos) || isFall(pos) || carved.contains(pos)) {
                return;
            }
            int i = index(pos);
            int surface = top[i];
            if (pos.getY() > surface) {
                return;
            }
            BlockState state = get(pos);
            if (!state.getFluidState().isEmpty()) {
                return;
            }
            boolean deep = pos.getY() < surface - 1;
            if (state.isAir() || isVegetation(state)) {
                if (pos.getY() < surface && !state.is(BlockTags.LEAVES)) {
                    set(pos, rock(pos.getY()));
                    fill++;
                    faces.add(new Face(pos, direction.getOpposite()));
                }
                return;
            }
            if (!isTerrain(state) && !isHolder(state)) {
                return;
            }
            if (deep && (isSoft(state) || (palette.banded() && isBandable(state)))) {
                set(pos, rock(pos.getY()));
            }
            faces.add(new Face(pos, direction.getOpposite()));
        }

        // ---------------------------------------------------------------- containment

        /** Every placed water block must be held by water or solid ground; small gaps are closed with rock. */
        private boolean contain() {
            for (int pass = 0; pass < 4; pass++) {
                boolean changed = false;
                for (BlockPos pos : water) {
                    if (!get(pos).getFluidState().isSource()) {
                        continue;
                    }
                    for (Direction direction : SIDES_AND_DOWN) {
                        BlockPos next = pos.relative(direction);
                        BlockState state = get(next);
                        FluidState fluid = state.getFluidState();
                        if (fluid.is(FluidTags.LAVA)) {
                            return false;
                        }
                        if (!fluid.isEmpty() || isHolder(state)) {
                            continue;
                        }
                        if (!inChunk(next) || carved.contains(next)
                                || (isFall(next) && next.getY() > poolY)) {
                            return false;
                        }
                        set(next, rock(next.getY()));
                        fill++;
                        changed = true;
                    }
                }
                if (!changed) {
                    return !failed;
                }
            }
            return false;
        }

        /** Opened space must not let neighboring water spill in or water fall through from above. */
        private boolean airIsSafe() {
            for (Map.Entry<BlockPos, BlockState> edit : edits.entrySet()) {
                if (!edit.getValue().isAir()) {
                    continue;
                }
                for (Direction direction : SIDES_AND_UP) {
                    BlockPos next = edit.getKey().relative(direction);
                    BlockState state = get(next);
                    FluidState fluid = state.getFluidState();
                    if (fluid.isEmpty()) {
                        continue;
                    }
                    BlockState planned = edits.get(next);
                    boolean plannedFlow = planned != null && !fluid.isSource();
                    if (direction == Direction.UP || !plannedFlow) {
                        return false;
                    }
                }
            }
            return true;
        }

        // ---------------------------------------------------------------- decoration

        private double outletReach(BlockPos pos) {
            double best = Double.MAX_VALUE;
            for (BlockPos outlet : outlets) {
                double dx = outlet.getX() - pos.getX();
                double dz = outlet.getZ() - pos.getZ();
                best = Math.min(best, dx * dx + dz * dz);
            }
            return Math.sqrt(best);
        }

        private boolean touchesCurtain(BlockPos pos) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                if (role(pos.relative(direction)) == Role.OUTLET) {
                    return true;
                }
            }
            return role(pos) == Role.OUTLET;
        }

        /** Spray keeps the rock around the plunge pool wet enough for moss. */
        private void weather() {
            if (!palette.wet()) {
                return;
            }
            double sprayHeight = Math.max(3, drop * 0.55);
            for (Face face : faces) {
                BlockPos pos = face.pos();
                double reach = outletReach(pos);
                double height = pos.getY() - poolY;
                if (reach > 3.5 || height > sprayHeight || !isHolder(get(pos))) {
                    continue;
                }
                double chance = 0.62 - 0.12 * reach - 0.25 * Math.max(0, height) / sprayHeight;
                if (random.nextDouble() < chance) {
                    set(pos, random.nextFloat() < 0.7F ? Blocks.MOSSY_COBBLESTONE.defaultBlockState()
                            : Blocks.MOSS_BLOCK.defaultBlockState());
                }
            }
            for (BlockPos open : carved) {
                for (Direction direction : Direction.values()) {
                    BlockPos wall = open.relative(direction);
                    if (carved.contains(wall) || isFall(wall) || !isHolder(get(wall)) || !inChunk(wall)
                            || wall.getY() >= rimY - 1) {
                        continue;
                    }
                    float roll = random.nextFloat();
                    if (roll < 0.35F) {
                        set(wall, Blocks.MOSSY_COBBLESTONE.defaultBlockState());
                    } else if (roll < 0.5F) {
                        set(wall, Blocks.MOSS_BLOCK.defaultBlockState());
                    } else if (roll < 0.6F && direction != Direction.DOWN && get(open).isAir()) {
                        set(open, Blocks.GLOW_LICHEN.defaultBlockState()
                                .setValue(MultifaceBlock.getFaceProperty(direction), true));
                    }
                }
            }
            for (BlockPos ledge : ledges) {
                if (get(ledge.above()).isAir() && random.nextFloat() < 0.4F) {
                    set(ledge, Blocks.MOSS_BLOCK.defaultBlockState());
                }
            }
            hangVines();
        }

        /** Lily pads and seagrass on the open lake, and a dripstone or lush grotto over the part inside the hill. */
        private void dressLake() {
            Waterscape.Editor editor = new Waterscape.Editor() {
                @Override
                public BlockState get(BlockPos pos) {
                    return Sculptor.this.get(pos);
                }

                @Override
                public void set(BlockPos pos, BlockState state) {
                    Sculptor.this.set(pos, state);
                }

                @Override
                public boolean editable(BlockPos pos) {
                    return inChunk(pos) && !isFall(pos) && !touchesCurtain(pos);
                }
            };
            List<BlockPos> surface = new ArrayList<>();
            List<BlockPos> sheltered = new ArrayList<>();
            for (Cell cell : t.lake) {
                BlockPos column = column(cell.s(), cell.a());
                BlockPos pos = column.atY(rimY);
                if (!get(pos).getFluidState().isSource() || terrain.water[index(column)] != NONE) {
                    continue;
                }
                (covered[index(column)] ? sheltered : surface).add(pos);
            }
            Waterscape.dressPond(editor, random, surface, pos -> !nearLip(pos.atY(0), 2), palette.wet());
            for (BlockPos pos : sheltered) {
                Waterscape.plantSeagrass(editor, random, pos);
            }
            if (!caveAir.isEmpty()) {
                Waterscape.dressCave(editor, random, caveAir, palette.wet() && random.nextFloat() < 0.5F
                        ? Waterscape.CaveStyle.LUSH : Waterscape.CaveStyle.DRIPSTONE);
            }
        }

        private void hangVines() {
            Set<BlockPos> started = new HashSet<>();
            for (Face face : faces) {
                BlockPos wall = face.pos();
                BlockPos air = wall.relative(face.facing());
                int i = index(wall);
                if (wall.getY() != Math.min(top[i] - 1, rimY) || touchesCurtain(air) || !started.add(air)
                        || random.nextFloat() > 0.22F) {
                    continue;
                }
                BlockState vine = Blocks.VINE.defaultBlockState()
                        .setValue(VineBlock.getPropertyForFace(face.facing().getOpposite()), true);
                int length = 2 + random.nextInt(4);
                for (int k = 0; k < length; k++) {
                    BlockPos pos = air.below(k);
                    if (pos.getY() <= poolY + 1 || !inChunk(pos) || !get(pos).isAir() || touchesCurtain(pos)
                            || !isHolder(get(pos.relative(face.facing().getOpposite())))) {
                        break;
                    }
                    set(pos, vine);
                }
            }
        }

        private boolean besideWater(BlockPos pos) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                if (!get(pos.relative(direction)).getFluidState().isEmpty()) {
                    return true;
                }
            }
            return false;
        }

        private void scatterBoulders() {
            List<BlockPos> spots = new ArrayList<>();
            for (int i = 0; i < area.cells(); i++) {
                if (roles[i] == Role.POOL && outletDistance[i] >= 2.4 && poolDepth[i] <= 2) {
                    BlockPos pos = columnAt(i).atY(poolY);
                    if (!touchesCurtain(pos) && get(pos).getFluidState().isSource()) {
                        spots.add(pos);
                    }
                }
            }
            int count = Math.min(spots.size(), 1 + random.nextInt(1 + t.width() / 4));
            for (int n = 0; n < count; n++) {
                BlockPos pos = spots.remove(random.nextInt(spots.size()));
                BlockState stone = boulderStone(pos.getY());
                set(pos, stone);
                water.remove(pos);
                BlockPos crown = pos.above();
                if (random.nextFloat() < 0.55F && get(crown).isAir()) {
                    set(crown, boulderStone(crown.getY()));
                    if (palette.wet() && random.nextFloat() < 0.4F && get(crown.above()).isAir()) {
                        set(crown.above(), Blocks.MOSS_CARPET.defaultBlockState());
                    }
                } else if (palette.wet() && random.nextFloat() < 0.3F && get(crown).isAir()) {
                    set(crown, Blocks.MOSS_CARPET.defaultBlockState());
                }
                if (spots.isEmpty()) {
                    break;
                }
            }
            // Fallen rock gathers at the foot of the cliff beside the pool.
            for (int i = 0; i < area.cells(); i++) {
                if (roles[i] != Role.SHORE || !graded[i] || random.nextFloat() > 0.12F) {
                    continue;
                }
                BlockPos column = columnAt(i);
                BlockPos pos = column.atY(top[i] + 1);
                if (top[i] <= poolY + 2 && get(pos).isAir() && isHolder(get(pos.below()))
                        && chebyshev(column, Role.CLIFF, 1) == 1) {
                    set(pos, boulderStone(pos.getY()));
                }
            }
        }

        private BlockState boulderStone(int y) {
            float roll = random.nextFloat();
            if (palette.wet() && roll < 0.4F) {
                return Blocks.MOSSY_COBBLESTONE.defaultBlockState();
            }
            if (roll < 0.6F) {
                return Blocks.COBBLESTONE.defaultBlockState();
            }
            return palette.banded() ? Blocks.ANDESITE.defaultBlockState() : rock(y);
        }

        private void plant() {
            if (!palette.wet()) {
                return;
            }
            for (int i = 0; i < area.cells(); i++) {
                Role role = roles[i];
                if (role != Role.CLIFF && role != Role.SHORE) {
                    continue;
                }
                BlockPos column = columnAt(i);
                BlockPos ground = column.atY(top[i]);
                BlockPos above = ground.above();
                if (!get(ground).is(Blocks.GRASS_BLOCK) || !get(above).isAir() || touchesCurtain(above)
                        || !get(above.above()).isAir() || besideWater(above)) {
                    continue;
                }
                double reach = outletReach(column);
                float roll = random.nextFloat();
                if (reach < 6 && roll < 0.22F) {
                    set(above, Blocks.FERN.defaultBlockState());
                } else if (roll < 0.12F) {
                    set(above, Blocks.SHORT_GRASS.defaultBlockState());
                }
            }
            for (BlockPos ledge : ledges) {
                BlockPos above = ledge.above();
                if (get(ledge).is(Blocks.MOSS_BLOCK) && get(above).isAir() && !touchesCurtain(above)
                        && random.nextFloat() < 0.3F) {
                    set(above, Blocks.MOSS_CARPET.defaultBlockState());
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Block classification.
    // ------------------------------------------------------------------------------------------------------------

    static boolean isGround(BlockState state) {
        if (!state.getFluidState().isEmpty() || state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS)) {
            return false;
        }
        return isTerrain(state) || (state.isSolidRender() && !(state.getBlock() instanceof HugeMushroomBlock));
    }

    static boolean isHolder(BlockState state) {
        return state.getFluidState().isEmpty() && !state.isAir() && (isGround(state) || state.isSolidRender());
    }

    static boolean isVegetation(BlockState state) {
        return state.getFluidState().isEmpty() && !state.isAir() && (state.is(BlockTags.LEAVES)
                || state.canBeReplaced() || state.is(BlockTags.FLOWERS) || state.is(BlockTags.SAPLINGS)
                || state.is(Blocks.MOSS_CARPET) || state.is(Blocks.BUSH));
    }

    static boolean isClearable(BlockState state) {
        return state.isAir() || isVegetation(state) || isGround(state);
    }

    static boolean isSoft(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(Blocks.GRAVEL)
                || state.is(Blocks.CLAY) || state.is(Blocks.SNOW_BLOCK) || state.is(SpringWaterfallFeature.NATURAL_SOIL);
    }

    static boolean isBandable(BlockState state) {
        return state.is(Blocks.STONE) || state.is(Blocks.ANDESITE) || state.is(Blocks.DIORITE)
                || state.is(Blocks.GRANITE) || state.is(Blocks.TUFF) || state.is(Blocks.DEEPSLATE);
    }

    // ------------------------------------------------------------------------------------------------------------
    // Data.
    // ------------------------------------------------------------------------------------------------------------

    enum Lip implements StringRepresentable {
        CONCAVE("concave"),
        CONVEX("convex"),
        STRAIGHT("straight");

        private final String id;

        Lip(String id) {
            this.id = id;
        }

        @Override
        public String getSerializedName() {
            return id;
        }
    }

    // Lake depth behind the brink ("back") is as large as the 16-block chunk allows for each lip.
    private static final Map<Lip, List<Template>> NORMAL_TEMPLATES = Map.of(
            Lip.CONCAVE, List.of(new Template(Lip.CONCAVE, 6, 6, 4, 3), new Template(Lip.CONCAVE, 6, 5, 5, 3),
                    new Template(Lip.CONCAVE, 5, 5, 5, 3), new Template(Lip.CONCAVE, 5, 4, 6, 3),
                    new Template(Lip.CONCAVE, 4, 4, 6, 3), new Template(Lip.CONCAVE, 4, 3, 6, 3)),
            Lip.CONVEX, List.of(new Template(Lip.CONVEX, 6, 6, 4, 3), new Template(Lip.CONVEX, 6, 4, 6, 3),
                    new Template(Lip.CONVEX, 5, 5, 5, 3), new Template(Lip.CONVEX, 5, 3, 6, 3),
                    new Template(Lip.CONVEX, 4, 4, 6, 3), new Template(Lip.CONVEX, 4, 2, 6, 3)),
            // Straight lips also come with a protruding or set-back block of rock, since real brinks are rarely
            // perfectly even; the corner turns part of the curtain sideways.
            Lip.STRAIGHT, List.of(new Template(Lip.STRAIGHT, 6, 0, 6, 4, -3, 0, 1),
                    new Template(Lip.STRAIGHT, 6, 0, 6, 4, 3, 6, -1), new Template(Lip.STRAIGHT, 6, 0, 7, 4),
                    new Template(Lip.STRAIGHT, 5, 0, 6, 4, -1, 2, 1), new Template(Lip.STRAIGHT, 5, 0, 6, 4, -5, -3, -1),
                    new Template(Lip.STRAIGHT, 5, 0, 7, 4), new Template(Lip.STRAIGHT, 4, 0, 6, 4, 1, 4, -1),
                    new Template(Lip.STRAIGHT, 4, 0, 6, 4)));

    // Giant falls span up to 35 blocks across the 48-block neighborhood and always pour into existing water.
    private static final Map<Lip, List<Template>> GIANT_TEMPLATES = Map.of(
            Lip.CONCAVE, List.of(Template.giant(Lip.CONCAVE, 16, 16, 9, 7), Template.giant(Lip.CONCAVE, 14, 14, 10, 7),
                    Template.giant(Lip.CONCAVE, 14, 9, 12, 7), Template.giant(Lip.CONCAVE, 12, 12, 10, 6),
                    Template.giant(Lip.CONCAVE, 11, 8, 10, 6), Template.giant(Lip.CONCAVE, 10, 10, 10, 6),
                    Template.giant(Lip.CONCAVE, 16, 8, 12, 7), Template.giant(Lip.CONCAVE, 13, 6, 12, 6),
                    Template.giant(Lip.CONCAVE, 10, 5, 10, 6)),
            Lip.CONVEX, List.of(Template.giant(Lip.CONVEX, 16, 12, 10, 7), Template.giant(Lip.CONVEX, 14, 14, 10, 7),
                    Template.giant(Lip.CONVEX, 12, 12, 10, 6), Template.giant(Lip.CONVEX, 12, 8, 10, 6),
                    Template.giant(Lip.CONVEX, 10, 10, 10, 6)),
            Lip.STRAIGHT, List.of(Template.giant(Lip.STRAIGHT, 17, 0, 12, 7),
                    new Template(Lip.STRAIGHT, 15, 0, 12, 7, -6, 2, 1, true),
                    new Template(Lip.STRAIGHT, 13, 0, 10, 6, 5, 13, -1, true), Template.giant(Lip.STRAIGHT, 13, 0, 10, 6),
                    Template.giant(Lip.STRAIGHT, 11, 0, 10, 6)));

    private static List<Template> templates(Lip lip, boolean giant) {
        return (giant ? GIANT_TEMPLATES : NORMAL_TEMPLATES).get(lip);
    }

    private static final int MAX_CELLS = 48 * 48;

    enum Role { CLIFF, LAKE, OUTLET, POOL, SHORE }

    record Cell(int s, int a) {}

    /**
     * The plan view of a fall in local coordinates: {@code s} runs across the river and {@code a} runs downstream.
     * The lip edge {@code e(s)} is a half circle bowed upstream (concave), bowed downstream (convex) or flat.
     */
    static final class Template {
        final Lip lip;
        final boolean giant;
        final int minDrop;
        final int maxDrop;
        final int maxFill;
        final int maxCut;
        final Cell poolCenter;
        /** Height of the air space above a cave lake, and the ground needed above the rim to roof it. */
        final int caveHeight;
        final int half;
        final int curve;
        final int back;
        final int reach;
        final int maxEdge;
        final int minS;
        final int maxS;
        final int minA;
        final int maxA;
        final List<Cell> lake = new ArrayList<>();
        final List<Cell> lips = new ArrayList<>();
        final List<Cell> outlets = new ArrayList<>();
        final List<Cell> fall = new ArrayList<>();
        final List<Cell> lakeBanks = new ArrayList<>();
        final List<Cell> poolBanks = new ArrayList<>();
        /** Fall-side columns around the pool whose ground must slope up gently from it, with their distances. */
        final List<Cell> ring = new ArrayList<>();
        final List<Integer> ringDistance = new ArrayList<>();
        final int ringRadius;
        private final int[] edges;
        private final Set<Cell> lakeSet = new HashSet<>();
        private final Set<Cell> outletSet = new HashSet<>();
        private final Map<Cell, Double> poolDistance = new HashMap<>();

        Template(Lip lip, int half, int curve, int back, int reach) {
            this(lip, half, curve, back, reach, 0, -1, 0, false);
        }

        Template(Lip lip, int half, int curve, int back, int reach, int jogFrom, int jogTo, int jog) {
            this(lip, half, curve, back, reach, jogFrom, jogTo, jog, false);
        }

        static Template giant(Lip lip, int half, int curve, int back, int reach) {
            return new Template(lip, half, curve, back, reach, 0, -1, 0, true);
        }

        Template(Lip lip, int half, int curve, int back, int reach, int jogFrom, int jogTo, int jog, boolean giant) {
            this.giant = giant;
            this.ringRadius = giant ? 3 : 4;
            this.caveHeight = giant ? 4 : 3;
            this.minDrop = giant ? 10 : 6;
            this.maxDrop = giant ? 48 : 24;
            this.maxFill = giant ? 600 : 90;
            this.maxCut = giant ? 24000 : 1600;
            this.lip = lip;
            this.half = half;
            this.curve = curve;
            this.back = back;
            this.reach = reach;
            edges = new int[2 * half + 1];
            int max = 0;
            for (int s = -half; s <= half; s++) {
                double n = (double) s / half;
                double root = Math.sqrt(Math.max(0, 1 - n * n));
                int edge = switch (lip) {
                    case STRAIGHT -> 0;
                    case CONCAVE -> curve - (int) Math.round(curve * root);
                    case CONVEX -> (int) Math.round(curve * root);
                } + (s >= jogFrom && s <= jogTo ? jog : 0);
                edges[s + half] = edge;
                max = Math.max(max, edge);
            }
            maxEdge = max;
            poolCenter = new Cell(0, maxEdge + 1 + reach / 2);

            int gridMinA = -back - 2;
            int gridMaxA = maxEdge + reach + 3;
            for (int s = -half; s <= half; s++) {
                for (int a = -back + 1; a <= edge(s); a++) {
                    // Upstream of the brink the source lake rounds off like a natural basin.
                    if (a < 0 && Math.abs(s) > Math.max(1,
                            Math.round(half * Math.sqrt(1 - Math.pow((double) -a / back, 2))))) {
                        continue;
                    }
                    Cell cell = new Cell(s, a);
                    lake.add(cell);
                    lakeSet.add(cell);
                }
            }
            for (int s = -half - 1; s <= half + 1; s++) {
                for (int a = gridMinA; a <= gridMaxA; a++) {
                    Cell cell = new Cell(s, a);
                    if (!lakeSet.contains(cell) && a > front(s) && touches(lakeSet, cell)) {
                        outlets.add(cell);
                        outletSet.add(cell);
                    }
                }
            }
            outlets.sort(Comparator.comparingInt(Cell::s).thenComparingInt(Cell::a));
            for (Cell cell : lake) {
                if (touches(outletSet, cell)) {
                    lips.add(cell);
                }
            }
            for (int s = -half; s <= half; s++) {
                for (int a = gridMinA; a <= gridMaxA; a++) {
                    Cell cell = new Cell(s, a);
                    if (lakeSet.contains(cell) || a <= front(s)) {
                        continue;
                    }
                    double distance = Double.MAX_VALUE;
                    for (Cell outlet : outlets) {
                        distance = Math.min(distance, Math.hypot(outlet.s() - s, outlet.a() - a));
                    }
                    if (outletSet.contains(cell) || a <= maxEdge + 1 || distance <= reach) {
                        poolDistance.put(cell, outletSet.contains(cell) ? 0 : distance);
                        fall.add(cell);
                    }
                }
            }
            int lowS = 0, highS = 0, lowA = 0, highA = 0;
            Set<Cell> seen = new HashSet<>();
            for (Cell cell : lake) {
                for (Direction direction : Direction.Plane.HORIZONTAL) {
                    Cell next = new Cell(cell.s() + direction.getStepX(), cell.a() + direction.getStepZ());
                    if (!lakeSet.contains(next) && !poolDistance.containsKey(next) && seen.add(next)) {
                        lakeBanks.add(next);
                    }
                }
            }
            seen.clear();
            for (Cell cell : fall) {
                for (Direction direction : Direction.Plane.HORIZONTAL) {
                    Cell next = new Cell(cell.s() + direction.getStepX(), cell.a() + direction.getStepZ());
                    if (!lakeSet.contains(next) && !poolDistance.containsKey(next) && seen.add(next)) {
                        poolBanks.add(next);
                    }
                }
            }
            for (List<Cell> group : List.of(lake, fall, lakeBanks, poolBanks)) {
                for (Cell cell : group) {
                    lowS = Math.min(lowS, cell.s());
                    highS = Math.max(highS, cell.s());
                    lowA = Math.min(lowA, cell.a());
                    highA = Math.max(highA, cell.a());
                }
            }
            minS = lowS;
            maxS = highS;
            minA = lowA;
            maxA = highA;

            // Chebyshev distance from the pool across the fall side, out to the ring radius.
            Map<Cell, Integer> distance = new HashMap<>();
            java.util.ArrayDeque<Cell> queue = new java.util.ArrayDeque<>();
            for (Cell cell : fall) {
                distance.put(cell, 0);
                queue.add(cell);
            }
            while (!queue.isEmpty()) {
                Cell cell = queue.poll();
                int d = distance.get(cell);
                if (d >= ringRadius) {
                    continue;
                }
                for (int ds = -1; ds <= 1; ds++) {
                    for (int da = -1; da <= 1; da++) {
                        Cell next = new Cell(cell.s() + ds, cell.a() + da);
                        if (distance.containsKey(next) || lakeSet.contains(next) || next.a() <= front(next.s())) {
                            continue;
                        }
                        distance.put(next, d + 1);
                        queue.add(next);
                        ring.add(next);
                        ringDistance.add(d + 1);
                    }
                }
            }
        }

        private static boolean touches(Set<Cell> cells, Cell cell) {
            return cells.contains(new Cell(cell.s() + 1, cell.a())) || cells.contains(new Cell(cell.s() - 1, cell.a()))
                    || cells.contains(new Cell(cell.s(), cell.a() + 1))
                    || cells.contains(new Cell(cell.s(), cell.a() - 1));
        }

        int edge(int s) {
            return edges[Math.clamp(s, -half, half) + half];
        }

        /** Beyond the tips the cliff line continues at the height of the outermost lip cell. */
        int front(int s) {
            return edge(s);
        }

        int width() {
            return 2 * half + 1;
        }

        int coverDepth() {
            return caveHeight + 3;
        }

        Role role(int s, int a) {
            Cell cell = new Cell(s, a);
            if (lakeSet.contains(cell)) {
                return Role.LAKE;
            }
            if (outletSet.contains(cell)) {
                return Role.OUTLET;
            }
            if (poolDistance.containsKey(cell)) {
                return Role.POOL;
            }
            return a <= front(s) ? Role.CLIFF : Role.SHORE;
        }

        double distance(int s, int a) {
            return poolDistance.getOrDefault(new Cell(s, a), 0.0);
        }
    }

    /** A square of columns, the owning chunk or its 3x3 neighborhood, indexed row by row. */
    /**
     * The columns a fall may read, and the smaller box it may edit. Ordinary falls edit their own chunk and read
     * eight blocks beyond it, so the slope around the pool can be judged. Giant falls read their 3x3 chunk
     * neighborhood and edit one block inside it, so every neighbor check still lands on a readable block.
     */
    record Area(int minX, int minZ, int size, int editMinX, int editMinZ, int editMaxX, int editMaxZ) {
        static Area around(ChunkPos chunk, boolean giant) {
            if (giant) {
                int minX = chunk.getMinBlockX() - 16;
                int minZ = chunk.getMinBlockZ() - 16;
                return new Area(minX, minZ, 48, minX + 1, minZ + 1, minX + 46, minZ + 46);
            }
            return new Area(chunk.getMinBlockX() - 8, chunk.getMinBlockZ() - 8, 32, chunk.getMinBlockX(),
                    chunk.getMinBlockZ(), chunk.getMaxBlockX(), chunk.getMaxBlockZ());
        }

        int cells() {
            return size * size;
        }

        boolean contains(int x, int z) {
            return x >= minX && x < minX + size && z >= minZ && z < minZ + size;
        }

        boolean editable(int x, int z) {
            return x >= editMinX && x <= editMaxX && z >= editMinZ && z <= editMaxZ;
        }

        int index(int x, int z) {
            return (x - minX) + (z - minZ) * size;
        }

        int index(Cell cell, Direction forward, Direction side, int cx, int cz) {
            return index(cx + cell.s() * side.getStepX() + cell.a() * forward.getStepX(),
                    cz + cell.s() * side.getStepZ() + cell.a() * forward.getStepZ());
        }

        BlockPos column(int i) {
            return new BlockPos(minX + i % size, 0, minZ + i / size);
        }
    }

    private static final class Terrain {
        final int[] ground;
        final int[] water;
        final boolean[] blocked;
        /** Chebyshev distance from each column to the nearest column with surface water. */
        final int[] waterDistance;

        private Terrain(int cells) {
            ground = new int[cells];
            water = new int[cells];
            blocked = new boolean[cells];
            waterDistance = new int[cells];
        }

        private void measureWaterDistance(int size) {
            Arrays.fill(waterDistance, Integer.MAX_VALUE);
            int[] queue = new int[size * size];
            int head = 0, tail = 0;
            for (int i = 0; i < waterDistance.length; i++) {
                if (water[i] != NONE) {
                    waterDistance[i] = 0;
                    queue[tail++] = i;
                }
            }
            while (head < tail) {
                int i = queue[head++];
                int x = i % size, z = i / size;
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        int nx = x + dx, nz = z + dz;
                        if (nx < 0 || nz < 0 || nx >= size || nz >= size) {
                            continue;
                        }
                        int n = nx + nz * size;
                        if (waterDistance[n] == Integer.MAX_VALUE) {
                            waterDistance[n] = waterDistance[i] + 1;
                            queue[tail++] = n;
                        }
                    }
                }
            }
        }

        static Terrain scan(WorldGenLevel level, Area area, ChunkPos owner) {
            Terrain terrain = new Terrain(area.cells());
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < area.cells(); i++) {
                int x = area.minX() + i % area.size();
                int z = area.minZ() + i / area.size();
                // Neighboring chunks may not have their final heightmaps yet; the worldgen surface is always there.
                boolean own = (x >> 4) == owner.x() && (z >> 4) == owner.z();
                int y = level.getHeight(own ? Heightmap.Types.WORLD_SURFACE : Heightmap.Types.WORLD_SURFACE_WG, x, z)
                        + (own ? -1 : 8);
                int water = NONE;
                boolean blocked = false;
                int floor = level.getMinY() + 1;
                for (; y > floor; y--) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    FluidState fluid = state.getFluidState();
                    if (!fluid.isEmpty()) {
                        if (fluid.is(FluidTags.LAVA)) {
                            blocked = true;
                        } else if (water == NONE) {
                            water = y;
                        }
                        continue;
                    }
                    if (isGround(state)) {
                        break;
                    }
                }
                terrain.ground[i] = y;
                terrain.water[i] = water;
                terrain.blocked[i] = blocked;
            }
            terrain.measureWaterDistance(area.size());
            return terrain;
        }
    }

    private record Candidate(Template template, Direction forward, int x, int z, int rimY, int poolY,
                             boolean connected, boolean drainsLake, double score) {}

    private record Palette(BlockState cap, BlockState base, BlockState top, BlockState soil, BlockState beach,
                           boolean banded, boolean wet, Map<Integer, BlockState> bands) {
        BlockState band(int y) {
            return bands.getOrDefault(y, base);
        }
    }

    private record Face(BlockPos pos, Direction facing) {}

    private record Outlet(BlockPos pos, Direction facing) {}

    private record Plan(Map<BlockPos, BlockState> edits, List<BlockPos> suppliers, List<Outlet> curtain, int rimY,
                        int poolY, int width, Direction forward, BlockPos center, int ribs, boolean joined, String source) {}
}
