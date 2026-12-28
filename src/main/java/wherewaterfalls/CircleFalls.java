package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * Finds the few places in level land where the ground has fallen in over a cavern, and shapes a full circle fall there:
 * a lake around a hole, into which water pours from all sides or nearly all. Under it lies an open hall of the mod's
 * underground rivers, with nothing but a wide lake in it or with a river that runs on over falls of its own. Some of
 * these holes are cenotes instead: a sinkhole with green walls, a pond that spills over a part of its rim, and a deep
 * clear lake in the daylight at its bottom.
 *
 * <p>Nothing about one is a set form. The rim is drawn from noise, bitten back in places and standing out in others; the
 * lake around it spreads as far as the land lies level enough, with islets in it, and land comes up to the rim here and
 * there. The hall below is drawn around the hole by {@link UndergroundPlanner}, and a hole is only made where one
 * fits that also has a dry way out.
 *
 * <p>The surface makes everything in the columns of the hole that lies above the water at its bottom, and the hall
 * that water and its bed. So neither has to know which of the two is carved first.
 */
final class CircleFalls {
    /** Size of the squares that hold one circle at most: two cells of the underground rivers. */
    static final int SQUARE = 1024;
    private static final int CELL = UndergroundPlanner.CELL;
    /** How far the middle stays from the edges of an underground cell, whose river must stay inside it. */
    private static final int MARGIN = 112;
    private static final long SALT = 0x46756C6C43697263L;
    /** The share of squares that may hold a circle, places looked at in each, and how many of those closely. */
    private static final double CHANCE = 0.95;
    private static final int SPOTS = 40;
    private static final int TRIES = 9;
    /** The furthest any part of a circle may lie from its middle, banks and all. */
    static final int REACH = 110;
    private static final int FINE = 8;
    /** How much the land around a place may differ in height at a first look. */
    private static final int ROUGH = 11;
    /** How far the ground of the lake may lie below its water, and how far above. */
    private static final double UNDER = 2.6;
    private static final double OVER = 7;
    /** How high the falls are, and how much rock at least stays over the hall. */
    private static final int LEAST_DROP = 25;
    private static final int MOST_DROP = 42;
    /** Blocks of water at least in the lake around a hole, and in the one beside a cenote. */
    private static final int LEAST_LAKE = 2600;
    private static final int LEAST_POND = 900;
    /** Directions the rim and the lake are drawn in. */
    private static final int BINS = 180;
    /** The furthest distances between the waters and the land are worked out. */
    private static final int FAR = 30;
    /** What {@link Column#excess} is for the water at the bottom of a hole, which belongs to the hall there. */
    static final double HOLE = -1;
    /** What {@link Column#ease} is for the ground of an islet, as in {@link HorseshoeLakes}. */
    private static final double ISLAND = 2;
    /** How many chunks around keep clear of buildings, which would end up in the lake or hang over the hole. */
    private static final int BUILDINGS = 6;
    /** How deep the lake gets, far from the falls. */
    private static final int DEEPEST = 6;
    /** Rock right under the lake that is made solid, and the most that is left of the ground over a hall. */
    private static final int FOOTING = 6;
    private static final int SHELF = 7;
    /** The key of the relief among those of the course's own falls. */
    private static final int RELIEF = -1;
    private static final int[] DX = {1, 0, -1, 0};
    private static final int[] DZ = {0, 1, 0, -1};

    private static final byte LAND = 0;
    private static final byte UPPER = 1;
    private static final byte LOWER = 2;

    /** What lies under a circle: a hall with one wide lake, a river that runs on, or the lake of a cenote. */
    enum Form { LAKE, RIVER, CENOTE }

    /** A place for a circle: its middle, the radius of the hole, both water levels and its form. */
    record Site(int x, int z, int radius, int above, int below, Form form) {}

    private CircleFalls() {}

    /** Tells whether nothing that ranks above these falls comes within some blocks of a place. */
    interface Clear {
        boolean of(int x, int z, int reach);
    }

    // --- finding a place ---

