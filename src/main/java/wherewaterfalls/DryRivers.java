package wherewaterfalls;

import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Finds places in dry country where a river once came down over an edge, and has long run dry. What is left of it is worked
 * out by {@link DryRiver}.
 *
 * <p>The world is divided into squares that hold one at most, and few do. They rank below every water of the mod: they are
 * planned after it and only where nothing else is, so no river changes because of one.
 */
final class DryRivers {
    private static final long SALT = 0x4472795269766572L;
    /** Size of the squares, and how far from their edges the old fall stays, so that much of its river lies inside. */
    static final int SQUARE = 512;
    private static final int EDGE = 40;
    /** Spacing of the first look at the climate, and of that at the height of the land. */
    private static final int CLIMATE = 61;
    private static final int COARSE = 16;
    /** Places looked at closely in a square, how many when other water leaves less room, and how far they lie apart. */
    private static final int TRIES = 20;
    private static final int MOST_TRIES = 48;
    private static final int APART = 32;
    /** A river this long is good enough; otherwise the longest of the square is taken. */
    private static final int LONG = 150;
    /** How far the land has to come down within two steps of the first look. */
    private static final int LEAST_DROP = 6;
    /** Blocks between a dry river and any water of the mod. */
    private static final int CLEAR = 6;
    /** Chunks kept around whatever the game may build there. */
    private static final int BUILT = 2;

    static final LongAdder SEARCHED = new LongAdder();
    static final LongAdder LOOKED = new LongAdder();
    /** Places that suit the land, and those of them that other water took. */
    static final LongAdder FITTING = new LongAdder();
    static final LongAdder CROWDED = new LongAdder();
    static final LongAdder NANOS = new LongAdder();

    private final WatercourseTerrain.World world;
    private final Others others;
    private final WatercoursePlanner.Lru<Optional<DryRiver>> squares = new WatercoursePlanner.Lru<>(512);

    /** Tells whether water of the mod lies where a dry river would change the land. */
    interface Others {
        boolean clear(WatercourseTerrain terrain, DryRiver river);

        /** Tells the same for single places of an area, before anything is planned there. */
        DryRiver.Free around(WatercourseTerrain terrain, int x0, int z0, int size);
    }

    DryRivers(WatercourseTerrain.World world, Others others) {
        this.world = world;
        this.others = others;
    }

    static DryRivers of(ServerLevel level) {
        return Era.of(level).dry();
    }

    /** Makes the shared ones of an era. */
    static DryRivers shared(ServerLevel level, Era era) {
        return new DryRivers(WatercourseTerrain.World.of(level, era), others(era.rivers(), era.caves(), era.walls(), era.lagoons(), era));
    }

    /** The same with nothing planned yet, for checking that they don't depend on what was planned first. */
    static DryRivers detached(ServerLevel level) {
        return new DryRivers(WatercourseTerrain.World.of(level, Era.of(level)), others(WatercoursePlanner.detached(level),
                UndergroundPlanner.detached(level, true), WeepingWalls.detached(level), CoralFalls.detached(level), Era.of(level)));
    }

    private static Others others(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons, Era era) {
        return new Others() {
            @Override
            public boolean clear(WatercourseTerrain terrain, DryRiver river) {
                return DryRivers.clear(planner, underground, walls, lagoons, era, terrain, river);
            }

            @Override
            public DryRiver.Free around(WatercourseTerrain terrain, int x0, int z0, int size) {
                List<WatercourseShape> shapes = planner.shapesTouching(x0, z0, x0 + size - 1, z0 + size - 1);
                return (atX, atZ) -> shapes.isEmpty() || WatercourseFeature.classify(shapes, terrain, atX, atZ).kind() == WatercourseFeature.Kind.NONE;
            }
        };
    }

    /** The dry rivers that reach into a block area. Each lies wholly inside its square. */
    List<DryRiver> touching(int minX, int minZ, int maxX, int maxZ) {
        if (world.shared()) return List.of();
        if (world.site() != null) return world.site().places(DryRiver.class, one -> one.covers(minX, minZ, maxX, maxZ));
        List<DryRiver> found = new ArrayList<>(1);
        for (int x = Math.floorDiv(minX, SQUARE); x <= Math.floorDiv(maxX, SQUARE); x++) {
            for (int z = Math.floorDiv(minZ, SQUARE); z <= Math.floorDiv(maxZ, SQUARE); z++) {
                DryRiver river = at(x, z);
                if (river != null && river.covers(minX, minZ, maxX, maxZ)) found.add(river);
            }
        }
        return found;
    }

    /** Whether one of them lies in a block area. */
    boolean covers(int minX, int minZ, int maxX, int maxZ) {
        return !touching(minX, minZ, maxX, maxZ).isEmpty();
    }

