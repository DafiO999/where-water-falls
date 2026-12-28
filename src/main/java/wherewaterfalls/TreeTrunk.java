package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.Arrays;
import java.util.SplittableRandom;

/**
 * One trunk that has come down, laid as the game lays its own fallen trees: straight along an axis, level, and with nothing
 * on it but a mushroom now and then. The land has to carry it on both sides of its middle. Where one side is higher, that end
 * is set into the ground.
 */
final class TreeTrunk {
    /** How likely a mushroom grows on a block of a trunk, as in the game. */
    private static final double MUSHROOM = 0.1;

    private final WoodLand land;
    private final WoodKind kind;

    private Direction way;
    private int x0;
    private int z0;
    private int thick;
    /** The number of its last block, counted from the root, and the lowest block over each. */
    int steps;
    int[] low;
    /** The first and the last place that carry it. */
    int from;
    int to;
    /** How many of its blocks would be in the ground, the most in a row that have nothing under them, and how deep it is there. */
    int buried;
    int hangs;
    int deep;

    final Long2ObjectLinkedOpenHashMap<BlockState> blocks = new Long2ObjectLinkedOpenHashMap<>();
    /** How many of its blocks lie in still and in falling water. */
    int still;
    int falling;

    TreeTrunk(WoodLand land, WoodKind kind) {
        this.land = land;
        this.kind = kind;
    }

    /** The axis a direction is closest to. */
    static Direction toward(double angle) {
        double dx = Math.cos(angle);
        double dz = Math.sin(angle);
        if (Math.abs(dx) >= Math.abs(dz)) return dx > 0 ? Direction.EAST : Direction.WEST;
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    /**
     * Lays the trunk down from its root. Returns false where the land isn't known or isn't this course's, and where rock would
     * cut the trunk in two.
     *
     * @param afloat whether water carries it, so it lies in its surface instead of on the bed
     */
    boolean lay(double x, double z, Direction way, int length, int thick, boolean afloat) {
        this.way = way;
        this.thick = thick;
        x0 = (int) Math.floor(x);
        z0 = (int) Math.floor(z);
        steps = Math.max(3, length) - 1;
        int[] rest = new int[steps + 1];
        for (int k = 0; k <= steps; k++) {
            rest[k] = Integer.MIN_VALUE;
            for (int i = 0; i < thick; i++) {
                int cx = x(k, i);
                int cz = z(k, i);
                if (!allowed(cx, cz)) return false;
                int water = land.water(cx, cz);
                int here = land.height(cx, cz) + 1;
                rest[k] = Math.max(rest[k], afloat && water != WoodLand.DRY ? Math.max(here, water) : here);
            }
        }
        int root = Integer.MIN_VALUE;
        int tip = Integer.MIN_VALUE;
        for (int k = 0; k <= steps; k++) {
            if (2 * k <= steps) root = Math.max(root, rest[k]);
            if (2 * k >= steps) tip = Math.max(tip, rest[k]);
        }
        int y = Math.min(root, tip);
        low = new int[steps + 1];
        Arrays.fill(low, y);
        from = -1;
        int row = 0;
        for (int k = 0; k <= steps; k++) {
            if (rest[k] > y) buried++;
            if (rest[k] < y) {
                hangs = Math.max(hangs, ++row);
                deep = Math.max(deep, y - rest[k]);
                continue;
            }
            row = 0;
            if (from < 0) from = k;
            to = k;
        }
        for (int k = 1, parts = rest[0] > y ? 0 : 1; k <= steps; k++) {
            if (rest[k] <= y && rest[k - 1] > y && ++parts > 1) return false;
        }
        return true;
    }

    private boolean allowed(int x, int z) {
        if (!land.built(x, z) || !land.own(x, z) || land.odd(x, z)) return false;
        Column column = land.column(x, z);
        return column.kind() != Kind.OUTLET && !column.recessed();
    }

    int x(int k) {
        return x0 + k * way.getStepX();
    }

    int z(int k) {
        return z0 + k * way.getStepZ();
    }

    private int x(int k, int side) {
        return x(k) + (way.getAxis() == Direction.Axis.Z ? side : 0);
    }

    private int z(int k, int side) {
        return z(k) + (way.getAxis() == Direction.Axis.X ? side : 0);
    }

    /** Draws the trunk where it lies. */
    void draw() {
        BlockState log = kind.along(way.getAxis());
        for (int k = 0; k <= steps; k++) {
            for (int i = 0; i < thick; i++) {
                for (int j = 0; j < thick; j++) {
                    int x = x(k, i);
                    int y = low[k] + j;
                    int z = z(k, i);
                    if (land.solid(x, y, z)) continue;
                    blocks.put(BlockPos.asLong(x, y, z), log);
                    byte fluid = land.fluid(x, y, z);
                    if (fluid == WoodLand.STILL) still++;
                    else if (fluid > 0) falling++;
                }
            }
        }
    }

    /** Lets a mushroom grow on it here and there. */
    void mushrooms(SplittableRandom random) {
        for (int k = 0; k <= steps; k++) {
            boolean grows = random.nextDouble() < MUSHROOM;
            BlockState mushroom = (random.nextInt(3) < 2 ? Blocks.RED_MUSHROOM : Blocks.BROWN_MUSHROOM).defaultBlockState();
            int y = low[k] + thick;
            if (grows && blocks.containsKey(BlockPos.asLong(x(k), y - 1, z(k))) && dry(land, x(k), y, z(k))) {
                blocks.put(BlockPos.asLong(x(k), y, z(k)), mushroom);
            }
        }
    }

    /** The stump it broke off, a few blocks behind its root, if there is ground for one. */
    boolean stump(SplittableRandom random) {
        int away = -2 - random.nextInt(2);
        for (int i = 0; i < thick; i++) {
            int x = x(away, i);
            int z = z(away, i);
            if (!allowed(x, z) || land.water(x, z) != WoodLand.DRY) return false;
            int y = land.height(x, z) + 1;
            if (Math.abs(y - low[0]) > 2 || !dry(land, x, y, z)) return false;
        }
        for (int i = 0; i < thick; i++) {
            for (int j = 0; j < thick; j++) {
                int x = x(away - j, i);
                int z = z(away - j, i);
                if (!allowed(x, z) || land.water(x, z) != WoodLand.DRY) continue;
                blocks.put(BlockPos.asLong(x, land.height(x, z) + 1, z), kind.along(Direction.Axis.Y));
            }
        }
        return true;
    }

    /** Whether a place is open and no water stands or runs in it or right beside it. */
    static boolean dry(WoodLand land, int x, int y, int z) {
        if (!land.open(x, y, z)) return false;
        for (Direction way : Direction.values()) {
            if (land.fluid(x + way.getStepX(), y + way.getStepY(), z + way.getStepZ()) != 0) return false;
        }
        return true;
    }

    /** Remembers the trunk as ground for the next one laid over it. */
    void pile() {
        for (var entry : blocks.long2ObjectEntrySet()) {
            if (!entry.getValue().hasProperty(RotatedPillarBlock.AXIS)) continue;
            long at = entry.getLongKey();
            land.pile(BlockPos.getX(at), BlockPos.getY(at), BlockPos.getZ(at));
        }
    }
}
