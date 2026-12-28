package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Falls that burst out of a hole in a cliff, well below its top, and drop into a pool at its foot. Behind each hole
 * a cave full of water winds into the hill, and ends in a chamber where the water rises from a deep shaft.
 *
 * <p>The land is searched square by square for hillsides steep enough. These falls come after all other courses: they
 * keep clear of those and none of those depends on them. The brook that leaves the pool is an ordinary course, which
 * runs to the nearest water or joins the first course it meets.
 */
final class KeyholeFalls {
    /** Size of the squares of land searched for a site, each of which holds one at the most. */
    static final int SQUARE = 384;
    /** Spacing of the readings the search starts with. */
    private static final int COARSE = 24;
    /** How much higher the land has to be from one such reading to the next. */
    private static final int STEEP = 14;
    /** The most places of a square that are looked at closely. */
    static final int CLOSE = 5;
    /** How far a hillside is read into the hill and out from it, and the spacing of the readings. */
    private static final int INTO = 28;
    private static final int OUT = -16;
    private static final int FINE = 4;
    /** How far apart the foot and the top of the cliff may lie, and how high it has to be at least. */
    private static final int RUN = 12;
    private static final int LEAST = 18;
    /** The least fall, and the least rock and land over a hole. */
    private static final int DROP = 6;
    private static final int COVER = 4;
    /** Rock kept between two caves. */
    private static final double APART = 3;
    /** How far to either side of its middle a cliff is looked at. */
    private static final int ALONG = 14;
    /** How far any part of a site but its brook lies from its middle. */
    static final int REACH = 60;
    /** The furthest a brook runs from its pool. */
    static final int BROOK = 200;
    /** The least rock between keyhole falls and a cavern of an underground river. */
    static final int CAVERN = 8;
    private static final long SALT = 0x4B6579686F6C6546L;
    private static final long PRIORITY = 0x4B65795072696F72L;
    /** Moves the cells of these courses away from those of all others. */
    private static final int CELLS = 1 << 26;
    /** Ground this high over the water is never cut. */
    private static final double SKY = 4096;
    /** How far from the water the rock around a cave counts as lying, so it isn't dressed like a bank. */
    private static final double FLANK = 6;

    private KeyholeFalls() {}

    /** The cell that stands for the course of a square. */
    static Cell cell(int squareX, int squareZ) {
        return new Cell(squareX + CELLS, squareZ + CELLS);
    }

    static long priority(long seed, int squareX, int squareZ) {
        return WatercoursePlanner.mix(seed ^ PRIORITY, squareX, squareZ);
    }

    // --- the search ---

    /**
     * A cliff that may hold such a fall.
     *
     * @param x     the middle of its edge above the pool, and {@code z}
     * @param in    the direction into the hill, in radians
     * @param below the water level at its foot
     * @param rise  how high the land stands over that at the edge
     */
    record Site(int x, int z, double in, int below, int rise, double worth) {
        /** How far a place lies into the hill. */
        double into(double px, double pz) {
            return (px - x) * Math.cos(in) + (pz - z) * Math.sin(in);
        }

        /** How far a place lies to the side. */
        double along(double px, double pz) {
            return -(px - x) * Math.sin(in) + (pz - z) * Math.cos(in);
        }
    }

    /** The steepest places of a square, roughly, the most promising first: x, z and how much the land rises there. */
    static List<int[]> promising(WatercourseTerrain terrain, int squareX, int squareZ) {
        return promising(terrain, squareX, squareZ, CLOSE);
    }

    static List<int[]> promising(WatercourseTerrain terrain, int squareX, int squareZ, int most) {
        int side = SQUARE / COARSE;
        int[] height = new int[(side + 1) * (side + 1)];
        for (int i = 0; i <= side; i++) {
            for (int j = 0; j <= side; j++) {
                height[i * (side + 1) + j] = terrain.floor(squareX * SQUARE + i * COARSE, squareZ * SQUARE + j * COARSE);
            }
        }
        List<int[]> found = new ArrayList<>();
        int sea = terrain.seaLevel();
        for (int i = 0; i <= side; i++) {
            for (int j = 0; j <= side; j++) {
                int own = height[i * (side + 1) + j];
                for (int d = 0; d < 4; d++) {
                    int a = i + (d == 1 ? 0 : 1);
                    int b = j + (d == 0 ? 0 : d == 3 ? -1 : 1);
                    if (a > side || b < 0 || b > side) continue;
                    int other = height[a * (side + 1) + b];
                    int rise = Math.abs(own - other);
                    if (rise < STEEP + (d > 1 ? 4 : 0) || Math.max(own, other) < sea + LEAST) continue;
                    found.add(new int[]{squareX * SQUARE + (i + a) * COARSE / 2, squareZ * SQUARE + (j + b) * COARSE / 2, rise});
                }
            }
        }
        found.sort(Comparator.comparingInt((int[] spot) -> -spot[2]).thenComparingInt(spot -> spot[0]).thenComparingInt(spot -> spot[1]));
        // One place of each cliff will do.
        List<int[]> apart = new ArrayList<>();
        for (int[] spot : found) {
            if (apart.size() == most) break;
            if (apart.stream().allMatch(other -> Math.hypot(other[0] - spot[0], other[1] - spot[1]) >= 1.6 * COARSE)) apart.add(spot);
        }
        return apart;
    }

    /** Reads a steep place closely, and gives the cliff there or null. */
    static Site read(WatercourseTerrain terrain, int[] spot) {
        double east = 0;
        double south = 0;
        for (int d = 0; d < 8; d++) {
            double cos = Math.cos(d * Math.PI / 4);
            double sin = Math.sin(d * Math.PI / 4);
            int high = terrain.floor((int) Math.floor(spot[0] + 10 * cos), (int) Math.floor(spot[1] + 10 * sin));
            east += high * cos;
            south += high * sin;
        }
        if (Math.hypot(east, south) < 12) return null;
        double in = Math.atan2(south, east);
        int count = (INTO + 12 - (OUT - 12)) / FINE + 1;
        double[] line = new double[count];
        for (int i = 0; i < count; i++) {
            double s = OUT - 12 + i * FINE;
            line[i] = terrain.floor((int) Math.floor(spot[0] + s * Math.cos(in)), (int) Math.floor(spot[1] + s * Math.sin(in)));
        }
        Site best = null;
        for (int i = RUN / FINE + 1; i < count - 4; i++) {
            // The shortest way down to a foot far enough below, so as little of the hill as possible is cut.
            int run = 1;
            while (run < RUN / FINE && line[i] - line[i - run] < LEAST) run++;
            double foot = line[i - run];
            double rise = line[i] - foot;
            if (rise < LEAST) continue;
            if (run < RUN / FINE && line[i - run] - line[i - run - 1] > 3) foot = line[i - ++run];
            rise = line[i] - foot;
            // The hill goes on over the cave, and the pool doesn't hang on a ledge.
            double least = Math.min(line[i + 1], Math.min(line[i + 2], Math.min(line[i + 3], line[i + 4])));
            if (least < line[i] - 1) continue;
            double before = line[i - run - 1];
            double worth = rise - 2.5 * run + 0.3 * Math.min(12, line[i + 2] - line[i]) - 2 * Math.max(0, foot - before - 3);
            if (best != null && best.worth >= worth) continue;
            double s = OUT - 12 + i * FINE;
            int below = (int) Math.floor(foot) - 1;
            best = new Site((int) Math.floor(spot[0] + s * Math.cos(in)), (int) Math.floor(spot[1] + s * Math.sin(in)), in,
                    below, (int) Math.floor(line[i]) - below, worth);
        }
        return best;
    }

