package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.Heightmap;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * The falls of dry country: red canyons in the badlands and oases in the deserts. The courses are planned as anywhere
 * else. This gives each one a {@link Look} of its own, drawn from the seed: rock in broad level layers, walls hollowed
 * out in rounded sweeps, an alcove around a fall where the land stands high enough for its roof, beaches, fallen
 * blocks in the shallows, and green that keeps to the water.
 *
 * <p>Nothing here opens ground that holds water, and only the top block of a bank is ever loose sand, over rock.
 */
final class DesertFalls {
    private static final long LOOK_SALT = 0x4465736572744C6BL;
    private static final long LAYER_SALT = 0x4465736572744C79L;
    private static final long HOLLOW_SALT = 0x446573657274486FL;
    private static final long BEACH_SALT = 0x4465736572744265L;
    private static final long GREEN_SALT = 0x4465736572744772L;
    private static final long PLANT_SALT = 0x446573657274506CL;
    private static final long TREE_SALT = 0x4465736572745472L;
    private static final long FALLEN_SALT = 0x446573657274466CL;
    private static final long LIP_SALT = 0x4465736572744C70L;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** How far below the lowest water beside it a column is dressed. */
    private static final int BELOW = 3;
    /** The thinnest roof left over a hollow. */
    private static final int ROOF = 3;
    /** How far around a fall its alcove and its beach reach. */
    private static final double AROUND = 15;
    /** The lowest fall that gets an alcove, and how far up the course from it the walls begin. */
    private static final int ALCOVE = 8;
    private static final int WALLS = 5;

    private DesertFalls() {}

    /** Whether a theme is one of those made here. */
    static boolean dresses(WatercourseTheme theme) {
        return theme == WatercourseTheme.SANDSTONE || theme == WatercourseTheme.OASIS;
    }

    // --- the look of a course ---

    /** Layers of canyon rock, from the lowest up; null where the land's own bands show. */
    private static final Block[][] CANYON = {
            {Blocks.RED_SANDSTONE, Blocks.RED_SANDSTONE, Blocks.TERRACOTTA, Blocks.RED_SANDSTONE,
                    Blocks.SMOOTH_RED_SANDSTONE, Blocks.TERRACOTTA},
            {Blocks.TERRACOTTA, Blocks.TERRACOTTA, Blocks.RED_SANDSTONE, Blocks.TERRACOTTA,
                    Blocks.DYED_TERRACOTTA.orange(), Blocks.TERRACOTTA},
            {Blocks.DYED_TERRACOTTA.orange(), Blocks.SMOOTH_RED_SANDSTONE, Blocks.DYED_TERRACOTTA.orange(),
                    Blocks.TERRACOTTA, Blocks.DYED_TERRACOTTA.orange()},
            {null, Blocks.RED_SANDSTONE, null, null, Blocks.TERRACOTTA, null, Blocks.RED_SANDSTONE},
            {Blocks.TERRACOTTA, Blocks.DYED_TERRACOTTA.red(), Blocks.TERRACOTTA, Blocks.TERRACOTTA,
                    Blocks.RED_SANDSTONE, Blocks.DYED_TERRACOTTA.brown()}};
    /** Thin pale seams between some of those layers; null for none. */
    private static final Block[] CANYON_SEAMS = {Blocks.DYED_TERRACOTTA.white(), Blocks.DYED_TERRACOTTA.yellow(),
            Blocks.DYED_TERRACOTTA.white(), null, null};

    private static final Block[][] DESERT = {
            {Blocks.SANDSTONE, Blocks.SMOOTH_SANDSTONE, Blocks.SANDSTONE, Blocks.SANDSTONE, Blocks.SMOOTH_SANDSTONE},
            {Blocks.SMOOTH_SANDSTONE, Blocks.SMOOTH_SANDSTONE, Blocks.SANDSTONE, Blocks.SMOOTH_SANDSTONE},
            {Blocks.SANDSTONE, Blocks.SMOOTH_SANDSTONE}};
    private static final Block[] DESERT_SEAMS = {Blocks.DYED_TERRACOTTA.white(), null, null};

    /** The kinds of small trees; each course grows one or two of them. */
    private enum Wood {
        // Azalea leaves stay a fresh green, where oak leaves take on the dull green of dry country.
        COTTONWOOD(Blocks.OAK_LOG, Blocks.AZALEA_LEAVES), BIRCH(Blocks.BIRCH_LOG, Blocks.BIRCH_LEAVES),
        ACACIA(Blocks.ACACIA_LOG, Blocks.ACACIA_LEAVES), PALM(Blocks.JUNGLE_LOG, Blocks.JUNGLE_LEAVES);

        private final Block log;
        private final Block leaves;

        Wood(Block log, Block leaves) {
            this.log = log;
            this.leaves = leaves;
        }
    }

    private static final Block[][] FLOWERS = {{Blocks.POPPY, Blocks.DANDELION}, {Blocks.CORNFLOWER, Blocks.DANDELION},
            {Blocks.OXEYE_DAISY, Blocks.POPPY}, {Blocks.AZURE_BLUET, Blocks.ALLIUM}};

