package wherewaterfalls;

import wherewaterfalls.UndergroundRiver.Hall;
import wherewaterfalls.UndergroundRiver.Outline;
import wherewaterfalls.UndergroundRiver.Seep;
import wherewaterfalls.UndergroundRiver.Shaft;
import wherewaterfalls.UndergroundRiver.Spring;
import wherewaterfalls.UndergroundRiver.Way;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Finds ways into an underground river from the land above: dry galleries that wind up from the shore of a hall to a
 * cave mouth, on a hillside where there is one, and skylights over the lakes of shallow halls.
 */
final class UndergroundWays {
    /** Galleries drawn for a place; those that head for water cost next to nothing. */
    private static final int TRIES = 140;
    /** How many galleries that come out somewhere are compared. */
    private static final int COMPARED = 6;
    private static final int LONGEST = 330;
    /** Points drawn beyond the place where a gallery should come out, in case the land lies higher there. */
    private static final int SPARE = 34;
    /** Rock kept between a gallery and any part of the river it doesn't start from. */
    private static final int APART = 6;
    /** How close to the land the roof of a gallery opens to the sky. */
    private static final int THIN = 3;
    /** Rock left over a gallery that levels out before it leaves a slope: enough for a spring in its roof. */
    private static final int LINTEL = 11;
    /** Air above the land that belongs to a mouth or a skylight. */
    static final int ABOVE = 6;
    /** Dry land wanted around a mouth. */
    private static final int DRY = 9;
    /** Rock over a gallery that no watercourse is expected to cut through. */
    private static final int DEEP = 26;
    private static final int DEEPEST_SKYLIGHT = 34;

    private final UndergroundRiver river;
    private final WatercourseTerrain terrain;
    private final UndergroundPlanner planner;
    private final SplittableRandom random;
    private final double lowX;
    private final double lowZ;
    private final double highX;
    private final double highZ;
    private final Land land;

    UndergroundWays(UndergroundRiver river, WatercourseTerrain terrain, UndergroundPlanner planner,
                    SplittableRandom random, Land land) {
        this.land = land;
        int cellX = land.x0;
        int cellZ = land.z0;
        this.river = river;
        this.terrain = terrain;
        this.planner = planner;
        this.random = random;
        lowX = cellX + 22;
        lowZ = cellZ + 22;
        highX = cellX + UndergroundPlanner.CELL - 22;
        highZ = cellZ + UndergroundPlanner.CELL - 22;
    }

    /** Where a cell has dry land, read on a wide grid once for every river tried in it. */
    static final class Land {
        private static final int SPACING = 64;
        private static final int SIDE = UndergroundPlanner.CELL / SPACING;
        final int x0;
        final int z0;
        private final List<int[]> dry = new ArrayList<>();
        private int highest = Integer.MIN_VALUE;

        Land(WatercourseTerrain terrain, int x0, int z0) {
            this.x0 = x0;
            this.z0 = z0;
            for (int i = 0; i < SIDE; i++) {
                for (int j = 0; j < SIDE; j++) {
                    int x = x0 + i * SPACING + SPACING / 2;
                    int z = z0 + j * SPACING + SPACING / 2;
                    int ground = UndergroundPlanner.ground(terrain, x, z);
                    highest = Math.max(highest, ground);
                    if (ground >= terrain.seaLevel()) dry.add(new int[]{x, z});
                }
            }
        }

        int highest() {
            return highest;
        }

        boolean none() {
            return dry.isEmpty();
        }

        /** Whether dry land lies about as far as a gallery runs, in one direction or, with no spread, in any. */
        boolean towards(double x, double z, double heading, double spread) {
            for (int[] at : dry) {
                double dx = at[0] - x;
                double dz = at[1] - z;
                double away = dx * dx + dz * dz;
                if (away < 40 * 40 || away > 260 * 260) continue;
                if (spread >= Math.PI || Math.cos(Math.atan2(dz, dx) - heading) > Math.cos(spread)) return true;
            }
            return false;
        }
    }

    /** A gallery drawn up to about where it comes out, before the land there is read block by block. */
    private record Draft(double[] x, double[] z, int[] floor, float[] half, int[] height, int hall, int inner,
                         double score, SplittableRandom random) {}

    /** A gallery, and the spring in its mouth if it has one. */
    record Entrance(Way way, Seep seep) {}