    // --- one of them ---

    enum Form {
        /** A narrow crack. */
        SLOT,
        /** A round hole. */
        ROUND,
        /** A narrow crack that opens into a round hole above the water. */
        KEYHOLE,
        /** A low, wide mouth. */
        ARCH
    }

    /**
     * A hole and the cave behind it.
     *
     * @param level the surface of its water
     * @param tall  how high the hole is open above the water, and {@code wide} how far its water reaches from the middle
     * @param bulb  for a keyhole, how far its round part reaches from the middle, and otherwise 0
     * @param deep  how deep the shaft in its last chamber is
     * @param way   the middle line of its cave, from the mouth inwards, two points to a block
     * @param room  how wide it is there, measured from that line
     * @param high  how high it is open above the water there
     */
    private record Hole(Form form, double along, int level, double tall, double wide, double bulb, int deep, double[][] way,
                        double[] room, double[] high) {}

    private static final byte LAND = 0;
    private static final byte POOL = 1;
    private static final byte CAVE = 2;
    /** Dry floor of a cave, beside its water. */
    private static final byte DRY = 3;
    /** Rock around a cave. */
    private static final byte ROCK = 4;
    /** Where the cave of a lost river runs into that of a hole, whose water is there already. */
    private static final byte DOOR = 5;

    static final class Fall {
        final Site site;
        final int below;
        final Cell cell;
        final int minX;
        final int minZ;
        final int maxX;
        final int maxZ;
        final List<WaterfallEffects.Impact> impacts = new ArrayList<>();
        /** Whether there is a cliff for it after all. */
        final boolean sound;

        private final long seed;
        private final WatercourseTerrain terrain;
        private final Map<Long, Double> read = new HashMap<>();
        private final List<Hole> holes = new ArrayList<>();
        /** How far into the hill the edge of the cliff lies, by how far to the side, and how much of a cliff is there. */
        private final double[] edge = new double[2 * SIDE + 1];
        private final double[] cliff = new double[2 * SIDE + 1];
        private static final int SIDE = 40;
        /** The middle of the pool to the side, how far it reaches to either side, and how far out. */
        private double middle;
        private double broad;
        private double out;

        private final int width;
        private final int length;
        private final byte[] kind;
        /** Which cave a column belongs to. */
        private final byte[] own;
        /** The bed, floor or roof of a column of a cave. */
        private final short[] bed;
        private final short[] roof;
        private final float[] toPool;
        private final float[] toLand;

        Fall(WatercourseTerrain terrain, Site site, Cell cell) {
            this.terrain = terrain;
            this.site = site;
            this.cell = cell;
            below = site.below;
            seed = WatercoursePlanner.mix(terrain.seed() ^ SALT, site.x, site.z);
            SplittableRandom random = new SplittableRandom(seed);
            sound = line() && holes(random);
            if (!sound) {
                minX = minZ = maxX = maxZ = width = length = 0;
                kind = own = null;
                bed = roof = null;
                toPool = toLand = null;
                return;
            }
            double reach = Math.max(broad + Math.abs(middle), out) + 8;
            double lowX = site.x - reach, highX = site.x + reach, lowZ = site.z - reach, highZ = site.z + reach;
            for (Hole hole : holes) {
                for (double[] point : hole.way) {
                    lowX = Math.min(lowX, point[0] - 10);
                    highX = Math.max(highX, point[0] + 10);
                    lowZ = Math.min(lowZ, point[1] - 10);
                    highZ = Math.max(highZ, point[1] + 10);
                }
            }
            int margin = WatercourseShape.BANK;
            minX = (int) Math.floor(lowX) - margin;
            minZ = (int) Math.floor(lowZ) - margin;
            maxX = (int) Math.ceil(highX) + margin;
            maxZ = (int) Math.ceil(highZ) + margin;
            width = maxX - minX + 1;
            length = maxZ - minZ + 1;
            kind = new byte[width * length];
            own = new byte[width * length];
            bed = new short[width * length];
            roof = new short[width * length];
            for (int c = 0; c < kind.length; c++) draw(c, minX + c / length, minZ + c % length);
            tidy();
            wall();
            toPool = distances(true);
            toLand = distances(false);
            land();
            read.clear();
        }

        // --- the cliff ---

        /** The height of the land, from readings a few blocks apart. */
        private double height(double s, double t) {
            double a = s / FINE;
            double b = t / FINE;
            int i = (int) Math.floor(a);
            int j = (int) Math.floor(b);
            double u = a - i;
            double v = b - j;
            return (node(i, j) * (1 - v) + node(i, j + 1) * v) * (1 - u) + (node(i + 1, j) * (1 - v) + node(i + 1, j + 1) * v) * u;
        }

        private double node(int i, int j) {
            return read.computeIfAbsent(WatercourseTerrain.key(i, j), key -> {
                double[] at = place(i * FINE, j * FINE);
                return (double) terrain.floor((int) Math.floor(at[0]), (int) Math.floor(at[1]));
            });
        }

        private double[] place(double s, double t) {
            double cos = Math.cos(site.in);
            double sin = Math.sin(site.in);
            return new double[]{site.x + 0.5 + s * cos - t * sin, site.z + 0.5 + s * sin + t * cos};
        }

