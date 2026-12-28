package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Grows the giant mushrooms of a {@link MushroomBrook}, and the shelves on the walls beside its falls. Each is grown for its
 * own place: how tall it gets, how far it leans to the water, how wide its cap is and how far that droops follow from the room
 * there is and the seed. Their shapes are those of the game's: a red dome, or a flat brown disc.
 */
final class MushroomGiants {
    private static final int TRIES = 260;
    /** Blocks between two stems, and between a stem and running water. */
    private static final double APART = 4;
    /** Air between the lowest part of a cap and the ground or the water under it. */
    private static final int CLEAR = 3;
    /** How likely one stands in the pool, water runs off a cap, and light hangs under one. */
    private static final double BATHES = 0.65;
    private static final double SPOUTS = 0.55;
    private static final double LIGHTS = 0.3;
    /** The most of the water that caps may hide from above. */
    private static final double HIDDEN = 0.3;

    /** How far before the main fall the view of it stays free. */
    private static final int SIGHT = 20;

    static final BlockState FALLING = Fluids.FLOWING_WATER.getFlowing(8, true).createLegacyBlock();
    static final BlockState SPILL = Fluids.FLOWING_WATER.getFlowing(7, false).createLegacyBlock();

    /** One that stands. */
    private record Giant(int x, int y, int z, int radius, boolean red, boolean domed, Long2ObjectLinkedOpenHashMap<Block> cap) {}

    private final MushroomBrook brook;
    private final SplittableRandom random;
    private final List<double[]> stems = new ArrayList<>();
    private final List<Giant> giants = new ArrayList<>();
    private final boolean[] hidden;
    private int water;
    private int covered;

    private MushroomGiants(MushroomBrook brook, SplittableRandom random) {
        this.brook = brook;
        this.random = random;
        hidden = new boolean[brook.level.length];
        for (int c = 0; c < hidden.length; c++) if (brook.wet(c)) water++;
    }

    static void grow(MushroomBrook brook, SplittableRandom random) {
        var garden = new MushroomGiants(brook, random);
        garden.grove(random.split());
        garden.spout(random.split());
        garden.lights(random.split());
        garden.shelves(random.split());
        for (long at : brook.grown.keySet()) brook.shaded[brook.index(BlockPos.getX(at), BlockPos.getZ(at))] = true;
    }

    // --- where they stand ---

    private void grove(SplittableRandom random) {
        MushroomCourse.Pool pool = brook.course.pools.stream().filter(other -> other.from() == brook.course.main).findFirst().orElse(null);
        double px = pool == null ? brook.fallX : brook.course.x[pool.at()];
        double pz = pool == null ? brook.fallZ : brook.course.z[pool.at()];
        double around = pool == null ? 3 : pool.radius();
        List<Integer> bank = new ArrayList<>();
        List<Integer> water = new ArrayList<>();
        for (int c = 0; c < brook.level.length; c++) {
            double far = Math.hypot(brook.x(c) + 0.5 - px, brook.z(c) + 0.5 - pz);
            if (brook.wet(c)) {
                if (far < around && calm(c)) water.add(c);
            } else if (brook.off[c] <= 7 && !brook.open(c) && brook.ground(c) > brook.sea) bank.add(c);
        }
        if (random.nextDouble() < BATHES) {
            for (int i = 0; i < 25 && !water.isEmpty(); i++) if (giant(water.get(random.nextInt(water.size())), px, pz, 0.45, random.split())) break;
        }
        // The biggest first, right at the pool.
        int wanted = 4 + (int) Math.round(brook.course.count / 15.0 + 2.5 * random.nextDouble());
        for (int i = 0; i < TRIES && giants.size() < wanted && !bank.isEmpty(); i++) {
            int c = bank.get(random.nextInt(bank.size()));
            double far = Math.hypot(brook.x(c) + 0.5 - px, brook.z(c) + 0.5 - pz);
            boolean near = far < around + 6;
            if (giants.size() < 4 && !near && i < TRIES / 2) continue;
            double size = near && giants.size() < 3 ? 0.55 + 0.45 * random.nextDouble() : Math.pow(random.nextDouble(), 1.5);
            // Those further off are smaller, or they would hide it.
            giant(c, px, pz, size * Math.clamp(1.25 - brook.off[c] / 14, 0.5, 1), random.split());
        }
    }