    /** The dry river of a square, or null. */
    DryRiver at(int squareX, int squareZ) {
        return squares.get(WatercourseTerrain.key(squareX, squareZ), () -> {
            var random = new SplittableRandom(WatercoursePlanner.mix(world.seed() ^ SALT, squareX, squareZ));
            // Every square is looked at: hardly any holds dry land with an edge that no other water has. Those that are left
            // when fewer are wanted stay where they were.
            if (random.nextDouble() >= world.settings().common(Setting.DRY, Setting.DRY_COMMON)) return Optional.empty();
            long start = System.nanoTime();
            SEARCHED.increment();
            Optional<DryRiver> found = Optional.ofNullable(find(squareX, squareZ));
            NANOS.add(System.nanoTime() - start);
            return found;
        }).orElse(null);
    }

    /** Whether it hardly ever rains in a biome, so that a bed without water makes sense there. */
    static boolean dry(Holder<Biome> biome) {
        return WaterfallBiomes.desert(biome) || WaterfallBiomes.canyon(biome) || WaterfallBiomes.savanna(biome);
    }

    /** Whether a dry river may run on in a biome: a little of the grassland around dry country will do. */
    static boolean passes(Holder<Biome> biome) {
        return dry(biome) || biome.is(Biomes.PLAINS) || biome.is(Biomes.SUNFLOWER_PLAINS);
    }

    // --- finding an edge ---

    /** The upper end of a steep piece of land, and the way down from it in radians from +x towards +z. */
    record Spot(int x, int z, double way, double worth) {}

    private DryRiver find(int squareX, int squareZ) {
        int size = SQUARE - 2 * EDGE;
        int x0 = squareX * SQUARE + EDGE;
        int z0 = squareZ * SQUARE + EDGE;
        var terrain = new WatercourseTerrain(world);
        int sea = world.seaLevel() - 1;
        boolean any = false;
        for (int i = 0; i <= size / CLIMATE && !any; i++) {
            for (int j = 0; j <= size / CLIMATE && !any; j++) any = dry(terrain.biome(x0 + i * CLIMATE, sea + 12, z0 + j * CLIMATE));
        }
        if (!any) return null;
        LOOKED.increment();
        var ground = new CoralFalls.Land(terrain);
        int[] bounds = {squareX * SQUARE, squareZ * SQUARE, SQUARE};
        DryRiver best = null;
        // Other water takes long to plan, so it is only asked for where there is a place at all.
        DryRiver.Free free = null;
        List<Spot> spots = spots(terrain, x0, z0, size, sea);
        for (int i = 0; i < spots.size() && (i < TRIES || free != null) && (best == null || best.count < LONG); i++) {
            Spot spot = spots.get(i);
            if (!Lands.has(terrain, spot.x, spot.z) || free != null && !free.at(spot.x, spot.z)) continue;
            long seed = WatercoursePlanner.mix(world.seed() ^ SALT + 1, spot.x, spot.z);
            var river = new DryRiver(ground, spot, seed, bounds, free == null ? (x, z) -> true : free);
            if (river.fault != null || best != null && river.count <= best.count || built(terrain, river)) continue;
            FITTING.increment();
            if (others.clear(terrain, river)) best = river;
            else {
                CROWDED.increment();
                if (free != null) continue;
                // From here on every river of the square keeps away from it, this one too.
                free = others.around(terrain, squareX * SQUARE, squareZ * SQUARE, SQUARE);
                i--;
            }
        }
        return best;
    }

    private static boolean built(WatercourseTerrain terrain, DryRiver river) {
        for (int k = 0; k < river.count; k += 24) {
            int x = (int) river.xs[k];
            int z = (int) river.zs[k];
            if (terrain.nearVillage(x, z) || terrain.nearBuilding(x, z, BUILT) || WaterfallBiomes.floating(terrain.biome(x, terrain.floor(x, z), z))) return true;
        }
        return false;
    }

