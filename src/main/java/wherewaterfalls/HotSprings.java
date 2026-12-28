package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Hot springs beside a few of the watercourses of snowy land and mountains. The course itself stays as it was planned.
 * Around one place on it a spring adds some of these, drawn from the seed: pools that climb the slope in steps and run
 * over into each other, round pools scattered over the ground, magma and warm rock in the pool of a fall, and geysers.
 *
 * <p>The added pools are ordinary columns of the course's plan, so what carves, holds, repairs and checks its water does
 * the same for theirs. Whether a course has a spring and what that looks like follows from the course and the seed
 * alone, whichever chunk asks first.
 */
final class HotSprings {
    private static final long SPRING_SALT = 0x486F74537072696EL;
    private static final long EDGE_SALT = 0x486F744564676521L;
    private static final long ROCK_SALT = 0x486F74526F636B21L;
    private static final long STAIN_SALT = 0x486F745374616921L;
    private static final long DARK_SALT = 0x486F744461726B21L;
    /** How many of the courses that cross fitting land try to have a spring. Some of them have no room for one. */
    private static final double SHARE = 0.068;
    /** Path points at either end of a course that stay as they are. */
    private static final int ENDS = 24;
    /** How far out from a pool the ground is shaped and warm, at the most. */
    static final double WARM = 4.6;
    /** The places tried along a course. */
    private static final int ANCHORS = 30;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** What a spring can be made of. */
    enum Part { TERRACES, POOLS, PLUNGE, GEYSERS }

    /**
     * A round pool.
     *
     * @param level  its surface
     * @param tx     where its overflow runs, over its rim and down
     * @param runs   whether it overflows at all
     * @param magma  how many small groups of magma lie in its bed
     */
    record Pool(double x, double z, double radius, int level, int depth, long salt, double tx, double tz, boolean runs,
                int magma, boolean vent) {
        /** How far a column lies outside the water, or in it where negative. */
        double off(int px, int pz) {
            double dx = px + 0.5 - x;
            double dz = pz + 0.5 - z;
            double away = Math.hypot(dx, dz);
            if (away < 0.8) return Math.min(-0.1, away - radius);
            double uneven = WatercourseBanks.noise(salt, dx / away * 1.7 + 9, dz / away * 1.7 + 9);
            return away - radius * (1 + 0.17 * uneven);
        }

        /** How far a column lies beside the overflow, or in it where negative. */
        double beside(int px, int pz) {
            if (!runs) return Double.MAX_VALUE;
            double lx = tx - x;
            double lz = tz - z;
            double length = Math.hypot(lx, lz);
            double t = Math.clamp(((px + 0.5 - x) * lx + (pz + 0.5 - z) * lz) / (length * length), 0.0, 1.0);
            return Math.hypot(px + 0.5 - x - lx * t, pz + 0.5 - z - lz * t) - RUN;
        }

        Pool to(double tx, double tz) {
            return new Pool(x, z, radius, level, depth, salt, tx, tz, true, magma, vent);
        }
    }

    /** How far above or below the water scattered pools lie at the most: on top of a cliff they would seem lost. */
    private static final int CLIMB = 14;
    /** Half the width of the water that runs over a rim. */
    private static final double RUN = 1.15;

    /** A vent that erupts now and then, by the surface of its water. */
    record Geyser(BlockPos vent, int height) {}

    /** The warm pool below a fall of the course: path points from the fall to where it has cooled. */
    record Plunge(Step step, int from, int to, List<double[]> magma) {}

    /** A block of dark rock standing on the ground, or a dead trunk. */
    private record Piece(int x, int z, int height, boolean trunk) {}

    /** The rock of one spring: a main crust, a second in broad patches, a rare stain, and the dark rock by the magma. */
    record Look(BlockState crust, BlockState second, BlockState stain, BlockState dark, BlockState boulder) {
        static Look of(SplittableRandom random) {
            BlockState calcite = Blocks.CALCITE.defaultBlockState();
            BlockState dripstone = Blocks.DRIPSTONE_BLOCK.defaultBlockState();
            BlockState tuff = Blocks.TUFF.defaultBlockState();
            BlockState basalt = Blocks.SMOOTH_BASALT.defaultBlockState();
            BlockState blackstone = Blocks.BLACKSTONE.defaultBlockState();
            BlockState ochre = Blocks.DYED_TERRACOTTA.yellow().defaultBlockState();
            BlockState orange = Blocks.DYED_TERRACOTTA.orange().defaultBlockState();
            BlockState rust = Blocks.TERRACOTTA.defaultBlockState();
            BlockState dark = random.nextInt(3) == 0 ? blackstone : basalt;
            BlockState boulder = dark == blackstone ? basalt : blackstone;
            // Rust and scorched rock look hot; white crust would be lost in the snow, so it is only an accent.
            return switch (random.nextInt(5)) {
                case 0 -> new Look(dripstone, rust, orange, dark, boulder);
                case 1 -> new Look(rust, dripstone, ochre, dark, boulder);
                case 2 -> new Look(dripstone, calcite, orange, dark, boulder);
                case 3 -> new Look(tuff, rust, orange, dark, boulder);
                default -> new Look(basalt, dripstone, orange, blackstone, tuff);
            };
        }

        /** The crust at a place, in broad patches. */
        BlockState at(long seed, int x, int y, int z) {
            double broad = WatercourseBanks.noise(seed ^ STAIN_SALT, x / 9.0, z / 9.0);
            if (broad > 0 && WatercourseBanks.noise(seed ^ STAIN_SALT + 1, x / 2.6, y / 2.0, z / 2.6) > 0.3) return stain;
            return WatercourseBeds.patch(seed ^ ROCK_SALT, 6.5, x, z) < 28 ? second : crust;
        }

        /** Whether dark rock lies here instead. */
        static boolean dark(long seed, int x, int z) {
            return WatercourseBanks.noise(seed ^ DARK_SALT, x / 4.4, z / 4.4) > -0.1;
        }
    }

    final Set<Part> parts;
    final List<Pool> pools;
    final List<Geyser> geysers;
    final Plunge plunge;
    final Look look;
    private final Set<Long> cracks;
    private final List<Piece> pieces;
    private final double[] walk;
    private int minX = Integer.MAX_VALUE;
    private int maxX = Integer.MIN_VALUE;
    private int minZ = Integer.MAX_VALUE;
    private int maxZ = Integer.MIN_VALUE;

