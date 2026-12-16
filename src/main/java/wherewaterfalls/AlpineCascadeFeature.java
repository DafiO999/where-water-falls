package wherewaterfalls;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.QuartPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.Fluids;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Plate 01 of the block projections: a snowmelt stream that zig-zags down six ledges, switching side at
 * every ledge and widening from two to five blocks, into a tarn up to five blocks deep. The template is fitted to
 * the natural slope and blended back into it, so the flanks of the valley form a bowl around the cascade.
 */
record AlpineCascadeFeature() implements Feature {
    static final MapCodec<AlpineCascadeFeature> CODEC = MapCodec.unit(new AlpineCascadeFeature());

    /** Footprint half-size. The feature is centered in its chunk, so this stays inside the 3x3 writable area. */
    private static final int R = 22;
    private static final int N = 2 * R + 1;
    /** Tread rows run downstream from the source row to the last ledge above the tarn. */
    private static final int TOP = -21, LAST = 2, TREAD_ROWS = 4, TREADS = 6;
    private static final double LAKE_ROW = 11, LAKE_LENGTH = 8.6, LAKE_HALF_WIDTH = 17;
    private static final int MIN_DROP = 10, MIN_STEP = 1, MAX_STEP = 6;
    private static final int MAX_CUT = 9, MAX_FILL = 3;
    private static final double FILL_COST = 2.5, FILL_COST_LAKE = 0.3, MAX_SCORE = 4.2;
    private static final int NONE = Integer.MIN_VALUE;
    private static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();

    @Override
    public MapCodec<AlpineCascadeFeature> codec() {
        return CODEC;
    }

    // ---------------------------------------------------------------------------------------------- template

    /** Channel cells {side, row} of each tread: the stream switches side at every ledge and widens from 2 to 5. */
    private static final int[][][] CHANNEL = new int[TREADS][][];

    static {
        for (int k = 0; k < TREADS; k++) {
            List<int[]> cells = new ArrayList<>();
            for (int q = 0; q < TREAD_ROWS; q++) {
                int r = TOP + k * TREAD_ROWS + q, p = r - TOP;
                int center = k % 2 == 0 ? q - 2 : 2 - q;
                int width = 2 + (int) Math.round(3.0 * p / (LAST - TOP));
                for (int s = center - (width - 1) / 2; s <= center + width / 2; s++) cells.add(new int[]{s, r});
            }
            CHANNEL[k] = cells.toArray(new int[0][]);
        }
    }

    /** Heights are relative to the tarn surface, indexed [side + R][row + R]. */
    private record Template(int[] tread, int[][] surface, int[][] depth, int[][] wetTop, int[][] rel,
                            int[][] dist, int[][] lakeDist, boolean[][] lake, boolean[][] source) {

        boolean water(int i, int j) {
            return surface[i][j] != NONE;
        }

        int drop() {
            return tread[0];
        }
    }

