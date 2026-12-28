package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Draws rings of weathered rock that lie flat, breaking the surface of a pool or half sunk in the ground. Each is a line led around by its own seed and thickened into rock. {@link RockArcs} finds places for them beside the water of the
 * surface, and {@link CaveRings} in the halls of underground rivers.
 */
final class RockRings {
    static final double FULL = 2 * Math.PI;
    private static final Direction[] SIDES = Direction.values();

    /** Whether a block needs nothing to hold it, being in the ground or in the rock around a cave. */
    interface Anchor {
        boolean holds(int x, int y, int z);
    }

    /** The ground of a column. */
    interface Ground {
        int at(double x, double z);
    }

    /** The heights of the rock in each column. */
    final Long2ObjectOpenHashMap<IntArrayList> blocks = new Long2ObjectOpenHashMap<>();
    /** The middle and the size of the ring drawn last. */
    private double x;
    private double y;
    private double z;
    private double radius;
    private double stretch;
    private double axis;
    private double tilt;
    private double tiltTo;
    private double thick;
    private double wave;
    private final long noise;
    private final SplittableRandom random;

    RockRings(SplittableRandom random) {
        this.random = random;
        noise = random.nextLong();
    }

    /** Sets where the next ring lies: its middle, its radius and how far it leans, in radians. */
    RockRings at(double x, double y, double z, double radius, double tilt) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.radius = radius;
        this.tilt = tilt;
        tiltTo = FULL * random.nextDouble();
        stretch = 1 + 0.22 * random.nextDouble();
        axis = Math.PI * random.nextDouble();
        thick = 0.72 + 0.05 * radius + 0.25 * random.nextDouble();
        wave = 0.35 + 0.05 * radius;
        return this;
    }

    /** The point of the ring's line in a direction: x, y and z. */
    double[] point(double angle) {
        double along = Math.cos(angle - axis) / stretch;
        double across = Math.sin(angle - axis) * stretch;
        double r = radius / Math.sqrt(along * along + across * across) * (1 + 0.16 * around(0, angle));
        double lean = Math.cos(angle - tiltTo);
        // A ring that leans is seen shorter from above.
        double flat = r * (1 - lean * lean * (1 - Math.cos(tilt)));
        return new double[]{x + flat * Math.cos(angle), y + r * lean * Math.sin(tilt) + wave * around(1, angle), z + flat * Math.sin(angle)};
    }

    /** Noise that comes back to where it began after a full turn. */
    private double around(int kind, double angle) {
        return WatercourseBanks.noise(noise + kind, 1.3 * Math.cos(angle) + 7, 1.3 * Math.sin(angle) + 7);
    }

    /**
     * Lays the ring.
     *
     * @param gap  the direction in which it is broken, and {@code open} how far to both sides, or 0
     * @param flat how thick it is for its breadth
     */
    RockRings ring(double gap, double open, double flat) {
        int steps = Math.max(12, (int) Math.ceil(FULL * radius * 2.2));
        List<double[]> line = new ArrayList<>();
        for (int i = 0; i <= steps; i++) {
            double angle = FULL * i / steps;
            double size = thick * (1 + 0.32 * around(2, angle));
            if (open > 0) {
                double off = Math.abs(Math.IEEEremainder(angle - gap, FULL)) - open;
                if (off < 0) continue;
                // The broken ends are worn thin.
                size *= Math.clamp(0.6 + off * radius * 0.16, 0.0, 1.0);
            }
            double[] at = point(angle);
            line.add(new double[]{at[0], at[1], at[2], Math.max(0.75, size)});
        }
        tube(line, 1.15, flat);
        return this;
    }

    /** Lays a few pieces that broke off on the ground around a place. */
    void fallen(double px, double pz, double around, Ground ground) {
        for (int left = 1 + random.nextInt(3); left > 0; left--) {
            double bx = px + (random.nextDouble() - 0.5) * around;
            double bz = pz + (random.nextDouble() - 0.5) * around;
            int floor = ground.at(bx, bz);
            if (floor == Integer.MIN_VALUE) continue;
            double turn = Math.PI * random.nextDouble();
            double size = 0.8 + 0.6 * random.nextDouble();
            tube(List.of(new double[]{bx - Math.cos(turn) * 0.8, floor + 0.9, bz - Math.sin(turn) * 0.8, size},
                    new double[]{bx + Math.cos(turn) * 0.8, floor + 0.9, bz + Math.sin(turn) * 0.8, size}), 1, 1);
        }
    }

    /** Thickens a line of points, each an x, a y, a z and a size, into rock. */
    private void tube(List<double[]> line, double broad, double flat) {
        for (double[] point : line) {
            double wide = (point[3] + 0.35) * broad;
            double tall = (point[3] + 0.35) * flat;
            for (int bx = floor(point[0] - wide); bx <= floor(point[0] + wide); bx++) {
                for (int bz = floor(point[2] - wide); bz <= floor(point[2] + wide); bz++) {
                    double dx = (bx + 0.5 - point[0]) / broad;
                    double dz = (bz + 0.5 - point[2]) / broad;
                    if (dx * dx + dz * dz > (point[3] + 0.35) * (point[3] + 0.35)) continue;
                    for (int by = floor(point[1] - tall); by <= floor(point[1] + tall); by++) {
                        double dy = (by + 0.5 - point[1]) / flat;
                        double size = point[3] + 0.3 * WatercourseBanks.noise(noise + 5, bx / 1.9, by / 1.9, bz / 1.9);
                        if (dx * dx + dy * dy + dz * dz <= size * size) RockArcs.put(blocks, bx, by, bz);
                    }
                }
            }
        }
    }

    /**
     * Takes out crumbs and whatever nothing holds.
     *
     * @return the share of the rock that is left
     */
    double settle(Anchor anchor) {
        LongOpenHashSet all = new LongOpenHashSet();
        blocks.forEach((Long key, IntArrayList column) -> column.forEach((int by) -> all.add(BlockPos.asLong((int) (key >> 32), by, key.intValue()))));
        LongOpenHashSet held = new LongOpenHashSet();
        LongArrayList open = new LongArrayList();
        LongOpenHashSet crumbs = new LongOpenHashSet();
        all.forEach((long at) -> {
            int beside = 0;
            for (Direction side : SIDES) if (all.contains(BlockPos.offset(at, side))) beside++;
            if (anchor.holds(BlockPos.getX(at), BlockPos.getY(at), BlockPos.getZ(at))) {
                held.add(at);
                open.add(at);
            } else if (beside < 2) {
                crumbs.add(at);
            }
        });
        all.removeAll(crumbs);
        int size = all.size();
        for (int i = 0; i < open.size(); i++) {
            for (Direction side : SIDES) {
                long next = BlockPos.offset(open.getLong(i), side);
                if (all.contains(next) && held.add(next)) open.add(next);
            }
        }
        blocks.clear();
        long[] sorted = held.toLongArray();
        java.util.Arrays.sort(sorted);
        for (long at : sorted) RockArcs.put(blocks, BlockPos.getX(at), BlockPos.getY(at), BlockPos.getZ(at));
        blocks.values().forEach(column -> column.sort(null));
        return size == 0 ? 0 : (double) held.size() / size;
    }

    private static int floor(double value) {
        return (int) Math.floor(value);
    }
}
