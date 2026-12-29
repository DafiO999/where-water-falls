package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.Int2ByteOpenHashMap;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SpeleothemThickness;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * What lies in a {@link DryRiver}: round stones the water carried down, bones of something that died by a pool, a trunk
 * that was washed up, the hole the last water went into, a puddle, and loose ground that hides a small find. All of it is
 * worked out with the river, and stands on its ground.
 */
final class DryRemains {
    private static final byte STONE = 1;
    private static final byte SLAB = 3;
    private static final byte BONE = 5;
    private static final byte WOOD = 8;
    private static final byte DRIP = 11;
    private static final byte TRUNK = 14;
    private static final byte LEAVES = 15;

    /** Loose ground with something in it, and the pot beside it, or -1. */
    record Dig(int c, int y, int pot, int potY) {}

    private final DryRiver river;
    /** Blocks over the ground and in it, by {@link CoralLagoon#key(int, int)}. */
    final Int2ByteOpenHashMap blocks = new Int2ByteOpenHashMap();
    final List<Dig> digs = new ArrayList<>();
    int stones;
    int bones;
    int puddle;
    boolean trunk;
    boolean sink;

    DryRemains(DryRiver river) {
        this.river = river;
    }

    boolean same(DryRemains other) {
        return blocks.equals(other.blocks) && digs.equals(other.digs);
    }

    String describe() {
        return stones + " stones" + (bones > 0 ? ", bones " + bones + " long" : "") + (trunk ? ", a trunk" : "") + (sink ? ", a sink" : "")
                + (puddle > 0 ? ", a puddle of " + puddle : "") + (digs.isEmpty() ? "" : ", " + digs.size() + " to brush");
    }

    void lay(SplittableRandom random) {
        // Every kind draws from a source of its own, so that one doesn't move the others.
        var sinks = random.split();
        var skeleton = random.split();
        var water = random.split();
        var rocks = random.split();
        var wood = random.split();
        var finds = random.split();
        var bushes = random.split();
        var drips = random.split();
        if (sinks.nextDouble() < 0.4) sink(sinks);
        if (skeleton.nextDouble() < 0.4) bones(skeleton);
        if (water.nextDouble() < 0.3) puddle(water);
        stones(rocks);
        if (wood.nextDouble() < 0.35) trunk(wood);
        if (finds.nextDouble() < 0.5) dig(finds);
        if (river.look.kind != DryRock.Kind.DESERT) shrubs(bushes);
        drips(drips);
    }

    /** The block of a code. */
    BlockState state(byte code) {
        DryRock look = river.look;
        if (code < SLAB) return look.stones[code - STONE].defaultBlockState();
        if (code < BONE) return look.slabs[code - SLAB].defaultBlockState();
        if (code < WOOD) return along(Blocks.BONE_BLOCK, code - BONE);
        if (code < DRIP) return along(look.kind == DryRock.Kind.DESERT ? Blocks.STRIPPED_OAK_LOG : Blocks.ACACIA_LOG, code - WOOD);
        if (code < TRUNK) {
            return Blocks.POINTED_DRIPSTONE.defaultBlockState().setValue(BlockStateProperties.VERTICAL_DIRECTION, Direction.DOWN)
                    .setValue(BlockStateProperties.SPELEOTHEM_THICKNESS, code == DRIP ? SpeleothemThickness.TIP
                            : code == DRIP + 1 ? SpeleothemThickness.FRUSTUM : SpeleothemThickness.BASE);
        }
        return code == TRUNK ? Blocks.ACACIA_LOG.defaultBlockState() : Blocks.ACACIA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
    }

    private static BlockState along(Block block, int axis) {
        return block.defaultBlockState().setValue(BlockStateProperties.AXIS, axis == 0 ? Direction.Axis.X : axis == 1 ? Direction.Axis.Y : Direction.Axis.Z);
    }

    static boolean hangs(byte code) {
        return code >= DRIP && code < TRUNK;
    }

    /** Whether it belongs to a shrub. */
    static boolean grows(byte code) {
        return code >= TRUNK;
    }

    byte at(int c, int y) {
        return blocks.get(CoralLagoon.key(c, y));
    }

    private void put(int c, int y, int code) {
        blocks.put(CoralLagoon.key(c, y), (byte) code);
    }

