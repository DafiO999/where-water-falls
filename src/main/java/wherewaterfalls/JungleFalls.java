package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Dresses the watercourses of jungles: mossy rock or wet earth in one of several mixes, falls parted into strands by
 * mossy humps, brows of rock that lean out over the pool beside a fall with roots and vines hanging from them, a green
 * grotto behind the water, and ferns and big leaves by the pool. Every stretch of land draws its own look from the
 * seed, and every formation follows from the fall, the land and noise, so no two sites are alike.
 */
final class JungleFalls {
    private static final long LOOK_SALT = 0x4C6F6F6B4A756E67L;
    private static final long ROCK_SALT = 0x526F636B4A756E67L;
    private static final long MOSS_SALT = 0x4D6F73734A756E67L;
    private static final long PLANT_SALT = 0x506C6E744A756E67L;
    private static final long VINE_SALT = 0x56696E654A756E67L;
    private static final long BROW_SALT = 0x42726F774A756E67L;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");

    private JungleFalls() {}

    // --- the look of a stretch of land ---

    /**
     * A mix of rock: the main one, a second in broad patches, a rare third in small groups, and what lies between
     * rock and moss. Null stands for the land's own rock.
     */
    private record Mix(Block main, Block second, Block third, Block fringe) {}

    private static final Mix[] MIXES = {
            new Mix(null, Blocks.ANDESITE, null, Blocks.MOSSY_COBBLESTONE),
            new Mix(Blocks.PACKED_MUD, Blocks.ROOTED_DIRT, Blocks.MUD, Blocks.ROOTED_DIRT),
            new Mix(Blocks.TUFF, Blocks.MOSSY_COBBLESTONE, null, Blocks.MOSSY_COBBLESTONE),
            new Mix(null, Blocks.PACKED_MUD, Blocks.ROOTED_DIRT, Blocks.MOSSY_COBBLESTONE),
            new Mix(Blocks.DRIPSTONE_BLOCK, Blocks.PACKED_MUD, null, Blocks.ROOTED_DIRT)};

    /**
     * How a stretch of land wears the theme.
     *
     * @param moss     how much of its rock is overgrown, from about 0 to 0.3
     * @param across   how wide the patches of its rock are, and {@code thick} how high
     * @param leanX    how its layers lean
     * @param hanging  how much hangs from its rock, about 1
     * @param standing how much grows on its banks, about 1
     * @param leaves   how much of that is big leaves rather than ferns, from 0 to 1
     * @param flowers  whether azaleas and spore blossoms grow there
     */
    private record Look(Mix mix, double moss, double across, double thick, double leanX, double leanZ, double hanging,
                        double standing, double leaves, boolean flowers) {}

    /** About how far one look reaches, in blocks. */
    private static final int STRETCH = 112;

    /** The look last asked for on a thread: columns are dressed block by block, and each block asks again. */
    private record Last(long seed, int x, int z, Look look) {}

    private static final ThreadLocal<Last> LAST = new ThreadLocal<>();

    private static Look look(long seed, int x, int z) {
        Last last = LAST.get();
        if (last == null || last.x != x || last.z != z || last.seed != seed) {
            last = new Last(seed, x, z, draw(seed, x, z));
            LAST.set(last);
        }
        return last.look;
    }

    private static Look draw(long seed, int x, int z) {
        // The border between two looks wanders, as that between two kinds of rock does.
        double wx = x + 7 * WatercourseBanks.noise(seed ^ LOOK_SALT, x / 9.0, z / 9.0);
        double wz = z + 7 * WatercourseBanks.noise(seed ^ LOOK_SALT + 1, x / 9.0, z / 9.0);
        int cx = Math.floorDiv(x, STRETCH);
        int cz = Math.floorDiv(z, STRETCH);
        long key = 0;
        double nearest = Double.MAX_VALUE;
        for (int i = cx - 1; i <= cx + 1; i++) {
            for (int j = cz - 1; j <= cz + 1; j++) {
                long own = WatercoursePlanner.mix(seed ^ LOOK_SALT, i, j);
                double dx = (i + 0.15 + 0.7 * (own >>> 48) / 65536.0) * STRETCH - wx;
                double dz = (j + 0.15 + 0.7 * (own >>> 32 & 0xFFFF) / 65536.0) * STRETCH - wz;
                if (dx * dx + dz * dz >= nearest) continue;
                nearest = dx * dx + dz * dz;
                key = own;
            }
        }
        SplittableRandom random = new SplittableRandom(key);
        double across = 7 + random.nextDouble() * 8;
        boolean layered = random.nextDouble() < 0.4;
        double lean = random.nextDouble() * 0.5;
        double way = random.nextDouble() * Math.PI * 2;
        return new Look(MIXES[random.nextInt(MIXES.length)], random.nextDouble() * 0.3, layered ? across * 1.6 : across,
                layered ? 2 + random.nextDouble() * 2.5 : across * 0.7, Math.cos(way) * lean, Math.sin(way) * lean,
                0.5 + random.nextDouble(), 0.6 + 0.8 * random.nextDouble(), random.nextDouble(), random.nextInt(3) == 0);
    }

