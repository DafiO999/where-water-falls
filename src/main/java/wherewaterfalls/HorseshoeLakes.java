package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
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
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Finds the few places in the land that ask for a great horseshoe fall, and shapes one there: high ground in a bowl or
 * a steep bend around low water. A broad shallow lake lies on the high ground and pours over a long curved lip into a
 * round basin, which runs out into the water in front, through a gorge where land lies between the two.
 *
 * <p>Nothing about it is a set form. The lip follows the contour of the bowl it is found in, the lake spreads as far
 * as the ground behind the lip lies level enough, and where the land drops away or rises too high there is no water,
 * so some of these falls close three quarters of a circle and others are cut in two by a hill. Bites, prows, wooded
 * islands, hollows behind the curtain and fallen rock are drawn for each from its own seed.
 *
 * <p>The world is divided into squares that hold one of them at most. The search reads only the terrain noise and the
 * rivers, so a brook that comes near can give way to a fall, or flow into its lake, and never the other way round.
 */
final class HorseshoeLakes {
    /** Size of the squares that hold one great fall at most, and how far its middle stays from their edges. */
    static final int SQUARE = 1024;
    private static final int MARGIN = 128;
    private static final long SALT = 0x486F72736573686FL;
    /** Spacing of the first look at the land, and of the readings everything after it goes by. */
    private static final int COARSE = 32;
    private static final int FINE = 8;
    /** Places looked at closely in a square, at the most. */
    private static final int TRIES = 5;
    private static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] DZ = {0, 1, 1, 1, 0, -1, -1, -1};

    /** How high the falls are. */
    private static final int LEAST_DROP = 12;
    private static final int MOST_DROP = 34;
    /** Radii of the basin that are tried. */
    private static final int[] RADII = {15, 20, 26};
    /** Directions the land around a place is read in. */
    private static final int RAYS = 48;
    /** How far the lip may lie from the basin's plain circle, as shares of its radius, to follow the land. */
    private static final double NEAREST = 0.72;
    private static final double FURTHEST = 1.4;
    /** How far below the lake the ground under it may lie, and how far above it. */
    private static final double UNDER = 1.6;
    private static final double OVER = 7;
    /** The widest a lake is taken to be when a place is judged, and the least that counts as one. */
    private static final int WIDEST = 34;
    /** How wide lakes may get behind the lip, the widest first; the next is tried where there is no room for one. */
    private static final int[] SOURCES = {110, 88, 68, 50, WIDEST};
    /** The same as {@link #UNDER} and {@link #OVER} for lakes wider than the land was judged for. */
    private static final double HELD = 6;
    private static final double CUT = 10;
    /** Dips and rises of the land a wide lake runs on over: how long they are, how deep and how high, at the most. */
    private static final int HOP = 14;
    private static final double DIP = 10;
    private static final double HUMP = 15;
    /** How far a wide lake stays from the land's own water. */
    private static final int BESIDE = 18;
    private static final int LEAST_WIDE = 8;
    /** The least of the circle the lip takes, in degrees, in all and in one piece. */
    private static final double LEAST_ARC = 150;
    private static final double LEAST_PIECE = 100;
    /** How far from the basin the water in front may lie, and how high the land between may stand above it. */
    private static final int GORGE = 72;
    private static final int GORGE_DEPTH = 14;
    /** The least a place has to score. */
    private static final double GOOD = 26;
    /** How much worse a place may score when it is only read roughly. */
    private static final double ROUGH = 3;
    /** How far any of this reaches from the middle, without its banks: as a place is judged, and at the most. */
    private static final int REACH = (int) (26 * FURTHEST) + 8 + WIDEST;
    private static final int FULL_REACH = REACH - WIDEST + SOURCES[0];

    private HorseshoeLakes() {}

    /** Tells whether nothing that ranks above these falls comes within some blocks of a place. */
    interface Clear {
        boolean of(int x, int z, int reach);
    }

    /** A place for a fall: its middle, radius, the two water levels, the way out, and how good it is. */
    record Site(int x, int z, int radius, int above, int below, double out, int way, double score) {}

    /** How far a fall may lie from the place it was looked for at. */
    private static final int SHIFT = 16;
    /** The furthest any part of a fall may lie from its middle, banks and all. */
    private static final int MOST_REACH = FULL_REACH + 6 + WatercourseShape.BANK;

    /**
     * The places of a square that look right from a few widely spaced readings of the land, each with the level of
     * its water. Most squares have none, and only where something comes near one is the land read closely.
     */
    static List<int[]> promising(WatercourseTerrain terrain, int squareX, int squareZ) {
        LandGrid land = new LandGrid(terrain, COARSE);
        return spots(terrain, squareX, squareZ).stream()
                .filter(spot -> best(land, spot, COARSE / 2, GOOD - ROUGH) != null).toList();
    }

    /** Whether a fall found at one of some places could reach into a block area. */
    static boolean near(List<int[]> spots, int minX, int minZ, int maxX, int maxZ) {
        return FallSpots.near(spots, SHIFT + MOST_REACH, minX, minZ, maxX, maxZ);
    }

    /** Whether the middle of a fall found at one of some places could lie in a cell. */
    static boolean within(List<int[]> spots, Cell cell) {
        return FallSpots.within(spots, SHIFT, cell);
    }

    /** The great fall of a square among its {@link #promising} places, or null when none of them holds one. */
    static Lake find(WatercourseTerrain terrain, List<int[]> spots, int squareX, int squareZ, Clear clear) {
        LandGrid land = new LandGrid(terrain, FINE);
        List<Site> sites = new ArrayList<>();
        for (int[] spot : spots) {
            Site best = best(land, spot, FINE, GOOD);
            if (best != null) sites.add(best);
        }
        sites.sort(Comparator.comparingDouble((Site site) -> -site.score).thenComparingInt(Site::x)
                .thenComparingInt(Site::z));
        for (Site site : sites) {
            if (!suits(terrain, land, site) || !clear.of(site.x, site.z, REACH)) continue;
            // So much water comes from a large lake, wherever the land and the rivers leave room for it.
            for (int widest : SOURCES) {
                Lake lake = new Lake(land, site, WatercoursePlanner.mix(terrain.seed() ^ SALT, site.x, site.z), widest);
                // Other courses look for it in its own square only.
                boolean within = lake.minX >= squareX * SQUARE && lake.maxX < (squareX + 1) * SQUARE
                        && lake.minZ >= squareZ * SQUARE && lake.maxZ < (squareZ + 1) * SQUARE;
                int reach = site.x - lake.minX - 6 - WatercourseShape.BANK;
                if (lake.sound && within && reach <= FULL_REACH && (reach <= REACH || clear.of(site.x, site.z, reach))) return lake;
            }
        }
        return null;
    }

    /** The best fall that scores enough around a place, or null. */
    private static Site best(LandGrid land, int[] spot, int step, double least) {
        Site best = null;
        for (int dx = -SHIFT; dx <= SHIFT; dx += step) {
            for (int dz = -SHIFT; dz <= SHIFT; dz += step) {
                for (int radius : RADII) {
                    Site site = judge(land, spot[0] + dx, spot[1] + dz, radius, spot[2], least);
                    if (site != null && (best == null || site.score > best.score)) best = site;
                }
            }
        }
        return best;
    }

    /** Whether low ground or water and ground high enough for a fall lie around a place, from the fewest readings. */
    private static boolean mixed(WatercourseTerrain terrain, int x, int z) {
        int wide = 2 * COARSE;
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int a = Math.ceilDiv(x - 3 * COARSE, wide) * wide; a <= x + 3 * COARSE; a += wide) {
            for (int b = Math.ceilDiv(z - 3 * COARSE, wide) * wide; b <= z + 3 * COARSE; b += wide) {
                int floor = terrain.floor(a, b);
                high = Math.max(high, floor);
                low = Math.min(low, floor < terrain.seaLevel() + 4 ? Math.max(floor, terrain.seaLevel() - 1)
                        : terrain.water(a, b) ? terrain.surface(a, b) : Integer.MAX_VALUE);
            }
        }
        return low != Integer.MAX_VALUE && high >= low + LEAST_DROP - 4;
    }

    /** The places of a square where high ground stands around low water, best first, each with the water's level. */
    private static List<int[]> spots(WatercourseTerrain terrain, int squareX, int squareZ) {
        int inner = (SQUARE - 2 * MARGIN) / COARSE + 1;
        int size = inner + 4;
        int x0 = squareX * SQUARE + MARGIN - 2 * COARSE;
        int z0 = squareZ * SQUARE + MARGIN - 2 * COARSE;
        int[] floor = new int[size * size];
        int[] water = new int[size * size];
        boolean[] read = new boolean[size * size];
        List<int[]> found = new ArrayList<>();
        for (int i = 2; i < size - 2; i++) {
            for (int j = 2; j < size - 2; j++) {
                if (!mixed(terrain, x0 + i * COARSE, z0 + j * COARSE)) continue;
                for (int a = i - 2; a <= i + 2; a++) {
                    for (int b = j - 2; b <= j + 2; b++) {
                        int c = a * size + b;
                        if (read[c]) continue;
                        read[c] = true;
                        int x = x0 + a * COARSE;
                        int z = z0 + b * COARSE;
                        floor[c] = terrain.floor(x, z);
                        water[c] = terrain.water(x, z) ? terrain.surface(x, z) : Integer.MIN_VALUE;
                    }
                }
                int best = Integer.MIN_VALUE;
                int level = 0;
                for (int d = 0; d < 8; d++) {
                    int low = Integer.MIN_VALUE;
                    for (int[] at : new int[][]{{0, 0}, {DX[d], DZ[d]}, {DX[d + 1 & 7], DZ[d + 1 & 7]},
                            {DX[d + 7 & 7], DZ[d + 7 & 7]}, {2 * DX[d], 2 * DZ[d]}}) {
                        low = Math.max(low, water[(i + at[0]) * size + j + at[1]]);
                    }
                    if (low == Integer.MIN_VALUE) continue;
                    int[] back = new int[5];
                    for (int k = 0; k < 5; k++) {
                        int b = d + 2 + k & 7;
                        back[k] = Math.min(MOST_DROP, floor[(i + DX[b]) * size + j + DZ[b]] - low);
                    }
                    java.util.Arrays.sort(back);
                    // One side may already lie lower; the rest has to stand around the place.
                    int rise = back[1] + back[2] + back[3];
                    if (back[2] >= LEAST_DROP && rise > best) {
                        best = rise;
                        level = low;
                    }
                }
                if (best > 0) found.add(new int[]{x0 + i * COARSE, z0 + j * COARSE, level, best});
            }
        }
        found.sort(Comparator.comparingInt((int[] spot) -> -spot[3]).thenComparingInt(spot -> spot[0])
                .thenComparingInt(spot -> spot[1]));
        // Places next to each other are the same bowl.
        List<int[]> kept = new ArrayList<>();
        for (int[] spot : found) {
            if (kept.size() == TRIES) break;
            if (kept.stream().noneMatch(other -> Math.max(Math.abs(other[0] - spot[0]), Math.abs(other[1] - spot[1]))
                    <= COARSE)) kept.add(spot);
        }
        return kept;
    }

    /** The best fall of one radius around a middle, or null when the land there doesn't hold one. */
    private static Site judge(LandGrid land, int x, int z, int radius, int below, double least) {
        int samples = (int) ((radius * FURTHEST + WIDEST) / 4) + 1;
        double[][] height = new double[RAYS][samples];
        double highest = 0;
        for (int k = 0; k < RAYS; k++) {
            double cos = Math.cos(2 * Math.PI * k / RAYS);
            double sin = Math.sin(2 * Math.PI * k / RAYS);
            for (int s = 0; s < samples; s++) {
                height[k][s] = land.height(x + 0.5 + cos * 4 * s, z + 0.5 + sin * 4 * s);
                highest = Math.max(highest, height[k][s]);
            }
        }
        if (highest < below + LEAST_DROP) return null;
        int first = (int) Math.ceil(radius * NEAREST / 4);
        int last = (int) (radius * FURTHEST / 4);
        Site best = null;
        double[] wide = new double[RAYS];
        for (int above = below + LEAST_DROP; above <= below + MOST_DROP; above += 2) {
            double dug = 0;
            int count = 0;
            for (int k = 0; k < RAYS; k++) {
                int lip = first;
                while (lip <= last && height[k][lip] < above - 1) lip++;
                wide[k] = 0;
                if (lip > last) continue;
                if (lip == first) lip = Math.max(lip, radius / 4);
                int s = lip;
                double over = 0;
                while (s < samples && 4 * (s - lip) < WIDEST && height[k][s] >= above - UNDER
                        && height[k][s] <= above + OVER) {
                    over += Math.max(0, height[k][s] - above);
                    s++;
                }
                wide[k] = 4 * (s - lip);
                if (wide[k] < LEAST_WIDE) {
                    wide[k] = 0;
                    continue;
                }
                dug += over / (s - lip);
                count++;
            }
            double arc = 360.0 * count / RAYS;
            if (arc < LEAST_ARC || 360.0 * longest(wide) / RAYS < LEAST_PIECE) continue;
            double broad = java.util.Arrays.stream(wide).sum() / count;
            double score = Math.min(arc, 240) / 12 + 0.45 * Math.min(above - below, 28) + 0.35 * Math.min(broad, 24)
                    - 1.6 * dug / count + (radius - 15) * 0.25
                    // A great fall is broad; a narrow deep one is a shaft.
                    - 0.4 * Math.max(0, above - below - 1.4 * radius);
            if (score < least || best != null && score <= best.score) continue;
            double[] way = way(land, x, z, radius, below, wide);
            if (way == null) continue;
            score -= way[2];
            if (score < least || best != null && score <= best.score) continue;
            best = new Site(x, z, radius, above, below, way[0], (int) way[1], score);
        }
        return best;
    }

    /** The longest row of rays with water, around the circle. */
    private static int longest(double[] wide) {
        int longest = 0;
        int run = 0;
        for (int k = 0; k < 2 * wide.length; k++) {
            run = wide[k % wide.length] > 0 ? run + 1 : 0;
            longest = Math.max(longest, Math.min(run, wide.length));
        }
        return longest;
    }

    /** Rays between the way out and the nearest water above. */
    private static final int APART = 4;

    /** The easiest way out of the basin to the water in front: its angle, its length and what it costs, or null. */
    private static double[] way(LandGrid land, int x, int z, int radius, int below, double[] wide) {
        double[] best = null;
        for (int k = 0; k < RAYS; k++) {
            boolean free = true;
            for (int d = -APART; d <= APART && free; d++) free = wide[Math.floorMod(k + d, RAYS)] == 0;
            if (!free) continue;
            double angle = 2 * Math.PI * k / RAYS;
            double cos = Math.cos(angle);
            double sin = Math.sin(angle);
            double cost = 0;
            int wet = 0;
            for (int r = radius - 4; r <= radius + GORGE; r += 4) {
                int water = land.water(x + cos * r, z + sin * r);
                if (water != Integer.MIN_VALUE && water != below) break;
                if (water == below) {
                    // Open water, not a single hole in the land.
                    if (++wet < 3) continue;
                    double turned = cost + 0.03 * r;
                    if (best == null || turned < best[2]) best = new double[]{angle, r, turned};
                    break;
                }
                wet = 0;
                double high = land.height(x + cos * r, z + sin * r) - below;
                if (high > GORGE_DEPTH) break;
                cost += 0.05 + 0.04 * Math.max(0, high - 2);
            }
        }
        return best;
    }

    /** Whether a place lies in wet country without frost, clear of villages and of water at other heights. */
    private static boolean suits(WatercourseTerrain terrain, LandGrid land, Site site) {
        for (int k = 0; k < 16; k++) {
            double angle = Math.PI * k / 8;
            for (int r : new int[]{0, site.radius, site.radius + 24}) {
                int x = (int) Math.floor(site.x + Math.cos(angle) * r);
                int z = (int) Math.floor(site.z + Math.sin(angle) * r);
                if (terrain.nearVillage(x, z)) return false;
                var biome = terrain.biome(x, site.above, z);
                if (WaterfallBiomes.floating(biome) || WaterfallBiomes.glacier(biome) || !biome.value().hasPrecipitation()
                        || biome.value().coldEnoughToSnow(new BlockPos(x, site.above + 1, z), terrain.seaLevel())) {
                    return false;
                }
            }
        }
        int reach = (int) (site.radius * FURTHEST) + WIDEST + FINE;
        for (int dx = -reach; dx <= reach; dx += FINE) {
            for (int dz = -reach; dz <= reach; dz += FINE) {
                if (dx * dx + dz * dz > reach * reach) continue;
                int water = land.water(site.x + dx, site.z + dz);
                if (water != Integer.MIN_VALUE && water != site.below) return false;
            }
        }
        return true;
    }

    // --- the fall itself ---

    static final byte LAND = 0;
    static final byte UPPER = 1;
    static final byte LOWER = 2;
    /** Directions the lip and the lake are drawn in. */
    private static final int BINS = 180;
    /** The furthest distances between the waters and the land are worked out. */
    private static final int FAR = 40;
    /** How far from the falls the basin is always dug out, even where the land has water of its own. */
    private static final int PLUNGE = 7;
    /** How far from the lip rock may stand in either water, beyond what the relief of the falls changes. */
    private static final int CLEAR_OF_LIP = 6;
    /** How deep the basin is on the whole, and at most along the falls. */
    private static final int LEVEL = 5;
    private static final int WASHED = 7;
    /** The highest a hollow behind the falls opens above the basin. */
    private static final int HOLLOW = 5;
    /** The height of solid rock under the upper lake. */
    private static final int FOOTING = 9;
    /** The key of the relief among those of the course's own falls. */
    private static final int RELIEF = -1;

    /** Sets the islands' draws apart from all others, so they change nothing else about a fall. */
    private static final long ISLANDS = 0x49736C616E647332L;
    /** The fewest columns of an island that stands out among the others, and of any. */
    private static final int LARGE = 90;
    private static final int SMALL = 24;
    /** The least open water between an island and other land, the lip and the foot of the falls. */
    private static final double CHANNEL = 3.6;
    private static final double LIPWARD = 4.2;
    private static final double FOOT_OF_FALLS = 6.5;
    /** How far an island stays from where the water leaves the basin, beyond what a wider outflow needs. */
    private static final double MOUTH = 7;
    /** What {@link Column#ease} is for the ground of an island, whose height is exactly {@link Column#stand}. */
    static final double ISLAND = 2;

    /** Where an island lies. */
    private enum Place { LAKE, LIP, BASIN }

    /** An island: its middle, the direction it is longest in, half its length and breadth, and its height. */
    private record Island(Place place, double x, double z, double cos, double sin, double along, double across, double high,
                          long seed) {
        /** Whether it would cover a column if nothing were in its way. */
        boolean covers(int cx, int cz) {
            double dx = cx + 0.5 - x;
            double dz = cz + 0.5 - z;
            if (Math.hypot(dx, dz) > 1.6 * along) return false;
            double part = Math.hypot((dx * cos + dz * sin) / along, (dz * cos - dx * sin) / across);
            double coast = Math.max(3.5, 1.1 * across);
            return part + 0.36 * WatercourseBanks.noise(seed, cx / coast, cz / coast) + 0.1 * WatercourseBanks.noise(seed + 5, cx / 2.8, cz / 2.8) < 1;
        }
    }

    /** Whether a column is the ground of an island in one of these falls. */
    static boolean island(Column column) {
        return column.kind() == Kind.BANK && column.ease() == ISLAND;
    }

    /** The highest block of an island's column. */
    static int top(Column column) {
        return (int) Math.floor(column.stand() + 0.5);
    }

    /** What an island is covered with: the soil the land has there, or grass where that is the bed of other water. */
    static BlockState soil(BlockState surface) {
        return Waterscape.isSoil(surface) && !surface.is(Blocks.DIRT) ? surface
                : Blocks.GRASS_BLOCK.defaultBlockState();
    }

    /** A great fall: its upper lake, its lip and its basin, worked out once for every column they reach. */
    static final class Lake {
        final Site site;
        /** The water levels above and below the falls. */
        final int above;
        final int below;
        /** The cell of the brooks' grid whose course this is. */
        final Cell cell;
        final int minX;
        final int minZ;
        final int maxX;
        final int maxZ;
        final List<WaterfallEffects.Impact> impacts;
        /** Columns of the upper lake, columns of the lip, and how much of the circle the lip takes, in degrees. */
        final int area;
        final int lip;
        final int arc;
        /** Whether there is a fall here after all, once the lake was fitted to the land. */
        final boolean sound;
        /** The outline of a ring fall, or null for one that follows the land; see {@link RingFalls}. */
        final RingFalls.Form form;
        /** Columns of an island in the basin that has a smaller ring fall of its own, with its water. */
        private final boolean[] crown;

        private final long seed;
        private final int width;
        private final int length;
        private final double[] edge = new double[BINS];
        private final double[] wide = new double[BINS];
        private final byte[] kind;
        /** For each column of an island, its number among them counted from 1, and 0 for all others. */
        private final byte[] isle;
        private final List<Island> islands = new ArrayList<>();
        private final float[] toUpper;
        private final float[] toLower;
        private final float[] toLand;
        /** Land nearer to the basin than to the lake that higher ground cuts off from it. */
        private final boolean[] pocket;
        /** Parts of the lip with a hollow behind them: from, to and how deep. */
        private final double[][] hollows;
        /** Whether the land has water of its own around each reading. */
        private final boolean[] wet;
        private final int wetWide;
        private final int deep;
        /** Heights of the ground and its water in columns that may have some, read once. */
        private final ConcurrentHashMap<Long, long[]> read = new ConcurrentHashMap<>();
        private final List<Node> nodes;

        private Lake(LandGrid land, Site site, long seed, int widest) {
            this(land, site, seed, widest, null);
        }

        Lake(LandGrid land, Site site, long seed, int widest, RingFalls.Form form) {
            this.form = form;
            this.site = site;
            this.seed = seed;
            above = site.above;
            below = site.below;
            cell = WatercoursePlanner.cellAt(site.x, site.z);
            SplittableRandom random = new SplittableRandom(seed);
            deep = 6 + (above - below) / 6 + random.nextInt(3);
            if (form == null) line(land, random, widest);
            else form.line(land, random, edge, wide);
            double furthest = 0;
            for (int k = 0; k < BINS; k++) furthest = Math.max(furthest, edge[k] + wide[k]);
            int reach = (int) Math.ceil(furthest) + 6 + WatercourseShape.BANK;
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
            crown = new boolean[width * length];
            if (form != null && form.heart != null) form.heart.draw(kind, crown, minX, minZ, length);
            // Whether a place holds a fall is up to the land, not to the islands in its water.
            int[] open = count();
            settle(new SplittableRandom(seed ^ ISLANDS));
            toUpper = distances(UPPER);
            toLower = distances(LOWER);
            toLand = distances(LAND);
            pocket = pockets();
            hollows = hollows(random);
            wetWide = width / FINE + 2;
            wet = new boolean[wetWide * (length / FINE + 2)];
            for (int i = 0; i < wet.length; i++) {
                wet[i] = land.water(minX + i % wetWide * FINE, minZ + i / wetWide * FINE) != Integer.MIN_VALUE;
            }
            int[] left = count();
            area = left[0];
            lip = left[1];
            int watered = 0;
            for (double w : wide) if (w > 0) watered++;
            arc = 360 * watered / BINS;
            sound = (form == null || form.closes(wide)) && arc >= LEAST_ARC - 30 && open[1] >= 1.6 * site.radius && open[0] >= 7 * open[1];
            impacts = impacts();
            nodes = nodes(land);
        }

        // --- its outline ---

        private static double angle(int bin) {
            return 2 * Math.PI * bin / BINS;
        }

        /** Smooth noise around the circle, with about {@code many} hills and hollows on it. */
        private double around(int salt, double many, int bin) {
            double angle = angle(bin);
            return WatercourseBanks.noise(seed + salt, many / 5 * Math.cos(angle) + 40, many / 5 * Math.sin(angle) + 40);
        }

        /** Works out how far from the middle the basin ends in each direction, and how wide the lake behind it is. */
        private void line(LandGrid land, SplittableRandom random, int widest) {
            double[] contour = new double[BINS];
            for (int k = 0; k < BINS; k++) {
                double cos = Math.cos(angle(k));
                double sin = Math.sin(angle(k));
                double nearest = site.radius * NEAREST;
                contour[k] = site.radius;
                // Ground that already stands higher right by the middle is cut back to the circle.
                if (land.height(site.x + cos * nearest, site.z + sin * nearest) >= above - 1) continue;
                double r = nearest;
                while (r < site.radius * FURTHEST && land.height(site.x + cos * r, site.z + sin * r) < above - 1) r++;
                contour[k] = r >= site.radius * FURTHEST ? site.radius : r;
            }
            smooth(contour, 5);
            smooth(contour, 4);
            double broad = 0.07 + 0.06 * random.nextDouble();
            for (int k = 0; k < BINS; k++) {
                edge[k] = contour[k] * (1 + broad * around(1, 6, k)) + 1.6 * around(2, 15, k) + 0.9 * around(3, 34, k);
            }
            // Water has bitten the lip back where most of it runs, and harder rock stands out between.
            int bites = 1 + random.nextInt(3);
            for (int i = 0; i < bites; i++) bend(random, 2.5 + 0.12 * site.radius * random.nextDouble() + random.nextDouble(),
                    3 + 3 * random.nextDouble());
            int prows = 1 + random.nextInt(2);
            for (int i = 0; i < prows; i++) bend(random, -1.5 - 2.5 * random.nextDouble(), 1.6 + 1.6 * random.nextDouble());
            double[] room = new double[BINS];
            for (int k = 0; k < BINS; k++) {
                double cos = Math.cos(angle(k));
                double sin = Math.sin(angle(k));
                double off = Math.abs(Math.IEEEremainder(angle(k) - site.out, 2 * Math.PI));
                // The lake is widest where its water comes from, across from the way out.
                double back = WatercourseBanks.fade(Math.clamp((off - 1.0) / 1.4, 0.0, 1.0));
                double most = Math.min(widest, 21 + (widest - WIDEST) * 1.2 * back + 15 * around(4, 7, k));
                double r = edge[k] + 1;
                if (land.height(site.x + cos * r, site.z + sin * r) < above - 6) continue;
                r += 2;
                // Beside the way out no bank is raised to hold more of it.
                double held = UNDER + (HELD - UNDER) * back;
                double shore = r;
                while (r - edge[k] < most) {
                    double high = land.height(site.x + cos * r, site.z + sin * r) - above;
                    boolean fits = widest == WIDEST ? high >= -UNDER && high <= OVER + 2
                            : high >= -held && high <= (r - edge[k] < WIDEST ? OVER + 2 : CUT);
                    if (!fits && (widest == WIDEST || back == 0 || r - shore >= HOP || high < -DIP || high > HUMP)) break;
                    if (r - edge[k] > WIDEST - BESIDE && widest > WIDEST && taken(land, cos, sin, r)) break;
                    r++;
                    if (fits) shore = r;
                }
                room[k] = shore - edge[k] - 1;
                if (off < 0.42 || room[k] < 3) room[k] = 0;
            }
            for (int k = 0; k < BINS; k++) {
                double least = Double.MAX_VALUE;
                for (int d = -2; d <= 2; d++) least = Math.min(least, room[Math.floorMod(k + d, BINS)]);
                wide[k] = least;
            }
            smooth(wide, 3);
            for (int k = 0; k < BINS; k++) if (wide[k] < 2.5) wide[k] = 0;
        }

        /** Whether water at another height or a village lies a little further out than a place. */
        private boolean taken(LandGrid land, double cos, double sin, double r) {
            double x = site.x + cos * (r + BESIDE);
            double z = site.z + sin * (r + BESIDE);
            return land.water(x, z) != Integer.MIN_VALUE || land.terrain().nearVillage((int) Math.floor(x), (int) Math.floor(z));
        }

        /** Moves a stretch of the lip out from the middle, or in where {@code much} is negative. */
        private void bend(SplittableRandom random, double much, double across) {
            int middle = random.nextInt(BINS);
            for (int k = 0; k < BINS; k++) {
                double off = Math.IEEEremainder(angle(k) - angle(middle), 2 * Math.PI) * site.radius / across;
                edge[k] += much * Math.exp(-off * off);
            }
        }

        private static void smooth(double[] values, int reach) {
            double[] before = values.clone();
            for (int k = 0; k < BINS; k++) {
                double sum = 0;
                for (int d = -reach; d <= reach; d++) sum += before[Math.floorMod(k + d, BINS)];
                values[k] = sum / (2 * reach + 1);
            }
        }

        private static double at(double[] values, double angle) {
            double place = angle / (2 * Math.PI) * BINS;
            int k = (int) Math.floor(place);
            double t = place - k;
            return values[Math.floorMod(k, BINS)] * (1 - t) + values[Math.floorMod(k + 1, BINS)] * t;
        }

        private byte draw(int x, int z) {
            double dx = x + 0.5 - (site.x + 0.5);
            double dz = z + 0.5 - (site.z + 0.5);
            double r = Math.hypot(dx, dz);
            double angle = Math.atan2(dz, dx);
            double room = at(wide, angle);
            double fine = WatercourseBanks.noise(seed + 10, x / 2.7, z / 2.7);
            double broad = WatercourseBanks.noise(seed + 11, x / 7.5, z / 7.5);
            double end = at(edge, angle) + 0.7 * fine + (room > 0 ? 0 : 1.8 * broad);
            if (r <= end) return LOWER;
            if (room <= 0) return LAND;
            // A large lake has bays and headlands.
            double bays = Math.clamp((room - 26) / 20, 0.0, 1.0) * 9 * Math.max(0, WatercourseBanks.noise(seed + 12, x / 19.0, z / 19.0));
            if (r > end + room - bays + Math.min(1, room / 9) * (2.6 * broad + 0.9 * fine)) return LAND;
            return UPPER;
        }

        /** Takes out scraps: ponds beside the lake that are too small to be one, and crumbs of land in the water. */
        private void tidy() {
            boolean[] seen = new boolean[kind.length];
            it.unimi.dsi.fastutil.ints.IntArrayList piece = new it.unimi.dsi.fastutil.ints.IntArrayList();
            for (int start = 0; start < kind.length; start++) {
                if (seen[start]) continue;
                byte what = kind[start];
                piece.clear();
                piece.add(start);
                seen[start] = true;
                boolean upper = false;
                for (int i = 0; i < piece.size(); i++) {
                    int c = piece.getInt(i);
                    for (int d = 0; d < 8; d += 2) {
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
                if (piece.size() >= (what == LAND ? 7 : 60)) continue;
                byte now = what == LAND ? upper ? UPPER : LOWER : LAND;
                for (int i = 0; i < piece.size(); i++) kind[piece.getInt(i)] = now;
            }
        }

        /** How many columns the upper lake has, and how many of them its lip. */
        private int[] count() {
            int upper = 0;
            int brink = 0;
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != UPPER || crown[c]) continue;
                upper++;
                if (kind[c - length] == LOWER || kind[c + length] == LOWER || kind[c - 1] == LOWER || kind[c + 1] == LOWER) brink++;
            }
            return new int[]{upper, brink};
        }

        // --- its islands ---

        /**
         * Sets islands into both waters. One of them is far larger than the others in most falls; which water it lies
         * in, or whether it parts the lip, is drawn for each fall, and so is how many there are.
         */
        private void settle(SplittableRandom random) {
            Place[] order = Place.values();
            // Where the first has no room, the next takes its part, so nearly every fall has a large one.
            for (int i = order.length - 1; i > 0; i--) {
                int j = random.nextInt(i + 1);
                Place other = order[i];
                order[i] = order[j];
                order[j] = other;
            }
            int large = -1;
            for (int least = LARGE; least >= LARGE / 2 && large < 0; least /= 2) {
                for (int i = 0; i < order.length && large < 0; i++) {
                    if (island(order[i], 0.8 + 0.2 * random.nextDouble(), least, random)) large = i;
                }
            }
            for (int i = 0; i < order.length; i++) {
                int more = order[i] == Place.LIP ? random.nextInt(2) : random.nextInt(3);
                // Neither water stays empty where it has room.
                if (i != large && more == 0 && (order[i] != Place.LIP || random.nextInt(3) > 0)) more = 1;
                for (int k = 0; k < more; k++) island(order[i], 0.45 + 0.4 * random.nextDouble(), SMALL, random);
            }
            if (islands.isEmpty()) {
                for (Place place : order) if (island(place, 1, SMALL, random)) return;
            }
        }

        /**
         * Sets one island where there is room for it, and tells whether there was.
         *
         * @param size  how much of the room it takes, up to 1
         * @param least the fewest columns it may have
         */
        private boolean island(Place place, double size, int least, SplittableRandom random) {
            if (place == Place.BASIN && form != null && form.heart != null) return false;
            float[] land = distances(LAND);
            float[] falls = distances(place == Place.BASIN ? UPPER : LOWER);
            double most = place == Place.BASIN ? 0.38 * site.radius : place == Place.LAKE ? Math.clamp(0.17 * broadest(), 10, 15) : 8;
            int best = -1;
            double worth = 0;
            for (int tries = 0; tries < 400; tries++) {
                int c = random.nextInt(kind.length);
                if (crown[c] || kind[c] != (place == Place.BASIN ? LOWER : UPPER)) continue;
                double room;
                if (place == Place.LIP) {
                    if (falls[c] > 3) continue;
                    // What matters is how much lake lies behind this part of the lip.
                    double angle = Math.atan2(minZ + c % length - site.z, minX + c / length - site.x);
                    room = Math.min(at(wide, angle) * 0.65, land[c]) - 3;
                } else room = Math.min(land[c] - CHANNEL, falls[c] - (place == Place.BASIN ? FOOT_OF_FALLS : LIPWARD));
                // The first good place will do as well as the best, or all large islands would lie alike.
                double now = Math.min(room, most) * (0.7 + 0.3 * random.nextDouble());
                if (now <= worth) continue;
                worth = now;
                best = c;
            }
            if (worth < 2.2) return false;
            double x = minX + best / length + 0.5;
            double z = minZ + best % length + 0.5;
            double out = Math.atan2(z - site.z - 0.5, x - site.x - 0.5);
            double across = Math.max(2.6, Math.min(worth * 1.15, most) * size);
            double along = across * (1.15 + 0.75 * random.nextDouble());
            // In the lake they lie along the shore, on the lip with the water, in the basin as it comes.
            double turn = place == Place.BASIN ? Math.PI * random.nextDouble()
                    : out + 0.7 * (random.nextDouble() - 0.5) + (place == Place.LAKE ? Math.PI / 2 : 0);
            if (place == Place.LIP) {
                // Most of it lies in the lake, and its end stands out into the basin as a cliff.
                double back = along - 2 - 2 * random.nextDouble();
                x += Math.cos(out) * back;
                z += Math.sin(out) * back;
                across = Math.min(across, 0.08 * count()[1] + 1);
            }
            double high = (place == Place.BASIN ? 1.8 + 0.36 * across : 1.3 + 0.24 * across) * (0.8 + 0.5 * random.nextDouble());
            Island island = new Island(place, x, z, Math.cos(turn), Math.sin(turn), along, across, high, random.nextLong());
            it.unimi.dsi.fastutil.ints.IntArrayList found = new it.unimi.dsi.fastutil.ints.IntArrayList();
            double mouthX = site.x + Math.cos(site.out) * at(edge, site.out);
            double mouthZ = site.z + Math.sin(site.out) * at(edge, site.out);
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] == LAND || crown[c]) continue;
                int cx = minX + c / length;
                int cz = minZ + c % length;
                if (!island.covers(cx, cz)) continue;
                double wavy = 0.9 * WatercourseBanks.noise(island.seed + 1, cx / 4.5, cz / 4.5);
                // Open water stays between it and all other land, so it never holds either water back.
                if (land[c] < CHANNEL + wavy) continue;
                if (place != Place.LIP && (kind[c] != (place == Place.BASIN ? LOWER : UPPER)
                        || falls[c] < (place == Place.BASIN ? FOOT_OF_FALLS : LIPWARD) + wavy)) continue;
                if (Math.hypot(cx - mouthX, cz - mouthZ) < MOUTH + 0.13 * site.radius) continue;
                found.add(c);
            }
            found = largest(found);
            if (found.size() < least || islands.size() == Byte.MAX_VALUE) return false;
            islands.add(island);
            for (int i = 0; i < found.size(); i++) {
                kind[found.getInt(i)] = LAND;
                isle[found.getInt(i)] = (byte) islands.size();
            }
            return true;
        }

        /** How wide the lake is at its widest. */
        private double broadest() {
            double broadest = 0;
            for (double width : wide) broadest = Math.max(broadest, width);
            return broadest;
        }

        /** The largest piece of some columns, with the holes in it filled. */
        private it.unimi.dsi.fastutil.ints.IntArrayList largest(it.unimi.dsi.fastutil.ints.IntArrayList columns) {
            var best = new it.unimi.dsi.fastutil.ints.IntArrayList();
            boolean[] in = new boolean[kind.length];
            for (int i = 0; i < columns.size(); i++) in[columns.getInt(i)] = true;
            for (int i = 0; i < columns.size(); i++) {
                if (!in[columns.getInt(i)]) continue;
                var piece = new it.unimi.dsi.fastutil.ints.IntArrayList();
                piece.add(columns.getInt(i));
                in[columns.getInt(i)] = false;
                for (int k = 0; k < piece.size(); k++) {
                    for (int beside : new int[]{-length, length, -1, 1}) {
                        int n = piece.getInt(k) + beside;
                        if (!in[n]) continue;
                        in[n] = false;
                        piece.add(n);
                    }
                }
                if (piece.size() > best.size()) best = piece;
            }
            boolean[] land = new boolean[kind.length];
            for (int i = 0; i < best.size(); i++) land[best.getInt(i)] = true;
            // Single columns of water with the island on three sides or more, and single columns that stick out of it.
            for (int go = 0; go < 2; go++) {
                for (int i = 0; i < best.size(); i++) {
                    for (int beside : new int[]{-length, length, -1, 1}) {
                        int n = best.getInt(i) + beside;
                        if (land[n] || kind[n] == LAND || neighbours(land, n) < 3) continue;
                        land[n] = true;
                        best.add(n);
                    }
                }
            }
            var kept = new it.unimi.dsi.fastutil.ints.IntArrayList();
            for (int i = 0; i < best.size(); i++) if (neighbours(land, best.getInt(i)) > 1) kept.add(best.getInt(i));
            return kept;
        }

        private int neighbours(boolean[] land, int c) {
            return (land[c - length] ? 1 : 0) + (land[c + length] ? 1 : 0) + (land[c - 1] ? 1 : 0) + (land[c + 1] ? 1 : 0);
        }

        /** The ground of an island: soil in a low mound with level shores, and a cliff where it stands over the basin. */
        private Column ground(int c, int x, int z, WatercourseTheme theme, long course) {
            Island island = islands.get(isle[c] - 1);
            boolean lower = island.place == Place.BASIN;
            double in = Math.min(toUpper[c], toLower[c]) - 0.6;
            if (island.place == Place.LIP && toUpper[c] > 1.5) {
                double worn = 0.5 + 1.1 * WatercourseBanks.noise(island.seed + 2, x / 3.6, z / 3.6);
                if (toLower[c] - 0.6 < worn) {
                    // The cliff has come down here and there, and left a ledge.
                    double ledge = 0.4 + 0.5 * WatercourseBanks.noise(island.seed + 3, x / 4.5, z / 4.5);
                    double top = below + Math.clamp(ledge, 0.1, 0.8) * (above - below);
                    return Column.bank(below, in, ISLAND, below, top, 1, theme, course);
                }
            }
            double up = island.high * WatercourseBanks.fade(Math.clamp(in / Math.max(2.5, 0.85 * island.across), 0.0, 1.0));
            up += Math.min(1, in / 2) * 0.7 * WatercourseBanks.noise(island.seed + 4, x / 5.5, z / 5.5);
            int level = lower ? below : above;
            return Column.bank(level, in, ISLAND, level, level + Math.max(0, up), 0, theme, course);
        }

        /** How far each column lies from the nearest one of a kind, up to {@link #FAR}. */
        private float[] distances(byte what) {
            return Distances.to(width, length, FAR, c -> kind[c] == what);
        }

        /** Chooses where a way leads behind the falls. */
        private double[][] hollows(SplittableRandom random) {
            if (above - below < 12) return new double[0][];
            double[][] found = new double[1 + random.nextInt(2)][];
            for (int i = 0; i < found.length; i++) {
                double middle = random.nextDouble() * 2 * Math.PI;
                for (int tries = 0; tries < 12 && at(wide, middle) < 9; tries++) middle = random.nextDouble() * 2 * Math.PI;
                double half = (5 + 7 * random.nextDouble()) / site.radius;
                found[i] = new double[]{middle, half, 2.6 + 1.6 * random.nextDouble()};
            }
            return found;
        }

        /** Where the falling water lands, every few blocks along the lip. */
        private List<WaterfallEffects.Impact> impacts() {
            List<WaterfallEffects.Impact> found = new ArrayList<>();
            List<int[]> feet = new ArrayList<>();
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] == LOWER && toUpper[c] == 1) feet.add(new int[]{minX + c / length, minZ + c % length});
            }
            for (int[] foot : feet) {
                if (found.stream().anyMatch(other -> Math.hypot(other.base().getX() - foot[0], other.base().getZ() - foot[1]) < 9)) {
                    continue;
                }
                int dx = site.x - foot[0];
                int dz = site.z - foot[1];
                Direction direction = Math.abs(dx) >= Math.abs(dz) ? dx > 0 ? Direction.EAST : Direction.WEST
                        : dz > 0 ? Direction.SOUTH : Direction.NORTH;
                found.add(new WaterfallEffects.Impact(new BlockPos(foot[0], below + 1, foot[1]), 9,
                        Math.clamp(above((foot[0] - minX) * length + foot[1] - minZ) - below, 3, 192), direction));
            }
            return List.copyOf(found);
        }

        // --- the course it belongs to ---

        /** The course from the middle of the basin out to the water in front. */
        private List<Node> nodes(LandGrid land) {
            // A course needs some length for its ends, so it runs on into open water where that lies close.
            int steps = Math.max(8, Math.ceilDiv(site.way + 2 * FINE, FINE));
            List<Node> nodes = new ArrayList<>();
            for (int i = 0; i <= steps; i++) {
                double aside = form == null ? 0 : form.aside(i * FINE);
                int x = (int) Math.round(site.x + Math.cos(site.out) * i * FINE - Math.sin(site.out) * aside);
                int z = (int) Math.round(site.z + Math.sin(site.out) * i * FINE + Math.cos(site.out) * aside);
                nodes.add(new Node(x, z, land.terrain().floor(x, z), below));
            }
            return List.copyOf(nodes);
        }

        /** The upper water of a column: the lake's, or that of the island with a fall of its own. */
        private int above(int c) {
            return crown[c] ? form.heart.level() : above;
        }

        List<Node> nodes() {
            return nodes;
        }

        /** Gives the stream that leaves the basin a width that suits so much water. */
        void outflow(float[] half, int[] depth) {
            float broad = 3.5F + 0.13F * site.radius;
            for (int i = 0; i < half.length; i++) {
                half[i] = form == null ? broad : form.gate(i);
                depth[i] = 4;
            }
        }

        // --- what other courses ask ---

        /** How far a place lies from the waters of this fall, roughly, and at most a little beyond its banks. */
        double from(int x, int z) {
            double dx = x + 0.5 - (site.x + 0.5);
            double dz = z + 0.5 - (site.z + 0.5);
            double r = Math.hypot(dx, dz);
            if (r > FULL_REACH + 80) return r - FULL_REACH;
            double angle = Math.atan2(dz, dx);
            return r - at(edge, angle) - at(wide, angle);
        }

        /** The place in the upper lake, a little off its shore, where a brook from outside flows into it, or null. */
        int[] mouth(int x, int z) {
            double angle = Math.atan2(z - site.z, x - site.x);
            double room = at(wide, angle);
            if (room < 9) return null;
            // An island may lie close by, so a place nearer the shore will do too.
            for (double off = 4; off >= 2; off--) {
                double r = at(edge, angle) + room - off;
                int mx = (int) Math.floor(site.x + 0.5 + Math.cos(angle) * r);
                int mz = (int) Math.floor(site.z + 0.5 + Math.sin(angle) * r);
                if (upper(mx, mz)) return new int[]{mx, mz};
            }
            return null;
        }

        boolean upper(int x, int z) {
            if (!inside(x, z)) return false;
            int c = (x - minX) * length + z - minZ;
            return kind[c] == UPPER && !crown[c];
        }

        /** The level of this fall's water in a column, or the lowest number where it has none. */
        int water(int x, int z) {
            if (!inside(x, z)) return Integer.MIN_VALUE;
            int c = (x - minX) * length + z - minZ;
            return kind[c] == UPPER ? above(c) : kind[c] == LOWER ? below : Integer.MIN_VALUE;
        }

        /** How far a column lies from the falls. */
        double fromLip(int x, int z) {
            if (!inside(x, z)) return FAR;
            int c = (x - minX) * length + z - minZ;
            return Math.max(toUpper[c], toLower[c]) - 1;
        }

        private boolean inside(int x, int z) {
            return x >= minX && z >= minZ && x <= maxX && z <= maxZ;
        }

        // --- its columns ---

        /** The nearest water of a column: this fall's, or the stream's that leaves it. */
        WatercourseShape.Probe nearest(WatercourseShape.Probe stream, int x, int z) {
            if (!inside(x, z)) return stream;
            int c = (x - minX) * length + z - minZ;
            // The stream begins in the middle of the basin and runs around what lies there.
            if (isle[c] != 0) return new WatercourseShape.Probe(0, Math.min(toUpper[c], toLower[c]) - 0.6, true);
            double inside = kind[c] == LAND ? Math.min(toUpper[c], toLower[c]) - 0.6 : 0.4 - toLand[c];
            if (crown[c]) return new WatercourseShape.Probe(0, inside, true);
            if (inside > WatercourseShape.BANK || stream != null && stream.inside() <= inside) return stream;
            return new WatercourseShape.Probe(0, inside, true);
        }

        private boolean mayBeWet(int x, int z) {
            int i = Math.floorDiv(x - minX, FINE);
            int j = Math.floorDiv(z - minZ, FINE);
            for (int di = -1; di <= 2; di++) {
                for (int dj = -1; dj <= 2; dj++) {
                    int a = i + di;
                    int b = j + dj;
                    if (a >= 0 && b >= 0 && a < wetWide && b * wetWide + a < wet.length && wet[b * wetWide + a]) return true;
                }
            }
            return false;
        }

        /** The ground of a column and the surface of the land's own water over it, or the lowest number twice. */
        private long[] own(WatercourseTerrain terrain, int x, int z) {
            return read.computeIfAbsent(WatercourseTerrain.key(x, z),
                    key -> new long[]{terrain.floor(x, z), terrain.surface(x, z)});
        }

        /** The land's own water in front of the falls, which stays as it is, or null where this fall makes the column. */
        Column standing(WatercourseTerrain terrain, int x, int z, WatercourseTheme theme, long course) {
            if (!inside(x, z) || !mayBeWet(x, z)) return null;
            int c = (x - minX) * length + z - minZ;
            if (kind[c] == UPPER || isle[c] != 0 || crown[c]) return null;
            long[] own = own(terrain, x, z);
            if (own[1] <= own[0] || own[1] != below) return null;
            if (kind[c] == LOWER && (toUpper[c] <= PLUNGE || own[0] > below - depth(c, x, z))) return null;
            return new Column(Kind.OUTLET, below, below - 1, 0, 0, below, below, 0, Integer.MIN_VALUE, 0, 0, theme, true,
                    course);
        }

        /** How deep the basin is at a column: deep in front of the falls, shoaling towards the way out. */
        private int depth(int c, int x, int z) {
            double angle = Math.atan2(z - site.z, x - site.x);
            double r = Math.hypot(z - site.z, x - site.x) / site.radius;
            double off = Math.abs(Math.IEEEremainder(angle - site.out, 2 * Math.PI));
            // Towards the way out the bed rises to the stream's.
            double front = Math.clamp(1 - off / 1.2, 0.0, 1.0) * Math.clamp(r * 1.2 - 0.1, 0.0, 1.0);
            // Washed out along the falls, and level from there on.
            double washed = 1 - WatercourseBanks.fade(Math.clamp((toUpper[c] - 5) / (0.5 * site.radius), 0.0, 1.0));
            double most = LEVEL + (Math.min(deep, WASHED) - LEVEL) * washed * (1 - front) + (4 - LEVEL) * front + 0.5
                    + 0.6 * WatercourseFloor.soft(seed + 28, x, z);
            double shore = Math.min(0.9 + 0.85 * toLand[c], 3.4 + 1.1 * toUpper[c]);
            return Math.max(1, (int) Math.floor(Math.min(most, shore)));
        }

        /** What this fall makes of a column that it is nearest to. */
        Column column(WatercourseTerrain terrain, int x, int z, WatercourseTheme theme, long course) {
            int c = (x - minX) * length + z - minZ;
            if (isle[c] != 0) return ground(c, x, z, theme, course);
            if (kind[c] == UPPER) return lake(c, x, z, theme, course);
            if (kind[c] == LOWER) {
                int bed = below - depth(c, x, z);
                if (mayBeWet(x, z)) {
                    long[] own = own(terrain, x, z);
                    // A bed laid above the floor of the land's own water would float in it.
                    if (own[1] > own[0]) bed = (int) Math.min(bed, own[0]);
                }
                return Column.water(below, bed, theme, true, course);
            }
            return land(terrain, c, x, z, theme, course);
        }

        private Column lake(int c, int x, int z, WatercourseTheme theme, long course) {
            int above = above(c);
            double lipward = 1.3 + (toLower[c] - 1) * 0.35;
            double shoreward = 1.1 + 0.7 * toLand[c];
            double far = WatercourseBanks.fade(Math.clamp((Math.min(toLand[c], toLower[c]) - 6) / 12.0, 0.0, 1.0));
            // The middle of a large lake is deeper still.
            double open = WatercourseBanks.fade(Math.clamp((Math.min(toLand[c], toLower[c]) - 12) / 12.0, 0.0, 1.0));
            double middle = 3.5 + far + 2.2 * open + 0.8 * WatercourseFloor.soft(seed + 27, x, z);
            int depth = toLower[c] <= 1.5 ? 1
                    : Math.clamp((int) Math.floor(Math.min(Math.min(lipward, shoreward), middle)), 1, 7);
            int bed = above - depth;
            double thick = hollow(c, x, z);
            if (thick > 0) {
                bed = Math.max(bed, above - 2);
                int roof = Math.min(bed - 3, below + HOLLOW + (int) Math.round(1.6 * WatercourseBanks.noise(seed + 22, x / 3.0, z / 3.0)
                        - 0.8 * Math.max(0, toLower[c] - 1.5)));
                // Dry ground a step above the water, open towards the falls and rising unevenly to the back.
                int floor = below + (int) Math.max(0, Math.round(1.5 - 1.1 * thick
                        + 1.2 * WatercourseBanks.noise(seed + 33, x / 2.4, z / 2.4)));
                if (roof >= below + 3 && roof >= floor + 2) {
                    return new Column(Kind.WATER, above, bed, 0, 0, above, above, 0, roof, floor, floor, theme, true, course);
                }
            }
            return Column.water(above, bed, theme, true, course);
        }

        /** How far into a hollow behind the falls a column lies, or 0 when it isn't in one. */
        private double hollow(int c, int x, int z) {
            if (toLower[c] > 5 || toLand[c] < 2 || crown[c]) return 0;
            double angle = Math.atan2(z - site.z, x - site.x);
            for (double[] hollow : hollows) {
                double off = Math.abs(Math.IEEEremainder(angle - hollow[0], 2 * Math.PI)) / hollow[1];
                if (off >= 1) continue;
                double reach = hollow[2] * Math.sqrt(1 - off * off) + 0.8 * WatercourseBanks.noise(seed + 23, x / 3.3, z / 3.3);
                if (toLower[c] <= reach) return reach - toLower[c] + 0.1;
            }
            return 0;
        }

        /** The ground around the waters, which has to come down from the upper one to the lower. */
        private Column land(WatercourseTerrain terrain, int c, int x, int z, WatercourseTheme theme, long course) {
            int above = above(c);
            double up = toUpper[c] - 0.6;
            double down = toLower[c] - 0.6;
            int drop = above - below;
            double excess = Math.min(up, down);
            double ease = WatercourseBanks.ease(excess, WatercourseShape.BANK);
            double jag = WatercourseBanks.noise(seed + 24, x / 4.5, z / 4.5);
            if (crown[c]) {
                // The island has come down in ledges here and there, further out than the rock that holds its pool.
                double worn = form.heart.ledge(x, z, up, down, drop);
                if (worn < drop) return Column.bank(below, down, 1, below + worn, below + worn, 0, theme, course);
                // The rim stays low, or the ground that was there would stand on it like a wall.
                return Column.bank(above, up, ease, above, above, 0, theme, course)
                        .between(above - shoulder(c, up), above + form.heart.crest(x, z));
            }
            // Rock keeps the lake in on its last blocks before the basin.
            if (high(c) || pocket[c]) {
                double low = -shoulder(c, up);
                double most = WatercourseBanks.rise(up, WatercourseShape.BANK, 0);
                // Away from the falls the shore is that of a lake.
                double lake = WatercourseBanks.fade(Math.clamp((toLower[c] - 12) / 12.0, 0.0, 1.0));
                if (lake > 0) {
                    double[] shore = LakeShores.heights(terrain, seed + 60, x, z, above, up, WatercourseShape.BANK);
                    low += (shore[0] - low) * lake;
                    most += (shore[1] - most) * lake;
                }
                return Column.bank(above, up, ease, above, above, 0, theme, course).between(above + low, above + Math.max(low, most));
            }
            // Low ground beside the end of the falls is built up in a slope of rock, not in a wall.
            double width = (2 + 0.3 * drop) * (1 + 0.4 * jag);
            double rise = drop * (1 - WatercourseBanks.fade(Math.clamp((up - 2) / width, 0.0, 1.0)));
            rise = Math.clamp(2.4 * down * (1 + 0.5 * jag), 0.0, rise);
            // Ground that already stands beside the falls stays a cliff and eases into slopes further off.
            double near = 1 - WatercourseBanks.fade(Math.clamp((up - 8) / 18, 0.0, 1.0));
            double cliff = Math.max(0, Math.min(drop + 6, 2.8 * down * (1 + 0.35 * jag) + 1.5 * jag)) * near;
            double slope = LakeShores.basin(seed + 60, x, z, down, WatercourseShape.BANK);
            WatercourseShape.Lie lie = FallWalls.broken(terrain, new WatercourseShape.Lie(below + rise - WatercourseBanks.dyke(down),
                    below + Math.max(rise, Math.max(cliff, slope))), below, x, z, down, WatercourseShape.BANK);
            return Column.bank(below, down, ease, below + rise, below + rise, 0, theme, course).between(lie.low(), lie.high());
        }

        /** How far below the lake the ground beside it may lie. Away from the falls that is a hill, not a dam. */
        private double shoulder(int c, double up) {
            double dam = WatercourseBanks.dyke(up);
            double hill = Math.min(dam, 0.4 * up + 0.06 * up * up);
            return dam + (hill - dam) * WatercourseBanks.fade(Math.clamp((toLower[c] - 12) / 12.0, 0.0, 1.0));
        }

        /** Whether a column of land goes with the lake rather than with the basin below. */
        private boolean high(int c) {
            double up = toUpper[c] - 0.6;
            return up <= toLower[c] - 0.6 || up <= 2.4;
        }

        /** Finds the land that would be cut down to the basin with nothing but land of the lake's height around it: a shaft. */
        private boolean[] pockets() {
            boolean[] pocket = new boolean[kind.length];
            boolean[] looked = new boolean[kind.length];
            int[] group = new int[kind.length];
            for (int start = 0; start < kind.length; start++) {
                if (kind[start] != LAND || looked[start] || high(start)) continue;
                int size = 0;
                boolean closed = true;
                group[size++] = start;
                looked[start] = true;
                for (int g = 0; g < size; g++) {
                    int i = group[g] / length;
                    int j = group[g] % length;
                    // Land at the edge goes on beyond it.
                    if (i == 0 || j == 0 || i == width - 1 || j == length - 1) {
                        closed = false;
                        continue;
                    }
                    for (int n : new int[]{group[g] - length, group[g] + length, group[g] - 1, group[g] + 1}) {
                        closed &= kind[n] != LOWER;
                        if (kind[n] != LAND || looked[n] || high(n)) continue;
                        looked[n] = true;
                        group[size++] = n;
                    }
                }
                for (int g = 0; closed && g < size; g++) pocket[group[g]] = true;
            }
            return pocket;
        }

        /** The rock that has to stand under a column of the upper lake, so none of it lies over thin air, or null. */
        int[] footing(int x, int z, Column column) {
            if (column.kind() != Kind.WATER || !inside(x, z)) return null;
            int c = (x - minX) * length + z - minZ;
            int above = above(c);
            if (kind[c] != UPPER || column.level() != above) return null;
            int high = (column.recessed() ? column.floor() : column.bed()) - 1;
            int low = column.recessed() ? high - 3 : above - FOOTING;
            return low <= high ? new int[]{low, high} : null;
        }

        // --- its relief ---

        /** Puts the relief of the falls and the rock that lies in both waters into the columns around a chunk. */
        void apply(WatercoursePlanner planner, WatercourseShape shape, Column[][] field, int x0, int z0) {
            int x1 = x0 + field.length - 1;
            int z1 = z0 + field[0].length - 1;
            if (x0 > maxX || z0 > maxZ || x1 < minX || z1 < minZ) return;
            FallRelief relief = relief(planner, shape);
            FallRelief inner = inner(planner, shape);
            for (int x = Math.max(x0, minX); x <= Math.min(x1, maxX); x++) {
                for (int z = Math.max(z0, minZ); z <= Math.min(z1, maxZ); z++) {
                    Column column = field[x - x0][z - z0];
                    int c = (x - minX) * length + z - minZ;
                    if (column.kind() != Kind.WATER || kind[c] == LAND
                            || column.level() != (kind[c] == UPPER ? above(c) : below)) continue;
                    FallRelief own = nearCrown(x, z) ? inner : relief;
                    FallRelief.Face face = own == null ? null : own.face(x, z);
                    if (face == null) face = rock(c, x, z, column);
                    if (face != null) field[x - x0][z - z0] = column.with(face);
                }
            }
        }

        FallRelief relief(WatercoursePlanner planner, WatercourseShape shape) {
            return relief(planner, shape, RELIEF, above, false);
        }

        /** The relief of the smaller fall on the island in the basin, or null. */
        FallRelief inner(WatercoursePlanner planner, WatercourseShape shape) {
            return form == null || form.heart == null ? null : relief(planner, shape, RELIEF - 1, form.heart.level(), true);
        }

        /** Whether a column belongs to the relief of that smaller fall. */
        private boolean nearCrown(int x, int z) {
            return form != null && form.heart != null && form.heart.near(x, z);
        }

        private FallRelief relief(WatercoursePlanner planner, WatercourseShape shape, int number, int above, boolean small) {
            return shape.reliefs.computeIfAbsent(number, key -> {
                int lowX = maxX, lowZ = maxZ, highX = minX, highZ = minZ;
                for (int c = 0; c < kind.length; c++) {
                    if (kind[c] != UPPER || toLower[c] > 1 || crown[c] != small) continue;
                    lowX = Math.min(lowX, minX + c / length);
                    highX = Math.max(highX, minX + c / length);
                    lowZ = Math.min(lowZ, minZ + c % length);
                    highZ = Math.max(highZ, minZ + c % length);
                }
                Step whole = new Step(number, true, 1, site.x, site.z, above, below, Style.HORSESHOE, site.radius,
                        site.radius, 0, deep);
                return java.util.Optional.ofNullable(WatercourseRelief.relief(planner, shape, whole,
                        new WatercourseRelief.Area(lowX - 9, lowZ - 9, highX + 9, highZ + 9)));
            }).orElse(null);
        }

        /** Rock fallen from the lip that lies in the basin in heaps, and rock that breaks the shallow water above it. */
        private FallRelief.Face rock(int c, int x, int z, Column column) {
            boolean lake = kind[c] == UPPER;
            double lip = lake ? toLower[c] : toUpper[c];
            if (lip < CLEAR_OF_LIP || toLand[c] < 2 || column.recessed()) return null;
            // Rock lies where it fell, not all over the basin.
            if (!lake && lip > CLEAR_OF_LIP + 6) return null;
            double heap = WatercourseBanks.noise(seed + 30, x / 3.8, z / 3.8)
                    + 0.12 * WatercourseBanks.noise(seed + 31, x / 1.7, z / 1.7);
            // Heaps lie together where a piece of the lip came down, with open water between them.
            double group = WatercourseBanks.noise(seed + 32, x / 11.0, z / 11.0);
            if (group < (lake ? 0.45 : 0.12)) return null;
            double least = lake ? 0.5 + 0.03 * lip : 0.36 + 0.07 * (lip - CLEAR_OF_LIP) - 0.4 * group;
            if (heap < least) return null;
            int high = lake ? heap > least + 0.25 ? 1 : 0 : Math.min(4, (int) Math.floor((heap - least) * 9));
            return FallRelief.Face.rock(column.bed() + 1, column.level() + high, column.level());
        }

        /** Whether another planner found the same fall, for the debug command. */
        static boolean same(Lake a, Lake b) {
            if (a == null || b == null) return a == b;
            return a.site.equals(b.site) && java.util.Arrays.equals(a.kind, b.kind) && a.impacts.equals(b.impacts)
                    && a.nodes.equals(b.nodes) && a.islands.equals(b.islands) && java.util.Arrays.equals(a.crown, b.crown);
        }

        String describe() {
            if (form != null) return form.describe(this, sizes());
            return String.format(java.util.Locale.ROOT, "Great horseshoe at %d %d %d: %d down, radius %d, lip %d blocks long over"
                            + " %d degrees, lake of %d blocks, islands %s, %d blocks out to other water, score %.1f",
                    site.x, above, site.z, above - below, site.radius, lip, arc, area, sizes(), site.way, site.score);
        }

        /** Where each island lies and how many blocks it covers. */
        private List<String> sizes() {
            int[] size = new int[islands.size() + 1];
            for (byte island : isle) size[island]++;
            List<String> sizes = new ArrayList<>();
            for (int i = 0; i < islands.size(); i++) {
                sizes.add(size[i + 1] + " in the " + islands.get(i).place.name().toLowerCase(java.util.Locale.ROOT));
            }
            return sizes;
        }

        /** Where to stand to see the falls from the air in front of them, as arguments for a teleport command. */
        String view() {
            if (form != null) return form.view(this);
            double back = 1.7 * site.radius + 22;
            double x = site.x + Math.cos(site.out) * back;
            double z = site.z + Math.sin(site.out) * back;
            double yaw = Math.toDegrees(Math.atan2(-(site.x - x), site.z - z));
            return String.format(java.util.Locale.ROOT, "%.0f %d %.0f %.0f 32", x, above + 24, z, yaw);
        }
    }
}
