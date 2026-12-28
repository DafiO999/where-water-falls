package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;

import java.util.List;

/**
 * Holds the pool above each fall. Its bed rises towards the lip, so the water that spills is a block deep and falls
 * over solid rock, and rock closes part of the lip's width, more on one side than on the other. Without that a deep
 * pool cut off by the next lip stands there as an open box of water, and each corner of its edge needs a pillar to
 * keep the falling water from turning into sources.
 *
 * <p>Everything here follows from the shapes, so every chunk holds a pool the same way.
 */
final class WatercourseRims {
    /** The smallest drop whose pool is held like this. Over a single block the two waters touch. */
    static final int DROP = 2;
    private static final long RIM_SALT = 0x52696D7350303842L;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** Lips narrower than this stay open all the way. */
    private static final int NARROW = 5;
    /** The least and the most of a wide lip's width that rock closes. */
    private static final double CLOSED = 0.08;
    private static final double MOST_CLOSED = 0.42;
    /** How far from the middle of a lip the water it carries is looked for, and how far to either side of that. */
    private static final int NEAR = 4;
    private static final int WIDEST = 20;
    /** The most of a horseshoe's half circle, in degrees, that rock closes at either end. */
    private static final double ARM = 38;
    /** Path points above a horseshoe's own reach up to which its arms take the place of water. */
    private static final int ARM_SPAN = 4;
    /** The least of a lip's planned width that stays open, where less water than that reaches it. */
    private static final double OPEN = 0.42;

    /** Marks rock at a lip that stands a block above the water it holds: more than its water level, less than a block. */
    private static final double CROWN = 0.3;

    /**
     * The part of a lip its water pours over, as block coordinates across the course for a straight lip, or as degrees
     * to either side of its innermost point for a horseshoe.
     *
     * @param left  how far back from its straight line the first arm of a horseshoe holds no water, in blocks
     * @param right the same for its other arm
     */
    record Spill(double from, double to, int left, int right) {
        static final Spill ALL = new Spill(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);

        Spill(double from, double to) {
            this(from, to, 0, 0);
        }
    }

    private WatercourseRims() {}

    /** The furthest a straight lip swings out over the pool below, and how much of its half width that may be. */
    private static final double MOST_BOW = 3.4;
    private static final double BOW = 0.5;
    /** Path points left between the middle of a lip and the next step down. */
    private static final int BOW_ROOM = 6;

    /** Lets straight lips swing out in the middle, so a pool ends in the round rim of a basin and not along a line. */
    static List<Step> bowed(List<Step> steps, int count, WatercourseTheme[] theme) {
        List<Step> bowed = new java.util.ArrayList<>();
        for (int k = 0; k < steps.size(); k++) {
            Step step = steps.get(k);
            if (step.bowl() != null) {
                bowed.add(step);
                continue;
            }
            int room = (k + 1 < steps.size() ? steps.get(k + 1).index() : count) - step.index() - BOW_ROOM;
            boolean straight = step.style() != WatercourseShape.Style.HORSESHOE && step.style() != WatercourseShape.Style.FAN
                    && step.style() != WatercourseShape.Style.CHASM;
            float bow = 0;
            boolean basin = theme[step.index()] == WatercourseTheme.TRAVERTINE || theme[step.index()] == WatercourseTheme.CHERRY;
            if (straight && (step.drop() > DROP || basin) && room > 0) {
                long hash = WatercoursePlanner.mix(RIM_SALT, step.line(), (int) step.center());
                double much = 0.65 + 0.35 * ((hash >>> 40) / (double) (1 << 24));
                bow = (float) Math.min(room, Math.min(MOST_BOW, step.lip() * BOW) * much);
            }
            bowed.add(new Step(step.index(), step.alongX(), step.sign(), step.line(), step.center(), step.above(),
                    step.below(), step.style(), step.lip(), step.radius(), step.recess(), step.plunge(), bow, step.form()));
        }
        return List.copyOf(bowed);
    }

