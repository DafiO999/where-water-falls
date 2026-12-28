package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.Int2ByteOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Falls that froze from their edge down to their pool, on cliffs in the snow. A brook comes to the edge under ice, out of a
 * small frozen tarn or from under the snow; the fall itself is a {@link FrozenCurtain} along the cliff's own contour; at its
 * foot lies a frozen pool, thin in places over the water in it. All its water stands still under ice, so none can run.
 *
 * <p>The world is divided into squares, few of which are drawn, never two side by side. Frozen falls rank below every
 * other water of the mod: they are planned after it and only where nothing else is, so nothing changes because of one.
 */
final class FrozenFalls {
    private static final long SALT = 0x46726F7A656E4661L;
    /** Size of the squares that hold one fall at most. */
    static final int SQUARE = 256;
    /** Share of the squares that are drawn, before those beside a better one are left out. */
    static final double CHANCE = 0.3;
    /** Spacing of the first look at the land, and how far inside its square a fall has its middle. */
    private static final int COARSE = 8;
    private static final int MARGIN = 48;
    /** Places looked at closely in a square, and how far apart they are. */
    private static final int SPOTS = 7;
    private static final int APART = 22;
    /** The least the land drops over sixteen blocks, and how high a fall is. */
    private static final int LEAST_SLOPE = 8;
    private static final int LEAST_HIGH = 9;
    private static final int MOST_HIGH = 46;
    /** Columns kept between a fall and any other water of the mod. */
    private static final int CLEAR = 3;

    static final byte WATER = 5;
    static final byte BRITTLE = 6;
    /** Has to be solid, whatever it is. */
    static final byte HOLD = 7;
    /** Ground of the land's own kind. */
    static final byte SOIL = 8;

    static final LongAdder SEARCHED = new LongAdder();
    static final LongAdder NANOS = new LongAdder();
    /** Why places and squares were turned down, for looking after the numbers above. */
    static final Map<String, LongAdder> TURNED_DOWN = new ConcurrentHashMap<>();

    private final WatercourseTerrain.World world;
    private final WatercoursePlanner planner;
    private final UndergroundPlanner underground;
    private final WeepingWalls walls;
    private final WatercoursePlanner.Lru<Optional<Fall>> squares = new WatercoursePlanner.Lru<>(1024);

    private FrozenFalls(ServerLevel level, Era era, WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls) {
        world = WatercourseTerrain.World.of(level, era.settings);
        this.planner = planner;
        this.underground = underground;
        this.walls = walls;
    }

    static FrozenFalls of(ServerLevel level) {
        return Era.of(level).frozen();
    }

    /** Makes the shared ones of an era. */
    static FrozenFalls shared(ServerLevel level, Era era) {
        return new FrozenFalls(level, era, era.rivers(), era.caves(), era.walls());
    }

    /** The same with nothing planned yet, for checking that falls don't depend on what was planned first. */
    static FrozenFalls detached(ServerLevel level) {
        return new FrozenFalls(level, Era.of(level), WatercoursePlanner.detached(level), UndergroundPlanner.detached(level, true),
                WeepingWalls.detached(level));
    }

    /** The falls that reach into a block area. Each lies wholly inside its square. */
    List<Fall> touching(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        List<Fall> found = new ArrayList<>(1);
        for (int x = Math.floorDiv(minX, SQUARE); x <= Math.floorDiv(maxX, SQUARE); x++) {
            for (int z = Math.floorDiv(minZ, SQUARE); z <= Math.floorDiv(maxZ, SQUARE); z++) {
                Fall fall = at(x, z);
                if (fall != null && fall.covers(minX, minZ, maxX, maxZ)) found.add(fall);
            }
        }
        return found;
    }

