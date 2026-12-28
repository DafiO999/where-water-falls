package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;

import java.util.Arrays;

/**
 * Works out how the water of a fall runs around wood that lies in it, block by block and with the game's own rules, so what
 * is written into the world is already at rest. The same water is worked out without the wood first: only where that comes
 * out as the fall was planned is the answer trusted.
 */
final class WoodWater {
    /** How far around the wood water is looked at. Flowing water looks four blocks far for its way down. */
    private static final int MARGIN = 7;
    /** Columns at the edge of that whose water may come from outside. */
    private static final int EDGE = 2;
    private static final int TALLEST = 64;
    private static final int SLOPE = 4;
    private static final int[] DX = {1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 1, -1};
    private static final byte OPEN = 0;
    private static final byte ROCK = 1;
    private static final byte WATER = 2;

    /**
     * What wood makes of the water around it.
     *
     * @param changes the water in each place that is another than before, by its strength, or 0 where none is left
     * @param before  how many columns water ran down before
     * @param after   how many it still runs down
     */
    record Parting(Long2ByteOpenHashMap changes, int before, int after) {
        static final Parting NONE = new Parting(new Long2ByteOpenHashMap(), 0, 0);

        double share() {
            return before == 0 ? 1 : (double) after / before;
        }
    }

    private final int x0;
    private final int y0;
    private final int z0;
    private final int width;
    private final int length;
    private final int tall;
    private final byte[] block;
    private final byte[] flow;
    private final IntArrayList wet = new IntArrayList();
    /** Whether water turned into a new source. */
    private boolean sprung;
    private WoodLand land;
    /** The columns read so far. Reading the land takes long, so only those water comes to or looks at are. */
    private boolean[] known;
    private byte[] planned;

    private WoodWater(int x0, int y0, int z0, int width, int length, int tall) {
        this.x0 = x0;
        this.y0 = y0;
        this.z0 = z0;
        this.width = width;
        this.length = length;
        this.tall = tall;
        block = new byte[width * length * tall];
        flow = new byte[block.length];
    }

