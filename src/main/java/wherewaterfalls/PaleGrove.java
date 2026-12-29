package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * The pale oaks that stand close around a {@link PaleHollow} and lean out over it, the moss that hangs from their leaves and from the
 * rock before the falling water, and now and then a trunk that came down into the pool.
 *
 * <p>Each tree is grown for its own place, as thick and as crooked as the garden's own. None of them has a heart: whatever walks at
 * night here belongs to the trees the game plants itself.
 */
final class PaleGrove {
    private static final long STRANDS = 50;
    /** How far apart two trunks stand, and how often a place for one is looked for. */
    private static final double APART = 6.5;
    private static final int TRIES = 40;
    /** How many blocks from the wood a leaf may be. */
    private static final int LIVES = 6;
    private static final int LARGEST = 6;
    private static final double FALLEN = 0.45;

    /** All there is of it, in the order it is built: wood, leaves, then moss from the top of each strand down. */
    final Long2ObjectLinkedOpenHashMap<BlockState> blocks = new Long2ObjectLinkedOpenHashMap<>();
    int trees;
    boolean fallen;
    private final PaleHollow hollow;
    private final List<double[]> stands = new ArrayList<>();
    private final List<int[]> strands = new ArrayList<>();

    PaleGrove(PaleHollow hollow) {
        this.hollow = hollow;
        var random = new SplittableRandom(hollow.seed ^ STRANDS);
        // One or two at the edge, whose crowns hang down before the water, and some around the pool.
        int first = random.nextBoolean() ? 1 : -1;
        SplittableRandom own = random.split();
        boolean stands = edge(first, own);
        if (!stands || own.nextDouble() < 0.6) edge(-first, own);
        around(2 + own.nextInt(3), own);
        SplittableRandom wood = random.split();
        if (wood.nextDouble() < FALLEN) trunk(wood);
        rock();
        for (int[] strand : strands) hang(strand);
    }

    // --- trees ---

    private boolean clear(double x, double z) {
        for (double[] stand : stands) if (Math.hypot(stand[0] - x, stand[1] - z) < APART) return false;
        return true;
    }

    /** A place for a trunk of two by two blocks: the height it starts at, or {@link PaleHollow#NONE}. */
    private int foot(int x, int z) {
        int least = Integer.MAX_VALUE;
        int most = Integer.MIN_VALUE;
        for (int dx = 0; dx < 2; dx++) {
            for (int dz = 0; dz < 2; dz++) {
                int c = hollow.index(x + dx, z + dz);
                if (c < 0 || hollow.wet(c) || hollow.under[c] != PaleHollow.NONE || hollow.off[c] < 1.2 || hollow.off[c] > PaleHollow.AROUND) return PaleHollow.NONE;
                least = Math.min(least, hollow.ground(c));
                most = Math.max(most, hollow.ground(c));
            }
        }
        return most - least > 1 ? PaleHollow.NONE : least;
    }

    private double[] place(double u, double v) {
        var site = hollow.site;
        return new double[]{site.x() - hollow.sin * u + hollow.cos * v, site.z() + hollow.cos * u + hollow.sin * v};
    }

    /** A tree beside the lip, bent over so that its crown hangs down before the falling water. */
    private boolean edge(int side, SplittableRandom random) {
        for (int i = 0; i < 3 * TRIES; i++) {
            double[] at = place(side * (hollow.lipHalf + 1.5 + (3.4 + 0.02 * i) * random.nextDouble()), -4.5 + 5 * random.nextDouble());
            double[] to = place(side * hollow.lipHalf * 0.35, 2 + random.nextDouble());
            int x = (int) Math.floor(at[0]);
            int z = (int) Math.floor(at[1]);
            int foot = foot(x, z);
            if (foot == PaleHollow.NONE || foot < hollow.site.lip() - 2 || foot > hollow.site.lip() + 4 || !clear(x, z)) continue;
            int straight = Math.max(2, hollow.site.lip() + 3 - foot) + random.nextInt(2);
            if (grow(x, foot, z, to, straight, 5, 3.7 + 0.9 * random.nextDouble(), random.split())) return true;
        }
        return false;
    }

    /** Trees on the shore of the pool, on all sides of it. */
    private void around(int count, SplittableRandom random) {
        double middle = hollow.across - 1;
        for (int i = 0; i < TRIES && count > 0; i++) {
            double angle = (random.nextDouble() - 0.5) * 1.55 * Math.PI;
            double out = 2.5 + 4.5 * random.nextDouble();
            double[] at = place((hollow.along + out) * Math.sin(angle), middle + (hollow.across + out) * Math.cos(angle));
            int x = (int) Math.floor(at[0]);
            int z = (int) Math.floor(at[1]);
            int foot = foot(x, z);
            if (foot == PaleHollow.NONE || foot > hollow.pool + 7 || !clear(x, z)) continue;
            int straight = Math.max(3, hollow.pool + 4 - foot) + random.nextInt(3);
            if (!grow(x, foot, z, place(0, middle), straight, 1 + random.nextInt(3), 3.3 + 1.1 * random.nextDouble(), random.split())) continue;
            count--;
        }
    }