    /** How far a straight lip swings out at a place across the course: furthest near its middle, unevenly. */
    static double bow(Step step, double across) {
        if (step.bow() <= 0) return 0;
        double out = across / (step.lip() + 1);
        if (Math.abs(out) >= 1) return 0;
        double round = 1 - out * out;
        double uneven = WatercourseBanks.noise(RIM_SALT + step.line(), (across + step.center()) / 3.3, step.above() / 3.0);
        return Math.max(0, step.bow() * round * (1 + 0.35 * uneven));
    }

    /** The first coordinate along the course on the lower side of a straight lip, at a place across it. */
    static int front(Step step, double across) {
        return step.line() + step.sign() * (int) Math.floor(bow(step, across - step.center()) + 0.5);
    }

    /** How far the ledges below a wall reach out into the lower pool, for each block of its height. */
    private static final double STOUT = 0.24;
    private static final double MOST_STOUT = 4.2;
    /** The most a single block of those ledges stands out from them or back, in blocks of height. */
    private static final double JAGGED = 0.3;
    /** How far above lower water ground that holds higher water stands before it looks like a wall. */
    private static final int TALL = 3;
    /** The furthest from such a wall its ledges reach, and how many columns of it stand near for them to get there. */
    private static final int LEDGES = 4;
    private static final double BROAD = 5;
    /** The furthest from the water's edge ground is built up to ledges. */
    private static final double BESIDE = 3;
    /** How far around a piece of land {@link #lean} may have to look: its ledges, a column beside it, and one more. */
    static final int VIEW = LEDGES + 2;
    /** How far outside a piece of land a step can matter to it. */
    private static final int STEP_NEAR = 32;

    /**
     * Lets the rock that holds a pool come down to lower water in uneven ledges, along its whole height, so a pool
     * is held by a heavy, uneven rim and not by a sheet of rock. This goes by the walls that really stand there: where
     * falls follow each other closely the rock of one pool stands beside the pool two falls further down.
     *
     * @param raw   the columns as the shapes make them, {@code ring} columns further out than the land
     * @param field the finished columns, one further out than the land, which this changes
     * @param x0    the least x of the land, which is a chunk or any other piece
     */
    static void lean(List<WatercourseShape> shapes, WatercourseTerrain terrain, Column[][] raw, int ring,
                     Column[][] field, int x0, int z0) {
        int width = field.length - 2;
        int length = field[0].length - 2;
        boolean near = false;
        for (WatercourseShape shape : shapes) {
            if (shape.reworked()) return;
            for (Step step : shape.steps) {
                near |= step.style() == WatercourseShape.Style.CHASM && step.form().meets(x0, z0, width, length);
                near |= step.drop() >= DROP
                        && Math.abs(shape.xs[step.index()] - x0 - width / 2.0) <= STEP_NEAR + width / 2.0
                        && Math.abs(shape.zs[step.index()] - z0 - length / 2.0) <= STEP_NEAR + length / 2.0;
            }
        }
        if (!near) return;
        View view = new View(shapes, terrain, raw, ring, x0, z0, new Column[width + 2 * VIEW][length + 2 * VIEW]);
        for (int fx = 0; fx < field.length; fx++) {
            for (int fz = 0; fz < field[fx].length; fz++) {
                Column column = field[fx][fz];
                boolean pool = column.kind() == Kind.WATER && !column.recessed();
                if (!pool && (column.kind() != Kind.BANK || column.excess() > BESIDE)) continue;
                // Ground beside the upper water may slope down to the lower one, and is no wall itself then.
                int base = pool ? column.level() : (int) Math.floor(Math.min(column.level(), column.foot()));
                double high = ledge(view, column, base, x0 + fx - 1, z0 + fz - 1);
                if (high < 1 || base + high <= column.foot() || SpiralFalls.owns(shapes, x0 + fx - 1, z0 + fz - 1)
                        || LongRivers.owns(shapes, x0 + fx - 1, z0 + fz - 1)) continue;
                double top = base + Math.floor(high);
                // A cliff that already stands higher there isn't cut down to the ledge.
                field[fx][fz] = Column.bank(column.level(), column.excess(), pool ? 1 : column.ease(), top,
                        Math.max(column.stand(), top), column.sheer(), column.theme(), column.course())
                        .between(Math.max(column.stand(), top - WatercourseBanks.dyke(column.excess())), Math.max(column.top(), top));
            }
        }
    }

