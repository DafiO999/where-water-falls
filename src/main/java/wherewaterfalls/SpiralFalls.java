package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Water that winds down in a spiral, from pool to pool over small falls. Around a rock it rises near the top of a butte
 * and circles down its flanks to the land around. Down a shaft a brook runs into a round hole in level land, winds down
 * along its wall and falls through the throat at the bottom into the caves.
 *
 * <p>Both are the same line: an angle that keeps growing, a distance from the middle that changes with it, and a level
 * that goes down in uneven steps. The outline is bent and lobed, turns lie closer together and further apart, and in
 * places a pool spills over its open side down to the turn below, a whole turn at once. After some of those the turn in
 * between lies dry, as an old bed that has grown over.
 *
 * <p>The world is divided into squares that hold one of them at most. The search reads only the terrain noise and what
 * ranks above it, so a brook that comes near can give way and never the other way round.
 */
final class SpiralFalls {
    /** Size of the squares that hold one spiral at most, and how far its middle stays from their edges. */
    static final int SQUARE = 1024;
    private static final int MARGIN = 128;
    private static final long SALT = 0x53706972616C4661L;
    /** Spacing of the first look at the land, and of the readings everything after it goes by. */
    private static final int COARSE = 32;
    private static final int FINE = 8;
    /** Places of each kind looked at closely in a square, how far around each, and in how many sizes. */
    private static final int TRIES = 4;
    private static final int SHIFT = 16;
    private static final int SIZES = 3;
    /** Directions the land around a place is read in. */
    private static final int RAYS = 24;
    /** The furthest any part of a spiral lies from its middle, banks and all, and the furthest its brook does. */
    static final int REACH = 84;
    static final int LONGEST = REACH + 224;
    /** What {@link Column#sheer} is for the ground a spiral makes, whose height is exactly {@link Column#stand}. */
    static final double GROUND = 4;

    private SpiralFalls() {}

    /** Tells whether nothing that ranks above a spiral comes near one. */
    interface Clear {
        boolean of(Spiral spiral);
    }

    /** The way of the water from the foot of a rock on to other water, or null where it finds none. */
    interface Onward {
        List<Node> from(int x, int z, int level);
    }

    /** Tells whether an underground river can take the water that falls out of a shaft. */
    interface Below {
        boolean fits(UndergroundRiver.Inflow inflow);
    }

    /**
     * The hole at the bottom of a shaft. Its edge is uneven, and the last pool runs over a part of it.
     *
     * @param lipX   the middle of that pool, and how far it reaches
     * @param lake   whether a great lake lies below, and not only the hall a river starts from
     * @param edge   the columns of the hole that water from beside it falls through
     */
    record Throat(long seed, float lipX, float lipZ, float lipRadius, boolean lake, java.util.Set<Long> edge) {
        /** Whether water falls through a column of the hole. */
        boolean pours(int x, int z) {
            return edge.contains(WatercourseTerrain.key(x, z));
        }

        /** Whether a column belongs to the hole around a middle. */
        boolean open(float middleX, float middleZ, float radius, int x, int z) {
            double dx = x + 0.5 - middleX;
            double dz = z + 0.5 - middleZ;
            double r = Math.hypot(dx, dz);
            if (r > 1.35 * radius) return false;
            double round = r < 0.5 ? 0 : 0.3 * WatercourseBanks.noise(seed, 1.7 * dx / r + 5, 1.7 * dz / r + 5);
            return r <= radius * (1 + round);
        }

        /** Whether the last pool would cover a column if it weren't open. */
        boolean pool(int x, int z) {
            return lipRadius + 0.9 * WatercourseBanks.noise(seed + 1, x / 3.2, z / 3.2) > Math.hypot(x + 0.5 - lipX, z + 0.5 - lipZ);
        }
    }

    /**
     * A place for a spiral and its measure.
     *
     * @param shaft whether it goes down into the ground and not around a rock
     * @param level the water level at the outer end of the spiral
     * @param angle the direction of that end from the middle, in degrees
     * @param size  which of the sizes drawn for the place it has
     */
    record Site(int x, int z, boolean shaft, int level, int angle, int size, double score) {}

    /** The sizes drawn for a place. The water is some blocks broader than it has to be, and the turns lie apart by as much. */
    private record Size(double turns, double inner, double spacing, double pitch, double broad) {
        double outer() {
            return inner + turns * spacing;
        }

        double drop() {
            return turns * pitch;
        }

        static Size of(long seed, boolean shaft, int size) {
            var random = new SplittableRandom(WatercoursePlanner.mix(seed ^ SALT, shaft ? 1 : 0, size));
            double turns = shaft ? 1.45 + 0.95 * random.nextDouble() : 1.6 + 1.2 * random.nextDouble();
            double inner = shaft ? 8 + 2.5 * random.nextDouble() : 10.5 + 3.5 * random.nextDouble();
            double spacing = shaft ? 6.9 + 1.3 * random.nextDouble() : 8 + 2.2 * random.nextDouble();
            double pitch = shaft ? 12.5 + 4 * random.nextDouble() : 10.5 + 3 * random.nextDouble();
            double broad = 1 + random.nextDouble();
            return new Size(turns, inner + broad / 2, spacing + broad, pitch, broad);
        }
    }

    // --- where they are ---

    /** Which kind a square holds where its land suits both. */
    private static boolean prefersShaft(long seed, int squareX, int squareZ) {
        return (WatercoursePlanner.mix(seed ^ SALT, squareX, squareZ) >>> 17 & 1) == 0;
    }

    /** The share of squares that may hold a spiral, so that they stay about as rare as great horseshoe falls. */
    private static final double SHARE = 0.55;
    /** How good a place has to be. */
    private static final double LEAST = 10;

    private static boolean wanted(long seed, double more, int squareX, int squareZ) {
        // Fewer are left out once they are found, see FallSpots.
        return new SplittableRandom(WatercoursePlanner.mix(seed ^ SALT, squareX, squareZ + 0x53)).nextDouble() < SHARE * Math.max(1, more);
    }