    /**
     * Grows one tree, or nothing where it has no room.
     *
     * @param to       what it leans towards
     * @param straight how many blocks its trunk goes up before it leans
     * @param lean     how many blocks it leans over at the most, one for each it goes up
     */
    private boolean grow(int x, int foot, int z, double[] to, int straight, int lean, double wide, SplittableRandom random) {
        var wood = new LongLinkedOpenHashSet();
        int cx = x;
        int cz = z;
        int y = foot;
        for (int k = 0; k < straight + lean; k++) {
            if (k >= straight) {
                double dx = to[0] - cx - 1;
                double dz = to[1] - cz - 1;
                if (Math.hypot(dx, dz) < 2) break;
                // Mostly along the longer way, so it bends in turns.
                boolean first = random.nextDouble() * (Math.abs(dx) + Math.abs(dz)) < Math.abs(dx);
                if (first) cx += dx > 0 ? 1 : -1;
                else cz += dz > 0 ? 1 : -1;
            }
            y++;
            for (int dx = 0; dx < 2; dx++) {
                for (int dz = 0; dz < 2; dz++) {
                    int c = hollow.index(cx + dx, cz + dz);
                    if (c < 0 || k > 1 && y <= solid(c)) return false;
                    if (k >= straight || y > hollow.ground(c)) wood.add(BlockPos.asLong(cx + dx, y, cz + dz));
                }
            }
        }
        var leaves = new LongLinkedOpenHashSet();
        long ragged = random.nextLong();
        for (int dx = -LARGEST; dx <= LARGEST + 1; dx++) {
            for (int dz = -LARGEST; dz <= LARGEST + 1; dz++) {
                int c = hollow.index(cx + dx, cz + dz);
                if (c < 0) continue;
                double away = Math.hypot(dx - 0.5, dz - 0.5) + 0.8 * WatercourseBanks.noise(ragged, dx / 2.4, dz / 2.4);
                int lowest = PaleHollow.NONE;
                // Flat and broad on top, with its rim hanging lower than its middle.
                for (int dy = 1; dy >= -1; dy--) {
                    double reach = dy == 1 ? wide - 1.5 : dy == 0 ? wide : wide + 0.3;
                    if (away > reach || dy == -1 && away < 1.6) continue;
                    if (leaf(leaves, c, y + dy)) lowest = y + dy;
                }
                if (lowest == PaleHollow.NONE) continue;
                double droops = WatercourseBanks.noise(ragged + 1, dx / 2.0, dz / 2.0);
                for (int k = 0; k < 2 && away > wide - 1.9 && droops > 0.12 + 0.3 * k; k++) if (leaf(leaves, c, lowest - 1)) lowest--;
                strands.add(new int[]{c, lowest - 1, 0});
            }
        }
        // Every leaf that lives on the wood, with how far it is from there.
        var far = new Long2IntOpenHashMap();
        var next = new LongArrayFIFOQueue();
        for (long log : wood) {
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
        for (long log : wood) blocks.put(log, PaleRock.log());
        for (long leaf : leaves) {
            if (!wood.contains(leaf) && far.containsKey(leaf)) blocks.putIfAbsent(leaf, PaleRock.leaves().setValue(LeavesBlock.DISTANCE, far.get(leaf)));
        }
        stands.add(new double[]{x, z});
        trees++;
        return true;
    }

    /** The highest block of a column that is rock, earth or water. */
    private int solid(int c) {
        int top = hollow.wet(c) ? Math.max(hollow.level[c], hollow.spill[c]) : hollow.ground(c);
        return Math.max(top, hollow.stoneTop[c]);
    }

    private boolean leaf(LongLinkedOpenHashSet leaves, int c, int y) {
        if (y <= solid(c) + 1) return false;
        leaves.add(BlockPos.asLong(hollow.x(c), y, hollow.z(c)));
        return true;
    }

    // --- moss ---

    /** Moss below the rock that hangs over, and below the stones in the lip. */
    private void rock() {
        for (int c = 0; c < hollow.level.length; c++) {
            if (hollow.stone[c] != PaleHollow.NONE) strands.add(new int[]{c, hollow.stone[c] - 1, 1});
            else if (hollow.under[c] != PaleHollow.NONE && hollow.shore[c] < 1.5) strands.add(new int[]{c, hollow.roof[c], 2});
        }
    }

    /**
     * One strand, if any hangs there. They hang in groups, those in a group about as long as each other but none quite so, and
     * between the groups it is open.
     */
    private void hang(int[] strand) {
        int c = strand[0];
        int from = strand[1];
        int x = hollow.x(c);
        int z = hollow.z(c);
        // A leaf too far from the wood was left out, and nothing hangs from it.
        if (strand[2] == 0 && !blocks.containsKey(BlockPos.asLong(x, from + 1, z))) return;
        int floor = strand[2] == 2 ? hollow.under[c] : solid(c) + 2;
        // Under a crown the rock below may be a stone of the lip, and falling water would wash it away.
        if (strand[2] == 1) floor = hollow.pool + 2;
        int room = from - floor + 1;
        if (room < 1 || strand[2] == 1 && hollow.spill[c] != PaleHollow.NONE) return;
        long hash = WatercoursePlanner.mix(hollow.seed + STRANDS, x, z);
        double group = 0.75 * hollow.noise(STRANDS + 1, c, 3.1) + 0.35 * hollow.noise(STRANDS + 2, c, 1.4);
        double past = hollow.past(c);
        boolean before = past > 0 && past < 4.5 && Math.abs(hollow.u(c)) < hollow.lipHalf + 1.5;
        double dense = strand[2] == 1 ? 0.6 : strand[2] == 2 ? 0.42 : before ? 0.5 : 0.24;
        if (RiverFlora.part(hash, 0) > dense + 0.8 * group) return;
        double much = Math.pow(RiverFlora.part(hash, 1), 1.25);
        double most = strand[2] == 0 && !before ? Math.min(room, 7) : room;
        int length = 1 + (int) ((most - 0.4) * Math.clamp(0.12 + 0.72 * much + 0.5 * group, 0.0, 0.98));
        for (int k = 0; k < length; k++) {
            long at = BlockPos.asLong(x, from - k, z);
            if (blocks.containsKey(at)) {
                // Another crown hangs there.
                if (k > 0) blocks.put(BlockPos.asLong(x, from - k + 1, z), PaleRock.strand(true));
                return;
            }
            blocks.put(at, PaleRock.strand(k == length - 1));
        }
    }

    // --- a fallen trunk ---

    /** A trunk that lies level on the shore and out over the water, as the game's own fallen trees lie, with its stump behind it. */
    private void trunk(SplittableRandom random) {
        for (int i = 0; i < 3 * TRIES; i++) {
            Direction way = Direction.from2DDataValue(random.nextInt(4));
            int c = random.nextInt(hollow.level.length);
            if (hollow.wet(c) || hollow.shore[c] > 4.5 || hollow.ground(c) != hollow.pool) continue;
            int x = hollow.x(c);
            int z = hollow.z(c);
            int length = 5 + random.nextInt(4);
            int over = 0;
            int lies = 0;
            boolean fits = clear(x, z);
            for (int k = 0; k < length && fits; k++) {
                int n = hollow.index(x + k * way.getStepX(), z + k * way.getStepZ());
                fits = n >= 0 && hollow.stone[n] == PaleHollow.NONE && hollow.spill[n] == PaleHollow.NONE && hollow.under[n] == PaleHollow.NONE
                        && solid(n) == hollow.pool && !blocks.containsKey(BlockPos.asLong(hollow.x(n), hollow.pool + 1, hollow.z(n)));
                if (!fits) break;
                if (hollow.wet(n)) over++;
                else if (over == 0) lies++;
            }
            int s = hollow.index(x - 3 * way.getStepX(), z - 3 * way.getStepZ());
            // More of it on land than over the water, or it would tip.
            if (!fits || over < 2 || lies < over || s < 0 || hollow.wet(s) || Math.abs(hollow.ground(s) - hollow.pool) > 1 || hollow.under[s] != PaleHollow.NONE) continue;
            for (int k = 0; k < length; k++) {
                int lx = x + k * way.getStepX();
                int lz = z + k * way.getStepZ();
                blocks.put(BlockPos.asLong(lx, hollow.pool + 1, lz), PaleRock.log().setValue(RotatedPillarBlock.AXIS, way.getAxis()));
                if (hollow.noise(STRANDS + 5, hollow.index(lx, lz), 2.2) > -0.05) blocks.putIfAbsent(BlockPos.asLong(lx, hollow.pool + 2, lz), PaleRock.carpet());
            }
            blocks.putIfAbsent(BlockPos.asLong(hollow.x(s), hollow.ground(s) + 1, hollow.z(s)), PaleRock.log());
            fallen = true;
            return;
        }
    }
}