    // --- rock ---

    /**
     * The rock of the theme at a place.
     *
     * @param natural what the land has there
     * @param wet     how much spray reaches it, from 0 to 1
     */
    private static BlockState rock(long seed, Look look, int x, int y, int z, BlockState natural, double wet) {
        double green = 0.65 * WatercourseBanks.noise(seed ^ MOSS_SALT, x / 5.4, y / 4.2, z / 5.4)
                + 0.35 * WatercourseBanks.noise(seed ^ MOSS_SALT + 1, x / 2.3, y / 2.1, z / 2.3) + 0.75 * look.moss + 0.2 * wet;
        if (green > 0.48) return Blocks.MOSS_BLOCK.defaultBlockState();
        Mix mix = look.mix;
        if (green > 0.37) return mix.fringe.defaultBlockState();
        double height = y + x * look.leanX + z * look.leanZ;
        double broad = 0.7 * WatercourseBanks.noise(seed ^ ROCK_SALT, x / look.across, height / look.thick, z / look.across)
                + 0.3 * WatercourseBanks.noise(seed ^ ROCK_SALT + 1, x / 4.1, height / 3.0, z / 4.1);
        Block block = broad > 0.2 ? mix.second : mix.main;
        if (mix.third != null && broad < -0.42) block = mix.third;
        return block == null ? natural : block.defaultBlockState();
    }

    /** The land's own rock where it is plain stone, and stone where something else stood. */
    private static BlockState natural(BlockState state) {
        return WatercourseTheme.bandable(state) ? state : Blocks.STONE.defaultBlockState();
    }

    /** The rock of a cut beside a fall, greener the closer it is to the water. */
    static BlockState wall(long seed, Column column, boolean bare, int x, int y, int z, BlockState state) {
        double wet = 0.5;
        if (column.kind() == Kind.BANK) {
            wet = (bare ? 0.9 : 0.3) * Math.max(0, 1 - column.excess() / 6);
        }
        return rock(seed, look(seed, x, z), x, y, z, natural(state), wet);
    }

    private static double reach(long seed, double most, int x, int z) {
        return most + 3 * WatercourseBanks.noise(seed ^ ROCK_SALT + 2, x / 5.0, z / 5.0);
    }

    private static boolean cliff(Column column) {
        return column.stand() - column.level() > 1.5;
    }

    /** The least height above lower water beside it at which the side of a bank shows as a cliff. */
    private static final int SHOWN = 3;

    /** How far down the side of a bank shows: to the lowest water that a column beside it belongs to. */
    static int foot(Column[][] field, int fx, int fz) {
        int foot = field[fx][fz].level();
        if (field[fx][fz].kind() != Kind.BANK) return foot;
        for (int[] side : SIDES) {
            Column next = field[fx + side[0]][fz + side[1]];
            if (next.kind() != Kind.NONE) foot = Math.min(foot, next.level());
        }
        return foot;
    }

    /**
     * Whether a bank is a cliff beside a fall, which shows rock right up to its top block and further from the water
     * than other banks do. Those keep a layer of soil.
     */
    static boolean bare(long seed, Column[][] field, int fx, int fz, int x, int z) {
        Column column = field[fx][fz];
        return column.theme() == WatercourseTheme.CLOUD_FOREST && column.kind() == Kind.BANK
                && (cliff(column) || foot(field, fx, fz) <= column.level() - SHOWN)
                && column.excess() <= reach(seed, 8, x, z);
    }

    /** The rock a fall breaks over, green wherever its spray stands. */
    static BlockState face(long seed, int x, int y, int z, BlockState natural, boolean moss) {
        return rock(seed, look(seed, x, z), x, y, z, natural, moss ? 1 : 0);
    }

    /** Fallen rock, for a roll from 0 to 99. */
    static BlockState boulder(int roll) {
        return (roll < 60 ? Blocks.MOSSY_COBBLESTONE : Blocks.STONE).defaultBlockState();
    }