    /** How water parts around solid wood, or null where it would go astray or nobody can tell where it goes. */
    static Parting around(WoodLand land, LongSet wood) {
        int minX = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (long at : wood) {
            minX = Math.min(minX, BlockPos.getX(at));
            maxX = Math.max(maxX, BlockPos.getX(at));
            minZ = Math.min(minZ, BlockPos.getZ(at));
            maxZ = Math.max(maxZ, BlockPos.getZ(at));
        }
        minX -= MARGIN;
        minZ -= MARGIN;
        int width = maxX + MARGIN - minX + 1;
        int length = maxZ + MARGIN - minZ + 1;
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int x = 0; x < width; x++) {
            for (int z = 0; z < length; z++) {
                var column = land.column(minX + x, minZ + z);
                if (!column.wet()) continue;
                int level = column.level();
                low = Math.min(low, level);
                high = Math.max(high, level);
            }
        }
        // Still water at one level stays as it is, whatever lies in it.
        if (low >= high) return Parting.NONE;
        if (high - low > TALLEST) return null;
        WoodWater plain = new WoodWater(minX, low, minZ, width, length, high - low + 2);
        plain.land = land;
        plain.known = new boolean[width * length];
        plain.planned = new byte[plain.block.length];
        byte[] planned = plain.planned;
        for (int c = 0; c < width * length; c++) if (land.column(minX + c / length, minZ + c % length).wet()) plain.read(c);
        plain.run();
        WoodWater parted = new WoodWater(minX, low, minZ, width, length, plain.tall);
        parted.land = land;
        parted.planned = planned;
        for (int c = 0; c < width * length; c++) if (plain.known[c]) System.arraycopy(plain.block, c * plain.tall, parted.block, c * plain.tall, plain.tall);
        parted.known = plain.known.clone();
        parted.wood = new boolean[plain.block.length];
        boolean touches = false;
        for (long at : wood) {
            int y = BlockPos.getY(at) - low;
            if (y < 0 || y >= plain.tall) continue;
            int c = (BlockPos.getX(at) - minX) * length + BlockPos.getZ(at) - minZ;
            parted.block[c * plain.tall + y] = ROCK;
            parted.wood[c * plain.tall + y] = true;
            touches = true;
        }
        if (!touches) return Parting.NONE;
        for (int c = 0; c < width * length; c++) {
            if (plain.edge(c) || !plain.known[c]) continue;
            for (int j = 1; j < plain.tall; j++) if (plain.flow[c * plain.tall + j] != planned[c * plain.tall + j]) return null;
        }
        parted.run();
        if (parted.sprung) return null;
        Long2ByteOpenHashMap changes = new Long2ByteOpenHashMap();
        int before = 0;
        int after = 0;
        for (int c = 0; c < width * length; c++) {
            int x = minX + c / length;
            int z = minZ + c % length;
            boolean ran = false;
            boolean runs = false;
            for (int j = 1; j < plain.tall; j++) {
                int at = c * plain.tall + j;
                ran |= plain.flow[at] > 0;
                runs |= parted.flow[at] > 0;
                if (plain.flow[at] == parted.flow[at]) continue;
                if (parted.block[at] == ROCK) continue;
                // Only the course's own columns are known to be as they are worked out here.
                if (plain.edge(c) || land.column(x, z).kind() != WatercourseFeature.Kind.WATER || !land.own(x, z)) return null;
                changes.put(BlockPos.asLong(x, low + j, z), parted.flow[at]);
            }
            if (ran) before++;
            if (runs) after++;
        }
        return new Parting(changes, before, after);
    }

    private boolean edge(int c) {
        int x = c / length;
        int z = c % length;
        return x < EDGE || z < EDGE || x >= width - EDGE || z >= length - EDGE;
    }

    /** Where wood lies, or null in the run without it. */
    private boolean[] wood;

    /** Reads a column of the land and the water planned there, unless it is known. */
    private void read(int c) {
        if (known[c]) return;
        known[c] = true;
        int x = x0 + c / length;
        int z = z0 + c % length;
        for (int j = 0; j < tall; j++) {
            int at = c * tall + j;
            if (wood != null && wood[at]) continue;
            if (land.solid(x, y0 + j, z)) {
                block[at] = ROCK;
                continue;
            }
            byte fluid = land.fluid(x, y0 + j, z);
            if (fluid == WoodLand.STILL) block[at] = WATER;
            else planned[at] = fluid;
        }
    }

    /** Lets the water run until nothing changes any more. What flows at the very edge is taken as planned. */
    private void run() {
        for (int c = 0; c < width * length; c++) {
            if (!known[c]) continue;
            boolean outermost = c / length == 0 || c % length == 0 || c / length == width - 1 || c % length == length - 1;
            for (int j = 1; j < tall; j++) {
                int at = c * tall + j;
                if (outermost && planned[at] > 0 && block[at] == OPEN) {
                    flow[at] = planned[at];
                    wet.add(at);
                } else if (block[at] == WATER) {
                    for (int d = 0; d < 4; d++) {
                        int n = next(c, d);
                        if (n < 0 || block[n * tall + j] != OPEN) continue;
                        wet.add(at);
                        break;
                    }
                }
            }
        }
        boolean moving = true;
        while (moving && !sprung) {
            moving = false;
            for (int i = 0; i < wet.size(); i++) {
                int at = wet.getInt(i);
                if (block[at] != WATER) {
                    byte now = strength(at);
                    if (now > flow[at]) {
                        flow[at] = now;
                        moving = true;
                    }
                }
                moving |= spread(at);
            }
        }
    }

    private int next(int c, int d) {
        int x = c / length + DX[d];
        int z = c % length + DZ[d];
        if (x < 0 || z < 0 || x >= width || z >= length) return -1;
        read(x * length + z);
        return x * length + z;
    }

    /** What the water around a place makes of the water in it. */
    private byte strength(int at) {
        int c = at / tall;
        int j = at % tall;
        int sources = 0;
        int most = 0;
        for (int d = 0; d < 4; d++) {
            int n = next(c, d);
            if (n < 0) continue;
            int side = n * tall + j;
            if (block[side] == WATER) {
                sources++;
                most = 8;
            } else most = Math.max(most, flow[side]);
        }
        if (sources >= 2 && j > 0 && block[at - 1] != OPEN) sprung = true;
        if (j + 1 < tall && (block[at + 1] == WATER || flow[at + 1] > 0)) return WoodLand.FALLING;
        return (byte) Math.max(0, most - 1);
    }

    private boolean spread(int at) {
        int c = at / tall;
        int j = at % tall;
        boolean source = block[at] == WATER;
        if (j == 0) return false;
        boolean moved = false;
        if (block[at - 1] == OPEN && flow[at - 1] == 0) {
            flow[at - 1] = WoodLand.FALLING;
            wet.add(at - 1);
            moved = true;
        }
        if (!source && hole(at)) return moved;
        int strength = source || flow[at] == WoodLand.FALLING ? 7 : flow[at] - 1;
        if (strength <= 0) return moved;
        int nearest = Integer.MAX_VALUE;
        int[] slopes = new int[4];
        Arrays.fill(slopes, -1);
        for (int d = 0; d < 4; d++) {
            int n = pass(c, j, d);
            if (n < 0) continue;
            slopes[d] = hole(n * tall + j) ? 0 : slope(n, j, 1, d ^ 1);
            nearest = Math.min(nearest, slopes[d]);
        }
        for (int d = 0; d < 4; d++) {
            if (slopes[d] < 0 || slopes[d] != nearest) continue;
            int side = next(c, d) * tall + j;
            if (flow[side] > 0) continue;
            flow[side] = (byte) Math.max(1, strength(side));
            wet.add(side);
            moved = true;
        }
        return moved;
    }

    /** Whether water here can go down, into air or other water. */
    private boolean hole(int at) {
        return at % tall == 0 || block[at - 1] != ROCK;
    }

    private int pass(int c, int j, int d) {
        int n = next(c, d);
        return n < 0 || block[n * tall + j] != OPEN ? -1 : n;
    }

    private int slope(int c, int j, int depth, int back) {
        int nearest = 1000;
        for (int d = 0; d < 4; d++) {
            if (d == back) continue;
            int n = pass(c, j, d);
            if (n < 0) continue;
            if (hole(n * tall + j)) return depth;
            if (depth < SLOPE) nearest = Math.min(nearest, slope(n, j, depth + 1, d ^ 1));
        }
        return nearest;
    }
}
