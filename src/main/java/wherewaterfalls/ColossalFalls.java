package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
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
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Colossal falls: a lake on high ground that pours about sixty blocks down, over a lip as wide as the fall is high or
 * wider, into a deep basin. There is one in a square of three kilometres at the most, where the land comes closest to
 * holding one.
 *
 * <p>The land gives the place, the direction and the two water levels. Where it falls a little short, its edge is raised
 * into a mountain that runs out in the hills behind it, and the ground in front is dug down to the water. The line of
 * the lip, the shores, the rocks that part the water and the ledges of the cliff are all drawn from noise and from the
 * seed of the place, in the manner of the theme of its country.
 *
 * <p>Others fall straight into a cave: the ground of a plain has come down into a huge hall below it, and a lake pours over
 * one side of the hole. The rock under that side reaches down to the floor of the hall, on all others the hall goes on
 * under the land, and {@link UndergroundPlanner} leads the water on from there.
 *
 * <p>Everything about a fall is worked out once, on a map of the land around it, so all chunks agree on it.
 */
final class ColossalFalls {
    /** Size of the squares that hold one colossal fall at most, and how far its middle stays from their edges. */
    static final int SQUARE = 3072;
    private static final int MARGIN = 256;
    private static final long SALT = 0x436F6C6F7373616CL;
    /** Spacing of the first look at the land, of the closer one, and of the readings the fall itself goes by. */
    private static final int COARSE = 64;
    private static final int MIDDLE = 16;
    private static final int FINE = 8;
    /** Places looked at closely in a square, and how far a fall may lie from the place it was looked for at. */
    private static final int SPOTS = 7;
    private static final int SHIFT = 48;
    /** The furthest anything of a fall but the stream that leaves it lies from its middle. */
    private static final int REACH = 216;
    /** How far the nearest water may lie, along the way there. */
    static final int ONWARD = 200;

    /** How high the falls are. */
    private static final int LEAST_DROP = 50;
    private static final int MOST_DROP = 68;
    /** How far the land is raised on average, dug down behind the lip and dug down in front of it, at the most. */
    private static final double MOST_RAISE = 19;
    private static final double MOST_SUNK = 15;
    private static final double MOST_DUG = 27;
    private static final double GOOD = 10;
    private static final double ROUGH = 14;

    /** How often a fall down an open cliff is looked for first. */
    private static final double OPEN = 0.72;
    /** How far around the hole over a cave the land is looked at, and how much it may rise and fall there. */
    private static final int PLAIN = 80;
    private static final int UNEVEN = 24;
    /** The lowest water a fall into a cave may land in, and the least it drops. */
    private static final int CAVE_FLOOR = 13;
    private static final int CAVE_DROP = 48;
    /** How far the middle of a hole stays from the edge of the cell of the river below it. */
    private static final int CAVE_MARGIN = 112;
    /** How far a hall reaches beyond the middle of the hole over it, at the most. */
    static final int HALL = 16;

    /** Marks the ground of a colossal fall among banks, in {@link Column#under()}. */
    private static final int WALL = 7;

