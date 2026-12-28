package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import wherewaterfalls.HorseshoeLakes.Lake;
import wherewaterfalls.HorseshoeLakes.Site;
import wherewaterfalls.Watercourse.Cell;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * Finds places for ring falls and draws their outlines. Where a {@link HorseshoeLakes great horseshoe} follows a bowl the
 * land already has, a ring is sunk into level high ground close to low water: the lip runs nearly all the way round and
 * only a narrow cleft leads the water out. Some are round, others are long, lobed, pinched towards the way out or wound
 * like a shell, so that one end of the lip reaches past the other. Wide ones may hold an island with a second, smaller
 * ring fall in it.
 *
 * <p>Everything but the outline is that of a great horseshoe: its lake, islands, relief, banks and the stream that
 * leaves it. A ring gives way to rivers, villages, great horseshoes and cliff rivers, and brooks give way to a ring.
 */
final class RingFalls {
    /** Size of the squares that hold one ring at most, and how far its middle stays from their edges. */
    static final int SQUARE = 1024;
    private static final int MARGIN = 176;
    private static final long SALT = 0x52696E6746616C6CL;
    private static final long OUTLINE = 0x4F75746C696E6552L;
    /** Spacing of the first look at the land, and of the readings everything after it goes by. */
    private static final int COARSE = 64;
    private static final int ROUGH = 16;
    private static final int FINE = 8;
    /** Places looked at closely in a square, at the most, and how far a ring may lie from the place it was looked for at. */
    private static final int TRIES = 3;
    private static final int SHIFT = 32;
    /** The same once the close look has moved it a little more. */
    private static final int MOST_SHIFT = SHIFT + FINE;

    private static final int LEAST_DROP = 11;
    private static final int MOST_DROP = 32;
    /** The smallest and the largest radius a ring may have. */
    private static final int LEAST_RADIUS = 14;
    private static final int MOST_RADIUS = 40;
    private static final int RAYS = 48;
    /** How far below the lake the ground around the lip may lie, and how far above it. */
    private static final double UNDER = 6;
    private static final double OVER = 9;
    /** Rays that may lack water for a ring to be tried: the way out and a few more. */
    private static final int LACKING = 8;
    /** How far from the ring the water in front may lie, and how high the land between may stand above the lake. */
    private static final int WAY = 76;
    private static final int CANYON = 7;
    /** The least a place has to score. */
    private static final double GOOD = 24;
    /** How much worse it may score when it is only read roughly, and how many of those are read closely. */
    private static final double LESS = 3;
    private static final int CLOSELY = 2;
    /** How wide the lake around a ring gets, away from the way out, and beside it. */
    private static final int WIDEST = 58;
    private static final int LEAST_WIDE = 6;
    /** How far any of this reaches from the middle at the most, banks and all. */
    private static final int REACH = 144;
    /** The least of the circle the lip takes, in degrees, and the widest gap in it besides the way out. */
    private static final int CLOSED = 275;
    private static final int GAP = 26;

    private RingFalls() {}

    // --- where they lie ---