    /**
     * Builds the template. {@code keep}, when given, marks the cells where the natural ground can hold the tarn;
     * the tarn then follows the terrain instead of needing a dam, and only the part joined to the outlet remains.
     */
    private static Template template(int[] tread, long seed, boolean[][] keep) {
        int[][] surface = new int[N][N], depth = new int[N][N], wetTop = new int[N][N], rel = new int[N][N];
        boolean[][] lake = new boolean[N][N], source = new boolean[N][N], channel = new boolean[N][N];
        for (int[] a : surface) Arrays.fill(a, NONE);
        // A wavy-edged tarn: the outline swells and pinches by up to a fifth of its radius.
        double phase1 = hash(seed, 11, 0) * Math.PI * 2, phase2 = hash(seed, 12, 0) * Math.PI * 2;
        boolean[][] wanted = new boolean[N][N];
        double[][] lakeShape = new double[N][N];
        for (int s = -R; s <= R; s++) {
            for (int r = 3; r <= R; r++) {
                double a = s / LAKE_HALF_WIDTH, b = (r - LAKE_ROW) / LAKE_LENGTH;
                double angle = Math.atan2(b, a);
                double wave = 1 + 0.12 * Math.sin(3 * angle + phase1) + 0.08 * Math.sin(5 * angle + phase2);
                double e = (a * a + b * b) / (wave * wave);
                // The mouth below the last ledge always holds water, whatever the outline does.
                boolean mouth = r <= LAST + 3 && Math.abs(s) <= 4;
                if (e >= 1 && !mouth) continue;
                if (keep != null && !keep[s + R][r + R] && !mouth) continue;
                e = Math.min(e, 0.9);
                wanted[s + R][r + R] = true;
                lakeShape[s + R][r + R] = e;
            }
        }
        // Keep only the water joined to the outlet below the last ledge.
        ArrayDeque<int[]> fill = new ArrayDeque<>();
        for (int s = -4; s <= 4; s++) {
            if (wanted[s + R][3 + R]) {
                lake[s + R][3 + R] = true;
                fill.add(new int[]{s + R, 3 + R});
            }
        }
        while (!fill.isEmpty()) {
            int[] c = fill.poll();
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int a = c[0] + d[0], b = c[1] + d[1];
                if (a < 0 || b < 0 || a >= N || b >= N || !wanted[a][b] || lake[a][b]) continue;
                lake[a][b] = true;
                fill.add(new int[]{a, b});
            }
        }
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < N; j++) {
                if (!lake[i][j]) continue;
                surface[i][j] = 0;
                depth[i][j] = 1 + (int) (4.4 * (1 - lakeShape[i][j]));
            }
        }
        for (int k = 0; k < TREADS; k++) {
            for (int[] c : CHANNEL[k]) {
                int i = c[0] + R, j = c[1] + R;
                channel[i][j] = true;
                source[i][j] = c[1] == TOP;
                surface[i][j] = tread[k];
                depth[i][j] = 1;
            }
        }
        // A ragged water's edge: here and there the stream bites a block further into either bank.
        long edgeSeed = seed ^ 0x2545F4914F6CDD1DL;
        for (int k = 0; k < TREADS; k++) {
            for (int[] c : CHANNEL[k]) {
                if (c[1] == TOP) continue;
                for (int side = -1; side <= 1; side += 2) {
                    int i = c[0] + side + R, j = c[1] + R;
                    if (i < 0 || i >= N || channel[i][j] || lake[i][j] || surface[i][j] != NONE) continue;
                    if (hash(edgeSeed, c[0] + side, c[1]) >= 0.3) continue;
                    surface[i][j] = tread[k];
                    depth[i][j] = 1;
                }
            }
        }
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < N; j++) {
                if (surface[i][j] != NONE && !lake[i][j]) channel[i][j] = true;
            }
        }
        // Falling water fills the gap at a lip wherever the lower cell sits right below the upper tread.
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < N; j++) {
                if (surface[i][j] == NONE) continue;
                wetTop[i][j] = surface[i][j];
                if (j > 0 && channel[i][j - 1]) wetTop[i][j] = Math.max(surface[i][j], surface[i][j - 1]);
            }
        }
        int[][] dist = chebyshev(surface, null), lakeDist = chebyshev(surface, lake), channelDist = chebyshev(surface, channel);
        long wobbleSeed = seed ^ 0x5DEECE66DL;
        for (int s = -R; s <= R; s++) {
            for (int r = -R; r <= R; r++) {
                int i = s + R, j = r + R;
                if (surface[i][j] != NONE) continue;
                // Water only spreads sideways, and not at all off a falling column, so a bank must clear the water
                // it touches face to face. Diagonal cells are free, which turns every lip into a notch, not a wall.
                int bank = NONE;
                for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    int a = i + d[0], b = j + d[1];
                    if (a >= 0 && b >= 0 && a < N && b < N && surface[a][b] != NONE) bank = Math.max(bank, surface[a][b] + 1);
                }
                int shape = Integer.MAX_VALUE;
                if (r <= LAST) {
                    int cd = channelDist[i][j];
                    // Ledge lines away from the stream wobble by a block.
                    int wobble = cd >= 2 ? (int) Math.floor(hash(wobbleSeed, s, r) * 3) - 1 : 0;
                    int k = Math.clamp((r - TOP + wobble) / TREAD_ROWS, 0, TREADS - 1);
                    int behind = Math.max(0, TOP - r);
                    shape = tread[k] + 1 + behind + (Math.max(1, cd) - 1) * 3 / 5;
                }
                if (lakeDist[i][j] < Integer.MAX_VALUE) shape = Math.min(shape, 1 + (lakeDist[i][j] - 1) * 3 / 5);
                rel[i][j] = Math.max(bank, shape);
            }
        }
        return new Template(tread, surface, depth, wetTop, rel, dist, lakeDist, lake, source);
    }

    /** Chebyshev distance to the nearest water cell (of the given kind, if any). */
    private static int[][] chebyshev(int[][] surface, boolean[][] only) {
        int[][] d = new int[N][N];
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < N; j++) {
                boolean seed = only == null ? surface[i][j] != NONE : only[i][j];
                d[i][j] = seed ? 0 : Integer.MAX_VALUE;
                if (seed) queue.add(new int[]{i, j});
            }
        }
        while (!queue.isEmpty()) {
            int[] c = queue.poll();
            for (int di = -1; di <= 1; di++) {
                for (int dj = -1; dj <= 1; dj++) {
                    int a = c[0] + di, b = c[1] + dj;
                    if (a < 0 || b < 0 || a >= N || b >= N || d[a][b] <= d[c[0]][c[1]] + 1) continue;
                    d[a][b] = d[c[0]][c[1]] + 1;
                    queue.add(new int[]{a, b});
                }
            }
        }
        return d;
    }

    // ---------------------------------------------------------------------------------------------- siting

    private record Fit(Direction down, int mirror, Template t, int lakeY, double score) {}

    @Override
    public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
        if (!level.getLevel().dimension().equals(Level.OVERWORLD)) return false;
        ChunkPos chunk = ChunkPos.containing(origin);
        int cx = chunk.getMinBlockX() + 8, cz = chunk.getMinBlockZ() + 8;
        var biome = level.getBiome(new BlockPos(cx, height(level, cx, cz), cz));
        if (!WaterfallBiomes.mountain(biome)) {
            if (!WaterfallBiomes.foothill(biome) || !hasFoothillSlope(level, cx, cz)) return false;
        }

        int[][] ground = new int[N][N];
        for (int dx = -R; dx <= R; dx++) {
            for (int dz = -R; dz <= R; dz++) ground[dx + R][dz + R] = groundAt(level, cx + dx, cz + dz);
        }
        long seed = random.nextLong();
        List<Fit> fits = new ArrayList<>();
        for (Direction down : Direction.Plane.HORIZONTAL) {
            for (int mirror = -1; mirror <= 1; mirror += 2) {
                // The tarn sits in the lower part of the ground below the cascade.
                List<Integer> lakeGround = new ArrayList<>();
                for (int s = -R; s <= R; s++) {
                    for (int r = 3; r <= R; r++) {
                        if (sq(s / LAKE_HALF_WIDTH) + sq((r - LAKE_ROW) / LAKE_LENGTH) >= 1) continue;
                        int g = groundAt(ground, cx, cz, down, mirror, s, r);
                        if (g != NONE) lakeGround.add(g);
                    }
                }
                if (lakeGround.size() < 200) continue;
                lakeGround.sort(null);
                int base = lakeGround.get(lakeGround.size() * 3 / 10);
                for (int lakeY = base - 2; lakeY <= base + 2; lakeY++) {
                    if (lakeY <= level.getSeaLevel() + 2) continue;
                    int[] tread = treads(ground, cx, cz, down, mirror, lakeY);
                    if (tread == null) continue;
                    Template t = template(tread, seed, keepMask(ground, cx, cz, down, mirror, lakeY));
                    Fit fit = fit(t, ground, cx, cz, down, mirror, lakeY);
                    if (fit != null) fits.add(fit);
                }
            }
        }
        fits.sort(Comparator.comparingDouble(Fit::score));
        fits.removeIf(f -> f.score > MAX_SCORE);
        List<BoundingBox> reserved = new ArrayList<>(SculptedFallFeature.protectedAreas(level, chunk, 1));
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) reserved.addAll(WaterfallEffects.footprints(level.getChunk(chunk.x() + dx, chunk.z() + dz)));
        }
        for (int i = 0; i < Math.min(4, fits.size()); i++) {
            if (new Builder(level, fits.get(i), ground, cx, cz, seed).build(reserved)) return WaterfallSpacing.claim(level, chunk);
        }
        return false;
    }

    private static boolean hasFoothillSlope(WorldGenLevel level, int cx, int cz) {
        // Sample actual ground under the canopy before evaluating the full, more expensive terrain fit.
        int west = groundAt(level, cx - 18, cz);
        int east = groundAt(level, cx + 18, cz);
        if (west != NONE && east != NONE && Math.abs(west - east) >= MIN_DROP) return true;
        int north = groundAt(level, cx, cz - 18);
        int south = groundAt(level, cx, cz + 18);
        return north != NONE && south != NONE && Math.abs(north - south) >= MIN_DROP;
    }

    /** Water only where the natural ground reaches the tarn level, give or take a block, so no dam is built. */
    private static boolean[][] keepMask(int[][] ground, int cx, int cz, Direction down, int mirror, int lakeY) {
        boolean[][] keep = new boolean[N][N];
        for (int s = -R; s <= R; s++) {
            for (int r = -R; r <= R; r++) {
                int g = groundAt(ground, cx, cz, down, mirror, s, r);
                keep[s + R][r + R] = g != NONE && g >= lakeY - 1 && lowest(ground, cx, cz, down, mirror, s, r) >= lakeY - 2;
            }
        }
        return keep;
    }

    /** Lowest ground within two blocks, so the tarn keeps clear of steep drops and its banks need little fill. */
    private static int lowest(int[][] ground, int cx, int cz, Direction down, int mirror, int s, int r) {
        int low = Integer.MAX_VALUE;
        for (int a = Math.max(-R, s - 2); a <= Math.min(R, s + 2); a++) {
            for (int b = Math.max(-R, r - 2); b <= Math.min(R, r + 2); b++) {
                int g = groundAt(ground, cx, cz, down, mirror, a, b);
                low = Math.min(low, g == NONE ? Integer.MIN_VALUE : g);
            }
        }
        return low;
    }

    private static int groundAt(int[][] ground, int cx, int cz, Direction down, int mirror, int s, int r) {
        BlockPos col = column(cx, cz, down, mirror, s, r);
        return ground[col.getX() - cx + R][col.getZ() - cz + R];
    }

    /**
     * Ledge heights that follow the real slope: each tread sits a block below the low end of the ground it
     * crosses, so the stream runs in a shallow bed instead of on a built-up wall. Drops stay between 2 and 6
     * blocks, and a site needs at least 10 blocks of fall in total.
     */
    private static int[] treads(int[][] ground, int cx, int cz, Direction down, int mirror, int lakeY) {
        int[] natural = new int[TREADS];
        for (int k = 0; k < TREADS; k++) {
            int[] values = new int[CHANNEL[k].length];
            for (int n = 0; n < values.length; n++) {
                int g = groundAt(ground, cx, cz, down, mirror, CHANNEL[k][n][0], CHANNEL[k][n][1]);
                if (g == NONE) return null;
                values[n] = g - lakeY;
            }
            Arrays.sort(values);
            natural[k] = values[values.length / 5] - 1;
        }
        int[] tread = new int[TREADS];
        tread[TREADS - 1] = Math.clamp(natural[TREADS - 1], MIN_STEP, MAX_STEP);
        for (int k = TREADS - 2; k >= 0; k--) {
            tread[k] = Math.clamp(natural[k], tread[k + 1] + MIN_STEP, tread[k + 1] + MAX_STEP);
        }
        return tread[0] >= MIN_DROP ? tread : null;
    }

    private static Fit fit(Template t, int[][] ground, int cx, int cz, Direction down, int mirror, int lakeY) {
        // v = how far the natural ground stands above the template. Cutting into the hill reads as erosion;
        // building up reads as a pasted tower, so fill costs more and is capped at the stream and its banks.
        int[] values = new int[N * N];
        boolean[] lake = new boolean[N * N], core = new boolean[N * N];
        int n = 0;
        for (int s = -R; s <= R; s++) {
            for (int r = -R; r <= R; r++) {
                int i = s + R, j = r + R;
                if (t.dist[i][j] > 4) continue;
                BlockPos col = column(cx, cz, down, mirror, s, r);
                int g = ground[col.getX() - cx + R][col.getZ() - cz + R];
                if (g == NONE) return null;
                values[n] = g - (t.water(i, j) ? t.surface[i][j] : t.rel[i][j]);
                // The tarn is later trimmed to the ground that can hold it, so low ground there costs little.
                lake[n] = t.lake[i][j];
                core[n] = t.dist[i][j] <= 1 && !t.lake[i][j];
                n++;
            }
        }
        double cost = 0;
        for (int k = 0; k < n; k++) {
            int v = values[k] - lakeY;
            cost += v >= 0 ? v : -v * (lake[k] ? FILL_COST_LAKE : FILL_COST);
        }
        double score = cost / n;
        for (int k = 0; k < n; k++) {
            int v = values[k] - lakeY;
            if (core[k] && (v > MAX_CUT || -v > MAX_FILL)) score += 100;
        }
        return new Fit(down, mirror, t, lakeY, score);
    }

    private static BlockPos column(int cx, int cz, Direction down, int mirror, int side, int row) {
        Direction across = down.getClockWise();
        return new BlockPos(cx, 0, cz).relative(down, row).relative(across, mirror * side);
    }

    private static int height(WorldGenLevel level, int x, int z) {
        return level.getHeight(level instanceof Level ? Heightmap.Types.WORLD_SURFACE : Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
    }

    /** Top of the natural ground under trees and snow, or NONE where water, ice or a built block is on top. */
    private static int groundAt(WorldGenLevel level, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, height(level, x, z), z);
        for (; pos.getY() > level.getMinY(); pos.move(Direction.DOWN)) {
            BlockState state = level.getBlockState(pos);
            if (isGround(state)) return pos.getY();
            if (!state.getFluidState().isEmpty() || state.is(Blocks.ICE) || state.is(Blocks.BLUE_ICE)) return NONE;
            if (!(state.isAir() || state.is(BlockTags.LOGS) || SculptedFallFeature.isVegetation(state) || state.is(Blocks.POWDER_SNOW))) return NONE;
        }
        return NONE;
    }

    private static boolean isSoil(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM);
    }

    private static boolean isGround(BlockState state) {
        return SpringWaterfallFeature.isTerrain(state) || isSoil(state) || state.is(Blocks.COAL_ORE) || state.is(BlockTags.IRON_ORES)
                || state.is(Blocks.EMERALD_ORE) || state.is(BlockTags.COPPER_ORES);
    }

    // ---------------------------------------------------------------------------------------------- building

    private static final class Builder {
        private final WorldGenLevel level;
        private final Fit fit;
        private final Template t;
        private final int[][] ground;
        private final int cx, cz;
        private final long seed;
        private final Map<BlockPos, BlockState> edits = new HashMap<>();
        private final List<BlockPos> ticks = new ArrayList<>();
        private final int[][] top = new int[N][N];
        /** The natural surface block and whatever lay on it (snow, grass, air) before any edit. */
        private final BlockState[][] natural = new BlockState[N][N], cover = new BlockState[N][N];
        private final boolean[][] edited = new boolean[N][N];
        /** The rock under each column, so cuts and ledges show the stone this hillside is made of. */
        private final BlockState[][] deep = new BlockState[N][N];
        private boolean failed;

        Builder(WorldGenLevel level, Fit fit, int[][] ground, int cx, int cz, long seed) {
            this.level = level;
            this.fit = fit;
            this.t = fit.t;
            this.ground = ground;
            this.cx = cx;
            this.cz = cz;
            this.seed = seed;
        }

        /**
         * Ragged banks: a block up or down here and there, and the odd rock nub left standing where the stream cut
         * into the hill. The bank right beside the water only ever rises, so it still holds the water in.
         */
        private int jag(int s, int r, int dist, int cut) {
            double h = hash(seed + 7, s, r);
            if (dist <= 1) return cut > 0 && h < 0.35 ? 1 : 0;
            // Big steps come in staggered 2x2 clumps so they read as crags and notches, not lone pillars.
            double clump = hash(seed + 8, Math.floorDiv(s + (Math.floorMod(r, 4) < 2 ? 0 : 1), 2), Math.floorDiv(r, 2));
            int big = cut >= 3 && dist <= 4 ? (clump < 0.25 ? -2 : clump > 0.82 ? 2 : 0) : cut > 1 && clump > 0.9 ? 2 : 0;
            int small = h < 0.2 ? -1 : h > 0.8 ? 1 : 0;
            int bed = cut >= 3 ? (int) Math.round(1.6 * TerrainBlend.bedding(seed, s, r, cut)) : 0;
            return Math.min(Math.clamp(big + small + bed, -3, 3), Math.max(cut, 1));
        }

        private BlockState get(BlockPos pos) {
            BlockState edited = edits.get(pos);
            return edited != null ? edited : level.getBlockState(pos);
        }

        private boolean writable(BlockPos pos) {
            return Math.abs(pos.getX() - cx) <= R + 1 && Math.abs(pos.getZ() - cz) <= R + 1
                    && pos.getY() > level.getMinY() && pos.getY() < level.getMaxY();
        }

        /** The 3x3 chunks around the feature's own chunk, the only ones worldgen lets it read. */
        private boolean readable(BlockPos pos) {
            return pos.getX() >= cx - 24 && pos.getX() <= cx + 23 && pos.getZ() >= cz - 24 && pos.getZ() <= cz + 23;
        }

        private void set(BlockPos pos, BlockState state) {
            if (!writable(pos)) {
                failed = true;
                return;
            }
            edits.put(pos.immutable(), state);
        }

        boolean build(List<BoundingBox> reserved) {
            int lakeY = fit.lakeY;
            // Offset from the natural ground: exact at the water and its banks, fading out with distance and
            // toward the footprint edge, then blurred so the hillside eases into the cut instead of stepping.
            double[][] offset = new double[N][N];
            boolean[][] fixed = new boolean[N][N];
            double[][] fade = new double[N][N];
            int[][] g = new int[N][N];
            for (int s = -R; s <= R; s++) {
                for (int r = -R; r <= R; r++) {
                    int i = s + R, j = r + R;
                    BlockPos col = column(cx, cz, fit.down, fit.mirror, s, r);
                    g[i][j] = ground[col.getX() - cx + R][col.getZ() - cz + R];
                    int dist = t.dist[i][j];
                    if (g[i][j] == NONE) {
                        if (dist <= 12) return false;
                        fixed[i][j] = true;
                        continue;
                    }
                    int template = lakeY + (t.water(i, j) ? t.surface[i][j] : t.rel[i][j]);
                    int cross = R - Math.abs(s), along = R - Math.abs(r);
                    double margin = TerrainBlend.rounded(seed, s, r, cross / 6.0, along / 6.0);
                    double w = t.water(i, j) || dist <= 1 ? 0
                            : 1 - Math.min(TerrainBlend.falloff(seed, s, r, (11 - dist) / 10.0), margin);
                    offset[i][j] = (template - g[i][j]) * (1 - w);
                    fade[i][j] = w;
                    fixed[i][j] = t.water(i, j) || dist <= 1 || margin == 0;
                }
            }
            for (int pass = 0; pass < 3; pass++) {
                double[][] next = new double[N][N];
                for (int i = 0; i < N; i++) {
                    for (int j = 0; j < N; j++) {
                        if (fixed[i][j]) {
                            next[i][j] = offset[i][j];
                            continue;
                        }
                        double sum = 0;
                        int n = 0;
                        for (int a = Math.max(0, i - 1); a <= Math.min(N - 1, i + 1); a++) {
                            for (int b = Math.max(0, j - 1); b <= Math.min(N - 1, j + 1); b++) {
                                if (g[a][b] == NONE) continue;
                                sum += offset[a][b];
                                n++;
                            }
                        }
                        next[i][j] = sum / n;
                    }
                }
                offset = next;
            }
            for (int s = -R; s <= R && !failed; s++) {
                for (int r = -R; r <= R && !failed; r++) {
                    int i = s + R, j = r + R;
                    if (g[i][j] == NONE) {
                        top[i][j] = NONE;
                        continue;
                    }
                    boolean water = t.water(i, j);
                    int dist = t.dist[i][j];
                    int target = water ? lakeY + t.surface[i][j] : g[i][j] + (int) Math.round(offset[i][j]);
                    BlockPos col = column(cx, cz, fit.down, fit.mirror, s, r);
                    natural[i][j] = level.getBlockState(col.atY(g[i][j]));
                    cover[i][j] = level.getBlockState(col.atY(g[i][j] + 1));
                    deep[i][j] = deepRock(col, g[i][j]);
                    top[i][j] = water ? NONE : target;
                    int cut = g[i][j] - target;
                    if ((water || dist <= 1) && (cut > MAX_CUT || -cut > (t.lake[i][j] ? MAX_CUT : MAX_FILL))) failed = true;
                    if (!water) {
                        target += (int) Math.round(jag(s, r, dist, cut) * (1 - fade[i][j]));
                        top[i][j] = target;
                    }
                    if (!water && dist > 2 && target == g[i][j]) continue;
                    edited[i][j] = true;
                    buildColumn(col, s, r, g[i][j], target, water);
                }
            }
            if (failed || edits.isEmpty()) return false;
            dress();
            if (failed) return false;
            BoundingBox bounds = BoundingBox.encapsulatingPositions(edits.keySet()).orElseThrow();
            if (reserved.stream().anyMatch(bounds.inflatedBy(1)::intersects)
                    || !edits.keySet().stream().allMatch(level::ensureCanWrite)) return false;
            edits.forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS));
            WaterfallCanopy.record(level, edits);
            // A tick only runs for the fluid type it was scheduled with, so flowing water needs FLOWING_WATER.
            // Without these ticks the placed stream never recomputes its levels and looks frozen in place.
            ticks.forEach(pos -> level.scheduleTick(pos, edits.get(pos).getFluidState().getType(), 0));
            for (int x = bounds.minX() >> 4; x <= bounds.maxX() >> 4; x++) {
                for (int z = bounds.minZ() >> 4; z <= bounds.maxZ() >> 4; z++) {
                    WaterfallEffects.addFootprint(level.getChunk(x, z), bounds);
                }
            }
            if (Boolean.getBoolean("wherewaterfalls.logPlacements")) {
                LogUtils.getLogger().info("Generated alpine cascade facing {} at {} (drop {}, fit {})", fit.down,
                        column(cx, cz, fit.down, fit.mirror, 0, (int) LAKE_ROW).atY(lakeY).toShortString(), t.drop(),
                        String.format("%.2f", fit.score));
            }
            return true;
        }

        private void buildColumn(BlockPos col, int s, int r, int g, int target, boolean water) {
            int i = s + R, j = r + R;
            int dist = t.dist[i][j];
            int floor = water ? target - t.depth[i][j] : target;
            int seal = water ? 2 : dist <= 2 ? 3 : 0;
            int bottom = Math.min(g, floor - seal);
            int wetTop = water ? fit.lakeY + t.wetTop[i][j] : target;
            int clearTop = Math.max(Math.max(g, target), wetTop) + 2;
            boolean lake = t.lake[i][j];
            double bed = hash(seed, s, r);
            BlockState topState = water ? (bed < (lake ? 0.6 : 0.35) ? Blocks.GRAVEL.defaultBlockState() : deep[i][j])
                    : topMaterial(s, r, g, target);
            for (int y = bottom; y <= clearTop && !failed; y++) {
                BlockPos pos = col.atY(y);
                BlockState old = get(pos);
                BlockState state;
                if (y <= floor) {
                    state = y == floor ? topState : under(i, j, y, floor, topState);
                } else if (water && y <= target) {
                    state = lake || t.source[i][j] ? Blocks.WATER.defaultBlockState() : SpringWaterfallFeature.flowingWater(7);
                } else if (water && y <= wetTop) {
                    state = FALLING;
                } else if (water && t.source[i][j] && y == target + 1 && freezing(col.atY(y))) {
                    // Where exposed water freezes, the spring rises from under the bank so it stays open.
                    state = natural(i, j, s, r, y);
                } else if (y > g && old.is(BlockTags.LEAVES)) {
                    continue; // canopy of a tree standing outside this column
                } else {
                    state = Blocks.AIR.defaultBlockState();
                }
                if (old.is(BlockTags.LOGS)) {
                    if (!removeTree(pos)) failed = true;
                    old = get(pos);
                } else if (!old.getFluidState().isEmpty() && !edits.containsKey(pos)) {
                    failed = true;
                } else if (!(old.isAir() || isGround(old) || SculptedFallFeature.isVegetation(old)
                        || old.is(Blocks.POWDER_SNOW) || edits.containsKey(pos))) {
                    failed = true;
                }
                if (!old.equals(state)) set(pos, state);
            }
            if (water && !lake) {
                for (int y = target; y <= wetTop; y++) {
                    BlockState placed = edits.get(col.atY(y));
                    if (placed != null && !placed.getFluidState().isEmpty()) ticks.add(col.atY(y));
                }
            }
        }

        /**
         * Every surface keeps the block the slope had, so grass, snow, gravel or stone run on unbroken to the
         * water's edge. Only the tarn shore gets some gravel.
         */
        private BlockState topMaterial(int s, int r, int g, int target) {
            int i = s + R, j = r + R;
            if (t.lakeDist[i][j] == 1 && hash(seed + 1, s, r) < 0.5) return Blocks.GRAVEL.defaultBlockState();
            return natural(i, j, s, r, target);
        }

        private BlockState deepRock(BlockPos col, int g) {
            for (int y = g; y > g - 12 && y > level.getMinY(); y--) {
                BlockState state = level.getBlockState(col.atY(y));
                if (state.is(BlockTags.BASE_STONE_OVERWORLD)) return state;
            }
            return Blocks.STONE.defaultBlockState();
        }

        private boolean freezing(BlockPos pos) {
            return level.getBiome(pos).value().coldEnoughToSnow(pos, level.getSeaLevel());
        }

        private BlockState natural(int i, int j, int s, int r, int y) {
            BlockState state = natural[i][j];
            if (isSoil(state) || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.GRAVEL) || state.is(Blocks.CALCITE)
                    || state.is(BlockTags.BASE_STONE_OVERWORLD)) {
                return state.hasProperty(BlockStateProperties.SNOWY) ? state.setValue(BlockStateProperties.SNOWY, false) : state;
            }
            return deep[i][j];
        }

        /** Soil and snow keep their natural depth over the hillside's own rock. */
        private BlockState under(int i, int j, int y, int floor, BlockState top) {
            if (isSoil(top) && y >= floor - 3) return Blocks.DIRT.defaultBlockState();
            if (top.is(Blocks.SNOW_BLOCK) && y >= floor - 1) return Blocks.SNOW_BLOCK.defaultBlockState();
            return deep[i][j];
        }

        /** Snow on the high shoulders, boulders around the tarn and spruce on the grassy flank. */
        private void dress() {
            for (int s = -R; s <= R; s++) {
                for (int r = -R; r <= R; r++) {
                    int i = s + R, j = r + R;
                    if (t.water(i, j) || top[i][j] == NONE || !edited[i][j]) continue;
                    BlockPos col = column(cx, cz, fit.down, fit.mirror, s, r);
                    BlockPos above = col.atY(top[i][j] + 1);
                    BlockState surface = get(col.atY(top[i][j]));
                    if (!get(above).isAir() || !surface.isSolidRender()) continue;
                    int height = top[i][j] - fit.lakeY, dist = t.dist[i][j];
                    double h = hash(seed + 3, s, r);
                    boolean grass = surface.is(Blocks.GRASS_BLOCK);
                    // Snow returns wherever it lay before, and settles on the high shoulders of cold slopes.
                    boolean snowed = cover[i][j].is(Blocks.SNOW);
                    // Sample the terrain biome without asking for neighbouring chunks at the edge of the region.
                    var biome = level.getUncachedNoiseBiome(QuartPos.fromBlock(above.getX()),
                            QuartPos.fromBlock(above.getY()), QuartPos.fromBlock(above.getZ()));
                    boolean cold = biome.value().coldEnoughToSnow(above, level.getSeaLevel());
                    if (dist >= 2 && (snowed || cold && height >= 17 && h < 0.6)) {
                        set(above, snowed ? cover[i][j] : Blocks.SNOW.defaultBlockState());
                        if (surface.hasProperty(BlockStateProperties.SNOWY)) {
                            set(col.atY(top[i][j]), surface.setValue(BlockStateProperties.SNOWY, true));
                        }
                    } else if (t.lakeDist[i][j] <= 2 && t.lakeDist[i][j] <= dist && h < 0.08) {
                        set(above, h < 0.03 && !cold ? Blocks.MOSSY_COBBLESTONE.defaultBlockState() : deep[i][j]);
                        if (hash(seed + 4, s, r) < 0.4) set(above.above(), deep[i][j]);
                    } else if (grass && s <= -5 && dist >= 4 && height >= 2 && height <= 15
                            && Math.abs(s) <= R - 3 && Math.abs(r) <= R - 3 && h > 0.93) {
                        spruce(above, 6 + (int) (hash(seed + 5, s, r) * 4));
                    }
                }
            }
            // A few boulders stand in the shallows.
            for (int s = -R; s <= R; s++) {
                for (int r = -R; r <= R; r++) {
                    int i = s + R, j = r + R;
                    if (!t.lake[i][j] || t.depth[i][j] > 2 || hash(seed + 6, s, r) > 0.04 || deep[i][j] == null) continue;
                    set(column(cx, cz, fit.down, fit.mirror, s, r).atY(fit.lakeY), deep[i][j]);
                }
            }
        }

        private void spruce(BlockPos base, int h) {
            Map<BlockPos, BlockState> tree = new HashMap<>();
            for (int k = 0; k < h; k++) tree.put(base.above(k), Blocks.SPRUCE_LOG.defaultBlockState());
            for (int k = 2; k <= h; k++) {
                int radius = k == h ? 1 : (h - k) % 2 == 0 ? 1 : Math.min(2, 1 + (h - k) / 3);
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        int d = Math.abs(dx) + Math.abs(dz);
                        if (d == 0 || d > radius + (radius == 2 ? 1 : 0)) continue;
                        tree.put(base.offset(dx, k, dz), leaves(d));
                    }
                }
            }
            tree.put(base.above(h), leaves(1));
            tree.put(base.above(h + 1), leaves(2));
            for (BlockPos pos : tree.keySet()) {
                if (!get(pos).isAir() || !writable(pos)) return;
            }
            tree.forEach(this::set);
        }

        private static BlockState leaves(int distance) {
            return Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(LeavesBlock.DISTANCE, distance);
        }

        /** Fells a tree in the way, with the leaves no other trunk holds up. */
        private boolean removeTree(BlockPos start) {
            Set<BlockPos> logs = new HashSet<>();
            ArrayDeque<BlockPos> queue = new ArrayDeque<>();
            logs.add(start.immutable());
            queue.add(start.immutable());
            while (!queue.isEmpty()) {
                BlockPos pos = queue.poll();
                for (BlockPos next : BlockPos.betweenClosed(pos.offset(-1, -1, -1), pos.offset(1, 1, 1))) {
                    if (logs.contains(next)) continue;
                    // A trunk at the edge may continue into chunks this feature must not read, so leave the tree.
                    if (!readable(next)) return false;
                    if (!get(next).is(BlockTags.LOGS)) continue;
                    if (!writable(next) || logs.size() >= 300) return false;
                    logs.add(next.immutable());
                    queue.add(next.immutable());
                }
            }
            for (BlockPos log : logs) set(log, Blocks.AIR.defaultBlockState());
            for (BlockPos log : logs) {
                for (BlockPos leaf : BlockPos.betweenClosed(log.offset(-3, -1, -3), log.offset(3, 3, 3))) {
                    if (writable(leaf) && get(leaf).is(BlockTags.LEAVES) && !nearLog(leaf)) set(leaf.immutable(), Blocks.AIR.defaultBlockState());
                }
            }
            return true;
        }

        private boolean nearLog(BlockPos leaf) {
            for (BlockPos pos : BlockPos.betweenClosed(leaf.offset(-2, -2, -2), leaf.offset(2, 2, 2))) {
                if (writable(pos) && get(pos).is(BlockTags.LOGS)) return true;
            }
            return false;
        }
    }

    // ---------------------------------------------------------------------------------------------- math

    private static double sq(double v) {
        return v * v;
    }

    private static double smooth(double v) {
        double x = v < 0 ? 0 : Math.min(v, 1);
        return x * x * (3 - 2 * x);
    }

    private static double hash(long seed, long a, long b) {
        long h = seed * 0x9E3779B97F4A7C15L + a * 0xC2B2AE3D27D4EB4FL + b * 0x165667B19E3779F9L;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return (h >>> 11) * 0x1.0p-53;
    }
}