        /** Follows the cliff to both sides, or returns false where there is too little of it. */
        private boolean line() {
            double wanted = below + Math.min(site.rise, 26) - 1;
            double[] raw = new double[2 * SIDE + 1];
            int good = 0;
            for (int t = -SIDE; t <= SIDE; t++) {
                int k = t + SIDE;
                if (Math.abs(t) > ALONG) continue;
                double s = -6;
                while (s < 8 && height(s, t) < wanted) s += 0.5;
                boolean there = s < 8 && height(s + 6, t) >= wanted - 1;
                raw[k] = there ? s : Double.NaN;
                cliff[k] = there ? 1 : 0;
                if (there && Math.abs(t) <= 6) good++;
            }
            if (good < 10) return false;
            // Beyond where it was read, and where there is none, it goes on as it was.
            for (int way = -1; way <= 1; way += 2) {
                double last = Double.isNaN(raw[SIDE]) ? 0 : raw[SIDE];
                for (int t = 0; t <= SIDE; t++) {
                    int k = SIDE + way * t;
                    if (Math.abs(t) > ALONG || Double.isNaN(raw[k])) raw[k] = last;
                    last = raw[k];
                }
            }
            for (int pass = 0; pass < 3; pass++) {
                smooth(raw, 2);
                smooth(cliff, 2);
            }
            for (int k = 0; k < raw.length; k++) {
                int t = k - SIDE;
                edge[k] = raw[k] + 1.4 * WatercourseBanks.noise(seed + 1, t / 5.5, 0.5) + 0.7 * WatercourseBanks.noise(seed + 2, t / 2.4, 0.5);
            }
            return true;
        }

        private static void smooth(double[] values, int reach) {
            double[] before = values.clone();
            for (int k = 0; k < values.length; k++) {
                double sum = 0;
                for (int d = -reach; d <= reach; d++) sum += before[Math.clamp(k + d, 0, values.length - 1)];
                values[k] = sum / (2 * reach + 1);
            }
        }

        private static double at(double[] values, double t) {
            double place = Math.clamp(t + SIDE, 0.0, 2.0 * SIDE);
            int k = Math.min((int) place, 2 * SIDE - 1);
            return values[k] + (values[k + 1] - values[k]) * (place - k);
        }

        // --- its holes ---

        private boolean holes(SplittableRandom random) {
            double many = random.nextDouble();
            int wanted = many < 0.46 ? 1 : many < 0.8 ? 2 : 3;
            Hole main = null;
            for (int go = 0; go < 6 && main == null; go++) {
                main = hole(random, 5 * (random.nextDouble() - 0.5), 9 + 13 * random.nextDouble(), true);
            }
            if (main == null) return false;
            holes.add(main);
            for (int go = 0; go < 8 && holes.size() < wanted; go++) {
                double off = (random.nextBoolean() ? 1 : -1) * (5.5 + 6 * random.nextDouble());
                Hole side = hole(random, main.along + off, 6 + 5 * random.nextDouble(), false);
                if (side != null) holes.add(side);
            }
            double low = Double.MAX_VALUE;
            double high = -Double.MAX_VALUE;
            for (Hole hole : holes) {
                low = Math.min(low, hole.along - Math.max(hole.wide, hole.bulb));
                high = Math.max(high, hole.along + Math.max(hole.wide, hole.bulb));
            }
            low -= 1.5 + 2.5 * random.nextDouble();
            high += 1.5 + 2.5 * random.nextDouble();
            middle = (low + high) / 2;
            broad = Math.max(3.6, (high - low) / 2);
            out = 5 + 0.18 * (main.level - below) + 0.25 * broad + 2.5 * random.nextDouble();
            return true;
        }

        /** Makes a hole at a place along the cliff, or returns null where there is no room for it. */
        private Hole hole(SplittableRandom random, double along, double deep, boolean main) {
            double pick = random.nextDouble();
            Form form = pick < 0.27 ? Form.SLOT : pick < 0.55 ? Form.ROUND : pick < 0.8 ? Form.KEYHOLE : Form.ARCH;
            double small = main ? 1 : 0.75;
            double wide = switch (form) {
                case SLOT -> 0.9 + 0.6 * random.nextDouble();
                case ROUND -> (2.1 + 1.3 * random.nextDouble()) * small;
                case KEYHOLE -> 0.8 + 0.6 * random.nextDouble();
                case ARCH -> (3 + 1.6 * random.nextDouble()) * small;
            };
            double bulb = form == Form.KEYHOLE ? (2.5 + 1.2 * random.nextDouble()) * small : 0;
            double tall = Math.max(2, switch (form) {
                case SLOT -> 5 + 3.5 * random.nextDouble();
                case ROUND -> wide * (1.3 + 0.5 * random.nextDouble());
                case KEYHOLE -> 1.6 + 1.8 * bulb;
                case ARCH -> 2.7 + 1.3 * random.nextDouble();
            } * (form == Form.SLOT ? small : 1));
            double swing = random.nextDouble() * 2 * Math.PI;
            double turn = 0.35 + 0.5 * random.nextDouble();
            double lean = main ? 0.5 * (random.nextDouble() - 0.5) : 0.45 * Math.signum(along - holes.getFirst().along);
            if (Math.abs(along) + Math.max(wide, bulb) > ALONG - 2) return null;
            for (int t = (int) Math.floor(along - 2); t <= along + 2; t++) if (at(cliff, t) < 0.8) return null;
            double chamber = main ? 2.4 + 1.6 * random.nextDouble() : 1.6 + 0.6 * random.nextDouble();
            int shaft = main ? 5 + random.nextInt(6) : 3;
            int count = (int) Math.round(2 * deep) + 1;
            double[][] way = new double[count][];
            double[] room = new double[count];
            double[] high = new double[count];
            double s = at(edge, along) - 1;
            double t = along;
            double inner = Math.max(1.3, Math.min(2.2, 0.8 * wide + 0.6));
            double least = Double.MAX_VALUE;
            double straight = straight(deep);
            for (int i = 0; i < count; i++) {
                way[i] = place(s, t);
                double far = i / 2.0;
                double last = (count - 1 - i) / 2.0;
                double heading = far < 2 ? 0 : (lean + turn * Math.sin(swing + far / 4.2)) * Math.min(1, (far - 2) / 4);
                // The hole goes on into the hill as it is, or it would be no more than a niche full of daylight.
                double mouth = WatercourseBanks.fade(Math.clamp(1 - (far - straight) / 5, 0.0, 1.0));
                double end = WatercourseBanks.fade(Math.clamp(1 - (last - 0.4 * chamber) / 2.5, 0.0, 1.0));
                room[i] = Math.max(mouth * wide + (1 - mouth) * (inner + 0.5 * WatercourseBanks.noise(seed + 5, far / 3.1, along)), end * chamber);
                high[i] = Math.max(mouth * tall + (1 - mouth) * (3.1 + 0.9 * WatercourseBanks.noise(seed + 6, far / 3.4, along)),
                        end * (3 + 0.5 * chamber));
                // The brow of the cliff may be thinner than the hill behind it.
                least = Math.min(least, far < 2 ? height(s + 1.5, t) + 2 - tall
                        : Math.min(height(s, t), Math.min(height(s, t - 2), height(s, t + 2))) - (mouth > 0 ? tall : high[i]));
                s += 0.5 * Math.cos(heading);
                t += 0.5 * Math.sin(heading);
            }
            int most = (int) Math.floor(least) - COVER - 1;
            // It opens clearly below the top of the cliff, however high that is.
            most = Math.min(most, (int) Math.floor(below + 0.8 * (height(at(edge, along) + 2, along) - below) - tall));
            if (most < below + DROP) return null;
            double up = main ? 0.35 + 0.65 * random.nextDouble() : random.nextDouble();
            int level = below + DROP + (int) Math.round(up * Math.min(22, most - below - DROP));
            // Caves of the land that open into this one would let its water out and the daylight in.
            for (int i = 2; i < count; i += 9) {
                if (terrain.undercut((int) Math.floor(way[i][0]), (int) Math.floor(way[i][1]), level - 3)) return null;
            }
            for (Hole other : holes) {
                if (Math.abs(other.level - level) < 2) return null;
                for (int i = 0; i < count; i++) {
                    for (int j = 0; j < other.way.length; j++) {
                        double between = Math.hypot(way[i][0] - other.way[j][0], way[i][1] - other.way[j][1]);
                        if (between < Math.max(room[i], i < 20 ? bulb : 0) + Math.max(other.room[j], j < 20 ? other.bulb : 0) + APART + 1) return null;
                    }
                }
            }
            return new Hole(form, along, level, tall, wide, bulb, shaft, way, room, high);
        }