    /** The places of a square where the land lies level and dry at a first look, the most level first. */
    static List<int[]> promising(WatercourseTerrain terrain, int squareX, int squareZ) {
        var random = new SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ SALT, squareX, squareZ));
        if (random.nextDouble() >= CHANCE) return List.of();
        List<int[]> found = new ArrayList<>();
        for (int i = 0; i < SPOTS; i++) {
            int x = squareX * SQUARE + random.nextInt(2) * CELL + MARGIN + random.nextInt(CELL - 2 * MARGIN);
            int z = squareZ * SQUARE + random.nextInt(2) * CELL + MARGIN + random.nextInt(CELL - 2 * MARGIN);
            x = Math.floorDiv(x, FINE) * FINE;
            z = Math.floorDiv(z, FINE) * FINE;
            int low = Integer.MAX_VALUE;
            int high = Integer.MIN_VALUE;
            for (int k = -1; k < 12; k++) {
                double away = k < 0 ? 0 : k < 4 ? 44 : k < 8 ? 24 : 36;
                double angle = k < 8 ? k * Math.PI / 2 : k * Math.PI / 2 + Math.PI / 4;
                int px = (int) Math.round((x + Math.cos(angle) * away) / FINE) * FINE;
                int pz = (int) Math.round((z + Math.sin(angle) * away) / FINE) * FINE;
                int floor = terrain.floor(px, pz);
                low = Math.min(low, floor);
                high = Math.max(high, floor);
                if (low < terrain.seaLevel() + 1 || high - low > ROUGH || terrain.water(px, pz)) {
                    low = Integer.MIN_VALUE;
                    break;
                }
            }
            if (low != Integer.MIN_VALUE) found.add(new int[]{x, z, high - low});
        }
        found.sort(Comparator.comparingInt((int[] spot) -> spot[2]).thenComparingInt(spot -> spot[0])
                .thenComparingInt(spot -> spot[1]));
        return found.size() > TRIES ? List.copyOf(found.subList(0, TRIES)) : found;
    }

    /** Whether a circle found at one of some places could reach into a block area. */
    static boolean near(List<int[]> spots, int minX, int minZ, int maxX, int maxZ) {
        return FallSpots.near(spots, REACH, minX, minZ, maxX, maxZ);
    }

    /** Whether the middle of a circle found at one of some places lies in a cell. */
    static boolean within(List<int[]> spots, Cell cell) {
        for (int[] spot : spots) if (WatercoursePlanner.cellAt(spot[0], spot[1]).equals(cell)) return true;
        return false;
    }

    /**
     * The circle of a square among its {@link #promising} places, or null when none of them holds one.
     *
     * @param caves draws the river below, on land whose surface it takes for dry
     */
    static Circle find(WatercourseTerrain terrain, List<int[]> spots, Clear clear, UndergroundPlanner caves) {
        for (int[] spot : spots) {
            if (!suits(terrain, spot[0], spot[1])) continue;
            int above = level(terrain, spot[0], spot[1]);
            if (above == Integer.MIN_VALUE) continue;
            if (!clear.of(spot[0], spot[1], REACH)) continue;
            var random = new SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ SALT, spot[0], spot[1]));
            var biome = terrain.biome(spot[0], above, spot[1]).value();
            double cenotes = !biome.hasPrecipitation() ? 0.6 : biome.getBaseTemperature() > 0.9F ? 0.5 : 0.33;
            double roll = random.nextDouble();
            Form form = roll < cenotes ? Form.CENOTE : roll < cenotes + (1 - cenotes) * 0.5 ? Form.LAKE : Form.RIVER;
            int radius = form == Form.CENOTE ? 11 + random.nextInt(8) : 13 + random.nextInt(9);
            // A narrow hole that is very deep is a shaft, in which nothing of the falls shows.
            int drop = LEAST_DROP + random.nextInt(Math.min(MOST_DROP, 8 + 2 * radius) - LEAST_DROP + 1);
            Site site = new Site(spot[0], spot[1], radius, above, above - drop, form);
            Circle circle = new Circle(terrain, site, random.nextLong());
            if (!circle.sound) continue;
            circle.river = caves.under(circle.inflow()).orElse(null);
            if (circle.river != null) return circle;
        }
        return null;
    }

    /** Whether a place lies in country without frost, clear of villages, of anything else built there and of all water. */
    private static boolean suits(WatercourseTerrain terrain, int x, int z) {
        if (terrain.nearBuilding(x, z, BUILDINGS)) return false;
        for (int k = 0; k < 8; k++) {
            int px = x + (int) Math.round(Math.cos(k * Math.PI / 4) * 32);
            int pz = z + (int) Math.round(Math.sin(k * Math.PI / 4) * 32);
            if (terrain.nearVillage(px, pz)) return false;
            int y = terrain.floor(Math.floorDiv(px, FINE) * FINE, Math.floorDiv(pz, FINE) * FINE);
            var biome = terrain.biome(px, y, pz);
            if (WaterfallBiomes.floating(biome) || WaterfallBiomes.glacier(biome)
                    || biome.value().coldEnoughToSnow(new BlockPos(px, y + 1, pz), terrain.seaLevel())) return false;
        }
        return true;
    }

    /** The level the lake at a place would have, a little under the ground, or the lowest number where none fits. */
    private static int level(WatercourseTerrain terrain, int x, int z) {
        int reach = 48;
        int[] heights = new int[(2 * reach / FINE + 1) * (2 * reach / FINE + 1)];
        int count = 0;
        for (int dx = -reach; dx <= reach; dx += FINE) {
            for (int dz = -reach; dz <= reach; dz += FINE) {
                if (dx * dx + dz * dz > reach * reach) continue;
                if (terrain.water(x + dx, z + dz)) return Integer.MIN_VALUE;
                if (dx * dx + dz * dz <= 34 * 34) heights[count++] = terrain.floor(x + dx, z + dz);
            }
        }
        java.util.Arrays.sort(heights, 0, count);
        int above = heights[count / 5] - 1;
        return heights[count / 20] < above - 3 || heights[count - 1 - count / 10] > above + OVER ? Integer.MIN_VALUE : above;
    }

    // --- the circle itself ---

    /** Rock and soil in the water: its middle, how large it is, and whether it stands in the lip. */
    private record Islet(double x, double z, double radius, double high, long seed, boolean lip) {
        double beyond(int cx, int cz) {
            return Math.hypot(cx + 0.5 - x, cz + 0.5 - z) - radius * (1 + 0.4 * WatercourseBanks.noise(seed, cx / 3.4, cz / 3.4));
        }
    }

    /** A full circle fall: the lake, the rim and the hole, worked out once for every column they reach. */
    static final class Circle {
        final Site site;
        final int above;
        final int below;
        /** The cell of the brooks' grid whose course this is. */
        final Cell cell;
        final int minX;
        final int minZ;
        final int maxX;
        final int maxZ;
        final List<WaterfallEffects.Impact> impacts;
        /** Whether the land leaves room for enough of the lake. */
        final boolean sound;
        /** Columns of the lake and of the lip, and the share of the rim that water comes over. */
        private final int area;
        private final int lip;
        private final double arc;
        /** The river the hall belongs to where nothing on the surface is in its way. */
        private UndergroundRiver river;

        private final long seed;
        private final int width;
        private final int length;
        private final double[] edge = new double[BINS];
        private final double[] wide = new double[BINS];
        private final byte[] kind;
        /** For each column of an islet, its number among them counted from 1, and 0 for all others. */
        private final byte[] isle;
        private final List<Islet> islets = new ArrayList<>();
        private final float[] toUpper;
        private final float[] toLower;
        private final float[] toLand;

        private Circle(WatercourseTerrain terrain, Site site, long seed) {
            this.site = site;
            this.seed = seed;
            above = site.above;
            below = site.below;
            cell = WatercoursePlanner.cellAt(site.x, site.z);
            SplittableRandom random = new SplittableRandom(seed);
            rim(random);
            lake(terrain, random);
            double furthest = 0;
            for (int k = 0; k < BINS; k++) furthest = Math.max(furthest, edge[k] + wide[k]);
            int reach = Math.min(REACH, (int) Math.ceil(furthest) + 5 + WatercourseShape.BANK);
            minX = site.x - reach;
            minZ = site.z - reach;
            maxX = site.x + reach;
            maxZ = site.z + reach;
            width = maxX - minX + 1;
            length = maxZ - minZ + 1;
            kind = new byte[width * length];
            isle = new byte[width * length];
            for (int c = 0; c < kind.length; c++) kind[c] = draw(minX + c / length, minZ + c % length);
            tidy();
            islets(random);
            toUpper = distances(UPPER);
            toLower = distances(LOWER);
            toLand = distances(LAND);
            int upper = 0;
            int brink = 0;
            int around = 0;
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] == UPPER) upper++;
                if (kind[c] == LOWER || toLower[c] > 1) continue;
                around++;
                if (kind[c] == UPPER) brink++;
            }
            area = upper;
            lip = brink;
            arc = brink / (double) Math.max(1, around);
            boolean room = furthest + 5 + WatercourseShape.BANK <= REACH;
            // Little water behind a long lip looks as if it had to run dry at once.
            sound = room && (site.form == Form.CENOTE ? lip >= 8 && area >= Math.max(LEAST_POND, 22 * lip) && arc < 0.6
                    : arc >= 0.68 && area >= Math.max(LEAST_LAKE, 20 * lip));
            impacts = impacts();
        }

        private static double angle(int bin) {
            return 2 * Math.PI * bin / BINS;
        }

        /** Smooth noise around the circle, with about {@code many} hills and hollows on it. */
        private double around(int salt, double many, int bin) {
            double angle = angle(bin);
            return WatercourseBanks.noise(seed + salt, many / 5 * Math.cos(angle) + 40, many / 5 * Math.sin(angle) + 40);
        }

        /** Draws the rim: a circle pulled a little out of shape, bitten back in places and standing out in others. */
        private void rim(SplittableRandom random) {
            double stretch = 0.12 * random.nextDouble();
            double axis = Math.PI * random.nextDouble();
            double broad = 0.1 + 0.08 * random.nextDouble();
            for (int k = 0; k < BINS; k++) {
                edge[k] = site.radius * (1 + stretch * Math.cos(2 * (angle(k) - axis)) + broad * around(1, 6, k))
                        + 1.3 * around(2, 14, k) + 0.7 * around(3, 32, k);
            }
            int bites = 1 + random.nextInt(3);
            for (int i = 0; i < bites; i++) bend(random, 1.8 + 2.2 * random.nextDouble(), 2.6 + 2.4 * random.nextDouble());
            int prows = 1 + random.nextInt(2);
            for (int i = 0; i < prows; i++) bend(random, -1.4 - 1.8 * random.nextDouble(), 1.5 + 1.4 * random.nextDouble());
        }

        /** Moves a stretch of the rim out from the middle, or in where {@code much} is negative. */
        private void bend(SplittableRandom random, double much, double across) {
            int middle = random.nextInt(BINS);
            for (int k = 0; k < BINS; k++) {
                double off = Math.IEEEremainder(angle(k) - angle(middle), 2 * Math.PI) * site.radius / across;
                edge[k] += much * Math.exp(-off * off);
            }
        }

        /** Works out how wide the lake is behind the rim, as far as the land lies level enough for it. */
        private void lake(WatercourseTerrain terrain, SplittableRandom random) {
            boolean cenote = site.form == Form.CENOTE;
            double base = (cenote ? 27 : 21) + 8 * random.nextDouble();
            double uneven = 5 + 4 * random.nextDouble();
            double middle = 2 * Math.PI * random.nextDouble();
            double half = Math.toRadians(36 + 40 * random.nextDouble());
            // Bays the lake reaches further out in: directions, how far, and how broad they are.
            double[][] bays = new double[1 + random.nextInt(3)][];
            for (int i = 0; i < bays.length; i++) {
                double towards = cenote ? middle + half * (random.nextDouble() - 0.5) : 2 * Math.PI * random.nextDouble();
                bays[i] = new double[]{towards, 5 + 8 * random.nextDouble(), 0.3 + 0.35 * random.nextDouble()};
            }
            // Where land comes up to the rim: directions, and how far to each side.
            double[][] gaps = new double[cenote ? 0 : random.nextInt(3)][];
            for (int i = 0; i < gaps.length; i++) {
                gaps[i] = new double[]{2 * Math.PI * random.nextDouble(), (2 + 2.6 * random.nextDouble()) / site.radius};
            }
            double[] room = new double[BINS];
            for (int k = 0; k < BINS; k++) {
                double bay = 0;
                for (double[] one : bays) {
                    double off = Math.IEEEremainder(angle(k) - one[0], 2 * Math.PI) / one[2];
                    bay = Math.max(bay, one[1] * Math.exp(-off * off));
                }
                double most = base + uneven * around(4, 6, k) + bay;
                if (cenote) {
                    double off = Math.abs(Math.IEEEremainder(angle(k) - middle, 2 * Math.PI)) / half;
                    if (off >= 1) continue;
                    most *= Math.sqrt(1 - off * off) * 1.15;
                }
                double cos = Math.cos(angle(k));
                double sin = Math.sin(angle(k));
                double r = edge[k] + 1;
                while (r - edge[k] < most) {
                    double high = LandGrid.height(terrain, FINE, site.x + cos * r, site.z + sin * r) - above;
                    if (high < -UNDER || high > OVER) break;
                    r++;
                }
                room[k] = Math.min(most, r - edge[k] - 1);
            }
            // One hill in the way would else cut a straight notch into the shore, right up to it.
            double[] shore = new double[BINS];
            for (int k = 0; k < BINS; k++) {
                shore[k] = room[k];
                for (int d = -3; d <= 3; d++) shore[k] = Math.min(shore[k], room[Math.floorMod(k + d, BINS)] + Math.abs(d));
            }
            shore = smooth(shore, 5);
            for (int k = 0; k < BINS; k++) {
                for (double[] one : gaps) if (Math.abs(Math.IEEEremainder(angle(k) - one[0], 2 * Math.PI)) < one[1]) shore[k] = 0;
            }
            double[] soft = smooth(shore, 2);
            for (int k = 0; k < BINS; k++) wide[k] = shore[k] <= 0 || soft[k] < 2.5 ? 0 : soft[k];
        }

        /** The mean of each value and some on both sides of it, all the way around. */
        private static double[] smooth(double[] values, int side) {
            double[] smooth = new double[BINS];
            for (int k = 0; k < BINS; k++) {
                for (int d = -side; d <= side; d++) smooth[k] += values[Math.floorMod(k + d, BINS)] / (2 * side + 1);
            }
            return smooth;
        }

        private static double at(double[] values, double angle) {
            double place = angle / (2 * Math.PI) * BINS;
            int k = (int) Math.floor(place);
            double t = place - k;
            return values[Math.floorMod(k, BINS)] * (1 - t) + values[Math.floorMod(k + 1, BINS)] * t;
        }

        /** How wide the lake is where a place lies. Its shores and the land in it bend with the distance, so none runs straight. */
        private double room(double angle, double r) {
            double out = r - at(edge, angle);
            double bend = 0.2 * WatercourseBanks.noise(seed + 12, r / 9, 0.5) + 0.07 * WatercourseBanks.noise(seed + 13, r / 3.5, 0.5);
            return at(wide, angle + bend * Math.clamp((out - 1) / 7, 0.0, 1.0));
        }

        private byte draw(int x, int z) {
            double r = Math.hypot(x - site.x, z - site.z);
            double angle = Math.atan2(z - site.z, x - site.x);
            double fine = WatercourseBanks.noise(seed + 10, x / 2.7, z / 2.7);
            double broad = WatercourseBanks.noise(seed + 11, x / 7.5, z / 7.5);
            double end = at(edge, angle) + 0.7 * fine;
            if (r <= end) return LOWER;
            double room = room(angle, r);
            return room <= 0 || r > end + room + Math.min(1, room / 9) * (2.4 * broad + 0.9 * fine) ? LAND : UPPER;
        }

        /** Takes out scraps: ponds too small to be a lake, and crumbs of land in the water. */
        private void tidy() {
            boolean[] seen = new boolean[kind.length];
            IntArrayList piece = new IntArrayList();
            for (int start = 0; start < kind.length; start++) {
                if (seen[start]) continue;
                byte what = kind[start];
                piece.clear();
                piece.add(start);
                seen[start] = true;
                boolean upper = false;
                for (int i = 0; i < piece.size(); i++) {
                    int c = piece.getInt(i);
                    for (int d = 0; d < 4; d++) {
                        int x = c / length + DX[d];
                        int z = c % length + DZ[d];
                        if (x < 0 || z < 0 || x >= width || z >= length) continue;
                        int n = x * length + z;
                        upper |= kind[n] == UPPER;
                        if (seen[n] || kind[n] != what) continue;
                        seen[n] = true;
                        piece.add(n);
                    }
                }
                if (piece.size() >= (what == LAND ? 7 : 50)) continue;
                byte now = what == LAND ? upper ? UPPER : LOWER : LAND;
                for (int i = 0; i < piece.size(); i++) kind[piece.getInt(i)] = now;
            }
        }

        /** Sets rocks into the lip that part the curtain, and islets into the lake where it is wide enough. */
        private void islets(SplittableRandom random) {
            int rocks = site.form == Form.CENOTE ? random.nextInt(2) : 1 + random.nextInt(3);
            for (int i = 0; i < rocks; i++) islet(random, true);
            int more = site.form == Form.CENOTE ? random.nextInt(3) : 2 + random.nextInt(4);
            for (int i = 0; i < more; i++) islet(random, false);
        }

        private void islet(SplittableRandom random, boolean inLip) {
            float[] land = distances(LAND);
            float[] hole = distances(LOWER);
            int best = -1;
            double worth = 0;
            for (int tries = 0; tries < 160; tries++) {
                int c = random.nextInt(kind.length);
                if (kind[c] != UPPER || inLip && hole[c] > 2) continue;
                double room = inLip ? land[c] - 2.6 : Math.min(land[c] - 2.4, hole[c] - 3.4);
                double now = Math.min(room, inLip ? 4.6 : 6.5) * (0.6 + 0.4 * random.nextDouble());
                if (now <= worth) continue;
                worth = now;
                best = c;
            }
            if (worth < 1.4 || islets.size() == Byte.MAX_VALUE) return;
            double radius = inLip ? Math.min(worth, 1.5 + 1.6 * random.nextDouble()) : worth * (0.8 + 0.35 * random.nextDouble());
            Islet islet = new Islet(minX + best / length + 0.5, minZ + best % length + 0.5, radius,
                    inLip ? 0.7 + 1.3 * random.nextDouble() : 1 + 0.4 * radius * random.nextDouble(), random.nextLong(), inLip);
            IntArrayList found = new IntArrayList();
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != UPPER || land[c] < 2.2 || !inLip && hole[c] < 2.6) continue;
                if (islet.beyond(minX + c / length, minZ + c % length) < 0) found.add(c);
            }
            if (found.size() < (inLip ? 5 : 7)) return;
            islets.add(islet);
            for (int i = 0; i < found.size(); i++) {
                kind[found.getInt(i)] = LAND;
                isle[found.getInt(i)] = (byte) islets.size();
            }
        }

        /** How far each column lies from the nearest one of a kind, up to {@link #FAR}. */
        private float[] distances(byte what) {
            return Distances.to(width, length, FAR, c -> kind[c] == what);
        }

        /** Where the falling water lands, every few blocks along the rim. */
        private List<WaterfallEffects.Impact> impacts() {
            List<WaterfallEffects.Impact> found = new ArrayList<>();
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != LOWER || toUpper[c] != 1) continue;
                int x = minX + c / length;
                int z = minZ + c % length;
                if (found.stream().anyMatch(other -> Math.hypot(other.base().getX() - x, other.base().getZ() - z) < 8)) continue;
                int dx = site.x - x;
                int dz = site.z - z;
                Direction direction = Math.abs(dx) >= Math.abs(dz) ? dx > 0 ? Direction.EAST : Direction.WEST
                        : dz > 0 ? Direction.SOUTH : Direction.NORTH;
                found.add(new WaterfallEffects.Impact(new BlockPos(x, below + 1, z), 7, Math.clamp(above - below, 3, 192), direction));
            }
            return List.copyOf(found);
        }

        // --- the course it belongs to ---

        /** A course needs a path. This one has nothing to run down, so it lies in the middle of its own water. */
        List<Node> nodes() {
            List<Node> nodes = new ArrayList<>();
            for (int i = -2; i <= 2; i++) nodes.add(new Node(site.x + i * FINE, site.z, above, above));
            return List.copyOf(nodes);
        }

        // --- the hall below ---

        /** What the hall below takes in. */
        UndergroundRiver.Inflow inflow() {
            return new UndergroundRiver.Inflow(new WatercourseShape.Sink(site.x + 0.5F, site.z + 0.5F, site.radius, below), above, this);
        }

        /** The river below as it is without any water on the surface. */
        java.util.Optional<UndergroundRiver> river() {
            return java.util.Optional.ofNullable(river);
        }

        /** Whether a column lies in the hole. */
        boolean hole(int x, int z) {
            return inside(x, z) && kind[(x - minX) * length + z - minZ] == LOWER;
        }

        /** How far a place lies outside the hole, and less than zero inside it. */
        double beyond(double x, double z) {
            return Math.hypot(x - site.x - 0.5, z - site.z - 0.5) - rim(Math.atan2(z - site.z - 0.5, x - site.x - 0.5));
        }

        /** How far the rim lies from the middle in a direction, with what its uneven edge adds at the most. */
        double rim(double angle) {
            return at(edge, angle) + 0.7;
        }

        /** The furthest any of the rim lies from the middle. */
        double reach() {
            double reach = 0;
            for (double one : edge) reach = Math.max(reach, one);
            return reach + 0.7;
        }

        // --- what other courses ask ---

        /** How far a place lies from the waters of this circle, roughly. */
        double from(int x, int z) {
            double r = Math.hypot(x - site.x, z - site.z);
            double angle = Math.atan2(z - site.z, x - site.x);
            return r - at(edge, angle) - room(angle, r);
        }

        /** Whether the lake needs the rock at any of some places, each an x, a z and a height. */
        boolean floods(List<int[]> spots) {
            for (int[] spot : spots) {
                if (spot[2] > above - DEEPEST - 8 && from(spot[0], spot[1]) < WatercourseShape.BANK + 3) return true;
            }
            return false;
        }

        /** The place in the lake, a little off its shore, where a brook from outside flows into it, or null. */
        int[] mouth(int x, int z) {
            double angle = Math.atan2(z - site.z, x - site.x);
            double room = at(wide, angle);
            if (room < 9) return null;
            for (double off = 4; off >= 2; off--) {
                double r = at(edge, angle) + room - off;
                int mx = (int) Math.floor(site.x + 0.5 + Math.cos(angle) * r);
                int mz = (int) Math.floor(site.z + 0.5 + Math.sin(angle) * r);
                if (upper(mx, mz) && toLower[(mx - minX) * length + mz - minZ] > 4) return new int[]{mx, mz};
            }
            return null;
        }

        boolean upper(int x, int z) {
            return inside(x, z) && kind[(x - minX) * length + z - minZ] == UPPER;
        }

        private boolean inside(int x, int z) {
            return x >= minX && z >= minZ && x <= maxX && z <= maxZ;
        }

        /** How close a column lies to the falls, from 1 at the lip down to 0. */
        double near(int x, int z, double reach) {
            if (!inside(x, z)) return 0;
            int c = (x - minX) * length + z - minZ;
            return 1 - Math.max(0, Math.max(toUpper[c], toLower[c]) - 1) / reach;
        }

        // --- its columns ---

        /** How a column lies to the nearest water of this circle, or null when it is beyond its banks. */
        WatercourseShape.Probe nearest(int x, int z) {
            if (!inside(x, z)) return null;
            int c = (x - minX) * length + z - minZ;
            double inside = kind[c] == LAND ? Math.min(toUpper[c], toLower[c]) - 0.6 : 0.4 - toLand[c];
            return inside > WatercourseShape.BANK ? null : new WatercourseShape.Probe(0, inside, true);
        }

        /** What this circle makes of a column that it is nearest to. */
        Column column(int x, int z, WatercourseTheme theme, long course) {
            int c = (x - minX) * length + z - minZ;
            if (kind[c] == LOWER) {
                return new Column(Kind.WATER, below, below - 2, HOLE, 0, below, below, 0, Integer.MIN_VALUE, 0, 0, theme, true, course);
            }
            if (kind[c] == UPPER) {
                double lipward = 1.3 + (toLower[c] - 1) * 0.35;
                double shoreward = 1.1 + 0.7 * toLand[c];
                double middle = 3.4 + 0.8 * WatercourseFloor.soft(seed + 27, x, z) + Math.clamp(0.22 * (toLower[c] - 9), 0, 2.4);
                int depth = toLower[c] <= 1.5 ? 1 : Math.clamp((int) Math.floor(Math.min(Math.min(lipward, shoreward), middle)), 1, DEEPEST);
                return Column.water(above, above - depth, theme, true, course);
            }
            double excess = Math.min(toUpper[c], toLower[c]) - 0.6;
            if (isle[c] != 0) {
                Islet islet = islets.get(isle[c] - 1);
                double in = Math.clamp(excess / Math.max(1.6, 0.7 * islet.radius), 0.0, 1.0);
                double up = islet.high * WatercourseBanks.fade(in) + (islet.lip ? 0.6 : 0.3) * Math.max(0, WatercourseBanks.noise(islet.seed + 1, x / 2.6, z / 2.6));
                return Column.bank(above, excess, ISLAND, above, above + up, islet.lip ? 1 : 0, theme, course);
            }
            // Ground at the hole alone holds nothing, so it may lie lower than the lake and only ever eases into the land.
            double away = toUpper[c] - 0.6;
            double dam = WatercourseBanks.dyke(away);
            double hill = Math.min(dam, 0.4 * away + 0.06 * away * away);
            double worn = 0.35 + 0.6 * WatercourseBanks.noise(seed + 24, x / 5.5, z / 5.5);
            double low = away > WatercourseShape.BANK ? Math.max(3, hill) : hill;
            double high = Math.max(0, 0.55 * excess + 0.05 * excess * excess + worn);
            return Column.bank(above, excess, WatercourseBanks.ease(excess, WatercourseShape.BANK), above, above, 0, theme, course)
                    .between(above - low, above + Math.min(high, WatercourseBanks.rise(excess, WatercourseShape.BANK, 0)));
        }

        /** Whether a column lies in or beside water of this circle that stands at a level. */
        boolean beside(int x, int z, int at) {
            return at == above && inside(x, z) && kind[(x - minX) * length + z - minZ] != LOWER;
        }

        /** The rock that has to stand under a column of the lake, so none of it lies over thin air, or null. */
        int[] footing(int x, int z, Column column) {
            if (column.kind() != Kind.WATER || column.level() != above || !upper(x, z)) return null;
            int high = column.bed() - 1;
            return new int[]{Math.min(above - FOOTING, high - 1), high};
        }

        // --- its relief ---

        /** Puts the relief of the falls into the columns around a chunk. */
        void apply(WatercoursePlanner planner, WatercourseShape shape, Column[][] field, int x0, int z0) {
            int x1 = x0 + field.length - 1;
            int z1 = z0 + field[0].length - 1;
            if (x0 > maxX || z0 > maxZ || x1 < minX || z1 < minZ) return;
            FallRelief relief = relief(planner, shape);
            if (relief == null) return;
            for (int x = Math.max(x0, minX); x <= Math.min(x1, maxX); x++) {
                for (int z = Math.max(z0, minZ); z <= Math.min(z1, maxZ); z++) {
                    Column column = field[x - x0][z - z0];
                    int c = (x - minX) * length + z - minZ;
                    if (column.kind() != Kind.WATER || kind[c] == LAND || column.level() != (kind[c] == UPPER ? above : below)) continue;
                    FallRelief.Face face = relief.face(x, z);
                    if (face == null) continue;
                    // Beside the lake only its lip needs holding: rock down to the lower water would stand in the hall.
                    if (kind[c] == UPPER) face = new FallRelief.Face(face.from(), face.cells(), face.from() - 1, face.hold(), face.dry());
                    field[x - x0][z - z0] = column.with(face);
                }
            }
        }

        FallRelief relief(WatercoursePlanner planner, WatercourseShape shape) {
            return shape.reliefs.computeIfAbsent(RELIEF, key -> {
                int reach = (int) Math.ceil(reach()) + 10;
                Step whole = new Step(RELIEF, true, 1, site.x, site.z, above, below, Style.HORSESHOE, site.radius, site.radius, 0, 2);
                return java.util.Optional.ofNullable(WatercourseRelief.relief(planner, shape, whole,
                        new WatercourseRelief.Area(site.x - reach, site.z - reach, site.x + reach, site.z + reach)));
            }).orElse(null);
        }

        /** Tells a relief that nothing stands behind the falls but the open hall, up to the rock the lake lies on. */
        void open(FallRelief.Site land) {
            land.deep = true;
            for (int c = 0; c < land.water.length; c++) {
                if (land.water[c] != above) continue;
                land.hollowLow[c] = below + 1;
                land.hollowHigh[c] = above - SHELF;
            }
        }

        // --- for the debug command ---

        /** Whether another planner found the same circle. */
        static boolean same(Circle a, Circle b) {
            return a == null || b == null ? a == b : a.equals(b) && a.impacts.equals(b.impacts);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Circle circle && site.equals(circle.site) && java.util.Arrays.equals(kind, circle.kind)
                    && java.util.Arrays.equals(isle, circle.isle) && islets.equals(circle.islets);
        }

        @Override
        public int hashCode() {
            return site.hashCode();
        }

        String describe() {
            return String.format(Locale.ROOT, "%s at %d %d %d: %d down, radius %d, water over %.0f%% of the rim, lake of %d blocks, %d islets",
                    site.form == Form.CENOTE ? "Cenote" : site.form == Form.LAKE ? "Full circle over a lake" : "Full circle over a river",
                    site.x, above, site.z, above - below, site.radius, 100 * arc, area, islets.size());
        }

        /** Where to stand to see it from outside, from its rim and from below, as arguments for a teleport command. */
        List<String> views() {
            List<String> views = new ArrayList<>();
            // From where the most water lies on the far side.
            double far = 0;
            double angle = 0;
            for (int k = 0; k < BINS; k++) {
                double sum = 0;
                for (int d = -20; d <= 20; d++) sum += wide[Math.floorMod(k + d, BINS)];
                if (sum > far) {
                    far = sum;
                    angle = angle(k) + Math.PI;
                }
            }
            views.add(view(angle, Math.max(reach() + 40, rim(angle) + at(wide, angle) + 26), above + 44, 40));
            views.add(view(angle, rim(angle) + 6, above + 13, 48));
            // From the hall, where no pillar stands in the way.
            double below = angle;
            double most = -1;
            for (int k = 0; k < 24 && river != null; k++) {
                double turn = angle + k * Math.PI / 12;
                double px = site.x + 0.5 + Math.cos(turn) * (rim(turn) + 7);
                double pz = site.z + 0.5 + Math.sin(turn) * (rim(turn) + 7);
                var hall = river.halls.getFirst();
                double free = Math.min(12, hall.rim().at(Math.atan2(pz - hall.z(), px - hall.x())) - Math.hypot(px - hall.x(), pz - hall.z()));
                for (var rock : river.rocks) free = Math.min(free, Math.hypot(rock.x() - px, rock.z() - pz) - rock.radius());
                if (free <= most) continue;
                most = free;
                below = turn;
            }
            views.add(view(below, rim(below) + 7, this.below + 5, -10));
            return views;
        }

        private String view(double angle, double away, int y, int down) {
            double x = site.x + 0.5 + Math.cos(angle) * away;
            double z = site.z + 0.5 + Math.sin(angle) * away;
            return String.format(Locale.ROOT, "%.0f %d %.0f %.0f %d", x, y, z, Math.toDegrees(Math.atan2(x - site.x, site.z - z)), down);
        }
    }

    // --- for the features ---

    /** Closes the ground water in the rock around a hole, which would run out into it, and stills a geode there. */
    static void seal(WorldGenLevel level, BlockPos.MutableBlockPos pos, int from, int to) {
        for (int y = from; y <= to; y++) {
            if (!level.getFluidState(pos.setY(y)).isEmpty()) level.setBlock(pos, WatercourseFeature.fill(level, pos), Block.UPDATE_CLIENTS);
            // Its buds would grow into the falling water and push that aside.
            else if (level.getBlockState(pos).is(Blocks.BUDDING_AMETHYST)) level.setBlock(pos, Blocks.AMETHYST_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    /**
     * Empties a column of a hole. A flooded cave in the way goes with its water: all columns around are emptied as well,
     * or belong to the rim, which is sealed.
     */
    static void clear(WorldGenLevel level, BlockPos.MutableBlockPos pos, int from, int to) {
        for (int y = from; y <= to; y++) {
            BlockState state = level.getBlockState(pos.setY(y));
            if (state.isAir() || level instanceof ServerLevel && WaterfallCanopy.foliage(state)) continue;
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    private static final long VINES = 0x56696E6573436972L;

    /**
     * Hangs vines into the holes of a chunk where dry ground comes up to the rim. In places they reach the water below,
     * so whoever swims there can climb out again.
     */
    static void decorate(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        for (WatercourseShape shape : shapes) {
            Circle circle = shape.circle;
            if (circle == null) continue;
            for (int x = Math.max(x0, circle.minX); x <= Math.min(x0 + 15, circle.maxX); x++) {
                for (int z = Math.max(z0, circle.minZ); z <= Math.min(z0 + 15, circle.maxZ); z++) {
                    if (circle.hole(x, z) && field[x - x0 + 1][z - z0 + 1].hole()) vines(level, circle, field, x, z, x0, z0);
                }
            }
        }
    }

    private static void vines(WorldGenLevel level, Circle circle, Column[][] field, int x, int z, int x0, int z0) {
        long seed = circle.seed ^ VINES;
        double patch = WatercourseBanks.noise(seed, x / 3.2, z / 3.2) + 0.45 * WatercourseBanks.noise(seed + 1, x / 1.3, z / 1.3);
        double least = circle.site.form == Form.CENOTE ? -0.12 : 0.1;
        if (patch < least) return;
        for (int d = 0; d < 4; d++) {
            if (field[x - x0 + 1 + DX[d]][z - z0 + 1 + DZ[d]].kind() == Kind.WATER
                    && field[x - x0 + 1 + DX[d]][z - z0 + 1 + DZ[d]].level() == circle.above) return;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int d = 0; d < 4; d++) {
            if (field[x - x0 + 1 + DX[d]][z - z0 + 1 + DZ[d]].kind() != Kind.BANK) continue;
            Direction side = Direction.getApproximateNearest(DX[d], 0, DZ[d]);
            int top = circle.above + 8;
            while (top > circle.above - SHELF && !(level.isEmptyBlock(pos.set(x, top, z))
                    && level.getBlockState(pos.set(x + DX[d], top, z + DZ[d])).isFaceSturdy(level, pos, side.getOpposite()))) top--;
            if (top <= circle.above - SHELF) continue;
            int room = top - circle.below;
            // The thickest strands reach the water, the others end wherever they do.
            int down = patch > least + 0.42 ? room : (int) (room * Math.min(0.85, 0.15 + 1.1 * (patch - least)
                    + 0.25 * WatercourseBanks.noise(seed + 2, x * 0.9, z * 0.9)));
            BlockState vine = Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(side), true);
            for (int y = top; y > top - down && y > circle.below; y--) {
                if (!level.isEmptyBlock(pos.set(x, y, z))) break;
                level.setBlock(pos, vine, Block.UPDATE_CLIENTS);
            }
            return;
        }
    }
}