    /** The columns around a piece of land, worked out as they are asked for where the land itself didn't need them. */
    private record View(List<WatercourseShape> shapes, WatercourseTerrain terrain, Column[][] raw, int ring, int x0, int z0,
                        Column[][] more) {
        Column at(int x, int z) {
            int rx = x - x0 + ring;
            int rz = z - z0 + ring;
            if (rx >= 0 && rx < raw.length && rz >= 0 && rz < raw[rx].length) return raw[rx][rz];
            int mx = x - x0 + VIEW;
            int mz = z - z0 + VIEW;
            if (more[mx][mz] == null) more[mx][mz] = WatercourseFeature.classify(shapes, terrain, x, z);
            return more[mx][mz];
        }

        /** Whether the water of a column would leave it over a lip if rock didn't close that. */
        boolean held(Column column, int x, int z) {
            for (int[] side : SIDES) {
                Column beside = at(x + side[0], z + side[1]);
                if (beside.wet() && beside.level() <= column.level() - DROP) {
                    return closed(shapes, x, z, column.level(), terrain.seed());
                }
            }
            return false;
        }

        /** Whether water falls into a column or right beside it. */
        boolean landing(Column column, int x, int z) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    Column pool = at(x + dx, z + dz);
                    if (pool.kind() != Kind.WATER || pool.level() != column.level()) continue;
                    for (int[] side : SIDES) {
                        int sx = x + dx + side[0];
                        int sz = z + dz + side[1];
                        Column above = at(sx, sz);
                        if (above.kind() == Kind.WATER && above.level() >= column.level() + DROP
                                && !closed(shapes, sx, sz, above.level(), terrain.seed())) return true;
                    }
                }
            }
            return false;
        }
    }

    /** How far above {@code base} the ledges below a wall stand at a column, or 0 where there are none. */
    private static double ledge(View view, Column column, int base, int x, int z) {
        double distance = Double.MAX_VALUE;
        int wall = 0;
        int broad = 0;
        int toX = 0;
        int toZ = 0;
        for (int dx = -LEDGES; dx <= LEDGES; dx++) {
            for (int dz = -LEDGES; dz <= LEDGES; dz++) {
                double away = Math.sqrt(dx * dx + dz * dz);
                if (away > LEDGES || away == 0) continue;
                Column other = view.at(x + dx, z + dz);
                if (other.kind() == Kind.NONE || other.kind() == Kind.OUTLET || other.course() != column.course()) continue;
                int over = other.level() - base;
                if (other.kind() == Kind.WATER) {
                    if (over < TALL || !view.held(other, x + dx, z + dz)) continue;
                }
                if (over < TALL || other.kind() == Kind.BANK && (other.excess() > BESIDE || other.foot() < other.level())) {
                    continue;
                }
                broad++;
                if (away < distance || away == distance && over > wall) {
                    distance = away;
                    wall = over;
                    toX = dx;
                    toZ = dz;
                }
            }
        }
        if (wall == 0) return 0;
        long seed = view.terrain().seed();
        double rough = WatercourseBanks.noise(seed ^ RIM_SALT + 6, x / 3.9, z / 3.9);
        double fine = WatercourseBanks.noise(seed ^ RIM_SALT + 7, x / 1.9, z / 1.9);
        double reach = Math.min(MOST_STOUT, 1.2 + STOUT * wall) * (1 + 0.4 * rough) * Math.min(1, broad / BROAD);
        double part = (distance - 0.4) / (reach + 0.5);
        if (part >= 1) return 0;
        // A ledge stands only where all the rock between it and the wall does, or it would be a pillar.
        int way = Math.abs(toX) + Math.abs(toZ);
        for (int wx = 0, wz = 0; way > 0; way--) {
            Column between = view.at(x + wx, z + wz);
            if (between.kind() == Kind.WATER && between.level() < base + wall && stays(view, between, x + wx, z + wz)) return 0;
            if (Math.abs(toX - wx) > Math.abs(toZ - wz)) wx += Integer.signum(toX - wx);
            else wz += Integer.signum(toZ - wz);
        }
        double high = wall * (1 - Math.pow(part, 1.1 + 0.5 * rough)) + JAGGED * fine;
        // The first ledge stays under the wall's top, or the wall would only move.
        return Math.min(high, wall - 1);
    }

    /** Whether a column of a pool has to stay water: where a fall lands, at the next lip and in the pool's middle. */
    private static boolean stays(View view, Column column, int x, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Column beside = view.at(x + dx, z + dz);
                if (beside.kind() == Kind.WATER && beside.level() <= column.level() - DROP) return true;
            }
        }
        return view.landing(column, x, z) || !roomy(view.shapes(), x, z);
    }

    /** Whether a pool still leads past a column when that is rock. */
    private static boolean roomy(List<WatercourseShape> shapes, int x, int z) {
        for (int[] side : SIDES) if (sinks(shapes, x + 2 * side[0], z + 2 * side[1])) return false;
        for (WatercourseShape shape : shapes) {
            WatercourseShape.Probe probe = shape.nearest(x, z);
            if (probe == null || probe.inside() > 0) continue;
            double half = shape.half[probe.index()];
            if (probe.inside() + half < Math.max(1.6, 0.4 * half)) return false;
        }
        return true;
    }

    /** Whether a bank is rock that holds a pool at a lip, or leans on that rock. */
    private static boolean holding(Column column) {
        return column.kind() == Kind.BANK && column.excess() == 0;
    }

    /** Breaks up the rock at a lip with a few patches of what has weathered off it. */
    static void weather(WorldGenLevel level, Column column, BlockPos.MutableBlockPos pos, double near) {
        if (near <= 0 || !holding(column)) return;
        WatercourseTheme theme = column.theme();
        if (theme.bandsSoil() && theme != WatercourseTheme.COASTAL || theme == WatercourseTheme.TRAVERTINE
                || theme == WatercourseTheme.HOT_SPRING) return;
        long seed = level.getSeed();
        int x = pos.getX();
        int z = pos.getZ();
        int top = (int) Math.floor(column.foot()) + 1;
        for (int y = column.level() - (int) (MOST_STOUT * 2); y <= top; y++) {
            BlockState state = level.getBlockState(pos.setY(y));
            if (!state.is(Blocks.STONE) && !state.is(Blocks.ANDESITE) && !state.is(Blocks.TUFF)
                    && !state.is(Blocks.CALCITE)) continue;
            if (WatercourseBanks.noise(seed ^ RIM_SALT + 5, x / 2.4, y / 1.9, z / 2.4) < 0.5) continue;
            int roll = WatercourseBeds.patch(seed ^ RIM_SALT, 2.8, x, y, z);
            level.setBlock(pos, WatercourseBeds.fallen(level, pos, theme.boulder(roll)), Block.UPDATE_CLIENTS);
        }
    }

    /** How deep the pool above a step may be at a column: a block at the lip, and deeper further back. */
    static int depth(Step step, int x, int z, long seed) {
        if (step.drop() < DROP) return Integer.MAX_VALUE;
        double back = step.style() == WatercourseShape.Style.CHASM ? -step.past(x, z)
                : Math.max(-step.past(x, z), Math.abs(step.across(x, z)) - step.lip() - 1);
        if (back > 8) return Integer.MAX_VALUE;
        double uneven = 0.9 * WatercourseFloor.soft(seed ^ RIM_SALT, x, z);
        return Math.max(1, (int) Math.floor(back + 0.5 + (back > 1 ? uneven : 0)));
    }

    /**
     * What becomes of a water column beside lower water: a bed one block under its surface, or rock where its lip is
     * closed. Elsewhere its bed is evened out. Only the unchanged columns around it decide.
     */
    static Column hold(List<WatercourseShape> shapes, Column[][] raw, int rx, int rz, int x, int z, long seed) {
        Column column = raw[rx][rz];
        if (column.kind() != Kind.WATER || column.hole()) return column;
        boolean falls = false;
        for (int[] side : SIDES) {
            Column beside = raw[rx + side[0]][rz + side[1]];
            // Over a shaft the pool goes on as still water, so it has no lip there.
            if (!beside.wet() || beside.shaft() || beside.level() > column.level() - DROP) continue;
            falls = true;
        }
        if (!falls) return WatercourseFloor.even(raw, rx, rz);
        if (closed(shapes, x, z, column.level(), seed)) {
            double crown = WatercourseBanks.noise(seed ^ RIM_SALT + 1, x / 2.8, z / 2.8) > 0.12 ? CROWN : 0;
            return Column.bank(column.level(), 0, 1, column.level() + crown, column.level(), 0, column.theme(), column.course());
        }
        if (column.bed() >= column.level() - 1) return column;
        return new Column(Kind.WATER, column.level(), column.level() - 1, 0, 0, column.foot(), column.stand(), 0, column.roof(),
                column.under(), column.floor(), column.theme(), column.wide(), column.course())
                .between(column.stand(), column.top());
    }

    /** Whether a bank is rock at a lip with a block more on top, which carries nothing else. */
    static boolean crowned(Column column) {
        return column.kind() == Kind.BANK && column.foot() == column.level() + CROWN;
    }

    /** Puts a block on top of the rock that closes a lip where it is uneven. */
    static void crown(WorldGenLevel level, Column column, BlockPos.MutableBlockPos pos) {
        if (!crowned(column)) return;
        BlockState state = level.getBlockState(pos.setY(column.level()));
        if (!WatercourseFeature.holds(state) || !level.getBlockState(pos.setY(column.level() + 1)).isAir()) return;
        level.setBlock(pos, state, Block.UPDATE_CLIENTS);
        if (state.is(Blocks.GRASS_BLOCK)) {
            level.setBlock(pos.setY(column.level()), Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    static boolean sinks(List<WatercourseShape> shapes, int x, int z) {
        for (WatercourseShape shape : shapes) if (shape.sinkAt(x, z)) return true;
        return false;
    }

    /** Whether a column at a lip is part of the rock that closes it. */
    private static boolean closed(List<WatercourseShape> shapes, int x, int z, int level, long seed) {
        WatercourseShape best = null;
        WatercourseShape.Probe probe = null;
        for (WatercourseShape shape : shapes) {
            WatercourseShape.Probe candidate = shape.nearest(x, z);
            if (candidate != null && (probe == null || candidate.inside() < probe.inside())) {
                best = shape;
                probe = candidate;
            }
        }
        if (best == null || best.sinkAt(x, z)) return false;
        Step step = best.ahead(probe.index(), x, z);
        return step != null && step.above() == level && step.drop() >= DROP && beyond(best, step, x, z, seed) > 0
                && !best.onItsWay(step, x, z);
    }

    /** How far a column at a lip lies past the end of what is left open, in blocks across the course; 0 inside it. */
    private static double beyond(WatercourseShape shape, Step step, int x, int z, long seed) {
        Spill spill = spill(shape, step, seed);
        boolean round = step.style() == WatercourseShape.Style.HORSESHOE;
        double at = round ? angle(step, x, z) : step.alongX() ? z : x;
        double beyond = Math.max(0, Math.max(spill.from() - at, at - spill.to()));
        if (TravertineFalls.dams(shape, step)) {
            beyond = Math.max(beyond, TravertineFalls.beyond(shape, step, at, spill.from(), spill.to(), seed));
        }
        return round ? Math.toRadians(beyond) * step.radius() : beyond;
    }

    /** How many blocks thick the rock that closes a lip gets at the most. */
    private static final double THICK = 3.2;

    /**
     * Whether a column just behind the rock that closes a lip is rock too, so the pool ends there in an uneven shore
     * and not at a wall. Near the open part it always stays water.
     */
    static boolean shore(WatercourseShape shape, int index, int x, int z, long seed) {
        Step step = shape.ahead(index, x, z);
        if (step == null || step.drop() < DROP) return false;
        double back = -step.past(x, z);
        double thick = TravertineFalls.dams(shape, step) ? TravertineFalls.THICK : THICK;
        if (back < 1 || back > thick || Math.abs(step.across(x, z)) > step.lip() + 1) return false;
        double beyond = beyond(shape, step, x, z, seed);
        if (TravertineFalls.dams(shape, step)) {
            return TravertineFalls.body(back, beyond, x, z, seed) && !shape.onItsWay(step, x, z);
        }
        if (beyond <= 1) return false;
        double uneven = WatercourseBanks.noise(seed ^ RIM_SALT + 2, x / 3.1, z / 3.1);
        return back < 1 + Math.min(1, (beyond - 1) / 2) * (THICK - 1) * (0.45 + 0.8 * uneven);
    }

    /**
     * How far beside a horseshoe a column lies past the last water its arm holds, counted along the course; negative
     * where there is none to tell. Rock left standing out there would be a thin wall with a drop on both sides.
     */
    static double tip(WatercourseShape shape, Step step, int x, int z, long seed) {
        if (step.style() != WatercourseShape.Style.HORSESHOE || step.drop() < DROP) return Double.NEGATIVE_INFINITY;
        Spill spill = spill(shape, step, seed);
        int bare = step.across(x, z) < 0 ? spill.left() : spill.right();
        // The last block of rock beside the water stays.
        return bare <= 1 ? Double.NEGATIVE_INFINITY : step.along(x, z) + bare - 1;
    }

    /**
     * How far from its fall a column of the pool above a horseshoe lies, where the arm beside it ends and only ground
     * is left that comes down to the lower pool; 0 for every other column.
     */
    static double offArm(WatercourseShape shape, int index, int x, int z, long seed) {
        Step step = shape.ahead(index, x, z);
        if (step == null || tip(shape, step, x, z, seed) <= 0) return 0;
        // Further up the course has nothing to do with this pool, even where it bends past its arms.
        if (step.index() - index > ARM_SPAN + step.radius() + step.recess() || shape.onItsWay(step, x, z)) return 0;
        return Math.max(0.5, Math.hypot(step.along(x, z), step.across(x, z)) - step.radius());
    }

    /** How far beyond an arm water of a wide pool still counts as held by it, thicker than its rock ever gets. */
    private static final int BEHIND = 5;

    /** How many blocks back from the straight line of a horseshoe there is no water beside its arm. */
    private static int bare(WatercourseShape shape, Step step, Spill spill, int way) {
        for (int back = 0; back < step.radius(); back++) {
            for (int out : new int[]{1, BEHIND}) {
                int across = (int) Math.floor(step.center() + way * (step.radius() + out));
                int along = step.line() - step.sign() * (back + 1);
                int x = step.alongX() ? along : across;
                int z = step.alongX() ? across : along;
                double at = angle(step, x, z);
                boolean open = out == BEHIND || at >= spill.from() && at <= spill.to();
                if (open && level(shape, x, z) == step.above()) return back;
            }
        }
        return step.radius();
    }

    private static double angle(Step step, int x, int z) {
        return Math.toDegrees(Math.atan2(step.across(x, z), -step.along(x, z)));
    }

    private static Spill spill(WatercourseShape shape, Step step, long seed) {
        return shape.spills.computeIfAbsent(step, key -> work(shape, key, seed));
    }

    private static Spill work(WatercourseShape shape, Step step, long seed) {
        // Its islands part a savanna fall, and nothing else closes it.
        if (step.form() != null || step.bowl() != null) return Spill.ALL;
        long hash = WatercoursePlanner.mix(seed ^ RIM_SALT, step.alongX() ? step.line() : (int) step.center(),
                step.alongX() ? (int) step.center() : step.line());
        double much = (hash >>> 40) / (double) (1 << 24);
        double share = (hash >>> 16 & 0xFFFFFF) / (double) (1 << 24);
        if (step.style() == WatercourseShape.Style.HORSESHOE) {
            Spill open = new Spill(-90 + ARM * much, 90 - ARM * share);
            return new Spill(open.from(), open.to(), bare(shape, step, open, -1), bare(shape, step, open, 1));
        }
        // The water the lip carries, from the middle outwards.
        int middle = (int) Math.floor(step.center());
        int from = Integer.MAX_VALUE;
        for (int away = 0; away <= NEAR && from == Integer.MAX_VALUE; away++) {
            if (pours(shape, step, middle + away)) from = middle + away;
            else if (pours(shape, step, middle - away)) from = middle - away;
        }
        if (from == Integer.MAX_VALUE) return Spill.ALL;
        int to = from;
        while (middle - from < WIDEST && pours(shape, step, from - 1)) from--;
        while (to - middle < WIDEST && pours(shape, step, to + 1)) to++;
        int width = to - from + 1;
        if (width < NARROW) return new Spill(from, to);
        int closed = (int) Math.round(width * (CLOSED + (MOST_CLOSED - CLOSED) * much));
        closed = Math.clamp(width - (int) Math.ceil(OPEN * 2 * step.lip()), 0, closed);
        int first = (int) Math.round(closed * share);
        return new Spill(from + first, to - (closed - first));
    }

    /** Whether water stands above a straight lip at a place across the course, and below it in front of that. */
    private static boolean pours(WatercourseShape shape, Step step, int across) {
        int front = front(step, across + 0.5);
        int back = front - step.sign();
        return level(shape, step.alongX() ? back : across, step.alongX() ? across : back) == step.above()
                && level(shape, step.alongX() ? front : across, step.alongX() ? across : front) == step.below();
    }

    private static int level(WatercourseShape shape, int x, int z) {
        WatercourseShape.Probe probe = shape.nearest(x, z);
        return probe == null || probe.inside() > 0 ? Integer.MIN_VALUE : shape.spot(probe.index(), x, z).level();
    }

    /**
     * The rock a fall's water runs down: the heights under a lip's bed, down to the pool in front of it, or null where
     * a column is no lip. Over a recess the fall hangs free, and so does the water of a sinkhole's shaft. Where the
     * fall has a relief, that says what stands there, and this rock only reaches up to it.
     */
    static int[] face(List<WatercourseShape> shapes, Column[][] field, int fx, int fz, int x, int z) {
        Column column = field[fx][fz];
        if (column.kind() != Kind.WATER || column.recessed()) return null;
        int lowest = column.level();
        for (int[] side : SIDES) {
            Column beside = field[fx + side[0]][fz + side[1]];
            if (!beside.wet() || beside.level() > column.level() - DROP) continue;
            // Under the lip of a circle fall lies an open hall.
            if (beside.hole()) continue;
            if (sinks(shapes, x + side[0], z + side[1])) continue;
            lowest = Math.min(lowest, beside.level());
        }
        int highest = column.bed() - 1;
        if (column.face() != null) highest = Math.min(highest, column.face().from() - 1);
        return lowest + 1 <= highest ? new int[]{lowest + 1, highest} : null;
    }
}
