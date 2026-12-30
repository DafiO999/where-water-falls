package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import wherewaterfalls.CoralFalls.Land;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Finds places for sulfur springs in dry and bare land above ground: windswept hills, savannas, badlands and deserts, on
 * slopes that are there. What a place becomes is worked out by {@link SulfurSpring}.
 *
 * <p>The world is divided into squares that hold one at most, and few of them do. They rank below every other water of the
 * mod: they are planned after it and only where nothing else is, so no stream changes because of one.
 */
final class SulfurSprings {
    private static final long SALT = 0x53756C6653707273L;
    /** Size of the squares, and how far from their edges a source stays, so that all of its spring lies inside. */
    static final int SQUARE = 512;
    private static final int EDGE = 84;
    /** The share of squares that are looked at. */
    static final double CHANCE = 0.14;
    /** Spacing of the first look at the climate, and of that at the height of the land. */
    private static final int CLIMATE = 56;
    private static final int COARSE = 16;
    /** Places looked at closely in a square, and how far they lie apart. */
    private static final int TRIES = 5;
    private static final int APART = 48;
    /** The slope water steps down best on, and the steepest pools still hold on to. */
    private static final double BEST = 0.36;
    private static final double STEEPEST = 0.72;
    /** Columns kept between a spring and any other water of the mod. */
    private static final int CLEAR = 6;
    /** Chunks kept around whatever the game may build there. */
    private static final int BUILT = 3;

    static final LongAdder SEARCHED = new LongAdder();
    static final LongAdder LOOKED = new LongAdder();
    static final LongAdder NANOS = new LongAdder();

    private final WatercourseTerrain.World world;
    private final Others others;
    private final WatercoursePlanner.Lru<Optional<SulfurSpring>> squares = new WatercoursePlanner.Lru<>(512);

    /** Tells whether other water of the mod lies where a spring would change the land. */
    interface Others {
        boolean clear(WatercourseTerrain terrain, SulfurSpring spring);
    }

    SulfurSprings(WatercourseTerrain.World world, Others others) {
        this.world = world;
        this.others = others;
    }

    static SulfurSprings of(ServerLevel level) {
        return Era.of(level).sulfur();
    }

    /** Makes the shared ones of an era. */
    static SulfurSprings shared(ServerLevel level, Era era) {
        return new SulfurSprings(WatercourseTerrain.World.of(level, era), others(era.rivers(), era.caves(), era.walls(), era.lagoons(), era));
    }

    /** The same with nothing planned yet, for checking that springs don't depend on what was planned first. */
    static SulfurSprings detached(ServerLevel level) {
        return new SulfurSprings(WatercourseTerrain.World.of(level, Era.of(level)), others(WatercoursePlanner.detached(level),
                UndergroundPlanner.detached(level, true), WeepingWalls.detached(level), CoralFalls.detached(level), Era.of(level)));
    }

    private static Others others(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons, Era era) {
        return (terrain, spring) -> clear(planner, underground, walls, lagoons, era, terrain, spring);
    }

    /** The springs that reach into a block area. Each lies wholly inside its square. */
    List<SulfurSpring> touching(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        if (world.site() != null) return world.site().places(SulfurSpring.class, one -> one.covers(minX, minZ, maxX, maxZ));
        List<SulfurSpring> found = new ArrayList<>(1);
        for (int x = Math.floorDiv(minX, SQUARE); x <= Math.floorDiv(maxX, SQUARE); x++) {
            for (int z = Math.floorDiv(minZ, SQUARE); z <= Math.floorDiv(maxZ, SQUARE); z++) {
                SulfurSpring spring = at(x, z);
                if (spring != null && spring.covers(minX, minZ, maxX, maxZ)) found.add(spring);
            }
        }
        return found;
    }