    /** One gallery, sometimes two, or none if the river can't be reached from dry land here. */
    List<Entrance> galleries() {
        List<Integer> halls = new ArrayList<>();
        for (int i = 0; i < river.halls.size(); i++) halls.add(i);
        // A cave over several cells is looked at cell by cell.
        halls.removeIf(i -> river.halls.get(i).x() < lowX || river.halls.get(i).z() < lowZ || river.halls.get(i).x() > highX
                || river.halls.get(i).z() > highZ);
        if (halls.isEmpty()) return List.of();
        halls.sort(Comparator.comparingInt(i -> -river.halls.get(i).pool()));
        List<Draft> found = new ArrayList<>();
        for (int i = 0; i < TRIES && found.size() < COMPARED; i++) {
            // Mostly from the highest hall, which the shortest climb reaches.
            int hall = halls.get((int) (Math.pow(random.nextDouble(), 2) * halls.size()));
            Draft one = gallery(hall, random.split());
            UndergroundPlanner.DRAWN.increment();
            if (one != null) found.add(one);
        }
        found.sort(Comparator.comparingDouble(one -> -one.score));
        List<Entrance> ways = new ArrayList<>();
        int wanted = random.nextDouble() < 0.25 ? 2 : 1;
        var mouths = new UndergroundMouths(this, river, terrain, planner);
        for (Draft one : found) {
            if (ways.size() == wanted) break;
            if (!ways.isEmpty() && ways.getFirst().way.hall() == one.hall) continue;
            // Where the land falls away in front, a gallery may level out and leave the slope under a roof of rock.
            Entrance entrance = one.random.nextDouble() < 0.85 ? comeOut(one, true) : null;
            if (entrance == null) entrance = comeOut(one, false);
            // Nothing wet lies on the way into a river of lava.
            if (entrance != null && river.lava()) entrance = new Entrance(entrance.way, null);
            if (entrance == null || !ways.isEmpty() && meet(ways.getFirst().way, entrance.way)) continue;
            UndergroundPlanner.OUT.increment();
            if (crosses(entrance.way)) UndergroundPlanner.CUT.increment();
            else ways.add(mouths.natural(entrance, ways.isEmpty() ? null : ways.getFirst().way));
        }
        return ways;
    }