    /**
     * How one course wears its theme.
     *
     * @param layers the rock, layer by layer from below, over and over
     * @param seam   a single row of other rock under some of the layers, or null
     * @param thick  how thick a layer is
     * @param fold   how far the layers rise and dip across the land; little, so they read as level
     * @param shift  which layer the course begins with
     * @param reach  how far from the water the course's rock takes the place of the land's own bands
     * @param hollow how deep walls and alcoves are hollowed out, from 0 for not at all to about 1
     * @param beach  how wide its beaches are, in blocks
     * @param green  how much grows on its shores, from about -0.2 to 0.6
     * @param woods  the trees on them
     * @param flower the flowers among the grass
     */
    private record Look(Block[] layers, Block seam, double thick, double fold, int shift, double reach, double hollow,
                        double beach, double green, Wood[] woods, Block[] flower) {}

    private static Look look(long seed, Column column) {
        boolean oasis = column.theme() == WatercourseTheme.OASIS;
        long course = column.course();
        var random = new SplittableRandom(WatercoursePlanner.mix(seed ^ LOOK_SALT, (int) (course >> 32), (int) course)
                + (oasis ? 1 : 0));
        Block[][] mixes = oasis ? DESERT : CANYON;
        Block[] seams = oasis ? DESERT_SEAMS : CANYON_SEAMS;
        Wood first = oasis ? Wood.values()[random.nextInt(4)] : random.nextBoolean() ? Wood.ACACIA : Wood.COTTONWOOD;
        Wood second = oasis && random.nextInt(3) == 0 ? Wood.values()[random.nextInt(4)] : first;
        return new Look(mixes[random.nextInt(mixes.length)], seams[random.nextInt(seams.length)],
                2.6 + 2.8 * random.nextDouble(), 0.6 + 1.6 * random.nextDouble(), random.nextInt(64),
                3 + 6 * random.nextDouble(), random.nextInt(5) == 0 ? 0 : 0.45 + 0.6 * random.nextDouble(),
                oasis ? 2 + 3.5 * random.nextDouble() : 0.5 + 2 * random.nextDouble(),
                -0.15 + 0.7 * random.nextDouble(), new Wood[]{first, second},
                FLOWERS[random.nextInt(FLOWERS.length)]);
    }

    private static double noise(long seed, double size, int x, int z) {
        return WatercourseBanks.noise(seed, x / size, z / size);
    }

    /** The rock of a course at a height, where {@code natural} is what the land has there. */
    private static BlockState rock(Look look, long seed, int x, int y, int z, BlockState natural) {
        double height = y + look.fold * noise(seed ^ LAYER_SALT, 27, x, z) + 0.45 * noise(seed ^ LAYER_SALT + 1, 6, x, z);
        double at = height / look.thick + look.shift;
        int layer = (int) Math.floor(at);
        if (look.seam != null && (at - layer) * look.thick < 1 && (WatercoursePlanner.mix(LAYER_SALT, layer, look.shift) & 3) == 0) {
            return look.seam.defaultBlockState();
        }
        Block block = look.layers[Math.floorMod(layer, look.layers.length)];
        if (block != null) return block.defaultBlockState();
        return natural.is(BlockTags.TERRACOTTA) || natural.is(Blocks.RED_SANDSTONE) ? natural
                : Blocks.TERRACOTTA.defaultBlockState();
    }

    /** The rock of a column's course in place of the gray stone from deep below. */
    static BlockState rock(long seed, Column column, int x, int y, int z, BlockState natural) {
        return rock(look(seed, column), seed, x, y, z, natural);
    }

    /** The same for a wall without a course. */
    static BlockState wall(long seed, Column column, int x, int y, int z, BlockState natural) {
        return rock(look(seed, column), seed, x, y, z, natural);
    }

    /** Ground a course's rock may take the place of: never ore, and nothing built. */
    private static boolean plain(BlockState state) {
        return Waterscape.isBandable(state) || Waterscape.isSoil(state) || state.is(BlockTags.SAND)
                || state.is(BlockTags.TERRACOTTA) || state.is(Blocks.SANDSTONE) || state.is(Blocks.RED_SANDSTONE)
                || state.is(Blocks.GRAVEL);
    }

    private static BlockState sand(WatercourseTheme theme) {
        return (theme == WatercourseTheme.OASIS ? Blocks.SAND : Blocks.RED_SAND).defaultBlockState();
    }

    // --- the shape of the course ---

    /** Low drops in a canyon pour over broad lips. Keeps the draws of every other step as they were. */
    static List<Step> broaden(List<Step> steps, WatercourseTheme[] themes, float[] half, boolean river, long seed) {
        List<Step> broad = new ArrayList<>(steps.size());
        for (Step step : steps) {
            boolean low = themes[step.index()] == WatercourseTheme.SANDSTONE && step.drop() >= 3 && step.drop() <= 7
                    && (step.style() == Style.CASCADE || step.style() == Style.CURTAIN);
            double roll = low ? share(seed ^ LIP_SALT, step.line(), (int) step.center()) : 1;
            broad.add(roll > 0.75 ? step : step.with(Style.CURTAIN, Math.max(step.lip(), Math.min(
                    Step.curtainCap(river) + 1, half[step.index()] + 2 + 4 * (float) roll)), 0, step.recess()));
        }
        return broad;
    }