    /**
     * The places of a square that look right from a few widely spaced readings of the land, best first: knolls and spurs
     * among hills for a rock, and level ground with higher land beside it for a shaft. Each comes with its kind.
     */
    static List<int[]> promising(WatercourseTerrain terrain, int squareX, int squareZ) {
        if (!wanted(terrain.seed(), terrain.settings().common(Setting.SPIRAL, Setting.SPIRAL_COMMON), squareX, squareZ)) return List.of();
        int inner = (SQUARE - 2 * MARGIN) / COARSE + 1;
        int size = inner + 4;
        int x0 = squareX * SQUARE + MARGIN - 2 * COARSE;
        int z0 = squareZ * SQUARE + MARGIN - 2 * COARSE;
        int[] floor = new int[size * size];
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) floor[i * size + j] = terrain.floor(x0 + i * COARSE, z0 + j * COARSE);
        }
        List<int[]> rocks = new ArrayList<>();
        List<int[]> shafts = new ArrayList<>();
        int sea = terrain.seaLevel();
        for (int i = 2; i < size - 2; i++) {
            for (int j = 2; j < size - 2; j++) {
                int here = floor[i * size + j];
                if (here < sea) continue;
                int[] near = new int[8];
                int low = Integer.MAX_VALUE;
                int high = Integer.MIN_VALUE;
                int sum = 0;
                for (int k = 0, a = -1; a <= 1; a++) {
                    for (int b = -1; b <= 1; b++) {
                        if (a == 0 && b == 0) continue;
                        near[k] = floor[(i + a) * size + j + b];
                        sum += near[k++];
                    }
                }
                for (int a = -2; a <= 2; a++) {
                    for (int b = -2; b <= 2; b++) {
                        low = Math.min(low, floor[(i + a) * size + j + b]);
                        high = Math.max(high, floor[(i + a) * size + j + b]);
                    }
                }
                Arrays.sort(near);
                int x = x0 + i * COARSE;
                int z = z0 + j * COARSE;
                int stands = here - near[1];
                if (stands >= 7 && near[1] >= sea - 2 && high - low >= 16) {
                    rocks.add(new int[]{x, z, 0, 2 * Math.min(stands, 26) + Math.min(24, 2 * (here - sum / 8))});
                }
                int uneven = Math.max(near[6], here) - Math.min(near[1], here);
                if (here >= sea + 6 && near[1] >= sea + 2 && uneven <= 11 && high >= here + 3) {
                    shafts.add(new int[]{x, z, 1, 40 - 3 * uneven + Math.min(high - here, 16) + Math.min(here - sea, 30) / 2});
                }
            }
        }
        List<int[]> found = new ArrayList<>();
        boolean shaftFirst = prefersShaft(terrain.seed(), squareX, squareZ);
        for (List<int[]> kind : shaftFirst ? List.of(shafts, rocks) : List.of(rocks, shafts)) {
            kind.sort(Comparator.comparingInt((int[] spot) -> -spot[3]).thenComparingInt(spot -> spot[0])
                    .thenComparingInt(spot -> spot[1]));
            List<int[]> kept = new ArrayList<>();
            for (int[] spot : kind) {
                if (kept.size() == TRIES) break;
                if (kept.stream().noneMatch(other -> Math.max(Math.abs(other[0] - spot[0]), Math.abs(other[1] - spot[1]))
                        <= 2 * COARSE)) kept.add(spot);
            }
            found.addAll(kept);
        }
        return found;
    }

    /** Whether a spiral found at one of some places could come into a block area, its brook included. */
    static boolean near(List<int[]> spots, int minX, int minZ, int maxX, int maxZ) {
        return FallSpots.near(spots, SHIFT + LONGEST, minX, minZ, maxX, maxZ);
    }

    /** Whether the middle of a spiral found at one of some places could lie in a cell. */
    static boolean within(List<int[]> spots, Cell cell) {
        int x = cell.x() * WatercoursePlanner.CELL;
        int z = cell.z() * WatercoursePlanner.CELL;
        for (int[] spot : spots) {
            if (spot[0] + SHIFT >= x && spot[0] - SHIFT < x + WatercoursePlanner.CELL && spot[1] + SHIFT >= z
                    && spot[1] - SHIFT < z + WatercoursePlanner.CELL) return true;
        }
        return false;
    }

    /** The spiral of a square among its {@link #promising} places, or null when none of them holds one. */
    static Spiral find(WatercourseTerrain terrain, List<int[]> spots, Clear clear, Onward onward, Below under) {
        // Places are compared on few readings of the land, and only the best of them on all.
        LandGrid rough = new LandGrid(terrain, 2 * FINE);
        LandGrid land = new LandGrid(terrain, FINE);
        for (int from = 0; from < spots.size(); ) {
            boolean shaft = spots.get(from)[2] == 1;
            List<Site> sites = new ArrayList<>();
            for (; from < spots.size() && spots.get(from)[2] == 1 == shaft; from++) {
                Site best = null;
                int[] spot = spots.get(from);
                for (int dx = -SHIFT; dx <= SHIFT; dx += FINE) {
                    for (int dz = -SHIFT; dz <= SHIFT; dz += FINE) {
                        for (int size = 0; size < SIZES; size++) {
                            Site site = shaft ? shaft(rough, spot[0] + dx, spot[1] + dz, size)
                                    : rock(rough, spot[0] + dx, spot[1] + dz, size);
                            if (site != null && (best == null || site.score > best.score)) best = site;
                        }
                    }
                }
                if (best != null) sites.add(best);
            }
            sites.sort(Comparator.comparingDouble((Site site) -> -site.score).thenComparingInt(Site::x)
                    .thenComparingInt(Site::z));
            for (Site one : sites) {
                Site site = shaft ? shaft(land, one.x, one.z, one.size) : rock(land, one.x, one.z, one.size);
                if (site == null || site.score < LEAST || !suits(terrain, land, site)) continue;
                Spiral spiral = new Spiral(land, site, onward);
                if (spiral.sound && clear.of(spiral) && (!shaft || spiral.falls(terrain, under))) return spiral;
            }
        }
        return null;
    }

    private static long seed(LandGrid land, int x, int z) {
        return WatercoursePlanner.mix(land.terrain().seed() ^ SALT, x, z);
    }

    /** Where the rays that measure a rock's place read the land, as shares of its radius. */
    private static final double[] RINGS = {0.25, 0.55, 0.85, 1.1, 1.35};

    /** The best rock of one size around a middle, or null when the land there doesn't hold one. */
    private static Site rock(LandGrid land, int x, int z, int number) {
        Size size = Size.of(seed(land, x, z), false, number);
        double radius = size.outer();
        double[][] height = new double[RAYS][RINGS.length];
        double low = Double.MAX_VALUE;
        double high = -Double.MAX_VALUE;
        for (int k = 0; k < RAYS; k++) {
            double cos = Math.cos(2 * Math.PI * k / RAYS);
            double sin = Math.sin(2 * Math.PI * k / RAYS);
            for (int s = 0; s < RINGS.length; s++) {
                height[k][s] = land.height(x + cos * radius * RINGS[s], z + sin * radius * RINGS[s]);
                low = Math.min(low, height[k][s]);
                high = Math.max(high, height[k][s]);
            }
        }
        // A rock belongs among hills.
        if (high - low < 13 || high - low > 60) return null;
        Site best = null;
        for (int k = 0; k < RAYS; k++) {
            double foot = Math.min(height[k][3], height[k][4]);
            int level = (int) Math.floor(foot) - 1;
            if (height[k][4] > level + 5 || height[k][3] > level + 6 || level < land.terrain().seaLevel() - 1) continue;
            double fill = 0;
            double cut = 0;
            double share = 0;
            for (int n = 0; n < RAYS; n++) {
                for (int s = 0; s < 4; s++) {
                    double wanted = level + 1 + Math.max(0, 1 - RINGS[s]) * radius / (radius - 0.5 * size.inner) * size.drop();
                    double away = wanted - height[n][s];
                    fill += RINGS[s] * Math.max(0, away);
                    cut += RINGS[s] * Math.max(0, -away);
                    share += RINGS[s];
                }
            }
            fill /= share;
            cut /= share;
            if (fill > 13 || cut > 6) continue;
            double score = 0.3 * Math.min(high - low, 34) - fill - 1.3 * cut + 0.35 * size.drop();
            if (best == null || score > best.score) {
                best = new Site(x, z, false, level, 360 * k / RAYS, number, score);
            }
        }
        return best;
    }

    /** The shaft of one size around a middle, or null when the land there doesn't hold one. */
    private static Site shaft(LandGrid land, int x, int z, int number) {
        // The hall below has to lie well inside a cell of the underground rivers.
        int cell = UndergroundPlanner.CELL;
        if (Math.floorMod(x, cell) < 72 || Math.floorMod(x, cell) > cell - 72 || Math.floorMod(z, cell) < 72
                || Math.floorMod(z, cell) > cell - 72) return null;
        Size size = Size.of(seed(land, x, z), true, number);
        double radius = size.outer();
        double low = Double.MAX_VALUE;
        double high = -Double.MAX_VALUE;
        for (int k = 0; k < RAYS; k++) {
            double angle = 2 * Math.PI * k / RAYS;
            for (double share : new double[]{0.7, 1.05, 1.3}) {
                double height = land.height(x + Math.cos(angle) * radius * share, z + Math.sin(angle) * radius * share);
                low = Math.min(low, height);
                high = Math.max(high, height);
            }
        }
        if (high - low > 9) return null;
        int level = (int) Math.floor(low + 0.25 * (high - low)) - 1;
        if (level - size.drop() < land.terrain().minY() + 80) return null;
        Site best = null;
        for (int k = 0; k < RAYS; k++) {
            double[] brook = brook(land, x, z, radius, level, 360 * k / RAYS);
            if (brook == null) continue;
            double score = brook[2] - 1.2 * (high - low) + 0.3 * size.drop() + 0.05 * Math.min(40, level - land.terrain().seaLevel());
            if (best == null || score > best.score) best = new Site(x, z, true, level, 360 * k / RAYS, number, score);
        }
        return best;
    }

    /** The bend and length of the way a brook could take down to the rim of a shaft from one side and how good that is, or null. */
    private static double[] brook(LandGrid land, int x, int z, double radius, int level, int from) {
        double[] best = null;
        for (int bend = -2; bend <= 2; bend++) {
            double rough = 0;
            double before = 0;
            for (int n = 1; n <= 11; n++) {
                double angle = Math.toRadians(from) + 0.4 * bend * Math.pow(n / 11.0, 1.3);
                double px = x + Math.cos(angle) * (radius + FINE * n);
                double pz = z + Math.sin(angle) * (radius + FINE * n);
                double height = land.height(px, pz);
                // It has to come down to the rim, and not from below or over a hill.
                if (height < level || land.wet(px, pz)) break;
                if (n > 1) rough += Math.max(0, before - height);
                if (rough > 7) break;
                before = height;
                double rise = height - level;
                if (n < 6 || rise < 2 || rise > 30) continue;
                double score = 0.6 * Math.min(rise, 14) + 0.5 * n - rough;
                if (best == null || score > best[2]) best = new double[]{0.4 * bend, n, score};
            }
        }
        return best;
    }

    /** Whether no village, water or land adrift in the air lies at a place. */
    private static boolean suits(WatercourseTerrain terrain, LandGrid land, Site site) {
        Size size = Size.of(seed(land, site.x, site.z), site.shaft, site.size);
        double radius = size.outer();
        for (int k = 0; k < 16; k++) {
            for (double r : new double[]{0, 0.6 * radius, 1.2 * radius}) {
                int x = (int) Math.floor(site.x + Math.cos(Math.PI * k / 8) * r);
                int z = (int) Math.floor(site.z + Math.sin(Math.PI * k / 8) * r);
                if (terrain.nearVillage(x, z) || WaterfallBiomes.floating(terrain.biome(x, site.level, z))) return false;
            }
        }
        int reach = (int) (1.2 * radius) + FINE;
        for (int dx = -reach; dx <= reach; dx += FINE) {
            for (int dz = -reach; dz <= reach; dz += FINE) {
                if (dx * dx + dz * dz <= reach * reach && land.wet(site.x + dx, site.z + dz)) return false;
            }
        }
        return true;
    }

    // --- the spiral itself ---

    private static final byte FREE = 0;
    /** Ground of an exact height. */
    private static final byte FIRM = 1;
    /** Ground that is only built up or cut down where it has to be. */
    private static final byte LOOSE = 2;
    private static final byte WATER = 3;
    /** The hole at the bottom of a shaft, down to the lake below. */
    private static final byte OPEN = 4;
    /** The furthest from its water a spiral looks at itself. */
    private static final int LOOK = 6;
    /** How much solid rock lies under the lowest ground and water around a column. */
    private static final int FOOTING = 6;
    /** How far down ground gets for each block along the ledges, at the most. */
    private static final double RAMP = 0.75;

    /** A place where a pool spills over its open side to the turn below: the middle, half the width, and whether the turn in between is dry. */
    private record Break(int at, double half, boolean dry) {}

    /** A fall: where its lip is along the spiral, how wide it is and its water levels. */
    private record Fall(int at, double x, double z, double half, int above, int below, boolean whole) {}

    /** One spiral, worked out column by column. */
    static final class Spiral {
        final Site site;
        /** The water levels at the top and at the bottom. */
        final int above;
        final int below;
        /** The cell of the brooks' grid whose course this is. */
        final Cell cell;
        final int minX;
        final int minZ;
        final int maxX;
        final int maxZ;
        final List<Node> nodes;
        final List<WaterfallEffects.Impact> impacts;
        final boolean sound;
        /** The hole a shaft ends in, once it is known how deep it goes, or null for a rock. */
        WatercourseShape.Sink sink;

        private final long seed;
        private final Size size;
        private final int sense;
        private final int start;
        /** Degrees the water runs around the middle. */
        private final int length;
        private final int width;
        /** How the outline differs from a circle in each direction. */
        private final double[] outline = new double[361];
        // Along the spiral, by degrees from the turn before its beginning to the turn after its end.
        private final double[] radius;
        private final int[] level;
        private final double[] ramp;
        private final double[] upside;
        private final double[] downside;
        private final double[] rim;
        private final double[] path;
        private final boolean[] dry;
        private final List<Break> breaks = new ArrayList<>();
        private final List<Fall> falls = new ArrayList<>();
        private Throat throat;
        private float wide;
        private final double crag;
        private final double cragWay;
        // By columns.
        private final byte[] kind;
        private final short[] water;
        private final short[] bed;
        private final short[] stand;
        private final short[] top;
        private final short[] base;
        private final float[] away;
        private final float[] fallAway;

        private Spiral(LandGrid land, Site site, Onward onward) {
            this.site = site;
            seed = SpiralFalls.seed(land, site.x, site.z);
            size = Size.of(seed, site.shaft, site.size);
            cell = WatercoursePlanner.cellAt(site.x, site.z);
            var random = new SplittableRandom(WatercoursePlanner.mix(seed, site.size, 77));
            sense = random.nextBoolean() ? 1 : -1;
            length = (int) Math.round(360 * size.turns);
            start = site.shaft ? site.angle : Math.floorMod(site.angle - sense * length, 360);
            outline(random);
            int all = length + 721;
            radius = new double[all];
            level = new int[all];
            ramp = new double[all];
            upside = new double[all];
            downside = new double[all];
            rim = new double[all];
            path = new double[all];
            dry = new boolean[all];
            distances(random);
            breaks(random);
            int drop = levels(random);
            above = site.shaft ? site.level : site.level + drop;
            below = above - drop;
            for (int i = 0; i < all; i++) level[i] = above - level[i];
            widths(random);
            ramps();
            crag = 4 + 7 * random.nextDouble();
            cragWay = 2 * Math.PI * random.nextDouble();
            double furthest = 0;
            for (int i = 0; i <= length; i++) furthest = Math.max(furthest, radius(i) + downside[at(i)]);
            int reach = Math.min(REACH, (int) Math.ceil(furthest) + FLANK + 4);
            minX = site.x - reach;
            minZ = site.z - reach;
            maxX = site.x + reach;
            maxZ = site.z + reach;
            width = 2 * reach + 1;
            kind = new byte[width * width];
            water = new short[width * width];
            bed = new short[width * width];
            stand = new short[width * width];
            top = new short[width * width];
            base = new short[width * width];
            away = new float[width * width];
            fallAway = new float[width * width];
            if (site.shaft) {
                double angle = Math.toRadians(start + sense * length);
                double r = radius(length) - 1.5;
                throat = new Throat(WatercoursePlanner.mix(seed, 3, 4), (float) (site.x + 0.5 + Math.cos(angle) * r),
                        (float) (site.z + 0.5 + Math.sin(angle) * r), (float) tailRadius(), random.nextBoolean(), java.util.Set.of());
                wide = (float) (size.inner - size.broad / 2 - 3.1);
            }
            for (int c = 0; c < kind.length; c++) draw(land, c);
            settle(land);
            if (throat != null) throat = new Throat(throat.seed, throat.lipX, throat.lipZ, throat.lipRadius, throat.lake, edge());
            falls();
            impacts = impacts();
            List<Node> way = site.shaft ? climbs(land) ? brook(land) : null : way(land, onward);
            nodes = way == null ? List.of() : way;
            sound = way != null;
        }

        // --- its line ---

        private void outline(SplittableRandom random) {
            double[] turned = {random.nextDouble() * 2 * Math.PI, random.nextDouble() * 2 * Math.PI, random.nextDouble() * 2 * Math.PI};
            double shift = 0.03 + 0.07 * random.nextDouble();
            double oval = 0.06 + 0.13 * random.nextDouble();
            double lobes = 0.03 + 0.06 * random.nextDouble();
            for (int d = 0; d <= 360; d++) {
                double a = Math.toRadians(d);
                outline[d] = 1 + shift * Math.cos(a - turned[0]) + oval * Math.cos(2 * (a - turned[1]))
                        + lobes * Math.cos(3 * a - turned[2])
                        + 0.1 * WatercourseBanks.noise(seed + 1, 2.2 * Math.cos(a) + 9, 2.2 * Math.sin(a) + 9);
            }
        }

        private double outline(double degrees) {
            double d = degrees - 360 * Math.floor(degrees / 360);
            int i = (int) d;
            return outline[i] + (outline[Math.min(360, i + 1)] - outline[i]) * (d - i);
        }

        private int at(int i) {
            return i + 360;
        }

        /** Turns lie closer together and further apart. */
        private void distances(SplittableRandom random) {
            double phase = 100 * random.nextDouble();
            double r = size.inner;
            // From the end next to the middle outwards. The turn beyond that end stays as near as it is, or closes in.
            for (int n = -360; n <= length + 360; n++) {
                int a = at(site.shaft ? length - n : n);
                if (n < 0) {
                    radius[a] = site.shaft ? size.inner : Math.max(1, size.inner + size.spacing * n / 360);
                    continue;
                }
                radius[a] = r;
                r += size.spacing / 360 * (1 + 0.4 * WatercourseBanks.noise(seed + 2, n / 75.0 + phase, 0.5));
            }
        }

        /** How far the line lies from the middle at a place along it. */
        private double radius(int i) {
            return radius[at(i)] * outline(start + sense * i);
        }

        private void breaks(SplittableRandom random) {
            int from = 80;
            int to = length - 360 - 40;
            double chance = 0.85;
            int last = -1;
            while (from <= to && breaks.size() < 2 && random.nextDouble() < chance) {
                int i = from + random.nextInt(to - from + 1);
                if (last >= 0 && Math.abs(Math.IEEEremainder(i - last, 360)) < 70) break;
                boolean dries = length >= 680 && last < 0 && random.nextDouble() < 0.4;
                breaks.add(new Break(i, 2.2 + size.broad / 2 + 1.5 * random.nextDouble(), dries));
                last = i;
                from = i + 70;
                chance = 0.5;
            }
        }

        /** Whether a place along the spiral lies at a break or below one, with some blocks to spare. */
        private int blocked(int i, double spare) {
            for (Break gap : breaks) {
                for (int turn = 0; turn <= 360; turn += 360) {
                    double off = Math.toRadians(i - gap.at - turn) * radius(i);
                    if (Math.abs(off) < gap.half + spare) return gap.at + turn + (int) Math.ceil(Math.toDegrees((gap.half + spare) / radius(i)));
                }
            }
            return -1;
        }

        /** Works out how far below the top each place of the spiral lies, and returns that of its end. */
        private int levels(SplittableRandom random) {
            double[] arc = new double[length + 1];
            for (int i = 1; i <= length; i++) arc[i] = arc[i - 1] + Math.toRadians(1) * radius(i);
            double whole = arc[length];
            double total = size.drop();
            int down = 0;
            int from = 0;
            int i = 0;
            double long_ = 9 + 4 * random.nextDouble();
            while (true) {
                while (i <= length && arc[i] - arc[from] < long_) i++;
                int free = i <= length ? blocked(i, 3.2) : -1;
                while (free > i) {
                    i = free;
                    free = i <= length ? blocked(i, 3.2) : -1;
                }
                if (i > length || whole - arc[i] < 7) break;
                double half = 7 + 6 * random.nextDouble();
                double target = total * Math.min(1, (arc[i] + half) / (whole - 4));
                int drop = (int) Math.round(target - down + 1.6 * (random.nextDouble() - 0.5));
                if (drop < 2) {
                    long_ += 4;
                    continue;
                }
                drop = Math.min(drop, 7);
                for (int k = from; k < i; k++) level[at(k)] = down;
                down += drop;
                from = i;
                // Some falls follow each other closely, and then the water lies still for a long way.
                long_ = random.nextDouble() < 0.25 ? 5 + 2 * random.nextDouble() : 8 + 13 * random.nextDouble();
            }
            for (int k = from; k <= length + 360; k++) level[at(k)] = down;
            return down;
        }

        private void widths(SplittableRandom random) {
            double phase = 50 * random.nextDouble();
            double narrow = (site.shaft ? 1.35 : 1.55) + size.broad / 2;
            for (int i = -360; i <= length + 360; i++) {
                int a = at(i);
                dry[a] = i < 0 || i > length;
                for (Break gap : breaks) {
                    double lead = Math.toDegrees((gap.half + 2) / radius(Math.clamp(i, 0, length)));
                    if (gap.dry && i > gap.at + lead && i < gap.at + 360 - lead) dry[a] = true;
                }
                rim[a] = 1.1 + 0.8 * WatercourseBanks.noise(seed + 3, i / 13.0, 0.5) + (site.shaft ? 0 : 0.3);
                path[a] = (site.shaft ? 1.9 : 1.0) + (site.shaft ? 0.5 : 1.3) * WatercourseBanks.noise(seed + 4, i / 21.0, 0.5);
                double much = 0.5 + 0.5 * WatercourseBanks.noise(seed + 5, i / 24.0 + phase, 0.5);
                double side = 0.5 + 0.5 * WatercourseBanks.noise(seed + 6, i / 40.0 + phase, 0.5);
                double wide = (site.shaft ? 1.1 : 1.8) * much;
                upside[a] = narrow + wide * side;
                downside[a] = narrow + wide * (1 - side);
                if (dry[a]) {
                    upside[a] = 0.6;
                    downside[a] = 0.9 + 0.5 * much;
                }
            }
            // Pools close up at their lips.
            for (int i = 1; i <= length; i++) {
                if (level[at(i)] == level[at(i - 1)]) continue;
                for (int k = -30; k <= 30; k++) {
                    int a = at(Math.clamp(i + k, 0, length));
                    double off = Math.toRadians(Math.abs(k)) * radius(i);
                    double closes = Math.clamp((off - 0.8) / 4.5, 0.0, 1.0);
                    if (dry[a]) continue;
                    upside[a] = Math.min(upside[a], narrow - 0.1 + (upside[a] - narrow + 0.1) * closes);
                    downside[a] = Math.min(downside[a], narrow - 0.1 + (downside[a] - narrow + 0.1) * closes);
                }
            }
        }

        /** The ground beside the water comes down more slowly than the water does, so one can walk it. */
        private void ramps() {
            ramp[0] = level[0];
            for (int a = 1; a < ramp.length; a++) {
                double along = Math.toRadians(1) * radius(a - 360);
                ramp[a] = Math.max(level[a], ramp[a - 1] - RAMP * along);
            }
        }

        // --- its columns ---

        /** How far the flank of a rock reaches beyond its last turn. */
        private static final int FLANK = 26;

        private int x(int c) {
            return minX + c / width;
        }

        private int z(int c) {
            return minZ + c % width;
        }

        /** How far below its rim the flank of a rock lies some blocks further out: a cliff first, and scree at its foot. */
        private double flank(double off, double rough) {
            double steep = 5.5 + 3.5 * rough;
            return steep * (1 - Math.exp(-off / 2.6)) + 0.85 * off;
        }

        private double off(double x, double z, int i, double blocks) {
            double angle = Math.toRadians(start + sense * i);
            double r = radius(i) + (site.shaft ? -blocks : blocks);
            return Math.hypot(site.x + 0.5 + Math.cos(angle) * r - x, site.z + 0.5 + Math.sin(angle) * r - z);
        }

        private void water(int c, int surface, double inside) {
            kind[c] = WATER;
            water[c] = (short) surface;
            // Until the depths are known this is how far inside the water it lies, in sixteenths.
            bed[c] = (short) Math.round(16 * Math.min(100, inside));
        }

        private void firm(int c, double height) {
            kind[c] = FIRM;
            stand[c] = top[c] = (short) Math.floor(height + 0.5);
        }

        private void draw(LandGrid land, int c) {
            int bx = x(c);
            int bz = z(c);
            double px = bx + 0.5;
            double pz = bz + 0.5;
            double edge = 0.75 * WatercourseBanks.noise(seed + 10, bx / 3.2, bz / 3.2);
            // The pools at both ends are round.
            if (throat != null && throat.open(site.x + 0.5F, site.z + 0.5F, wide, bx, bz)) {
                kind[c] = OPEN;
                return;
            }
            double tail = tailRadius() + 1.3 * edge - off(px, pz, length, 1.5);
            if (throat == null ? tail > 0 : throat.pool(bx, bz)) {
                tail = Math.max(tail, 0.3);
                water(c, below, tail);
                return;
            }
            double head = 3.6 + size.broad / 2 + 1.2 * edge - off(px, pz, 0, -0.6);
            if (head > 0) {
                water(c, above, head);
                return;
            }
            double dx = px - site.x - 0.5;
            double dz = pz - site.z - 0.5;
            double r = Math.hypot(dx, dz);
            double turned = sense * (Math.toDegrees(Math.atan2(dz, dx)) - start);
            turned -= 360 * Math.floor(turned / 360);
            // An uneven line across the stream makes an uneven lip.
            double jag = 1.7 * WatercourseBanks.noise(seed + 11, bx / 2.3, bz / 2.3);
            double shifted = turned + Math.toDegrees(jag / Math.max(4, r));
            int down = site.shaft ? -1 : 1;
            int upper = Integer.MIN_VALUE;
            int lower = Integer.MIN_VALUE;
            int last = site.shaft ? length + 360 : length;
            for (int i = (int) turned - 360; i <= last; i += 360) {
                if (down * (r - radius(i)) >= 0) upper = i;
                else {
                    lower = i;
                    break;
                }
            }
            double past = upper == Integer.MIN_VALUE ? 0 : down * (r - radius(upper));
            double before = lower == Integer.MIN_VALUE ? 0 : down * (radius(lower) - r);
            // The turns as they are at the uneven line.
            int up = upper == Integer.MIN_VALUE ? upper : along(upper, turned, shifted);
            int low = lower == Integer.MIN_VALUE ? lower : along(lower, turned, shifted);
            if (up != Integer.MIN_VALUE && !dry[at(up)] && past < downside[at(up)] + edge) {
                water(c, level[at(up)], downside[at(up)] + edge - past);
                return;
            }
            if (low != Integer.MIN_VALUE && !dry[at(low)] && before < upside[at(low)] + edge) {
                water(c, level[at(low)], upside[at(low)] + edge - before);
                return;
            }
            if (up != Integer.MIN_VALUE && low != Integer.MIN_VALUE) {
                for (Break gap : breaks) {
                    double across = Math.abs(Math.toRadians(upper - gap.at) * r + 0.5 * jag);
                    if (across >= gap.half + 0.4 * edge) continue;
                    double lip = downside[at(gap.at)] + 0.9 + 0.8 * edge - 0.12 * across * across;
                    if (past < lip) water(c, level[at(gap.at)], 0.5 + lip - past);
                    else water(c, level[at(gap.at + 360)], 1 + past - lip);
                    return;
                }
            }
            double uneven = WatercourseBanks.noise(seed + 12, bx / 2.7, bz / 2.7);
            if (lower == Integer.MIN_VALUE) {
                beyond(land, c, upper, past, uneven);
                return;
            }
            double shelf = Math.max(0.6, path[at(lower)] + 0.5 * edge);
            double high = ramp[at(low)] + (uneven > 0.35 ? 1 : 0);
            double inward = before - upside[at(lower)] - shelf;
            if (upper < 0 && site.shaft) {
                rim(land, c, inward, high, uneven);
                return;
            }
            if (upper < 0) {
                summit(c, bx, bz, inward, high, uneven);
                return;
            }
            double ledge = rim[at(upper)] + 0.4 * edge;
            double outward = past - downside[at(upper)] - ledge;
            double from = ramp[at(up)] + (uneven > 0.55 ? 1 : 0);
            if (inward <= 0) firm(c, high);
            else if (outward <= 0) firm(c, from);
            else firm(c, wall(bx, bz, outward / (outward + inward), high, from, outward + inward));
        }

        /** A place along the spiral moved to an uneven line, which never leaves its turn. */
        private int along(int i, double turned, double shifted) {
            return Math.clamp((int) Math.floor(i + shifted - turned + 0.5), -360, length + 360);
        }

        private double tailRadius() {
            return (site.shaft ? 3.6 : 4.6) + size.broad / 2;
        }

        /** The height of the rock between two ledges, some share of the way from the upper to the lower. */
        private double wall(int x, int z, double share, double low, double high, double broad) {
            // In places a cliff, in places a slope, and here and there a step in between.
            double sheer = Math.clamp(0.6 + 0.9 * WatercourseBanks.noise(seed + 13, x / 9.0, z / 9.0), 0.0, 1.0);
            double at = 0.5 + 0.3 * WatercourseBanks.noise(seed + 14, x / 6.0, z / 6.0);
            double cliff = WatercourseBanks.fade(Math.clamp((at - share) * broad / 2.2 + 0.5, 0.0, 1.0));
            double part = (1 - share) * (1 - sheer) + cliff * sheer;
            double rough = 1.4 * WatercourseBanks.noise(seed + 15, x / 2.2, z / 2.2) * Math.min(1, 4 * part * (1 - part));
            // Where the turns come close the lower ledge can lie a little above the upper one.
            return Math.clamp(low + (high - low) * part + rough, Math.min(low, high), Math.max(low, high));
        }

        /** The top of a rock: level ground around the spring, and a crag to one side of it. */
        private void summit(int c, int x, int z, double inward, double shelf, double uneven) {
            if (inward <= 0) {
                firm(c, shelf);
                return;
            }
            double plain = above + 1 + (uneven > 0.3 ? 1 : 0);
            double dx = x + 0.5 - site.x;
            double dz = z + 0.5 - site.z;
            double lean = (dx * Math.cos(cragWay) + dz * Math.sin(cragWay)) / size.inner;
            double rises = crag * (0.75 + 0.6 * lean + 0.45 * WatercourseBanks.noise(seed + 16, x / 4.5, z / 4.5));
            double spring = off(x + 0.5, z + 0.5, 0, 0) - 6;
            double height = Math.min(rises, Math.min(1.5 * (inward - 1.2), 1.4 * spring)) + 1.2 * uneven;
            double at = plain + Math.max(0, height);
            // Before the first turn the water below lies deeper, and the ground rises to the top from there.
            firm(c, Math.min(at, shelf + 3.2 * inward));
        }

        /** The wall over the first turn of a shaft, which goes over into the land around. */
        private void rim(LandGrid land, int c, double inward, double shelf, double uneven) {
            if (inward <= 0) {
                firm(c, shelf);
                return;
            }
            if (inward > RIM) return;
            double natural = land.height(x(c) + 0.5, z(c) + 0.5);
            double steep = 3.4 + 2.2 * WatercourseBanks.noise(seed + 13, x(c) / 9.0, z(c) / 9.0);
            double ledge = 1.2 * WatercourseBanks.noise(seed + 14, x(c) / 3.0, z(c) / 3.0);
            // The last blocks up to the land are a slope one can walk.
            double brow = Math.max(shelf, natural - 2.5);
            double off = (brow - shelf) / steep;
            double open = inward < off ? shelf + steep * inward + ledge : brow + 0.7 * (inward - off) + 0.05 * (inward - off) * (inward - off) + 0.4 * ledge;
            kind[c] = LOOSE;
            top[c] = (short) Math.floor(Math.max(shelf, open) + 0.5);
            stand[c] = (short) Math.floor(Math.min(top[c], Math.min(shelf, above) - 0.7 * inward + 0.5 * uneven + 0.5));
        }

        /** The ground beyond the last turn. */
        private void beyond(LandGrid land, int c, int upper, double past, double uneven) {
            double off = past - downside[at(upper)] - rim[at(upper)];
            double from = ramp[at(upper)];
            if (off <= 0 || site.shaft) {
                firm(c, from + (uneven > 0.55 ? 1 : 0));
                return;
            }
            if (off > FLANK) return;
            double rough = WatercourseBanks.noise(seed + 17, x(c) / 8.0, z(c) / 8.0);
            kind[c] = LOOSE;
            stand[c] = (short) Math.floor(from - flank(off, rough) + 0.9 * uneven + 0.5);
            double open = from + 1 + 0.9 * off + 0.05 * off * off + 1.5 * rough;
            // Around the pool at the foot the ground comes down to that.
            double foot = Math.max(0, off(x(c) + 0.5, z(c) + 0.5, length, 1.5) - tailRadius());
            stand[c] = (short) Math.min(stand[c], below + 1 + (int) (2.8 * foot));
            top[c] = (short) Math.floor(Math.max(stand[c], Math.min(open, below + 1.5 + 1.1 * foot + 0.06 * foot * foot)) + 0.5);
        }

        private int beside(int c, int d) {
            int i = c / width + (d == 0 ? 1 : d == 1 ? -1 : 0);
            int j = c % width + (d == 2 ? 1 : d == 3 ? -1 : 0);
            return i < 0 || j < 0 || i >= width || j >= width ? -1 : i * width + j;
        }

        /** Works out everything that depends on the columns around: depths, what holds the water, and distances. */
        private void settle(LandGrid land) {
            float[] lip = new float[kind.length];
            Arrays.fill(lip, LOOK + 1);
            Arrays.fill(away, LOOK + 1);
            Arrays.fill(fallAway, LOOK + 1);
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != WATER) continue;
                boolean pours = false;
                for (int d = 0; d < 4; d++) {
                    int n = beside(c, d);
                    if (n < 0) continue;
                    if (kind[n] == OPEN) {
                        pours = true;
                    } else if (kind[n] == WATER) {
                        pours |= water[n] < water[c];
                    } else if (kind[n] == FIRM) {
                        stand[n] = top[n] = (short) Math.max(stand[n], water[c]);
                    } else {
                        stand[n] = (short) Math.max(stand[n], water[c]);
                        top[n] = (short) Math.max(top[n], stand[n]);
                        kind[n] = FIRM == kind[n] ? FIRM : LOOSE;
                    }
                }
                for (int di = -LOOK; di <= LOOK; di++) {
                    for (int dj = -LOOK; dj <= LOOK; dj++) {
                        int i = c / width + di;
                        int j = c % width + dj;
                        if (i < 0 || j < 0 || i >= width || j >= width) continue;
                        int n = i * width + j;
                        float far = (float) Math.sqrt(di * di + dj * dj);
                        away[n] = Math.min(away[n], far);
                        if (!pours) continue;
                        fallAway[n] = Math.min(fallAway[n], far);
                        if (kind[n] == WATER && water[n] == water[c]) lip[n] = Math.min(lip[n], far);
                    }
                }
            }
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != WATER) continue;
                double inside = bed[c] / 16.0;
                double deep = Math.min(0.7 + 0.9 * inside, 0.9 + 0.7 * lip[c]) + 0.5 * WatercourseBanks.noise(seed + 18, x(c) / 3.0, z(c) / 3.0);
                bed[c] = (short) (water[c] - Math.clamp((int) Math.floor(deep), 1, 3));
            }
            // Single blocks that stand out of a ledge, or are missing from one, are evened out.
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != FIRM) continue;
                int least = Integer.MAX_VALUE;
                int most = Integer.MIN_VALUE;
                int holds = Integer.MIN_VALUE;
                for (int d = 0; d < 4; d++) {
                    int n = beside(c, d);
                    if (n < 0 || kind[n] == FREE || kind[n] == OPEN) {
                        least = Integer.MIN_VALUE;
                        most = Integer.MAX_VALUE;
                        continue;
                    }
                    int height = kind[n] == WATER ? water[n] : stand[n];
                    if (kind[n] == WATER) holds = Math.max(holds, height);
                    least = Math.min(least, height);
                    most = Math.max(most, height);
                }
                if (least > most) continue;
                stand[c] = top[c] = (short) Math.max(holds, Math.clamp(stand[c], Math.min(least, most), most));
            }
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] == FREE) continue;
                int lowest = (int) Math.floor(land.height(x(c) + 0.5, z(c) + 0.5));
                for (int di = -3; di <= 3; di++) {
                    for (int dj = -3; dj <= 3; dj++) {
                        int i = c / width + di;
                        int j = c % width + dj;
                        if (i < 0 || j < 0 || i >= width || j >= width) continue;
                        int n = i * width + j;
                        if (kind[n] == WATER) lowest = Math.min(lowest, bed[n]);
                        else if (kind[n] == OPEN || site.shaft && Math.max(Math.abs(di), Math.abs(dj)) > 1) continue;
                        else if (kind[n] == FIRM) lowest = Math.min(lowest, stand[n]);
                    }
                }
                // Under a shaft the hall below may begin right under this.
                base[c] = (short) (lowest - (site.shaft ? FOOTING - 1 : FOOTING));
            }
        }

        private void falls() {
            for (int i = 1; i <= length; i++) {
                if (level[at(i)] == level[at(i - 1)] || dry[at(i)]) continue;
                double angle = Math.toRadians(start + sense * i);
                double r = radius(i) + (downside[at(i)] - upside[at(i)]) / 2;
                falls.add(new Fall(i, site.x + 0.5 + Math.cos(angle) * r, site.z + 0.5 + Math.sin(angle) * r,
                        (upside[at(i)] + downside[at(i)]) / 2, level[at(i - 1)], level[at(i)], false));
            }
            for (Break gap : breaks) {
                double angle = Math.toRadians(start + sense * gap.at);
                double r = radius(gap.at) + (site.shaft ? -1 : 1) * (downside[at(gap.at)] + 1.5);
                falls.add(new Fall(gap.at, site.x + 0.5 + Math.cos(angle) * r, site.z + 0.5 + Math.sin(angle) * r, gap.half,
                        level[at(gap.at)], level[at(gap.at + 360)], true));
            }
        }

        private List<WaterfallEffects.Impact> impacts() {
            List<WaterfallEffects.Impact> found = new ArrayList<>();
            for (Fall fall : falls) {
                if (fall.above - fall.below < 3) continue;
                int best = -1;
                double nearest = 5;
                for (int c = 0; c < kind.length; c++) {
                    if (kind[c] != WATER || water[c] != fall.below) continue;
                    double far = Math.hypot(x(c) + 0.5 - fall.x, z(c) + 0.5 - fall.z);
                    if (far >= nearest) continue;
                    boolean lands = false;
                    for (int d = 0; d < 4; d++) {
                        int n = beside(c, d);
                        lands |= n >= 0 && kind[n] == WATER && water[n] == fall.above;
                    }
                    if (!lands) continue;
                    nearest = far;
                    best = c;
                }
                if (best < 0) continue;
                double dx = x(best) - site.x;
                double dz = z(best) - site.z;
                Direction direction = Math.abs(dx) >= Math.abs(dz) ? dx > 0 != site.shaft ? Direction.EAST : Direction.WEST
                        : dz > 0 != site.shaft ? Direction.SOUTH : Direction.NORTH;
                found.add(new WaterfallEffects.Impact(new BlockPos(x(best), fall.below + 1, z(best)),
                        Math.clamp((int) Math.round(2 * fall.half), 1, 13), Math.clamp(fall.above - fall.below, 3, 192), direction));
            }
            return List.copyOf(found);
        }

        // --- the shaft ---

        /** How far the land beside the rim of a shaft is cut and built up. */
        private static final int RIM = 13;
        private java.util.Set<Long> edge() {
            java.util.Set<Long> found = new java.util.HashSet<>();
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] != OPEN) continue;
                for (int d = 0; d < 4; d++) {
                    int n = beside(c, d);
                    if (n >= 0 && kind[n] == WATER) found.add(WatercourseTerrain.key(x(c), z(c)));
                }
            }
            return java.util.Set.copyOf(found);
        }

        /** The highest fall one can swim up. */
        private static final int SWUM = 8;

        /** Whether one can get out of a shaft, from the pool at its bottom to the land around it, without digging or building. */
        private boolean climbs(LandGrid land) {
            boolean[] seen = new boolean[kind.length];
            int[] queue = new int[kind.length];
            int size = 0;
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] == WATER && water[c] == below) {
                    seen[c] = true;
                    queue[size++] = c;
                }
            }
            for (int q = 0; q < size; q++) {
                int c = queue[q];
                if (kind[c] == FREE) return true;
                int height = height(land, c);
                for (int d = 0; d < 4; d++) {
                    int n = beside(c, d);
                    if (n < 0 || seen[n] || kind[n] == OPEN) continue;
                    int up = height(land, n) - height;
                    if (up > (kind[n] == WATER ? SWUM : kind[c] == WATER ? 0 : 1)) continue;
                    seen[n] = true;
                    queue[size++] = n;
                }
            }
            return false;
        }

        private int height(LandGrid land, int c) {
            int natural = (int) Math.floor(land.height(x(c) + 0.5, z(c) + 0.5));
            return kind[c] == WATER ? water[c] : kind[c] == FREE ? natural : Math.clamp(natural, stand[c], top[c]);
        }

        /** Finds out how deep the water falls from the bottom of a shaft, or that there is no room for it below. */
        private boolean falls(WatercourseTerrain terrain, Below under) {
            int fall = 22 + (int) ((seed >>> 9) % 9 + 9) % 9;
            for (int more = 0; more <= 24; more += 6) {
                int floor = below - fall - more;
                if (floor < terrain.minY() + 20) break;
                sink = new WatercourseShape.Sink(site.x + 0.5F, site.z + 0.5F, wide, floor, throat);
                if (under.fits(new UndergroundRiver.Inflow(sink, below))) return true;
            }
            return false;
        }

        /** The course that runs down to the rim of a shaft. */
        private List<Node> brook(LandGrid land) {
            double[] found = SpiralFalls.brook(land, site.x, site.z, size.outer(), site.level, site.angle);
            if (found == null) return null;
            int many = (int) found[1];
            List<Node> nodes = new ArrayList<>();
            int level = Integer.MAX_VALUE;
            for (int n = many; n >= 0; n--) {
                double angle = Math.toRadians(site.angle) + found[0] * Math.pow(n / 11.0, 1.3);
                double r = n == 0 ? radius(0) : Math.max(size.outer(), radius(0)) + FINE * n;
                int x = (int) Math.floor(site.x + 0.5 + Math.cos(angle) * r);
                int z = (int) Math.floor(site.z + 0.5 + Math.sin(angle) * r);
                int ground = land.terrain().floor(x, z);
                level = n == 0 ? above : Math.max(above, Math.min(level, ground - 1));
                nodes.add(new Node(x, z, ground, level));
            }
            return List.copyOf(nodes);
        }

        // --- the course it belongs to ---

        /** The course from the foot of a rock on, or to the rim of a shaft; null where there is none. */
        private List<Node> way(LandGrid land, Onward onward) {
            List<Node> nodes = new ArrayList<>();
            double angle = Math.toRadians(site.angle);
            double r = radius(length) + 1.5;
            int x = (int) Math.floor(site.x + 0.5 + Math.cos(angle) * r);
            int z = (int) Math.floor(site.z + 0.5 + Math.sin(angle) * r);
            nodes.add(new Node(x, z, land.terrain().floor(x, z), below));
            int ox = (int) Math.round(site.x + Math.cos(angle) * (r + 12));
            int oz = (int) Math.round(site.z + Math.sin(angle) * (r + 12));
            List<Node> on = onward.from(ox, oz, below);
            if (on == null) return null;
            for (Node node : on) {
                double far = Math.hypot(node.x() - site.x, node.z() - site.z);
                if (far < r + 5) return null;
                nodes.add(node);
            }
            // A course needs some length for its ends, so it runs on into the open water where that lies close.
            Node last = nodes.getLast();
            Node before = nodes.get(nodes.size() - 2);
            double span = Math.max(1, Math.hypot(last.x() - before.x(), last.z() - before.z()));
            for (int i = 1; nodes.size() < 9; i++) {
                int nx = (int) Math.round(last.x() + (last.x() - before.x()) / span * FINE * i);
                int nz = (int) Math.round(last.z() + (last.z() - before.z()) / span * FINE * i);
                nodes.add(new Node(nx, nz, land.terrain().floor(nx, nz), last.level()));
            }
            return List.copyOf(nodes);
        }

        // --- what other courses ask ---

        /** How much the brook that belongs to this spiral adds to half its width, to be as broad as the spiral. */
        float widen() {
            return (float) size.broad / 2;
        }

        /** How far a place lies from this spiral or its brook, roughly. */
        double from(int x, int z) {
            double least = Math.max(0, Math.hypot(x - site.x, z - site.z) - (maxX - site.x) + FLANK);
            for (Node node : nodes) least = Math.min(least, Math.hypot(x - node.x(), z - node.z()));
            return least;
        }

        private boolean inside(int x, int z) {
            return x >= minX && z >= minZ && x <= maxX && z <= maxZ;
        }

        private int column(int x, int z) {
            return (x - minX) * width + z - minZ;
        }

        /** The nearest water of a column: this spiral's, or that of the brook that belongs to it. */
        WatercourseShape.Probe nearest(WatercourseShape.Probe stream, int x, int z) {
            if (!inside(x, z)) return stream;
            int c = column(x, z);
            if (kind[c] == FREE) return stream;
            if (kind[c] == WATER || kind[c] == OPEN) return new WatercourseShape.Probe(0, -2, true);
            double off = away[c] - 0.6;
            if (kind[c] == LOOSE && stream != null && stream.inside() < Math.max(1.5, off)) return stream;
            return new WatercourseShape.Probe(0, off, true);
        }

        /** Whether a place lies so close to this spiral that no other water may lie there. */
        boolean reaches(int x, int z) {
            return Math.hypot(x - site.x, z - site.z) < size.outer() + 14;
        }

        /** Whether this spiral, and not its brook, makes a column. */
        boolean owns(int x, int z) {
            return inside(x, z) && kind[column(x, z)] != FREE;
        }

        boolean wet(int x, int z) {
            return inside(x, z) && kind[column(x, z)] == WATER;
        }

        int levelAt(int x, int z) {
            return water[column(x, z)];
        }

        /** How close a column is to a fall, from 1 at its lip down to 0. */
        double near(int x, int z) {
            return inside(x, z) ? 1 - fallAway[column(x, z)] / (LOOK - 1) : 0;
        }

        /** What this spiral makes of a column. */
        Column column(int x, int z, WatercourseTheme theme, long course) {
            int c = column(x, z);
            if (kind[c] == WATER) return Column.water(water[c], bed[c], theme, false, course);
            // The bed and the water of the lake below, which the water falls into where the last pool runs over.
            if (kind[c] == OPEN) return Column.water(sink.floor(), sink.floor() - 2, theme, false, course);
            // The water that has to stay in its place next to it is the lowest around.
            int beside = stand[c];
            for (int d = 0; d < 4; d++) {
                int n = beside(c, d);
                if (n >= 0 && kind[n] == WATER) beside = Math.min(beside, water[n]);
            }
            return new Column(Kind.BANK, beside, base[c], Math.max(0, away[c] - 0.6), 0, stand[c], stand[c], top[c], GROUND,
                    Integer.MIN_VALUE, 0, 0, theme, false, course, null);
        }

        /** The rock that has to stand under a column of this spiral's water, or null. */
        int[] footing(int x, int z) {
            if (!wet(x, z)) return null;
            int c = column(x, z);
            return new int[]{base[c], bed[c] - 1};
        }

        // --- its relief ---

        /** Puts the reliefs of the falls into the columns around a chunk. */
        void apply(WatercoursePlanner planner, WatercourseShape shape, Column[][] field, int x0, int z0) {
            int x1 = x0 + field.length - 1;
            int z1 = z0 + field[0].length - 1;
            if (x0 > maxX || z0 > maxZ || x1 < minX || z1 < minZ) return;
            for (int f = 0; f < falls.size(); f++) {
                WatercourseRelief.Area area = area(f);
                if (!area.meets(x0, z0, x1, z1)) continue;
                FallRelief relief = relief(planner, shape, f);
                if (relief == null) continue;
                Fall fall = falls.get(f);
                for (int x = Math.max(x0, area.x0()); x <= Math.min(x1, area.x1()); x++) {
                    for (int z = Math.max(z0, area.z0()); z <= Math.min(z1, area.z1()); z++) {
                        FallRelief.Face face = relief.face(x, z);
                        Column column = field[x - x0][z - z0];
                        if (face == null || column.kind() != Kind.WATER || !wet(x, z)
                                || column.level() != fall.above && column.level() != fall.below) continue;
                        field[x - x0][z - z0] = column.with(face);
                    }
                }
            }
        }

        private WatercourseRelief.Area area(int f) {
            Fall fall = falls.get(f);
            int reach = (int) Math.ceil(fall.half) + 5;
            int x = (int) Math.floor(fall.x);
            int z = (int) Math.floor(fall.z);
            return new WatercourseRelief.Area(x - reach, z - reach, x + reach, z + reach);
        }

        int reliefs() {
            return falls.size();
        }

        FallRelief relief(WatercoursePlanner planner, WatercourseShape shape, int f) {
            Fall fall = falls.get(f);
            if (fall.above - fall.below < FallRelief.LOWEST) return null;
            return shape.reliefs.computeIfAbsent(-1 - f, key -> {
                Step step = new Step(key, true, 1, (int) Math.floor(fall.x), (float) Math.floor(fall.z), fall.above, fall.below,
                        fall.whole ? Style.CURTAIN : Style.CASCADE, (float) fall.half, 0, 0, 2);
                return java.util.Optional.ofNullable(WatercourseRelief.relief(planner, shape, step, area(f)));
            }).orElse(null);
        }

        /** Whether another planner found the same spiral, for the debug command. */
        static boolean same(Spiral a, Spiral b) {
            if (a == null || b == null) return a == b;
            return a.site.equals(b.site) && a.nodes.equals(b.nodes) && a.impacts.equals(b.impacts) && Arrays.equals(a.kind, b.kind)
                    && Arrays.equals(a.water, b.water) && Arrays.equals(a.bed, b.bed) && Arrays.equals(a.stand, b.stand)
                    && Arrays.equals(a.top, b.top) && java.util.Objects.equals(a.sink, b.sink);
        }

        String describe() {
            StringBuilder text = new StringBuilder();
            for (Break gap : breaks) {
                text.append(text.isEmpty() ? "" : ", ").append(level[at(gap.at)] - level[at(gap.at + 360)]).append(gap.dry ? " over a dry turn" : "");
            }
            String under = !site.shaft ? "" : throat.lake ? ", a great lake " + (below - sink.floor()) + " below"
                    : ", an underground river " + (below - sink.floor()) + " below";
            return String.format(java.util.Locale.ROOT, "Spiral %s at %d %d %d: %d down in %.1f turns, %d falls, a whole turn at once: %s,"
                            + " %d blocks across%s, score %.1f", site.shaft ? "down a shaft" : "around a rock", site.x, above, site.z,
                    above - below, length / 360.0, falls.size() - breaks.size(), text.isEmpty() ? "nowhere" : text,
                    2 * (int) Math.round(radius(site.shaft ? 0 : length)), under, site.score);
        }

        /** Where to stand to see it: from a distance, from close by and from above. */
        List<String> views() {
            if (!site.shaft) return List.of(view(95, 14), view(48, 10), view(26, 48));
            return List.of(look(75, above + 45, above - 8), look(30, above + 34, above - 14), look(4, below + 4, above - 4),
                    look(13, sink.floor() + 3, below - 9), look(-14, above - 6, below + 4));
        }

        /** A place some blocks from the middle, on the side of the last break or the end, from which to look over the middle at a height. */
        private String look(double back, double high, double at) {
            double way = Math.toRadians(start + sense * (length + 180));
            double x = site.x + 0.5 + Math.cos(way) * back;
            double z = site.z + 0.5 + Math.sin(way) * back;
            double far = Math.max(6, Math.abs(back) + (Math.abs(back) < 20 ? 8 : 0));
            return String.format(java.util.Locale.ROOT, "%.1f %.0f %.1f %.0f %.0f", x, high, z,
                    Math.toDegrees(Math.atan2(Math.cos(way), -Math.sin(way))) + (back < 0 ? 180 : 0), Math.toDegrees(Math.atan2(high - at, far)));
        }

        /** A place outside to see it from, as arguments for a teleport command. */
        private String view(double back, double up) {
            double way = Math.toRadians(breaks.isEmpty() ? site.angle : start + sense * breaks.getFirst().at);
            double x = site.x + Math.cos(way) * back;
            double z = site.z + Math.sin(way) * back;
            double middle = (above + below) / 2.0;
            double y = middle + up;
            return String.format(java.util.Locale.ROOT, "%.0f %.0f %.0f %.0f %.0f", x, y, z,
                    Math.toDegrees(Math.atan2(-(site.x - x), site.z - z)), Math.toDegrees(Math.atan2(y - middle, back)));
        }
    }

    // --- its ground ---

    /** Whether a column is ground a spiral makes. */
    static boolean ground(Column column) {
        return column.kind() == Kind.BANK && column.sheer() == GROUND;
    }

    /** Whether a spiral makes a column. */
    static boolean owns(List<WatercourseShape> shapes, int x, int z) {
        for (WatercourseShape shape : shapes) if (shape.spiral != null && shape.spiral.owns(x, z)) return true;
        return false;
    }

    /** The highest block of its ground, where {@code ground} is the highest there was. */
    static int height(Column column, int ground) {
        return (int) Math.clamp(ground, column.stand(), column.top());
    }

    /** Builds a column of a spiral's ground, whose rock shows where it stands above the ground beside it. */
    static void build(WorldGenLevel level, Column[][] field, int fx, int fz, BlockPos.MutableBlockPos pos, int top, List<int[]> held) {
        Column column = field[fx][fz];
        int x = pos.getX();
        int z = pos.getZ();
        int ground = top;
        BlockState surface = level.getBlockState(pos.setY(ground));
        while ((!WatercourseFeature.holds(surface) || WaterfallCanopy.foliage(surface)) && ground > level.getMinY()) {
            surface = level.getBlockState(pos.setY(--ground));
        }
        int height = height(column, ground);
        for (int[] range : held) height = Math.max(height, range[1]);
        boolean shaped = height != ground;
        if (height < top) WatercourseFeature.clearAbove(level, pos, height + 1, top);
        // The lowest ground right beside it, which is how far down its side shows.
        int side = height;
        int[][] offsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] offset : offsets) {
            Column beside = field[fx + offset[0]][fz + offset[1]];
            if (beside.kind() == Kind.WATER) side = Math.min(side, beside.bed());
            else if (ground(beside)) side = Math.min(side, height(beside, ground));
        }
        int drop = height - side;
        boolean soft = Waterscape.isSoil(surface) || surface.is(BlockTags.SAND) || surface.is(Blocks.GRAVEL)
                || surface.is(Blocks.SNOW_BLOCK);
        double patch = WatercourseBanks.noise(level.getSeed() ^ SALT, x / 4.0, z / 4.0);
        // Soil stays on ledges, and thins out where the ground gets steep.
        int soil = !soft ? 0 : drop <= 1 ? 3 : drop <= 3 ? 1 : patch > 0.1 ? 1 : 0;
        boolean loose = surface.getBlock() instanceof FallingBlock;
        if (loose && drop > 1) soil = 0;
        BlockState under = Waterscape.isSoil(surface) ? Blocks.DIRT.defaultBlockState() : surface;
        for (int y = (int) column.bed(); y <= height; y++) {
            BlockState state = level.getBlockState(pos.setY(y));
            boolean holds = WatercourseFeature.holds(state) && !(state.getBlock() instanceof FallingBlock);
            BlockState now = null;
            if (shaped && y > height - soil) now = y == height ? surface : under;
            else if (y >= side - 1 && drop > 1 && (!holds || Waterscape.isSoil(state) || WatercourseTheme.bandable(state))) {
                now = rock(level, column, x, y, z, surface);
            } else if (!holds || y > ground - 4 && shaped && Waterscape.isSoil(state)) now = rock(level, column, x, y, z, surface);
            if (now != null && now != state) level.setBlock(pos, now, Block.UPDATE_CLIENTS);
        }
    }

    /** The rock a spiral shows: that of the land, in the look its theme gives cuts and faces. */
    private static BlockState rock(WorldGenLevel level, Column column, int x, int y, int z, BlockState surface) {
        long seed = level.getSeed();
        WatercourseTheme theme = column.theme();
        int drift = WatercourseTheme.drift(seed, x, z);
        BlockState natural = WatercourseDecoration.natural(surface);
        return switch (theme) {
            case TEMPERATE -> TemperateLook.of(seed, column.course()).rock(seed, x, y, z, drift);
            case SAVANNA -> SavannaGround.look(seed, column.course()).rock(x, y, z);
            case ALPINE, GLACIER -> IceFalls.face(column, seed, x, y, z, natural);
            default -> {
                BlockState band = theme.band(seed, y + drift);
                yield band != null ? band : natural;
            }
        };
    }
}