    private static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] DZ = {0, 1, 1, 1, 0, -1, -1, -1};

    private ColossalFalls() {}

    /** Tells whether nothing that ranks above a colossal fall comes near one. */
    interface Clear {
        boolean of(Fall fall);
    }

    /** Finds the way from a basin to other water, as nodes that start in front of it, or null. */
    interface Way {
        List<Node> from(int x, int z, int level);
    }

    /** A place: the middle of the lip, the direction the water falls in, the two levels, and how good it is. */
    record Site(int x, int z, double out, int above, int below, double score, boolean cave) {}

    // --- where they are ---

    /**
     * The places of a square that look right from widely spaced readings, best first. Only where something comes near one
     * is the land read closely.
     */
    static List<int[]> promising(WatercourseTerrain terrain, int squareX, int squareZ) {
        int size = (SQUARE - 2 * MARGIN) / COARSE + 1;
        int x0 = squareX * SQUARE + MARGIN;
        int z0 = squareZ * SQUARE + MARGIN;
        LandGrid land = new LandGrid(terrain, COARSE);
        List<int[]> found = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                int x = x0 + i * COARSE;
                int z = z0 + j * COARSE;
                int low = Integer.MAX_VALUE;
                int high = Integer.MIN_VALUE;
                for (int a = -1; a <= 1; a++) {
                    for (int b = -1; b <= 1; b++) {
                        int floor = Math.max(terrain.seaLevel() - 1, terrain.floor(x + a * COARSE, z + b * COARSE));
                        low = Math.min(low, floor);
                        high = Math.max(high, floor);
                    }
                }
                // Raised a little and dug a little, it has to come to a colossal fall.
                if (high - low < LEAST_DROP - 26) continue;
                Site best = null;
                for (int k = 0; k < 8; k++) best = better(best, judge(land, x, z, k * Math.PI / 4, ROUGH));
                if (best != null) found.add(new int[]{x, z, (int) Math.round(10 * (best.score + rare(terrain, x, z)))});
            }
        }
        List<int[]> kept = kept(terrain, found, SPOTS);
        List<int[]> plains = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                int x = x0 + i * COARSE;
                int z = z0 + j * COARSE;
                double score = plain(land, x, z, COARSE);
                if (score > 0) plains.add(new int[]{x, z, (int) Math.round(10 * (score + 0.5 * rare(terrain, x, z))), 1});
            }
        }
        boolean open = random(terrain, squareX, squareZ).nextDouble() < OPEN;
        List<int[]> caves = kept(terrain, plains, CAVES);
        List<int[]> all = new ArrayList<>(open ? kept : caves);
        all.addAll(open ? caves : kept);
        return all;
    }

    /** What a place is worth more for lying in country with a look of its own, of which there is less. */
    private static double rare(WatercourseTerrain terrain, int x, int z) {
        return WatercourseTheme.of(terrain.biome(x, terrain.floor(x, z), z)) == WatercourseTheme.TEMPERATE ? 0 : 14;
    }

    /** Places looked at closely for a fall into a cave. */
    private static final int CAVES = 7;

    private static SplittableRandom random(WatercourseTerrain terrain, int squareX, int squareZ) {
        return new SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ SALT, squareX, squareZ));
    }

    /** How well the land around a place would do for a hole into a cave, or 0 where it wouldn't. */
    private static double plain(LandGrid land, int x, int z, int step) {
        int cell = UndergroundPlanner.CELL;
        int inX = Math.floorMod(x, cell);
        int inZ = Math.floorMod(z, cell);
        if (Math.min(inX, inZ) < CAVE_MARGIN || Math.max(inX, inZ) > cell - CAVE_MARGIN) return 0;
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        int least = land.terrain().seaLevel() + 1;
        int reach = (PLAIN + step / 2) / step * step;
        for (int dx = -reach; dx <= reach; dx += step) {
            for (int dz = -reach; dz <= reach; dz += step) {
                if (dx * dx + dz * dz > (reach + 1) * (reach + 1) && step < COARSE) continue;
                int floor = land.terrain().floor(x + dx, z + dz);
                if (floor < least || land.terrain().water(x + dx, z + dz)) return 0;
                low = Math.min(low, floor);
                high = Math.max(high, floor);
            }
        }
        if (high - low > UNEVEN || low - 1 - CAVE_FLOOR < CAVE_DROP) return 0;
        // Higher land has room for a deeper hall, and a number of its own keeps the falls from all lying on the flattest.
        double own = (WatercoursePlanner.mix(land.terrain().seed() ^ SALT, x, z) >>> 40) / (double) (1 << 24);
        return 10 + 0.35 * Math.min(low - 60, 30) - 0.5 * (high - low) + 7 * own;
    }

    /** The fall into a cave at a place, or null where the land doesn't hold one. */
    private static Site hole(LandGrid land, int x, int z) {
        double score = plain(land, x, z, MIDDLE);
        if (score <= 0) return null;
        long own = WatercoursePlanner.mix(land.terrain().seed() ^ SALT + 1, x, z);
        int low = Integer.MAX_VALUE;
        double pullX = 0;
        double pullZ = 0;
        for (int dx = -64; dx <= 64; dx += MIDDLE) {
            for (int dz = -64; dz <= 64; dz += MIDDLE) {
                int floor = land.terrain().floor(x + dx, z + dz);
                low = Math.min(low, floor);
                pullX += dx * (double) floor;
                pullZ += dz * (double) floor;
            }
        }
        // The lake lies on the side the land rises to, as far as it does at all.
        double way = (own >>> 48) / 65536.0 * 2 * Math.PI;
        double tilt = Math.hypot(pullX, pullZ);
        double out = tilt < 1 ? way : Math.atan2(-pullZ, -pullX) + 0.9 * Math.sin(way);
        int above = low + (int) (own >>> 40 & 1);
        int drop = Math.min(above - CAVE_FLOOR, 54 + (int) (own >>> 32 & 0xFF) * 10 / 256);
        return drop < CAVE_DROP ? null : new Site(x, z, out, above, above - drop, score, true);
    }

    /** The best of some places that don't lie next to each other. */
    private static List<int[]> kept(WatercourseTerrain terrain, List<int[]> found, int most) {
        found.sort(Comparator.comparingInt((int[] spot) -> -spot[2]).thenComparingInt(spot -> spot[0])
                .thenComparingInt(spot -> spot[1]));
        List<int[]> kept = new ArrayList<>();
        for (int[] spot : found) {
            if (kept.size() == most) break;
            if (kept.stream().noneMatch(other -> Math.max(Math.abs(other[0] - spot[0]), Math.abs(other[1] - spot[1]))
                    <= COARSE) && !inhabited(terrain, spot[0], spot[1])) kept.add(spot);
        }
        return kept;
    }

    /** Whether a village may lie so near that no fall found here would be left. */
    private static boolean inhabited(WatercourseTerrain terrain, int x, int z) {
        for (int k = 0; k < 8; k++) {
            if (terrain.nearVillage(x + (int) (Math.cos(k * Math.PI / 4) * 80), z + (int) (Math.sin(k * Math.PI / 4) * 80))) return true;
        }
        return terrain.nearVillage(x, z);
    }

    private static Site better(Site a, Site b) {
        return a == null || b != null && b.score > a.score ? b : a;
    }

    /** Whether a fall found at one of some places could reach into a block area, without the stream that leaves it. */
    static boolean near(List<int[]> spots, int minX, int minZ, int maxX, int maxZ) {
        return FallSpots.near(spots, SHIFT + REACH, minX, minZ, maxX, maxZ);
    }

    /** Whether the middle of a fall found at one of some places could lie in a cell. */
    static boolean within(List<int[]> spots, Cell cell) {
        int x = cell.x() * WatercoursePlanner.CELL;
        int z = cell.z() * WatercoursePlanner.CELL;
        return near(spots, x + REACH, z + REACH, x + WatercoursePlanner.CELL - 1 - REACH, z + WatercoursePlanner.CELL - 1 - REACH);
    }

    /** The colossal fall of a square among its {@link #promising} places, or null when none of them holds one. */
    static Fall find(WatercourseTerrain terrain, List<int[]> spots, Clear clear, Way way) {
        LandGrid land = new LandGrid(terrain, MIDDLE);
        if (spots.isEmpty()) return null;
        // The kind that comes first in the list is looked for first.
        boolean caves = spots.getFirst().length > 3;
        Fall first = find(terrain, land, spots, clear, way, caves);
        return first != null ? first : find(terrain, land, spots, clear, way, !caves);
    }

    private static Fall find(WatercourseTerrain terrain, LandGrid land, List<int[]> spots, Clear clear, Way way, boolean caves) {
        // The best places come first, and the land around the others is only read where those hold none.
        for (int[] spot : spots) {
            if (spot.length > 3 != caves) continue;
            Site best = null;
            if (caves) {
                for (int k = 0; k < 9 && best == null; k++) {
                    best = hole(land, spot[0] + (k + 4) % 9 / 3 * 32 - 32, spot[1] + (k + 4) % 9 % 3 * 32 - 32);
                }
            } else {
                for (int dx = -SHIFT; dx <= SHIFT; dx += MIDDLE) {
                    for (int dz = -SHIFT; dz <= SHIFT; dz += MIDDLE) {
                        for (int k = 0; k < 16; k++) best = better(best, judge(land, spot[0] + dx, spot[1] + dz, k * Math.PI / 8, 0));
                    }
                }
                if (best != null && best.score < GOOD) best = null;
            }
            if (best == null || !suits(terrain, best)) continue;
            Fall fall = new Fall(new LandGrid(terrain, FINE), best, way);
            if (fall.sound && clear.of(fall)) return fall;
        }
        return null;
    }

    /** How well the land around a place would hold a fall in some direction, or null where it wouldn't. */
    private static Site judge(LandGrid land, int x, int z, double out, double slack) {
        double ox = Math.cos(out);
        double oz = Math.sin(out);
        int sea = land.terrain().seaLevel() - 1;
        double lowest = Double.MAX_VALUE;
        int water = Integer.MIN_VALUE;
        double dug = 0;
        int front = 0;
        double[] ahead = new double[21];
        for (int v = 14; v <= 46; v += 16) {
            for (int u = -48; u <= 48; u += 16) {
                double high = land.height(x + ox * v - oz * u, z + oz * v + ox * u);
                lowest = Math.min(lowest, high);
                ahead[front++] = high;
            }
        }
        for (int v = 30; v <= 126; v += 32) {
            for (int u = -32; u <= 32; u += 32) {
                double px = x + ox * v - oz * u;
                double pz = z + oz * v + ox * u;
                int here = land.water(px, pz);
                if (here != Integer.MIN_VALUE && (water == Integer.MIN_VALUE || here < water)) water = here;
                lowest = Math.min(lowest, land.height(px, pz) + 0.05 * v);
            }
        }
        int below = water != Integer.MIN_VALUE && water <= lowest + 2 ? water : lowest <= sea + 13 ? sea : (int) Math.floor(lowest) - 2;
        for (double high : ahead) dug += Math.max(0, high - below) / ahead.length;
        if (dug > MOST_DUG + slack) return null;
        double[] back = new double[40];
        int count = 0;
        double mean = 0;
        for (int v = -8; v >= -72; v -= 16) {
            for (int u = -56; u <= 56; u += 16) {
                back[count] = land.height(x + ox * v - oz * u, z + oz * v + ox * u);
                mean += back[count++] / back.length;
            }
        }
        if (mean + MOST_RAISE + slack < below + LEAST_DROP) return null;
        Site best = null;
        // Up to how high a fall is worth more for its height is each place's own, or most would stop at the same height.
        long own = WatercoursePlanner.mix(land.terrain().seed() ^ SALT + 2, x, z);
        double liked = 54 + 14 * ((own >>> 40) / (double) (1 << 24));
        for (int drop = LEAST_DROP + (int) Math.floorMod(own, 3L); drop <= MOST_DROP; drop += 3) {
            int above = below + drop;
            double raised = 0;
            double sunk = 0;
            for (double high : back) {
                raised += Math.max(0, above - high) / back.length;
                sunk += Math.max(0, high - above - 4) / back.length;
            }
            if (raised > MOST_RAISE + slack || sunk > MOST_SUNK + slack) continue;
            double score = 40 + 0.9 * (Math.min(drop, liked) - LEAST_DROP) - 1.3 * raised - 0.8 * sunk - 0.55 * dug;
            if (score + slack < GOOD || best != null && score <= best.score) continue;
            best = new Site(x, z, out, above, below, score, false);
        }
        return best;
    }

    /** Whether no village lies near a place, and it isn't on an island in the air. */
    private static boolean suits(WatercourseTerrain terrain, Site site) {
        for (int k = 0; k < 16; k++) {
            for (int r : new int[]{0, 60, 120}) {
                int x = (int) Math.floor(site.x + Math.cos(Math.PI * k / 8) * r);
                int z = (int) Math.floor(site.z + Math.sin(Math.PI * k / 8) * r);
                if (terrain.nearVillage(x, z)) return false;
                if (WaterfallBiomes.floating(terrain.biome(x, terrain.floor(x, z), z))) return false;
            }
        }
        return true;
    }

    // --- what the land and the rock make of them ---

    /**
     * What the land around a place is like, each from 0 to 1.
     *
     * @param room  how far the high ground runs on to both sides of the lip
     * @param rough how uneven that ground is
     * @param steep how abruptly it comes down
     * @param high  how high the fall is among colossal ones
     * @param wet   how much open water lies in front
     */
    private record Lay(double room, double rough, double steep, double high, double wet) {
        private static final int FURTHEST = 88;

        static Lay of(LandGrid land, Site site) {
            double ox = Math.cos(site.out);
            double oz = Math.sin(site.out);
            double room = 0;
            double rough = 0;
            double back = 0;
            int count = 0;
            for (int side = -1; side <= 1; side += 2) {
                boolean open = true;
                double before = Double.NaN;
                for (int u = 0; u <= FURTHEST; u += FINE) {
                    double high = land.height(site.x - ox * 24 - oz * u * side, site.z - oz * 24 + ox * u * side);
                    open &= high > site.above - 24 && high < site.above + 30;
                    if (open) room += (double) FINE / (2 * FURTHEST + 2 * FINE);
                    if (!Double.isNaN(before)) rough += Math.abs(high - before);
                    before = high;
                    back += high;
                    count++;
                }
            }
            int wet = 0;
            double front = 0;
            for (int u = -48; u <= 48; u += 16) {
                front += land.height(site.x + ox * 24 - oz * u, site.z + oz * 24 + ox * u) / 7;
                for (int v = 32; v <= 96; v += 32) {
                    if (land.water(site.x + ox * v - oz * u, site.z + oz * v + ox * u) != Integer.MIN_VALUE) wet++;
                }
            }
            return new Lay(room, Math.clamp(rough / count / 5, 0.0, 1.0), Math.clamp((back / count - front) / 48, 0.0, 1.0),
                    Math.clamp((site.above - site.below - LEAST_DROP) / (double) (MOST_DROP - LEAST_DROP), 0.0, 1.0), wet / 21.0);
        }
    }

    /**
     * What a theme's rock and water lean towards, each from 0 to 1. Leanings are no measures: where a fall ends up lies
     * also with its land and its own draws, so two falls of a theme are kin and not twins.
     *
     * @param length   from a short lip to a long one
     * @param worn     from an even edge to one worn far back into the mountain
     * @param parted   from one sheet of water to many between rocks
     * @param upright  from a broken slope to a sheer wall
     * @param layered  from one face to many ledges
     * @param littered from open water in the basin to many stacks in it
     */
    private record Leaning(double length, double worn, double parted, double upright, double layered, double littered) {
        static Leaning of(WatercourseTheme theme) {
            return switch (theme) {
                // A long lip along a gorge, parted by many low rocks.
                case SAVANNA -> new Leaning(0.65, 0.2, 0.9, 0.7, 0.45, 0.35);
                // Few ways through a high wall of layers, which stands back in steps.
                case SANDSTONE, OASIS -> new Leaning(0.25, 0.55, 0.3, 0.55, 0.8, 0.35);
                // An amphitheatre of columns.
                case BASALT -> new Leaning(0.35, 0.9, 0.15, 0.95, 0.1, 0.55);
                // Scallops, with stacks in the sea before them.
                case COASTAL -> new Leaning(0.6, 0.4, 0.5, 0.7, 0.45, 0.9);
                case CLOUD_FOREST -> new Leaning(0.45, 0.5, 0.7, 0.2, 0.8, 0.5);
                case ALPINE -> new Leaning(0.45, 0.35, 0.6, 0.15, 0.8, 0.7);
                case GLACIER -> new Leaning(0.42, 0.4, 0.4, 0.3, 0.45, 0.7);
                default -> new Leaning(0.5, 0.5, 0.45, 0.4, 0.45, 0.5);
            };
        }
    }

    /** A stretch of the edge worn back into the mountain, or left standing out of it where {@code deep} is negative. */
    private record Bay(double middle, double half, double deep, double blunt) {
        double at(double u) {
            double off = Math.abs(u - middle) / half;
            return off >= 1 ? 0 : deep * (1 - Math.pow(off, blunt));
        }
    }

    /**
     * How a fall is formed.
     *
     * @param half     half the length of the lip
     * @param bays     where the water has worn the lip back
     * @param slant    how much the lip runs askew of the way the water falls
     * @param winding  how far the lip swings back and forth, {@code swings} and {@code jags} over how many blocks
     * @param cleft    how deep the clefts are that cut into it here and there
     * @param prows    how many rocks part the water for every hundred blocks of lip
     * @param massive  how large those are, and {@code broad} how many of them are broad ones
     * @param steep    how many blocks the cliff rises for each one back
     * @param ledges   how many ledges run along it, and {@code tread} how wide those are
     * @param scree    how much fallen rock lies at its foot
     * @param stacks   how many rocks stand in the basin
     * @param spread   how much wider than the lip the lake behind it gets
     * @param stray    how far that lake lies aside
     */
    private record Form(double half, List<Bay> bays, double slant, double winding, double swings, double jags, double cleft,
                        double prows, double massive, double broad, double steep, int ledges, double tread, double scree, int stacks,
                        double spread, double stray) {
        static Form of(WatercourseTheme theme, Lay lay, SplittableRandom random) {
            Leaning leaning = Leaning.of(theme);
            // Wide high ground gives a long lip, uneven ground breaks it up, and a high fall stands in more steps.
            double length = drawn(leaning.length + 0.6 * (lay.room - 0.85), random);
            double worn = drawn(leaning.worn + 0.25 * (0.5 - lay.steep), random);
            double parted = drawn(leaning.parted + 0.3 * (lay.rough - 0.4), random);
            double upright = drawn(leaning.upright + 0.2 * (lay.steep - 0.5), random);
            double layered = drawn(leaning.layered + 0.25 * (lay.high - 0.5), random);
            double littered = drawn(leaning.littered + 0.2 * (lay.wet - 0.3), random);
            double broken = drawn(0.3 + 0.5 * lay.rough, random);
            double half = 24 + 52 * length;
            double winding = 3 + 14 * broken;
            return new Form(half, bays(half, worn, random), 0.44 * (random.nextDouble() - 0.5), winding, 20 + 32 * random.nextDouble(),
                    9 + 11 * random.nextDouble(), 26 * random.nextDouble() * (0.4 + 0.6 * broken), 0.8 + 7.4 * parted,
                    0.75 + 0.7 * random.nextDouble(), 0.75 * random.nextDouble(), 2.7 * Math.exp(1.75 * upright),
                    (int) Math.round(5.6 * layered + 0.4 * random.nextDouble()), 1.4 + 3.6 * random.nextDouble(), 0.4 + 1.4 * random.nextDouble(),
                    (int) Math.round(10 * littered * random.nextDouble() * (0.5 + half / 90)), 0.25 + 0.5 * random.nextDouble(), 5 + 16 * random.nextDouble());
        }

        /** Something near a leaning: most falls keep close to it, some stray far. */
        private static double drawn(double leaning, SplittableRandom random) {
            return Math.clamp(leaning + 0.38 * (random.nextDouble() + random.nextDouble() - 1), 0.0, 1.0);
        }

        /** One great bay, or several beside each other, with a head of rock left standing out between them now and then. */
        private static List<Bay> bays(double half, double worn, SplittableRandom random) {
            int count = 1 + (int) (random.nextDouble() * random.nextDouble() * half / 12 * Math.max(0, 1.2 - 1.25 * worn));
            double deep = (3 + 29 * worn) * (0.75 + 0.5 * random.nextDouble()) / Math.sqrt(count);
            List<Bay> bays = new ArrayList<>();
            double[] share = new double[count];
            double all = 0;
            for (int k = 0; k < count; k++) all += share[k] = 0.5 + random.nextDouble();
            double from = -half - 6;
            for (int k = 0; k < count; k++) {
                double wide = 2 * (half + 6) * share[k] / all;
                // A single bay seldom lies in the very middle of the lip.
                double aside = count == 1 ? 0.7 * half * (random.nextDouble() - 0.5) : 0;
                bays.add(new Bay(from + wide / 2 + aside, (count == 1 ? 0.8 + 0.45 * random.nextDouble() : 1.05) * wide / 2,
                        deep * (0.6 + 0.8 * random.nextDouble()), 1.5 + 2.2 * random.nextDouble()));
                from += wide;
            }
            if (random.nextDouble() < 0.4) {
                bays.add(new Bay(1.3 * half * (random.nextDouble() - 0.5), 9 + 0.2 * half * random.nextDouble(),
                        -(4 + 9 * random.nextDouble()), 1.3 + random.nextDouble()));
            }
            return List.copyOf(bays);
        }
    }

    // --- the fall itself ---

    /** How far to each side of its middle the line of a lip is worked out. */
    private static final int LINE = 310;
    /** The shortest lip of a fall in the open, in blocks. */
    private static final int LEAST_LIP = 44;
    /** How far below the upper lake its bed is always done. */
    static final int UNDER_LAKE = 10;
    private static final byte LAND = 0;
    private static final byte UPPER = 1;
    private static final byte LOWER = 2;
    /** The furthest distances between the waters and the land are worked out. */
    private static final int FAR = 72;
    /** How far from the falls the basin is always dug out, even where the land has water of its own. */
    private static final int PLUNGE = 9;
    /** How far from the lip rock may lie in either water, beyond what the relief of the falls changes. */
    private static final int CLEAR_OF_LIP = 6;
    /** How deep the basin is on the whole. */
    private static final int LEVEL = 6;
    /** The highest a hollow behind the falls opens above the basin. */
    private static final int HOLLOW = 7;
    /** The key of the relief among those of the course's own falls. */
    private static final int RELIEF = -1;
    /** Up to how far from the upper water its banks are held at its height. */
    private static final double DAM = 2.6;
    /** How much the height of the ground may differ from what was read for it. */
    private static final double DOUBT = 14;

    /** Rock that stands in the water: its middle and size along the lip and across it, and how high it is. */
    private record Rock(double u, double s, double along, double across, double high, long seed) {
        /** How far into the rock a place lies, from 1 in its middle to 0 at its edge; less outside. */
        double inside(double pu, double ps, int x, int z) {
            double part = Math.hypot((pu - u) / along, (ps - s) / across);
            if (part > 1.8) return -1;
            return 1 - part - 0.3 * WatercourseBanks.noise(seed, x / Math.max(3.5, along), z / Math.max(3.5, along))
                    - 0.12 * WatercourseBanks.noise(seed + 5, x / 2.6, z / 2.6);
        }
    }

    /** A colossal fall, worked out once for every column it reaches. */
    static final class Fall {
        final Site site;
        final int above;
        final int below;
        final WatercourseTheme theme;
        /** The cell of the brooks' grid whose course this is. */
        final Cell cell;
        final int minX;
        final int minZ;
        final int maxX;
        final int maxZ;
        final List<Node> nodes = new ArrayList<>();
        final boolean pool;
        final List<WaterfallEffects.Impact> impacts;
        /** Columns of the upper lake and of the lip. */
        final int area;
        final int lip;
        final boolean sound;

        private final long seed;
        private final Form form;
        final double ox;
        final double oz;
        /** Whether it falls into a cave, how wide the hole over that is from its middle, and how low the land around lies. */
        final boolean cave;
        /** The highest land on the way from the falls to where they are seen as a whole. */
        private final int overlook;
        final double hole;
        final int crust;
        private final double half;
        private final double back;
        private final double front;
        /** How far back the lip lies at every block along it, on the whole. */
        private final double[] line = new double[2 * LINE + 2];
        /** The outline of the hole over a cave: how long it is and which way, and how uneven. */
        private final double oval;
        private final double turned;
        private final double uneven;
        private final int width;
        private final int length;
        private final int deep;
        private final byte[] kind;
        /** For each column of a rock in the water, its number counted from 1, and 0 for all others. */
        private final byte[] rock;
        private final List<Rock> rocks = new ArrayList<>();
        private final float[] toUpper;
        private final float[] toLower;
        private final float[] toLand;
        /** How high the ground of a column has to stand at least and may at most. */
        private final float[] low;
        private final float[] high;
        /** Whether anything about a column of land changes, and whether it is part of a cliff. */
        private final boolean[] shaped;
        private final boolean[] bare;
        private final double[][] hollows;
        /** Heights of the ledges of the cliff over the basin, and how wide each is. */
        private final double[][] ledges;
        /** Whether the land has water of its own around each reading. */
        private final boolean[] wet;
        private final int wetWide;
        private final float[] natural;
        private final ConcurrentHashMap<Long, long[]> read = new ConcurrentHashMap<>();

        private Fall(LandGrid land, Site site, Way way) {
            this.site = site;
            above = site.above;
            below = site.below;
            ox = Math.cos(site.out);
            oz = Math.sin(site.out);
            seed = WatercoursePlanner.mix(land.terrain().seed() ^ SALT, site.x, site.z);
            cell = WatercoursePlanner.cellAt(site.x, site.z);
            cave = site.cave;
            SplittableRandom random = new SplittableRandom(seed);
            List<Node> onward = cave ? null : onward(land.terrain(), way);
            pool = onward == null;
            theme = theme(land.terrain(), onward);
            form = Form.of(theme, Lay.of(land, site), random);
            hole = cave ? 21.5 + 0.1 * form.half + 6 * random.nextDouble() : 0;
            // Around a hole the lip follows its rim, over less than half of it or over most of it.
            half = cave ? hole * (0.95 + 1.0 * random.nextDouble()) : form.half;
            back = cave ? 28 + 24 * random.nextDouble() : 54 + 42 * random.nextDouble();
            front = cave ? hole : 28 + 0.16 * half + 17 * random.nextDouble();
            deep = 8 + random.nextInt(6);
            oval = 0.13 * random.nextDouble();
            turned = Math.PI * random.nextDouble();
            // A wide hole is rounder, or it would reach further than the hall below it.
            uneven = Math.min(0.1 + 0.14 * random.nextDouble(), Math.max(0.05, 41 / Math.max(1, hole) - 1 - oval));
            line();
            int reach = cave ? (int) Math.ceil(hole + back) + 38
                    : Math.min(REACH, (int) Math.ceil(Math.max(back + 34, half * (1 + form.spread) + 10)) + 66);
            minX = site.x - reach;
            minZ = site.z - reach;
            maxX = site.x + reach;
            maxZ = site.z + reach;
            width = 2 * reach + 1;
            length = width;
            kind = new byte[width * length];
            rock = new byte[kind.length];
            natural = natural(land);
            wetWide = width / FINE + 2;
            wet = new boolean[wetWide * wetWide];
            for (int i = 0; i < wet.length; i++) {
                wet[i] = land.water(minX + i % wetWide * FINE, minZ + i / wetWide * FINE) != Integer.MIN_VALUE;
            }
            double seen = below;
            for (int v = (int) front + 14; v <= front + 66; v += 8) {
                double u = cave ? -22 : -34;
                seen = Math.max(seen, land.height(site.x + ox * v - oz * u, site.z + oz * v + ox * u));
            }
            overlook = (int) seen;
            draw(random);
            toUpper = distances(UPPER);
            toLower = distances(LOWER);
            toLand = distances(LAND);
            int[] found = count();
            area = found[0];
            lip = found[1];
            sound = lip >= (cave ? 0.9 * half : Math.max(0.9 * half, LEAST_LIP)) && area >= (cave ? 9 : 14) * half;
            int lowest = above;
            for (int c = 0; c < kind.length && cave; c++) {
                double away = Math.hypot(minX + c / length - site.x, minZ + c % length - site.z);
                if (away < 62 + HALL) lowest = Math.min(lowest, (int) natural[c]);
            }
            crust = lowest;
            hollows = cave ? new double[0][] : hollows(random);
            ledges = ledges(random);
            low = new float[kind.length];
            high = new float[kind.length];
            shaped = new boolean[kind.length];
            bare = new boolean[kind.length];
            for (int c = 0; c < kind.length; c++) if (kind[c] == LAND) stand(c);
            weather();
            impacts = impacts();
            nodes(land.terrain(), onward);
        }

        /** The way on from in front of the basin, or null where it leads nowhere. */
        private List<Node> onward(WatercourseTerrain terrain, Way way) {
            for (int r = 44; r <= 60; r += 8) {
                List<Node> nodes = way.from((int) Math.floor(site.x + ox * r), (int) Math.floor(site.z + oz * r), below);
                if (nodes != null && nodes.getLast().level() <= below) return nodes;
            }
            return null;
        }

        /** The theme most of the land around has. */
        private WatercourseTheme theme(WatercourseTerrain terrain, List<Node> onward) {
            int[] votes = new int[WatercourseTheme.values().length];
            for (int v = -72; v <= 40; v += 16) {
                for (int u = -48; u <= 48; u += 24) {
                    int x = (int) Math.floor(site.x + ox * v - oz * u);
                    int z = (int) Math.floor(site.z + oz * v + ox * u);
                    int y = terrain.floor(x, z);
                    if (y < terrain.seaLevel()) continue;
                    votes[WatercourseTheme.of(terrain.biome(x, y, z)).ordinal()]++;
                }
            }
            WatercourseTheme best = WatercourseTheme.TEMPERATE;
            for (WatercourseTheme theme : WatercourseTheme.values()) if (votes[theme.ordinal()] > votes[best.ordinal()]) best = theme;
            if (onward == null || best != WatercourseTheme.TEMPERATE && best != WatercourseTheme.BASALT) return best;
            Node last = onward.getLast();
            boolean sea = terrain.biome(last.x(), last.level(), last.z()).is(net.minecraft.tags.BiomeTags.IS_OCEAN);
            return sea && Math.hypot(last.x() - site.x, last.z() - site.z) < 110 ? WatercourseTheme.COASTAL : best;
        }

        /** The ground of every column, as the readings around it have it. */
        private float[] natural(LandGrid land) {
            float[] natural = new float[kind.length];
            for (int c = 0; c < natural.length; c++) natural[c] = (float) land.height(minX + c / length, minZ + c % length);
            return natural;
        }

        // --- its waters ---

        private double noise(int salt, double x, double z, double wide) {
            return WatercourseBanks.noise(seed + salt, x / wide, z / wide);
        }

        /** How far a place lies along the lip from its middle. */
        private double along(double x, double z) {
            if (cave) return hole * turn(x, z);
            return (z + 0.5 - site.z) * ox - (x + 0.5 - site.x) * oz;
        }

        /** How far a place lies in front of the line of the lip, or behind it where that is negative. */
        private double past(double x, double z) {
            if (cave) {
                double turn = turn(x, z);
                double rim = hole * (1 + oval * Math.cos(2 * (turn - turned)) + uneven * WatercourseBanks.noise(seed + 1, 1.3 * Math.cos(turn) + 9, 1.3 * Math.sin(turn) + 9))
                        + 2.6 * noise(3, x, z, 9) + 1.1 * noise(4, x, z, 3.2);
                return rim - Math.hypot(x + 0.5 - site.x, z + 0.5 - site.z);
            }
            double u = along(x, z);
            double v = (x + 0.5 - site.x) * ox + (z + 0.5 - site.z) * oz;
            double at = Math.clamp(u, -LINE, LINE) + LINE;
            int k = (int) at;
            double line = this.line[k] + (this.line[k + 1] - this.line[k]) * (at - k);
            // Bites and noses, which no straight line would have.
            line += 3.4 * noise(3, x, z, 9) + 1.1 * noise(4, x, z, 3.2);
            return v - line;
        }

        /** Draws the line of the lip: its bays, its slant, how it winds, and the clefts the water has cut into it. */
        private void line() {
            double middle = 0;
            int counted = 0;
            for (int i = 0; i < line.length; i++) {
                double u = i - LINE;
                double back = 0;
                for (Bay bay : form.bays) back += bay.at(u);
                line[i] = Math.clamp(-back + form.slant * Math.clamp(u, -half, half), -44.0, 44.0);
                if (Math.abs(u) > half) continue;
                middle += line[i];
                counted++;
            }
            middle /= counted;
            for (int i = 0; i < line.length; i++) {
                double u = i - LINE;
                line[i] += 1.45 * form.winding * WatercourseBanks.noise(seed + 1, u / form.swings, 0.5)
                        + 0.75 * form.winding * WatercourseBanks.noise(seed + 2, u / form.jags, 0.5) - 0.5 * middle;
                // Here and there the water has cut a cleft far back into the edge.
                line[i] -= form.cleft * Math.max(0, WatercourseBanks.noise(seed + 6, u / 11, 0.5) - 0.45) / 0.55;
            }
        }

        /** Around the hole over a cave: how far a place is turned from the middle of the lip, in radians. */
        private double turn(double x, double z) {
            double dx = x + 0.5 - site.x;
            double dz = z + 0.5 - site.z;
            return Math.atan2(dx * oz - dz * ox, -dx * ox - dz * oz);
        }

        private void draw(SplittableRandom random) {
            double[] along = new double[kind.length];
            double[] past = new double[kind.length];
            for (int c = 0; c < kind.length; c++) {
                int x = minX + c / length;
                int z = minZ + c % length;
                if (theme == WatercourseTheme.BASALT) {
                    // Columns break off whole.
                    int[] middle = BasaltFalls.middle(seed, x, z);
                    x = middle[0];
                    z = middle[1];
                }
                along[c] = along(x, z);
                past[c] = past(x, z);
                kind[c] = water(c, x, z, along[c], past[c]);
            }
            rocks(random);
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] == LAND) continue;
                int x = minX + c / length;
                int z = minZ + c % length;
                for (int i = 0; i < rocks.size(); i++) {
                    if (rocks.get(i).inside(along[c], past[c], x, z) <= 0) continue;
                    kind[c] = LAND;
                    rock[c] = (byte) (i + 1);
                    break;
                }
            }
            landing(past);
            tidy();
        }

        /** Whether a place would be water of the lake or of the basin if nothing stood in them. */
        private byte water(int c, int x, int z, double u, double s) {
            double ground = natural[c];
            double shore = 0.34 * noise(10, x, z, 24) + 0.16 * noise(11, x, z, 9) + 0.05 * noise(12, x, z, 3);
            if (s <= 0) {
                double t = -s / back;
                double wide = half * (1 + (cave ? 0.12 : form.spread) * WatercourseBanks.fade(Math.min(1, t * 2.2)));
                double inside = 1 - Math.pow(Math.abs(u + (cave ? 12 : form.stray) * noise(13, 0, -s, 60)) / wide, 2.6) - Math.pow(t, 2.6);
                // Close to the lip its ends are where they are, further back the lake follows the land.
                double free = Math.min(1, t * 5);
                inside += shore * (0.25 + 0.75 * free);
                inside -= free * (Math.max(0, ground - above - 6) / 13 + Math.max(0, above - 23 - ground) / 12);
                return inside > 0 ? UPPER : LAND;
            }
            if (cave) return LOWER;
            double t = s / front;
            double wide = half + 7 - (half - 16) * WatercourseBanks.fade(Math.min(1, t));
            double inside = 1 - Math.pow(Math.abs(u) / wide, 2.4) - Math.pow(t, 2.4) + shore * Math.min(1, t * 2.5);
            inside -= Math.min(1, t * 1.5) * Math.max(0, ground - below - 26) / 26;
            return inside > 0 ? LOWER : LAND;
        }

        /** Draws the rocks that part the lip, the islands of the lake and what stands in the basin. */
        private void rocks(SplittableRandom random) {
            int prows = (int) Math.floor(form.prows * half / 50 + random.nextDouble());
            for (int tries = 0; tries < 30 && prows > 0; tries++) {
                double u = (2 * random.nextDouble() - 1) * 0.86 * half;
                boolean broad = random.nextDouble() < form.broad;
                double along = Math.max(2.6, form.massive * (broad ? 6 + 5 * random.nextDouble() : 2.6 + 2.4 * random.nextDouble()));
                if (rocks.stream().anyMatch(other -> Math.abs(other.u - u) < other.along + along + 9)) continue;
                double across = along * (1.3 + 0.9 * random.nextDouble());
                // Most of it lies in the lake, and its end stands out over the basin as a cliff.
                double s = -across * (0.45 + 0.4 * random.nextDouble());
                rocks.add(new Rock(u, s, along, across, (broad ? 2.5 : 1) + 2.5 * random.nextDouble(), random.nextLong()));
                prows--;
            }
            int isles = cave ? random.nextInt(2) : (int) ((half + back) / 36 * random.nextDouble() + 0.5);
            for (int i = 0; i < isles; i++) {
                double along = 5 + 8 * random.nextDouble();
                double s = -((cave ? 12 : 24) + along + random.nextDouble() * Math.max(1, back - 44 - along));
                rocks.add(new Rock((2 * random.nextDouble() - 1) * half, s, along, along * (0.6 + 0.4 * random.nextDouble()),
                        1.5 + 2.5 * random.nextDouble(), random.nextLong()));
            }
            int stacks = cave ? 0 : form.stacks;
            for (int i = 0; i < stacks; i++) {
                double wide = 1.8 + 3 * random.nextDouble() * random.nextDouble() + (theme == WatercourseTheme.COASTAL ? 0.8 : 0);
                double s = 13 + random.nextDouble() * (front - 16);
                double tall = theme == WatercourseTheme.COASTAL || theme == WatercourseTheme.SAVANNA ? 3.4 : 1.7;
                rocks.add(new Rock((2 * random.nextDouble() - 1) * 0.8 * half, s, wide, wide * (0.7 + 0.5 * random.nextDouble()),
                        Math.max(2, wide * tall * (0.6 + 0.8 * random.nextDouble())), random.nextLong()));
            }
        }

        /** Sees to it that all the water of the lip falls into the basin. */
        private void landing(double[] past) {
            if (cave) return;
            float[] near = distances(UPPER);
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] == LAND && rock[c] == 0 && past[c] > 0 && near[c] <= 5.5 + 2 * noise(14, minX + c / length, minZ + c % length, 6)
                        && inner(c)) kind[c] = LOWER;
            }
        }

        private boolean inner(int c) {
            int x = c / length;
            int z = c % length;
            return x > 1 && z > 1 && x < width - 2 && z < length - 2;
        }

        /** Takes out scraps: ponds beside the waters, and crumbs of land in them. Only one lake and one basin stay. */
        private void tidy() {
            boolean[] seen = new boolean[kind.length];
            int[] largest = new int[3];
            List<IntArrayList> pieces = new ArrayList<>();
            for (int start = 0; start < kind.length; start++) {
                if (seen[start]) continue;
                byte what = kind[start];
                IntArrayList piece = new IntArrayList();
                piece.add(start);
                seen[start] = true;
                for (int i = 0; i < piece.size(); i++) {
                    int c = piece.getInt(i);
                    for (int d = 0; d < 8; d += 2) {
                        int x = c / length + DX[d];
                        int z = c % length + DZ[d];
                        if (x < 0 || z < 0 || x >= width || z >= length) continue;
                        int n = x * length + z;
                        if (seen[n] || kind[n] != what) continue;
                        seen[n] = true;
                        piece.add(n);
                    }
                }
                pieces.add(piece);
                largest[what] = Math.max(largest[what], piece.size());
            }
            for (IntArrayList piece : pieces) {
                byte what = kind[piece.getInt(0)];
                if (what == LAND ? piece.size() >= 9 : piece.size() == largest[what]) continue;
                int upper = 0;
                for (int c : piece) {
                    for (int d = 0; d < 8; d += 2) {
                        int x = c / length + DX[d];
                        int z = c % length + DZ[d];
                        if (x >= 0 && z >= 0 && x < width && z < length) upper += kind[x * length + z] == UPPER ? 1 : kind[x * length + z] == LOWER ? -1 : 0;
                    }
                }
                byte now = what == LAND ? upper > 0 ? UPPER : LOWER : LAND;
                for (int c : piece) {
                    kind[c] = now;
                    rock[c] = 0;
                }
            }
        }

        private int[] count() {
            int upper = 0;
            int brink = 0;
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != UPPER) continue;
                upper++;
                if (toLower[c] == 1) brink++;
            }
            return new int[]{upper, brink};
        }

        /** How far each column lies from the nearest one of a kind, up to {@link #FAR}. */
        private float[] distances(byte what) {
            return Distances.to(width, length, FAR, c -> kind[c] == what);
        }

        // --- its land ---

        private double[][] ledges(SplittableRandom random) {
            double[][] ledges = new double[form.ledges][];
            // Steps of any height, with ledges between them of which one or two are far broader than the others.
            double[] step = new double[form.ledges + 1];
            double all = 0;
            for (int k = 0; k < step.length; k++) all += step[k] = 0.35 + random.nextDouble();
            double up = 0;
            for (int k = 0; k < ledges.length; k++) {
                up += step[k] / all;
                double much = random.nextDouble();
                ledges[k] = new double[]{(above - below) * up, form.tread * (0.4 + 1.7 * much * much)};
            }
            return ledges;
        }

        /** How high the cliff stands over the basin so far behind its foot. */
        private double cliff(double away, int x, int z) {
            if (away <= 0) return 0;
            // Fallen rock lies at its foot in some places, and in others it rises from the water.
            double heap = form.scree * (1.5 + 5 * Math.max(0, noise(20, x, z, 15) + 0.15));
            double up = Math.min(away * 1.15, heap);
            double left = away - up / 1.15;
            double lean = form.steep * (1 + 0.4 * noise(21, x, z, 12));
            for (int k = 0; k < ledges.length && left > 0; k++) {
                double at = ledges[k][0] + 5 * noise(22 + k, x, z, 30);
                double wide = ledges[k][1] * (1 + 1.5 * noise(32 + k, x, z, 13));
                if (at <= up || wide <= 0.4) continue;
                double run = Math.min(left, (at - up) / lean);
                up += run * lean;
                left -= run;
                double flat = Math.min(left, wide);
                up += 0.35 * flat;
                left -= flat;
            }
            return up + left * lean;
        }

        /** Works out between which heights the ground of a column has to stand. */
        private void stand(int c) {
            int x = minX + c / length;
            int z = minZ + c % length;
            double up = toUpper[c] - 0.6;
            double down = toLower[c] - 0.6;
            double s = past(x, z);
            double bx = x;
            double bz = z;
            if (theme == WatercourseTheme.BASALT) {
                int[] middle = BasaltFalls.middle(seed, x, z);
                bx = middle[0];
                bz = middle[1];
            }
            int ix = (int) bx;
            int iz = (int) bz;
            // Close to the lake the cliff rises at once, so no thin wall holds it.
            double hurry = 1 + 3 * Math.clamp(1 - up / 9, 0.0, 1.0);
            double column = theme == WatercourseTheme.BASALT ? 1.3 * noise(41, ix * 7.7, iz * 7.7, 1) : 0;
            // Beside the falls ravines cut back into the cliff and buttresses stand out between them, or it would go round the pool as one even wall.
            double worn = down + FallWalls.worn(seed + 52, ix, iz, down, above - below) * WatercourseBanks.fade(Math.clamp((up - 4) / 8, 0.0, 1.0));
            // Past the ends of the falls it lies back, more in some places than in others, and comes down in ledges.
            double beyond = cave ? 0 : Math.max(0, Math.abs(along(ix, iz)) - half + 2 + 3 * noise(57, ix, iz, 9));
            double flank = WatercourseBanks.fade(Math.min(1, beyond / 12)) * WatercourseBanks.fade(Math.clamp((up - 4) / 10, 0.0, 1.0));
            worn *= 1 - flank * Math.clamp(0.52 + 0.45 * noise(58, ix, iz, 21), 0.2, 0.75);
            double wall = below + cliff((worn + column) * hurry, ix, iz);
            wall += (FallWalls.ledged(seed, ix, iz, wall) - wall) * flank;
            if (rock[c] != 0) {
                Rock own = rocks.get(rock[c] - 1);
                double top;
                if (own.s > 0) {
                    top = Math.min(below + own.high * (1 + 0.3 * noise(42, x, z, 4)), below + 0.4 + 2.6 * down);
                } else {
                    top = above + own.high * WatercourseBanks.fade(Math.clamp(Math.min(up, down) / 4, 0.0, 1.0))
                            + 0.8 * noise(43, x, z, 5);
                    top = Math.min(top, below + cliff((down + 0.5) * 2.4, ix, iz));
                }
                if (up <= 1.2) top = Math.max(top, above);
                low[c] = high[c] = (float) top;
                shaped[c] = true;
                return;
            }
            double broad = noise(44, x, z, 34);
            double middle = noise(45, x, z, 14);
            if (cave) {
                rim(c, x, z, up, down, broad, middle);
                return;
            }
            // The rim is a low hill, which comes down behind as the land around would.
            double crest = 0.6 + Math.max(0, 2.5 + 5 * broad + 2.5 * middle) * WatercourseBanks.fade(Math.clamp(up / 12, 0.0, 1.0));
            // Here and there a knoll stands on it, so its top doesn't run level from one side of the falls to the other.
            crest += (above - below) / 6.0 * Math.max(0, noise(53, x, z, 23) + 0.3 * middle) * WatercourseBanks.fade(Math.clamp((up - 2) / 10, 0.0, 1.0));
            // Steep below its crest and ever gentler further down, with spurs and hollows, so it runs out in the land.
            double off = Math.max(0, up - 7 - 6 * broad);
            double wide = 50 + 20 * noise(50, x, z, 42) + 9 * noise(51, x, z, 17);
            double left = Math.pow(Math.max(0, 1 - off / Math.clamp(wide, 26.0, 62.0)), 1.75);
            double hill = natural[c] + (above + crest - natural[c]) * left + (left > 0 ? 2.2 * middle * Math.min(1, 3 * left) : 0);
            // A tall one comes down in ledges.
            double tall = WatercourseBanks.fade(Math.clamp((above - natural[c] - 14) / 16, 0.0, 1.0));
            if (tall > 0 && left > 0) hill += (FallWalls.ledged(seed, ix, iz, hill) - hill) * tall * WatercourseBanks.fade(Math.clamp((up - 8) / 12, 0.0, 1.0)) * Math.min(1, 3 * left);
            // Past the ends of the falls the rock comes down in uneven spurs, or the land would break off in one plane along their line.
            double front = 5 + 45 * WatercourseBanks.fade(Math.min(1, beyond / 10));
            double edge = below + cliff(Math.min(worn, front - s) * hurry + column, ix, iz);
            edge += (FallWalls.ledged(seed, ix, iz, edge) - edge) * flank;
            double before = Math.max(0, s - 3 + 6 * noise(54, ix, iz, 19) + 3 * noise(55, ix, iz, 8));
            if (before > 0 && beyond > 0) {
                double spur = above + crest - before * (1.25 + 0.55 * noise(56, x, z, 27)) - 0.35 * before * Math.max(0, 1 - before / 24);
                spur = Math.max(below, FallWalls.ledged(seed, ix, iz, spur));
                // They end before the water of the land, which they would fill otherwise.
                edge = Math.min(edge, below + (spur - below) * WatercourseBanks.fade(Math.clamp((dry(x, z) - 10) / 14, 0.0, 1.0)));
            }
            double least = Math.min(hill, edge);
            double most = Math.min(above + 1.2 + (0.55 + 0.35 * middle) * up + 0.035 * up * up, s > -FAR / 2.0 || down < 30 ? wall + 1 : 999);
            if (down > 34) most = Math.max(most, below + 40 + 3 * down);
            least = Math.min(least, most);
            if (up <= DAM) {
                least = Math.max(least, above);
                most = Math.max(most, above + 0.6);
            }
            if (down <= 1.5) {
                least = Math.max(least, below);
                most = Math.max(most, below + 1);
            }
            low[c] = (float) least;
            high[c] = (float) most;
            shaped[c] = left > 0.01 && least > natural[c] - DOUBT || most < natural[c] + DOUBT || up < 6 || down < 6;
        }

        /** The land around the hole over a cave: it holds the lake, and has come down a few steps along the open rim. */
        private void rim(int c, int x, int z, double up, double down, double broad, double middle) {
            double crest = 0.6 + Math.max(0, 1.2 + 2 * broad + middle) * WatercourseBanks.fade(Math.clamp(up / 10, 0.0, 1.0));
            double off = Math.max(0, up - 5 - 4 * broad);
            double least = above + crest - 0.55 * (1 + 0.5 * middle) * off - 0.012 * off * off;
            double most = above + 1.2 + (0.42 + 0.3 * middle) * up + 0.03 * up * up;
            // Pieces of the rim have slipped, in steps as broad as the noise has them.
            double wide = 3.5 + 5 * Math.max(0, 0.35 + noise(47, x, z, 11));
            double steps = Math.floor((1 - down / wide) * (2.4 + 1.5 * noise(48, x, z, 16)));
            if (steps > 0) most = Math.min(most, natural[c] - 2.2 * steps);
            if (up <= DAM) {
                least = Math.max(least, above);
                most = Math.max(most, above + 0.6);
            } else if (up < 9) {
                most = Math.max(most, above - 0.9 * (up - DAM));
            }
            least = Math.min(least, most);
            low[c] = (float) least;
            high[c] = (float) most;
            shaped[c] = least > natural[c] - DOUBT / 2 && up < 34 || most < natural[c] + DOUBT / 2 && up < 40 || up < 6 || down < 10;
        }

        // --- what the cave below asks ---

        /** Whether a column lies in the hole over a cave, which goes down through the hall to the bed of its lake. */
        boolean hole(int x, int z) {
            if (!cave || !inside(x, z)) return false;
            int c = (x - minX) * length + z - minZ;
            return kind[c] == LOWER || rock[c] != 0 && past(x, z) > 0;
        }

        /** How far a column outside the hole lies from the water in it. */
        double toHole(int x, int z) {
            return cave && inside(x, z) ? toLower[(x - minX) * length + z - minZ] : FAR;
        }

        /** Whether a rock stands at a column, in the lip or in the water. */
        boolean stands(int x, int z) {
            return inside(x, z) && rock[(x - minX) * length + z - minZ] != 0;
        }

        /** Whether a column lies in the hole or right beside it, where falling water may land. */
        boolean wets(int x, int z) {
            if (!cave || x < minX - 2 || z < minZ - 2 || x > maxX + 2 || z > maxZ + 2) return false;
            for (int a = -2; a <= 2; a++) for (int b = -2; b <= 2; b++) if (hole(x + a, z + b)) return true;
            return false;
        }

        /** Whether the rock at a place carries the lake, all the way from the floor of the hall. */
        boolean carries(int x, int z) {
            if (hole(x, z)) return false;
            if (inside(x, z) && toUpper[(x - minX) * length + z - minZ] <= 6) return true;
            return Math.abs(turn(x, z)) * hole < half + 4 + 3 * noise(49, x, z, 8);
        }

        /** The bed of the lake under the hole. */
        int bed(int x, int z) {
            int c = (x - minX) * length + z - minZ;
            return below - (kind[c] == LOWER ? depth(c, x, z) : 1);
        }

        /** How high a column in the hole is open. */
        int sky(int x, int z) {
            return Math.max(above, (int) natural[(x - minX) * length + z - minZ]) + 8;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Fall fall && same(this, fall);
        }

        @Override
        public int hashCode() {
            return site.hashCode();
        }

        /** The ground of a column once it is shaped, or the water over it. */
        private double top(int c) {
            return kind[c] == UPPER ? above : kind[c] == LOWER ? below : shaped[c] ? Math.clamp(natural[c], low[c], high[c]) : natural[c];
        }

        /** Finds where the ground is so steep that no soil stays on it. */
        private void weather() {
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != LAND || !shaped[c] || !inner(c)) continue;
                double own = top(c);
                double fall = 0;
                double wide = 0;
                for (int d = 0; d < 8; d += 2) {
                    int step = DX[d] * length + DZ[d];
                    fall = Math.max(fall, Math.abs(own - top(c + step)));
                    wide = Math.max(wide, Math.abs(own - top(c + 2 * step)));
                }
                double patch = noise(46, minX + c / length, minZ + c % length, 7);
                bare[c] = fall >= 2.1 + 0.7 * patch || wide >= 3.7 + 1.2 * patch;
            }
        }

        // --- the way behind the falls ---

        private double[][] hollows(SplittableRandom random) {
            double[][] found = new double[1 + random.nextInt(2)][];
            for (int i = 0; i < found.length; i++) {
                found[i] = new double[]{(1.4 * random.nextDouble() - 0.7) * half, 7 + 9 * random.nextDouble(), 3.4 + 1.8 * random.nextDouble()};
            }
            return found;
        }

        /** How far into a hollow behind the falls a column lies, or 0 when it isn't in one. */
        private double hollow(int c, int x, int z) {
            if (toLower[c] > 6 || toLand[c] < 2) return 0;
            double u = along(x, z);
            for (double[] hollow : hollows) {
                double off = Math.abs(u - hollow[0]) / hollow[1];
                if (off >= 1) continue;
                double reach = hollow[2] * Math.sqrt(1 - off * off) + 0.8 * noise(23, x, z, 3.3);
                if (toLower[c] <= reach) return reach - toLower[c] + 0.1;
            }
            return 0;
        }

        /** Where the falling water lands, every few blocks along the lip. */
        private List<WaterfallEffects.Impact> impacts() {
            List<WaterfallEffects.Impact> found = new ArrayList<>();
            Direction direction = Math.abs(ox) >= Math.abs(oz) ? ox > 0 ? Direction.EAST : Direction.WEST
                    : oz > 0 ? Direction.SOUTH : Direction.NORTH;
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != LOWER || toUpper[c] != 1) continue;
                int x = minX + c / length;
                int z = minZ + c % length;
                if (found.stream().anyMatch(other -> Math.hypot(other.base().getX() - x, other.base().getZ() - z) < 11)) continue;
                found.add(new WaterfallEffects.Impact(new BlockPos(x, below + 1, z), 11, Math.clamp(above - below, 3, 192), direction));
            }
            return List.copyOf(found);
        }

        // --- the course it belongs to ---

        /** The course from the middle of the basin out to other water, or to the end of the basin where there is none. */
        private void nodes(WatercourseTerrain terrain, List<Node> onward) {
            if (cave) {
                for (int r = -24; r <= 24; r += FINE) {
                    int x = (int) Math.round(site.x + ox * r);
                    int z = (int) Math.round(site.z + oz * r);
                    nodes.add(new Node(x, z, terrain.floor(x, z), below));
                }
                return;
            }
            int to = pool ? 48 : 40;
            for (int r = pool ? 8 : 16; r <= to; r += FINE) {
                int x = (int) Math.round(site.x + ox * r);
                int z = (int) Math.round(site.z + oz * r);
                nodes.add(new Node(x, z, terrain.floor(x, z), below));
            }
            if (onward == null) return;
            nodes.addAll(onward);
            // A course needs some length for its ends, so it runs on into open water where that lies close.
            while (nodes.size() < 9) {
                Node a = nodes.get(nodes.size() - 2);
                Node b = nodes.getLast();
                double way = Math.max(1, Math.hypot(b.x() - a.x(), b.z() - a.z()));
                int x = (int) Math.round(b.x() + FINE * (b.x() - a.x()) / way);
                int z = (int) Math.round(b.z() + FINE * (b.z() - a.z()) / way);
                nodes.add(new Node(x, z, terrain.floor(x, z), b.level()));
            }
        }

        /** Gives the stream that leaves the basin a width that suits so much water. */
        void outflow(float[] half, int[] depth) {
            float broad = 5.5F + 0.04F * (float) this.half;
            for (int i = 0; i < half.length; i++) {
                half[i] = broad;
                depth[i] = 4;
            }
        }

        // --- what other courses ask ---

        /** Whether anything of this fall but the stream that leaves it may lie in a block area. */
        boolean covers(int x0, int z0, int x1, int z1) {
            return minX <= x1 && x0 <= maxX && minZ <= z1 && z0 <= maxZ;
        }

        /** How far a place lies from the waters of this fall and the land shaped for them, and from its stream. */
        double from(int x, int z) {
            double least = Math.hypot(Math.max(0, Math.max(minX - x, x - maxX)), Math.max(0, Math.max(minZ - z, z - maxZ)));
            if (least == 0) {
                int c = (x - minX) * length + z - minZ;
                least = shaped[c] ? 0 : Math.max(1, Math.min(toUpper[c], toLower[c]) - 30);
            }
            for (Node node : nodes) least = Math.min(least, Math.hypot(node.x() - x, node.z() - z));
            return least;
        }

        boolean upper(int x, int z) {
            return inside(x, z) && kind[(x - minX) * length + z - minZ] == UPPER;
        }

        /** The water level at a column, or the least number on land. */
        int water(int x, int z) {
            byte what = inside(x, z) ? kind[(x - minX) * length + z - minZ] : LAND;
            return what == UPPER ? above : what == LOWER ? below : Integer.MIN_VALUE;
        }

        private boolean inside(int x, int z) {
            return x >= minX && z >= minZ && x <= maxX && z <= maxZ;
        }

        /** How strongly the rock of the theme shows at a column, from 1 at the falls and in the cliff to 0. */
        double near(int x, int z) {
            if (!inside(x, z)) return 0;
            int c = (x - minX) * length + z - minZ;
            double away = kind[c] == LOWER ? toUpper[c] : Math.max(0, toLower[c] - 1);
            boolean cliff = bare[c] || kind[c] != LAND;
            return cliff ? Math.clamp((66 - away) / 12, 0.0, 1.0) : 0.7 * Math.clamp((38 - away) / 20, 0.0, 1.0);
        }

        /** How thick the ice lies on the ground of a column by a glacier fall, or 0. */
        private int ice(int x, int z) {
            if (theme != WatercourseTheme.GLACIER || !inside(x, z)) return 0;
            int c = (x - minX) * length + z - minZ;
            if (kind[c] != LAND) return 0;
            // Broken pieces of the shelf lie in the basin, and islands of it in the lake.
            if (rock[c] != 0 && rocks.get(rock[c] - 1).s > 0) return 99;
            double shelf = 6 + form.tread + 6 * noise(60, x, z, 26) + 2.5 * noise(61, x, z, 8) - 0.3 * Math.max(0, toUpper[c] - 7)
                    - 0.12 * Math.max(0, toLower[c] - 26);
            // It ends in the rock where the cliff has come down below it.
            double under = above + 3 - top(c);
            return shelf < 2.5 || under > shelf ? 0 : (int) Math.max(1, shelf - Math.max(0, under));
        }

        /** One block of that ice: old and blue in thin layers, paler between them. */
        private BlockState ice(int x, int y, int z) {
            double layer = noise(62, x + 1.7 * y, z - 1.3 * y, 17) + 0.5 * noise(63, x, y * 3.1 + z, 9);
            return (layer > 0.42 ? Blocks.BLUE_ICE : Blocks.PACKED_ICE).defaultBlockState();
        }

        // --- its columns ---

        /** The nearest water of a column: this fall's, or the stream's that leaves it. */
        WatercourseShape.Probe nearest(WatercourseShape.Probe stream, int x, int z) {
            if (cave) stream = null;
            if (!inside(x, z)) return stream;
            int c = (x - minX) * length + z - minZ;
            if (kind[c] == LAND && !shaped[c]) return stream;
            double inside = kind[c] == LAND ? Math.min(toUpper[c], toLower[c]) - 0.6 : 0.4 - toLand[c];
            // The stream begins in the middle of the basin and runs around what lies there.
            if (rock[c] == 0 && stream != null && stream.inside() <= inside) return stream;
            return new WatercourseShape.Probe(0, inside, true);
        }

        /** How far the nearest water of the land lies from a column, or 24 if there is none that near. */
        private double dry(int x, int z) {
            int i = Math.floorDiv(x - minX, FINE);
            int j = Math.floorDiv(z - minZ, FINE);
            double least = 24;
            for (int a = Math.max(0, i - 3); a <= Math.min(wetWide - 1, i + 4); a++) {
                for (int b = Math.max(0, j - 3); b <= Math.min(wetWide - 1, j + 4); b++) {
                    if (wet[b * wetWide + a]) least = Math.min(least, Math.hypot(minX + a * FINE - x, minZ + b * FINE - z));
                }
            }
            return least;
        }

        private boolean mayBeWet(int x, int z) {
            int i = Math.floorDiv(x - minX, FINE);
            int j = Math.floorDiv(z - minZ, FINE);
            for (int di = -1; di <= 2; di++) {
                for (int dj = -1; dj <= 2; dj++) {
                    int a = i + di;
                    int b = j + dj;
                    if (a >= 0 && b >= 0 && a < wetWide && b < wetWide && wet[b * wetWide + a]) return true;
                }
            }
            return false;
        }

        /** The ground of a column and the surface of the land's own water over it. */
        private long[] own(WatercourseTerrain terrain, int x, int z) {
            return read.computeIfAbsent(WatercourseTerrain.key(x, z),
                    key -> new long[]{terrain.floor(x, z), terrain.surface(x, z)});
        }

        /** The land's own water around the falls, which stays as it is, or null where this fall makes the column. */
        Column standing(WatercourseTerrain terrain, int x, int z, WatercourseTheme theme, long course) {
            if (!inside(x, z) || !mayBeWet(x, z)) return null;
            int c = (x - minX) * length + z - minZ;
            if (kind[c] == UPPER || rock[c] != 0) return null;
            long[] own = own(terrain, x, z);
            if (own[1] <= own[0]) return null;
            if (kind[c] == LAND && low[c] > own[1]) return null;
            if (own[1] != below) return kind[c] == LAND ? Column.NONE : null;
            if (kind[c] == LOWER && (toUpper[c] <= PLUNGE || own[0] > below - depth(c, x, z))) return null;
            return new Column(Kind.OUTLET, below, below - 1, 0, 0, below, below, 0, Integer.MIN_VALUE, 0, 0, theme, true,
                    course);
        }

        /** How deep the basin is at a column: deep in front of the falls, shoaling towards the way out. */
        private int depth(int c, int x, int z) {
            if (cave) {
                double shallow = 5.5 + (deep - 5.5) * (1 - WatercourseBanks.fade(Math.clamp((toUpper[c] - 8) / 16, 0.0, 1.0)));
                return Math.max(3, (int) Math.floor(Math.min(shallow + 0.9 * WatercourseFloor.soft(seed + 28, x, z), 4.4 + 1.4 * toUpper[c])));
            }
            double s = past(x, z);
            // Towards the way out the bed rises to the stream's.
            double out = Math.clamp((s - 0.45 * front) / (0.5 * front), 0.0, 1.0) * Math.clamp(1.4 - Math.abs(along(x, z)) / 22, 0.0, 1.0);
            double washed = 1 - WatercourseBanks.fade(Math.clamp((toUpper[c] - 7) / 16, 0.0, 1.0));
            double most = LEVEL + (deep - LEVEL) * washed + (4 - LEVEL) * out + 0.5 + 0.9 * WatercourseFloor.soft(seed + 28, x, z);
            double shore = Math.min(0.9 + 0.95 * toLand[c], 4.4 + 1.4 * toUpper[c]);
            return Math.max(1, (int) Math.floor(Math.min(most, shore)));
        }

        /** What this fall makes of a column that it is nearest to. */
        Column column(WatercourseTerrain terrain, int x, int z, WatercourseTheme theme, long course) {
            int c = (x - minX) * length + z - minZ;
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
            double excess = Math.min(toUpper[c], toLower[c]) - 0.6;
            // Swamps have puddles where the land reads as dry. Ground under one is filled up, or the water beside it lies open.
            boolean puddle = !cave && low[c] < below && (low[c] > below - 2 || below < terrain.seaLevel());
            float least = puddle ? below : low[c];
            float most = Math.max(high[c], least);
            return new Column(Kind.BANK, !cave && toLower[c] < 34 ? below : above, 0, excess, WatercourseBanks.ease(excess, WatercourseShape.BANK),
                    Math.floor(least), least, 0, Integer.MIN_VALUE, WALL, bare[c] ? 0 : 1, theme, false, course).between(least, most);
        }

        private Column lake(int c, int x, int z, WatercourseTheme theme, long course) {
            double lipward = 1.3 + (toLower[c] - 1) * 0.35;
            double shoreward = 1.1 + 0.6 * toLand[c];
            double open = WatercourseBanks.fade(Math.clamp((Math.min(toLand[c], toLower[c]) - 5) / 16.0, 0.0, 1.0));
            double middle = 3.4 + 4 * open + 0.9 * WatercourseFloor.soft(seed + 27, x, z);
            int depth = toLower[c] <= 1.5 ? 1
                    : Math.clamp((int) Math.floor(Math.min(Math.min(lipward, shoreward), middle)), 1, 8);
            int bed = above - depth;
            double thick = hollow(c, x, z);
            if (thick > 0) {
                bed = Math.max(bed, above - 2);
                int roof = below + HOLLOW + (int) Math.round(2.2 * noise(22, x, z, 4) - 1.1 * Math.max(0, toLower[c] - 1.5));
                // Dry ground a step above the water, open towards the falls and rising unevenly to the back.
                int floor = below + (int) Math.max(0, Math.round(1.5 - 1.1 * thick + 1.2 * noise(33, x, z, 2.4)));
                if (roof >= below + 3 && roof >= floor + 2) {
                    return new Column(Kind.WATER, above, bed, 0, 0, above, above, 0, roof, floor, floor, theme, true, course);
                }
            }
            return Column.water(above, bed, theme, true, course);
        }

        /** The rock that has to stand under a column of the upper lake, so none of it lies over thin air, or null. */
        int[] footing(int x, int z, Column column) {
            if (column.kind() != Kind.WATER || column.level() != above || !upper(x, z)) return null;
            int c = (x - minX) * length + z - minZ;
            int high = (column.recessed() ? column.floor() : column.bed()) - 1;
            int low = column.recessed() ? high - 3 : toLower[c] <= 5 ? below - 3
                    : Math.min(above - 9, (int) Math.floor(natural[c]) - 5);
            return low <= high ? new int[]{low, high} : null;
        }

        // --- its relief ---

        /** Puts the relief of the falls and the rock that lies in both waters into the columns around a chunk. */
        void apply(WatercoursePlanner planner, WatercourseShape shape, Column[][] field, int x0, int z0) {
            int x1 = x0 + field.length - 1;
            int z1 = z0 + field[0].length - 1;
            if (x0 > maxX || z0 > maxZ || x1 < minX || z1 < minZ) return;
            FallRelief relief = null;
            boolean asked = false;
            for (int x = Math.max(x0, minX); x <= Math.min(x1, maxX); x++) {
                for (int z = Math.max(z0, minZ); z <= Math.min(z1, maxZ); z++) {
                    Column column = field[x - x0][z - z0];
                    int c = (x - minX) * length + z - minZ;
                    if (column.kind() != Kind.WATER || kind[c] == LAND
                            || column.level() != (kind[c] == UPPER ? above : below)) continue;
                    double lip = kind[c] == UPPER ? toLower[c] : toUpper[c];
                    if (lip < 12 && !asked) {
                        relief = relief(planner, shape);
                        asked = true;
                    }
                    FallRelief.Face face = relief == null ? null : relief.face(x, z);
                    if (face == null) face = fallen(c, x, z, column);
                    if (face != null) field[x - x0][z - z0] = column.with(face);
                }
            }
        }

        FallRelief relief(WatercoursePlanner planner, WatercourseShape shape) {
            return shape.reliefs.computeIfAbsent(RELIEF, key -> {
                int lowX = maxX, lowZ = maxZ, highX = minX, highZ = minZ;
                for (int c = 0; c < kind.length; c++) {
                    if (kind[c] != UPPER || toLower[c] > 1) continue;
                    lowX = Math.min(lowX, minX + c / length);
                    highX = Math.max(highX, minX + c / length);
                    lowZ = Math.min(lowZ, minZ + c % length);
                    highZ = Math.max(highZ, minZ + c % length);
                }
                Step whole = new Step(RELIEF, true, 1, site.x, site.z, above, below, Style.HORSESHOE, (float) half,
                        (int) half, 0, deep);
                return java.util.Optional.ofNullable(WatercourseRelief.relief(planner, shape, whole,
                        new WatercourseRelief.Area(lowX - 9, lowZ - 9, highX + 9, highZ + 9)));
            }).orElse(null);
        }

        /** Rock fallen from the lip that lies in the basin in heaps, and rock that breaks the shallow water above it. */
        private FallRelief.Face fallen(int c, int x, int z, Column column) {
            boolean lake = kind[c] == UPPER;
            double lip = lake ? toLower[c] : toUpper[c];
            if (lip < CLEAR_OF_LIP || toLand[c] < 2 || column.recessed()) return null;
            if (lip > CLEAR_OF_LIP + (lake ? 14 : 9)) return null;
            double heap = noise(30, x, z, 4.2) + 0.12 * noise(31, x, z, 1.7);
            // Heaps lie together where a piece of the lip came down, with open water between them.
            double group = noise(32, x, z, 14);
            if (group < (lake ? 0.4 : 0.1)) return null;
            double least = lake ? 0.45 + 0.03 * lip : 0.34 + 0.05 * (lip - CLEAR_OF_LIP) - 0.4 * group;
            if (heap < least) return null;
            int high = lake ? heap > least + 0.25 ? 1 : 0 : Math.min(6, (int) Math.floor((heap - least) * 11));
            return FallRelief.Face.rock(column.bed() + 1, column.level() + high, column.level());
        }

        /** Whether another planner found the same fall, for the debug command. */
        static boolean same(Fall a, Fall b) {
            if (a == null || b == null) return a == b;
            return a.site.equals(b.site) && a.theme == b.theme && java.util.Arrays.equals(a.kind, b.kind) && a.impacts.equals(b.impacts)
                    && a.nodes.equals(b.nodes) && a.rocks.equals(b.rocks) && java.util.Arrays.equals(a.low, b.low)
                    && java.util.Arrays.equals(a.high, b.high) && java.util.Arrays.equals(a.bare, b.bare);
        }

        String describe() {
            return String.format(Locale.ROOT, "Colossal %s fall%s at %d %d %d: %d down, lip %d blocks long, lake of %d blocks,"
                            + " %d nodes on to %s, score %.1f", theme.name().toLowerCase(Locale.ROOT), cave ? " into a cave" : "", site.x, above, site.z,
                    above - below, lip, area, nodes.size(), cave ? "a hall" : pool ? "a pool" : "other water", site.score);
        }

        /** Places to see the falls from, as arguments for a teleport command: whole, from the foot and from the lip. */
        List<String> views() {
            if (cave) {
                return List.of(view(hole + 40, -22, Math.max(above + 30, overlook + 8), -hole, above - 14), view(hole + 24, 8, below + 5, -hole, above - 22),
                        view(-hole - 7, 0.4 * half, above + 7, 4, below + 14), view(hole + 12, hole + 2, below + 13, -hole + 4, above - 24));
            }
            return List.of(view(front + 62, -34, Math.max(below + 46, overlook + 8), 0, above - 26), view(front - 4, 9, below + 3, -4, above - 24),
                    view(-9, 0.55 * half, above + 9, 12, below + 14));
        }

        /** From one place in front of the lip to look at another, over the middle of it. */
        private String view(double v, double u, double y, double toV, double toY) {
            double x = site.x + ox * v - oz * u;
            double z = site.z + oz * v + ox * u;
            double tx = site.x + ox * toV;
            double tz = site.z + oz * toV;
            double yaw = Math.toDegrees(Math.atan2(-(tx - x), tz - z));
            double pitch = Math.toDegrees(Math.atan2(y - toY, Math.hypot(tx - x, tz - z)));
            return String.format(Locale.ROOT, "%.0f %.0f %.0f %.0f %.0f", x, y, z, yaw, pitch);
        }
    }

    // --- its blocks ---

    /** Whether a column is ground shaped for a colossal fall. */
    static boolean wall(Column column) {
        return column.kind() == Kind.BANK && column.under() == WALL && column.sheer() == 0;
    }

    /** Whether such ground is part of a cliff, where no soil stays. */
    static boolean bare(Column column) {
        return wall(column) && column.floor() == 0;
    }

    static int raise(Column column, int ground) {
        return Math.max(ground, (int) Math.floor(column.stand() + 0.5));
    }

    static int cut(Column column, int ground) {
        return Math.min(ground, (int) Math.floor(column.top() + 0.5));
    }

    /** Whether a column belongs to one of the colossal falls among some courses. */
    static boolean owns(List<WatercourseShape> shapes, Column column) {
        for (WatercourseShape shape : shapes) {
            if (shape.colossal != null && shape.course.cell().key() == column.course()) return true;
        }
        return false;
    }

    /** Lays the ice shelf over the edge of a glacier fall, with snow on it. */
    private static void freeze(WorldGenLevel level, Fall fall, Column column, BlockPos.MutableBlockPos pos) {
        int x = pos.getX();
        int z = pos.getZ();
        int thick = fall.ice(x, z);
        if (thick == 0) return;
        int y = Math.max(level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG, x, z), (int) column.stand()) + 1;
        while (y > level.getMinY() && !WatercourseFeature.holds(level.getBlockState(pos.set(x, y, z)))) y--;
        boolean snow = !bare(column);
        for (int k = 0; k < thick && y - k > fall.below - 1; k++) {
            BlockState state = level.getBlockState(pos.set(x, y - k, z));
            if (!Waterscape.isTerrain(state) && !Waterscape.isSoil(state) && !state.is(Blocks.SNOW_BLOCK)) break;
            level.setBlock(pos, k == 0 && snow ? Blocks.SNOW_BLOCK.defaultBlockState() : fall.ice(x, y - k, z), Block.UPDATE_CLIENTS);
        }
    }

    /** Lays the rock of a cliff open: no grass and no loose ground on its steps. */
    static void finish(WorldGenLevel level, List<WatercourseShape> shapes, Column column, BlockPos.MutableBlockPos pos) {
        if (!wall(column)) return;
        int x = pos.getX();
        int z = pos.getZ();
        if (column.theme() == WatercourseTheme.GLACIER) {
            for (WatercourseShape shape : shapes) {
                if (shape.colossal != null && shape.course.cell().key() == column.course()) freeze(level, shape.colossal, column, pos);
            }
            pos.set(x, 0, z);
        }
        if (!bare(column)) return;
        int y = Math.max(level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG, x, z), (int) column.stand()) + 1;
        while (y > level.getMinY() && !WatercourseFeature.holds(level.getBlockState(pos.set(x, y, z)))) y--;
        BlockState rock = null;
        for (int k = 1; k <= 6 && rock == null; k++) {
            BlockState under = level.getBlockState(pos.set(x, y - k, z));
            if (Waterscape.isTerrain(under) && !(under.getBlock() instanceof net.minecraft.world.level.block.FallingBlock)) rock = under;
        }
        if (rock == null) rock = Blocks.STONE.defaultBlockState();
        for (int k = 0; k <= 4; k++) {
            BlockState state = level.getBlockState(pos.set(x, y - k, z));
            if (Waterscape.isSoil(state) || state.is(Blocks.SNOW_BLOCK) || state.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
                level.setBlock(pos, rock, Block.UPDATE_CLIENTS);
            }
        }
        pos.set(x, 0, z);
    }
}