    /** How a fall breaks up: in strands between humps of rock, or as a sheet hung in ribbons before a grotto. */
    static FallRelief.Taste taste(Step step) {
        // Drawn from the step alone, so falls that follow each other differ.
        double roll = (WatercoursePlanner.mix(BROW_SALT, step.line(), (int) step.center()) >>> 40) / (double) (1 << 24);
        double humps = 0.25 + 0.15 * roll;
        return switch (step.style()) {
            case VEIL -> new FallRelief.Taste(0.6, 0.7, 0.3, 0.7, humps);
            case CURTAIN, HORSESHOE -> new FallRelief.Taste(0.9, 0.5, 0.2, 0.7, humps + 0.03);
            case FAN -> new FallRelief.Taste(1.0, 0.45, 0.2, 0.5, humps);
            case SLOT, CHASM, BOWL -> new FallRelief.Taste(0.8, 0.5, 0.3, 0.5);
            case CASCADE, TERRACE -> new FallRelief.Taste(0.9, 0.5, 0.4, 0.6, humps);
        };
    }

    /** The same underground: a lush hall keeps its falls as they are, but humps part them. */
    static FallRelief.Taste lush(FallRelief.Taste taste) {
        return new FallRelief.Taste(taste.ledges(), taste.notch(), 0.4 * taste.nose(), taste.foot(), 0.32);
    }

    // --- brows: rock leaning out over the pool ---

    /**
     * A brow of rock beside a fall. Each column has a span of rock, from {@code low} to {@code high}, and none where
     * the first is the higher. Under it the bank is cut away down to {@code floor}. Its {@code root} goes down to
     * the ground, so the whole of it is held up.
     */
    record Brow(int x0, int z0, int width, int length, int[] low, int[] high, int[] floor, boolean[] root) {
        private int at(int x, int z) {
            return x < x0 || z < z0 || x >= x0 + width || z >= z0 + length ? -1 : (x - x0) * length + z - z0;
        }

        private boolean rock(int c) {
            return c >= 0 && low[c] <= high[c];
        }
    }

    /** The least drop of a fall with a brow beside it. */
    private static final int BROW_DROP = 6;
    /** Columns around a fall looked at for a brow: up and down the course, and beyond the end of the lip. */
    private static final int UP = 2;
    private static final int DOWN = 15;
    private static final int BESIDE = 11;
    /** The least open height between the pool and the rock over it. */
    private static final int HEADROOM = 3;
    /** How far a brow keeps from falling water. */
    private static final int DRY = 1;
    /** How much of the half width of a fall, from its middle, a brow leaves in view. */
    private static final double VIEW = 0.6;

    /** Writes the part of the brows around a fall that lies in one column, with what hangs from it. */
    static void brow(WorldGenLevel level, List<WatercourseShape> shapes, Column column, BlockPos.MutableBlockPos pos) {
        if (column.theme() != WatercourseTheme.CLOUD_FOREST || column.kind() != Kind.WATER && column.kind() != Kind.BANK) {
            return;
        }
        int x = pos.getX();
        int z = pos.getZ();
        for (WatercourseShape shape : shapes) {
            if (shape.alone || shape.reworked()) continue;
            for (Step step : shape.steps) {
                if (step.drop() < BROW_DROP || step.below() != column.level()) continue;
                double along = step.along(x, z);
                if (along < -UP || along > DOWN || Math.abs(step.across(x, z)) > step.lip() + BESIDE) continue;
                Brow brow = of(WatercoursePlanner.of(level.getLevel()), shape, step);
                if (brow != null) write(level, brow, column, pos, x, z);
            }
        }
        pos.set(x, 0, z);
    }

    private static Brow of(WatercoursePlanner planner, WatercourseShape shape, Step step) {
        return shape.brows.computeIfAbsent(step.index(), index -> Optional.ofNullable(plan(planner, shape, step))).orElse(null);
    }

    /** Whether two planners give the same fall the same brows. */
    static boolean same(WatercoursePlanner one, WatercourseShape a, WatercoursePlanner two, WatercourseShape b, int step) {
        if (a.steps.get(step).drop() < BROW_DROP) return true;
        Brow first = of(one, a, a.steps.get(step));
        Brow second = of(two, b, b.steps.get(step));
        if (first == null || second == null) return first == second;
        return first.x0 == second.x0 && first.z0 == second.z0 && Arrays.equals(first.low, second.low)
                && Arrays.equals(first.high, second.high) && Arrays.equals(first.floor, second.floor)
                && Arrays.equals(first.root, second.root);
    }