        /** How far into the hill a cave goes on as wide and high as its mouth. */
        private static double straight(double deep) {
            return Math.min(5, 0.35 * deep);
        }

        // --- its columns ---

        private void draw(int c, int x, int z) {
            double px = x + 0.5;
            double pz = z + 0.5;
            double s = site.into(px - 0.5, pz - 0.5);
            double t = site.along(px - 0.5, pz - 0.5);
            double past = s - at(edge, t);
            if (past <= 0) {
                double off = (t - middle) / (broad + 0.9 * WatercourseBanks.noise(seed + 7, x / 4.5, z / 4.5));
                double far = -past / (out * (1 + 0.22 * WatercourseBanks.noise(seed + 8, x / 5.0, z / 5.0)));
                if (Math.pow(Math.abs(off), 2.4) + far * far <= 1) kind[c] = POOL;
                return;
            }
            for (int h = 0; h < holes.size(); h++) {
                Hole hole = holes.get(h);
                double nearest = Double.MAX_VALUE;
                int at = 0;
                for (int i = 0; i < hole.way.length; i++) {
                    double away = Math.hypot(hole.way[i][0] - px, hole.way[i][1] - pz);
                    if (away < nearest) {
                        nearest = away;
                        at = i;
                    }
                }
                double rough = 0.35 * WatercourseBanks.noise(seed + 9, x / 2.2, z / 2.2);
                double inside = at / 2.0 - straight((hole.way.length - 1) / 2.0);
                boolean mouth = inside <= 2.5;
                double q = nearest - (at <= 4 ? 0 : rough);
                double room = Math.max(hole.room[at], 0.55);
                double high = hole.high[at];
                if (q <= room) {
                    kind[c] = CAVE;
                    own[c] = (byte) h;
                    double arch = hole.form == Form.SLOT && mouth ? 1 : Math.sqrt(Math.max(0, 1 - q * q / (room * room + 0.8)));
                    // Above the crack of a keyhole its round part is open.
                    if (hole.bulb > 0 && mouth) arch = 1;
                    roof[c] = (short) (hole.level + Math.max(2, (int) Math.round(high * arch)));
                    int count = hole.way.length;
                    double last = (count - 1 - at) / 2.0;
                    int water = at < 4 ? 1 : 2;
                    if (last < 3.5 && nearest < 0.75 * hole.room[at]) {
                        double shaft = 1 - Math.hypot(hole.way[count - 1][0] - px, hole.way[count - 1][1] - pz) / (0.72 * hole.room[count - 1]);
                        if (shaft > 0) water = 2 + (int) Math.round(hole.deep * Math.min(1, 1.8 * shaft));
                    }
                    bed[c] = (short) (hole.level - water);
                    return;
                }
                double bulb = mouth ? hole.bulb * Math.clamp(1 - inside / 4, 0.0, 1.0) : 0;
                double ledge = mouth ? 0 : room + 1.1 * Math.max(0, WatercourseBanks.noise(seed + 10, x / 3.0, z / 3.0) + 0.25);
                if (q <= Math.max(bulb, ledge)) {
                    kind[c] = DRY;
                    own[c] = (byte) h;
                    if (bulb >= q && bulb > 0) {
                        double half = bulb * Math.sqrt(Math.max(0, 1 - q * q / (bulb * bulb + 0.3)));
                        double center = Math.min(hole.tall - hole.bulb, high - bulb);
                        bed[c] = (short) (hole.level + Math.max(0, (int) Math.round(center - half)));
                        roof[c] = (short) (hole.level + Math.max(2, (int) Math.round(center + half)));
                    } else {
                        bed[c] = (short) hole.level;
                        roof[c] = (short) (hole.level + Math.max(2, (int) Math.round(0.75 * high)));
                    }
                    return;
                }
            }
        }

        private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

        /** Joins every hole to the pool, and takes away water that hangs together with nothing. */
        private void tidy() {
            for (byte what : new byte[]{POOL, CAVE}) {
                boolean[] seen = new boolean[kind.length];
                List<Integer> largest = new ArrayList<>();
                List<List<Integer>> pieces = new ArrayList<>();
                for (int start = 0; start < kind.length; start++) {
                    if (seen[start] || kind[start] != what) continue;
                    List<Integer> piece = new ArrayList<>(List.of(start));
                    seen[start] = true;
                    for (int i = 0; i < piece.size(); i++) {
                        for (int[] side : SIDES) {
                            int n = beside(piece.get(i), side);
                            if (n < 0 || seen[n] || kind[n] != what || own[n] != own[start]) continue;
                            seen[n] = true;
                            piece.add(n);
                        }
                    }
                    pieces.add(piece);
                    if (piece.size() > largest.size()) largest = piece;
                }
                for (List<Integer> piece : pieces) {
                    boolean keep = what == POOL ? piece == largest : piece.stream().anyMatch(c -> {
                        for (int[] side : SIDES) {
                            int n = beside(c, side);
                            if (n >= 0 && kind[n] == POOL) return true;
                        }
                        return false;
                    });
                    if (!keep) for (int c : piece) kind[c] = what == POOL ? LAND : ROCK;
                }
            }
        }

