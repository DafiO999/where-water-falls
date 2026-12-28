package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * Finds the few hillsides above water that ask for tiered falls, and shapes them there: many small horseshoe falls
 * stacked level above level, each with a pool of its own that spills over its curved lip into the pools below, until
 * the whole slope is water, lips and small divides of rock and green.
 *
 * <p>A horseshoe curves into the hill where the lower pool has bitten into the one above, or bulges out of it like a
 * round balcony where the upper pool stands out over the lower. A site has mostly one kind or a mix of both.
 *
 * <p>Nothing about it is a set form. Pools of all sizes are strewn over the slope and take the level the land has where
 * they lie, so the tiers follow the hill and never form rows of equal scales. How high each tier is, how the pools
 * overlap, which of them run together and where land stays between them is drawn for each site from its own seed.
 *
 * <p>The world is divided into squares that hold one of them at most. The search reads only the terrain noise and what
 * ranks above these falls, so brooks can give way to them and never the other way round.
 */
final class TieredFalls {
    private static final long SALT = 0x5469657265644661L;
    /** Size of the squares that hold one formation at most. */
    static final int SQUARE = 1024;
    /** Spacing of the first look for hills beside water, of the look for slopes, and of the readings after that. */
    private static final int WIDELY = 64;
    private static final int COARSE = 32;
    private static final int FINE = 8;
    private static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] DZ = {0, 1, 1, 1, 0, -1, -1, -1};
    /** Places looked at closely in a square, at the most, and how far a formation's foot may lie from its place. */
    private static final int TRIES = 4;
    private static final int SHIFT = 32;
    /** How much the land has to rise from the water, and the highest a formation gets. */
    private static final int LEAST_RISE = 24;
    private static final int MOST_RISE = 58;
    /** How far up from its foot a formation may reach, without the lake at its top. */
    private static final int LONGEST = 96;
    /** Half the width of the land a slope is judged by, and of the widest formation. */
    private static final int JUDGED = 40;
    private static final int WIDEST = 66;
    /** How far in front of the foot the basin reaches. */
    private static final int FRONT = 12;
    /** How far behind the uppermost lip its lake reaches. */
    private static final int BEHIND = 22;
    /** How far the ground is shaped around the water. */
    static final int REACH = 24;
    /** Directions the slope may face. */
    private static final int ANGLES = 24;
    /** How steep a formation is as a whole. */
    private static final double GENTLEST = 0.36;
    private static final double STEEPEST = 0.86;
    /** How deep a pool may be cut into the land, and how high it may be held over it. */
    private static final double CUT = 12;
    private static final double HELD = 7;
    /** How far from the foot the land's own water may lie, and how high the land between may stand over it. */
    private static final int WAY = 56;
    private static final int WAY_DEPTH = 10;
    /** The least a slope has to score. */
    private static final double GOOD = 40;
    /** How much worse a slope may score when it is only read roughly. */
    private static final double ROUGH = 5;
    /** The furthest any part of a formation, banks and all, may lie from its foot. */
    private static final int MOST_REACH = (int) Math.hypot(LONGEST + BEHIND, WIDEST) + REACH + 8;

    private TieredFalls() {}

    /** The land as the search reads it. */
    interface Ground {
        double height(double x, double z);

        /** The surface of the land's own water at a place, or the lowest number where it is dry. */
        int water(double x, double z);
    }

    /** Tells whether nothing that ranks above these falls comes near a formation. */
    interface Clear {
        boolean of(Falls falls);
    }

    /**
     * A slope for a formation: the middle of its foot, the direction up the slope, the level of the water at its foot,
     * how far the land rises, how steep, how far off the water in front lies, and how good the slope is.
     */
    record Site(int x, int z, double up, int below, int rise, double slope, int way, double score) {}

    // --- where they stand ---

    /** The places of a square where a hill rises right from water, best first: x, z and the water's level. */
    static List<int[]> promising(WatercourseTerrain terrain, int squareX, int squareZ) {
        int wide = SQUARE / WIDELY + 5;
        int wx = squareX * SQUARE - 2 * WIDELY;
        int wz = squareZ * SQUARE - 2 * WIDELY;
        int[] high = new int[wide * wide];
        int[] low = new int[wide * wide];
        for (int c = 0; c < high.length; c++) {
            int x = wx + c / wide * WIDELY;
            int z = wz + c % wide * WIDELY;
            high[c] = terrain.floor(x, z);
            low[c] = terrain.water(x, z) ? terrain.surface(x, z) : high[c] <= terrain.seaLevel() + 5 ? terrain.seaLevel() - 1 : Integer.MAX_VALUE;
        }
        List<int[]> found = new ArrayList<>();
        int margin = REACH + COARSE;
        for (int x = squareX * SQUARE + margin / COARSE * COARSE; x <= (squareX + 1) * SQUARE - margin; x += COARSE) {
            for (int z = squareZ * SQUARE + margin / COARSE * COARSE; z <= (squareZ + 1) * SQUARE - margin; z += COARSE) {
                int highest = Integer.MIN_VALUE;
                int lowest = Integer.MAX_VALUE;
                int i = Math.floorDiv(x - wx, WIDELY);
                int j = Math.floorDiv(z - wz, WIDELY);
                for (int a = i - 1; a <= i + 2; a++) {
                    for (int b = j - 1; b <= j + 2; b++) {
                        highest = Math.max(highest, high[a * wide + b]);
                        if (a >= i && a <= i + 1 && b >= j && b <= j + 1) lowest = Math.min(lowest, low[a * wide + b]);
                    }
                }
                if (lowest == Integer.MAX_VALUE || highest < lowest + LEAST_RISE - 2 || !terrain.water(x, z)) continue;
                int level = terrain.surface(x, z);
                int best = Integer.MIN_VALUE;
                for (int d = 0; d < 8; d++) {
                    int near = (d & 1) == 0 ? 2 : 1;
                    int far = (d & 1) == 0 ? 3 : 2;
                    int middle = terrain.floor(x + near * COARSE * DX[d], z + near * COARSE * DZ[d]) - level;
                    int back = terrain.floor(x + far * COARSE * DX[d], z + far * COARSE * DZ[d]) - level;
                    if (middle < 9 || back < LEAST_RISE - 5) continue;
                    int side = d + 2 & 7;
                    int left = terrain.floor(x + near * COARSE * DX[d] + COARSE * DX[side], z + near * COARSE * DZ[d] + COARSE * DZ[side]) - level;
                    int right = terrain.floor(x + near * COARSE * DX[d] - COARSE * DX[side], z + near * COARSE * DZ[d] - COARSE * DZ[side]) - level;
                    if (Math.min(left, right) < 4) continue;
                    best = Math.max(best, Math.min(back, 50) + Math.min(left, 24) + Math.min(right, 24) - Math.abs(left - right));
                }
                if (best > 0) found.add(new int[]{x, z, level, best});
            }
        }
        found.sort(Comparator.comparingInt((int[] spot) -> -spot[3]).thenComparingInt(spot -> spot[0])
                .thenComparingInt(spot -> spot[1]));
        // Places next to each other lie at the same hill.
        List<int[]> kept = new ArrayList<>();
        for (int[] spot : found) {
            if (kept.size() == TRIES) break;
            if (kept.stream().noneMatch(other -> Math.max(Math.abs(other[0] - spot[0]), Math.abs(other[1] - spot[1]))
                    <= 2 * COARSE)) kept.add(spot);
        }
        return kept;
    }

    /** Whether a formation found at one of some places could reach into a block area. */
    static boolean near(List<int[]> spots, int minX, int minZ, int maxX, int maxZ) {
        return FallSpots.near(spots, SHIFT + MOST_REACH, minX, minZ, maxX, maxZ);
    }

    /** Whether the foot of a formation found at one of some places could lie in a cell. */
    static boolean within(List<int[]> spots, Cell cell) {
        return FallSpots.within(spots, SHIFT, cell);
    }

    /** The formation of a square among its {@link #promising} places, or null when none of them holds one. */
    static Falls find(WatercourseTerrain terrain, List<int[]> spots, int squareX, int squareZ, Clear clear) {
        // First a rough look at every place, and then a close one at the best of them until one holds a formation.
        Ground rough = new LandGrid(terrain, 2 * FINE);
        Ground land = new LandGrid(terrain, FINE);
        List<Site> places = new ArrayList<>();
        for (int[] spot : spots) {
            Site about = best(rough, spot[0], spot[1], spot[2], SHIFT - FINE, 2 * FINE, 0, ANGLES, GOOD - ROUGH);
            if (about != null) places.add(about);
        }
        places.sort(Comparator.comparingDouble((Site site) -> -site.score).thenComparingInt(Site::x).thenComparingInt(Site::z));
        for (Site about : places) {
            int turn = (int) Math.round(about.up / (2 * Math.PI) * ANGLES);
            Site site = best(land, about.x, about.z, about.below, FINE, FINE, turn - 1, 3, GOOD);
            if (site == null) continue;
            WatercourseTheme theme = theme(terrain, site);
            if (theme == null) continue;
            Falls falls = new Falls(land, site, WatercoursePlanner.mix(terrain.seed() ^ SALT, site.x, site.z), theme);
            // Other courses look for it in its own square only.
            boolean within = falls.minX >= squareX * SQUARE && falls.maxX < (squareX + 1) * SQUARE
                    && falls.minZ >= squareZ * SQUARE && falls.maxZ < (squareZ + 1) * SQUARE;
            if (falls.sound && within && clear.of(falls)) return falls;
        }
        return null;
    }

    /** The best slope that starts around a place and faces one of some directions, or null when none scores enough. */
    private static Site best(Ground land, int cx, int cz, int below, int reach, int step, int first, int angles, double least) {
        Site best = null;
        for (int dx = -reach; dx <= reach; dx += step) {
            for (int dz = -reach; dz <= reach; dz += step) {
                int x = cx + dx;
                int z = cz + dz;
                // The foot lies at the shore, or a little way up from it.
                double here = land.height(x, z) - below;
                if (here < -4 || here > 5) continue;
                for (int k = first; k < first + angles; k++) {
                    Site site = judge(land, x, z, 2 * Math.PI * k / ANGLES, below, least);
                    if (site != null && (best == null || site.score > best.score)) best = site;
                }
            }
        }
        return best;
    }

    /** What a slope that starts at a place and rises in one direction is worth, or null when it holds no formation. */
    static Site judge(Ground land, int x, int z, double up, int below, double least) {
        double cos = Math.cos(up);
        double sin = Math.sin(up);
        int rows = LONGEST / FINE + 1;
        // The cheapest tests come first: far too flat or far too steep.
        double middle = land.height(x + cos * 48, z + sin * 48) - below;
        double back = land.height(x + cos * 80, z + sin * 80) - below;
        if (middle < 10 || middle > 52 || back < LEAST_RISE - 2) return null;
        int half = JUDGED / FINE;
        double[][] height = new double[rows][2 * half + 1];
        double[] mean = new double[rows];
        for (int i = 0; i < rows; i++) {
            for (int j = -half; j <= half; j++) {
                double u = i * FINE;
                double v = j * FINE;
                height[i][j + half] = land.height(x + cos * u - sin * v, z + sin * u + cos * v) - below;
                mean[i] += height[i][j + half] / (2 * half + 1);
            }
        }
        Site best = null;
        for (int last = 5; last < rows; last++) {
            double rise = mean[last];
            double slope = rise / (last * FINE);
            if (rise < LEAST_RISE || slope < GENTLEST || slope > STEEPEST) continue;
            rise = Math.min(rise, MOST_RISE);
            double off = 0;
            int fits = 0;
            for (int i = 0; i <= last; i++) {
                for (int j = -half; j <= half; j++) {
                    double over = height[i][j + half] - slope * i * FINE;
                    off += Math.abs(over);
                    if (over < CUT && over > -HELD) fits++;
                }
            }
            int count = (last + 1) * (2 * half + 1);
            double score = 0.42 * rise + 26.0 * fits / count - 1.3 * off / count + 0.05 * last * FINE;
            if (score < least || best != null && score <= best.score) continue;
            int way = way(land, x, z, up, below);
            if (way < 0) return null;
            score -= 0.05 * way;
            if (score < least || best != null && score <= best.score) continue;
            best = new Site(x, z, up, below, (int) rise, slope, way, score);
        }
        return best;
    }

    /** How far the land's own water lies in front of a foot, or a number below zero where it is too far. */
    private static int way(Ground land, int x, int z, double up, int below) {
        int wet = 0;
        for (int r = 0; r <= WAY; r += 4) {
            double px = x - Math.cos(up) * r;
            double pz = z - Math.sin(up) * r;
            int water = land.water(px, pz);
            if (water != Integer.MIN_VALUE && water != below) return -1;
            if (water == below) {
                // Open water, not a single hole in the land.
                if (++wet == 3) return r;
                continue;
            }
            wet = 0;
            if (land.height(px, pz) - below > WAY_DEPTH) return -1;
        }
        return -1;
    }

    /** The theme most of a slope lies in, or null where these falls can't stand. */
    private static WatercourseTheme theme(WatercourseTerrain terrain, Site site) {
        int[] votes = new int[WatercourseTheme.values().length];
        double cos = Math.cos(site.up);
        double sin = Math.sin(site.up);
        double length = site.rise / site.slope;
        for (int i = 0; i <= 4; i++) {
            for (int j = -2; j <= 2; j++) {
                double u = length * i / 4;
                double v = 22.0 * j;
                int x = (int) Math.floor(site.x + cos * u - sin * v);
                int z = (int) Math.floor(site.z + sin * u + cos * v);
                if (terrain.nearVillage(x, z)) return null;
                var biome = terrain.biome(x, (int) (site.below + site.slope * u) + 1, z);
                if (WaterfallBiomes.floating(biome)) return null;
                votes[WatercourseTheme.of(biome).ordinal()] += i == 0 ? 1 : 2;
            }
        }
        WatercourseTheme best = WatercourseTheme.TEMPERATE;
        for (WatercourseTheme theme : WatercourseTheme.values()) {
            if (votes[theme.ordinal()] > votes[best.ordinal()]) best = theme;
        }
        return best;
    }

    // --- the falls themselves ---

    /** Stands for land among the levels of the water. */
    private static final short LAND = Short.MIN_VALUE;
    /** The fewest columns of a pool, and the shortest lip it may run over. */
    private static final int LEAST_POOL = 16;
    private static final int LEAST_LIP = 4;
    /** The least height of a fall between two tiers, and the most. */
    private static final int LEAST_DROP = 3;
    private static final int HIGHEST_DROP = 10;
    /** The fewest pools of a formation that run over a lip: a few large ones make no tiered falls. */
    private static final int LEAST_FALLS = 11;
    /** How far from a lip the bed goes down to its full depth. */
    private static final int LEAST_TIERS = 4;
    /** How much longer a pool gets where it spreads. */
    private static final double SPREAD = 2.3;
    /** How far a pool may stand over the ground behind it, so none shows as a box of water on top of the hill. */
    private static final int BACKED = 2;
    /** Sets the draws of the rocks at the lips apart from those of the pools. */
    private static final long ROCKS = 0x526F636B4C697073L;
    /** The share of a pool's lip that always stays open. */
    private static final double OPEN = 0.74;
    /** The highest fall that a narrow rib may part; on a higher one it would stand like a post. */
    private static final int RIBBED = 2;
    /** One more than the columns a strip of land between two pools may have to be given to the water. */
    private static final int STRIP = 6;
    /** Rocks of fewer columns than this are narrow. */
    private static final int NARROW = 9;
    /** Rock under every pool. */
    private static final int FOOTING = 7;

    /** A pool: where it lies, its size along and across the slope, its tier, and whether it bulges out over those below. */
    private record Pool(double u, double v, double along, double across, int tier, boolean out, long seed) {
        /** How far a place lies outside the pool, below zero within it. */
        double beyond(double pu, double pv, double wavy) {
            double du = (pu - u) / along;
            double dv = (pv - v) / across;
            return (Math.sqrt(du * du + dv * dv) - 1) * Math.min(along, across) + wavy;
        }

        /**
         * The same for the pool with the room it may spread into where no other lies: away from its own round lip, down
         * the slope behind one that is bitten into, and up the slope behind one that bulges out.
         */
        double spread(double pu, double pv, double wavy) {
            double off = pu - u;
            double du = off / (along * (out == off > 0 ? SPREAD : 1.05));
            double dv = (pv - v) / (across * 1.12);
            return (Math.sqrt(du * du + dv * dv) - 1) * Math.min(along, across) + wavy;
        }
    }

    /** Sizes tried between the largest pools of a site and the smallest, and how often each is on average. */
    private static final int SIZES = 24;
    private static final int TRIED = 320;
    /** Half the width of the smallest and of the largest pool there is. */
    private static final double LEAST_SIZE = 3.8;
    private static final double MOST_SIZE = 13;
    private static final long BUILD = 0x5469657242756C64L;

    /**
     * How a formation is built, drawn for each on smooth scales.
     *
     * @param largest  half the width of its largest pools, and {@code smallest} of its smallest
     * @param lean     whether the large ones cover most of the slope, below 1, or the small ones
     * @param middling how far most pools are of a middling size instead
     * @param broad    how much broader than long the pools are at the least
     * @param crowded  how much room there is between two pools
     * @param wide     half the width of the whole
     * @param flare    how much wider it is at its foot than at its top, or narrower where that is negative
     * @param aside    how far it winds to the sides on its way down
     * @param step     how high its tiers are for how steep the slope is, and {@code unlike} how much they differ
     * @param rocky    blocks of lip for each rock on it, and {@code green} how many of those are broad knobs
     */
    private record Build(double largest, double smallest, double lean, double middling, double broad, double crowded, double wide,
                         double flare, double aside, double step, double unlike, double rocky, double green) {
        static Build of(SplittableRandom random, Site site) {
            double steep = Math.clamp((site.slope - GENTLEST) / (STEEPEST - GENTLEST), 0.0, 1.0);
            double largest = 8 + 4.6 * random.nextDouble() + 1.8 * (1 - steep);
            return new Build(largest, LEAST_SIZE + 0.3 + (0.4 * largest - 2.2) * random.nextDouble(), Math.exp(2.6 * random.nextDouble() - 1),
                    Math.max(0, 1.5 * random.nextDouble() - 0.6), 0.9 + 0.35 * random.nextDouble(), 0.78 + 0.1 * random.nextDouble(),
                    43 + 17 * random.nextDouble(), 0.9 * random.nextDouble() - 0.4, 14 * random.nextDouble(), 8.2 + 4.8 * random.nextDouble(),
                    0.12 + 0.5 * random.nextDouble(), 15 + 22 * random.nextDouble(), 0.3 + 0.5 * random.nextDouble());
        }

        /** How much of the slope pools down to a size cover: from 0 at the largest to 1 at the smallest. */
        double share(double t) {
            return (1 - middling) * Math.pow(t, lean) + middling * WatercourseBanks.fade(Math.clamp((t - 0.25) / 0.45, 0.0, 1.0));
        }
    }

    /** A formation: its pools and the land between and around them, worked out once for every column they reach. */
    static final class Falls {
        final Site site;
        final WatercourseTheme theme;
        /** The cell of the brooks' grid whose course this is. */
        final Cell cell;
        final int minX;
        final int minZ;
        final int maxX;
        final int maxZ;
        final List<WaterfallEffects.Impact> impacts;
        /** Whether there is a formation here after all, once its pools were fitted to the land. */
        final boolean sound;
        /** The levels of the tiers, the water at the foot first. */
        final int[] levels;

        private final long seed;
        private final double cos;
        private final double sin;
        private final double length;
        private final int wide;
        private final int deep;
        private final double inward;
        private final Build build;
        private final List<Pool> pools = new ArrayList<>();
        /** The water level of each column, or {@link #LAND}. */
        private final short[] level;
        /** How far each column lies from the water, how high ground has to stand there at least and may at most. */
        private final float[] away;
        private final float[] low;
        private final float[] high;
        /** For water, how far it lies from the next lip and from the land. For land, the level of the nearest water. */
        private final float[] lipward;
        private final float[] shoreward;
        private final short[] beside;
        /** The land as it was, roughly. */
        private final float[] before;
        /** Whether the land has water of its own at a column's reading. */
        private final boolean[] wet;
        private final List<Node> nodes;
        /** The highest rock of a ledge under falling water, and the highest water that runs off one, or {@link #LAND}. */
        private final short[] ledge;
        private final short[] runoff;
        /** The rocks between the pools and at their lips, which go down in steep steps to the water below them. */
        private final boolean[] knob;
        private int falls;

        Falls(Ground land, Site site, long seed, WatercourseTheme theme) {
            this.site = site;
            this.theme = theme;
            this.seed = seed;
            cos = Math.cos(site.up);
            sin = Math.sin(site.up);
            length = site.rise / site.slope;
            cell = WatercoursePlanner.cellAt(site.x, site.z);
            SplittableRandom random = new SplittableRandom(seed);
            double kind = random.nextDouble();
            // Two in five curve into the hill, two in five bulge out of it, and the rest have both.
            inward = kind < 0.4 ? 1 : kind < 0.8 ? 0 : 0.25 + 0.5 * random.nextDouble();
            build = Build.of(new SplittableRandom(seed ^ BUILD), site);
            levels = tiers(random);
            int[] box = box();
            minX = box[0];
            minZ = box[1];
            maxX = box[2];
            maxZ = box[3];
            wide = maxX - minX + 1;
            deep = maxZ - minZ + 1;
            int size = wide * deep;
            level = new short[size];
            away = new float[size];
            low = new float[size];
            high = new float[size];
            lipward = new float[size];
            shoreward = new float[size];
            beside = new short[size];
            before = new float[size];
            wet = new boolean[size];
            ledge = new short[size];
            runoff = new short[size];
            knob = new boolean[size];
            java.util.Arrays.fill(ledge, LAND);
            java.util.Arrays.fill(runoff, LAND);
            for (int c = 0; c < size; c++) {
                int x = minX + c / deep;
                int z = minZ + c % deep;
                before[c] = (float) land.height(x, z);
            }
            strew(land, random);
            draw(land);
            spill();
            boolean basin = settle();
            if (basin) {
                rocks(new SplittableRandom(seed ^ ROCKS));
                basin = settle();
            }
            count();
            sound = basin && tiersUsed() > LEAST_TIERS && falls >= LEAST_FALLS;
            if (sound) {
                measure();
                for (int c = 0; c < size; c++) wet[c] = land.water(minX + c / deep, minZ + c % deep) != Integer.MIN_VALUE;
                ledges();
            }
            impacts = sound ? impacts() : List.of();
            nodes = nodes(land);
        }

        /** The heights the tiers stand at: uneven steps, higher ones where the slope is steep. */
        private int[] tiers(SplittableRandom random) {
            double mean = Math.clamp(site.slope * build.step, 3.8, 9.0);
            IntArrayList found = new IntArrayList();
            int at = site.below;
            found.add(at);
            while (at < site.below + site.rise - 2) {
                at += Math.clamp((int) Math.round(mean * (1 + build.unlike * (2 * random.nextDouble() - 1))), LEAST_DROP, HIGHEST_DROP);
                found.add(at);
            }
            return found.toIntArray();
        }

        private int[] box() {
            int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (double u : new double[]{-FRONT, length + BEHIND}) {
                for (double v : new double[]{-WIDEST, WIDEST}) {
                    double x = site.x + cos * u - sin * v;
                    double z = site.z + sin * u + cos * v;
                    x0 = Math.min(x0, (int) Math.floor(x));
                    z0 = Math.min(z0, (int) Math.floor(z));
                    x1 = Math.max(x1, (int) Math.ceil(x));
                    z1 = Math.max(z1, (int) Math.ceil(z));
                }
            }
            return new int[]{x0 - REACH, z0 - REACH, x1 + REACH, z1 + REACH};
        }

        /** The height of the slope the formation is laid over: the even slope, bent the way the land is. */
        private double slope(Ground land, double u, double v) {
            double even = site.below + site.slope * u;
            return even + 0.75 * Math.clamp(smooth(land, u, v) - even, -12, 16);
        }

        /** The land around a place on the whole. */
        private double smooth(Ground land, double u, double v) {
            double sum = 0;
            for (int i = -1; i <= 1; i++) {
                for (int j = -1; j <= 1; j++) {
                    sum += at(land, u + 7 * i, v + 7 * j) * (i == 0 ? 2 : 1) * (j == 0 ? 2 : 1);
                }
            }
            return sum / 16;
        }

        private double at(Ground land, double u, double v) {
            return land.height(site.x + cos * u - sin * v, site.z + sin * u + cos * v);
        }

        /** The tier whose level is nearest to a height. */
        private int tier(double height) {
            int best = 0;
            for (int k = 1; k < levels.length; k++) {
                if (Math.abs(levels[k] - height) < Math.abs(levels[best] - height)) best = k;
            }
            return best;
        }

        // --- its pools ---

        /**
         * Strews pools over the slope, the large ones first, wherever the land suits them and room is left. Pools of each
         * size stop when they cover the share of the slope that this site gives them, and the small ones fill what is left.
         */
        private void strew(Ground land, SplittableRandom random) {
            double most = 1.7 * (length + BEHIND - 6) * build.wide;
            double covered = 0;
            for (int s = 0; s <= SIZES; s++) {
                double t = (double) s / SIZES;
                double wanted = s == SIZES ? 2 * most : most * build.share(t);
                double about = build.largest + (build.smallest - build.largest) * t;
                // Small pools need more tries to find the gaps between the others.
                for (int i = (int) (TRIED * (0.15 + 1.7 * t * t)); i > 0 && covered < wanted; i--) {
                    double u = -4 + (length + BEHIND - 6) * random.nextDouble();
                    double v = WIDEST * (2 * random.nextDouble() - 1);
                    double broad = build.broad + 0.35 * random.nextDouble();
                    boolean out = random.nextDouble() >= inward;
                    long own = random.nextLong();
                    double middle = build.aside * WatercourseBanks.noise(seed + 9, u / 40, 0.5);
                    // It narrows and widens on its way down, and is ragged at the sides.
                    double reach = build.wide * (1 + build.flare * (0.5 - u / length)) * (0.86 + 0.22 * WatercourseBanks.noise(seed + 1, u / 26, 0.5))
                            - 6 * WatercourseBanks.noise(seed + 2, u / 13, v > middle ? 0.5 : 7.5);
                    if (Math.abs(v - middle) + 0.5 * about > reach) continue;
                    double here = slope(land, u, v);
                    // Where the slope lies gentle there is room for a wider pool, and a steep one holds only narrow ones.
                    double rises = Math.max(0.12, (slope(land, u + 6, v) - slope(land, u - 6, v)) / 12);
                    double size = Math.clamp(about * Math.clamp(Math.sqrt(site.slope / rises), 0.75, 1.3), LEAST_SIZE, MOST_SIZE);
                    double along = size * (0.96 - 0.12 * (broad - 1));
                    double across = size * broad;
                    if (along + u > length + BEHIND || across + Math.abs(v) > WIDEST) continue;
                    Pool pool = new Pool(u, v, along, across, tier(here), out, own);
                    if (!fits(land, pool) || !roomy(pool, build.crowded)) continue;
                    pools.add(pool);
                    covered += Math.PI * along * across;
                }
            }
        }

        /** Whether the land around a pool is neither far too high nor far too low for it. */
        private boolean fits(Ground land, Pool pool) {
            int water = levels[pool.tier];
            for (int k = 0; k < 9; k++) {
                double angle = Math.PI * k / 4;
                double du = k == 8 ? 0 : 0.85 * pool.along * Math.cos(angle);
                double dv = k == 8 ? 0 : 0.85 * pool.across * Math.sin(angle);
                double over = at(land, pool.u + du, pool.v + dv) - water;
                if (over > CUT + 4 * Math.max(0, du / pool.along) || over < -(k < 2 || k == 7 ? BACKED : HELD)) return false;
                int own = land.water(site.x + cos * (pool.u + du) - sin * (pool.v + dv), site.z + sin * (pool.u + du) + cos * (pool.v + dv));
                if (own != Integer.MIN_VALUE && (own != site.below || pool.tier > 1)) return false;
            }
            return true;
        }

        private boolean roomy(Pool pool, double crowded) {
            for (Pool other : pools) {
                double du = (pool.u - other.u) / (pool.along + other.along);
                double dv = (pool.v - other.v) / (pool.across + other.across);
                int apart = Math.abs(pool.tier - other.tier);
                double least = apart == 0 ? crowded + 0.06 : apart == 1 ? crowded - 0.06 : crowded + 0.12;
                if (du * du + dv * dv < least * least) return false;
            }
            return true;
        }

        /** Decides for each column which pool it lies in, if any. */
        private void draw(Ground land) {
            List<Pool> order = new ArrayList<>(pools);
            order.sort(Comparator.comparingInt((Pool pool) -> -pool.tier).thenComparingDouble(Pool::u).thenComparingDouble(Pool::v));
            for (int c = 0; c < level.length; c++) {
                int x = minX + c / deep;
                int z = minZ + c % deep;
                double dx = x + 0.5 - site.x;
                double dz = z + 0.5 - site.z;
                double u = dx * cos + dz * sin;
                double v = dz * cos - dx * sin;
                level[c] = LAND;
                double fine = 0.55 * WatercourseBanks.noise(seed + 10, x / 2.6, z / 2.6);
                Pool owner = null;
                double inside = 0;
                Pool spreads = null;
                double least = 0;
                // The nearest two other pools: where three come together a divide of rock stands between them.
                double first = 99;
                double second = 99;
                Pool one = null;
                Pool two = null;
                for (Pool pool : order) {
                    if (Math.abs(u - pool.u) > SPREAD * pool.along + 3 || Math.abs(v - pool.v) > 1.12 * pool.across + 5) continue;
                    double wavy = fine + 1.1 * WatercourseBanks.noise(pool.seed, x / 5.2, z / 5.2);
                    double beyond = pool.beyond(u, v, wavy);
                    if (beyond < 0 && (owner == null || !owner.out || pool.tier == owner.tier && beyond < inside)) {
                        owner = pool;
                        inside = beyond;
                    }
                    double wider = pool.spread(u, v, wavy);
                    if (wider < least) {
                        spreads = pool;
                        least = wider;
                    }
                    if (beyond < first) {
                        second = first;
                        two = one;
                        first = beyond;
                        one = pool;
                    } else if (beyond < second) {
                        second = beyond;
                        two = pool;
                    }
                }
                double basin = basin(u, v, x, z);
                // The uppermost pools spread back into the hill, but not so far that no room is left for their banks,
                // and neither do the lowest ones run on past the basin.
                double shore = length + BEHIND - 0.0035 * v * v + 2.5 * WatercourseBanks.noise(seed + 11, v / 8, 0.5) + fine;
                if (owner == null && basin >= 0 && u < shore && u > -FRONT + 0.002 * v * v + 2 * fine) owner = spreads;
                if (owner == null) {
                    if (basin < 0) level[c] = (short) site.below;
                    continue;
                }
                if (basin < 0 && owner.tier > 0 && u < 0) owner = null;
                level[c] = (short) (owner == null ? site.below : levels[owner.tier]);
                if (owner == null || one == null || two == null) continue;
                if (divides(owner, one, first, two, second, x, z)) {
                    level[c] = LAND;
                    knob[c] = true;
                }
            }
        }

        /** Whether the rock between two pools beside each other shows at a column of a third, or where two of a tier meet. */
        private boolean divides(Pool owner, Pool one, double first, Pool two, double second, int x, int z) {
            long pair = WatercoursePlanner.mix(seed, (int) (one.seed ^ two.seed), (int) (one.seed + two.seed));
            double thick = 2.6 * ((pair >>> 40) / (double) (1 << 24)) - 0.5;
            if (thick <= 0) return false;
            double rough = 0.5 * WatercourseBanks.noise(seed + 14, x / 2.2, z / 2.2);
            if (one.tier == two.tier) {
                if (one.tier == 0) return false;
                // Two of a tier: a divide along the line where they meet, from the lip back into the hill.
                return owner == one && second < 0 && second - first < thick + rough
                        || owner != one && owner != two && first < thick + rough && second < thick + rough;
            }
            return false;
        }

        /** How far a place lies outside the basin at the foot, below zero within it. */
        private double basin(double u, double v, int x, int z) {
            double half = 0.72 * build.wide * (1 + 0.5 * build.flare) + 7 * WatercourseBanks.noise(seed + 3, v > 0 ? 1.5 : 5.5, 2.5);
            double end = Math.sqrt(Math.max(0, 1 - Math.pow(v / half, 4)));
            if (end <= 0) return 9;
            double wavy = 2.4 * WatercourseBanks.noise(seed + 4, x / 7.0, z / 7.0) + 0.8 * WatercourseBanks.noise(seed + 5, x / 2.8, z / 2.8);
            double front = FRONT * (0.55 + 0.35 * (build.wide - 43) / 17) * end + wavy;
            double back = 5 * end + 1.4 * wavy;
            return u < 0 ? -u - front : u - back;
        }

        /** Takes out pools that are too small or have no way down, until every one runs into another or the basin. */
        private boolean settle() {
            int start = -1;
            // The course begins in the middle of the foot.
            int c0 = index(site.x, site.z);
            for (int r = 0; r < 8 && start < 0; r++) {
                for (int dx = -r; dx <= r && start < 0; dx++) {
                    for (int dz = -r; dz <= r && start < 0; dz++) if (level[c0 + dx * deep + dz] == site.below) start = c0 + dx * deep + dz;
                }
            }
            if (start < 0) return false;
            IntArrayList piece = new IntArrayList();
            for (int go = 0; go < 12; go++) {
                boolean changed = false;
                int[] group = new int[level.length];
                IntArrayList basin = new IntArrayList();
                collect(start, group, 1, basin);
                for (int from = 0; from < level.length; from++) {
                    if (group[from] != 0) continue;
                    piece.clear();
                    int[] edges = collect(from, group, 2, piece);
                    if (level[from] == LAND) {
                        // A narrow rock on a high fall would stand like a post, so the pool above goes on there.
                        if (piece.size() < NARROW) {
                            short upper = Short.MIN_VALUE;
                            short under = Short.MAX_VALUE;
                            for (int i = 0; i < piece.size(); i++) {
                                for (int d = 0; d < 8; d += 2) {
                                    int n = piece.getInt(i) + DX[d] * deep + DZ[d];
                                    if (n < 0 || n >= level.length || level[n] == LAND) continue;
                                    upper = (short) Math.max(upper, level[n]);
                                    under = (short) Math.min(under, level[n]);
                                }
                            }
                            if (upper > under + RIBBED) {
                                for (int i = 0; i < piece.size(); i++) level[piece.getInt(i)] = upper;
                                changed = true;
                                continue;
                            }
                        }
                        // Crumbs of land in open water go, but for rocks at a lip.
                        if (piece.size() > 3 || edges[2] != 1 || go > 0 && piece.size() > 1) continue;
                        for (int i = 0; i < piece.size(); i++) level[piece.getInt(i)] = (short) edges[3];
                        changed = true;
                        continue;
                    }
                    if (level[from] != site.below && piece.size() >= LEAST_POOL && edges[0] >= LEAST_LIP) continue;
                    // A scrap goes to the pool below it, or becomes land.
                    short to = level[from] != site.below && piece.size() < LEAST_POOL && edges[0] >= LEAST_LIP ? (short) edges[1] : LAND;
                    for (int i = 0; i < piece.size(); i++) level[piece.getInt(i)] = to;
                    changed = true;
                }
                if (!changed) break;
            }
            return true;
        }

        /**
         * Gathers a piece of land or of water at one level. Returns how many columns of lower water lie beside it, the
         * level of the last of those, how many different levels lie beside it (two at the most), and one of them.
         */
        private int[] collect(int start, int[] group, int mark, IntArrayList piece) {
            int lower = 0;
            int below = 0;
            int kinds = 0;
            int other = LAND;
            piece.add(start);
            group[start] = mark;
            for (int i = 0; i < piece.size(); i++) {
                int c = piece.getInt(i);
                for (int d = 0; d < 8; d += 2) {
                    int x = c / deep + DX[d];
                    int z = c % deep + DZ[d];
                    if (x < 0 || z < 0 || x >= wide || z >= deep) continue;
                    int n = x * deep + z;
                    if (level[n] == level[start]) {
                        if (group[n] == 0) {
                            group[n] = mark;
                            piece.add(n);
                        }
                        continue;
                    }
                    if (level[n] == LAND) continue;
                    if (level[n] < level[start]) {
                        lower++;
                        below = level[n];
                    }
                    if (kinds == 0 || level[n] != other) kinds = Math.min(2, kinds + 1);
                    other = level[n];
                }
            }
            return new int[]{lower, below, kinds, other};
        }

        /** Gives narrow strips of land between a pool and a lower one to the upper, or they would dam it like a wall. */
        private void spill() {
            short[] drawn = level.clone();
            for (int x = STRIP; x < wide - STRIP; x++) {
                for (int z = STRIP; z < deep - STRIP; z++) {
                    int c = x * deep + z;
                    if (drawn[c] != LAND || knob[c]) continue;
                    for (int d = 0; d < 4; d++) {
                        int step = DX[d] * deep + DZ[d];
                        int one = 1;
                        int two = 1;
                        while (one < STRIP && drawn[c + one * step] == LAND) one++;
                        while (two < STRIP && drawn[c - two * step] == LAND) two++;
                        short a = drawn[c + one * step];
                        short b = drawn[c - two * step];
                        if (a == LAND || b == LAND || a == b || one + two > STRIP) continue;
                        level[c] = (short) Math.max(level[c], Math.max(a, b));
                    }
                }
            }
        }

        /** Sets rocks on the lips: narrow ribs that part the water, and green knobs that stand out over the pool below. */
        private void rocks(SplittableRandom random) {
            IntArrayList lips = new IntArrayList();
            int[] group = new int[level.length];
            IntArrayList open = new IntArrayList();
            open.add(0);
            IntArrayList piece = new IntArrayList();
            for (int c = 0; c < level.length; c++) {
                if (level[c] == LAND || level[c] == site.below) continue;
                if (group[c] == 0) {
                    piece.clear();
                    collect(c, group, open.size(), piece);
                    open.add(0);
                }
                if (lower(c) == LAND) continue;
                lips.add(c);
                open.set(group[c], open.getInt(group[c]) + 1);
            }
            int[] left = open.toIntArray();
            for (int i = 0; i < left.length; i++) left[i] = (int) ((1 - OPEN) * left[i]);
            for (int i = (int) (lips.size() / build.rocky); i > 0; i--) {
                int c = lips.getInt(random.nextInt(lips.size()));
                boolean green = random.nextDouble() < build.green || lower(c) != LAND && level[c] - lower(c) > RIBBED;
                double across = green ? 1.6 + 2.2 * random.nextDouble() : 0.7 + 0.9 * random.nextDouble();
                double along = green ? across * (1.0 + 0.7 * random.nextDouble()) : 1.2 + 1.6 * random.nextDouble();
                long own = random.nextLong();
                if (level[c] == LAND || lower(c) == LAND) continue;
                // A green one stands mostly in the pool below, the further out the higher the fall is.
                if (green) along = Math.clamp(along + 0.22 * (level[c] - lower(c)), 2, 6.5);
                double back = green ? -0.62 * along : 0.3;
                double x = c / deep + cos * back;
                double z = c % deep + sin * back;
                IntArrayList taken = new IntArrayList();
                int lip = 0;
                boolean fits = true;
                int far = (int) Math.ceil(1.7 * along + 1);
                for (int dx = -far; dx <= far && fits; dx++) {
                    for (int dz = -far; dz <= far && fits; dz++) {
                        int n = c + dx * deep + dz;
                        if (n < 0 || n >= level.length) continue;
                        double ox = c / deep + dx - x;
                        double oz = c % deep + dz - z;
                        double part = Math.hypot((ox * cos + oz * sin) / along, (oz * cos - ox * sin) / across);
                        if (part + 0.3 * WatercourseBanks.noise(own, dx / 1.9, dz / 1.9) >= 1 || level[n] == LAND) continue;
                        if (group[n] == group[c]) {
                            if (lower(n) != LAND) lip++;
                        } else if (level[n] > level[c]) {
                            fits = false;
                        }
                        taken.add(n);
                    }
                }
                if (!fits || lip == 0 || lip > left[group[c]]) continue;
                left[group[c]] -= lip;
                for (int k = 0; k < taken.size(); k++) {
                    level[taken.getInt(k)] = LAND;
                    knob[taken.getInt(k)] = true;
                }
            }
        }

        /** The lowest water right beside a column of water that lies under its own, or {@link #LAND}. */
        private short lower(int c) {
            short lowest = LAND;
            for (int d = 0; d < 8; d += 2) {
                short beside = level[c + DX[d] * deep + DZ[d]];
                if (beside != LAND && beside < level[c] && (lowest == LAND || beside < lowest)) lowest = beside;
            }
            return lowest;
        }

        /** The highest water right beside a column that stands over its own, or {@link #LAND}. */
        private short higher(int c) {
            short highest = LAND;
            for (int d = 0; d < 8; d += 2) {
                short beside = level[c + DX[d] * deep + DZ[d]];
                if (beside != LAND && beside > level[c] && beside > highest) highest = beside;
            }
            return highest;
        }

        /**
         * Lets rock stand out under the falling water in many places, at uneven heights. The water breaks on it and
         * falls on one block further out, so no curtain hangs as one smooth pane. Such a ledge is one block deep and
         * has nothing but the fall and the pool in front beside it, so its water always knows one way down.
         */
        private void ledges() {
            for (int c = 0; c < level.length; c++) {
                if (level[c] == LAND) continue;
                int top = higher(c);
                if (top == LAND || lower(c) != LAND) continue;
                int drop = top - level[c];
                int x = minX + c / deep;
                int z = minZ + c % deep;
                double rough = WatercourseBanks.noise(seed + 30, x / 3.4, z / 3.4) + 0.35 * WatercourseBanks.noise(seed + 31, x / 1.7, z / 1.7);
                if (rough < 0.05) continue;
                double share = 0.45 + 0.6 * WatercourseBanks.noise(seed + 32, x / 4.3, z / 4.3) + 0.3 * rough;
                int high = level[c] + (int) Math.round(share * drop);
                if (high < level[c] || high > top - 2) continue;
                boolean clear = true;
                boolean out = false;
                for (int d = 0; d < 8; d += 2) {
                    int n = c + DX[d] * deep + DZ[d];
                    if (level[n] != level[c]) continue;
                    int over = higher(n);
                    // Beside it the same fall comes down, at least as high, or the pool lies open.
                    if (over == LAND) {
                        out = true;
                        clear &= lower(n) == LAND;
                    } else clear &= over > high;
                }
                if (clear && out) ledge[c] = (short) high;
            }
            for (int c = 0; c < level.length; c++) {
                if (level[c] == LAND || higher(c) != LAND) continue;
                for (int d = 0; d < 8; d += 2) {
                    int n = c + DX[d] * deep + DZ[d];
                    if (n >= 0 && n < ledge.length && level[n] == level[c] && ledge[n] != LAND) {
                        runoff[c] = (short) Math.max(runoff[c], ledge[n] + 1);
                    }
                }
            }
        }

        /** Puts the ledges and the rocks that lie in the pools into the columns around a chunk. */
        void apply(Column[][] field, int x0, int z0) {
            for (int x = Math.max(x0, minX); x <= Math.min(x0 + field.length - 1, maxX); x++) {
                for (int z = Math.max(z0, minZ); z <= Math.min(z0 + field[0].length - 1, maxZ); z++) {
                    Column column = field[x - x0][z - z0];
                    int c = index(x, z);
                    if (column.kind() != Kind.WATER || level[c] == LAND || column.level() != level[c]) continue;
                    FallRelief.Face face = ledge[c] != LAND ? FallRelief.Face.ledge(column.bed() + 1, ledge[c], higher(c), level[c])
                            : runoff[c] != LAND ? FallRelief.Face.runoff(runoff[c], level[c]) : rock(c, x, z, column);
                    if (face != null) field[x - x0][z - z0] = column.with(face);
                }
            }
        }

        /** A rock in the calm part of a pool, or null. They lie in groups. */
        private FallRelief.Face rock(int c, int x, int z, Column column) {
            if (lipward[c] < 3 || shoreward[c] < 2 || higher(c) != LAND) return null;
            if (WatercourseBanks.noise(seed + 33, x / 9.0, z / 9.0) < 0.42) return null;
            double heap = WatercourseBanks.noise(seed + 34, x / 2.9, z / 2.9);
            return heap < 0.42 ? null : FallRelief.Face.rock(column.bed() + 1, level[c] + (heap > 0.62 ? 1 : 0), level[c]);
        }

        private int tiersUsed() {
            int used = 0;
            for (int tier : levels) {
                int count = 0;
                for (short own : level) if (own == tier) count++;
                if (count >= 2 * LEAST_POOL) used++;
            }
            return used;
        }

        /** Counts the pools that run over a lip. */
        private void count() {
            int[] group = new int[level.length];
            IntArrayList piece = new IntArrayList();
            for (int c = 0; c < level.length; c++) {
                if (group[c] != 0 || level[c] == LAND) continue;
                piece.clear();
                if (collect(c, group, 1, piece)[0] > 0) falls++;
            }
        }

        // --- the ground around them ---

        /** How high ground may stand over water so far away. */
        private static double rise(double off) {
            return 1.3 + 1.25 * off + 0.035 * off * off;
        }

        /** How far below water the ground so far away from it may lie before it is built up. */
        private static double fall(double off) {
            double out = Math.max(0, off - 1.2);
            return 0.55 * out + 0.05 * out * out;
        }

        private void measure() {
            java.util.Arrays.fill(away, REACH + 1);
            java.util.Arrays.fill(low, -1e6F);
            java.util.Arrays.fill(high, 1e6F);
            java.util.Arrays.fill(beside, (short) site.below);
            for (int tier : levels) {
                float[] off = distances((short) tier);
                if (off == null) continue;
                for (int c = 0; c < level.length; c++) {
                    if (level[c] != LAND || off[c] > REACH) continue;
                    double jag = 1 + 0.3 * WatercourseBanks.noise(seed + 20, (minX + c / deep) / 5.0, (minZ + c % deep) / 5.0);
                    double from = off[c] - 0.6;
                    low[c] = Math.max(low[c], (float) (tier - (knob[c] ? 2.1 * Math.max(0, from * jag - 0.7) : fall(from * jag))));
                    high[c] = Math.min(high[c], (float) (tier + rise(from * jag)));
                    if (off[c] < away[c]) {
                        away[c] = off[c];
                        beside[c] = (short) tier;
                    }
                }
            }
            boolean[] shore = new boolean[level.length];
            boolean[] lip = new boolean[level.length];
            for (int c = 0; c < level.length; c++) {
                if (level[c] == LAND) {
                    shore[c] = true;
                    continue;
                }
                for (int d = 0; d < 8; d += 2) {
                    int n = c + DX[d] * deep + DZ[d];
                    if (level[n] != LAND && level[n] < level[c]) lip[c] = true;
                }
            }
            System.arraycopy(distances(shore), 0, shoreward, 0, shore.length);
            System.arraycopy(distances(lip), 0, lipward, 0, lip.length);
        }

        private float[] distances(short tier) {
            boolean[] in = new boolean[level.length];
            boolean any = false;
            for (int c = 0; c < in.length; c++) any |= in[c] = level[c] == tier;
            return any ? distances(in) : null;
        }

        /** How far each column lies from the nearest one of some, up to a little beyond {@link #REACH}. */
        private float[] distances(boolean[] in) {
            return Distances.to(wide, deep, REACH + 2, c -> in[c]);
        }

        // --- the course it belongs to ---

        /** The course from the foot out into the water in front. */
        private List<Node> nodes(Ground land) {
            int steps = Math.max(8, Math.ceilDiv(site.way + 2 * FINE, FINE));
            List<Node> nodes = new ArrayList<>();
            for (int i = 0; i <= steps; i++) {
                int x = (int) Math.round(site.x - cos * i * FINE);
                int z = (int) Math.round(site.z - sin * i * FINE);
                nodes.add(new Node(x, z, (int) Math.floor(land.height(x, z)), site.below));
            }
            return List.copyOf(nodes);
        }

        List<Node> nodes() {
            return nodes;
        }

        /** Gives the stream that leaves the basin a width that suits so much water. */
        void outflow(float[] half, int[] depth) {
            for (int i = 0; i < half.length; i++) {
                half[i] = 6.5F;
                depth[i] = 3;
            }
        }

        /** Where the falling water lands, every few blocks along the lips. */
        private List<WaterfallEffects.Impact> impacts() {
            List<WaterfallEffects.Impact> found = new ArrayList<>();
            for (int c = 0; c < level.length; c++) {
                if (level[c] == LAND) continue;
                for (int d = 0; d < 8; d += 2) {
                    int n = c + DX[d] * deep + DZ[d];
                    if (level[n] == LAND || level[n] <= level[c]) continue;
                    BlockPos base = new BlockPos(minX + c / deep, level[c] + 1, minZ + c % deep);
                    if (found.stream().anyMatch(other -> other.base().distSqr(base) < 121)) break;
                    found.add(new WaterfallEffects.Impact(base, 7, Math.clamp(level[n] - level[c], 3, 192),
                            Direction.getNearest(-DX[d], 0, -DZ[d], Direction.NORTH)));
                    break;
                }
            }
            return List.copyOf(found);
        }

        // --- what others ask ---

        private boolean inside(int x, int z) {
            return x >= minX && z >= minZ && x <= maxX && z <= maxZ;
        }

        private int index(int x, int z) {
            return (x - minX) * deep + z - minZ;
        }

        /** How far a place lies from the water of this formation: exactly close by, and roughly further off. */
        double from(int x, int z) {
            int nx = Math.clamp(x, minX, maxX);
            int nz = Math.clamp(z, minZ, maxZ);
            int c = index(nx, nz);
            return Math.hypot(x - nx, z - nz) + (level[c] == LAND ? away[c] : 0);
        }

        /** Whether any of the water, banks included, lies in a block area. */
        boolean covers(int x0, int z0, int x1, int z1) {
            for (int x = Math.max(x0, minX); x <= Math.min(x1, maxX); x++) {
                for (int z = Math.max(z0, minZ); z <= Math.min(z1, maxZ); z++) if (from(x, z) <= REACH) return true;
            }
            return false;
        }

        /** The water level at a column, or the lowest number on land. */
        int water(int x, int z) {
            return inside(x, z) && level[index(x, z)] != LAND ? level[index(x, z)] : Integer.MIN_VALUE;
        }

        /** The level of the water at a column, or of the nearest where it is land. */
        int beside(int x, int z) {
            int c = index(x, z);
            return level[c] == LAND ? beside[c] : level[c];
        }

        /** The nearest water of a column: this formation's, or the stream's that leaves it. */
        WatercourseShape.Probe nearest(WatercourseShape.Probe stream, int x, int z) {
            if (!inside(x, z)) return stream;
            int c = index(x, z);
            double inside = level[c] == LAND ? away[c] - 0.6 : 0.4 - shoreward[c];
            if (inside > REACH || stream != null && stream.inside() <= inside) return stream;
            return new WatercourseShape.Probe(0, inside, true);
        }

        /** How strongly the theme's rock shows at a column, from 1 among the pools down to 0 some way off. */
        double near(int x, int z) {
            if (!inside(x, z)) return 0;
            int c = index(x, z);
            if (level[c] != LAND) return 1;
            return Math.clamp(1 - (away[c] - 2) / 9.0, 0.0, 1.0);
        }

        // --- its columns ---

        /** What this formation makes of a column that it is nearest to. */
        Column column(WatercourseTerrain terrain, int x, int z, WatercourseTheme theme, long course) {
            int c = index(x, z);
            if (level[c] == LAND) return land(c, x, z, theme, course);
            int water = level[c];
            if (water == site.below && wet[c]) {
                int surface = terrain.surface(x, z);
                int floor = terrain.floor(x, z);
                if (surface > floor && surface == water) {
                    // The land's own water in front stays as it is, but where falls wash it out.
                    if (lipward[c] > 3 && floor < water - 1) {
                        return new Column(Kind.OUTLET, water, water - 1, 0, 0, water, water, 0, Integer.MIN_VALUE, 0, 0, theme, true, course);
                    }
                    return Column.water(water, Math.min(floor, water - depth(c, x, z)), theme, true, course);
                }
            }
            return Column.water(water, water - depth(c, x, z), theme, true, course);
        }

        /** Shallow at the lip and the shore, deeper in the middle of a pool and where water falls into it. */
        private int depth(int c, int x, int z) {
            double soft = WatercourseFloor.soft(seed + 27, x, z);
            double shore = 1.0 + 0.7 * shoreward[c];
            double lip = level[c] == site.below ? 9 : 1.0 + 0.75 * lipward[c];
            double most = (level[c] == site.below ? 3.6 : 2.7) + 0.8 * soft;
            return Math.max(1, (int) Math.floor(Math.min(most, Math.min(shore, lip))));
        }

        private Column land(int c, int x, int z, WatercourseTheme theme, long course) {
            double excess = away[c] - 0.6;
            // A divide stands a little over the water it holds, with soil on it where it is broad enough.
            double mound = 0.7 + 0.9 * WatercourseBanks.noise(seed + 21, x / 3.4, z / 3.4);
            double least = low[c] + (away[c] < 3 ? Math.clamp(mound, 0, knob[c] ? 1 : 2) : 0);
            double most = knob[c] ? Math.min(Math.max(high[c], least), least + 1.4) : Math.max(high[c], least);
            return Column.bank(beside[c], excess, WatercourseBanks.ease(excess, REACH), Math.max(beside[c], least), least, 0, theme, course)
                    .between(least, most);
        }

        /** The rock that has to stand under a column of a pool, so none of it lies over thin air, or null. */
        int[] footing(int x, int z, Column column) {
            if (column.kind() != Kind.WATER || column.level() == site.below || water(x, z) != column.level()) return null;
            int c = index(x, z);
            int from = column.bed() - 1;
            int to = Math.min(from - FOOTING, (int) before[c] - 5);
            for (int d = 0; d < 8; d++) {
                int n = c + DX[d] * deep + DZ[d];
                if (level[n] != LAND) to = Math.min(to, level[n] - 3);
            }
            return new int[]{to, from};
        }

        /** Whether another planner found the same formation, for the debug command. */
        static boolean same(Falls a, Falls b) {
            if (a == null || b == null) return a == b;
            return a.site.equals(b.site) && java.util.Arrays.equals(a.level, b.level) && java.util.Arrays.equals(a.low, b.low)
                    && java.util.Arrays.equals(a.high, b.high) && java.util.Arrays.equals(a.ledge, b.ledge) && a.impacts.equals(b.impacts) && a.nodes.equals(b.nodes);
        }

        String describe() {
            int area = 0;
            for (short own : level) if (own != LAND) area++;
            return String.format(Locale.ROOT, "Tiered falls at %d %d %d: %s, %s, %d down in %d tiers, %d pools, %d blocks of water, score %.1f",
                    site.x, site.below, site.z, theme.name().toLowerCase(Locale.ROOT),
                    inward == 1 ? "curving into the hill" : inward == 0 ? "bulging outward" : "both ways",
                    levels[levels.length - 1] - site.below, levels.length - 1, falls, area, site.score);
        }

        /** Where to stand to see the falls from the air in front of them, as arguments for a teleport command. */
        String view() {
            double back = 34 + 0.35 * site.rise;
            double x = site.x - cos * back;
            double z = site.z - sin * back;
            double yaw = Math.toDegrees(Math.atan2(-cos, sin));
            return String.format(Locale.ROOT, "%.0f %.0f %.0f %.0f 14", x, site.below + 0.85 * site.rise + 6, z, yaw);
        }

        /** The pools' levels and the shaped land, for a look at the plan outside the game. */
        short[] levelsByColumn() {
            return level;
        }
    }
}