    /** Whether water in a column stands still on all sides, and is no part of a lip or of where water lands. */
    private boolean calm(int c) {
        for (int i = -2; i <= 2; i++) {
            for (int j = -2; j <= 2; j++) {
                int n = brook.index(brook.x(c) + i, brook.z(c) + j);
                if (n < 0) return false;
                if (Math.abs(i) < 2 && Math.abs(j) < 2 && (!brook.wet(n) || brook.level[n] != brook.level[c])) return false;
                if (brook.wet(n) && (brook.spill[n] != MushroomBrook.NONE || brook.level[n] != brook.level[c])) return false;
            }
        }
        return true;
    }

    /** Grows one in a column, or nothing where there is no room for it. */
    private boolean giant(int c, double px, double pz, double size, SplittableRandom random) {
        int x = brook.x(c);
        int z = brook.z(c);
        if (stems.stream().anyMatch(other -> Math.hypot(other[0] - x, other[1] - z) < APART)) return false;
        boolean bathes = brook.wet(c);
        int foot = brook.ground(c);
        if (!bathes) {
            for (int[] side : CoralFalls.SIDES) {
                int n = brook.beside(c, side);
                if (n < 0 || !brook.wet(n) && Math.abs(brook.ground(n) - foot) > 2 || brook.wet(n) && brook.spill[n] != MushroomBrook.NONE) return false;
            }
        }
        boolean red = random.nextDouble() < brook.red;
        double grows = 3.6 + 8.5 * size + 1.5 * random.nextDouble();
        int radius = Math.clamp((int) Math.round((red ? 1.1 : 1.9) + 0.27 * grows + 0.9 * (random.nextDouble() - 0.5)), 2, red ? 4 : 5);
        int droop = red ? 2 + (int) Math.round(0.4 * radius * random.nextDouble() + 0.35 * (radius - 2)) : 0;
        int tall = Math.max((int) Math.round(grows), droop + CLEAR + 1) + (bathes ? brook.level[c] - foot : 0);
        // It leans to the water it stands by, or to the pool where that is near.
        double wx = px - x - 0.5;
        double wz = pz - z - 0.5;
        double far = Math.hypot(wx, wz);
        if (!bathes && far > 14) {
            double[] to = water(c);
            if (to == null) return false;
            wx = to[0];
            wz = to[1];
            far = Math.max(0.5, Math.hypot(wx, wz));
        }
        double leans = far < 0.6 ? 0 : Math.min(far, (bathes ? 1.2 : 0.8 + 0.3 * tall) * (0.35 + 0.8 * random.nextDouble()));
        double turned = Math.atan2(wz, wx) + 0.7 * (random.nextDouble() - 0.5);
        // It stands straight at first and bends over on its way up.
        double bends = 1.3 + 0.8 * random.nextDouble();

        var stem = new Long2ObjectLinkedOpenHashMap<Block>();
        int sx = x;
        int sz = z;
        for (int y = 1; y < tall; y++) {
            double part = Math.pow((double) y / tall, bends) * leans;
            int tx = x + (int) Math.round(part * Math.cos(turned));
            int tz = z + (int) Math.round(part * Math.sin(turned));
            stem.put(BlockPos.asLong(sx, foot + y, sz), Blocks.MUSHROOM_STEM);
            while (sx != tx || sz != tz) {
                if (sx != tx) sx += Integer.signum(tx - sx);
                else sz += Integer.signum(tz - sz);
                stem.put(BlockPos.asLong(sx, foot + y, sz), Blocks.MUSHROOM_STEM);
            }
        }
        int top = foot + tall;
        // The tallest have a broader foot.
        if (tall >= 10 && !bathes && random.nextDouble() < 0.7) {
            for (int[] side : CoralFalls.SIDES) {
                int n = brook.beside(c, side);
                if (!brook.wet(n) && brook.ground(n) <= foot && brook.ground(n) >= foot - 1 && random.nextDouble() < 0.6) {
                    for (int y = brook.ground(n) + 1; y <= foot + 1; y++) stem.put(BlockPos.asLong(x + side[0], y, z + side[1]), Blocks.MUSHROOM_STEM);
                }
            }
        }
        boolean domed = !red && radius >= 4 && random.nextDouble() < 0.45;
        var cap = cap(red, domed, radius, droop, sx, top, sz, turned);
        // One that bends too far would grow through its own cap.
        for (long at : cap.keySet()) if (stem.containsKey(at)) return false;
        if (!fits(stem, c, true) || !fits(cap, c, false) || hides(stem) || hides(cap) || !open(cap)) return false;
        settle(stem, true);
        settle(cap, false);
        // What it stands on stays as high as it was planned.
        for (long at : stem.keySet()) {
            int n = brook.index(BlockPos.getX(at), BlockPos.getZ(at));
            if (!brook.wet(n) && BlockPos.getY(at) == brook.ground(n) + 1) hold(n);
        }
        stems.add(new double[]{x, z});
        giants.add(new Giant(sx, top, sz, radius, red, domed, cap));
        brook.giants++;
        return true;
    }

