package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import wherewaterfalls.UndergroundMouth.Brook;
import wherewaterfalls.UndergroundMouth.Puddle;
import wherewaterfalls.UndergroundRiver.Seep;
import wherewaterfalls.UndergroundRiver.Way;
import wherewaterfalls.UndergroundWays.Entrance;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Lays the last stretch of a gallery anew, so it comes out as a natural cave mouth: under the slope of a hill or a bank
 * where one is near, otherwise at the bottom of a winding gully. Draws from numbers of its own, so that the river and
 * everything else about it stay as they are.
 */
final class UndergroundMouths {
    private static final long SALT = 0x4D6F757468L;
    private static final long REMAINS_SALT = 0x52656D61696E73L;
    /** Routes tried for each gallery, and how many of the best are looked at closely. */
    private static final int TRIES = 16;
    private static final int COMPARED = 6;
    /** Longest new stretch. */
    private static final int LONGEST = 72;
    /** Steepest climb of the ground; above this a step of two blocks could come about. */
    private static final double STEEPEST = 0.68;
    private static final double BROOKS = 0.45;

    private final UndergroundWays ways;
    private final UndergroundRiver river;
    private final WatercourseTerrain terrain;
    private final UndergroundPlanner planner;

    UndergroundMouths(UndergroundWays ways, UndergroundRiver river, WatercourseTerrain terrain,
                      UndergroundPlanner planner) {
        this.ways = ways;
        this.river = river;
        this.terrain = terrain;
        this.planner = planner;
    }

    /** A route from a point of a gallery out to the land. */
    private record Route(double[] x, double[] z, float[] ground, int[] land, int from, int lip, int tall, int lintel,
                         double score) {
        int size() {
            return x.length;
        }
    }

    /** The same gallery with a natural mouth; {@code other} is another gallery of the river, or null. */
    Entrance natural(Entrance plain, Way other) {
        Entrance found = lay(plain, other);
        if (river.lava()) return found;
        return new Entrance(remains(found.way(), found.seep()), found.seep());
    }