    /** Whether a spring reaches into a block area. */
    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return !touching(minX, minZ, maxX, maxZ).isEmpty();
    }

    /** The spring of a square, or null. */
    SulfurSpring at(int squareX, int squareZ) {
        return squares.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            var random = new SplittableRandom(WatercoursePlanner.mix(world.seed() ^ SALT, squareX, squareZ));
            // The same draw for every setting, so whatever is left of them stays where it was.
            if (random.nextDouble() >= CHANCE * world.settings().common(Setting.SULFUR_SPRINGS, Setting.SULFUR_SPRINGS_COMMON)) return Optional.empty();
            long start = System.nanoTime();
            SEARCHED.increment();
            Optional<SulfurSpring> found = Optional.ofNullable(find(squareX, squareZ));
            NANOS.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** Whether the land of a biome is bare or dry enough for sulfur to show. */
    static boolean fits(Holder<Biome> biome) {
        if (biome.is(Biomes.ERODED_BADLANDS) || WaterfallBiomes.floating(biome) || WaterfallBiomes.glacier(biome)) return false;
        return WaterfallBiomes.canyon(biome) || WaterfallBiomes.savanna(biome) || WaterfallBiomes.desert(biome) || biome.is(Biomes.WINDSWEPT_HILLS)
                || biome.is(Biomes.WINDSWEPT_GRAVELLY_HILLS) || biome.is(Biomes.STONY_PEAKS) || biome.is(Biomes.WINDSWEPT_SAVANNA);
    }

    private static boolean fits(WatercourseTerrain terrain, int x, int y, int z) {
        Holder<Biome> biome = terrain.biome(x, y, z);
        // The springs of cold land are of another kind.
        return fits(biome) && !biome.value().coldEnoughToSnow(new BlockPos(x, y + 12, z), terrain.seaLevel());
    }

    private record Spot(int x, int z, double worth) {}

    private SulfurSpring find(int squareX, int squareZ) {
        int size = SQUARE - 2 * EDGE;
        int x0 = squareX * SQUARE + EDGE;
        int z0 = squareZ * SQUARE + EDGE;
        var terrain = new WatercourseTerrain(world);
        int good = 0;
        for (int i = 0; i <= size / CLIMATE; i++) {
            for (int j = 0; j <= size / CLIMATE; j++) {
                if (fits(terrain.biome(x0 + i * CLIMATE, world.seaLevel() + 20, z0 + j * CLIMATE))) good++;
            }
        }
        if (good < 3) return null;
        LOOKED.increment();
        var ground = new Land(terrain);
        for (Spot spot : spots(terrain, x0, z0, size)) {
            SulfurSpring.Site site = site(ground, spot);
            if (site == null) continue;
            int x = (int) Math.floor(site.x());
            int z = (int) Math.floor(site.z());
            int endX = (int) (x + 34 * Math.cos(site.way()));
            int endZ = (int) (z + 34 * Math.sin(site.way()));
            if (!Lands.has(terrain, x, z) || terrain.nearVillage(x, z) || !fits(terrain, x, terrain.floor(x, z), z)
                    || !fits(terrain, endX, terrain.floor(endX, endZ), endZ)) continue;
            if (terrain.nearBuilding(x, z, BUILT) || terrain.nearBuilding(endX, endZ, BUILT)) continue;
            var spring = new SulfurSpring(ground, site, WatercoursePlanner.mix(world.seed() ^ SALT + 1, x, z));
            if (spring.fault != null || !spring.within(squareX * SQUARE, squareZ * SQUARE, SQUARE)) continue;
            if (others.clear(terrain, spring)) return spring;
        }
        return null;
    }

    /** Slopes of a square from widely spaced heights, the best first. */
    private List<Spot> spots(WatercourseTerrain terrain, int x0, int z0, int size) {
        int around = 2;
        int count = size / COARSE + 1 + 2 * around;
        int[][] high = new int[count][count];
        for (int i = 0; i < count; i++) {
            for (int j = 0; j < count; j++) high[i][j] = terrain.about(x0 + (i - around) * COARSE, z0 + (j - around) * COARSE);
        }
        List<Spot> found = new ArrayList<>();
        for (int i = around; i < count - around; i++) {
            for (int j = around; j < count - around; j++) {
                if (high[i][j] < world.seaLevel() + 4) continue;
                double dx = (high[i - 1][j] - high[i + 1][j]) / (2.0 * COARSE);
                double dz = (high[i][j - 1] - high[i][j + 1]) / (2.0 * COARSE);
                double steep = Math.hypot(dx, dz);
                if (steep > STEEPEST) continue;
                // A slope that goes on for a while, seen along the axis it falls most on.
                int a = Math.abs(dx) > Math.abs(dz) ? (int) Math.signum(dx) : 0;
                int b = a == 0 ? (int) Math.signum(dz) : 0;
                double goes = (high[i][j] - high[i + 2 * a][j + 2 * b]) / (2.0 * COARSE);
                double worth = 1 - Math.abs(steep - BEST) / BEST - 1.1 * Math.abs(goes - Math.max(Math.abs(dx), Math.abs(dz)))
                        + 0.55 * ((WatercoursePlanner.mix(world.seed() ^ SALT + 2, x0 + i, z0 + j) >>> 11) * 0x1.0p-53);
                if (world.seaLevel() > high[i + 2 * a][j + 2 * b]) worth -= 1;
                int x = x0 + (i - around) * COARSE;
                int z = z0 + (j - around) * COARSE;
                if (worth > -0.6 && fits(terrain.biome(x, high[i][j], z))) found.add(new Spot(x, z, worth));
            }
        }
        found.sort(Comparator.comparingDouble((Spot spot) -> -spot.worth).thenComparingInt(Spot::x).thenComparingInt(Spot::z));
        List<Spot> kept = new ArrayList<>();
        for (Spot spot : found) {
            if (kept.size() == TRIES) break;
            if (kept.stream().noneMatch(other -> Math.hypot(other.x - spot.x, other.z - spot.z) < APART)) kept.add(spot);
        }
        return kept;
    }

    /** Looks at the land of a spot closely, or gives it up. */
    private static SulfurSpring.Site site(Land land, Spot spot) {
        double sumX = 0;
        double sumZ = 0;
        double all = 0;
        for (int i = -2; i <= 2; i++) {
            for (int j = -2; j <= 2; j++) {
                double high = land.at(spot.x + 9 * i, spot.z + 9 * j);
                sumX -= i * high;
                sumZ -= j * high;
                all += i * i;
            }
        }
        sumX /= 9 * all;
        sumZ /= 9 * all;
        double steep = Math.hypot(sumX, sumZ);
        if (steep > STEEPEST) return null;
        double way = Math.atan2(sumZ, sumX);
        // The source lies above the spot, so that the spring has its middle there.
        return new SulfurSpring.Site(spot.x - 14 * Math.cos(way), spot.z - 14 * Math.sin(way), way, steep);
    }

    // --- other water ---

    /** Whether no other water of the mod, above ground or below it, comes near a spring. */
    private static boolean clear(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons, Era era, WatercourseTerrain terrain,
                                 SulfurSpring spring) {
        if (!planner.allows(spring)) return false;
        int x1 = spring.x0 + spring.wide - 1;
        int z1 = spring.z0 + spring.deep - 1;
        if (era.taken(Era.Rank.SULFUR, spring.x0 - CLEAR, spring.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR)) return false;
        if (walls.covers(spring.x0, spring.z0, x1, z1) || !lagoons.touching(spring.x0, spring.z0, x1, z1).isEmpty()) return false;
        List<WatercourseShape> shapes = planner.shapesTouching(spring.x0 - CLEAR, spring.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR);
        if (!shapes.isEmpty()) {
            for (int c = 0; c < spring.level.length; c++) {
                if (!spring.touched(c)) continue;
                int x = spring.x(c);
                int z = spring.z(c);
                // Every third column is near enough to each of them.
                if (Math.floorMod(x, 3) != 0 || Math.floorMod(z, 3) != 0) continue;
                for (int[] side : NEAR) {
                    if (WatercourseFeature.classify(shapes, terrain, x + side[0], z + side[1]).kind() != WatercourseFeature.Kind.NONE) return false;
                }
            }
        }
        for (int cx = spring.x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = spring.z0 >> 4; cz <= z1 >> 4; cz++) {
                UndergroundRiver river = underground.at(cx << 4, cz << 4).orElse(null);
                int[][] tops = river == null ? null : UndergroundFeature.tops(river, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int c = spring.index((cx << 4) + (i >> 4), (cz << 4) + (i & 15));
                    if (c >= 0 && spring.changed(c) && tops[i >> 4][i & 15] > spring.lowest(c) - 8) return false;
                }
            }
        }
        return true;
    }

    private static final int[][] NEAR = {{0, 0}, {CLEAR, 0}, {-CLEAR, 0}, {0, CLEAR}, {0, -CLEAR}};
}