    private static Brow plan(WatercoursePlanner planner, WatercourseShape shape, Step step) {
        if (shape.theme[step.index()] != WatercourseTheme.CLOUD_FOREST || step.style() == Style.SLOT || step.style() == Style.BOWL) return null;
        long key = WatercoursePlanner.mix(planner.terrain().seed() ^ BROW_SALT, step.line() * 31 + (int) step.center(), step.index());
        SplittableRandom random = new SplittableRandom(key);
        if (random.nextDouble() > 0.8) return null;
        int beside = (int) Math.ceil(step.lip()) + BESIDE;
        int from = step.sign() > 0 ? step.line() - UP : step.line() - DOWN;
        int middle = (int) Math.floor(step.center()) - beside;
        int x0 = step.alongX() ? from : middle;
        int z0 = step.alongX() ? middle : from;
        int width = step.alongX() ? UP + DOWN + 1 : 2 * beside + 1;
        int length = step.alongX() ? 2 * beside + 1 : UP + DOWN + 1;
        List<WatercourseShape> shapes = planner.shapesTouching(x0 - WatercourseRims.VIEW, z0 - WatercourseRims.VIEW,
                x0 + width + WatercourseRims.VIEW, z0 + length + WatercourseRims.VIEW);
        Column[][] columns = WatercourseFeature.columns(shapes, planner.terrain(), x0, z0, width, length);
        boolean[] kept = kept(columns, WatercourseRelief.of(planner, shape, step), step, x0, z0, width, length);

        int size = width * length;
        Brow brow = new Brow(x0, z0, width, length, new int[size], new int[size], new int[size], new boolean[size]);
        Arrays.fill(brow.low, 1);
        int side = random.nextBoolean() ? 1 : -1;
        boolean any = lean(planner, columns, kept, brow, step, side, key, random);
        // Now and then rock leans in from both sides, and otherwise the second side is only tried for want of the first.
        if (!any || random.nextInt(4) == 0) any |= lean(planner, columns, kept, brow, step, -side, key + 1, random);
        if (LOG_PLACEMENTS) LOGGER.info("Brow {} at the fall at {} {} {}, {} down", any, x0 + width / 2, step.above(), z0 + length / 2, step.drop());
        return any ? brow : null;
    }

    /** The columns no rock may be put over: upper water and falling water, and everything close to them. */
    private static boolean[] kept(Column[][] columns, FallRelief relief, Step step, int x0, int z0, int width, int length) {
        boolean[] kept = new boolean[width * length];
        for (int i = 0; i < width; i++) {
            for (int j = 0; j < length; j++) {
                Column column = columns[i + 1][j + 1];
                boolean wet = column.wet() && column.level() != step.below() || column.shaft();
                boolean spill = false;
                for (int[] side : SIDES) {
                    Column next = columns[i + 1 + side[0]][j + 1 + side[1]];
                    spill |= column.wet() && next.wet() && next.level() != column.level();
                }
                FallRelief.Face face = relief == null ? null : relief.face(x0 + i, z0 + j);
                kept[i * length + j] |= Math.abs(step.across(x0 + i, z0 + j)) < step.lip() * VIEW;
                if (!wet && !spill && (face == null || face.dry())) continue;
                for (int a = Math.max(0, i - DRY); a <= Math.min(width - 1, i + DRY); a++) {
                    for (int b = Math.max(0, j - DRY); b <= Math.min(length - 1, j + DRY); b++) kept[a * length + b] = true;
                }
            }
        }
        return kept;
    }