    /**
     * Leaves a little of the water that once fell through a gallery: puddles of a few blocks here and there, all the
     * way from the hall to the land, and over some of them a last thin trickle from the roof.
     */
    private Way remains(Way way, Seep seep) {
        int last = way.size() - 1;
        var random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ REMAINS_SALT, block(way.x()[last]),
                block(way.z()[last])));
        double spacing = between(random, 0.75, 1.4);
        double dripping = between(random, 0.4, 0.75);
        List<Puddle> puddles = new ArrayList<>();
        for (int i = 3 + random.nextInt(5); i < last - 1; i += 2 + (int) (spacing * (1 + random.nextInt(8)))) {
            // Where the ground is level, so the rim that holds the water makes no high step.
            int at = i;
            while (at < Math.min(last - 1, i + 4) && (way.floor()[at - 1] != way.floor()[at]
                    || way.floor()[at + 1] != way.floor()[at])) at++;
            double[] normal = normal(way.x(), way.z(), at);
            double aside = between(random, -1, 1) * Math.clamp(way.half()[at] - 1, 0.6, 1.8);
            double x = way.x()[at] + normal[0] * aside;
            double z = way.z()[at] + normal[1] * aside;
            int blocks = 1 + random.nextInt(3);
            boolean drips = random.nextDouble() < dripping && at < way.mouth().lip() - 3;
            int spring = way.floor()[at] + way.height()[at] + 3;
            if (drips && UndergroundPlanner.ground(terrain, x, z) < spring + 4) drips = false;
            if (watered(way, seep, x, z)) continue;
            int px = block(x);
            int pz = block(z);
            for (int k = 0; k < blocks; k++) {
                var puddle = new Puddle(px, pz, k == 0 && drips ? spring : Integer.MIN_VALUE);
                if (puddles.stream().noneMatch(one -> one.x() == puddle.x() && one.z() == puddle.z())) puddles.add(puddle);
                Direction side = Direction.from2DDataValue(random.nextInt(4));
                px += side.getStepX();
                pz += side.getStepZ();
            }
        }
        return way.with(way.mouth().with(List.copyOf(puddles)));
    }

    /** Whether the river, a pool or the brook of a gallery already has water near a place. */
    private boolean watered(Way way, Seep seep, double x, double z) {
        if (ways.nearRiver(x, z, 4)) return true;
        for (var hall : river.halls) {
            double angle = Math.atan2(z - hall.z(), x - hall.x());
            if (Math.hypot(x - hall.x(), z - hall.z()) < hall.lakeAt(angle) + 5) return true;
        }
        if (seep != null && Math.hypot(x - seep.x(), z - seep.z())
                < seep.rim().at(Math.atan2(z - seep.z(), x - seep.x())) + 5) return true;
        Brook brook = way.mouth().brook();
        for (int i = 0; brook != null && i < brook.x().length; i++) {
            if (Math.hypot(x - brook.x()[i], z - brook.z()[i]) < brook.half()[i] + 5) return true;
        }
        return false;
    }

    private Entrance lay(Entrance plain, Way other) {
        Way way = plain.way();
        int last = way.size() - 1;
        var random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ SALT, block(way.x()[last]),
                block(way.z()[last])));
        if (plain.seep() == null) {
            List<Route> routes = new ArrayList<>();
            for (int i = 0; i < TRIES; i++) {
                Route route = march(way, random.split());
                if (route != null) routes.add(route);
            }
            routes.sort(Comparator.comparingDouble(route -> -route.score));
            for (Route route : routes.subList(0, Math.min(COMPARED, routes.size()))) {
                Way found = shape(way, route, null, random.split());
                if (other != null && UndergroundWays.meet(other, found) || crosses(found)) continue;
                return new Entrance(found, null);
            }
        }
        return new Entrance(shape(way, kept(way, plain.seep()), plain.seep(), random.split()), plain.seep());
    }

    /** The way a gallery already runs, for when no better one is found. */
    private Route kept(Way way, Seep seep) {
        int size = way.size();
        float[] ground = new float[size];
        int[] land = new int[size];
        Arrays.fill(land, Integer.MAX_VALUE);
        for (int i = 0; i < size; i++) ground[i] = way.floor()[i] + 0.5F;
        int from = Math.max(way.inner() + 2, size - LONGEST);
        int lip = size - 1;
        int tall = 6;
        for (int i = size - 1; i >= from; i--) {
            if (UndergroundPlanner.ground(terrain, way.x()[i], way.z()[i]) - way.floor()[i] > 40) break;
            land[i] = terrain.floor(block(way.x()[i]), block(way.z()[i]));
        }
        for (int i = size - 1; i >= from; i--) {
            boolean open = seep != null ? way.sky()[i] != Integer.MIN_VALUE : land[i] - way.floor()[i] <= tall + 3;
            if (!open) break;
            lip = i;
        }
        return new Route(way.x().clone(), way.z().clone(), ground, land, from, lip, seep != null ? way.height()[lip] : tall,
                3, 0);
    }

    /** Walks from a point under the land in a new direction until it comes out, or returns null where that fails. */
    private Route march(Way way, SplittableRandom random) {
        // Deep enough for the new stretch to turn and climb before it meets the land.
        int deep = 11 + random.nextInt(16);
        int first = Math.max(way.inner() + 4, way.size() - LONGEST);
        int base = way.size() - 1;
        while (base > first && UndergroundPlanner.ground(terrain, way.x()[base], way.z()[base]) - way.floor()[base] < deep) {
            base--;
        }
        if (base < 6) return null;
        int most = base + 1 + LONGEST;
        double[] xs = Arrays.copyOf(way.x(), most);
        double[] zs = Arrays.copyOf(way.z(), most);
        float[] grounds = new float[most];
        int[] land = new int[most];
        Arrays.fill(land, Integer.MAX_VALUE);
        for (int i = 0; i <= base; i++) grounds[i] = way.floor()[i] + 0.5F;

        double heading = Math.atan2(zs[base] - zs[base - 5], xs[base] - xs[base - 5]);
        double turnTo = between(random, -1.7, 1.7);
        int bend = 10 + random.nextInt(12);
        double climb = between(random, 0.3, 0.66);
        double open = between(random, 0.38, 0.62);
        double wide = between(random, 0.03, 0.08);
        double wideRate = between(random, 0.12, 0.24);
        double wild = between(random, 0.03, 0.12);
        double wildRate = between(random, 0.35, 0.6);
        double phase = between(random, 0, 6.28);
        int tall = 4 + random.nextInt(4);
        int lintel = 3 + random.nextInt(2);
        int still = 2 + random.nextInt(4);
        double x = xs[base];
        double z = zs[base];
        double ground = grounds[base];
        int lip = -1;
        for (int i = base + 1; i < most; i++) {
            double turn = (i - base <= bend ? turnTo / bend : 0) + wide * Math.sin(phase + i * wideRate)
                    + wild * Math.sin(phase * 2 + i * wildRate);
            if (lip >= 0) {
                // In the open it follows the lower land, as water would have.
                double to = heights(x, z, heading + 0.7) - heights(x, z, heading - 0.7);
                turn -= Math.clamp(to * 0.02, -0.07, 0.07);
            }
            heading += Math.clamp(turn, -0.3, 0.3);
            x += Math.cos(heading);
            z += Math.sin(heading);
            xs[i] = x;
            zs[i] = z;
            int floor = (int) Math.floor(ground);
            if (i % 2 == 0 && !free(way, xs, zs, i, floor)) return null;
            int height = UndergroundPlanner.ground(terrain, x, z);
            if (height - floor < 30) {
                int bx = block(x);
                int bz = block(z);
                height = terrain.floor(bx, bz);
                land[i] = height;
                if (height < terrain.seaLevel() || terrain.water(bx, bz)) return null;
            }
            if (lip < 0 && height - floor <= tall + lintel) lip = i;
            double rate;
            if (lip < 0) {
                rate = climb * (1 + 0.5 * Math.sin(phase + i * 0.4));
            } else if (i < lip + still) {
                rate = 0;
            } else {
                boolean falls = heights(x, z, heading) <= floor + 1;
                rate = falls ? 0.04 : open * (1 + 0.75 * Math.sin(phase + i * 0.7));
            }
            if (lip >= 0 && height - floor > tall + lintel + 5) return null;
            ground += Math.min(STEEPEST, rate);
            grounds[i] = (float) ground;
            floor = (int) Math.floor(ground);
            if (lip < 0 || height > floor + 1) continue;

            // Out: the step must be one a player can take back up, on dry land.
            int far = terrain.floor(block(x + Math.cos(heading) * 3), block(z + Math.sin(heading) * 3));
            if (height < floor - 2 || far < floor - 5 || !ways.dry(block(x), block(z), height)
                    || terrain.nearVillage(block(x), block(z))) {
                return null;
            }
            int over = land[Math.max(base + 1, lip - 5)];
            double hill = over == Integer.MAX_VALUE ? 12 : Math.clamp(over - height, 0, 12);
            double score = hill * 0.9 - (i - lip) * 0.22 + random.nextDouble() * 3;
            int size = i + 1;
            return new Route(Arrays.copyOf(xs, size), Arrays.copyOf(zs, size), Arrays.copyOf(grounds, size),
                    Arrays.copyOf(land, size), base + 1, lip, tall, lintel, score);
        }
        return null;
    }

    /** The land some way off in a direction. */
    private int heights(double x, double z, double heading) {
        return UndergroundPlanner.ground(terrain, x + Math.cos(heading) * 9, z + Math.sin(heading) * 9);
    }

    /** Whether the new stretch keeps clear of the river, its halls, structures and its own way here. */
    private boolean free(Way way, double[] xs, double[] zs, int i, int floor) {
        double x = xs[i];
        double z = zs[i];
        if (!ways.inside(x, z) || ways.nearRiver(x, z, 10)) return false;
        for (var hall : river.halls) {
            if (Math.hypot(x - hall.x(), z - hall.z()) < hall.rim().at(Math.atan2(z - hall.z(), x - hall.x())) + 10) return false;
        }
        if (river.inflow != null && river.inflow.away(x, z) < (river.inflow.pit() == null ? 14 : 48)) return false;
        for (int j = 0; j < i - 16; j += 3) {
            if (Math.hypot(x - xs[j], z - zs[j]) < 11) return false;
        }
        return !planner.blocked(terrain, block(x), block(z), floor);
    }

    /** Gives a route its widths, sides, roof and, for some, its brook. */
    private Way shape(Way way, Route route, Seep seep, SplittableRandom random) {
        int size = route.size();
        int from = route.from;
        int lip = route.lip;
        float[] left = new float[size];
        float[] right = new float[size];
        float[] steep = new float[size];
        int[] height = Arrays.copyOf(way.height(), size);
        int[] floors = new int[size];
        int[] sky = new int[size];
        Arrays.fill(sky, Integer.MIN_VALUE);
        int start = Math.min(from, way.size() - 1);
        for (int i = 0; i < size; i++) {
            floors[i] = block(route.ground[i]);
            left[i] = right[i] = i < way.size() ? way.half()[i] : way.half()[start];
        }
        double[][] wander = new double[2][];
        for (int k = 0; k < 2; k++) {
            wander[k] = new double[]{between(random, 1.5, 2.7), between(random, 0.4, 1), between(random, 0.15, 0.3),
                    between(random, 0, 6.28), between(random, 0.2, 0.6), between(random, 0.45, 0.8), between(random, 0, 6.28),
                    between(random, 0.5, 2.3)};
        }
        double wall = between(random, 1.8, 4);
        double slope = between(random, 0.65, 1.25);
        for (int i = from; i < size; i++) {
            double in = Math.min(1, (i - from) / 6.0);
            double near = Math.exp(-(i - lip) * (i - lip) / 20.0);
            for (int k = 0; k < 2; k++) {
                double[] of = wander[k];
                double half = of[0] + of[1] * Math.sin(i * of[2] + of[3]) + of[4] * Math.sin(i * of[5] + of[6]) + of[7] * near;
                if (seep != null) half = Math.max(half, way.half()[i] * 0.95);
                float[] to = k == 0 ? left : right;
                to[i] = (float) (to[start] * (1 - in) + Math.clamp(half, 1.3, 5.5) * in);
            }
            double away = Math.clamp((i - lip) / 9.0, 0.0, 1.0);
            steep[i] = (float) (wall * (1 - away) + slope * away);
            if (seep == null) {
                int before = way.height()[start];
                int tall = (int) Math.round(before * (1 - in) + route.tall * in);
                // The roof stays under the land, whatever the tall crack it comes from.
                int room = route.land[i] == Integer.MAX_VALUE ? tall : route.land[i] - floors[i] - route.lintel;
                height[i] = Math.max(3, Math.min(tall, room));
            } else {
                height[i] = way.height()[i];
            }
        }
        for (int i = lip; i < size; i++) {
            int most = route.land[i] == Integer.MAX_VALUE ? floors[i] + height[i] : route.land[i];
            double[] normal = normal(route.x, route.z, i);
            for (int side = -10; side <= 10; side += 5) {
                most = Math.max(most, terrain.floor(block(route.x[i] + normal[0] * side), block(route.z[i] + normal[1] * side)));
            }
            sky[i] = most + UndergroundWays.ABOVE;
        }
        long seed = river.key ^ SALT + block(route.x[size - 1]) * 31L + block(route.z[size - 1]);
        var mouth = new UndergroundMouth(seed, from, lip, between(random, -0.2, 0.45), route.ground, left, right, steep, null, List.of());
        if (seep == null && random.nextDouble() < BROOKS && !river.lava()) {
            Brook brook = null;
            for (int i = 0; i < 12 && brook == null; i++) brook = brook(route, left, right, random.split());
            if (brook != null) mouth = mouth.with(brook);
        }
        float[] half = new float[size];
        for (int i = 0; i < size; i++) half[i] = i < from ? way.half()[i] : Math.max(left[i], right[i]);
        Way found = new Way(route.x, route.z, floors, half, height, sky, way.hall(), way.inner(), mouth);
        if (mouth.brook() == null) return found;
        return found.with(mouth.with(mouth.brook().heard(impact(found))));
    }

    /**
     * A brook that rises on the land beside a mouth, falls into a pool at its foot and goes on inwards over a few steps
     * beside the way, to end in a last pool. Widens the ground of the mouth where it runs.
     */
    private Brook brook(Route route, float[] left, float[] right, SplittableRandom random) {
        int lip = route.lip;
        int at = lip + 1 + random.nextInt(3);
        if (at + 2 >= route.size() || at - 6 <= route.from) return null;
        int side = random.nextBoolean() ? 1 : -1;
        double out = between(random, 2.2, 3.0);
        double pool = between(random, 1.3, 1.8);
        double[] normal = normal(route.x, route.z, at);
        double heading = Math.atan2(normal[1] * side, normal[0] * side) + between(random, -0.6, 0.6);
        double width = between(random, 0.9, 1.5);
        double spring = between(random, 1.6, 2.6);
        double curve = between(random, -0.14, 0.14);
        int length = 7 + random.nextInt(9);

        double[] ux = new double[length];
        double[] uz = new double[length];
        double x = route.x[at] + Math.cos(heading) * (out + 0.7);
        double z = route.z[at] + Math.sin(heading) * (out + 0.7);
        int lowest = Integer.MAX_VALUE;
        int highest = Integer.MIN_VALUE;
        for (int i = 0; i < length; i++) {
            if (i > 1) heading += curve + 0.12 * Math.sin(i * 0.9 + curve * 40);
            x += Math.cos(heading);
            z += Math.sin(heading);
            ux[i] = x;
            uz[i] = z;
            if (!ways.inside(x, z) || ways.nearRiver(x, z, 8)) return null;
            int reach = i > length - 4 ? 3 : 2;
            for (int k = -1; k <= 1; k++) {
                int bx = block(x - Math.sin(heading) * reach * k);
                int bz = block(z + Math.cos(heading) * reach * k);
                if (terrain.water(bx, bz)) return null;
                int land = terrain.floor(bx, bz);
                // Close to the mouth the rock that carries it is its own; further off it lies in the land.
                if (k == 0 || i > 1) lowest = Math.min(lowest, land);
                highest = Math.max(highest, land);
            }
            for (int j = route.from; j < route.size(); j++) {
                double away = Math.hypot(x - route.x[j], z - route.z[j]);
                if (away < 4 + Math.min(3, i * 0.6) - (Math.abs(j - at) < 5 ? 2.5 : 0)) return null;
            }
        }
        int end = at - 3;
        int level = block(route.ground[end]);
        if (highest - lowest > 3 || lowest - level < 4 || lowest < terrain.seaLevel()) return null;
        // Where it freezes the spring would turn to ice and leave the fall dry; in dry country none rises.
        BlockPos source = new BlockPos(block(ux[length - 1]), lowest, block(uz[length - 1]));
        var biome = terrain.biome(source.getX(), lowest, source.getZ()).value();
        if (!biome.hasPrecipitation() || biome.coldEnoughToSnow(source, terrain.seaLevel())) return null;

        List<double[]> points = new ArrayList<>();
        for (int i = length - 1; i >= 0; i--) {
            double half = i > length - 4 ? spring : width;
            points.add(new double[]{ux[i], uz[i], lowest, half});
        }
        int above = points.size() - 1;
        double inner = between(random, 1.7, 2.1);
        double narrow = between(random, 0.85, 1.15);
        int steps = random.nextInt(4);
        int next = at;
        for (int step = 0; ; step++) {
            for (int i = next; i >= end; i--) {
                double in = Math.clamp((at - i) / 5.0, 0.0, 1.0);
                double beside = out * (1 - in) + inner * in;
                double half = step == 0 ? pool : i == end || step == steps ? narrow + 0.3 : narrow;
                double[] across = normal(route.x, route.z, i);
                points.add(new double[]{route.x[i] + across[0] * side * beside, route.z[i] + across[1] * side * beside,
                        level, half});
                float[] ground = side > 0 ? right : left;
                ground[i] = (float) Math.max(ground[i], beside + half + 0.6);
            }
            if (step == steps) break;
            // The next pool lies two blocks lower or more, where the ground of the gallery has come down as far.
            int start = end - 1;
            int target = level - 2 - (random.nextDouble() < 0.3 ? 1 : 0);
            int stop = start;
            while (stop > route.from + 5 && block(route.ground[stop]) > target) stop--;
            stop = Math.max(route.from + 5, stop - random.nextInt(3));
            if (start - stop < 2 || start - stop > 14 || block(route.ground[stop]) > level - 2) break;
            next = start;
            end = stop;
            level = block(route.ground[stop]);
        }
        int size = points.size();
        double[] xs = new double[size];
        double[] zs = new double[size];
        int[] levels = new int[size];
        float[] halves = new float[size];
        for (int i = 0; i < size; i++) {
            double[] point = points.get(i);
            xs[i] = point[0];
            zs[i] = point[1];
            levels[i] = (int) point[2];
            halves[i] = (float) point[3];
        }
        return new Brook(xs, zs, levels, halves, above, highest + UndergroundWays.ABOVE, null);
    }

    /** Where the brook of a mouth lands, for its spray and sound, or null if it doesn't fall anywhere. */
    private WaterfallEffects.Impact impact(Way way) {
        Brook brook = way.mouth().brook();
        int x = block(brook.x()[brook.lip() + 1]);
        int z = block(brook.z()[brook.lip() + 1]);
        int upper = brook.level()[brook.lip()];
        int lower = brook.level()[brook.lip() + 1];
        BlockPos best = null;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                if (water(way, x + dx, z + dz) != lower) continue;
                boolean falls = false;
                for (Direction side : Direction.Plane.HORIZONTAL) {
                    falls |= water(way, x + dx + side.getStepX(), z + dz + side.getStepZ()) == upper;
                }
                BlockPos pos = new BlockPos(x + dx, lower + 1, z + dz);
                if (falls && (best == null || pos.distToCenterSqr(brook.x()[brook.lip() + 1], lower + 1.5, brook.z()[brook.lip() + 1])
                        < best.distToCenterSqr(brook.x()[brook.lip() + 1], lower + 1.5, brook.z()[brook.lip() + 1]))) {
                    best = pos;
                }
            }
        }
        return best == null ? null : new WaterfallEffects.Impact(best, 2, Math.clamp(upper - lower, 3, 192), Direction.NORTH);
    }

    private int water(Way way, int x, int z) {
        int index = UndergroundMouth.nearest(way, x + 0.5, z + 0.5);
        var column = way.mouth().column(way, List.of(), null, index, x, z, river.look(way.hall()));
        return column == null || !column.wet() ? Integer.MIN_VALUE : column.water();
    }

    /** Whether surface water needs the rock where the new stretch, its sides or its brook would open it. */
    private boolean crosses(Way way) {
        UndergroundMouth mouth = way.mouth();
        List<int[]> spots = new ArrayList<>();
        for (int i = mouth.from(); i < way.size(); i += 2) {
            boolean open = i >= mouth.lip();
            int top = open ? way.sky()[i] : way.floor()[i] + way.height()[i] + 3;
            double[] normal = normal(way.x(), way.z(), i);
            double reach = way.half()[i] + (open ? 7 : 2);
            for (int side = -1; side <= 1; side++) {
                spots.add(new int[]{block(way.x()[i] + normal[0] * side * reach), block(way.z()[i] + normal[1] * side * reach), top});
            }
        }
        if (mouth.brook() != null) {
            for (int i = 0; i <= mouth.brook().lip(); i++) {
                for (int side = -3; side <= 3; side += 3) {
                    spots.add(new int[]{block(mouth.brook().x()[i]) + side, block(mouth.brook().z()[i]), mouth.brook().sky()});
                    spots.add(new int[]{block(mouth.brook().x()[i]), block(mouth.brook().z()[i]) + side, mouth.brook().sky()});
                }
            }
        }
        return planner.surface().crosses(spots, river.inflow);
    }

    /** The direction across a way at one of its points, a block long. */
    private static double[] normal(double[] x, double[] z, int i) {
        int behind = Math.max(0, i - 1);
        int ahead = Math.min(x.length - 1, i + 1);
        double dx = x[ahead] - x[behind];
        double dz = z[ahead] - z[behind];
        double run = Math.max(1.0e-6, Math.hypot(dx, dz));
        return new double[]{-dz / run, dx / run};
    }

    private static double between(SplittableRandom random, double low, double high) {
        return low + random.nextDouble() * (high - low);
    }

    private static int block(double value) {
        return (int) Math.floor(value);
    }
}