    private Draft gallery(int index, SplittableRandom random) {
        Hall hall = river.halls.get(index);
        double angle = random.nextDouble() * Math.PI * 2;
        double rim = hall.rim().at(angle);
        double wallX = hall.x() + Math.cos(angle) * rim;
        double wallZ = hall.z() + Math.sin(angle) * rim;
        if (hall.terraces() > 0 && Math.cos(angle - hall.terraceAngle()) > 0.1 || !land.towards(wallX, wallZ, angle, 0.7)
                || nearRiver(wallX, wallZ, 8)) {
            return null;
        }

        double width = between(random, 1.7, 3.1);
        int height = 4 + random.nextInt(4);
        // Tall and narrow like a crack, or low and wide.
        if (random.nextDouble() < 0.25) {
            width = between(random, 1.5, 1.9);
            height = 9 + random.nextInt(6);
        }
        double steep = between(random, 0.5, 0.95);
        double wave = between(random, 0.02, 0.06);
        double rate = between(random, 0.03, 0.09);
        double phase = between(random, 0, 6.28);
        double steps = between(random, 0.08, 0.2);
        int chamber = 25 + random.nextInt(60);
        int chamberLength = 12 + random.nextInt(10);
        double chamberSize = random.nextDouble() < 0.7 ? between(random, 1.5, 4) : 0;

        double[] xs = new double[LONGEST];
        double[] zs = new double[LONGEST];
        int[] floors = new int[LONGEST];
        float[] halves = new float[LONGEST];
        int[] heights = new int[LONGEST];
        double heading = angle + between(random, -0.25, 0.25);
        double x = hall.x() + Math.cos(angle) * rim * 0.72;
        double z = hall.z() + Math.sin(angle) * rim * 0.72;
        int level = (int) (rim * 0.28) + 4;
        int floor = hall.pool();
        double climbed = 0;
        double score = 0;
        int out = -1;
        int next = 0;
        int size = 0;
        for (int i = 0; i < LONGEST && (out < 0 || i <= out + SPARE); i++) {
            if (i > 0) {
                x += Math.cos(heading);
                z += Math.sin(heading);
            }
            if (i > level) {
                heading += wave * Math.sin(phase + i * rate);
                climbed += Math.min(1, steep * (1 + 0.6 * Math.sin(phase + i * steps)));
                if (climbed >= 1) {
                    climbed--;
                    floor++;
                }
            }
            double swell = i > chamber && i < chamber + chamberLength
                    ? chamberSize * Math.sin(Math.PI * (i - chamber) / chamberLength) : 0;
            xs[i] = x;
            zs[i] = z;
            floors[i] = floor;
            halves[i] = (float) (width + swell + 0.4 * Math.sin(i * 0.31 + phase));
            heights[i] = height + (int) swell;
            size = i + 1;
            boolean outside = x < lowX || z < lowZ || x > highX || z > highZ;
            if (out >= 0) {
                if (outside || nearRiver(x, z, halves[i] + APART)) {
                    size = i;
                    break;
                }
                continue;
            }
            if (outside) return null;
            if (i <= level) continue;

            if (i % 3 == 0) {
                double away = Math.hypot(x - hall.x(), z - hall.z());
                double edge = hall.rim().at(Math.atan2(z - hall.z(), x - hall.x()));
                if (i > level + 14 && away < edge + halves[i] + 3 || nearRiver(x, z, halves[i] + APART)) return null;
                for (int h = 0; h < river.halls.size(); h++) {
                    Hall other = river.halls.get(h);
                    if (h != index && Math.hypot(x - other.x(), z - other.z()) < other.rim().reach() + halves[i] + APART) {
                        return null;
                    }
                }
                for (int j = 0; j < i - 24; j += 4) {
                    if (Math.hypot(x - xs[j], z - zs[j]) < 14) return null;
                }
                if (planner.blocked(terrain, block(x), block(z), floor)) return null;
            }
            // Deep under the land there is nothing to read for a while.
            if (i < next) continue;
            int ground = UndergroundPlanner.ground(terrain, x, z);
            if (ground - floor - heights[i] > 40) next = i + 8;
            // Land this low lies under a sea or a river.
            if (ground - floor - heights[i] < 24 && ground < terrain.seaLevel() - 1) return null;
            if (ground > floor + 1) continue;
            int before = Math.max(0, i - 12);
            int behind = UndergroundPlanner.ground(terrain, xs[before], zs[before]);
            if (ground < terrain.seaLevel() || terrain.nearVillage(block(x), block(z))) return null;
            // A mouth in a slope is seen from afar; one on flat land is a pit.
            score = Math.clamp(behind - ground, 0, 14) * 1.5 - i * 0.03 + random.nextDouble() * 3;
            out = i;
        }
        return out < 0 ? null : new Draft(Arrays.copyOf(xs, size), Arrays.copyOf(zs, size), Arrays.copyOf(floors, size),
                Arrays.copyOf(halves, size), Arrays.copyOf(heights, size), index, level + 8 + random.nextInt(18), score,
                random);
    }

    /** Follows a drawn gallery out block by block, or returns null if it meets water or comes out over a cliff. */
    private Entrance comeOut(Draft draft, boolean flat) {
        int size = draft.x.length;
        int[] floors = draft.floor.clone();
        float[] halves = draft.half.clone();
        int[] sky = new int[size];
        int[] grounds = new int[size];
        Arrays.fill(sky, Integer.MIN_VALUE);
        Arrays.fill(grounds, Integer.MAX_VALUE);
        int level = Integer.MIN_VALUE;
        for (int i = draft.inner; i < size; i++) {
            double x = draft.x[i];
            double z = draft.z[i];
            if (level != Integer.MIN_VALUE) floors[i] = Math.min(floors[i], level);
            int roof = floors[i] + draft.height[i];
            if (UndergroundPlanner.ground(terrain, x, z) - roof > 20) continue;
            int bx = block(x);
            int bz = block(z);
            int ground = grounds[i] = terrain.floor(bx, bz);
            if (flat && level == Integer.MIN_VALUE && ground - roof <= LINTEL) level = floors[i];
            if (ground - roof <= THIN) sky[i] = Math.max(ground, roof) + ABOVE;
            if ((i % 3 == 0 || ground <= floors[i] + 1) && terrain.water(bx, bz)) return null;
            if (ground > floors[i] + 1) continue;

            // The step out must be one a player can take back up.
            int ahead = Math.min(size - 1, i + 3);
            if (ground < floors[i] - 2 || terrain.floor(block(draft.x[ahead]), block(draft.z[ahead])) < floors[i] - 5
                    || !dry(bx, bz, ground)) {
                return null;
            }
            int behind = terrain.floor(block(draft.x[Math.max(0, i - 9)]), block(draft.z[Math.max(0, i - 9)]));
            // The mouth flares out, most of all on flat land, where a narrow one would be missed.
            double flare = between(draft.random, 0.8, 2.2) + (behind - ground < 4 ? 1.6 : 0);
            for (int k = Math.max(draft.inner, i - 14); k <= i; k++) {
                halves[k] += (float) (flare * Math.min(1, (k - i + 14) / 9.0));
            }
            int count = i + 1;
            Way way = new Way(Arrays.copyOf(draft.x, count), Arrays.copyOf(draft.z, count),
                    Arrays.copyOf(floors, count), Arrays.copyOf(halves, count), Arrays.copyOf(draft.height, count),
                    Arrays.copyOf(sky, count), draft.hall, draft.inner, null);
            return new Entrance(way, level == Integer.MIN_VALUE || draft.random.nextDouble() > 0.8 ? null
                    : seep(way, grounds, level, draft.random));
        }
        return null;
    }