    /** Lets the cliff on one side of a fall lean out over the pool, and returns whether it had a cliff for that. */
    private static boolean lean(WatercoursePlanner planner, Column[][] columns, boolean[] kept, Brow brow, Step step,
                                int side, long key, SplittableRandom random) {
        double tall = 4.5 + random.nextDouble() * Math.min(4, step.drop() / 3.0);
        double thick = 2.2 + random.nextDouble() * 2;
        double half = 2.8 + random.nextDouble() * 2.8;
        double over = 2.4 + random.nextDouble() * 2.8;
        int pool = step.below();
        // The rock stands where the land behind the bank is highest, near the fall.
        int best = -1;
        double score = 0;
        for (int c = 0; c < kept.length; c++) {
            int i = c / brow.length;
            int j = c % brow.length;
            int x = brow.x0 + i;
            int z = brow.z0 + j;
            // Every second column will do; reading the land is slow.
            if ((x + z & 1) != 0 || step.across(x, z) * side < 0) continue;
            Column column = columns[i + 1][j + 1];
            double along = step.along(x, z);
            if (column.kind() != Kind.BANK || column.level() != pool || kept[c] || along < 1 || column.excess() < 2
                    || column.excess() > 6) {
                continue;
            }
            double ground = Math.min(planner.terrain().floor(x, z) - pool, tall + thick + 2);
            if (ground < HEADROOM + 1) continue;
            // Close to the fall and to the water, so the rock frames the one and reaches over the other.
            double worth = ground + 9 - 0.45 * along - 0.7 * column.excess() + 2 * WatercourseBanks.noise(key, x / 3.0, z / 3.0);
            if (worth > score) {
                score = worth;
                best = c;
            }
        }
        if (best < 0) return why("no cliff");
        // On lower ground the rock leans out lower down.
        int stands = planner.terrain().floor(brow.x0 + best / brow.length, brow.z0 + best % brow.length) - pool;
        tall = Math.max(HEADROOM + 1.5, Math.min(tall, stands + 1.5));
        int rx = best / brow.length;
        int rz = best % brow.length;
        // It leans towards the nearest water of the pool.
        double ax = 0;
        double az = 0;
        double near = Double.MAX_VALUE;
        for (int c = 0; c < kept.length; c++) {
            Column column = columns[c / brow.length + 1][c % brow.length + 1];
            if (column.kind() != Kind.WATER || column.level() != pool) continue;
            double dx = c / brow.length - rx;
            double dz = c % brow.length - rz;
            if (dx * dx + dz * dz >= near) continue;
            near = dx * dx + dz * dz;
            ax = dx;
            az = dz;
        }
        if (near > 49) return why("no water near");
        double far = Math.sqrt(near);
        ax /= far;
        az /= far;

        int[] low = new int[kept.length];
        int[] high = new int[kept.length];
        boolean[] root = new boolean[kept.length];
        Arrays.fill(low, 1);
        ArrayDeque<Integer> open = new ArrayDeque<>();
        for (int c = 0; c < kept.length; c++) {
            Column column = columns[c / brow.length + 1][c % brow.length + 1];
            if (kept[c] || column.level() != pool || column.kind() != Kind.WATER && column.kind() != Kind.BANK) continue;
            if (column.recessed()) continue;
            double dx = c / brow.length - rx;
            double dz = c % brow.length - rz;
            double out = dx * ax + dz * az;
            double off = Math.abs(dx * az - dz * ax) / half;
            double rough = WatercourseBanks.noise(key ^ 1, (brow.x0 + dx) / 2.7, (brow.z0 + dz) / 2.7);
            double fine = WatercourseBanks.noise(key ^ 2, (brow.x0 + dx) / 1.6, (brow.z0 + dz) / 1.6);
            double reach = (far + over) * (1 - Math.pow(off, 2.4)) + 1.1 * rough + 0.6 * fine;
            if (off > 1.15 || out > reach || out < -1.6) continue;
            double part = Math.max(0, out) / (far + over);
            double top = tall + thick * (1 - 0.7 * part * part) - 2.4 * off * off + 1.1 * rough + 0.5 * fine;
            double under = tall - 1.3 * (1 - part) * (1 - part) + 0.9 * fine + 0.7 * off;
            high[c] = pool + (int) Math.round(top);
            low[c] = Math.min(high[c], Math.max(pool + HEADROOM + 1, pool + (int) Math.round(under)));
            if (high[c] < low[c]) continue;
            if (out <= 0.5 && column.kind() == Kind.BANK && column.excess() > 1.5) {
                root[c] = true;
                open.add(c);
            }
        }
        // Only rock that hangs together with the root stays.
        boolean[] held = new boolean[kept.length];
        for (int c : open) held[c] = true;
        List<Integer> found = new ArrayList<>();
        while (!open.isEmpty()) {
            int c = open.poll();
            found.add(c);
            for (int[] step2 : SIDES) {
                int i = c / brow.length + step2[0];
                int j = c % brow.length + step2[1];
                if (i < 0 || j < 0 || i >= brow.width || j >= brow.length) continue;
                int n = i * brow.length + j;
                if (held[n] || low[n] > high[n] || low[n] > high[c] || high[n] < low[c]) continue;
                held[n] = true;
                open.add(n);
            }
        }
        long hanging = found.stream().filter(c -> !root[c]
                && columns[c / brow.length + 1][c % brow.length + 1].kind() == Kind.WATER).count();
        if (hanging < 4) return why("reaches over " + hanging + " only of " + found.size());
        for (int c : found) {
            if (brow.rock(c)) continue;
            brow.low[c] = low[c];
            brow.high[c] = high[c];
            brow.root[c] = root[c];
            Column column = columns[c / brow.length + 1][c % brow.length + 1];
            brow.floor[c] = pool + (int) Math.floor(Math.max(0, column.excess() - 1) * 0.6);
        }
        return true;
    }