    private void hold(int c) {
        int ground = brook.ground(c);
        brook.low[c] = ground;
        brook.high[c] = ground;
        brook.firm[c] = true;
    }

    /** The way from a column to the nearest water. */
    private double[] water(int c) {
        double[] to = null;
        for (int i = -7; i <= 7; i++) {
            for (int j = -7; j <= 7; j++) {
                int n = brook.index(brook.x(c) + i, brook.z(c) + j);
                if (n >= 0 && brook.wet(n) && (to == null || Math.hypot(i, j) < Math.hypot(to[0], to[1]))) to = new double[]{i, j};
            }
        }
        return to;
    }

    // --- how they are made ---

    /** The ring of a cap a block belongs to, its corners cut off as those of the game's caps. */
    private static int ring(int dx, int dz, int radius) {
        double cut = radius / (2.0 * radius - (radius > 3 ? 2 : 1));
        return (int) Math.ceil(Math.max(Math.max(Math.abs(dx), Math.abs(dz)), (Math.abs(dx) + Math.abs(dz)) * cut) - 1e-6);
    }

    /** How far below its top a ring of a cap begins. */
    private static int sinks(boolean red, boolean domed, int ring, int radius) {
        if (!red) return domed && ring >= radius - 1 ? 1 : 0;
        return radius < 4 ? ring < radius ? 0 : 1 : Math.max(0, ring - radius + 2);
    }