    /** The places of a square where high level ground lies close to low water, each with the level of that water. */
    static List<int[]> promising(WatercourseTerrain terrain, int squareX, int squareZ) {
        int around = 2;
        int inner = (SQUARE - 2 * MARGIN) / COARSE + 1;
        int size = inner + 2 * around;
        int x0 = squareX * SQUARE + MARGIN - around * COARSE;
        int z0 = squareZ * SQUARE + MARGIN - around * COARSE;
        int[][] floor = new int[size][size];
        int[][] water = new int[size][size];
        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                int x = x0 + i * COARSE;
                int z = z0 + j * COARSE;
                floor[i][j] = terrain.floor(x, z);
                water[i][j] = terrain.water(x, z) ? terrain.surface(x, z) : Integer.MIN_VALUE;
            }
        }
        List<int[]> found = new ArrayList<>();
        for (int i = around; i < size - around; i++) {
            for (int j = around; j < size - around; j++) {
                int low = Integer.MIN_VALUE;
                for (int a = -around; a <= around; a++) {
                    for (int b = -around; b <= around; b++) {
                        if (a * a + b * b <= 5) low = Math.max(low, water[i + a][j + b]);
                    }
                }
                if (low == Integer.MIN_VALUE) continue;
                int[] high = new int[9];
                for (int k = 0; k < 9; k++) high[k] = floor[i + k / 3 - 1][j + k % 3 - 1] - low;
                Arrays.sort(high);
                // Two or three sides may lie low, as the way out has to lead somewhere.
                if (high[4] < LEAST_DROP - 1 || high[3] > MOST_DROP + 6) continue;
                int rough = high[7] - high[3];
                if (rough > 30) continue;
                found.add(new int[]{x0 + i * COARSE, z0 + j * COARSE, low, rough + 2 * Math.max(0, LEAST_DROP + 4 - high[3])});
            }
        }
        found.sort(Comparator.comparingInt((int[] spot) -> spot[3]).thenComparingInt(spot -> spot[0])
                .thenComparingInt(spot -> spot[1]));
        return List.copyOf(found.subList(0, Math.min(TRIES, found.size())));
    }

    /** Whether a ring found at one of some places could reach into a block area. */
    static boolean near(List<int[]> spots, int minX, int minZ, int maxX, int maxZ) {
        return FallSpots.near(spots, MOST_SHIFT + REACH, minX, minZ, maxX, maxZ);
    }

    /** Whether the middle of a ring found at one of some places could lie in a cell. */
    static boolean within(List<int[]> spots, Cell cell) {
        return FallSpots.within(spots, MOST_SHIFT, cell);
    }

    /** Whether a ring, or null, has water or banks in a block area. */
    static boolean covers(Lake ring, int minX, int minZ, int maxX, int maxZ) {
        return ring != null && ring.minX <= maxX && minX <= ring.maxX && ring.minZ <= maxZ && minZ <= ring.maxZ;
    }

    /** Whether the stream that leaves a great fall keeps to the way that was planned for it: a ring's cleft is narrow. */
    static boolean straight(Lake great) {
        return great != null && great.form != null;
    }

    /**
     * Takes glow lichen away that hangs over the basin of a ring. Water that runs off a ledge of the falls would stop on it
     * in mid-air. Returns how many blocks that took.
     */
    static int scour(List<WatercourseShape> shapes, LevelChunk chunk, BlockPos.MutableBlockPos pos, WatercourseFeature.Column column) {
        int cleared = 0;
        for (WatercourseShape shape : shapes) {
            Lake ring = shape.great;
            if (!straight(ring) || column.course() != shape.course.cell().key() || column.level() != ring.below) continue;
            for (int y = ring.below + 1; y <= ring.above; y++) {
                if (!chunk.getBlockState(pos.setY(y)).is(Blocks.GLOW_LICHEN)) continue;
                chunk.setBlockState(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_SKIP_ON_PLACE);
                cleared++;
            }
        }
        return cleared;
    }

    /** The ring fall of a square among its {@link #promising} places, or null when none of them holds one. */
    static Lake find(WatercourseTerrain terrain, List<int[]> spots, int squareX, int squareZ, HorseshoeLakes.Clear clear) {
        LandGrid rough = new LandGrid(terrain, ROUGH);
        LandGrid land = new LandGrid(terrain, FINE);
        List<Site> places = new ArrayList<>();
        for (int[] spot : spots) places.addAll(look(rough, rough, spot[0], spot[1], spot[2], SHIFT, ROUGH, GOOD - LESS, 0));
        places.sort(BEST);
        List<Site> sites = new ArrayList<>();
        for (Site place : places.subList(0, Math.min(CLOSELY, places.size()))) {
            if (suits(terrain, rough, place)) {
                sites.addAll(look(land, rough, place.x(), place.z(), place.below(), FINE, FINE, GOOD, place.radius()));
            }
        }
        sites.sort(BEST);
        for (Site site : sites) {
            if (!suits(terrain, land, site) || !clear.of(site.x(), site.z(), site.radius() + 40)) continue;
            long seed = WatercoursePlanner.mix(terrain.seed() ^ SALT, site.x(), site.z());
            Lake ring = new Lake(land, site, seed, WIDEST, new Form(site, seed));
            boolean within = ring.minX >= squareX * SQUARE && ring.maxX < (squareX + 1) * SQUARE
                    && ring.minZ >= squareZ * SQUARE && ring.maxZ < (squareZ + 1) * SQUARE;
            // Whatever comes near looks for it no further off than this.
            within &= site.x() - ring.minX <= REACH;
            if (ring.sound && within && clear.of(site.x(), site.z(), site.x() - ring.minX - WatercourseShape.BANK)) return ring;
        }
        return null;
    }

    private static final Comparator<Site> BEST = Comparator.comparingDouble((Site site) -> -site.score())
            .thenComparingInt(Site::x).thenComparingInt(Site::z).thenComparingInt(Site::radius);
    /** How far beyond the lip the land is read when a place is judged. */
    private static final int BEHIND = 28;

    /** How much the radii of two places for a ring at one spot differ at least. */
    private static final int UNLIKE = 5;

    /**
     * The best rings around a place, at most two and of unlike size, among those that score enough.
     *
     * @param far    the land further off
     * @param radius the radius to look for, or 0 to take what the ground around each middle has room for
     */
    private static List<Site> look(LandGrid land, LandGrid far, int nearX, int nearZ, int below, int shift, int step, double least, int radius) {
        List<Site> found = new ArrayList<>();
        int samples = ((radius == 0 ? MOST_RADIUS : radius) + BEHIND) / 4 + 2;
        double[][] height = new double[RAYS][samples];
        for (int x = nearX - shift; x <= nearX + shift; x += step) {
            for (int z = nearZ - shift; z <= nearZ + shift; z += step) {
                double sum = 0;
                // A few directions tell at once whether the ground is high enough at all.
                for (int k = 0; k < 8; k++) sum += land.height(x + 24 * Math.cos(k * Math.PI / 4), z + 24 * Math.sin(k * Math.PI / 4));
                if (sum / 8 < below + LEAST_DROP - 4 || sum / 8 > below + MOST_DROP + 8) continue;
                for (int k = 0; k < RAYS; k++) {
                    double cos = Math.cos(2 * Math.PI * k / RAYS);
                    double sin = Math.sin(2 * Math.PI * k / RAYS);
                    for (int s = 3; s < samples; s++) height[k][s] = land.height(x + 0.5 + cos * 4 * s, z + 0.5 + sin * 4 * s);
                }
                int fitted = radius == 0 ? fitted(far, height, x, z, below) : radius;
                Site site = fitted == 0 ? null : judge(far, height, x, z, fitted, below, least);
                if (site != null) found.add(site);
            }
        }
        found.sort(BEST);
        if (found.isEmpty()) return found;
        for (Site site : found) {
            if (Math.abs(site.radius() - found.getFirst().radius()) >= UNLIKE) return List.of(found.getFirst(), site);
        }
        return List.of(found.getFirst());
    }

    /**
     * How large a ring around a middle is: anything from the smallest to the largest the level ground there holds. Every
     * middle draws how much of that room its ring takes, most of them the greater part. Returns 0 where none fits.
     */
    private static int fitted(LandGrid far, double[][] height, int x, int z, int below) {
        // How large rings get at all differs too, or all of the largest places would hold the same.
        int most = (int) Math.round(MOST_RADIUS - 14 * draw(far.terrain(), z, x));
        while (most >= LEAST_RADIUS && fit(height, most, below) == null) most -= 2;
        if (most < LEAST_RADIUS) return 0;
        double drawn = draw(far.terrain(), x, z);
        int radius = (int) Math.round(LEAST_RADIUS + (most - LEAST_RADIUS) * (1 - 0.9 * Math.pow(drawn, 1.7)));
        return fit(height, radius, below) == null ? most : radius;
    }

    /** A number of its own for every place, from 0 to 1. */
    private static double draw(WatercourseTerrain terrain, int x, int z) {
        return (WatercoursePlanner.mix(terrain.seed() ^ OUTLINE, x, z) >>> 40) / (double) (1 << 24);
    }

    /**
     * What the ground around a ring is like.
     *
     * @param above how high the lake around it lies
     * @param dry   the directions without ground for the lake, and {@code lacking} how many those are
     * @param off   how far the ground lies from the lake, summed up over all others
     * @param broad how much further than needed it reaches there
     */
    private record Fit(int above, boolean[] dry, int lacking, double off, double broad) {}

    /** The land along a ray so far from the middle. */
    private static double read(double[] ray, double off) {
        int s = Math.min(ray.length - 2, (int) (off / 4));
        return ray[s] + (ray[s + 1] - ray[s]) * Math.min(1, off / 4 - s);
    }

    /** What the ground around a ring of one radius is like, or null where it doesn't hold one. */
    private static Fit fit(double[][] height, int radius, int below) {
        int needed = radius + LEAST_WIDE + 2;
        // The lake goes where most of the ground around the lip lies.
        double[] around = new double[RAYS];
        for (int k = 0; k < RAYS; k++) around[k] = (read(height[k], radius) + read(height[k], radius + 4) + read(height[k], needed)) / 3;
        double[] sorted = around.clone();
        Arrays.sort(sorted);
        int above = (int) Math.round(sorted[RAYS / 2] - 0.15 * (sorted[RAYS * 3 / 4] - sorted[RAYS / 4]));
        above = Math.min(above, below + MOST_DROP);
        if (above - below < LEAST_DROP) return null;
        int lacking = 0;
        double off = 0;
        double broad = 0;
        boolean[] dry = new boolean[RAYS];
        for (int k = 0; k < RAYS; k++) {
            int r = radius;
            while (r <= radius + BEHIND && Math.abs(read(height[k], r) - above - (OVER - UNDER) / 2) <= (OVER + UNDER) / 2) r += 4;
            dry[k] = r <= needed;
            if (dry[k]) {
                if (++lacking > LACKING) return null;
                continue;
            }
            broad += Math.min(6, (r - needed) / 4.0);
            off += Math.max(Math.abs(around[k] - above), 0.4 * Math.abs(read(height[k], needed + 4) - above));
        }
        return new Fit(above, dry, lacking, off, broad);
    }

    /** The ring of one radius around a middle, or null when the land there doesn't hold one. */
    private static Site judge(LandGrid far, double[][] height, int x, int z, int radius, int below, double least) {
        Fit fit = fit(height, radius, below);
        if (fit == null) return null;
        int above = fit.above;
        int drop = above - below;
        double[] way = way(far, x, z, radius, below, above, fit.dry);
        if (way == null) return null;
        int wet = RAYS - fit.lacking;
        // Only a wide ring has room for a second one, and wide places are rarer.
        double score = 19.3 + 0.08 * (radius - LEAST_RADIUS) - 1.1 * fit.off / wet + 0.9 * fit.broad / wet + 0.28 * Math.min(drop, 26)
                - 0.35 * fit.lacking - way[2] - 0.5 * Math.max(0, drop - 1.5 * radius);
        if (score < least) return null;
        return new Site(x, z, radius, above, below, way[0], (int) way[1], score);
    }

    /** The easiest way out to the water in front: its angle, its length and what it costs, or null. */
    private static double[] way(LandGrid land, int x, int z, int radius, int below, int above, boolean[] dry) {
        double[] best = null;
        for (int k = 0; k < RAYS; k++) {
            double angle = 2 * Math.PI * k / RAYS;
            double cos = Math.cos(angle);
            double sin = Math.sin(angle);
            // Ground without water beside the way out costs the ring nothing.
            double cost = -0.35 * ((dry[k] ? 1 : 0) + (dry[(k + 1) % RAYS] ? 1 : 0) + (dry[(k + RAYS - 1) % RAYS] ? 1 : 0));
            int wet = 0;
            for (int r = radius; r <= radius + WAY; r += 4) {
                int water = land.water(x + cos * r, z + sin * r);
                if (water != Integer.MIN_VALUE && water != below) break;
                if (water == below) {
                    if (++wet < 3) continue;
                    if (best == null || cost < best[2]) best = new double[]{angle, r, cost};
                    break;
                }
                wet = 0;
                double high = land.height(x + cos * r, z + sin * r);
                if (high > above + CANYON) break;
                cost += 0.12 + 0.05 * Math.max(0, high - above);
            }
        }
        return best;
    }

    /** Whether a place lies clear of frost, villages and water at other heights. */
    private static boolean suits(WatercourseTerrain terrain, LandGrid land, Site site) {
        for (int k = 0; k < 16; k++) {
            double angle = Math.PI * k / 8;
            for (int r : new int[]{0, site.radius(), site.radius() + 24}) {
                int x = (int) Math.floor(site.x() + Math.cos(angle) * r);
                int z = (int) Math.floor(site.z() + Math.sin(angle) * r);
                if (terrain.nearVillage(x, z)) return false;
                var biome = terrain.biome(x, site.above(), z);
                if (WaterfallBiomes.floating(biome) || WaterfallBiomes.glacier(biome)
                        || biome.value().coldEnoughToSnow(new BlockPos(x, site.above() + 1, z), terrain.seaLevel())) {
                    return false;
                }
            }
        }
        int reach = site.radius() + 26;
        for (int dx = -reach; dx <= reach; dx += FINE) {
            for (int dz = -reach; dz <= reach; dz += FINE) {
                if (dx * dx + dz * dz > reach * reach) continue;
                int water = land.water(site.x() + dx, site.z() + dz);
                if (water != Integer.MIN_VALUE && water != site.below()) return false;
            }
        }
        return true;
    }

    // --- what they look like ---

    /** The outline of one ring, drawn from its own seed. */
    static final class Form {
        private final Site site;
        private final long seed;
        /** Half the width of the way out where it is narrowest. */
        private final double gate;
        /** How far the stream swings aside on its way to the water in front. */
        private final double sway;
        /** How much one end of the lip lies further out than the other, as a share of the radius. */
        private final double curl;
        /** How far from the way out both ends of the lip stay, as an angle, and how much further round one side has its lake. */
        private final double mouth;
        private final double lean;
        /** The smaller ring fall on an island in the basin, or null. Known once the outline is drawn. */
        Heart heart;

        Form(Site site, long seed) {
            this.site = site;
            this.seed = seed ^ OUTLINE;
            var random = new SplittableRandom(this.seed);
            gate = 1.6 + (0.9 + 0.09 * site.radius()) * random.nextDouble();
            sway = (random.nextBoolean() ? 1 : -1) * (1 + 5 * random.nextDouble());
            // Most rings are wound a little and a few so much that one end of the lip runs past the other.
            double wound = random.nextDouble();
            curl = (random.nextBoolean() ? 1 : -1) * 0.5 * wound * wound;
            // Some all but close, others stay open like a bay.
            double open = random.nextDouble();
            mouth = 0.62 * open * open;
            lean = 1.8 * (random.nextDouble() - 0.5);
        }

        /** Half the width of the stream at a path point, counted from the middle of the basin. */
        float gate(int i) {
            double beyond = Math.max(0, i - site.radius() - 10);
            return (float) (gate + Math.min(2.2, 0.07 * beyond));
        }

        /** How far the stream lies beside the straight line out of the ring. */
        double aside(double way) {
            double from = 1.25 * site.radius() + 6;
            return sway * Math.sin(Math.PI * Math.clamp((way - from) / Math.max(24, site.way() - from), 0.0, 1.0));
        }

        /** Smooth noise around the circle, with about {@code many} hills and hollows on it. */
        private double around(int salt, double many, double angle) {
            return WatercourseBanks.noise(seed + salt, many / 5 * Math.cos(angle) + 40, many / 5 * Math.sin(angle) + 40);
        }

        /** Works out how far from the middle the lip lies in each direction, and how wide the lake behind it is. */
        void line(LandGrid land, SplittableRandom random, double[] edge, double[] wide) {
            int bins = edge.length;
            double radius = site.radius();
            // Long, three-cornered, square and five-lobed outlines at once, each of them strong in some rings and faint in most.
            boolean two = random.nextDouble() < Math.min(0.85, (radius - 19) / 6);
            double[] lobe = new double[4];
            double[] turn = new double[4];
            for (int n = 0; n < 4; n++) {
                double much = random.nextDouble();
                lobe[n] = (0.34 - 0.07 * n) * much * much * (two ? 0.55 : 1);
                turn[n] = 2 * Math.PI * random.nextDouble();
            }
            double pinch = 0.24 * random.nextDouble();
            double uneven = 0.03 + 0.1 * random.nextDouble();
            double hills = 4 + 5 * random.nextDouble();
            double[] lay = lay(land, bins, 0.35 * random.nextDouble());
            for (int k = 0; k < bins; k++) {
                double angle = 2 * Math.PI * k / bins;
                double off = Math.IEEEremainder(angle - site.out(), 2 * Math.PI);
                double r = radius;
                for (int n = 0; n < 4; n++) r += radius * lobe[n] * Math.cos((n + 2) * angle + turn[n]);
                r = Math.clamp(r, 0.62 * radius, 1.45 * radius) * lay[k];
                r *= 1 + uneven * around(1, hills, angle);
                // Both ends of the lip bend in towards each other, or one runs past the other.
                r *= 1 - pinch * Math.exp(-off * off / 0.2);
                double way = off < 0 ? off + 2 * Math.PI : off;
                r *= 1 + curl * (0.5 - way / (2 * Math.PI)) * (1 - Math.exp(-off * off / 0.02) * 0.5);
                edge[k] = Math.max(9, r + 1.5 * around(2, 15, angle) + 0.8 * around(3, 34, angle));
            }
            // The longer the lip, the more often water has bitten into it or harder rock stands out.
            for (int bites = (int) (radius / 13 + 2.5 * random.nextDouble()); bites > 0; bites--) {
                bend(edge, 2 * Math.PI * random.nextDouble(), 1.5 + 2.5 * random.nextDouble(), 3 + 3 * random.nextDouble());
            }
            for (int prows = (int) (radius / 26 + random.nextDouble()); prows > 0; prows--) {
                bend(edge, 2 * Math.PI * random.nextDouble(), -1.5 - 2 * random.nextDouble(), 1.6 + 1.6 * random.nextDouble());
            }
            double[] room = new double[bins];
            double most = 10 + 38 * random.nextDouble();
            for (int k = 0; k < bins; k++) {
                double angle = 2 * Math.PI * k / bins;
                double off = Math.abs(Math.IEEEremainder(angle - site.out(), 2 * Math.PI));
                // Rock stands between the lake and the cleft.
                if (edge[k] * Math.sin(Math.min(off, Math.PI / 2)) < gate + 4.2 || off < mouth) continue;
                double beyond = Math.PI - Math.abs(Math.IEEEremainder(angle - site.out() - Math.PI - lean, 2 * Math.PI));
                double back = WatercourseBanks.fade(Math.clamp((beyond - 0.6) / 1.6, 0.0, 1.0));
                double widest = Math.min(WIDEST, 9 + 5 * around(4, 7, angle) + most * back * (1 + 0.5 * around(5, 4, angle)));
                room[k] = room(land, Math.cos(angle), Math.sin(angle), edge[k], Math.max(LEAST_WIDE + 1, widest));
            }
            for (int k = 0; k < bins; k++) {
                double least = Double.MAX_VALUE;
                for (int d = -1; d <= 1; d++) least = Math.min(least, room[Math.floorMod(k + d, bins)]);
                wide[k] = least;
            }
            double[] before = wide.clone();
            for (int k = 0; k < bins; k++) {
                if (before[k] <= 0) continue;
                double sum = 0;
                int count = 0;
                for (int d = -5; d <= 5; d++) {
                    double beside = before[Math.floorMod(k + d, bins)];
                    if (beside <= 0) continue;
                    sum += beside;
                    count++;
                }
                wide[k] = sum / count < 3 ? 0 : sum / count;
            }
            if (two) heart = Heart.of(site, seed, random, edge);
        }

        /**
         * How the lip gives way to the land in each direction, as a share of its distance from the middle: it draws in where
         * the ground beyond it falls off or rises, and reaches out where that lies level.
         */
        private double[] lay(LandGrid land, int bins, double much) {
            double[] lay = new double[RAYS];
            for (int k = 0; k < RAYS; k++) {
                double angle = 2 * Math.PI * k / RAYS;
                double off = 0;
                for (int r = 0; r <= 16; r += 8) {
                    double away = 1.1 * site.radius() + r;
                    off += Math.abs(land.height(site.x() + Math.cos(angle) * away, site.z() + Math.sin(angle) * away) - site.above()) / 3;
                }
                lay[k] = 1 + much * Math.clamp((3 - off) / 6, -1.0, 0.4);
            }
            double[] found = new double[bins];
            for (int k = 0; k < bins; k++) {
                double sum = 0;
                for (int d = -3; d <= 3; d++) sum += lay[Math.floorMod(Math.round((float) k * RAYS / bins) + d, RAYS)];
                found[k] = sum / 7;
            }
            return found;
        }

        /** How far the ground behind the lip can hold the lake in one direction. */
        private double room(LandGrid land, double cos, double sin, double edge, double most) {
            double shore = 0;
            for (double r = 1; r <= most; r++) {
                double x = site.x() + cos * (edge + r);
                double z = site.z() + sin * (edge + r);
                double high = land.height(x, z) - site.above();
                if (high >= -UNDER && high <= OVER) shore = r;
                else if (r - shore > 6 || high < -UNDER - 3 || high > OVER + 4) break;
                if (land.water(x + 14 * cos, z + 14 * sin) != Integer.MIN_VALUE
                        || land.terrain().nearVillage((int) Math.floor(x + 14 * cos), (int) Math.floor(z + 14 * sin))) break;
            }
            return shore < 3 ? 0 : shore;
        }

        /** Moves a stretch of the lip out from the middle, or in where {@code much} is negative. */
        private void bend(double[] edge, double middle, double much, double across) {
            for (int k = 0; k < edge.length; k++) {
                double off = Math.IEEEremainder(2 * Math.PI * k / edge.length - middle, 2 * Math.PI) * site.radius() / across;
                edge[k] += much * Math.exp(-off * off);
            }
        }

        /** Whether the lip runs all the way round but for the way out and small gaps. */
        boolean closes(double[] wide) {
            int bins = wide.length;
            int wet = 0;
            for (double w : wide) if (w > 0) wet++;
            if (360 * wet / bins < CLOSED) return false;
            int out = (int) Math.round(site.out() / (2 * Math.PI) * bins);
            int run = 0;
            // Starts from the way out and leaves both ends of the lip out of account.
            for (int k = 0; k < bins; k++) {
                if (wide[Math.floorMod(out + k, bins)] > 0) {
                    run = 0;
                } else if (++run * 360 / bins > GAP && k > bins / 8 && k < bins - bins / 8) return false;
            }
            return true;
        }

        String describe(Lake ring, List<String> islands) {
            return String.format(Locale.ROOT, "%s at %d %d %d: %d down, radius %d, lip %d blocks long over %d degrees, way out %.0f"
                            + " wide%s, lake of %d blocks, islands %s, %d blocks out to other water, score %.1f",
                    heart != null ? "Double ring" : Math.abs(curl) > 0.18 ? "Wound ring fall" : "Ring fall", site.x(), ring.above, site.z(),
                    ring.above - ring.below, site.radius(), ring.lip, ring.arc, 2 * gate, heart == null ? "" : heart.describe(),
                    ring.area, islands, site.way(), site.score());
        }

        /** Where to stand to look over the end of the lip down into the ring, as arguments for a teleport command. */
        String view(Lake ring) {
            double back = 1.5 * site.radius() + 14;
            double high = 1.1 * site.radius() + 12;
            double x = site.x() + Math.cos(site.out()) * back;
            double z = site.z() + Math.sin(site.out()) * back;
            double yaw = Math.toDegrees(Math.atan2(-(site.x() - x), site.z() - z));
            double pitch = Math.toDegrees(Math.atan2(high + 0.6 * (ring.above - ring.below), back));
            return String.format(Locale.ROOT, "%.0f %.0f %.0f %.0f %.0f", x, ring.above + high, z, yaw, pitch);
        }
    }

    /**
     * An island in the basin with a ring fall of its own: a round pit, a narrow pool around it that pours into it, a rim of
     * rock around the pool, and a cleft that lets the water out into the basin. Some pools also spill outwards over a
     * stretch of the rim.
     *
     * @param skirt how far its flank reaches beyond the rim where it comes down in ledges
     * @param out   the direction of the cleft
     * @param cleft half its width
     * @param over  the middle of the stretch where the pool spills outwards, and half its angle, 0 where it doesn't
     * @param space how far the island may reach in every direction, so it spreads where the basin is wide
     */
    record Heart(double x, double z, int level, double pit, double pool, double rim, double skirt, double out, double cleft,
                 double over, double open, double[] space, long seed) {
        /** The least open water between the island and the falls around it. */
        private static final double MOAT = 8.5;
        /** The furthest the flank reaches beyond its usual width. */
        private static final double SPREAD = 6;
        private static final int WAYS = 60;

        static Heart of(Site site, long seed, SplittableRandom random, double[] edge) {
            int drop = site.above() - site.below();
            if (drop < 13) return null;
            double pool = 2.6 + 2.6 * random.nextDouble();
            double rim = 2.2 + 1.4 * random.nextDouble();
            // It lies where the outline leaves it most room, or not far from there.
            double first = 2 * Math.PI * random.nextDouble();
            double turn = first;
            double shift = 0;
            double room = 0;
            for (int go = 0; go < 16 * (int) (0.35 * site.radius()); go++) {
                double off = 1.0 + go / 16;
                double way = first + go * Math.PI / 8;
                double nearest = Double.MAX_VALUE;
                for (int k = 0; k < edge.length; k++) {
                    double angle = 2 * Math.PI * k / edge.length;
                    nearest = Math.min(nearest, Math.hypot(edge[k] * Math.cos(angle) - off * Math.cos(way),
                            edge[k] * Math.sin(angle) - off * Math.sin(way)));
                }
                if (nearest - MOAT <= room + 0.25) continue;
                turn = way;
                room = nearest - MOAT;
                shift = off;
            }
            // The wider the basin, the wider the smaller ring may be.
            double pit = 4.2 + Math.max(2, 0.9 * (room - 12)) * random.nextDouble();
            // Where it gets tight the pit gives way first, then the pool and the rim.
            double left = room - 4.5;
            if (pit + pool + rim > left) pit = Math.max(4.4, left - pool - rim);
            if (pit + pool + rim > left) {
                pool = 2.8;
                rim = 2.3;
                pit = left - pool - rim;
            }
            if (pit < 3.8) return null;
            double skirt = Math.min(room - pool - rim - pit - 0.8, 5 + 4 * random.nextDouble());
            // The way out of the smaller ring doesn't point at that of the greater one.
            double out = site.out() + (random.nextBoolean() ? 1 : -1) * (0.7 + 2.2 * random.nextDouble());
            int level = site.below() + Math.clamp((int) Math.round(drop * (0.42 + 0.25 * random.nextDouble())), 7, drop - 4);
            double open = random.nextDouble() < 0.45 ? 0.35 + 0.35 * random.nextDouble() : 0;
            double over = out + Math.PI + 1.6 * (random.nextDouble() - 0.5);
            double[] space = space(edge, site.radius(), shift * Math.cos(turn), shift * Math.sin(turn));
            return new Heart(site.x() + 0.5 + shift * Math.cos(turn), site.z() + 0.5 + shift * Math.sin(turn), level, pit, pool, rim, skirt,
                    out, 1.1 + 0.8 * random.nextDouble(), over, open, space, seed + 77);
        }

        /** The least room towards the lip in every direction from a place, given from the middle of the greater ring. */
        private static double[] space(double[] edge, double most, double fromX, double fromZ) {
            double[] space = new double[WAYS];
            for (int way = 0; way < WAYS; way++) {
                double angle = 2 * Math.PI * way / WAYS;
                // Walks outwards until the lip comes too near.
                double far = 0;
                while (far < 60 && clear(edge, most, fromX + (far + 0.5) * Math.cos(angle), fromZ + (far + 0.5) * Math.sin(angle))) far += 0.5;
                space[way] = far;
            }
            return space;
        }

        private static boolean clear(double[] edge, double most, double px, double pz) {
            for (int k = 0; k < edge.length; k++) {
                double angle = 2 * Math.PI * k / edge.length;
                // The way out stays as free as the falls.
                double r = Math.min(edge[k], most);
                if (Math.hypot(r * Math.cos(angle) - px, r * Math.sin(angle) - pz) < MOAT) return false;
            }
            return true;
        }

        private double space(double angle) {
            double at = Math.floorMod((long) Math.floor(angle / (2 * Math.PI) * WAYS * 64), WAYS * 64L) / 64.0;
            int way = (int) at;
            return space[way] + (at - way) * (space[(way + 1) % WAYS] - space[way]);
        }

        private double island(double angle) {
            return plateau(angle) + flank(angle);
        }

        /** How wide the flank is: a sheer cliff on one side, a long stair of ledges on another. */
        private double flank(double angle) {
            return Math.clamp((skirt + 3) * (0.8 + 1.0 * WatercourseBanks.noise(seed + 5, 1.4 * Math.cos(angle) + 40, 1.4 * Math.sin(angle) + 40)),
                    1.0, Math.clamp(space(angle) - plateau(angle), 1.0, skirt + SPREAD));
        }

        /** How far from the middle the rock at the height of the pool ends. */
        private double plateau(double angle) {
            return pit + pool + rim + 2.2 * WatercourseBanks.noise(seed, 1.5 * Math.cos(angle) + 40, 1.5 * Math.sin(angle) + 40);
        }

        /**
         * How high the flank of the island stands over the basin in a column outside its rim, at least {@code drop} where
         * the rim is.
         *
         * @param up   how far the column lies from the pool
         * @param down how far it lies from the water below
         */
        double ledge(int px, int pz, double up, double down, int drop) {
            double r = Math.hypot(px + 0.5 - x, pz + 0.5 - z);
            double angle = Math.atan2(pz + 0.5 - z, px + 0.5 - x);
            double beyond = r - plateau(angle) + 0.8 * WatercourseBanks.noise(seed + 6, px / 2.3, pz / 2.3);
            if (beyond <= 0 || up < 1.5) return drop;
            double left = 1 - Math.clamp(beyond / (flank(angle) + 0.8), 0.0, 1.0);
            // Broad ledges with short faces between them, at other heights on every side.
            double tread = 2.6 + 1.2 * WatercourseBanks.noise(seed + 9, px / 9.0, pz / 9.0);
            double high = drop * 0.92 * Math.pow(left, 1.1) + 1.6 * WatercourseBanks.noise(seed + 7, px / 4.6, pz / 4.6);
            double step = Math.floor(high / tread);
            double part = high / tread - step;
            high = tread * (step + WatercourseBanks.fade(Math.clamp((part - 0.55) / 0.45, 0.0, 1.0)));
            return Math.clamp(high + 0.5 * WatercourseBanks.noise(seed + 8, px / 2.4, pz / 2.4), 1.0, drop - 1.0);
        }

        /** How high the rim stands over the pool it holds: mostly a step, with a knoll here and there. */
        double crest(int px, int pz) {
            return Math.clamp(1.1 + 3.4 * WatercourseBanks.noise(seed + 10, px / 6.5, pz / 6.5), 0.6, 3.6);
        }

        /** Whether a place lies on the island or right around it. */
        boolean near(int px, int pz) {
            return Math.hypot(px + 0.5 - x, pz + 0.5 - z) < pit + pool + rim + skirt + SPREAD + 4;
        }

        /** Puts the island into the columns of a ring. */
        void draw(byte[] kind, boolean[] crown, int minX, int minZ, int length) {
            int reach = (int) Math.ceil(pit + pool + rim + skirt + SPREAD + 4);
            for (int cx = (int) x - reach; cx <= x + reach; cx++) {
                for (int cz = (int) z - reach; cz <= z + reach; cz++) {
                    double dx = cx + 0.5 - x;
                    double dz = cz + 0.5 - z;
                    double r = Math.hypot(dx, dz);
                    double angle = Math.atan2(dz, dx);
                    if (r > island(angle)) continue;
                    int c = (cx - minX) * length + cz - minZ;
                    crown[c] = true;
                    kind[c] = what(cx, cz, r, angle, dx * Math.cos(out) + dz * Math.sin(out), Math.abs(dz * Math.cos(out) - dx * Math.sin(out)));
                }
            }
        }

        private byte what(int cx, int cz, double r, double angle, double along, double aside) {
            double wavy = 0.5 * WatercourseBanks.noise(seed + 2, cx / 2.6, cz / 2.6);
            double inner = pit * (1 + 0.16 * WatercourseBanks.noise(seed + 1, 1.1 * Math.cos(angle) + 40, 1.1 * Math.sin(angle) + 40)) + wavy;
            if (r <= inner || along > 0 && aside < cleft + 0.6 * wavy) return HorseshoeLakes.LOWER;
            if (along > 0 && aside < cleft + 2.6) return HorseshoeLakes.LAND;
            boolean spills = Math.abs(Math.IEEEremainder(angle - over, 2 * Math.PI)) < open;
            if (spills && r > plateau(angle)) return HorseshoeLakes.LOWER;
            return spills || r < inner + pool * (1 + 0.2 * WatercourseBanks.noise(seed + 3, cx / 4.0, cz / 4.0))
                    && r < plateau(angle) - 1.9 ? HorseshoeLakes.UPPER : HorseshoeLakes.LAND;
        }

        String describe() {
            return String.format(Locale.ROOT, ", second ring at %.0f %d %.0f of radius %.0f%s", x, level, z, pit,
                    open > 0 ? " that also spills outwards" : "");
        }
    }

    // --- the command ---

    /** {@code /wwf rings [radius]}: the ring falls around the player, nearest first, each with a place to see it from. */
    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("rings").executes(context -> list(context.getSource(), 2048))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))));
    }

    private static int list(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        long start = System.nanoTime();
        List<Lake> found = WatercoursePlanner.of(source.getLevel()).rings(x - radius, z - radius, x + radius, z + radius).stream()
                .filter(ring -> Math.abs(ring.site.x() - x) <= radius && Math.abs(ring.site.z() - z) <= radius)
                .sorted(Comparator.comparingDouble(ring -> Math.hypot(ring.site.x() - x, ring.site.z() - z))).toList();
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (Lake ring : found) {
            var biome = WatercoursePlanner.of(source.getLevel()).terrain().biome(ring.site.x() + 24, ring.above, ring.site.z() + 24);
            reply(source, ring.describe() + ", " + biome.unwrapKey().map(key -> key.identifier().getPath()).orElse("?"));
            reply(source, "  /tp @s " + ring.view());
        }
        reply(source, found.size() + " ring falls within " + radius + " blocks (" + millis + " ms)");
        return found.size();
    }

    /** What the search has cost so far, for {@code /wwf cost}. */
    static String cost() {
        var rough = WatercoursePlanner.Stats.RINGS;
        var close = WatercoursePlanner.Stats.RINGS_CLOSE;
        return String.format(Locale.ROOT, "Squares searched for ring falls: %d in %.0f ms, %d of them closely in %.0f ms",
                rough.count(), rough.millis(), close.count(), close.millis());
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