    /**
     * A spring that leaves the hillside: a pool along one side of a level mouth, out into the daylight, with one or
     * two thin falls into it from the rock over the entrance.
     */
    private Seep seep(Way way, int[] grounds, int level, SplittableRandom random) {
        int last = way.size() - 1;
        int from = last;
        while (from > way.inner() && way.floor()[from - 1] == level) from--;
        // The last place with rock enough over it to hold a source.
        int at = last;
        while (at > from && (grounds[at] == Integer.MAX_VALUE
                || grounds[at] < level + way.height()[at] + 6)) at--;
        if (at <= from || last - at > 20) return null;
        double dx = way.x()[last] - way.x()[at];
        double dz = way.z()[last] - way.z()[at];
        double run = Math.hypot(dx, dz);
        if (run < 2) return null;
        int side = random.nextBoolean() ? 1 : -1;
        double across = Math.min(way.half()[at], way.half()[last]) * between(random, 0.42, 0.55);
        double beside = side * across * 1.05;
        double along = run / 2 + between(random, 2, 3.5);
        double x = (way.x()[at] + way.x()[last]) / 2 - dz / run * beside;
        double z = (way.z()[at] + way.z()[last]) / 2 + dx / run * beside;
        Outline rim = new Outline(Math.sqrt(along * across), Math.sqrt(along / across), Math.atan2(dz, dx),
                between(random, 0, 0.12), between(random, 0, 6.28), between(random, 0, 0.12), between(random, 0, 6.28),
                0, 0);
        List<Spring> springs = new ArrayList<>();
        for (int i = 0; i < 6 && springs.size() < 2; i++) {
            double back = random.nextInt(4);
            int sx = block(way.x()[at] - dx / run * back - dz / run * beside * between(random, 0.6, 1.3));
            int sz = block(way.z()[at] - dz / run * back + dx / run * beside * between(random, 0.6, 1.3));
            double away = Math.hypot(sx + 0.5 - x, sz + 0.5 - z);
            int y = level + way.height()[at] + 2 + random.nextInt(2);
            if (away > rim.at(Math.atan2(sz + 0.5 - z, sx + 0.5 - x)) - 0.8 || terrain.floor(sx, sz) < y + 2) continue;
            if (springs.stream().anyMatch(one -> Math.abs(one.x() - sx) + Math.abs(one.z() - sz) < 3)) continue;
            springs.add(new Spring(sx, sz, y, level));
        }
        return springs.isEmpty() ? null : new Seep(x, z, rim, level, springs);
    }

    /** Whether a place lies far enough inside the river's cell. */
    boolean inside(double x, double z) {
        return x >= lowX && z >= lowZ && x <= highX && z <= highZ;
    }

    boolean nearRiver(double x, double z, double reach) {
        var points = river.points;
        for (int i = 0; i < points.size(); i++) {
            double needed = points.wall[i] + reach;
            double dx = points.x[i] - x;
            double dz = points.z[i] - z;
            if (dx * dx + dz * dz < needed * needed) return true;
        }
        return false;
    }