        private int beside(int c, int[] side) {
            int x = c / length + side[0];
            int z = c % length + side[1];
            return x < 0 || z < 0 || x >= width || z >= length ? -1 : x * length + z;
        }

        /** Marks the rock around the caves. */
        private void wall() {
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != CAVE && kind[c] != DRY) continue;
                for (int dx = -3; dx <= 3; dx++) {
                    for (int dz = -3; dz <= 3; dz++) {
                        int n = beside(c, new int[]{dx, dz});
                        if (n < 0 || kind[n] != LAND || dx * dx + dz * dz > 10) continue;
                        double x = minX + n / length;
                        double z = minZ + n % length;
                        if (site.into(x, z) - at(edge, site.along(x, z)) <= 0) continue;
                        kind[n] = ROCK;
                        own[n] = own[c];
                    }
                }
            }
        }

        /** How far each column lies from the pool, or how far one of the pool from the land. */
        private float[] distances(boolean pool) {
            float[] far = new float[kind.length];
            List<int[]> shore = new ArrayList<>();
            for (int c = 0; c < kind.length; c++) {
                if ((kind[c] == POOL) != pool) continue;
                for (int[] side : SIDES) {
                    int n = beside(c, side);
                    if (n >= 0 && (kind[n] == POOL) != pool) {
                        shore.add(new int[]{c / length, c % length});
                        break;
                    }
                }
            }
            for (int c = 0; c < far.length; c++) {
                if ((kind[c] == POOL) == pool) continue;
                double least = Double.MAX_VALUE;
                for (int[] other : shore) {
                    double dx = other[0] - c / length;
                    double dz = other[1] - c % length;
                    least = Math.min(least, dx * dx + dz * dz);
                }
                far[c] = (float) Math.sqrt(least);
            }
            return far;
        }

        /** Works out where the water of each hole lands. */
        private void land() {
            double back = site.in + Math.PI;
            Direction direction = Math.abs(Math.cos(back)) >= Math.abs(Math.sin(back))
                    ? Math.cos(back) > 0 ? Direction.EAST : Direction.WEST : Math.sin(back) > 0 ? Direction.SOUTH : Direction.NORTH;
            for (int h = 0; h < holes.size(); h++) {
                Hole hole = holes.get(h);
                double sumX = 0;
                double sumZ = 0;
                List<int[]> feet = new ArrayList<>();
                for (int c = 0; c < kind.length; c++) {
                    if (kind[c] != POOL || !under(c, h)) continue;
                    feet.add(new int[]{minX + c / length, minZ + c % length});
                    sumX += minX + c / length;
                    sumZ += minZ + c % length;
                }
                if (feet.isEmpty()) continue;
                double x = sumX / feet.size();
                double z = sumZ / feet.size();
                int[] foot = feet.stream().min(Comparator.comparingDouble(at -> Math.hypot(at[0] - x, at[1] - z))).orElseThrow();
                impacts.add(new WaterfallEffects.Impact(new BlockPos(foot[0], below + 1, foot[1]),
                        Math.clamp(feet.size(), 1, 13), Math.clamp(hole.level - below, 3, 192), direction));
            }
        }

        /** Whether a column of the pool lies right in front of a hole. */
        private boolean under(int c, int hole) {
            for (int[] side : SIDES) {
                int n = beside(c, side);
                if (n >= 0 && kind[n] == CAVE && own[n] == hole) return true;
            }
            return false;
        }

        // --- the brook ---

        /** The middle of the pool, where its brook begins, and a place in front of it that leads on from there. */
        int[] start() {
            double[] at = place(at(edge, middle) - 0.55 * out, middle);
            return new int[]{(int) Math.floor(at[0]), (int) Math.floor(at[1])};
        }

        int[] front() {
            double[] at = place(at(edge, middle) - out - 3, middle);
            return new int[]{(int) Math.floor(at[0]), (int) Math.floor(at[1])};
        }

        /** Whether the brook may run here: not back into the cliff. */
        boolean open(int x, int z) {
            double t = site.along(x, z);
            return Math.abs(t) > SIDE || site.into(x, z) < Math.min(-2, at(edge, t) - 4) || site.into(x, z) > 60;
        }

        /** Keeps the brook level until it has left the pool. */
        void level(float[] xs, float[] zs, int[] level) {
            int last = -1;
            for (int i = 0; i < level.length && i < 60; i++) {
                int x = (int) Math.floor(xs[i]);
                int z = (int) Math.floor(zs[i]);
                if (inside(x, z) && (kind[at(x, z)] == POOL || toPool[at(x, z)] < 3.5)) last = i;
            }
            for (int i = 0; i <= last; i++) level[i] = below;
        }

        // --- what the course asks ---

        private boolean inside(int x, int z) {
            return x >= minX && z >= minZ && x <= maxX && z <= maxZ;
        }

        private int at(int x, int z) {
            return (x - minX) * length + z - minZ;
        }

        WatercourseShape.Probe nearest(WatercourseShape.Probe stream, int x, int z) {
            if (!inside(x, z)) return stream;
            int c = at(x, z);
            if (kind[c] == CAVE || kind[c] == DOOR) return new WatercourseShape.Probe(0, -2, true);
            if (kind[c] == DRY || kind[c] == ROCK) return new WatercourseShape.Probe(0, 0.1, true);
            double inside = kind[c] == LAND ? toPool[c] - 0.6 : 0.4 - toLand[c];
            if (inside > WatercourseShape.BANK || stream != null && stream.inside() <= inside) return stream;
            return new WatercourseShape.Probe(0, inside, true);
        }

        /** Whether a column lies in or beside water of these falls that stands at a level. */
        boolean beside(int x, int z, int level) {
            int c = at(x, z);
            return (kind[c] == LAND || kind[c] == POOL ? below : holes.get(own[c]).level) == level;
        }

        /** How high the hill may stay beside the pool: a cliff, that leans back a little and runs out to both sides. */
        private double hill(int x, int z) {
            double s = site.into(x, z);
            double t = site.along(x, z);
            if (Math.abs(t) > SIDE) return Double.NEGATIVE_INFINITY;
            double past = s - at(edge, t);
            if (past <= 0) return Double.NEGATIVE_INFINITY;
            double left = WatercourseBanks.fade(Math.clamp(1 - (Math.abs(t - middle) - broad - 3) / 14, 0.0, 1.0));
            double jag = 1.4 * WatercourseBanks.noise(seed + 11, x / 4.5, z / 4.5) + 0.8 * WatercourseBanks.noise(seed + 12, x / 2.0, z / 2.0);
            double frame = Double.MAX_VALUE;
            for (Hole hole : holes) frame = Math.min(frame, Math.abs(t - hole.along) - Math.max(hole.wide, hole.bulb));
            double steep = Math.max(1, 7 + 4 * jag + 8 * past) + 14 * Math.max(0, 3.5 - frame);
            return below + left * steep;
        }

        Column column(WatercourseShape shape, WatercourseTerrain terrain, int x, int z, WatercourseTheme theme, long course) {
            int c = at(x, z);
            switch (kind[c]) {
                case POOL -> {
                    double shore = 0.8 + 0.9 * toLand[c];
                    double most = 2.6 + 0.09 * (holes.getFirst().level - below) + 0.7 * WatercourseFloor.soft(seed + 13, x, z);
                    double leaving = 1.4 + 0.45 * Math.max(0, site.into(x, z) - at(edge, middle) + out);
                    int depth = Math.max(1, (int) Math.floor(Math.min(Math.min(shore, most), leaving)));
                    return Column.water(below, below - depth, theme, true, course);
                }
                case CAVE -> {
                    Hole hole = holes.get(own[c]);
                    return new Column(Kind.WATER, hole.level, bed[c], 0, 0, roof[c], hole.level, 0, Integer.MIN_VALUE, 0, 0,
                            theme, false, course).between(hole.level, below + SKY);
                }
                case DOOR -> {
                    int level = holes.get(own[c]).level;
                    return new Column(Kind.OUTLET, level, bed[c], 0, 0, level, level, 0, Integer.MIN_VALUE, 0, 0, theme, false, course);
                }
                case DRY, ROCK -> {
                    int level = holes.get(own[c]).level;
                    return Column.bank(level, FLANK, 0, level, level, 0, theme, course).between(level, below + SKY);
                }
                default -> {
                    double excess = toPool[c] - 0.6;
                    double ease = WatercourseBanks.ease(excess, WatercourseShape.BANK);
                    WatercourseShape.Lie lie = FallWalls.broken(terrain, shape.lie(terrain, below, x, z, excess), below, x, z, excess, WatercourseShape.BANK);
                    return Column.bank(below, excess, ease, below, lie.low(), 0, theme, course)
                            .between(lie.low(), Math.max(lie.high(), hill(x, z)));
                }
            }
        }

        /** Leaves the cliff standing where a bank of the brook would cut into it. */
        WatercourseShape.Bank bank(WatercourseShape.Bank bank, int x, int z) {
            double hill = hill(x, z);
            return hill > bank.high() ? new WatercourseShape.Bank(bank.level(), bank.foot(), bank.low(), hill) : bank;
        }

        // --- its falls ---

        /** Puts the reliefs of the falls into the columns of a chunk; {@code field[0][0]} lies at x0, z0. */
        void apply(WatercoursePlanner planner, WatercourseShape shape, Column[][] field, int x0, int z0) {
            int x1 = x0 + field.length - 1;
            int z1 = z0 + field[0].length - 1;
            if (x0 > maxX || z0 > maxZ || x1 < minX || z1 < minZ) return;
            for (int h = 0; h < holes.size(); h++) {
                WatercourseRelief.Area area = area(h);
                if (!area.meets(x0, z0, x1, z1)) continue;
                FallRelief relief = relief(planner, shape, h);
                if (relief == null) continue;
                for (int x = Math.max(x0, area.x0()); x <= Math.min(x1, area.x1()); x++) {
                    for (int z = Math.max(z0, area.z0()); z <= Math.min(z1, area.z1()); z++) {
                        Column column = field[x - x0][z - z0];
                        if (column.kind() != Kind.WATER || column.face() != null || !inside(x, z)) continue;
                        byte what = kind[at(x, z)];
                        if (what != POOL && (what != CAVE || own[at(x, z)] != h)) continue;
                        FallRelief.Face face = relief.face(x, z);
                        if (face != null) field[x - x0][z - z0] = column.with(face);
                    }
                }
            }
        }

        /** The land a hole's fall may change. The falls of a group stay out of each other's. */
        private WatercourseRelief.Area area(int h) {
            Hole hole = holes.get(h);
            int lowX = Integer.MAX_VALUE, lowZ = Integer.MAX_VALUE, highX = Integer.MIN_VALUE, highZ = Integer.MIN_VALUE;
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != POOL || !under(c, h)) continue;
                lowX = Math.min(lowX, minX + c / length);
                highX = Math.max(highX, minX + c / length);
                lowZ = Math.min(lowZ, minZ + c % length);
                highZ = Math.max(highZ, minZ + c % length);
            }
            if (lowX > highX) return new WatercourseRelief.Area(0, 0, -1, -1);
            int around = holes.size() == 1 ? 5 : 3;
            return new WatercourseRelief.Area(lowX - around, lowZ - around, highX + around, highZ + around);
        }

        FallRelief relief(WatercoursePlanner planner, WatercourseShape shape, int h) {
            return shape.reliefs.computeIfAbsent(-2 - h, key -> {
                Hole hole = holes.get(h);
                WatercourseRelief.Area area = area(h);
                if (area.x0() > area.x1()) return java.util.Optional.empty();
                Style style = hole.wide < 1.3 ? Style.SLOT : hole.wide < 2.4 ? Style.VEIL : Style.CURTAIN;
                Step step = new Step(0, true, 1, area.x0(), area.z0(), hole.level, below, style, (float) hole.wide, 0, 0, 3);
                return java.util.Optional.ofNullable(WatercourseRelief.relief(planner, shape, step, area));
            }).orElse(null);
        }

        /** How close a column is to one of the holes and the fall under it, as {@link FallGround#near} has it. */
        double near(int x, int z) {
            if (!inside(x, z)) return 0;
            double nearest = 0;
            for (Hole hole : holes) {
                double away = Math.hypot(x + 0.5 - hole.way[2][0], z + 0.5 - hole.way[2][1]) - Math.max(hole.wide, hole.bulb);
                nearest = Math.max(nearest, 1 - Math.max(0, away - 1) / (5 + 0.25 * (hole.level - below)));
            }
            return Math.min(1, nearest);
        }

        // --- the finish ---

        /** How far a column lies behind the edge of the cliff. */
        private double past(int x, int z) {
            double t = site.along(x, z);
            return Math.abs(t) > SIDE ? Double.NEGATIVE_INFINITY : site.into(x, z) - at(edge, t);
        }

        /** Puts rock where a cave runs through the soil of the hill, but for the ground on top. */
        private void harden(WorldGenLevel level, int x, int z, int top, BlockPos.MutableBlockPos pos) {
            Hole hole = holes.get(own[at(x, z)]);
            for (int y = hole.level - 4; y <= Math.min(top - 3, hole.level + hole.tall + 3); y++) {
                var state = level.getBlockState(pos.set(x, y, z));
                if (!state.is(net.minecraft.tags.BlockTags.DIRT) && !(state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock)) continue;
                // Its own bed stays as it is.
                if (kind[at(x, z)] == CAVE && y <= bed[at(x, z)]) continue;
                level.setBlock(pos, WatercourseDecoration.natural(state), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
            }
        }

        private void open(WorldGenLevel level, int x, int z, int top, BlockPos.MutableBlockPos pos) {
            int c = at(x, z);
            int high = Math.min(roof[c], top - 3);
            for (int y = high + 1; y <= high + 2; y++) firm(level, pos.set(x, y, z));
            WatercourseFeature.clearAbove(level, pos.set(x, 0, z), bed[c] + 1, high);
            firm(level, pos.set(x, bed[c], z));
        }

        /** Wears the face of the cliff back unevenly, in ledges and hollows, away from any water it holds. */
        private void weather(WorldGenLevel level, Column[][] field, int fx, int fz, int x, int z, int top, double past,
                             BlockPos.MutableBlockPos pos) {
            if (Math.abs(site.along(x, z) - middle) > broad + 9) return;
            int c = at(x, z);
            List<int[]> held = new ArrayList<>();
            for (int[] side : SIDES) field[fx + side[0]][fz + side[1]].wetRanges(held);
            Hole hole = kind[c] == LAND ? null : holes.get(own[c]);
            for (int y = below + 3; y <= top - 2; y++) {
                double worn = 0.55 + 1.5 * WatercourseBanks.noise(seed + 14, x / 5.2, y / 3.4, z / 5.2)
                        + 0.9 * WatercourseBanks.noise(seed + 15, x / 2.3, y / 1.8, z / 2.3);
                if (past >= Math.min(WEATHERED, worn)) continue;
                // The rim of a hole and the rock right under it stay whole.
                if (hole != null && y >= hole.level - 3 && y <= hole.level + hole.tall + 2) continue;
                boolean holding = false;
                for (int[] range : held) holding |= y >= range[0] - 1 && y <= range[1] + 1;
                if (holding) continue;
                var over = level.getBlockState(pos.set(x, y + 1, z));
                if (!over.getFluidState().isEmpty() || over.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) continue;
                WatercourseFeature.clearAbove(level, pos, y, y);
            }
        }

        // --- for lost rivers, whose cave leads to the main hole from behind ---

        /** Half the width of the brook that comes out, where it is one that sank further up, and otherwise 0. */
        private float stream;

        float stream() {
            return stream;
        }

        void stream(float half) {
            stream = half;
        }

        int mainLevel() {
            return holes.getFirst().level;
        }

        /** The back of the main cave, and the direction it goes on in. */
        double[] back() {
            double[][] way = holes.getFirst().way;
            double[] end = way[way.length - 1];
            double[] before = way[Math.max(0, way.length - 7)];
            double span = Math.max(1.0E-6, Math.hypot(end[0] - before[0], end[1] - before[1]));
            return new double[]{end[0], end[1], (end[0] - before[0]) / span, (end[1] - before[1]) / span};
        }

        /** Whether a place lies within some blocks of the caves or the pool. */
        boolean near(int x, int z, double reach) {
            for (Hole hole : holes) {
                for (int i = 0; i < hole.way.length; i += 2) {
                    if (Math.hypot(hole.way[i][0] - x - 0.5, hole.way[i][1] - z - 0.5) < reach + hole.room[i]) return true;
                }
            }
            int c = inside(x, z) ? at(x, z) : -1;
            return c >= 0 && (kind[c] == POOL || kind[c] == LAND && toPool[c] < reach);
        }

        /** Whether a column belongs to the caves behind the holes, but for the way into the one of a lost river. */
        boolean owns(int x, int z) {
            if (!inside(x, z)) return false;
            byte what = kind[at(x, z)];
            return what == CAVE || what == DRY || what == ROCK;
        }

        /** Whether a place it owns is open: water, or air over the ground of a cave. */
        boolean hollow(int x, int y, int z) {
            if (!owns(x, z)) return false;
            int c = at(x, z);
            return kind[c] == CAVE || kind[c] == DRY && y > holes.get(own[c]).level;
        }

        /** Opens the back of the main cave to that of a lost river, or returns false where the two don't meet. */
        boolean join(UndergroundRiver river) {
            int level = mainLevel();
            double[] back = back();
            int size = 24;
            int x0 = (int) Math.floor(back[0]) - size / 2;
            int z0 = (int) Math.floor(back[1]) - size / 2;
            UndergroundFeature.Column[][] columns = UndergroundFeature.planned(river, x0, z0, size);
            boolean[] seen = new boolean[kind.length];
            boolean joined = false;
            for (int i = 0; i < size; i++) {
                for (int j = 0; j < size; j++) {
                    UndergroundFeature.Column column = columns[i][j];
                    if (column == null || !column.wet() || !inside(x0 + i, z0 + j)) continue;
                    int c = at(x0 + i, z0 + j);
                    if (own[c] != 0 && kind[c] != LAND) return false;
                    if (kind[c] != ROCK) continue;
                    if (column.water() != level) return false;
                    kind[c] = DOOR;
                    bed[c] = (short) column.floor();
                    seen[c] = true;
                }
            }
            for (int c = 0; c < seen.length; c++) {
                for (int[] side : SIDES) joined |= seen[c] && beside(c, side) >= 0 && kind[beside(c, side)] == CAVE;
            }
            return joined;
        }

        // --- for the debug commands ---

        static boolean same(Fall a, Fall b) {
            if (a == null || b == null) return a == b;
            return a.site.equals(b.site) && java.util.Arrays.equals(a.kind, b.kind) && java.util.Arrays.equals(a.bed, b.bed)
                    && java.util.Arrays.equals(a.roof, b.roof) && a.impacts.equals(b.impacts);
        }

        /** The level of the highest water. */
        int highest() {
            return holes.stream().mapToInt(Hole::level).max().orElse(below);
        }

        int holeCount() {
            return holes.size();
        }

        /** Whether any part of the site, with its banks, lies in a block area; its brook is a course of its own. */
        boolean covers(int x0, int z0, int x1, int z1) {
            return minX <= x1 && x0 <= maxX && minZ <= z1 && z0 <= maxZ;
        }

        String describe() {
            StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "%d %d, cliff of %d, pool at %d:", site.x, site.z,
                    site.rise, below));
            for (Hole hole : holes) {
                text.append(String.format(Locale.ROOT, " %s %d up, %.0f wide, %.0f tall, %.0f deep;", hole.form.name().toLowerCase(Locale.ROOT),
                        hole.level - below, 2 * Math.max(hole.wide, hole.bulb), hole.tall, hole.way.length / 2.0));
            }
            return text.toString();
        }

        /** A place out in front to see it from, as a teleport takes it. */
        String view(WatercourseTerrain terrain, double off, double least) {
            double[] at = place(-off, middle + 0.3 * off);
            double up = least;
            for (int i = 4; i <= 8; i++) {
                double t = i / 8.0;
                double land = terrain.floor((int) Math.floor(site.x + (at[0] - site.x) * t), (int) Math.floor(site.z + (at[1] - site.z) * t))
                        + 3 - below;
                up = Math.max(up, t == 1 ? land : Math.min(land, 30));
            }
            double yaw = Math.toDegrees(Math.atan2(-(site.x - at[0]), site.z - at[1]));
            double pitch = Math.toDegrees(Math.atan2(up + 1.6 - 0.6 * (holes.getFirst().level - below), off));
            return String.format(Locale.ROOT, "%.1f %d %.1f %.0f %.0f", at[0], (int) (below + up), at[1], yaw, pitch);
        }

        /** A place inside the main cave, looking out. */
        String within() {
            Hole hole = holes.getFirst();
            double[] at = hole.way[Math.min(hole.way.length - 1, 11)];
            double[] mouth = hole.way[1];
            double yaw = Math.toDegrees(Math.atan2(-(mouth[0] - at[0]), mouth[1] - at[1]));
            return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f 5  into /tp @s %.1f %.1f %.1f %.0f 10", at[0], hole.level - 0.4, at[1], yaw,
                    mouth[0], hole.level - 0.2, mouth[1], yaw + 180);
        }
    }

    /** What grows in the caves behind holes where the theme leaves them bare: half of them are green, half hung with dripstone. */
    static Waterscape.CaveStyle grotto(WatercourseTheme theme, Waterscape.CaveStyle style, long course) {
        boolean own = (course >> 32) >= CELLS / 2 && (int) course >= CELLS / 2;
        if (style != null || !own || theme != WatercourseTheme.TEMPERATE) return style;
        return (WatercoursePlanner.mix(course, 1, 7) & 1) == 0 ? Waterscape.CaveStyle.LUSH : Waterscape.CaveStyle.DRIPSTONE;
    }

    // --- in the world ---

    /** How far into the hill the face of the cliff wears its theme, and how far at most it has weathered back. */
    private static final double WORN = 3.5;
    private static final double WEATHERED = 2.4;

    /** Finishes a column once it is carved: the face of the cliff, and the dry parts of a cave, which no water fills. */
    static void finish(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int fx, int fz, int x, int z,
                       double near, BlockPos.MutableBlockPos pos) {
        Column column = field[fx][fz];
        if (column.kind() != Kind.BANK && column.kind() != Kind.WATER) return;
        for (WatercourseShape shape : shapes) {
            Fall fall = shape.keyhole;
            if (fall == null || shape.course.cell().key() != column.course() || !fall.inside(x, z)) continue;
            byte kind = fall.kind[fall.at(x, z)];
            if (kind == POOL) return;
            int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
            double past = fall.past(x, z);
            boolean face = past > 0 && past < WORN;
            if (face && kind != LAND) {
                // The rock over and beside a hole is dressed as the banks beside it are.
                Column[][] around = field.clone();
                around[fx] = field[fx].clone();
                around[fx][fz] = Column.bank(fall.below, past, 1, fall.below, fall.below, 0, column.theme(), column.course());
                WatercourseDecoration.dress(level, around, fx, fz, pos.set(x, 0, z), top, near);
            }
            if (kind != LAND) fall.harden(level, x, z, top, pos);
            if (kind == DRY) fall.open(level, x, z, top, pos);
            if (face && kind != CAVE && column.kind() == Kind.BANK) fall.weather(level, field, fx, fz, x, z, top, past, pos);
            pos.set(x, 0, z);
            return;
        }
    }

    /** Turns the gray stone around the caves of a desert or canyon, from the pool up to their roofs, to its own rock. */
    static void sandstone(WorldGenLevel level, List<WatercourseShape> shapes, Column column, int x, int z, BlockPos.MutableBlockPos pos) {
        if (!DesertFalls.dresses(column.theme()) || column.kind() != Kind.BANK && column.kind() != Kind.WATER) return;
        for (WatercourseShape shape : shapes) {
            Fall fall = shape.keyhole;
            if (fall == null || shape.course.cell().key() != column.course() || !fall.inside(x, z)) continue;
            if (fall.kind[fall.at(x, z)] == POOL) break;
            int top = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
            for (int y = fall.below - 3; y <= top; y++) {
                var state = level.getBlockState(pos.set(x, y, z));
                if (!Waterscape.isBandable(state)) continue;
                level.setBlock(pos, DesertFalls.rock(level.getSeed(), column, x, y, z, state), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
            }
            break;
        }
        pos.set(x, 0, z);
    }

    /**
     * How far below the caves, the pool and the brook of keyhole falls the highest cavern of an underground river ends;
     * negative where one reaches up into them.
     */
    static int above(WatercourseShape shape, UndergroundPlanner caverns) {
        Fall fall = shape.keyhole;
        int nearest = Integer.MAX_VALUE;
        for (int cx = shape.minX >> 4; cx <= shape.maxX >> 4; cx++) {
            for (int cz = shape.minZ >> 4; cz <= shape.maxZ >> 4; cz++) {
                UndergroundRiver river = caverns.at(cx << 4, cz << 4).orElse(null);
                int[][] tops = river == null ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int top = tops[i >> 4][i & 15];
                    if (top == Integer.MIN_VALUE) continue;
                    int x = (cx << 4) + (i >> 4);
                    int z = (cz << 4) + (i & 15);
                    int low;
                    byte kind = fall.inside(x, z) ? fall.kind[fall.at(x, z)] : LAND;
                    if (kind == LAND) {
                        WatercourseShape.Probe probe = shape.nearest(x, z);
                        if (probe == null || probe.inside() > 3) continue;
                        low = shape.level[probe.index()] - 4;
                    } else {
                        int c = fall.at(x, z);
                        low = kind == POOL ? fall.below - 4 : kind == CAVE ? fall.bed[c] : fall.holes.get(fall.own[c]).level - 2;
                    }
                    nearest = Math.min(nearest, low - top);
                }
            }
        }
        return nearest;
    }

    private static void firm(WorldGenLevel level, BlockPos.MutableBlockPos pos) {
        var state = level.getBlockState(pos);
        if (WatercourseFeature.holds(state) && !(state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock)) return;
        int y = pos.getY();
        var rock = WatercourseFeature.fill(level, pos);
        level.setBlock(pos.setY(y), rock.isAir() ? Blocks.STONE.defaultBlockState() : rock, net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
    }
}