    private HotSprings(Set<Part> parts, List<Pool> pools, List<Geyser> geysers, Plunge plunge, Look look, Set<Long> cracks,
                       List<Piece> pieces, double[] walk) {
        this.parts = Collections.unmodifiableSet(parts);
        // The highest water comes first: it decides where two pools meet.
        this.pools = pools.stream().sorted(java.util.Comparator.comparingInt((Pool pool) -> -pool.level())).toList();
        this.geysers = List.copyOf(geysers);
        this.plunge = plunge;
        this.look = look;
        this.cracks = cracks;
        this.pieces = List.copyOf(pieces);
        this.walk = walk;
        for (Pool pool : pools) {
            double reach = pool.radius() * 1.2 + WARM + 1;
            minX = Math.min(minX, (int) Math.floor(Math.min(pool.x() - reach, pool.tx() - RUN - WARM)));
            maxX = Math.max(maxX, (int) Math.ceil(Math.max(pool.x() + reach, pool.tx() + RUN + WARM)));
            minZ = Math.min(minZ, (int) Math.floor(Math.min(pool.z() - reach, pool.tz() - RUN - WARM)));
            maxZ = Math.max(maxZ, (int) Math.ceil(Math.max(pool.z() + reach, pool.tz() + RUN + WARM)));
        }
    }

    /** Where the spring lies, for the debug commands. */
    double[] place() {
        return walk;
    }

    boolean magma() {
        return !cracks.isEmpty() || pools.stream().anyMatch(pool -> pool.magma() > 0)
                || plunge != null && !plunge.magma().isEmpty();
    }

    static boolean same(HotSprings a, HotSprings b) {
        if (a == null || b == null) return a == b;
        return a.pools.equals(b.pools) && a.geysers.equals(b.geysers) && a.cracks.equals(b.cracks)
                && a.pieces.equals(b.pieces) && a.look.equals(b.look) && a.parts.equals(b.parts);
    }

    String describe() {
        StringBuilder text = new StringBuilder();
        for (Part part : parts) text.append(text.isEmpty() ? "" : "+").append(part.name().toLowerCase(java.util.Locale.ROOT));
        return text + ", " + pools.size() + " pools, " + geysers.size() + " geysers, "
                + pools.stream().mapToInt(Pool::magma).sum() + "+" + (plunge == null ? 0 : plunge.magma().size())
                + " magma, " + cracks.size() + " in cracks"
                + (pools.isEmpty() ? "" : ", pool " + BlockPos.containing(pools.getFirst().x(), pools.getFirst().level(), pools.getFirst().z()).toShortString())
                + geysers.stream().map(geyser -> ", vent " + geyser.vent().toShortString()).collect(java.util.stream.Collectors.joining());
    }

    // --- which courses have one, and where ---

    /** How long planning them took, for the debug commands. */
    static final java.util.concurrent.atomic.LongAdder NANOS = new java.util.concurrent.atomic.LongAdder();

    /** The spring of a course, or null. Worked out when first asked for. */
    static HotSprings of(WatercourseShape shape, WatercourseTerrain terrain) {
        Optional<HotSprings> known = shape.hot;
        if (known == null) {
            // Once only: the ground it is planned on is that of the course without a spring.
            synchronized (shape) {
                known = shape.hot;
                if (known == null) {
                    long start = System.nanoTime();
                    shape.hot = known = Optional.ofNullable(new Planner(shape, terrain).plan());
                    NANOS.add(System.nanoTime() - start);
                }
            }
        }
        return known.orElse(null);
    }