    /** Whether no water stands around a place on land, at or above its height. */
    boolean dry(int x, int z, int ground) {
        if (ground < terrain.seaLevel()) return false;
        for (int dx = -DRY; dx <= DRY; dx += DRY) {
            for (int dz = -DRY; dz <= DRY; dz += DRY) {
                if (terrain.water(x + dx, z + dz)) return false;
            }
        }
        return true;
    }

    static boolean meet(Way a, Way b) {
        for (int i = 0; i < a.size(); i += 4) {
            for (int j = 0; j < b.size(); j += 4) {
                if (Math.hypot(a.x()[i] - b.x()[j], a.z()[i] - b.z()[j]) < 18) return true;
            }
        }
        return false;
    }

    /** Whether a watercourse on the surface runs where a gallery would open. */
    private boolean crosses(Way way) {
        List<int[]> spots = new ArrayList<>();
        for (int i = 0; i < way.size() && river.inflow != null; i++) {
            if (river.inflow.away(way.x()[i], way.z()[i]) < way.half()[i] + 6) return true;
        }
        for (int i = 0; i < way.size(); i += 3) {
            int top = way.sky()[i] != Integer.MIN_VALUE ? way.sky()[i] : way.floor()[i] + way.height()[i] + 2;
            // Few watercourses cut deeper than this, and planning those around a whole gallery is slow.
            if (UndergroundPlanner.ground(terrain, way.x()[i], way.z()[i]) - top > DEEP) continue;
            int reach = (int) Math.ceil(way.half()[i]) + 2;
            for (int side = -1; side <= 1; side++) {
                spots.add(new int[]{block(way.x()[i]) + side * reach, block(way.z()[i]), top});
                spots.add(new int[]{block(way.x()[i]), block(way.z()[i]) + side * reach, top});
            }
        }
        return planner.surface().crosses(spots, river.inflow);
    }

    /** Open shafts over the lakes of halls close under the land. */
    List<Shaft> skylights() {
        List<Shaft> shafts = new ArrayList<>();
        if (river.lava()) return shafts;
        for (Hall hall : river.halls) {
            if (random.nextDouble() > 0.7) continue;
            for (int i = 0; i < 5; i++) {
                double angle = random.nextDouble() * Math.PI * 2;
                double radius = between(random, 2.2, 5.5);
                double most = hall.lakeAt(angle) - radius - 1;
                if (most <= 0) continue;
                double away = most * random.nextDouble();
                double x = hall.x() + Math.cos(angle) * away;
                double z = hall.z() + Math.sin(angle) * away;
                Outline rim = new Outline(radius, between(random, 1, 1.4), between(random, 0, 3.14),
                        between(random, 0, 0.18), between(random, 0, 6.28), between(random, 0, 0.18),
                        between(random, 0, 6.28), 0, 0);
                if (river.inflow != null && river.inflow.away(x, z) < rim.reach() + (river.inflow.pit() == null ? 8 : 40)) continue;
                int natural = hall.roof(angle, away / hall.rim().at(angle)) + 3;
                if (UndergroundPlanner.ground(terrain, x, z) - natural > DEEPEST_SKYLIGHT + 6) continue;
                int lowest = Integer.MAX_VALUE;
                int highest = Integer.MIN_VALUE;
                List<int[]> spots = new ArrayList<>();
                for (int side = -1; side < 8; side++) {
                    double reach = side < 0 ? 0 : rim.reach() + 2;
                    int bx = block(x + Math.cos(side * Math.PI / 4) * reach);
                    int bz = block(z + Math.sin(side * Math.PI / 4) * reach);
                    int ground = terrain.floor(bx, bz);
                    lowest = Math.min(lowest, ground);
                    highest = Math.max(highest, ground);
                    spots.add(new int[]{bx, bz, ground + ABOVE});
                }
                if (highest - lowest > 9 || lowest - natural > DEEPEST_SKYLIGHT || !dry(block(x), block(z), lowest)
                        || terrain.nearVillage(block(x), block(z)) || planner.surface().crosses(spots, river.inflow)) {
                    continue;
                }
                shafts.add(new Shaft(x, z, rim, highest + ABOVE, natural));
                break;
            }
        }
        return shafts;
    }

    private static double between(SplittableRandom random, double low, double high) {
        return low + random.nextDouble() * (high - low);
    }

    private static int block(double value) {
        return (int) Math.floor(value);
    }
}