    /** A cap: its lid, and for a red one the rim that hangs from it, a little lower on the side it leans to. */
    private static Long2ObjectLinkedOpenHashMap<Block> cap(boolean red, boolean domed, int radius, int droop, int x, int top, int z, double turned) {
        var cap = new Long2ObjectLinkedOpenHashMap<Block>();
        Block block = red ? Blocks.RED_MUSHROOM_BLOCK : Blocks.BROWN_MUSHROOM_BLOCK;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int ring = ring(dx, dz, radius);
                if (ring > radius) continue;
                int from = sinks(red, domed, ring, radius);
                int to = from;
                if (red && ring == radius) {
                    boolean ahead = dx * Math.cos(turned) + dz * Math.sin(turned) > 0.55 * radius;
                    to = Math.max(from, droop + (ahead && radius > 2 ? 1 : 0));
                }
                for (int down = from; down <= to; down++) cap.put(BlockPos.asLong(x + dx, top - down, z + dz), block);
            }
        }
        return cap;
    }

    /** Whether there is room for a part of one: over the ground and the water, and clear of what grows there already. */
    private boolean fits(Long2ObjectLinkedOpenHashMap<Block> part, int base, boolean stem) {
        for (long at : part.keySet()) {
            int x = BlockPos.getX(at);
            int y = BlockPos.getY(at);
            int z = BlockPos.getZ(at);
            int c = brook.index(x, z);
            if (c < 0) return false;
            int ground = brook.open(c) ? brook.sea : brook.ground(c);
            if (stem) {
                if (y <= ground || c != base && brook.wet(c) && y <= Math.max(brook.level[c], brook.spill[c]) + 1) return false;
            } else if (y <= Math.max(ground, brook.wet(c) ? Math.max(brook.level[c], brook.spill[c]) : ground) + CLEAR - 1) return false;
            // Two caps never grow into each other.
            for (Direction side : Direction.values()) if (brook.grown.containsKey(BlockPos.offset(at, side))) return false;
            if (brook.grown.containsKey(at)) return false;
        }
        return true;
    }

    /** Whether a part of one would stand right before the main fall, as low as the fall itself. */
    private boolean hides(Long2ObjectLinkedOpenHashMap<Block> part) {
        var course = brook.course;
        int to = Math.min(course.count - 1, course.main + 9);
        double dx = course.x[to] - brook.fallX;
        double dz = course.z[to] - brook.fallZ;
        double far = Math.max(0.1, Math.hypot(dx, dz));
        int lip = course.level[course.main - 1];
        for (long at : part.keySet()) {
            double x = BlockPos.getX(at) + 0.5 - brook.fallX;
            double z = BlockPos.getZ(at) + 0.5 - brook.fallZ;
            double before = (x * dx + z * dz) / far;
            double aside = Math.abs(x * dz - z * dx) / far;
            if (before > -1 && before < SIGHT && aside < 1.6 + 0.12 * before && BlockPos.getY(at) <= lip + 2) return true;
        }
        return false;
    }

    /** Whether the falls and enough of the other water stay in sight under a new cap, and if so counts what it hides. */
    private boolean open(Long2ObjectLinkedOpenHashMap<Block> cap) {
        var over = new java.util.TreeSet<Integer>();
        for (long at : cap.keySet()) {
            int c = brook.index(BlockPos.getX(at), BlockPos.getZ(at));
            if (!brook.wet(c) || hidden[c]) continue;
            if (brook.spill[c] != MushroomBrook.NONE) return false;
            over.add(c);
        }
        if (covered + over.size() > HIDDEN * water) return false;
        covered += over.size();
        for (int c : over) hidden[c] = true;
        return true;
    }

    /** Puts a part of one into the plan, with its skin on the sides that look outwards. */
    private void settle(Long2ObjectLinkedOpenHashMap<Block> part, boolean stem) {
        LongOpenHashSet inside = new LongOpenHashSet();
        if (!stem) {
            // Under the lid, between the rims.
            for (long at : part.keySet()) for (int down = 1; down < 8; down++) inside.add(BlockPos.offset(at, 0, -down, 0));
        }
        for (var entry : part.long2ObjectEntrySet()) {
            long at = entry.getLongKey();
            BlockState state = entry.getValue().defaultBlockState();
            for (Direction side : Direction.values()) {
                long beside = BlockPos.offset(at, side);
                boolean skin = !part.containsKey(beside) && !inside.contains(beside) && (stem || side != Direction.DOWN);
                state = state.setValue(PipeBlock.PROPERTY_BY_DIRECTION.get(side), skin);
            }
            if (stem && !part.containsKey(BlockPos.offset(at, Direction.UP)) && last(part, at)) state = state.setValue(HugeMushroomBlock.UP, false);
            brook.grown.put(at, state);
        }
    }

    /** Whether a block of a stem is its topmost. */
    private static boolean last(Long2ObjectLinkedOpenHashMap<Block> stem, long at) {
        return stem.keySet().longStream().noneMatch(other -> BlockPos.getY(other) > BlockPos.getY(at));
    }

    // --- water off a cap ---

    /**
     * Lets water that gathered on a cap run off it in one thin thread, into the water below. It stands in a hollow of the rim,
     * held on three sides and below, so it falls for good.
     */
    private void spout(SplittableRandom random) {
        if (random.nextDouble() >= SPOUTS) return;
        List<Object[]> places = new ArrayList<>();
        for (Giant giant : giants) {
            if (!giant.red || giant.radius < 3) continue;
            for (int[] side : CoralFalls.SIDES) {
                int c = brook.index(giant.x + giant.radius * side[0], giant.z + giant.radius * side[1]);
                if (c < 0 || !brook.wet(c) || brook.spill[c] != MushroomBrook.NONE) continue;
                boolean free = true;
                for (int[] beside : CoralFalls.SIDES) {
                    int n = brook.beside(c, beside);
                    free &= brook.wet(n) && brook.level[n] == brook.level[c];
                }
                for (int y = brook.bed[c] + 1; y < giant.y - 5; y++) free &= !brook.grown.containsKey(BlockPos.asLong(brook.x(c), y, brook.z(c)));
                if (free) places.add(new Object[]{giant, side, c});
            }
        }
        if (places.isEmpty()) return;
        Object[] place = places.get(random.nextInt(places.size()));
        Giant giant = (Giant) place[0];
        int[] side = (int[]) place[1];
        int c = (int) place[2];
        int y = giant.y - sinks(true, false, giant.radius - 1, giant.radius);
        BlockPos source = new BlockPos(giant.x + (giant.radius - 1) * side[0], y, giant.z + (giant.radius - 1) * side[1]);
        BlockState skin = Blocks.RED_MUSHROOM_BLOCK.defaultBlockState();
        for (Direction way : Direction.values()) {
            BlockPos held = source.relative(way);
            if (way == Direction.UP || way.getStepX() == side[0] && way.getStepZ() == side[1] && way != Direction.DOWN) continue;
            if (!brook.grown.containsKey(held.asLong())) {
                brook.grown.put(held.asLong(), skin.setValue(HugeMushroomBlock.DOWN, false).setValue(HugeMushroomBlock.UP, false));
            }
        }
        brook.grown.put(source.asLong(), Blocks.WATER.defaultBlockState());
        // The rim is open where it runs over.
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos(source.getX() + side[0], y, source.getZ() + side[1]);
        for (int down = y; down > brook.level[c]; down--) brook.grown.put(at.setY(down).asLong(), down == y ? SPILL : FALLING);
        brook.spout = source;
    }

    // --- light ---

    /** Hangs a light under the lid of a few of them, beside the stem. */
    private void lights(SplittableRandom random) {
        for (Giant giant : giants) {
            boolean lit = random.nextDouble() < LIGHTS;
            int[] side = CoralFalls.SIDES[random.nextInt(4)];
            // A flat cap would show it from afar.
            if (!lit || !giant.red || giant.radius < 3) continue;
            long at = BlockPos.asLong(giant.x + side[0], giant.y - 1, giant.z + side[1]);
            if (brook.grown.containsKey(at)) continue;
            brook.grown.put(at, Blocks.SHROOMLIGHT.defaultBlockState());
            brook.lights++;
        }
    }

    // --- shelves ---

    /** Grows half round shelves out of the walls beside the falls, a few above each other, and some at the height of a lip. */
    private void shelves(SplittableRandom random) {
        List<int[]> walls = new ArrayList<>();
        for (int c = 0; c < brook.level.length; c++) {
            if (brook.wet(c) || brook.off[c] > 5 || brook.firm[c] || !falling(c)) continue;
            for (int k = 0; k < 4; k++) {
                int n = brook.beside(c, CoralFalls.SIDES[k]);
                if (n < 0 || brook.ground(c) - (brook.wet(n) ? brook.level[n] : Math.max(brook.ground(n), brook.sea)) < 3) continue;
                walls.add(new int[]{c, k});
            }
        }
        int wanted = 2 + random.nextInt(2) + brook.course.height() / 10;
        // One kind of them grows in a place, mostly that which has the most giants there.
        boolean red = random.nextDouble() < Math.clamp(1.8 * brook.red - 0.4, 0, 1);
        for (int i = 0; i < 90 && brook.shelves < wanted && !walls.isEmpty(); i++) {
            int[] wall = walls.get(random.nextInt(walls.size()));
            int c = wall[0];
            int n = brook.beside(c, CoralFalls.SIDES[wall[1]]);
            int foot = brook.wet(n) ? brook.level[n] : Math.max(brook.ground(n), brook.sea);
            int ground = brook.ground(c);
            int y = random.nextDouble() < 0.3 ? ground : foot + 2 + random.nextInt(Math.max(1, ground - foot - 1));
            double radius = 1.2 + 1.5 * random.nextDouble();
            if (y > ground || !shelf(c, y, radius, red)) continue;
            // Often a smaller one grows above or below it.
            if (random.nextDouble() < 0.45) shelf(c, y + (random.nextBoolean() ? 2 : -2), radius - 0.6, red);
        }
    }

    /** Whether water falls close to a column. */
    private boolean falling(int c) {
        for (int i = -3; i <= 3; i++) {
            for (int j = -3; j <= 3; j++) {
                int n = i * i + j * j > 12 ? -1 : brook.index(brook.x(c) + i, brook.z(c) + j);
                if (n >= 0 && brook.spill[n] != MushroomBrook.NONE) return true;
            }
        }
        return false;
    }

    private boolean shelf(int c, int y, double radius, boolean red) {
        var part = new Long2ObjectLinkedOpenHashMap<Block>();
        List<Integer> behind = new ArrayList<>();
        int reach = (int) Math.ceil(radius);
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                if (Math.hypot(dx, dz) > radius + 0.25) continue;
                int n = brook.index(brook.x(c) + dx, brook.z(c) + dz);
                if (n < 0) return false;
                boolean solid = !brook.wet(n) && brook.ground(n) >= y;
                if (solid) {
                    behind.add(n);
                    continue;
                }
                if (brook.wet(n)) {
                    // It stays clear of falling water and of the way over a lip.
                    if (brook.spill[n] != MushroomBrook.NONE || brook.level[n] >= y - 1) return false;
                } else if (brook.open(n) ? brook.sea >= y - 1 : brook.ground(n) >= y - 1) continue;
                part.put(BlockPos.asLong(brook.x(n), y, brook.z(n)), red ? Blocks.RED_MUSHROOM_BLOCK : Blocks.BROWN_MUSHROOM_BLOCK);
            }
        }
        if (part.size() < 2 || behind.isEmpty() || behind.size() > 4 * part.size() + 3) return false;
        // Every block of it hangs together with the wall.
        LongOpenHashSet held = new LongOpenHashSet();
        for (boolean more = true; more; ) {
            more = false;
            for (long at : part.keySet()) {
                if (held.contains(at)) continue;
                for (Direction side : Direction.Plane.HORIZONTAL) {
                    long beside = BlockPos.offset(at, side);
                    int n = brook.index(BlockPos.getX(beside), BlockPos.getZ(beside));
                    if (!held.contains(beside) && !behind.contains(n)) continue;
                    more = held.add(at);
                    break;
                }
            }
        }
        part.keySet().retainAll(held);
        if (part.size() < 3) return false;
        for (long at : part.keySet()) {
            for (Direction side : Direction.values()) if (brook.grown.containsKey(BlockPos.offset(at, side))) return false;
        }
        for (var entry : part.long2ObjectEntrySet()) {
            BlockState state = entry.getValue().defaultBlockState();
            for (Direction side : Direction.values()) {
                long beside = BlockPos.offset(entry.getLongKey(), side);
                boolean skin = side != Direction.DOWN && !part.containsKey(beside);
                state = state.setValue(PipeBlock.PROPERTY_BY_DIRECTION.get(side), skin);
            }
            brook.grown.put(entry.getLongKey(), state);
        }
        for (int n : behind) hold(n);
        brook.shelves++;
        return true;
    }
}