    /** Rounds the pool below a fall in the desert into a basin, and lets the rock around it stand as walls. */
    static void basin(WatercourseTheme theme, Step step, float[] half, boolean[] slot, int next, boolean river) {
        if (theme != WatercourseTheme.OASIS || step.drop() < 5) return;
        double radius = Math.clamp(step.lip() + 1.5 + step.drop() * 0.12, 4.5, river ? 12 : 8);
        int end = Math.min(Math.min(half.length - WatercourseShape.END_WINDOW, next - 3), step.index() + (int) (2 * radius));
        for (int i = step.index(); i < end; i++) {
            double off = (i - step.index() + 1 - radius) / radius;
            half[i] = Math.max(half[i], (float) (radius * Math.sqrt(Math.max(0, 1 - off * off))));
        }
        // An alcove needs a roof, so the land isn't sloped back here as beside other falls.
        if (step.drop() < ALCOVE) return;
        for (int i = Math.max(0, step.index() - WALLS); i < Math.min(end, step.index() + (int) (1.7 * radius)); i++) slot[i] = true;
    }

    /** Low falls in a canyon are always parted by rock, on which tufts grow. */
    static FallRelief.Taste taste(WatercourseTheme theme, Step step, FallRelief.Taste taste) {
        return theme == WatercourseTheme.SANDSTONE && step.drop() <= 9
                ? new FallRelief.Taste(taste.ledges(), taste.notch(), 1, taste.foot()) : taste;
    }

    /** Half width below which a stream has no room for fallen blocks. */
    private static final double ROOMY = 2.6;

