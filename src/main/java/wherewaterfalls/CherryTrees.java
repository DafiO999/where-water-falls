package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * Cherry trees that stand on the banks of the pools of {@link CherryFalls} and lean out over them, with their blossom hanging
 * low above the water. Each is grown for its own place: the trunk starts on firm ground, turns towards the water and carries a
 * crown or two that fill the room there is.
 *
 * <p>Their leaves are no different from those of any cherry tree. Each is told how far it is from the wood, and none is further
 * than leaves live, so they stay for as long as the trunk does.
 */
final class CherryTrees {
    private static final long SALT = 0x4368657272795472L;
    /** How likely one stands by a pool, and how far apart two of them are at least. */
    private static final double SHARE = 0.72;
    private static final double APART = 11;
    private static final int TRIES = 14;
    /** How many blocks from the wood a leaf may be. */
    private static final int LIVES = 6;
    /** Air between the lowest blossom and the water. */
    private static final int CLEAR = 2;

    private CherryTrees() {}

    static List<FallenTrees.Piece> plan(WatercoursePlanner planner, WatercourseShape shape) {
        var cell = shape.course.cell();
        var random = new SplittableRandom(WatercoursePlanner.mix(planner.terrain().seed() ^ SALT, cell.x(), cell.z()));
        List<FallenTrees.Piece> trees = new ArrayList<>();
        WoodLand land = new WoodLand(planner, shape);
        for (CherryFalls.Lay lay : shape.cherry.lays) {
            for (CherryFalls.Pool pool : lay.pools()) {
                var own = random.split();
                if (pool.length() < 7 || own.nextDouble() >= SHARE * Math.min(1, 0.5 + pool.length() / 24.0)) continue;
                for (int i = 0; i < TRIES; i++) {
                    FallenTrees.Piece tree = grow(land, shape, pool, own.split());
                    if (tree == null || planner.terrain().nearVillage(tree.x(), tree.z())) continue;
                    if (trees.stream().anyMatch(other -> Math.hypot(other.x() - tree.x(), other.z() - tree.z()) < APART)) continue;
                    trees.add(tree);
                    break;
                }
            }
        }
        return trees;
    }

    private static FallenTrees.Piece grow(WoodLand land, WatercourseShape shape, CherryFalls.Pool pool, SplittableRandom random) {
        int index = pool.from() + 2 + random.nextInt(Math.max(1, pool.length() - 4));
        int side = random.nextBoolean() ? 1 : -1;
        double wide = shape.half[index] + (side > 0 ? pool.right() : pool.left()) * 0.3 + 1 + 3 * random.nextDouble();
        double[] at = CherryFalls.beside(shape, index, side * wide);
        int x = (int) Math.floor(at[0]);
        int z = (int) Math.floor(at[1]);
        if (!land.built(x, z) || land.column(x, z).kind() != Kind.BANK || !land.own(x, z) || land.water(x, z) != WoodLand.DRY) return null;
        int ground = land.ground(x, z);
        if (ground < pool.level() || ground > pool.level() + 4) return null;
        for (Direction beside : Direction.Plane.HORIZONTAL) {
            int other = land.ground(x + beside.getStepX(), z + beside.getStepZ());
            if (land.water(x + beside.getStepX(), z + beside.getStepZ()) == WoodLand.DRY && Math.abs(other - ground) > 2) return null;
        }
        double wx = shape.xs[index] - x - 0.5;
        double wz = shape.zs[index] - z - 0.5;
        Direction out = Math.abs(wx) > Math.abs(wz) ? wx > 0 ? Direction.EAST : Direction.WEST : wz > 0 ? Direction.SOUTH : Direction.NORTH;
        Direction along = random.nextBoolean() ? out.getClockWise() : out.getCounterClockWise();

        Tree tree = new Tree(land, pool.level(), random);
        // The trunk goes up a little, then out over the water in turns, never far along without rising.
        int[] tip = {x, ground, z};
        if (!tree.up(tip, 2 + random.nextInt(3))) return null;
        int[] second = null;
        if (random.nextDouble() < 0.6) second = tip.clone();
        int lean = 1 + random.nextInt(2);
        for (int turn = 0; turn < 1 + lean; turn++) {
            Direction way = turn == 1 && random.nextDouble() < 0.35 ? along : out;
            if (!tree.over(tip, way, 1 + random.nextInt(2)) || !tree.up(tip, 1 + random.nextInt(turn == lean ? 3 : 2))) return null;
        }
        if (second != null) {
            Direction back = random.nextDouble() < 0.6 ? along.getOpposite() : out.getOpposite();
            if (!tree.over(second, back, 1 + random.nextInt(2)) || !tree.up(second, 2 + random.nextInt(2))) second = null;
        }
        tree.crown(tip, 3.1 + 1.2 * random.nextDouble());
        if (second != null) tree.crown(second, 2.5 + random.nextDouble());
        var blocks = tree.blocks();
        if (blocks == null) return null;
        return new FallenTrees.Piece(shape, FallenTrees.Form.STANDING, String.format(Locale.ROOT, "%d high with %d crowns", tip[1] - ground, second == null ? 1 : 2),
                x, ground, z, Math.atan2(-wz, -wx), blocks, new it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap());
    }