    /** The fall of a square, or null. */
    Fall at(int squareX, int squareZ) {
        if (!drawn(squareX, squareZ)) return null;
        return squares.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            long start = System.nanoTime();
            Fall found = find(squareX, squareZ);
            SEARCHED.increment();
            NANOS.add(System.nanoTime() - start);
            return Optional.ofNullable(found);
        }).orElse(null);
    }

    /** Whether a square may have one. Where they are made rarer, those that are left stay where they were. */
    boolean drawn(int squareX, int squareZ) {
        double most = CHANCE * world.settings().common(Setting.FROZEN, Setting.FROZEN_COMMON);
        double own = luck(squareX, squareZ);
        if (own >= most) return false;
        for (int[] side : WeepingWalls.SIDES) if (luck(squareX + side[0], squareZ + side[1]) < own) return false;
        return true;
    }

    private double luck(int squareX, int squareZ) {
        return (WatercoursePlanner.mix(world.seed() ^ SALT, squareX, squareZ) >>> 11) * 0x1.0p-53;
    }

    // --- finding a cliff

    Fall find(int squareX, int squareZ) {
        var terrain = new WatercourseTerrain(world);
        int x0 = squareX * SQUARE;
        int z0 = squareZ * SQUARE;
        // Most squares have no snow at all.
        int snowy = 0;
        for (int i = 0; i < 9; i++) {
            if (cold(terrain, x0 + 48 + i / 3 * 80, z0 + 48 + i % 3 * 80)) snowy++;
        }
        if (snowy < 2) return none("square without snow");
        int size = SQUARE / COARSE + 1;
        int edge = MARGIN / COARSE;
        int[][] high = new int[size][size];
        for (int i = edge - 1; i <= size - edge; i++) {
            for (int j = edge - 1; j <= size - edge; j++) high[i][j] = terrain.floor(x0 + i * COARSE, z0 + j * COARSE);
        }
        record Spot(int x, int z, double way, double worth) {}
        List<Spot> spots = new ArrayList<>();
        for (int i = edge; i < size - edge; i++) {
            for (int j = edge; j < size - edge; j++) {
                double dx = high[i - 1][j] - high[i + 1][j];
                double dz = high[i][j - 1] - high[i][j + 1];
                double steep = Math.hypot(dx, dz);
                if (steep < LEAST_SLOPE || high[i][j] < world.seaLevel() + 4) continue;
                int x = x0 + i * COARSE;
                int z = z0 + j * COARSE;
                spots.add(new Spot(x, z, Math.atan2(dz, dx), Math.min(steep, 26) + 9 * FrozenIce.roll(world.seed() ^ SALT + 1, x, 0, z)));
            }
        }
        if (spots.isEmpty()) return none("square without a cliff");
        spots.sort(Comparator.comparingDouble((Spot spot) -> -spot.worth).thenComparingInt(Spot::x).thenComparingInt(Spot::z));
        List<Spot> tried = new ArrayList<>();
        var land = new WeepingWalls.Land(world, terrain);
        for (Spot spot : spots) {
            if (tried.size() == SPOTS) break;
            if (tried.stream().anyMatch(other -> Math.hypot(other.x - spot.x, other.z - spot.z) < APART)) continue;
            tried.add(spot);
            if (!cold(terrain, spot.x, spot.z) || !Lands.has(terrain, spot.x, spot.z)) {
                none("no snow there");
                continue;
            }
            if (terrain.nearVillage(spot.x, spot.z)) {
                none("near a village");
                continue;
            }
            land.between(terrain.floor(spot.x, spot.z) - 48, terrain.floor(spot.x, spot.z) + 48);
            Fall fall = new Fall(terrain, land, spot.x, spot.z, spot.way);
            if (fall.fault != null) {
                none(fall.fault);
                continue;
            }
            if (fall.x0 < x0 + CLEAR || fall.z0 < z0 + CLEAR || fall.x0 + fall.wide > x0 + SQUARE - CLEAR
                    || fall.z0 + fall.deep > z0 + SQUARE - CLEAR) {
                none("out of its square");
                continue;
            }
            if (clear(terrain, fall)) return fall;
            none("beside other water");
        }
        return none("square without a fall");
    }

    private static Fall none(String why) {
        TURNED_DOWN.computeIfAbsent(why, key -> new LongAdder()).increment();
        return null;
    }

    private static boolean cold(WatercourseTerrain terrain, int x, int z) {
        BlockPos top = new BlockPos(x, terrain.surface(x, z) + 1, z);
        return terrain.biome(x, top.getY(), z).value().coldEnoughToSnow(top, terrain.seaLevel());
    }

    private static final int[][] NEAR = {{0, 0}, {CLEAR, 0}, {-CLEAR, 0}, {0, CLEAR}, {0, -CLEAR}};

    /** Whether no other water of the mod, above ground or below it, comes near a fall. */
    private boolean clear(WatercourseTerrain terrain, Fall fall) {
        int x1 = fall.x0 + fall.wide - 1;
        int z1 = fall.z0 + fall.deep - 1;
        List<WatercourseShape> shapes = planner.shapesTouching(fall.x0 - CLEAR, fall.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR);
        if (!shapes.isEmpty()) {
            for (int c = 0; c < fall.low.length; c++) {
                if (!fall.changed(c)) continue;
                for (int[] side : NEAR) {
                    if (WatercourseFeature.classify(shapes, terrain, fall.x0 + c / fall.deep + side[0], fall.z0 + c % fall.deep + side[1]).kind()
                            != WatercourseFeature.Kind.NONE) return false;
                }
            }
        }
        if (walls.covers(fall.x0 - CLEAR, fall.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR)) return false;
        for (int cx = fall.x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = fall.z0 >> 4; cz <= z1 >> 4; cz++) {
                UndergroundRiver river = underground.at(cx << 4, cz << 4).orElse(null);
                int[][] tops = river == null ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int c = fall.index((cx << 4) + (i >> 4), (cz << 4) + (i & 15));
                    if (c >= 0 && fall.changed(c) && tops[i >> 4][i & 15] > fall.low[c] - 8) return false;
                }
            }
        }
        return true;
    }

    // --- one fall

    /** An icicle: the column it hangs in, its first block and how many there are. */
    record Icicle(int c, int y, int length) {}

    /** One of them, worked out from the land. */
    static final class Fall {
        final long seed;
        final long key;
        int x0;
        int z0;
        int wide;
        int deep;
        /** What becomes of every block by its {@link #key(int, int)}. */
        final Int2ByteOpenHashMap blocks = new Int2ByteOpenHashMap();
        /** The heights between which a column changes; the lower one is above the upper one where it stays as it is. */
        int[] low;
        int[] high;
        /** Whether snow lies on the ice of a column. */
        boolean[] drifted;
        final List<Icicle> icicles = new ArrayList<>();
        /** Why there is none here, or null. */
        String fault;
        int top;
        int base;
        double half;
        int steps;
        boolean hollow;
        /** How long the brook above it is, and whether it comes out of a tarn. */
        int brook;
        boolean tarn;
        private final double x;
        private final double z;
        private double cos;
        private double sin;
        private final WeepingWalls.Land land;
        private final SplittableRandom random;
        private double foot;
        private double poolU;
        private double poolV;

        private Fall(WatercourseTerrain terrain, WeepingWalls.Land land, int spotX, int spotZ, double spotWay) {
            this.land = land;
            seed = WatercoursePlanner.mix(terrain.seed() ^ SALT, spotX, spotZ);
            key = WatercourseTerrain.key(spotX, spotZ);
            random = new SplittableRandom(seed);
            // The way down as the wider land around the spot has it.
            double dx = 0;
            double dz = 0;
            for (int k = 0; k < 8; k++) {
                double angle = k * Math.PI / 4;
                int high = land.about((int) Math.round(spotX + Math.cos(angle) * 9), (int) Math.round(spotZ + Math.sin(angle) * 9));
                dx -= Math.cos(angle) * high;
                dz -= Math.sin(angle) * high;
            }
            double way = Math.hypot(dx, dz) < 4 ? spotWay : Math.atan2(dz, dx);
            cos = Math.cos(way);
            sin = Math.sin(way);
            double lip = profile(terrain, spotX, spotZ);
            x = spotX + 0.5 + cos * lip;
            z = spotZ + 0.5 + sin * lip;
            if (fault == null) make(terrain);
        }

        /** Finds the edge and the foot of the cliff on the way down across a spot, and returns how far from the spot the edge is. */
        private double profile(WatercourseTerrain terrain, int spotX, int spotZ) {
            int reach = 34;
            double[] high = new double[2 * reach + 1];
            for (int i = 0; i < high.length; i++) {
                for (int side = -2; side <= 2; side++) {
                    int v = i - reach;
                    high[i] += 0.2 * land.about((int) Math.floor(spotX + 0.5 + cos * v - sin * side * 2.5),
                            (int) Math.floor(spotZ + 0.5 + sin * v + cos * side * 2.5));
                }
            }
            int best = reach;
            for (int i = reach - 10; i <= reach + 10; i++) if (high[i - 2] - high[i + 2] > high[best - 2] - high[best + 2]) best = i;
            int up = best;
            while (up > 3 && high[up - 3] - high[up] >= 1.7) up--;
            int down = best;
            while (down < high.length - 4 && high[down] - high[down + 3] >= 1.4) down++;
            top = (int) Math.round(high[up]);
            base = Math.max((int) Math.round(high[down]), terrain.seaLevel());
            if (up <= 3 || down >= high.length - 4) fault = "no end to the slope";
            else if (top - base < LEAST_HIGH) fault = "too low";
            else if (top - base > MOST_HIGH) fault = "too high";
            else if (down - up > 1.35 * (top - base) + 2) fault = "too gentle";
            foot = down - up;
            return up - reach;
        }

        private int ground(double u, double v) {
            return land.about((int) Math.floor(x - sin * u + cos * v), (int) Math.floor(z + cos * u + sin * v));
        }

        /** How far out the land stands along the cliff, line by line. */
        private final class Cliff implements FrozenCurtain.Rock {
            private static final int BEHIND = 7;
            private final int wide;
            private final double[] tops;
            private final double[][] reaches;

            Cliff(int wide) {
                this.wide = wide;
                int out = (int) foot + 12;
                double[] edges = new double[2 * wide + 1];
                double[][] raw = new double[2 * wide + 1][top - base + 2];
                for (int i = 0; i < edges.length; i++) {
                    int[] line = new int[BEHIND + out + 1];
                    int start = 0;
                    for (int k = 0; k < line.length; k++) {
                        line[k] = ground(i - wide, k - BEHIND);
                        if (k <= BEHIND + 3 && Math.min(line[k], top) >= Math.min(line[start], top)) start = k;
                    }
                    edges[i] = Math.min(top, line[start]);
                    int at = start;
                    for (int y = raw[i].length - 1; y >= 0; y--) {
                        while (at < line.length - 1 && line[at + 1] >= base + y) at++;
                        raw[i][y] = at - BEHIND + 0.5;
                    }
                }
                tops = new double[edges.length];
                reaches = new double[edges.length][raw[0].length];
                for (int i = 0; i < edges.length; i++) {
                    int a = Math.max(0, i - 1);
                    int b = Math.min(edges.length - 1, i + 1);
                    tops[i] = (edges[a] + 2 * edges[i] + edges[b]) / 4;
                    for (int y = 0; y < raw[i].length; y++) reaches[i][y] = (raw[a][y] + 2 * raw[i][y] + raw[b][y]) / 4;
                }
            }

            @Override
            public double reach(double u, double y) {
                double at = Math.clamp(u + wide, 0, tops.length - 1.001);
                int i = (int) at;
                int row = Math.clamp((int) Math.round(y) - base, 0, reaches[0].length - 1);
                return reaches[i][row] + (at - i) * (reaches[i + 1][row] - reaches[i][row]);
            }

            @Override
            public double top(double u) {
                double at = Math.clamp(u + wide, 0, tops.length - 1.001);
                int i = (int) at;
                return tops[i] + (at - i) * (tops[i + 1] - tops[i]);
            }
        }

        /** The frozen pool: how far out a place lies, up to 1 inside it. */
        private double pool(double u, double v, double across, double out) {
            double dv = v - poolV;
            if (dv < 0) dv *= 0.55;
            return Math.hypot((u - poolU) / across, dv / out) + 0.17 * FrozenIce.noise(seed + 101, u / 5.2, v / 5.2, 0)
                    + 0.06 * FrozenIce.noise(seed + 102, u / 2.1, v / 2.1, 0);
        }

        private void make(WatercourseTerrain terrain) {
            int first = top - base;
            half = Math.min(27, 6.5 + first * (0.22 + random.nextDouble() * 0.28) + random.nextDouble() * 7);
            double across = half * (0.62 + random.nextDouble() * 0.3) + 2;
            double out = 5.5 + first * 0.12 + random.nextDouble() * 5;
            poolU = (random.nextDouble() - 0.5) * half * 0.4;
            if (!level(across, out, terrain.seaLevel())) return;
            int height = top - base;
            if (height < LEAST_HIGH) {
                fault = "too low";
                return;
            }
            var cliff = new Cliff((int) Math.ceil(half) + 2);
            double run = cliff.reach(0, base + 1) - cliff.reach(0, top);
            var curtain = new FrozenCurtain(seed + 1, half, base, top, run, true, cliff);
            steps = curtain.ledges.length - 1;
            hollow = curtain.hollow > 0;
            List<double[]> way = brook(terrain);
            if (way == null) return;
            bounds(way, cliff, across, out);
            fill(curtain, cliff, way, across, out);
            if (fault != null) return;
            settle();
            hang(curtain);
        }

        /** Finds the height of the pool, and makes it smaller where the land before the cliff has no room for it. */
        private boolean level(double across, double out, int sea) {
            for (int tries = 0; tries < 4; tries++) {
                double far = out * (1 - 0.17 * tries);
                poolV = foot + far * 0.6;
                List<Integer> heights = new ArrayList<>();
                for (double u = -across; u <= across; u += 2) {
                    for (double v = foot + 1.5; v <= poolV + far; v += 1.5) if (pool(u, v, across, far) < 1) heights.add(ground(u, v));
                }
                if (heights.size() < 12) continue;
                heights.sort(null);
                int level = heights.get(heights.size() / 4);
                int lowest = heights.get(heights.size() / 12);
                int highest = heights.get(heights.size() * 9 / 10);
                if (level < sea) {
                    fault = "in the water";
                    return false;
                }
                if (level - lowest > 3 || highest - level > 8) continue;
                base = level;
                poolFar = far;
                poolAcross = across;
                return true;
            }
            fault = "no room for the pool";
            return false;
        }

        private double poolFar;
        private double poolAcross;

        /** The way of the brook from the edge back into the land: place, height and half width, or null where none can come from. */
        private List<double[]> brook(WatercourseTerrain terrain) {
            List<double[]> way = new ArrayList<>();
            double broad = Math.min(half * 0.5, 2.6 + random.nextDouble() * 2.6);
            double narrow = 1.3 + random.nextDouble() * 1.1;
            int length = 14 + random.nextInt(30);
            double u = 0;
            double v = 1;
            double back = Math.PI;
            double level = top;
            way.add(new double[]{u, v, level, broad});
            for (int far = 2; far <= length; far += 2) {
                double best = Double.MAX_VALUE;
                double turn = back;
                for (int k = -3; k <= 3; k++) {
                    double angle = back + k * 0.3;
                    if (Math.abs(angle - Math.PI) > 1.25) continue;
                    double worth = ground(u + Math.sin(angle) * 6, v + Math.cos(angle) * 6) + ground(u + Math.sin(angle) * 3, v + Math.cos(angle) * 3)
                            + 0.55 * Math.abs(k) + 1.3 * FrozenIce.noise(seed + 111, far / 7.0, k / 1.6, 0);
                    if (worth < best) {
                        best = worth;
                        turn = angle;
                    }
                }
                back = turn;
                double nextU = u + Math.sin(back) * 2;
                double nextV = v + Math.cos(back) * 2;
                int here = ground(nextU, nextV);
                // It neither climbs a wall nor crosses a ridge.
                if (here - level > 4 || level - here > 2) break;
                u = nextU;
                v = nextV;
                level = Math.max(level, Math.min(here, level + 2));
                double widen = Math.max(0, 1 - far / 9.0);
                way.add(new double[]{u, v, level, narrow + (broad - narrow) * widen + 0.35 * FrozenIce.noise(seed + 112, far / 5.0, 0, 0)});
            }
            brook = 2 * (way.size() - 1);
            double radius = 3.6 + random.nextDouble() * 3.4;
            double[] last = way.get(way.size() - 1);
            // A tarn where the land lies flat enough for one; else the brook comes from under the snow, thinner and thinner.
            double tarnU = last[0] + Math.sin(back) * radius * 0.8;
            double tarnV = last[1] + Math.cos(back) * radius * 0.8;
            int lowest = Integer.MAX_VALUE;
            int highest = Integer.MIN_VALUE;
            for (int k = 0; k < 12; k++) {
                int here = ground(tarnU + Math.cos(k * Math.PI / 6) * radius, tarnV + Math.sin(k * Math.PI / 6) * radius);
                lowest = Math.min(lowest, here);
                highest = Math.max(highest, here);
            }
            tarn = brook >= 6 && last[2] - lowest <= 2 && highest - last[2] <= 4;
            if (tarn) {
                way.add(new double[]{tarnU, tarnV, last[2], radius});
            } else if (brook < 6) {
                fault = "nowhere for the water to come from";
                return null;
            } else {
                int size = way.size();
                for (int k = 1; k <= 4 && k < size; k++) way.get(size - k)[3] *= 0.3 + 0.17 * k;
            }
            return way;
        }

        /** Works out how much land the fall takes up. */
        private void bounds(List<double[]> way, Cliff cliff, double across, double out) {
            double[] lowest = {Double.MAX_VALUE, Double.MAX_VALUE};
            double[] highest = {-Double.MAX_VALUE, -Double.MAX_VALUE};
            double far = 0;
            for (double u = -half; u <= half; u += 1) far = Math.max(far, cliff.reach(u, base));
            far = Math.max(far + 9, poolV + poolFar * 1.25 + SHORE);
            double side = Math.max(half + 2, poolAcross * 1.25 + Math.abs(poolU) + SHORE);
            for (int k = 0; k < 4; k++) reach((k & 1) == 0 ? -side : side, k < 2 ? -9 : far, 0, lowest, highest);
            for (double[] point : way) reach(point[0], point[1], point[3] + 4, lowest, highest);
            x0 = (int) Math.floor(lowest[0]) - 1;
            z0 = (int) Math.floor(lowest[1]) - 1;
            wide = (int) Math.ceil(highest[0]) + 2 - x0;
            deep = (int) Math.ceil(highest[1]) + 2 - z0;
            low = new int[wide * deep];
            high = new int[wide * deep];
            drifted = new boolean[wide * deep];
            java.util.Arrays.fill(low, Integer.MAX_VALUE);
            java.util.Arrays.fill(high, Integer.MIN_VALUE);
        }

        private void reach(double u, double v, double room, double[] lowest, double[] highest) {
            double px = x - sin * u + cos * v;
            double pz = z + cos * u + sin * v;
            lowest[0] = Math.min(lowest[0], px - room);
            lowest[1] = Math.min(lowest[1], pz - room);
            highest[0] = Math.max(highest[0], px + room);
            highest[1] = Math.max(highest[1], pz + room);
        }

        private static final int SHORE = 9;

        private void set(int c, int y, byte kind) {
            blocks.put(key(c, y), kind);
            low[c] = Math.min(low[c], y);
            high[c] = Math.max(high[c], y);
        }

        private byte get(int c, int y) {
            return blocks.get(key(c, y));
        }

        private void fill(FrozenCurtain curtain, Cliff cliff, List<double[]> way, double across, double out) {
            int ice = 0;
            for (int i = 0; i < wide; i++) {
                for (int j = 0; j < deep; j++) {
                    int c = i * deep + j;
                    double dx = x0 + i + 0.5 - x;
                    double dz = z0 + j + 0.5 - z;
                    double u = -dx * sin + dz * cos;
                    double v = dx * cos + dz * sin;
                    int ground = land.about(x0 + i, z0 + j);
                    drifted[c] = FrozenIce.noise(seed + 121, u / 6.0, v / 6.0, 0) > 0.18;
                    if (Math.abs(ground - (top + base) / 2) > 90) {
                        fault = "too rough";
                        return;
                    }
                    double foot = cliff.reach(u, base);
                    // The pool goes around hills beside the cliff rather than into them.
                    double inside = pool(u, v, poolAcross, poolFar) + (v > foot + 1 ? 0.08 * Math.max(0, ground - base - 2) : 0);
                    double beyond = (inside - 1) * Math.min(poolAcross, poolFar);
                    boolean curtained = false;
                    if (Math.abs(u) < half && v > -9 && v < foot + 12) {
                        for (int y = base + 1; y <= top; y++) {
                            byte kind = curtain.at(u, v, y);
                            if (kind == FrozenCurtain.NONE) continue;
                            set(c, y, kind);
                            curtained = true;
                            if (kind != FrozenCurtain.OPEN) ice++;
                        }
                    }
                    if (curtained && low[c] <= base + 3 && inside >= 1) {
                        // The ice and the ground of the hollow go down into the land.
                        for (int y = low[c] - 1; y >= base - 1; y--) set(c, y, y == base ? lid(u, v, 1) : HOLD);
                    }
                    if (inside < 1 && v > -2) {
                        basin(c, u, v, inside, ground);
                    } else if (beyond < SHORE && v > foot - 1 - 2 * Math.max(0, 1 - beyond / 4)) {
                        shore(c, u, v, beyond, ground, foot);
                    }
                    stream(c, u, v, way, ground);
                }
            }
            if (ice < 90) fault = "too little ice";
        }

        /** One column of the pool: a lid of ice, and in the middle water under it. */
        private void basin(int c, double u, double v, double inside, int ground) {
            for (int y = base + 1; y <= ground; y++) if (get(c, y) == 0) set(c, y, FrozenCurtain.OPEN);
            int water = inside > 0.74 || low[c] <= base + 2 && get(c, base + 1) > FrozenCurtain.OPEN ? 0 : 1 + (int) (2.6 * (0.74 - inside));
            boolean thin = water > 0 && FrozenIce.noise(seed + 131, u / 3.1, v / 3.1, 0) > 0.24;
            set(c, base, thin ? BRITTLE : lid(u, v, inside));
            for (int y = base - 1; y >= base - 1 - water; y--) set(c, y, y > base - 1 - water ? WATER : HOLD);
        }

        private static final double DRIFT = 0.86;

        /** The ice a pool or a brook is covered with, and snow that has drifted onto its edge. */
        private byte lid(double u, double v, double inside) {
            if (inside > DRIFT + 0.12 * FrozenIce.noise(seed + 141, u / 2.7, v / 2.7, 0)) return FrozenCurtain.SNOW;
            return FrozenIce.noise(seed + 142, u / 5.5, v / 3.4, 0) > 0.2 ? FrozenCurtain.BLUE : FrozenCurtain.PACKED;
        }

        /** Leads the land beside the pool over into its surroundings. */
        private void shore(int c, double u, double v, double beyond, int ground, double foot) {
            double cliffs = Math.clamp((foot + 3 - v) / 4, 0, 1);
            double rough = 1.1 * FrozenIce.noise(seed + 151, u / 4.0, v / 4.0, 0);
            int most = (int) Math.round(base + 0.3 + beyond * (0.8 + 2.4 * cliffs) + rough);
            int least = (int) Math.round(base - Math.max(0, beyond - 1.4) * 0.75);
            for (int y = Math.max(base, most) + 1; y <= ground; y++) if (get(c, y) == 0) set(c, y, FrozenCurtain.OPEN);
            for (int y = ground + 1; y <= Math.min(base, least); y++) if (get(c, y) == 0) set(c, y, SOIL);
        }

        /** One column of the brook and its tarn. */
        private void stream(int c, double u, double v, List<double[]> way, int ground) {
            double nearest = Double.MAX_VALUE;
            double[] point = null;
            for (double[] other : way) {
                double beside = Math.hypot(u - other[0], v - other[1]) - other[3];
                if (beside < nearest) {
                    nearest = beside;
                    point = other;
                }
            }
            if (point == null) return;
            boolean pond = tarn && point == way.get(way.size() - 1);
            nearest += (pond ? 0.9 : 0.35) * FrozenIce.noise(seed + 161, u / 3.0, v / 3.0, 0);
            int level = (int) Math.round(point[2]);
            // Out over the cliff the curtain takes over.
            if (nearest > 0 || v > 0.5 && get(c, top) == 0) return;
            if (ground < level - 3 || get(c, level) > FrozenCurtain.OPEN && v > 0) return;
            for (int y = level + 1; y <= Math.max(ground, level + 1); y++) if (y <= ground) set(c, y, FrozenCurtain.OPEN);
            int water = nearest < -1.1 && v < -2.5 ? pond && nearest < -2.2 ? 2 : 1 : 0;
            boolean thin = pond && water > 0 && FrozenIce.noise(seed + 162, u / 2.8, v / 2.8, 0) > 0.28;
            set(c, level, thin ? BRITTLE : lid(u, v, nearest > -0.7 ? 1 : 0.5));
            for (int y = level - 1; y >= level - 1 - water; y--) set(c, y, y > level - 1 - water ? WATER : HOLD);
            for (int y = level - 2 - water; y > ground; y--) set(c, y, HOLD);
        }

        /** Shuts in all water: it has water or something solid on every side and below, and ice over it. */
        private void settle() {
            for (boolean again = true; again; ) {
                again = false;
                for (int c = 0; c < low.length; c++) {
                    if (low[c] > high[c]) continue;
                    for (int y = low[c]; y <= high[c]; y++) {
                        if (get(c, y) != WATER) continue;
                        boolean shut = solid(get(c, y + 1)) || get(c, y + 1) == WATER;
                        for (int[] side : WeepingWalls.SIDES) {
                            int n = beside(c, side);
                            shut &= n >= 0 && get(n, y) != FrozenCurtain.OPEN;
                        }
                        if (shut) continue;
                        set(c, y, FrozenCurtain.PACKED);
                        again = true;
                    }
                }
            }
            for (int c = 0; c < low.length; c++) {
                for (int y = low[c], to = high[c]; low[c] <= high[c] && y <= to; y++) {
                    byte kind = get(c, y);
                    if (kind == BRITTLE && get(c, y - 1) != WATER) set(c, y, FrozenCurtain.PACKED);
                    if (kind != WATER) continue;
                    if (get(c, y - 1) == 0) set(c, y - 1, HOLD);
                    for (int[] side : WeepingWalls.SIDES) {
                        int n = beside(c, side);
                        if (get(n, y) == 0) set(n, y, HOLD);
                    }
                }
            }
        }

        static boolean solid(byte kind) {
            return kind > FrozenCurtain.OPEN && kind != WATER;
        }

        static boolean ice(byte kind) {
            return kind == FrozenCurtain.PACKED || kind == FrozenCurtain.BLUE;
        }

        private int beside(int c, int[] side) {
            int i = c / deep + side[0];
            int j = c % deep + side[1];
            return i < 0 || j < 0 || i >= wide || j >= deep ? -1 : i * deep + j;
        }

        /** Rows of icicles under every edge of the ice. */
        private void hang(FrozenCurtain curtain) {
            for (int c = 0; c < low.length; c++) {
                if (low[c] > high[c]) continue;
                int px = x0 + c / deep;
                int pz = z0 + c % deep;
                int ground = land.about(px, pz);
                for (int y = high[c]; y > low[c]; y--) {
                    if (!ice(get(c, y)) || !open(c, y - 1, ground)) continue;
                    int room = 1;
                    while (room < 40 && open(c, y - 1 - room, ground)) room++;
                    double row = FrozenIce.noise(seed + 171, px / 3.1, y / 8.0, pz / 3.1);
                    boolean outer = false;
                    for (int[] side : WeepingWalls.SIDES) {
                        int n = beside(c, side);
                        outer |= n < 0 || !solid(get(n, y)) && (get(n, y) != 0 || y > land.about(x0 + n / deep, z0 + n % deep));
                    }
                    if (room < 3 || FrozenIce.roll(seed + 172, px, y, pz) > (outer ? 0.8 : 0.4) + 0.5 * row) continue;
                    double much = FrozenIce.roll(seed + 173, px, y, pz);
                    int length = 1 + (int) (much * much * (outer ? 4.5 : 2.6) + Math.max(0, row) * 6);
                    icicles.add(new Icicle(c, y - 1, Math.min(length, Math.max(1, room - 3))));
                }
            }
        }

        private boolean open(int c, int y, int ground) {
            byte kind = get(c, y);
            return kind == FrozenCurtain.OPEN || kind == 0 && y > ground;
        }

        // --- telling about it

        static int key(int c, int y) {
            return c << 9 | y + 128;
        }

        int index(int px, int pz) {
            int i = px - x0;
            int j = pz - z0;
            return i < 0 || j < 0 || i >= wide || j >= deep ? -1 : i * deep + j;
        }

        boolean changed(int c) {
            return low[c] <= high[c];
        }

        boolean covers(int minX, int minZ, int maxX, int maxZ) {
            return x0 <= maxX && x0 + wide > minX && z0 <= maxZ && z0 + deep > minZ;
        }

        double centerX() {
            return x;
        }

        double centerZ() {
            return z;
        }

        String describe() {
            return String.format(Locale.ROOT, "frozen fall at %.0f %d %.0f: %d high, %.0f wide, %d steps%s, brook %d%s, %d blocks, %d icicles",
                    x, base, z, top - base, 2 * half, steps, hollow ? ", hollow" : "", brook, tarn ? " from a tarn" : "", blocks.size(), icicles.size());
        }

        /** Where to stand to see all of it: a position, yaw and pitch. */
        String view(double turn, double share) {
            double away = (13 + 0.55 * half + 0.55 * (top - base)) * share;
            double way = Math.atan2(sin, cos) + turn;
            double middle = foot * 0.5;
            double px = x + cos * middle + Math.cos(way) * away;
            double pz = z + sin * middle + Math.sin(way) * away;
            double py = Math.max(base + 0.5 * (top - base) + 2, land.about((int) Math.floor(px), (int) Math.floor(pz)) + 4);
            double pitch = Math.toDegrees(Math.atan2(py + 1.6 - base - 0.45 * (top - base), away));
            return String.format(Locale.ROOT, "%.1f %.0f %.1f %.0f %.0f", px, py, pz, Math.toDegrees(Math.atan2(Math.cos(way), -Math.sin(way))), pitch);
        }

        static boolean same(Fall a, Fall b) {
            return a == b || a != null && b != null && a.x0 == b.x0 && a.z0 == b.z0 && a.deep == b.deep && a.blocks.equals(b.blocks)
                    && a.icicles.equals(b.icicles) && java.util.Arrays.equals(a.drifted, b.drifted);
        }
    }
}