    /** Steep pieces of the dry land of a square from widely spaced heights, the best first. */
    private List<Spot> spots(WatercourseTerrain terrain, int x0, int z0, int size, int sea) {
        int around = 2;
        int count = size / COARSE + 1 + 2 * around;
        int[][] high = new int[count][count];
        for (int i = 0; i < count; i++) {
            for (int j = 0; j < count; j++) high[i][j] = terrain.about(x0 + (i - around) * COARSE, z0 + (j - around) * COARSE);
        }
        List<Spot> found = new ArrayList<>();
        for (int i = around; i < count - around; i++) {
            for (int j = around; j < count - around; j++) {
                int here = high[i][j];
                if (here < sea + LEAST_DROP + 3) continue;
                double best = 0;
                double way = 0;
                for (int k = 0; k < 8; k++) {
                    int dx = (int) Math.round(Math.cos(k * Math.PI / 4));
                    int dz = (int) Math.round(Math.sin(k * Math.PI / 4));
                    int near = here - high[i + dx][j + dz];
                    int far = here - high[i + 2 * dx][j + 2 * dz];
                    if (Math.max(near, far) < LEAST_DROP || high[i + 2 * dx][j + 2 * dz] < sea + 2) continue;
                    // An edge with level land behind it, not the side of a peak.
                    int behind = high[i - dx][j - dz] - here;
                    double worth = Math.min(Math.max(near, 0.8 * far), 20) - 0.5 * Math.max(0, -behind - 1) - 0.25 * Math.max(0, behind - 5);
                    if (worth <= best) continue;
                    best = worth;
                    way = Math.atan2(dz, dx);
                }
                if (best <= 0) continue;
                int x = x0 + (i - around) * COARSE;
                int z = z0 + (j - around) * COARSE;
                if (!dry(terrain.biome(x, here, z))) continue;
                found.add(new Spot(x, z, way, best + 10 * ((WatercoursePlanner.mix(world.seed() ^ SALT + 2, x, z) >>> 11) * 0x1.0p-53)));
            }
        }
        found.sort(Comparator.comparingDouble((Spot spot) -> -spot.worth).thenComparingInt(Spot::x).thenComparingInt(Spot::z));
        List<Spot> kept = new ArrayList<>();
        for (Spot spot : found) {
            if (kept.size() == MOST_TRIES) break;
            if (kept.stream().noneMatch(other -> Math.hypot(other.x - spot.x, other.z - spot.z) < APART) && ahead(terrain, spot, sea)) kept.add(spot);
        }
        return kept;
    }

    /** Whether there is dry land for the river to run on below the edge, in one of three ways. */
    private static boolean ahead(WatercourseTerrain terrain, Spot spot, int sea) {
        for (int turn = -1; turn <= 1; turn++) {
            boolean dry = true;
            for (int away = 36; away <= 68 && dry; away += 16) {
                int x = spot.x + (int) Math.round(away * Math.cos(spot.way + 0.5 * turn));
                int z = spot.z + (int) Math.round(away * Math.sin(spot.way + 0.5 * turn));
                int high = terrain.about(x, z);
                dry = high >= sea + 1 && passes(terrain.biome(x, high, z));
            }
            if (dry) return true;
        }
        return false;
    }

    // --- other water ---

    /** Whether no water of the mod, above ground or below it, comes near a dry river. */
    private static boolean clear(WatercoursePlanner planner, UndergroundPlanner underground, WeepingWalls walls, CoralFalls lagoons, Era era,
                                 WatercourseTerrain terrain, DryRiver river) {
        if (!planner.allows(river)) return false;
        int x1 = river.x0 + river.wide - 1;
        int z1 = river.z0 + river.deep - 1;
        if (era.taken(Era.Rank.DRY, river.x0 - CLEAR, river.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR)) return false;
        if (walls.covers(river.x0, river.z0, x1, z1) || !lagoons.touching(river.x0, river.z0, x1, z1).isEmpty()) return false;
        List<WatercourseShape> shapes = planner.shapesTouching(river.x0 - CLEAR, river.z0 - CLEAR, x1 + CLEAR, z1 + CLEAR);
        if (!shapes.isEmpty()) {
            for (int c = 0; c < river.out.length; c++) {
                if (!river.touched(c)) continue;
                int x = river.x0 + c / river.deep;
                int z = river.z0 + c % river.deep;
                // Every third column is near enough to each of them.
                if (Math.floorMod(x, 3) != 0 || Math.floorMod(z, 3) != 0) continue;
                for (int[] side : NEAR) {
                    if (WatercourseFeature.classify(shapes, terrain, x + side[0], z + side[1]).kind() != WatercourseFeature.Kind.NONE) return false;
                }
            }
        }
        for (int cx = river.x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = river.z0 >> 4; cz <= z1 >> 4; cz++) {
                if (!river.near(cx << 4, cz << 4)) continue;
                UndergroundRiver cave = underground.at(cx << 4, cz << 4).orElse(null);
                int[][] tops = cave == null ? null : UndergroundFeature.tops(cave, cx << 4, cz << 4);
                if (tops == null) continue;
                for (int i = 0; i < 256; i++) {
                    int c = river.index((cx << 4) + (i >> 4), (cz << 4) + (i & 15));
                    if (c >= 0 && river.touched(c) && tops[i >> 4][i & 15] > river.lowest(c) - 8) return false;
                }
            }
        }
        return true;
    }

    private static final int[][] NEAR = {{0, 0}, {CLEAR, 0}, {-CLEAR, 0}, {0, CLEAR}, {0, -CLEAR}};
}