    /** One tree while it grows. */
    private static final class Tree {
        private final WoodLand land;
        private final int water;
        private final SplittableRandom random;
        private final Long2ObjectLinkedOpenHashMap<BlockState> wood = new Long2ObjectLinkedOpenHashMap<>();
        private final LongLinkedOpenHashSet leaves = new LongLinkedOpenHashSet();

        Tree(WoodLand land, int water, SplittableRandom random) {
            this.land = land;
            this.water = water;
            this.random = random;
        }

        private boolean log(int x, int y, int z, Direction.Axis axis) {
            if (!land.built(x, z) || !land.open(x, y, z)) return false;
            wood.putIfAbsent(BlockPos.asLong(x, y, z), Blocks.CHERRY_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, axis));
            return true;
        }

        boolean up(int[] tip, int count) {
            for (int i = 0; i < count; i++) if (!log(tip[0], ++tip[1], tip[2], Direction.Axis.Y)) return false;
            return true;
        }

        boolean over(int[] tip, Direction way, int count) {
            for (int i = 0; i < count; i++) {
                tip[0] += way.getStepX();
                tip[2] += way.getStepZ();
                if (!log(tip[0], tip[1], tip[2], way.getAxis())) return false;
            }
            return true;
        }

        /** Blossom around the end of a branch: a flat, ragged cushion with an open underside, and strands that hang from its rim. */
        void crown(int[] tip, double radius) {
            long shape = random.nextLong();
            for (int dx = -5; dx <= 5; dx++) {
                for (int dz = -5; dz <= 5; dz++) {
                    double away = Math.hypot(dx, dz) + 0.9 * WatercourseBanks.noise(shape, dx / 2.3, dz / 2.3);
                    for (int dy = -1; dy <= 3; dy++) {
                        double reach = switch (dy) {
                            case -1 -> radius - 0.5;
                            case 0 -> radius;
                            case 1 -> radius - 0.3;
                            case 2 -> radius - 1.2;
                            default -> radius - 2.6;
                        };
                        if (away > reach || dy == -1 && away < radius - 2.1) continue;
                        leaf(tip[0] + dx, tip[1] + dy, tip[2] + dz);
                    }
                    if (away <= radius - 0.4 && away > radius - 2 && random.nextDouble() < 0.42) {
                        int strand = 1 + random.nextInt(3);
                        for (int k = 0; k < strand; k++) if (!leaf(tip[0] + dx, tip[1] - 2 - k, tip[2] + dz)) break;
                    }
                }
            }
        }

        private boolean leaf(int x, int y, int z) {
            if (y <= water + CLEAR || !land.built(x, z) || !land.open(x, y, z) || y <= land.ground(x, z) + 1) return false;
            leaves.add(BlockPos.asLong(x, y, z));
            return true;
        }

        /** The wood, and every leaf that lives on it with how far it is from there. */
        Long2ObjectLinkedOpenHashMap<BlockState> blocks() {
            Long2IntOpenHashMap far = new Long2IntOpenHashMap();
            LongArrayFIFOQueue next = new LongArrayFIFOQueue();
            for (long log : wood.keySet()) {
                far.put(log, 0);
                next.enqueue(log);
            }
            while (!next.isEmpty()) {
                long at = next.dequeueLong();
                int away = far.get(at) + 1;
                if (away > LIVES) continue;
                for (Direction side : Direction.values()) {
                    long beside = BlockPos.offset(at, side);
                    if (!leaves.contains(beside) || far.containsKey(beside)) continue;
                    far.put(beside, away);
                    next.enqueue(beside);
                }
            }
            var blocks = new Long2ObjectLinkedOpenHashMap<>(wood);
            int kept = 0;
            for (long leaf : leaves) {
                if (wood.containsKey(leaf) || !far.containsKey(leaf)) continue;
                blocks.put(leaf, Blocks.CHERRY_LEAVES.defaultBlockState().setValue(LeavesBlock.DISTANCE, far.get(leaf)));
                kept++;
            }
            return kept < 40 ? null : blocks;
        }
    }
}