    /** Whether a stretch of a course lies in land where a spring fits: snowy land and bare mountains, but neither blossoms nor
     * green meadows. */
    static boolean fits(WatercourseTheme theme, Holder<Biome> biome) {
        if (biome.is(Biomes.CHERRY_GROVE) || biome.is(Biomes.MEADOW) || biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_BEACH)) return false;
        return switch (theme) {
            case GLACIER, ALPINE -> land(biome);
            case TEMPERATE -> biome.value().hasPrecipitation() && biome.value().getBaseTemperature() < SNOWY;
            default -> false;
        };
    }

    /** Whether a biome is snowy land or a bare mountain. */
    private static boolean land(Holder<Biome> biome) {
        return biome.value().getBaseTemperature() < SNOWY || biome.is(BiomeTags.IS_MOUNTAIN) || biome.is(BiomeTags.IS_HILL);
    }

    /** Land below this temperature is under snow. */
    private static final float SNOWY = 0.15F;

    /** Whether any stretch of a course lies in such land, for the debug commands. */
    static boolean fits(WatercourseShape shape, WatercourseTerrain terrain) {
        return !shape.reworked() && shape.sea == null && shape.great == null && shape.cliff == null && shape.tiered == null && shape.spiral == null && shape.swallow == null && shape.colossal == null && shape.circle == null && shape.keyhole == null && !new Planner(shape, terrain).anchors().isEmpty();
    }

    /** Works out the spring of one course. */
    private static final class Planner {
        private final WatercourseShape shape;
        private final WatercourseTerrain terrain;
        private final SplittableRandom random;
        private final Long2IntOpenHashMap grounds = new Long2IntOpenHashMap();
        private final List<Pool> pools = new ArrayList<>();
        private final List<Geyser> geysers = new ArrayList<>();
        private static final int WET = Integer.MIN_VALUE;

        Planner(WatercourseShape shape, WatercourseTerrain terrain) {
            this.shape = shape;
            this.terrain = terrain;
            var cell = shape.course.cell();
            random = new SplittableRandom(WatercoursePlanner.mix(terrain.seed() ^ SPRING_SALT ^ cell.salt(), cell.x(), cell.z()));
        }

        /** The path points a spring could lie at. */
        List<Integer> anchors() {
            List<Integer> anchors = new ArrayList<>();
            for (int i = ENDS; i < shape.count - ENDS; i += 4) {
                WatercourseTheme theme = shape.theme[i];
                if (theme != WatercourseTheme.GLACIER && theme != WatercourseTheme.ALPINE && theme != WatercourseTheme.TEMPERATE) continue;
                int x = (int) Math.floor(shape.xs[i]);
                int z = (int) Math.floor(shape.zs[i]);
                if (fits(theme, terrain.biome(x, terrain.floor(x, z), z))) anchors.add(i);
            }
            return anchors;
        }

        HotSprings plan() {
            if (shape.reworked() || shape.sea != null || shape.great != null || shape.cliff != null || shape.tiered != null || shape.spiral != null || shape.swallow != null || shape.colossal != null || shape.circle != null || shape.keyhole != null || random.nextDouble() >= SHARE * terrain.settings().common(Setting.HOT_SPRINGS, Setting.HOT_SPRINGS_COMMON)) return null;
            List<Integer> anchors = anchors();
            if (anchors.isEmpty()) return null;
            Set<Part> wanted = EnumSet.noneOf(Part.class);
            double first = random.nextDouble();
            wanted.add(first < 0.32 ? Part.TERRACES : first < 0.62 ? Part.POOLS : first < 0.84 ? Part.PLUNGE : Part.GEYSERS);
            if (random.nextDouble() < 0.45) wanted.add(Part.TERRACES);
            if (random.nextDouble() < 0.55) wanted.add(Part.POOLS);
            if (random.nextDouble() < 0.35) wanted.add(Part.PLUNGE);
            if (random.nextDouble() < 0.45) wanted.add(Part.GEYSERS);
            Look look = Look.of(random);
            List<Step> falls = shape.steps.stream().filter(this::warms).toList();
            for (int i = 0; i < ANCHORS; i++) {
                // The later a place is tried, the less it has to offer.
                Set<Part> parts = EnumSet.copyOf(wanted);
                if (i >= ANCHORS / 2) parts.add(Part.POOLS);
                Step fall = falls.isEmpty() ? null : falls.get(random.nextInt(falls.size()));
                int at = anchors.get(random.nextInt(anchors.size()));
                if (parts.contains(Part.PLUNGE)) {
                    if (fall == null) parts.remove(Part.PLUNGE);
                    else at = Math.min(shape.count - ENDS, fall.index() + 4 + random.nextInt(8));
                }
                if (!lies(at)) continue;
                HotSprings spring = at(at, parts, fall, look);
                if (spring != null) return spring;
            }
            return null;
        }

        private boolean lies(int at) {
            int x = (int) Math.floor(shape.xs[at]);
            int z = (int) Math.floor(shape.zs[at]);
            return at >= ENDS && !PunchbowlFalls.covers(shape, x - 24, z - 24, x + 24, z + 24) && fits(shape.theme[at], terrain.biome(x, terrain.floor(x, z), z)) && !terrain.nearVillage(x, z);
        }

        /** Whether the pool of a fall can be a hot one. */
        private boolean warms(Step step) {
            return step.drop() >= 4 && step.style() != WatercourseShape.Style.CHASM && step.bowl() == null && step.index() >= ENDS / 2
                    && step.index() < shape.count - ENDS - 6 && lies(Math.max(ENDS, step.index()));
        }

        private HotSprings at(int at, Set<Part> wanted, Step fall, Look look) {
            pools.clear();
            geysers.clear();
            Set<Part> parts = EnumSet.noneOf(Part.class);
            Plunge plunge = null;
            if (wanted.contains(Part.PLUNGE)) {
                plunge = plunge(fall);
                parts.add(Part.PLUNGE);
            }
            int side = random.nextBoolean() ? 1 : -1;
            if (wanted.contains(Part.TERRACES)) {
                if (terraces(at, side) || terraces(at, -side)) parts.add(Part.TERRACES);
            }
            if (wanted.contains(Part.POOLS)) {
                if (scatter(at, 3 + random.nextInt(5))) parts.add(Part.POOLS);
            }
            boolean enough = parts.contains(Part.TERRACES) || parts.contains(Part.POOLS) || plunge != null;
            if (wanted.contains(Part.GEYSERS) && geysers(at, 1 + random.nextInt(3))) parts.add(Part.GEYSERS);
            if (!enough) {
                // Geysers alone still have a few small pools around them.
                if (!parts.contains(Part.GEYSERS)) return null;
                if (!scatter(at, 2 + random.nextInt(3))) return null;
                parts.add(Part.POOLS);
            }
            return new HotSprings(parts, pools, geysers, plunge, look, cracks(plunge), pieces(), new double[]{shape.xs[at],
                    shape.level[at], shape.zs[at]});
        }

        private Plunge plunge(Step fall) {
            int to = Math.min(shape.count - ENDS, fall.index() + 12 + random.nextInt(8));
            for (Step step : shape.steps) if (step.index() > fall.index()) to = Math.min(to, step.index() - 2);
            List<double[]> magma = new ArrayList<>();
            int groups = 4 + random.nextInt(3);
            for (int k = 0; k < 40 && magma.size() < groups; k++) {
                int i = fall.index() + 4 + random.nextInt(Math.max(1, to - fall.index() - 5));
                if (i >= to || shape.half[i] < 2) continue;
                double[] way = way(i);
                double out = shape.half[i] * (0.55 + 0.2 * random.nextDouble()) * (random.nextBoolean() ? 1 : -1);
                magma.add(new double[]{shape.xs[i] - way[1] * out, shape.zs[i] + way[0] * out});
            }
            return new Plunge(fall, fall.index(), to, List.copyOf(magma));
        }

        /** The direction the course runs in at a path point. */
        private double[] way(int i) {
            int a = Math.max(0, i - 3);
            int b = Math.min(shape.count - 1, i + 3);
            double dx = shape.xs[b] - shape.xs[a];
            double dz = shape.zs[b] - shape.zs[a];
            double length = Math.max(1.0E-3, Math.hypot(dx, dz));
            return new double[]{dx / length, dz / length};
        }

        /** The highest block of the ground at a column once the course is made, or {@link #WET}. */
        private int ground(int x, int z) {
            long key = WatercourseTerrain.key(x, z);
            if (grounds.containsKey(key)) return grounds.get(key);
            int ground = floor(shape, terrain, x, z, WatercourseFeature.cold(List.of(shape), terrain, x, z));
            grounds.put(key, ground);
            return ground;
        }

        /**
         * How the ground lies where a pool could be: its middle height, its lowest and its highest, or null where it is wet
         * or differs by more than {@code uneven} blocks.
         */
        private int[] lie(double x, double z, double radius, int uneven) {
            int[] heights = new int[17];
            int low = Integer.MAX_VALUE;
            int high = Integer.MIN_VALUE;
            for (int k = 0; k < heights.length; k++) {
                double r = k == 0 ? 0 : k % 2 == 0 ? radius * 0.6 : radius + 1.6;
                // Opposite sides follow each other, so a slope is told from the first few.
                double angle = k * 7 * Math.PI / 8;
                heights[k] = ground((int) Math.floor(x + r * Math.cos(angle)), (int) Math.floor(z + r * Math.sin(angle)));
                if (heights[k] == WET) return null;
                low = Math.min(low, heights[k]);
                high = Math.max(high, heights[k]);
                if (high - low > uneven) return null;
            }
            java.util.Arrays.sort(heights);
            return new int[]{heights[8], heights[0], heights[16]};
        }

        /** Whether a pool has room here, away from the course's falls and its other pools. */
        private boolean room(double x, double z, double radius, double between) {
            double reach = radius * 1.2 + WARM + 2;
            if (x - reach < shape.minX || x + reach > shape.maxX || z - reach < shape.minZ || z + reach > shape.maxZ) return false;
            for (Step step : shape.steps) {
                double line = step.line() + (step.sign() > 0 ? 0 : 1);
                double sx = step.alongX() ? line : step.center();
                double sz = step.alongX() ? step.center() : line;
                if (Math.hypot(sx - x, sz - z) < radius + Math.min(step.lip(), 9) + step.radius() + 6) return false;
            }
            for (Pool pool : pools) {
                if (Math.hypot(pool.x() - x, pool.z() - z) < pool.radius() + radius + between) return false;
            }
            var near = shape.nearest((int) Math.floor(x), (int) Math.floor(z));
            if (near != null && (near.inside() <= radius + 1.8 || near.index() < ENDS / 2 || near.index() >= shape.count - ENDS / 2)) return false;
            // Not in the next biome either, which may be a green one. Last, since the ground there has to be worked out first.
            for (int k = 0; k < 5; k++) {
                int px = (int) Math.floor(x + (k == 4 ? 0 : SIDES[k][0] * (radius + 3)));
                int pz = (int) Math.floor(z + (k == 4 ? 0 : SIDES[k][1] * (radius + 3)));
                Holder<Biome> biome = terrain.biome(px, terrain.floor(px, pz), pz);
                if (!land(biome) || biome.is(Biomes.CHERRY_GROVE) || biome.is(Biomes.MEADOW)) return false;
            }
            return true;
        }

        private Pool pool(double x, double z, double radius, int level, boolean vent) {
            // Most pools have magma in their bed, but never a vent or one too small to stand beside it in.
            int magma = vent || radius < 1.4 || random.nextInt(100) < 5 ? 0 : radius < 2.2 ? 1 : radius < 3.2 ? 2 : 3;
            int depth = vent ? 3 : radius < 1.7 ? 1 : radius < 3.4 ? 2 : 2 + random.nextInt(2);
            return new Pool(x, z, radius, level, depth, random.nextLong(), x, z, false, magma, vent);
        }

        /** Pools that climb away from the water in steps, each running over into the one below it. */
        private boolean terraces(int at, int side) {
            double[] way = way(at);
            double out = Math.atan2(way[0] * side, -way[1] * side) + (random.nextDouble() - 0.5);
            double radius = 2.5 + 1.7 * random.nextDouble();
            Pool last = null;
            double start = shape.half[at] + radius + 2;
            for (double t = start; t < start + 9 && last == null; t += 1) {
                double x = shape.xs[at] + Math.cos(out) * t;
                double z = shape.zs[at] + Math.sin(out) * t;
                int[] lie = room(x, z, radius, 2) ? lie(x, z, radius, 4) : null;
                if (lie == null) continue;
                int level = Math.max(lie[0], shape.level[at] + 1);
                if (level - lie[1] > 3 || lie[2] - level > 4) continue;
                last = pool(x, z, radius, level, false);
                // Near enough to the stream it runs over into that.
                if (level - shape.level[at] <= 4 && t - radius - shape.half[at] < 5) last = last.to(shape.xs[at], shape.zs[at]);
            }
            if (last == null) return false;
            int before = pools.size();
            pools.add(last);
            int wanted = 3 + random.nextInt(4);
            while (pools.size() - before < wanted) {
                Pool next = null;
                double best = Double.MAX_VALUE;
                for (int k = 0; k < 14; k++) {
                    double r = Math.max(1.9, 2.1 + 2.6 * random.nextDouble() - 0.25 * (pools.size() - before));
                    double angle = out + (random.nextDouble() - 0.5) * 3.2;
                    double apart = last.radius() + r + 1.2 + 0.6 * random.nextDouble();
                    double x = last.x() + Math.cos(angle) * apart;
                    double z = last.z() + Math.sin(angle) * apart;
                    if (!room(x, z, r, 1.1)) continue;
                    int[] lie = lie(x, z, r, 5);
                    if (lie == null) continue;
                    int level = Math.clamp(lie[0], last.level() + 1, last.level() + 3);
                    if (level - lie[1] > 3 || lie[2] - level > 4) continue;
                    double worth = Math.abs(level - lie[0]) + 0.4 * (lie[2] - lie[1]) + 0.6 * random.nextDouble();
                    if (worth >= best) continue;
                    best = worth;
                    next = pool(x, z, r, level, false).to(last.x(), last.z());
                }
                if (next == null) break;
                pools.add(next);
                last = next;
            }
            if (pools.size() - before >= 3) return true;
            while (pools.size() > before) pools.removeLast();
            return false;
        }

        /** Round pools of different sizes that lie scattered on both sides of the water. */
        private boolean scatter(int at, int wanted) {
            int before = pools.size();
            for (int k = 0; k < 60 && pools.size() - before < wanted; k++) {
                double[] way = way(at);
                double along = (random.nextDouble() - 0.5) * 30;
                double away = (shape.half[at] + 3 + 15 * random.nextDouble()) * (random.nextBoolean() ? 1 : -1);
                double x = shape.xs[at] + way[0] * along - way[1] * away;
                double z = shape.zs[at] + way[1] * along + way[0] * away;
                double small = random.nextDouble();
                double radius = 1.2 + 2.8 * small * small;
                if (pools.size() == before) radius = 2.6 + 1.4 * small;
                if (!room(x, z, radius, 2.6)) continue;
                int[] lie = lie(x, z, radius, 3);
                if (lie == null || Math.abs(lie[0] - shape.level[at]) > CLIMB) continue;
                pools.add(pool(x, z, radius, lie[0], false));
            }
            if (pools.size() - before >= Math.min(3, wanted)) return true;
            while (pools.size() > before) pools.removeLast();
            return false;
        }

        /** Vents in low cones of crust. */
        private boolean geysers(int at, int wanted) {
            for (int k = 0; k < 50 && geysers.size() < wanted; k++) {
                double[] way = way(at);
                double along = (random.nextDouble() - 0.5) * 26;
                double away = (shape.half[at] + 4 + 12 * random.nextDouble()) * (random.nextBoolean() ? 1 : -1);
                int x = (int) Math.floor(shape.xs[at] + way[0] * along - way[1] * away);
                int z = (int) Math.floor(shape.zs[at] + way[1] * along + way[0] * away);
                double radius = 0.7 + 0.7 * random.nextDouble();
                if (!room(x + 0.5, z + 0.5, radius, 3)) continue;
                int[] lie = lie(x + 0.5, z + 0.5, radius + 1, 3);
                if (lie == null || Math.abs(lie[0] - shape.level[at]) > CLIMB) continue;
                int level = lie[0] + 1 + (lie[2] - lie[1] < 2 ? random.nextInt(2) : 0);
                pools.add(pool(x + 0.5, z + 0.5, radius, level, true));
                geysers.add(new Geyser(new BlockPos(x, level, z), 6 + random.nextInt(7)));
            }
            return !geysers.isEmpty();
        }

        /** Glowing cracks in the rock beside some pools, on the side away from the stream. */
        private Set<Long> cracks(Plunge plunge) {
            Set<Long> cracks = new java.util.TreeSet<>();
            if (plunge != null) scorch(plunge, cracks);
            List<Pool> wide = pools.stream().filter(pool -> !pool.vent()).toList();
            if (wide.isEmpty()) return cracks;
            int wanted = 4 + random.nextInt(4);
            // Short ones are made up for, so every spring glows.
            int least = cracks.size() + 14 + random.nextInt(10);
            for (int k = 0; k < 90 && (wanted > 0 || cracks.size() < least); k++) {
                Pool pool = wide.get(random.nextInt(wide.size()));
                double angle = random.nextDouble() * 2 * Math.PI;
                double x = pool.x() + Math.cos(angle) * (pool.radius() + 1.8);
                double z = pool.z() + Math.sin(angle) * (pool.radius() + 1.8);
                double turn = angle + (random.nextBoolean() ? 1 : -1) * (0.7 + 0.8 * random.nextDouble());
                List<Long> crack = new ArrayList<>();
                int length = 4 + random.nextInt(6);
                for (int n = 0; n < length; n++) {
                    int bx = (int) Math.floor(x);
                    int bz = (int) Math.floor(z);
                    var near = shape.nearest(bx, bz);
                    // Whoever walks along the stream keeps clear of them.
                    if (near != null && near.inside() < 5.5) break;
                    double off = Double.MAX_VALUE;
                    for (Pool other : pools) off = Math.min(off, Math.min(other.off(bx, bz), other.beside(bx, bz)));
                    if (off < 1.1 || off > WARM - 1) break;
                    long key = WatercourseTerrain.key(bx, bz);
                    if (!crack.contains(key)) crack.add(key);
                    turn += (random.nextDouble() - 0.5) * 1.1;
                    x += Math.cos(turn);
                    z += Math.sin(turn);
                }
                if (crack.size() < 2) continue;
                cracks.addAll(crack);
                wanted--;
            }
            return cracks;
        }

        /** Cracks at the foot of the cliff beside a hot fall, where no way leads on. */
        private void scorch(Plunge plunge, Set<Long> cracks) {
            int wanted = 2 + random.nextInt(3);
            int least = 9 + random.nextInt(8);
            for (int k = 0; k < 70 && (wanted > 0 || cracks.size() < least); k++) {
                int i = plunge.from() + 1 + random.nextInt(6);
                if (i >= plunge.to()) continue;
                double[] way = way(i);
                int side = random.nextBoolean() ? 1 : -1;
                double out = (shape.half[i] + 1.4 + random.nextDouble()) * side;
                double x = shape.xs[i] - way[1] * out;
                double z = shape.zs[i] + way[0] * out;
                double turn = Math.atan2(way[0] * side, -way[1] * side) + (random.nextDouble() - 0.5) * 2.6;
                List<Long> crack = new ArrayList<>();
                int length = 3 + random.nextInt(5);
                for (int n = 0; n < length; n++) {
                    int bx = (int) Math.floor(x);
                    int bz = (int) Math.floor(z);
                    var near = shape.nearest(bx, bz);
                    if (near == null || near.inside() < 1.1 || near.inside() > 3.6 || near.index() > plunge.from() + 9) break;
                    long key = WatercourseTerrain.key(bx, bz);
                    if (!crack.contains(key)) crack.add(key);
                    turn += (random.nextDouble() - 0.5) * 1.1;
                    x += Math.cos(turn);
                    z += Math.sin(turn);
                }
                if (crack.size() < 2) continue;
                cracks.addAll(crack);
                wanted--;
            }
        }

        /** Boulders of dark rock, and now and then a dead trunk, around the pools. */
        private List<Piece> pieces() {
            List<Piece> pieces = new ArrayList<>();
            if (pools.isEmpty()) return pieces;
            int groups = 2 + random.nextInt(3);
            for (int k = 0; k < groups; k++) {
                Pool pool = pools.get(random.nextInt(pools.size()));
                double angle = random.nextDouble() * 2 * Math.PI;
                double away = pool.radius() + 2 + 1.8 * random.nextDouble();
                int x = (int) Math.floor(pool.x() + Math.cos(angle) * away);
                int z = (int) Math.floor(pool.z() + Math.sin(angle) * away);
                pieces.add(new Piece(x, z, 1 + random.nextInt(2), false));
                int[] side = SIDES[random.nextInt(4)];
                if (random.nextInt(3) > 0) pieces.add(new Piece(x + side[0], z + side[1], 1, false));
                int[] other = SIDES[random.nextInt(4)];
                if (random.nextInt(3) == 0) pieces.add(new Piece(x + other[0], z + other[1], 1, false));
            }
            int trunks = random.nextInt(4);
            for (int k = 0; k < trunks; k++) {
                Pool pool = pools.get(random.nextInt(pools.size()));
                double angle = random.nextDouble() * 2 * Math.PI;
                double away = pool.radius() + 2.6 + 1.6 * random.nextDouble();
                pieces.add(new Piece((int) Math.floor(pool.x() + Math.cos(angle) * away),
                        (int) Math.floor(pool.z() + Math.sin(angle) * away), 2 + random.nextInt(3), true));
            }
            return pieces;
        }
    }

    /** The highest block of a column's ground once the course without its spring is made, or the least int if it is wet. */
    private static int floor(WatercourseShape shape, WatercourseTerrain terrain, int x, int z, Column column) {
        if (column.wet()) return Integer.MIN_VALUE;
        int floor = terrain.floor(x, z);
        if (terrain.surface(x, z) > floor) return Integer.MIN_VALUE;
        if (column.kind() == Kind.NONE) return floor;
        return WatercourseBanks.cut(column, WatercourseBanks.raise(column, floor));
    }

    // --- its pools as columns ---

    /** What the springs make of a column, or null where the courses alone decide. */
    static Column column(List<WatercourseShape> shapes, WatercourseTerrain terrain, int x, int z) {
        for (WatercourseShape shape : shapes) {
            HotSprings spring = of(shape, terrain);
            if (spring == null || x < spring.minX || x > spring.maxX || z < spring.minZ || z > spring.maxZ) continue;
            Column column = spring.column(shapes, shape, terrain, x, z);
            if (column != null) return column;
        }
        return null;
    }

    private Column column(List<WatercourseShape> shapes, WatercourseShape shape, WatercourseTerrain terrain, int x, int z) {
        double least = Double.MAX_VALUE;
        for (Pool pool : pools) least = Math.min(least, Math.min(pool.off(x, z), pool.beside(x, z)));
        double ragged = 0.7 * WatercourseBanks.noise(terrain.seed() ^ EDGE_SALT, x / 2.8, z / 2.8);
        if (least >= WARM - 0.7 + ragged) return null;
        Column cold = WatercourseFeature.cold(shapes, terrain, x, z);
        // The stream, and whatever water another course has here, stay as they are.
        if (cold.wet()) return null;
        long course = shape.course.cell().key();
        for (Pool pool : pools) {
            double off = pool.off(x, z);
            if (off <= 0) {
                int depth = off <= -2 ? pool.depth() : off <= -0.9 ? Math.min(2, pool.depth()) : pool.vent() ? pool.depth() : 1;
                return water(pool.level(), pool.level() - depth, course);
            }
        }
        for (Pool pool : pools) {
            if (pool.beside(x, z) <= 0) return water(pool.level(), pool.level() - 1, course);
        }
        int ground = floor(shape, terrain, x, z, cold);
        if (ground == Integer.MIN_VALUE) return null;
        double weights = 0;
        double levels = 0;
        double most = 0;
        double nearest = Double.MAX_VALUE;
        int level = 0;
        int rim = Integer.MIN_VALUE;
        for (Pool pool : pools) {
            double off = pool.off(x, z);
            double beside = pool.beside(x, z);
            double away = Math.min(off, beside);
            if (away < 1.05) rim = Math.max(rim, pool.level());
            double near = 1 - WatercourseBanks.fade(Math.clamp((away - 1.1) / (WARM - 1.4), 0.0, 1.0));
            if (near <= 0) continue;
            // A rim stands a block higher here and there, but not where the water runs over it.
            boolean lip = !pool.vent() && beside > 2.2 && off < 1.5
                    && WatercourseBanks.noise(pool.salt() + 1, x / 2.6, z / 2.6) > 0.3;
            weights += near;
            levels += near * (pool.level() + (lip ? 1 : 0));
            most = Math.max(most, near);
            if (away < nearest) {
                nearest = away;
                level = pool.level();
            }
        }
        if (weights <= 0) return null;
        double shaped = ground + (levels / weights - ground) * most;
        int stand = Math.max(rim, (int) Math.floor(shaped + 0.5));
        return Column.bank(level, 0, 1, level, stand, 0, WatercourseTheme.HOT_SPRING, course);
    }

    /** The water of a hot pool, told apart from that of the course by its {@link Column#ease}. */
    private static Column water(int level, int bed, long course) {
        return new Column(Kind.WATER, level, bed, 0, -1, level, level, 0, Integer.MIN_VALUE, 0, 0, WatercourseTheme.HOT_SPRING,
                true, course);
    }

    /** Whether a column is water of a pool that a spring added to its course. */
    static boolean pool(Column column) {
        return column.kind() == Kind.WATER && column.ease() < 0;
    }

    /** The theme of a course's own column: warm rock in and around the hot pool of a fall, and what it was elsewhere. */
    static WatercourseTheme theme(WatercourseShape shape, int index, int x, int z, double inside) {
        WatercourseTheme theme = shape.theme[index];
        Optional<HotSprings> known = shape.hot;
        if (known == null || known.isEmpty() || known.get().plunge == null) return theme;
        Plunge plunge = known.get().plunge;
        if (index < plunge.from() || index >= plunge.to() || plunge.step().past(x, z) < 2) return theme;
        double cooled = Math.min(1, (plunge.to() - index) / 5.0);
        double wide = (2.6 + WatercourseBanks.noise(shape.course.cell().key() ^ EDGE_SALT, x / 3.0, z / 3.0)) * cooled;
        return inside <= wide ? WatercourseTheme.HOT_SPRING : theme;
    }

    // --- its rock, magma and dead wood ---

    private static final BlockState MAGMA = Blocks.MAGMA_BLOCK.defaultBlockState();
    static final BlockState BUBBLES = Blocks.BUBBLE_COLUMN.defaultBlockState().setValue(BubbleColumnBlock.DRAG_DOWN, true);
    /** Unseen, and neither ice nor snow forms where it is. */
    private static final BlockState WARM_AIR = Blocks.LIGHT.defaultBlockState().setValue(BlockStateProperties.LEVEL, 0);
    static final BlockState WARM_WATER = WARM_AIR.setValue(BlockStateProperties.WATERLOGGED, true);

    /** Dresses the hot columns of a chunk, once all of its courses are carved and dressed. */
    static void decorate(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        List<BlockPos> water = new ArrayList<>();
        List<Geyser> vents = new ArrayList<>();
        for (WatercourseShape shape : shapes) {
            HotSprings spring = shape.hot == null ? null : shape.hot.orElse(null);
            if (spring == null) continue;
            long course = shape.course.cell().key();
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    Column column = field[dx + 1][dz + 1];
                    if (column.theme() != WatercourseTheme.HOT_SPRING || column.course() != course) continue;
                    if (column.kind() == Kind.WATER) {
                        if (spring.bed(level, field, dx + 1, dz + 1, x0 + dx, z0 + dz)) {
                            water.add(new BlockPos(x0 + dx, column.level(), z0 + dz));
                        }
                    } else if (column.kind() == Kind.BANK) spring.bank(level, field, dx + 1, dz + 1, x0 + dx, z0 + dz);
                }
            }
            for (Piece piece : spring.pieces) spring.stand(level, field, piece, x0, z0);
            for (Geyser geyser : spring.geysers) {
                int dx = geyser.vent().getX() - x0;
                int dz = geyser.vent().getZ() - z0;
                if (dx >= 0 && dx < 16 && dz >= 0 && dz < 16 && pool(field[dx + 1][dz + 1])) vents.add(geyser);
            }
        }
        for (BlockPos surface : water) thaw(level, surface);
        List<BlockPos> rock = new ArrayList<>();
        for (WatercourseShape shape : shapes) {
            HotSprings spring = shape.hot == null ? null : shape.hot.orElse(null);
            if (spring == null) continue;
            for (long key : spring.cracks) {
                int x = (int) (key >> 32);
                int z = (int) key;
                if (x >> 4 != x0 >> 4 || z >> 4 != z0 >> 4 || field[x - x0 + 1][z - z0 + 1].kind() != Kind.BANK) continue;
                BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
                int top = top(level, field[x - x0 + 1][z - z0 + 1], pos);
                if (top != Integer.MIN_VALUE && level.getBlockState(pos.setY(top)).is(Blocks.MAGMA_BLOCK)) rock.add(pos.immutable());
            }
        }
        if (!rock.isEmpty()) HotSpringEffects.glow(level.getChunk(x0 >> 4, z0 >> 4), rock);
        if (!water.isEmpty()) HotSpringEffects.add(level.getChunk(x0 >> 4, z0 >> 4), water, vents);
    }

    /** Clears the ground right beside hot water of snow, and keeps new snow off it. */
    private static void thaw(WorldGenLevel level, BlockPos surface) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                boolean open = false;
                for (int dy = 3; dy >= -1; dy--) {
                    BlockState state = level.getBlockState(pos.set(surface.getX() + dx, surface.getY() + dy, surface.getZ() + dz));
                    if (!state.getFluidState().isEmpty()) break;
                    if (state.isAir() || state.is(Blocks.SNOW) || state.is(Blocks.LIGHT)) {
                        open = true;
                        continue;
                    }
                    if (!WatercourseFeature.holds(state)) break;
                    if (state.is(BlockTags.SNOW) || state.is(Blocks.POWDER_SNOW)) level.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
                    else if (state.hasProperty(BlockStateProperties.SNOWY)) {
                        level.setBlock(pos, state.setValue(BlockStateProperties.SNOWY, false), Block.UPDATE_CLIENTS);
                    }
                    // Further down, a cliff can show snow at the water too.
                    if (open && level.getBiome(pos.move(0, 1, 0)).value().coldEnoughToSnow(pos, level.getSeaLevel())) {
                        level.setBlock(pos, WARM_AIR, Block.UPDATE_CLIENTS);
                    }
                    open = false;
                }
            }
        }
    }

    /** Lays the bed of a hot pool. Returns whether its surface is still water that steams. */
    private boolean bed(WorldGenLevel level, Column[][] field, int fx, int fz, int x, int z) {
        Column column = field[fx][fz];
        long seed = level.getSeed();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, column.level(), z);
        if (!level.getFluidState(pos).isSource()) return false;
        boolean magma = magma(column, field, fx, fz, x, z);
        BlockState bed = magma ? MAGMA : Look.dark(seed, x, z) && !pool(column) ? look.dark() : look.at(seed, x, column.bed(), z);
        if (natural(level.getBlockState(pos.setY(column.bed())))) level.setBlock(pos, bed, Block.UPDATE_CLIENTS);
        if (magma) {
            // The top block of the pool stays plain water, so nobody swimming on it is pulled down.
            for (int y = column.bed() + 1; y < column.level(); y++) {
                if (level.getBlockState(pos.setY(y)).is(Blocks.WATER)) level.setBlock(pos, BUBBLES, Block.UPDATE_CLIENTS);
            }
        }
        if (level.getBlockState(pos.setY(column.level())).is(Blocks.WATER)) level.setBlock(pos, WARM_WATER, Block.UPDATE_CLIENTS);
        return true;
    }

    /** Whether magma lies in the bed here: in a small group, and never where water falls in or runs over a rim. */
    private boolean magma(Column column, Column[][] field, int fx, int fz, int x, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Column beside = field[fx + dx][fz + dz];
                if (beside.wet() && beside.level() != column.level()) return false;
            }
        }
        if (pool(column)) {
            for (Pool pool : pools) {
                if (pool.level() != column.level() || pool.off(x, z) > 0) continue;
                for (int k = 0; k < pool.magma(); k++) {
                    double angle = (pool.salt() >>> 8 & 1023) / 163.0 + k * 2.7;
                    double out = pool.radius() * 0.45;
                    if (group(pool.salt() + k, pool.radius() < 2.2 ? 0 : 0.35, x, z, pool.x() + Math.cos(angle) * out, pool.z() + Math.sin(angle) * out)) return true;
                }
            }
            return false;
        }
        if (plunge == null) return false;
        for (double[] at : plunge.magma()) if (group(Double.doubleToLongBits(at[0]), 0.45, x, z, at[0], at[1])) return true;
        return false;
    }

    /** Whether a column belongs to a group of two to five blocks around a place, or of up to nine with more to its size. */
    static boolean group(long salt, double more, int x, int z, double gx, double gz) {
        return Math.hypot(x + 0.5 - gx, z + 0.5 - gz) < 1.05 + more + 0.45 * WatercourseBanks.noise(salt, x / 1.7, z / 1.7);
    }

    /** Whether the land itself put a block there, which the rock of a spring may take the place of. */
    static boolean natural(BlockState state) {
        return Waterscape.isTerrain(state) || Waterscape.isSoil(state) || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.ICE)
                || state.is(Blocks.BLUE_ICE);
    }

    /** How far from the water a column of the bank lies. */
    private double away(Column column, int x, int z) {
        double least = column.excess() > 0 ? column.excess() : Double.MAX_VALUE;
        for (Pool pool : pools) least = Math.min(least, Math.min(pool.off(x, z), pool.beside(x, z)));
        return least == Double.MAX_VALUE ? 0 : least;
    }

    private static int top(WorldGenLevel level, Column column, BlockPos.MutableBlockPos pos) {
        int y = Math.max((int) column.stand(), column.level()) + 10;
        int least = Math.min((int) column.stand(), column.level()) - 3;
        while (y > least && !WatercourseFeature.holds(level.getBlockState(pos.setY(y)))) y--;
        return y > least ? y : Integer.MIN_VALUE;
    }

    /** The rock around a pool: pale crust at the water, dark rock in patches, and bare thawed ground further out. */
    private void bank(WorldGenLevel level, Column[][] field, int fx, int fz, int x, int z) {
        Column column = field[fx][fz];
        long seed = level.getSeed();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, 0, z);
        int top = top(level, column, pos);
        if (top == Integer.MIN_VALUE) return;
        double away = away(column, x, z);
        double ragged = away + 1.0 * WatercourseBanks.noise(seed ^ EDGE_SALT, x / 2.9 + 40, z / 2.9 + 40)
                + 1.1 * WatercourseBanks.noise(seed ^ EDGE_SALT, x / 7.0 + 80, z / 7.0 + 80);
        // As far down as the rock shows beside lower ground or water.
        int low = top - 1;
        for (int[] side : SIDES) {
            Column beside = field[fx + side[0]][fz + side[1]];
            if (beside.kind() == Kind.WATER) low = Math.min(low, beside.lowestWater() - 1);
            else if (beside.kind() == Kind.BANK && beside.excess() == 0) low = Math.min(low, (int) beside.stand());
        }
        low = Math.max(low, top - 9);
        boolean crack = cracks.contains(WatercourseTerrain.key(x, z));
        boolean scorched = crack;
        for (int[] side : SIDES) scorched |= cracks.contains(WatercourseTerrain.key(x + side[0], z + side[1]));
        boolean dark = scorched || away > 1.05 && Look.dark(seed, x, z);
        boolean warm = ragged < 2.1 || scorched || dark && ragged < 3.4;
        BlockState own = level.getBlockState(pos.setY(top));
        if (warm) {
            for (int y = top; y >= low; y--) {
                if (!natural(level.getBlockState(pos.setY(y)))) continue;
                level.setBlock(pos, dark ? look.dark() : look.at(seed, x, y, z), Block.UPDATE_CLIENTS);
            }
            // A crack runs down the face of a step as well.
            for (int y = top; crack && y >= Math.max(low, top - 3); y--) {
                BlockState state = level.getBlockState(pos.setY(y));
                if (state == look.dark() || natural(state)) level.setBlock(pos, MAGMA, Block.UPDATE_CLIENTS);
            }
        } else if (own.is(BlockTags.SNOW) || own.is(BlockTags.ICE) || own.is(Blocks.POWDER_SNOW)) {
            // Thawed: the rock that was under the snow, with loose stones in places.
            boolean loose = WatercourseBeds.patch(seed ^ ROCK_SALT, 5, x, z) > 66
                    && WatercourseFeature.holds(level.getBlockState(pos.setY(top - 1)));
            for (int y = top; y >= low; y--) {
                BlockState state = level.getBlockState(pos.setY(y));
                if (!state.is(BlockTags.SNOW) && !state.is(BlockTags.ICE) && !state.is(Blocks.POWDER_SNOW)) break;
                level.setBlock(pos, y == top && loose ? Blocks.GRAVEL.defaultBlockState() : Blocks.STONE.defaultBlockState(),
                        Block.UPDATE_CLIENTS);
            }
        }
        BlockPos above = new BlockPos(x, top + 1, z);
        if (!level.getBlockState(above).isAir()) return;
        if (away > 1.6 && !warm && dry(level, above, seed)) return;
        if (level.getBiome(above).value().coldEnoughToSnow(above, level.getSeaLevel())) {
            level.setBlock(above, WARM_AIR, Block.UPDATE_CLIENTS);
        }
    }

    private static final long PLANT_SALT = 0x486F74506C616E74L;

    /** A dead bush or dry grass in the thawed ground, in small patches. Returns whether something stands there. */
    private static boolean dry(WorldGenLevel level, BlockPos above, long seed) {
        int x = above.getX();
        int z = above.getZ();
        if (WatercourseBanks.noise(seed ^ PLANT_SALT, x / 5.0, z / 5.0) < 0.18) return false;
        int roll = (int) ((WatercoursePlanner.mix(seed ^ PLANT_SALT, x, z) >>> 1) % 100);
        if (roll >= 32) return false;
        BlockPos ground = above.below();
        BlockState under = level.getBlockState(ground);
        if (!natural(under) || !WatercourseFeature.holds(level.getBlockState(ground.below()))) return false;
        level.setBlock(ground, Blocks.COARSE_DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
        BlockState plant = roll < 12 ? Blocks.DEAD_BUSH.defaultBlockState() : roll < 26 ? SHORT_DRY : TALL_DRY;
        if (!plant.canSurvive(level, above)) return false;
        level.setBlock(above, plant, Block.UPDATE_CLIENTS);
        return true;
    }

    /** Dry grass, which older versions don't have. */
    private static final BlockState SHORT_DRY = plant("short_dry_grass");
    private static final BlockState TALL_DRY = plant("tall_dry_grass");

    private static BlockState plant(String name) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).orElse(Blocks.DEAD_BUSH).defaultBlockState();
    }

    /** Sets a boulder or a dead trunk on dry ground. */
    private void stand(WorldGenLevel level, Column[][] field, Piece piece, int x0, int z0) {
        int dx = piece.x() - x0;
        int dz = piece.z() - z0;
        if (dx < 0 || dx >= 16 || dz < 0 || dz >= 16) return;
        Column column = field[dx + 1][dz + 1];
        if (column.kind() != Kind.BANK || column.theme() != WatercourseTheme.HOT_SPRING) return;
        for (int[] side : SIDES) if (field[dx + 1 + side[0]][dz + 1 + side[1]].wet()) return;
        if (cracks.contains(WatercourseTerrain.key(piece.x(), piece.z()))) return;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(piece.x(), 0, piece.z());
        int top = top(level, column, pos);
        if (top == Integer.MIN_VALUE || level.getBlockState(pos.setY(top)).getBlock() instanceof FallingBlock) return;
        BlockState block = piece.trunk() ? Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState() : look.boulder();
        for (int k = 1; k <= piece.height(); k++) {
            BlockState there = level.getBlockState(pos.setY(top + k));
            if (!there.isAir() && !there.is(Blocks.LIGHT) && !there.canBeReplaced()) return;
            level.setBlock(pos, block, Block.UPDATE_CLIENTS);
        }
        if (level.getBiome(pos).value().coldEnoughToSnow(pos, level.getSeaLevel()) && level.getBlockState(pos.move(0, 1, 0)).isAir()) {
            level.setBlock(pos, WARM_AIR, Block.UPDATE_CLIENTS);
        }
    }
}