    /**
     * Lays fallen blocks in the shallows: turns a water column into rock where a few of them lie together, away from
     * the middle of the stream and from every step. Only the unguarded columns around it decide.
     */
    static Column fallen(List<WatercourseShape> shapes, Column[][] raw, int rx, int rz, Column column, int x, int z,
                         long seed) {
        if (!dresses(column.theme()) || column.kind() != Kind.WATER || column.recessed() || column.shaft()
                || column.level() - column.bed() > 3 || noise(seed ^ FALLEN_SALT, 2.3, x, z) < 0.42
                || noise(seed ^ FALLEN_SALT + 1, 12, x, z) < 0.05) {
            return column;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Column beside = raw[rx + dx][rz + dz];
                if (beside.kind() == Kind.OUTLET || beside.level() != column.level()
                        || beside.kind() == Kind.BANK && beside.foot() > column.level() + 0.5) {
                    return column;
                }
            }
        }
        for (WatercourseShape shape : shapes) {
            WatercourseShape.Probe probe = shape.nearest(x, z);
            if (probe == null || probe.inside() > 0) continue;
            if (probe.source()) return column;
            double half = shape.half[probe.index()];
            if (half < ROOMY || probe.inside() + half < Math.max(1.8, 0.5 * half)) return column;
        }
        double top = column.level() + (noise(seed ^ FALLEN_SALT, 2.3, x, z) > 0.62 ? 1 : 0);
        return new Column(Kind.BANK, column.level(), 0, 0, 1, top, top, 0, Integer.MIN_VALUE, 0, 0, column.theme(), true,
                column.course());
    }

    /** Whether a column is such a fallen block. */
    private static boolean isFallen(Column column) {
        return column.kind() == Kind.BANK && column.wide();
    }

    // --- the ground of a column, once it is carved ---

    /** The fall whose pool a bank lies by, and how far off it is. */
    private record Fall(Step step, double past, double away) {}

    private static Fall fall(List<WatercourseShape> shapes, Column column, int x, int z) {
        Fall nearest = null;
        for (WatercourseShape shape : shapes) {
            if (shape.course.cell().key() != column.course()) continue;
            for (Step step : shape.steps) {
                if (step.below() != column.level() || step.drop() < 5) continue;
                double past = step.past(x, z);
                double away = Math.hypot(past, Math.max(0, Math.abs(step.across(x, z)) - step.lip()));
                if (past > 0 && away < AROUND && (nearest == null || away < nearest.away)) nearest = new Fall(step, past, away);
            }
        }
        return nearest;
    }

    /** Hollows out and lowers one carved column, and dresses it in the look of its course where a fall is near. */
    static void finish(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int fx, int fz, int x, int z,
                       double near) {
        Column column = field[fx][fz];
        if (!dresses(column.theme()) || column.kind() != Kind.WATER && column.kind() != Kind.BANK) return;
        long seed = level.getSeed();
        Look look = look(seed, column);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int low = column.kind() == Kind.WATER ? column.lowestWater() : column.level();
        int held = Integer.MIN_VALUE;
        List<int[]> ranges = new ArrayList<>();
        for (int[] side : SIDES) {
            Column beside = field[fx + side[0]][fz + side[1]];
            if (beside.kind() == Kind.WATER) low = Math.min(low, beside.lowestWater());
            // Beside a fall the next bank can lie much lower, and this one's side shows down to it.
            else if (beside.kind() == Kind.BANK) low = Math.min(low, beside.level());
            if (beside.wet()) beside.wetRanges(ranges);
        }
        for (int[] range : ranges) held = Math.max(held, range[1]);
        low -= BELOW;
        if (column.kind() == Kind.WATER) {
            water(level, look, column, pos, low, seed, near);
            return;
        }
        int top = top(level, pos);
        if (top < column.level() - 1 || !level.getFluidState(pos.setY(top + 1)).isEmpty()) return;
        Fall fall = isFallen(column) || column.excess() == 0 ? null : fall(shapes, column, x, z);
        if (column.excess() > 0 && !PunchbowlFalls.wall(column)) top = open(level, look, column, fall, pos, top, held, ranges, seed);
        bank(level, look, column, fall, pos, low, top, seed, near);
    }

    private static int top(WorldGenLevel level, BlockPos.MutableBlockPos pos) {
        int y = level.getHeight(level instanceof ServerLevel ? Heightmap.Types.WORLD_SURFACE
                : Heightmap.Types.WORLD_SURFACE_WG, pos.getX(), pos.getZ());
        while (y > level.getMinY() && !WatercourseFeature.holds(level.getBlockState(pos.setY(y)))) y--;
        return y;
    }

    /**
     * Cuts the beach by a pool, the alcove around its fall and the rounded hollow along the foot of a slot's wall, and
     * returns the highest block left. Where the ground is too low for a roof the beach lies open to the sky.
     */
    private static int open(WorldGenLevel level, Look look, Column column, Fall fall, BlockPos.MutableBlockPos pos, int top,
                            int held, List<int[]> ranges, long seed) {
        int x = pos.getX();
        int z = pos.getZ();
        int water = column.level();
        double excess = column.excess();
        double wall = 0;
        double high = 0;
        double beach = 0;
        double sweep = noise(seed ^ HOLLOW_SALT, 8, x, z);
        if (fall != null && fall.past > 1.5) {
            double near = WatercourseBanks.fade(Math.clamp((AROUND - fall.away) / 5, 0.0, 1.0));
            near *= Math.clamp((fall.past - 1) / 3, 0.0, 1.0);
            beach = near * look.beach * (0.75 + 0.9 * noise(seed ^ BEACH_SALT, 9, x, z));
            if (fall.step.drop() >= ALCOVE && look.hollow > 0) {
                wall = near * look.hollow * Math.min(8, 3 + fall.step.drop() * 0.3) * (1 + 0.5 * sweep);
                high = Math.min(15, fall.step.drop() * 0.72) * (1 + 0.2 * noise(seed ^ HOLLOW_SALT + 1, 11, x, z));
            }
        }
        if (column.sheer() > 0.4 && look.hollow > 0 && top - water >= 8) {
            wall = Math.max(wall, column.sheer() * look.hollow * 4 * (0.8 + 0.7 * sweep));
            high = Math.max(high, Math.min(18, (top - water) * 0.55));
        }
        beach = Math.max(0, beach);
        double deep = beach + Math.max(0, wall);
        if (excess >= deep || deep < 0.8) return top;
        // The floor of a beach lies a block or so over the water and rises a little towards the wall.
        int floor = Math.max(water + (excess > 2.2 + noise(seed ^ BEACH_SALT + 1, 5, x, z) ? 1 : 0), held);
        if (floor >= top) return top;
        double part = excess / deep;
        int arch = water + (int) Math.round(high * Math.sqrt(Math.max(0, 1 - part * part)));
        if (high < 2.5 || arch > top - ROOF) {
            // No roof here. The beach is cleared, and what is left low at the foot of an alcove's wall, but never a
            // tall wall that would leave a slab beside it.
            if (excess > beach && (fall == null || top - water > 2 + 0.6 * high)) return top;
            arch = top;
        }
        for (int y = floor + 1; y <= arch; y++) {
            BlockState state = level.getBlockState(pos.setY(y));
            if (state.isAir()) continue;
            if (!WatercourseFeature.holds(state) || wets(level, pos)) return top;
            for (int[] range : ranges) if (y >= range[0] && y <= range[1]) return top;
        }
        for (int y = floor + 1; y <= arch; y++) {
            level.setBlock(pos.setY(y), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        return arch == top ? floor : top;
    }

    /** Whether still water or lava lies beside or over a block and would run out if it went. */
    private static boolean wets(WorldGenLevel level, BlockPos pos) {
        for (Direction side : Direction.values()) {
            if (side != Direction.DOWN && level.getFluidState(pos.relative(side)).isSource()) return true;
        }
        return false;
    }

    private static void bank(WorldGenLevel level, Look look, Column column, Fall fall, BlockPos.MutableBlockPos pos, int low,
                             int top, long seed, double near) {
        int x = pos.getX();
        int z = pos.getZ();
        double excess = column.excess();
        boolean oasis = column.theme() == WatercourseTheme.OASIS;
        double reach = look.reach * (1 + 0.5 * noise(seed ^ LAYER_SALT + 2, 7, x, z)) + (fall != null ? 4 : 0);
        for (int y = low; y <= top; y++) {
            BlockState state = level.getBlockState(pos.setY(y));
            if (!plain(state)) continue;
            boolean open = y == top || level.getBlockState(pos.setY(y + 1)).isAir();
            pos.setY(y);
            // The land keeps its own bands further out, and its own sand and grass on top.
            if (open && surface(level, column, fall != null, pos, state, seed, near)) continue;
            if (state.is(BlockTags.TERRACOTTA) && excess > reach) continue;
            if (Waterscape.isSoil(state) && y >= top - 2 && excess > 3 && !oasis) continue;
            level.setBlock(pos, shown(look, seed, x, y, z, state, near, column.theme()), Block.UPDATE_CLIENTS);
        }
    }

    /**
     * The rock of a course where a fall is near, and further away the land's own bands, with loose sand in them turned to
     * rock: it holds water or hangs over a hollow.
     */
    private static BlockState shown(Look look, long seed, int x, int y, int z, BlockState state, double near,
                                    WatercourseTheme theme) {
        // Gray stone from deep below would look out of place in a cliff of sandstone or terracotta.
        if (FallGround.shows(near, seed, x, y, z) || Waterscape.isBandable(state)) return rock(look, seed, x, y, z, state);
        if (state.is(Blocks.SAND) || state.is(Blocks.RED_SAND)) return WatercourseDecoration.natural(state);
        if (!(state.getBlock() instanceof FallingBlock)) return state;
        return (theme == WatercourseTheme.OASIS ? Blocks.SANDSTONE : Blocks.TERRACOTTA).defaultBlockState();
    }

    /** Lays the top block of a bank, and tells whether it is something else than the course's rock. */
    private static boolean surface(WorldGenLevel level, Column column, boolean pool, BlockPos.MutableBlockPos pos,
                                   BlockState state, long seed, double near) {
        if (isFallen(column) || column.excess() == 0) return false;
        int x = pos.getX();
        int z = pos.getZ();
        int y = pos.getY();
        int over = y - column.level();
        BlockState below = level.getBlockState(pos.setY(y - 1));
        pos.setY(y);
        if (!WatercourseFeature.holds(below)) return false;
        double patch = noise(seed ^ BEACH_SALT + 2, 5, x, z);
        // Flat ground by the water is beach; the faces and ledges of a wall are bare but for drifts of sand.
        boolean flat = over <= 2 && (pool || column.sheer() < 0.5);
        boolean steep = over > 2 && over > 1.1 * column.excess() - 1;
        if (flat ? patch > (column.theme() == WatercourseTheme.OASIS ? -0.55 : -0.05) : steep && patch > 0.45) {
            level.setBlock(pos, sand(column.theme()), Block.UPDATE_CLIENTS);
            return true;
        }
        if (near > 0 && (flat || steep)) return false;
        return Waterscape.isSoil(state) || state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA);
    }

    private static void water(WorldGenLevel level, Look look, Column column, BlockPos.MutableBlockPos pos, int low, long seed,
                              double near) {
        int x = pos.getX();
        int z = pos.getZ();
        for (int y = low; y < column.bed(); y++) {
            BlockState state = level.getBlockState(pos.setY(y));
            if (plain(state) && !(column.recessed() && y == column.floor())) {
                level.setBlock(pos, shown(look, seed, x, y, z, state, near, column.theme()), Block.UPDATE_CLIENTS);
            }
        }
        // Sand lies in broad shelves in the shallows, and bare rock shows between them.
        BlockState bed = level.getBlockState(pos.setY(column.bed()));
        if (plain(bed)) {
            boolean bare = noise(seed ^ BEACH_SALT + 3, 8, x, z) > (column.theme() == WatercourseTheme.OASIS ? 0.35 : 0.1);
            boolean firm = WatercourseFeature.holds(level.getBlockState(pos.setY(column.bed() - 1)));
            level.setBlock(pos.setY(column.bed()), bare || !firm ? rock(look, seed, x, column.bed(), z, bed) : sand(column.theme()),
                    Block.UPDATE_CLIENTS);
        }
        FallRelief.Face face = column.face();
        if (face == null) return;
        for (int y = face.from(); y <= face.top(); y++) {
            if (face.rock(y)) level.setBlock(pos.setY(y), rock(look, seed, x, y, z, Blocks.TERRACOTTA.defaultBlockState()), Block.UPDATE_CLIENTS);
        }
    }

    // --- what grows and lies on it ---

    /** Dresses the top of one column once its chunk is carved. */
    static void grow(WorldGenLevel level, Column column, int x, int z, double near) {
        if (column.kind() != Kind.WATER && column.kind() != Kind.BANK) return;
        long seed = level.getSeed();
        Look look = look(seed, column);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        if (column.kind() == Kind.WATER) {
            // Rock that stands dry in the lip of a fall carries a tuft.
            FallRelief.Face face = column.face();
            if (face != null && face.dry() && face.crest() >= column.level()) tuft(level, look, pos.setY(face.crest()), seed);
            return;
        }
        int y = column.level() - 1;
        while (y <= column.level() + 14 && !(WatercourseFeature.holds(level.getBlockState(pos.setY(y)))
                && level.getBlockState(pos.setY(y + 1)).isAir())) {
            y++;
        }
        if (y > column.level() + 14) return;
        pos.setY(y);
        if (column.excess() == 0) {
            if (WatercourseRims.crowned(column) || isFallen(column) && roll(seed, x, z) < 12) tuft(level, look, pos, seed);
            return;
        }
        BlockPos ground = pos.immutable();
        if (near > 0 && rubble(level, look, column, ground, seed)) return;
        if (column.theme() == WatercourseTheme.OASIS) oasis(level, look, column, ground, seed, near);
        else canyon(level, look, column, ground, seed, near);
        tree(level, look, column, ground, seed, near);
    }

    /** Grass and ferns on a cushion of moss, on single rocks among the water. */
    private static void tuft(WorldGenLevel level, Look look, BlockPos.MutableBlockPos pos, long seed) {
        BlockPos ground = pos.immutable();
        if (!level.getBlockState(ground.above()).isAir()) return;
        int roll = roll(seed ^ PLANT_SALT, ground.getX(), ground.getZ());
        if (roll >= 72) return;
        set(level, ground, (roll % 8 == 0 ? Blocks.MOSS_BLOCK : Blocks.GRASS_BLOCK).defaultBlockState());
        if (roll < 40) plant(level, ground, Blocks.SHORT_GRASS.defaultBlockState());
        else if (roll < 52) plant(level, ground, Blocks.FERN.defaultBlockState());
        else if (roll < 54) plant(level, ground, Blocks.AZALEA.defaultBlockState());
        else if (roll < 60) tall(level, ground, Blocks.TALL_GRASS);
    }

    /** Blocks fallen from the walls, in small heaps at their foot. */
    private static boolean rubble(WorldGenLevel level, Look look, Column column, BlockPos ground, long seed) {
        int x = ground.getX();
        int z = ground.getZ();
        if (column.excess() > 6 || ground.getY() > column.level() + 2 || noise(seed ^ FALLEN_SALT + 2, 15, x, z) < 0.15) return false;
        double heap = noise(seed ^ FALLEN_SALT + 3, 2.3, x, z);
        if (heap < 0.56) return false;
        for (int k = 1; k <= (heap > 0.74 ? 2 : 1); k++) {
            BlockPos at = ground.above(k);
            if (!level.getBlockState(at).isAir()) break;
            set(level, at, rock(look, seed, x, ground.getY() + 1, z, Blocks.TERRACOTTA.defaultBlockState()));
        }
        return true;
    }

    private static void oasis(WorldGenLevel level, Look look, Column column, BlockPos ground, long seed, double near) {
        int x = ground.getX();
        int z = ground.getZ();
        double excess = column.excess();
        int over = ground.getY() - column.level();
        int roll = roll(seed ^ PLANT_SALT, x, z);
        double lush = look.green + 0.75 * noise(seed ^ GREEN_SALT, 8, x, z) + 0.2 * noise(seed ^ GREEN_SALT + 1, 2.5, x, z);
        boolean green = over <= 2 && lush > 0 && excess <= 1.2 + 5 * lush;
        // An oasis lies at its fall. Along the rest of the course only tufts at the water are green.
        green &= near > 0 || excess <= 1.2 && lush > 0.45;
        boolean mossy = noise(seed ^ GREEN_SALT + 4, 3.5, x, z) > 0.62;
        if (green && turf(level, ground, mossy ? Blocks.MOSS_BLOCK : Blocks.GRASS_BLOCK)) {
            if (cane(level, column, ground, roll)) return;
            boolean blooms = noise(seed ^ GREEN_SALT + 2, 4, x, z) > 0.2;
            if (blooms && roll < 12) {
                plant(level, ground, look.flower[noise(seed ^ GREEN_SALT + 3, 6, x, z) > 0 ? 0 : 1].defaultBlockState());
            } else if (roll < 32) plant(level, ground, Blocks.SHORT_GRASS.defaultBlockState());
            else if (roll < 36) tall(level, ground, Blocks.TALL_GRASS);
            else if (roll < 40) plant(level, ground, bush());
            else if (roll < 41) plant(level, ground, Blocks.AZALEA.defaultBlockState());
            return;
        }
        if (cane(level, column, ground, roll + 4)) return;
        if (excess > 3 && roll < 6) plant(level, ground, Blocks.SHORT_DRY_GRASS.defaultBlockState());
        else if (excess > 5 && roll < 9) plant(level, ground, Blocks.DEAD_BUSH.defaultBlockState());
    }

    private static void canyon(WorldGenLevel level, Look look, Column column, BlockPos ground, long seed, double near) {
        int x = ground.getX();
        int z = ground.getZ();
        double excess = column.excess();
        int over = ground.getY() - column.level();
        int roll = roll(seed ^ PLANT_SALT, x, z);
        double lush = look.green + 0.8 * noise(seed ^ GREEN_SALT, 6, x, z);
        // Green keeps right to the edge of the water, in tufts.
        if (over <= 1 && excess <= 0.9 + 1.5 * lush && lush > (near > 0 ? 0.1 : 0.6)
                && turf(level, ground, noise(seed ^ GREEN_SALT + 1, 5, x, z) > 0.6 ? Blocks.MOSS_BLOCK : Blocks.GRASS_BLOCK)) {
            if (cane(level, column, ground, roll)) return;
            if (roll < 25) plant(level, ground, Blocks.SHORT_GRASS.defaultBlockState());
            else if (roll < 28) plant(level, ground, Blocks.FERN.defaultBlockState());
            else if (roll < 30) plant(level, ground, Blocks.AZALEA.defaultBlockState());
            else if (roll < 34) tall(level, ground, Blocks.TALL_GRASS);
            return;
        }
        if (cane(level, column, ground, roll + 4)) return;
        if (excess > 2 && roll < 3) plant(level, ground, Blocks.SHORT_DRY_GRASS.defaultBlockState());
        else if (excess > 2 && roll < 7) plant(level, ground, Blocks.DEAD_BUSH.defaultBlockState());
    }

    /**
     * Whether two positions lie in the same chunk. The chunks around may be shaped before or after this one, so what
     * grows must neither ask what stands there nor reach into them, where the shaping would clear it away.
     */
    private static boolean together(BlockPos a, BlockPos b) {
        return a.getX() >> 4 == b.getX() >> 4 && a.getZ() >> 4 == b.getZ() >> 4;
    }

    private static BlockState bush() {
        return state(Blocks.BUSH);
    }

    private static BlockState state(Block block) {
        return block.defaultBlockState();
    }

    /** Lays grass or moss on plain ground that rests on something firm. */
    private static boolean turf(WorldGenLevel level, BlockPos ground, Block turf) {
        BlockState state = level.getBlockState(ground);
        if (Waterscape.isSoil(state)) return true;
        if (!WatercourseFeature.holds(state) || !WatercourseFeature.holds(level.getBlockState(ground.below()))) return false;
        set(level, ground, turf.defaultBlockState());
        return true;
    }

    /** How many of a hundred places at the water have sugar cane. The game itself grows most of it in dry country. */
    private static final int DRY_CANE = 5;

    private static boolean cane(WorldGenLevel level, Column column, BlockPos ground, int roll) {
        if (roll >= DRY_CANE || ground.getY() != column.level() || column.excess() > 1.5) return false;
        boolean watered = false;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            watered |= together(ground, ground.relative(side)) && level.getFluidState(ground.relative(side)).is(FluidTags.WATER);
        }
        BlockState cane = Blocks.SUGAR_CANE.defaultBlockState();
        if (!watered || !cane.canSurvive(level, ground.above())) return false;
        for (int k = 1; k <= 1 + roll % 3 && level.getBlockState(ground.above(k)).isAir(); k++) set(level, ground.above(k), cane);
        return true;
    }

    private static void plant(WorldGenLevel level, BlockPos ground, BlockState plant) {
        BlockPos at = ground.above();
        if (level.getBlockState(at).isAir() && plant.canSurvive(level, at)) set(level, at, plant);
    }

    private static void tall(WorldGenLevel level, BlockPos ground, Block plant) {
        BlockPos at = ground.above();
        BlockState lower = plant.defaultBlockState().setValue(DoublePlantBlock.HALF, DoubleBlockHalf.LOWER);
        if (!level.getBlockState(at).isAir() || !level.getBlockState(at.above()).isAir() || !lower.canSurvive(level, at)) return;
        set(level, at, lower);
        set(level, at.above(), lower.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER));
    }

    // --- trees ---

    /** Trees stand at least about this far apart. */
    private static final int TREE_GRID = 5;
    /** How much of a crown may be missing where rock or another tree is in its way. */
    private static final double CROWDED = 0.3;

    /** Grows a small tree where one falls on this column, a few steps from the water on level, firm ground. */
    private static void tree(WorldGenLevel level, Look look, Column column, BlockPos ground, long seed, double close) {
        int x = ground.getX();
        int z = ground.getZ();
        int cx = Math.floorDiv(x, TREE_GRID);
        int cz = Math.floorDiv(z, TREE_GRID);
        long hash = WatercoursePlanner.mix(seed ^ TREE_SALT, cx, cz);
        if (Math.floorMod(x, TREE_GRID) != (hash >>> 8 & 0xFF) % TREE_GRID
                || Math.floorMod(z, TREE_GRID) != (hash >>> 16 & 0xFF) % TREE_GRID) {
            return;
        }
        boolean oasis = column.theme() == WatercourseTheme.OASIS;
        double excess = column.excess();
        if (excess < 1.6 || excess > (oasis ? 7.5 : 5) || ground.getY() > column.level() + 3) return;
        double likely = (!oasis ? 0.02 : close > 0 ? 0.45 : -0.1) + 0.5 * look.green + 0.5 * noise(seed ^ GREEN_SALT, 8, x, z);
        if ((hash >>> 24 & 0xFF) / 256.0 > likely) return;
        // A tree needs ground that holds it: two firm blocks under it, and no drop beside it.
        for (int[] side : SIDES) {
            BlockPos beside = ground.offset(side[0], -1, side[1]);
            if (!together(ground, beside) || !WatercourseFeature.holds(level.getBlockState(beside))) return;
        }
        for (int k = 1; k <= 2; k++) {
            BlockState below = level.getBlockState(ground.below(k));
            if (!WatercourseFeature.holds(below) || k == 2 && below.getBlock() instanceof FallingBlock) return;
        }
        BlockState above = level.getBlockState(ground.above());
        if (!above.isAir() && !above.canBeReplaced()) return;
        var random = new SplittableRandom(hash);
        Wood wood = look.woods[random.nextInt(look.woods.length)];
        Set<BlockPos> logs = new java.util.LinkedHashSet<>();
        Set<BlockPos> leaves = new java.util.LinkedHashSet<>();
        switch (wood) {
            case ACACIA -> acacia(random, ground.above(), logs, leaves);
            case PALM -> palm(random, ground.above(), logs, leaves);
            default -> cottonwood(random, ground.above(), logs, leaves);
        }
        leaves.removeAll(logs);
        for (BlockPos log : logs) {
            if (!together(ground, log)) return;
            BlockState state = level.getBlockState(log);
            if (!state.isAir() && !log.equals(ground.above())) return;
        }
        int all = leaves.size();
        leaves.removeIf(leaf -> !together(ground, leaf) || !level.getBlockState(leaf).isAir());
        if (leaves.size() < all * (1 - CROWDED)) return;
        BlockPos second = ground.above(2);
        if (level.getBlockState(ground.above()).getBlock() instanceof DoublePlantBlock) set(level, second, Blocks.AIR.defaultBlockState());
        set(level, ground, Blocks.DIRT.defaultBlockState());
        for (BlockPos log : logs) set(level, log, wood.log.defaultBlockState());
        // Leaves only live near a log, counted from block to block.
        Map<BlockPos, Integer> distance = new HashMap<>();
        ArrayDeque<BlockPos> open = new ArrayDeque<>();
        for (BlockPos log : logs) {
            distance.put(log, 0);
            open.add(log);
        }
        while (!open.isEmpty()) {
            BlockPos at = open.poll();
            int next = distance.get(at) + 1;
            if (next > 6) continue;
            for (Direction side : Direction.values()) {
                BlockPos near = at.relative(side);
                if (!leaves.contains(near) || distance.containsKey(near)) continue;
                distance.put(near, next);
                open.add(near);
                set(level, near, wood.leaves.defaultBlockState().setValue(LeavesBlock.DISTANCE, next));
            }
        }
    }

    /** A leaning trunk that forks into two or three rounded crowns, as cottonwoods by desert streams have them. */
    private static void cottonwood(SplittableRandom random, BlockPos foot, Set<BlockPos> logs, Set<BlockPos> leaves) {
        int height = 3 + random.nextInt(3);
        BlockPos at = trunk(random, foot, height, 0.25, logs);
        int crowns = 1 + random.nextInt(3);
        double turn = random.nextDouble() * Math.PI * 2;
        for (int k = 0; k < crowns; k++) {
            double way = turn + k * Math.PI * 2 / crowns + (random.nextDouble() - 0.5);
            BlockPos tip = at;
            int reach = crowns == 1 ? 1 : 1 + random.nextInt(2);
            for (int step = 1; step <= reach; step++) {
                tip = at.offset((int) Math.round(Math.cos(way) * step), step, (int) Math.round(Math.sin(way) * step));
                logs.add(tip);
            }
            crown(random, tip.above(random.nextInt(2)), 1.7 + random.nextDouble() * 0.8, 1.4 + random.nextDouble() * 0.7, leaves);
        }
    }

    private static void acacia(SplittableRandom random, BlockPos foot, Set<BlockPos> logs, Set<BlockPos> leaves) {
        BlockPos at = trunk(random, foot, 3 + random.nextInt(3), 0.55, logs);
        crown(random, at.above(), 2.3 + random.nextDouble() * 0.9, 0.7, leaves);
        crown(random, at.above(2), 1.2 + random.nextDouble() * 0.6, 0.6, leaves);
    }

    /** A bare, slightly bent trunk under a star of drooping fronds. */
    private static void palm(SplittableRandom random, BlockPos foot, Set<BlockPos> logs, Set<BlockPos> leaves) {
        BlockPos at = trunk(random, foot, 5 + random.nextInt(3), 0.2, logs);
        leaves.add(at.above());
        int fronds = 6 + random.nextInt(3);
        double turn = random.nextDouble() * Math.PI * 2;
        for (int k = 0; k < fronds; k++) {
            double way = turn + (k + 0.4 * random.nextDouble()) * Math.PI * 2 / fronds;
            int length = 3 + random.nextInt(2);
            BlockPos last = at;
            for (int step = 1; step <= length; step++) {
                BlockPos next = at.offset((int) Math.round(Math.cos(way) * step), step >= length ? -1 : step == 1 ? 0 : 0,
                        (int) Math.round(Math.sin(way) * step));
                // Every block of a frond touches the one before it.
                BlockPos turnAt = new BlockPos(next.getX(), last.getY(), last.getZ());
                leaves.add(turnAt);
                leaves.add(new BlockPos(next.getX(), last.getY(), next.getZ()));
                leaves.add(next);
                last = next;
            }
        }
        leaves.remove(at);
    }

    /** Stacks a trunk that steps aside now and then, and returns its highest log. */
    private static BlockPos trunk(SplittableRandom random, BlockPos foot, int height, double lean, Set<BlockPos> logs) {
        // Towards the middle of the chunk, which the tree must not leave.
        int[] way = random.nextBoolean() ? new int[]{(foot.getX() & 15) < 8 ? 1 : -1, 0} : new int[]{0, (foot.getZ() & 15) < 8 ? 1 : -1};
        BlockPos at = foot;
        logs.add(at);
        for (int k = 1; k < height; k++) {
            at = at.above();
            if (k > 1 && random.nextDouble() < lean) at = at.offset(way[0], 0, way[1]);
            logs.add(at);
        }
        return at;
    }

    private static void crown(SplittableRandom random, BlockPos middle, double radius, double tall, Set<BlockPos> leaves) {
        int reach = (int) Math.ceil(radius);
        int up = (int) Math.ceil(tall);
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dy = -up; dy <= up; dy++) {
                for (int dz = -reach; dz <= reach; dz++) {
                    double out = (dx * dx + dz * dz) / (radius * radius) + dy * dy / (tall * tall);
                    if (out < 0.75 + 0.45 * random.nextDouble()) leaves.add(middle.offset(dx, dy, dz));
                }
            }
        }
    }

    private static void set(WorldGenLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, Block.UPDATE_CLIENTS);
    }

    /** A number from 0 to 99 for a position. */
    private static int roll(long seed, int x, int z) {
        return (int) (share(seed, x, z) * 100);
    }

    /** A number from 0 to 1 for a position. */
    private static double share(long seed, int x, int z) {
        return (WatercoursePlanner.mix(seed, x, z) >>> 11) * 0x1.0p-53;
    }
}