    /** Notes why a formation was left out, when placements are logged. Always false, so it can be returned. */
    static boolean why(String reason) {
        if (LOG_PLACEMENTS) LOGGER.info("Left out: {}", reason);
        return false;
    }

    private static void write(WorldGenLevel level, Brow brow, Column column, BlockPos.MutableBlockPos pos, int x, int z) {
        int c = brow.at(x, z);
        if (c < 0) return;
        long seed = level.getSeed();
        Look look = look(seed, x, z);
        if (!brow.rock(c)) {
            fringe(level, brow, look, column, x, z);
            return;
        }
        int low = brow.low[c];
        int high = brow.high[c];
        if (brow.root[c]) {
            while (low > column.level() && !WatercourseFeature.holds(level.getBlockState(pos.set(x, low - 1, z)))) low--;
        } else if (column.kind() == Kind.BANK) {
            WatercourseFeature.clearAbove(level, pos.set(x, low, z), brow.floor[c] + 1, low - 1);
        }
        for (int y = low; y <= high; y++) {
            BlockState state = level.getBlockState(pos.set(x, y, z));
            if (!state.getFluidState().isEmpty()) return;
            level.setBlock(pos, rock(seed, look, x, y, z, natural(state), y >= high - 1 ? 1.4 : 1), Block.UPDATE_CLIENTS);
        }
        if (level.getBlockState(pos.set(x, high + 1, z)).isAir()) {
            level.setBlock(pos.set(x, high, z), Blocks.GRASS_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        if (!brow.root[c]) hang(level, look, x, low - 1, z, column.level() + 2);
    }

    /** Lets roots, vines or glow berries hang from rock, in groups, down to a height at the lowest. */
    private static void hang(WorldGenLevel level, Look look, int x, int top, int z, int lowest) {
        long seed = level.getSeed();
        double patch = WatercourseBanks.noise(seed ^ VINE_SALT, x / 3.2, z / 3.2);
        int roll = roll(seed ^ VINE_SALT, x, z);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, top, z);
        if (top < lowest || !level.getBlockState(pos).isAir()) return;
        if (patch > 0.22 && roll < 40 * look.hanging) {
            int length = 1 + roll % 5;
            int room = 0;
            while (room < length && top - room >= lowest && level.getBlockState(pos.setY(top - room)).isAir()) room++;
            for (int k = 0; k < room; k++) {
                Block vine = k == room - 1 ? Blocks.CAVE_VINES : Blocks.CAVE_VINES_PLANT;
                level.setBlock(pos.setY(top - k), vine.defaultBlockState().setValue(BlockStateProperties.BERRIES,
                        roll(seed ^ VINE_SALT + k, x, z) < 30), Block.UPDATE_CLIENTS);
            }
        } else if (roll < 30 * look.hanging) {
            grow(level, pos, Blocks.HANGING_ROOTS.defaultBlockState());
        } else if (look.flowers && roll > 95) {
            grow(level, pos, Blocks.SPORE_BLOSSOM.defaultBlockState());
        }
    }

    /** Vines over the edge of a brow, in the column beside it. */
    private static void fringe(WorldGenLevel level, Brow brow, Look look, Column column, int x, int z) {
        long seed = level.getSeed();
        if (WatercourseBanks.noise(seed ^ VINE_SALT + 9, x / 3.0, z / 3.0) < 0.45 - 0.3 * look.hanging) return;
        for (int[] side : SIDES) {
            int c = brow.at(x + side[0], z + side[1]);
            if (!brow.rock(c) || brow.root[c]) continue;
            int length = 2 + roll(seed ^ VINE_SALT + 8, x, z) % 5;
            vine(level, x, brow.high[c], z, Direction.getApproximateNearest(side[0], 0, side[1]), length, column.level() + 2);
            return;
        }
    }

    /**
     * Hangs a vine on the wall on one side of a column, from a height down. The rock behind it may still be missing
     * while chunks are carved, but it is there before anything looks at the vine again.
     */
    private static void vine(WorldGenLevel level, int x, int top, int z, Direction wall, int length, int lowest) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, top, z);
        BlockState vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(wall), true);
        for (int y = top; y > top - length && y >= lowest; y--) {
            if (!level.getBlockState(pos.setY(y)).isAir()) return;
            level.setBlock(pos, vine, Block.UPDATE_CLIENTS);
        }
    }

    // --- plants ---

    /** What grows on top of a bank near the water. */
    static void plant(WorldGenLevel level, Column column, BlockPos ground, BlockState top, long seed) {
        int x = ground.getX();
        int z = ground.getZ();
        Look look = look(seed, x, z);
        BlockPos above = ground.above();
        double cushion = 0.7 * WatercourseBanks.noise(seed ^ PLANT_SALT, x / 5.0, z / 5.0)
                + 0.3 * WatercourseBanks.noise(seed ^ PLANT_SALT, x / 2.2, z / 2.2);
        boolean cliff = cliff(column);
        boolean earth = Waterscape.isSoil(top) || WatercourseTheme.bandable(top) || top.is(Blocks.MOSSY_COBBLESTONE)
                || top.is(Blocks.PACKED_MUD) || top.is(Blocks.DRIPSTONE_BLOCK);
        if (earth && cushion + 0.5 * look.moss > 0.72) {
            level.setBlock(ground, Blocks.MOSS_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        int roll = roll(seed ^ PLANT_SALT, x, z);
        double thicket = WatercourseBanks.noise(seed ^ PLANT_SALT + 1, x / 4.2, z / 4.2);
        if (thicket > 0.2 && roll < 24 * look.standing) {
            boolean shore = ground.getY() <= column.level() + 1 && column.excess() <= 2.5;
            double kind = 0.5 + 0.5 * WatercourseBanks.noise(seed ^ PLANT_SALT + 2, x / 6.0, z / 6.0);
            if (shore && kind < look.leaves && roll < 8 && leaves(seed, x, z) && leaf(level, above, 1 + roll % 3, seed)) return;
            if (look.flowers && roll < 2 && grow(level, above, Blocks.FLOWERING_AZALEA.defaultBlockState())) return;
            if (roll < 3 && grow(level, above, Blocks.AZALEA.defaultBlockState())) return;
            if (roll % 3 == 0 && fern(level, above)) return;
            if (grow(level, above, Blocks.FERN.defaultBlockState())) return;
        }
        if (roll < 6 && !Waterscape.isSoil(top)) grow(level, above, Blocks.MOSS_CARPET.defaultBlockState());
    }

    /** How far apart groups of big leaves can stand, how wide one is, and one of how many places for a group has it. */
    private static final int LEAVES_APART = 48;
    private static final double LEAVES_WIDE = 3;
    private static final int LEAVES_SELDOM = 5;

    /** Whether big leaves grow in this place: in one small group here and there. */
    private static boolean leaves(long seed, int x, int z) {
        return Waterscape.group(seed ^ PLANT_SALT + 5, LEAVES_APART, LEAVES_WIDE, LEAVES_SELDOM, x, z);
    }

    /** Big leaves rooted in the shallows of a pool, and vines on the cliff beside it. Returns whether leaves grow here. */
    static boolean shallows(WorldGenLevel level, Column column, BlockPos surface, long seed) {
        int x = surface.getX();
        int z = surface.getZ();
        if (column.level() - column.bed() > 2 || !leaves(seed, x, z)) return false;
        if (roll(seed ^ PLANT_SALT + 3, x, z) >= 25) return false;
        boolean shore = false;
        for (Direction side : Direction.Plane.HORIZONTAL) shore |= level.getFluidState(surface.relative(side)).isEmpty();
        return shore && leaf(level, new BlockPos(x, column.bed() + 1, z), column.level() - column.bed() + 1, seed);
    }

    /** A big leaf on a stem, {@code height} blocks tall, through water or air. */
    private static boolean leaf(WorldGenLevel level, BlockPos foot, int height, long seed) {
        BlockState leaf = Blocks.BIG_DRIPLEAF.defaultBlockState();
        if (!leaf.canSurvive(level, foot)) return false;
        for (int k = 0; k <= height; k++) {
            BlockState state = level.getBlockState(foot.above(k));
            // One block more stays free over the leaf.
            if (!state.isAir() && !(k < height - 1 && state.is(Blocks.WATER) && state.getFluidState().isSource())) return false;
        }
        Direction facing = Direction.from2DDataValue(roll(seed ^ PLANT_SALT + 4, foot.getX(), foot.getZ()) & 3);
        for (int k = 0; k < height; k++) {
            BlockState part = k == height - 1 ? leaf : Blocks.BIG_DRIPLEAF_STEM.defaultBlockState();
            level.setBlock(foot.above(k), part.setValue(BlockStateProperties.HORIZONTAL_FACING, facing)
                    .setValue(BlockStateProperties.WATERLOGGED, level.getBlockState(foot.above(k)).is(Blocks.WATER)),
                    Block.UPDATE_CLIENTS);
        }
        return true;
    }

    private static boolean fern(WorldGenLevel level, BlockPos pos) {
        BlockState fern = Blocks.LARGE_FERN.defaultBlockState();
        if (!fern.canSurvive(level, pos) || !level.getBlockState(pos).isAir() || !level.getBlockState(pos.above()).isAir()) {
            return false;
        }
        DoublePlantBlock.placeAt(level, fern, pos, Block.UPDATE_CLIENTS);
        return true;
    }

    /** Puts a plant into open air where it holds, and returns whether it does. */
    private static boolean grow(WorldGenLevel level, BlockPos pos, BlockState plant) {
        if (!level.getBlockState(pos).isAir() || !plant.canSurvive(level, pos)) return false;
        level.setBlock(pos, plant, Block.UPDATE_CLIENTS);
        return true;
    }

    /** Lets vines hang down the rock beside a column no water falls in: over its cliffs and between strands of a fall. */
    static void vines(WorldGenLevel level, Column[][] field, int fx, int fz, int x, int z, long seed) {
        Column column = field[fx][fz];
        if (column.kind() == Kind.BANK && column.excess() > 5 || column.recessed() || column.shaft()) return;
        Look look = look(seed, x, z);
        if (WatercourseBanks.noise(seed ^ VINE_SALT + 2, x / 3.4, z / 3.4) < 0.6 - 0.3 * look.hanging) return;
        FallRelief.Face face = column.face();
        if (face != null) {
            for (int y = face.from(); y <= face.top(); y++) if (face.flows(y)) return;
        }
        int roll = roll(seed ^ VINE_SALT + 2, x, z);
        for (int s = 0; s < 4; s++) {
            int[] side = SIDES[s + roll & 3];
            Column wall = field[fx + side[0]][fz + side[1]];
            if (column.wet() && face == null && wall.wet() && wall.level() > column.level()) return;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int s = 0; s < 4; s++) {
            int[] side = SIDES[s + roll & 3];
            Column wall = field[fx + side[0]][fz + side[1]];
            if (wall.kind() == Kind.NONE) continue;
            Direction direction = Direction.getApproximateNearest(side[0], 0, side[1]);
            // The highest rock on that side that has air in front of it.
            int y = column.level() + 18;
            while (y > column.level() + 2 && !(level.getBlockState(pos.set(x, y, z)).isAir()
                    && WatercourseFeature.holds(level.getBlockState(pos.set(x + side[0], y, z + side[1]))))) y--;
            if (y < column.level() + 4) continue;
            vine(level, x, y - roll % 2, z, direction, 2 + roll % 6, column.level() + 2);
            return;
        }
    }

    // --- the grotto behind a fall ---

    /** Dresses the hollow behind a fall: mossy roof and back wall, and roots, vines and glow berries in groups. */
    static void grotto(WorldGenLevel level, Collection<BlockPos> air, long seed) {
        Set<BlockPos> space = Set.copyOf(air);
        int minX = air.iterator().next().getX() & ~15;
        int minZ = air.iterator().next().getZ() & ~15;
        for (BlockPos pos : air) {
            Look look = look(seed, pos.getX(), pos.getZ());
            for (Direction side : Direction.values()) {
                BlockPos wall = pos.relative(side);
                if (side == Direction.DOWN || space.contains(wall) || (wall.getX() & ~15) != minX || (wall.getZ() & ~15) != minZ) continue;
                BlockState state = level.getBlockState(wall);
                if (!WatercourseFeature.holds(state) || !Waterscape.isTerrain(state) && !Waterscape.isSoil(state)) continue;
                level.setBlock(wall, rock(seed, look, wall.getX(), wall.getY(), wall.getZ(), natural(state), 1), Block.UPDATE_CLIENTS);
            }
        }
        for (BlockPos pos : air) {
            int x = pos.getX();
            int z = pos.getZ();
            Look look = look(seed, x, z);
            if (!space.contains(pos.above())) {
                int lowest = pos.getY();
                while (space.contains(new BlockPos(x, lowest - 1, z))) lowest--;
                hang(level, look, x, pos.getY(), z, lowest + 1);
            }
            if (!level.getBlockState(pos).isAir() || roll(seed ^ VINE_SALT + 5 + pos.getY(), x, z) >= 14) continue;
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos wall = pos.relative(side);
                if (space.contains(wall) || !WatercourseFeature.holds(level.getBlockState(wall))) continue;
                grow(level, pos, Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(side), true));
                break;
            }
        }
    }

    /** A number from 0 to 99 for a position. */
    private static int roll(long seed, int x, int z) {
        return (int) ((WatercoursePlanner.mix(seed, x, z) >>> 1) % 100);
    }
}