    /** Whether nothing lies on the ground of a column yet. */
    private boolean free(int c) {
        return c >= 0 && at(c, river.ground[c] + 1) == 0 && river.puddle[c] == DryRiver.NONE && river.hollowFrom[c] == DryRiver.NONE;
    }

    private int column(double x, double z) {
        return river.index((int) Math.floor(x), (int) Math.floor(z));
    }

    // --- the hole in the pan ---

    private void sink(SplittableRandom random) {
        var pan = river.pools.get(river.lips.size());
        double angle = random.nextDouble() * 2 * Math.PI;
        double away = 0.35 * pan.across() * random.nextDouble();
        double x = pan.x() + away * Math.cos(angle);
        double z = pan.z() + away * Math.sin(angle);
        double radius = 1.7 + 0.9 * random.nextDouble();
        int down = 4 + random.nextInt(4);
        int middle = column(x, z);
        if (middle < 0 || river.inner[middle] > 0.8) return;
        int floor = river.ground[middle];
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                int c = column(x + dx, z + dz);
                if (c < 0 || !river.inBed(c)) continue;
                double m = Math.hypot(river.x0 + c / river.deep + 0.5 - x, river.z0 + c % river.deep + 0.5 - z) + 0.7 * river.noise(40, c, 2.6);
                if (m >= radius + 2.6) continue;
                // It widens towards the top, and its bottom is filled with what fell in.
                int at = m < radius ? floor - down + (int) Math.round(1.2 * m / radius) : floor - (int) Math.round(1.6 * (1 - (m - radius) / 2.6));
                if (at >= river.ground[c]) continue;
                river.ground[c] = at;
                river.made[c] = m < radius ? DryRiver.GRAVEL : DryRiver.EARTH;
            }
        }
        sink = true;
    }

    // --- bones ---

    /** The skeleton of a large animal, half in the ground beside a pool: a skull, a spine, and ribs that stand out. */
    private void bones(SplittableRandom random) {
        List<DryRiver.Pool> pools = river.pools;
        for (int attempt = 0; attempt < 8; attempt++) {
            var pool = pools.get(random.nextInt(pools.size()));
            if (Math.min(pool.along(), pool.across()) < 5) continue;
            double angle = random.nextDouble() * 2 * Math.PI;
            double off = 0.45 + 0.4 * random.nextDouble();
            int x = (int) Math.floor(pool.x() + off * pool.along() * Math.cos(angle));
            int z = (int) Math.floor(pool.z() + off * pool.across() * Math.sin(angle));
            boolean east = random.nextBoolean();
            int way = random.nextBoolean() ? 1 : -1;
            int length = 9 + random.nextInt(8);
            long curve = random.nextLong();
            int[] columns = new int[length];
            int[] aside = new int[length];
            boolean fits = true;
            int low = Integer.MAX_VALUE;
            int in = 0;
            for (int i = 0; i < length && fits; i++) {
                aside[i] = (int) Math.round(1.8 * WatercourseBanks.noise(curve, i / 6.0, 0.5));
                int along = way * (i - length / 2);
                columns[i] = east ? river.index(x + along, z + aside[i]) : river.index(x + aside[i], z + along);
                fits = columns[i] >= 0 && river.out[columns[i]] < 3 && free(columns[i]);
                if (!fits) break;
                low = Math.min(low, river.ground[columns[i]]);
                if (river.inBed(columns[i])) in++;
            }
            if (!fits || in < 0.6 * length) continue;
            // Its spine lies as the ground does, but no more than a block from level.
            int spine = low;
            for (int i = 0; i < length; i++) {
                bone(columns[i], Math.min(river.ground[columns[i]], spine + 1), east ? 0 : 2);
                // Where the spine shifts by a block, the next bone joins on.
                if (i > 0 && aside[i] != aside[i - 1]) {
                    int c = east ? river.beside(columns[i], 0, aside[i - 1] - aside[i]) : river.beside(columns[i], aside[i - 1] - aside[i], 0);
                    if (c >= 0) bone(c, Math.min(river.ground[c], spine + 1), east ? 0 : 2);
                }
            }
            double chest = 0.38 + 0.1 * random.nextDouble();
            double big = Math.min(3.3, 1.2 + length / 9.0 + 0.8 * random.nextDouble());
            for (int i = 3; i < length - 2; i += 2) {
                double size = big * Math.sqrt(Math.max(0, 1 - Math.pow((i / (double) length - chest) / 0.42, 2)));
                int tall = (int) Math.round(size);
                if (tall < 1) continue;
                int far = size > 2.2 ? 3 : 2;
                for (int s = -1; s <= 1; s += 2) {
                    // Some of them broke.
                    int left = random.nextDouble() < 0.4 ? random.nextInt(tall + 1) : tall;
                    rib(columns[i], s, far, left, left == tall && tall >= 2, spine, east);
                }
            }
            skull(columns[0], -way, spine, east);
            bones = length;
            return;
        }
    }

    private void bone(int c, int y, int axis) {
        put(c, y, BONE + axis);
        // What it lies in may be lower beside a step.
        for (int under = y - 1; under > river.ground[c]; under--) put(c, under, BONE + 1);
    }

    private void rib(int spine, int s, int far, int tall, boolean bent, int base, boolean east) {
        int c = east ? river.beside(spine, 0, s * far) : river.beside(spine, s * far, 0);
        if (c < 0 || !free(c) || river.ground[c] > base + tall + 1) return;
        // From the spine it runs through the ground first, then curves up out of it.
        for (int j = 1; j < far; j++) {
            int n = east ? river.beside(spine, 0, s * j) : river.beside(spine, s * j, 0);
            if (n >= 0 && free(n) && Math.abs(river.ground[n] - base) <= 1) put(n, river.ground[n], BONE + (east ? 2 : 0));
        }
        for (int y = Math.min(river.ground[c], base) + 1; y <= base + tall; y++) if (y > river.ground[c]) put(c, y, BONE + 1);
        if (!bent) return;
        int tip = east ? river.beside(spine, 0, s * (far - 1)) : river.beside(spine, s * (far - 1), 0);
        if (tip >= 0 && river.ground[tip] < base + tall && base + tall > river.ground[c]) put(tip, base + tall, BONE + (east ? 2 : 0));
    }

    private void skull(int neck, int ahead, int base, boolean east) {
        for (int a = 1; a <= 4; a++) {
            for (int s = -1; s <= 1; s++) {
                int c = east ? river.beside(neck, ahead * a, s) : river.beside(neck, s, ahead * a);
                // The snout is narrow, and the eyes are empty.
                int tall = a <= 2 ? 2 : a == 3 ? 1 : s == 0 ? 1 : 0;
                if (c < 0 || tall == 0) continue;
                for (int y = Math.min(river.ground[c] + 1, base + 1); y <= base + tall; y++) {
                    if (y <= river.ground[c] || a == 2 && s != 0 && y == base + 2) continue;
                    put(c, y, BONE + (east ? 0 : 2));
                }
            }
        }
    }

    // --- the last water ---

    /** Leaves a shallow puddle in the lowest hollow there is. */
    private void puddle(SplittableRandom random) {
        int lowest = -1;
        double deepest = 0;
        for (var pool : river.pools) {
            if (sink && pool.kind() == DryRiver.Kind.PAN || pool.down() <= deepest) continue;
            int best = -1;
            for (int c = 0; c < river.out.length; c++) {
                if (river.pool[c] == 0 || river.pools.get(river.pool[c] - 1) != pool || river.inner[c] > 0.6 || !free(c)) continue;
                if (best < 0 || river.ground[c] < river.ground[best]) best = c;
            }
            if (best < 0) continue;
            deepest = pool.down();
            lowest = best;
        }
        if (lowest < 0) return;
        int level = river.ground[lowest];
        int most = 5 + random.nextInt(14);
        List<Integer> found = new ArrayList<>(List.of(lowest));
        for (int i = 0; i < found.size() && found.size() < most; i++) {
            for (int[] s : CoralFalls.SIDES) {
                int n = river.beside(found.get(i), s[0], s[1]);
                if (n >= 0 && river.ground[n] == level && river.inBed(n) && free(n) && at(n, level) == 0 && !found.contains(n)) found.add(n);
            }
        }
        if (found.size() < 4) return;
        for (int c : found) {
            river.puddle[c] = level;
            river.ground[c] = level - 1;
            river.made[c] = DryRiver.MUD;
        }
        puddle = found.size();
    }

    // --- stones ---

    private void stones(SplittableRandom random) {
        // Under the falls lies what broke off the lip.
        for (var lip : river.lips) {
            int many = 2 + random.nextInt(2 + lip.drop() / 4);
            for (int i = 0; i < many; i++) {
                double ahead = 2 + (4 + 0.4 * lip.drop()) * random.nextDouble();
                double aside = (random.nextDouble() - 0.5) * 2.4 * river.half[lip.at()];
                stone(lip.x() + ahead * lip.hx() - aside * lip.hz(), lip.z() + ahead * lip.hz() + aside * lip.hx(), 1 + 1.1 * random.nextDouble(), random);
            }
        }
        // Elsewhere they lie in groups, one large one with smaller ones behind it.
        for (int k = 12 + random.nextInt(12); k < river.count - 6; k += 9 + random.nextInt(24)) {
            double aside = (random.nextDouble() < 0.5 ? -1 : 1) * river.half[k] * (0.35 + 0.6 * random.nextDouble());
            double x = river.xs[k] - aside * river.hzs[k];
            double z = river.zs[k] + aside * river.hxs[k];
            int many = 1 + random.nextInt(4);
            for (int i = 0; i < many; i++) {
                double size = (i == 0 ? 0.9 + 1.4 * Math.pow(random.nextDouble(), 1.6) : 0.55 + 0.6 * random.nextDouble());
                double along = i == 0 ? 0 : 1.5 + 2.2 * random.nextDouble();
                double off = i == 0 ? 0 : 3 * (random.nextDouble() - 0.5);
                stone(x + along * river.hxs[k] - off * river.hzs[k], z + along * river.hzs[k] + off * river.hxs[k], size, random);
            }
        }
    }

    /** A round stone, sunk a little into the ground, rounded off with slabs. */
    private void stone(double x, double z, double radius, SplittableRandom random) {
        int which = random.nextDouble() < 0.7 ? 0 : 1;
        double tall = radius * (0.75 + 0.35 * random.nextDouble());
        double broad = 0.8 + 0.45 * random.nextDouble();
        double turn = random.nextDouble() * Math.PI;
        int middle = column(x, z);
        if (middle < 0 || river.out[middle] > 0.5 || !free(middle)) return;
        int floor = river.ground[middle];
        int reach = (int) Math.ceil(radius * 1.3);
        List<int[]> parts = new ArrayList<>();
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                int c = river.beside(middle, dx, dz);
                double u = (dx * Math.cos(turn) + dz * Math.sin(turn)) / (radius * broad);
                double v = (dz * Math.cos(turn) - dx * Math.sin(turn)) / radius;
                double m = u * u + v * v;
                if (m >= 1) continue;
                if (c < 0 || !free(c) || Math.abs(river.ground[c] - floor) > 1 || at(c, river.ground[c]) != 0) return;
                int halves = (int) Math.round(2 * (0.25 + tall * Math.sqrt(1 - m)));
                if (halves > 0) parts.add(new int[]{c, halves});
            }
        }
        if (parts.isEmpty()) return;
        for (int[] part : parts) {
            int c = part[0];
            int full = floor + part[1] / 2;
            for (int y = river.ground[c] + 1; y <= full; y++) put(c, y, STONE + which);
            if (part[1] % 2 == 1 && full >= river.ground[c]) put(c, full + 1, SLAB + which);
        }
        stones++;
    }

    // --- wood ---

    /** A trunk the water left behind, across a bar or against the bank. */
    private void trunk(SplittableRandom random) {
        for (int attempt = 0; attempt < 14; attempt++) {
            int k = 20 + random.nextInt(river.count - 30);
            double aside = river.half[k] * (random.nextDouble() - 0.5);
            int x = (int) Math.floor(river.xs[k] - aside * river.hzs[k]);
            int z = (int) Math.floor(river.zs[k] + aside * river.hxs[k]);
            boolean east = Math.abs(river.hxs[k]) > Math.abs(river.hzs[k]) == random.nextDouble() < 0.75;
            int length = 4 + random.nextInt(4);
            int first = river.index(x, z);
            if (first < 0) continue;
            int top = river.ground[first];
            int on = 0;
            boolean fits = true;
            int[] columns = new int[length];
            for (int i = 0; i < length && fits; i++) {
                int c = columns[i] = river.index(x + (east ? i : 0), z + (east ? 0 : i));
                fits = c >= 0 && river.inBed(c) && free(c) && river.ground[c] <= top && river.ground[c] >= top - 1;
                if (fits && river.ground[c] == top) on++;
            }
            if (!fits || on < 0.6 * length) continue;
            for (int c : columns) put(c, top + 1, WOOD + (east ? 0 : 2));
            trunk = true;
            return;
        }
    }

    /** Low shrubs that took root in the bed and on its banks. */
    private void shrubs(SplittableRandom random) {
        int many = 1 + random.nextInt(river.look.kind == DryRock.Kind.SAVANNA ? 6 : 3);
        for (int i = 0; i < 4 * many && many > 0; i++) {
            int k = 6 + random.nextInt(river.count - 12);
            double aside = (random.nextDouble() < 0.5 ? -1 : 1) * (river.half[k] * 0.6 + 3 * random.nextDouble());
            int c = column(river.xs[k] - aside * river.hzs[k], river.zs[k] + aside * river.hxs[k]);
            if (!free(c) || river.foot[c] < 9 || river.made[c] == DryRiver.ROCK || river.made[c] == DryRiver.MUD || river.look(c).kind == DryRock.Kind.DESERT) continue;
            int y = river.ground[c] + 1;
            boolean fits = true;
            for (int[] s : CoralFalls.SIDES) {
                int n = river.beside(c, s[0], s[1]);
                fits &= free(n) && Math.abs(river.ground[n] - river.ground[c]) <= 1;
            }
            if (!fits) continue;
            put(c, y, TRUNK);
            put(c, y + 1, LEAVES);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int n = river.beside(c, dx, dz);
                    if (n == c || n < 0 || dx != 0 && dz != 0 && random.nextBoolean() || river.ground[n] >= y || at(n, y) != 0) continue;
                    put(n, y, LEAVES);
                }
            }
            many--;
        }
    }

    // --- small finds ---

    /** Loose ground in the bed that hides something, now and then with a pot that still stands beside it. */
    private void dig(SplittableRandom random) {
        int wanted = 1 + random.nextInt(2);
        for (int attempt = 0; attempt < 40 && wanted > 0; attempt++) {
            int k = 14 + random.nextInt(river.count - 20);
            double aside = 1.6 * river.half[k] * (random.nextDouble() - 0.5);
            int c = column(river.xs[k] - aside * river.hzs[k], river.zs[k] + aside * river.hxs[k]);
            if (!free(c) || river.made[c] != DryRiver.GRAVEL && river.made[c] != DryRiver.LOOSE || at(c, river.ground[c]) != 0) continue;
            int beside = -1;
            boolean level = true;
            for (int[] s : CoralFalls.SIDES) {
                int n = river.beside(c, s[0], s[1]);
                level &= n >= 0 && river.ground[n] >= river.ground[c];
                if (free(n) && river.ground[n] == river.ground[c]) beside = n;
            }
            if (!level || beside < 0) continue;
            boolean pot = random.nextDouble() < 0.4;
            digs.add(new Dig(c, river.ground[c], pot ? beside : -1, river.ground[beside] + 1));
            wanted--;
        }
    }

    // --- the edge of the roof ---

    /** Stone drips along the edge of the hollows, where the curtain of water hung. */
    private void drips(SplittableRandom random) {
        for (int c = 0; c < river.out.length; c++) {
            if (river.hollowFrom[c] == DryRiver.NONE) continue;
            int room = river.hollowTo[c] - river.hollowFrom[c];
            boolean edge = false;
            for (int[] s : CoralFalls.SIDES) {
                int n = river.beside(c, s[0], s[1]);
                edge |= n >= 0 && river.ground[n] < river.hollowTo[c];
            }
            double roll = random.nextDouble();
            int most = random.nextInt(3);
            if (room < 3 || roll > (edge ? 0.34 : 0.07)) continue;
            int length = Math.min(1 + most, room - 2);
            for (int i = 0; i < length; i++) put(c, river.hollowTo[c] - i, DRIP + (i == length - 1 ? 0 : i == 0 && length >= 3 ? 2 : 1));
        }
    }
}
