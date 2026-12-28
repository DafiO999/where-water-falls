package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import wherewaterfalls.UndergroundFeature.Column;
import wherewaterfalls.UndergroundPools.Basin;
import wherewaterfalls.UndergroundRiver.Beam;
import wherewaterfalls.UndergroundRiver.Hall;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Hot springs in a few halls of the underground rivers: a lake that steams under its fall, steps of warm pools, basins
 * and geysers in mounds of crust. See {@link HotSprings} for those under the open sky.
 *
 * <p>Which halls these are is decided once the river is complete, with random numbers of its own, so every other hall
 * stays as it was.
 */
final class HotSpringHalls {
    /** Mixes of rock for the walls: mostly the ground as it is, with dark rock in broad patches; null leaves the ground. */
    static final Block[][] ROCKS = {
            {null, null, null, Blocks.TUFF, Blocks.TUFF, null},
            {null, null, Blocks.SMOOTH_BASALT, Blocks.SMOOTH_BASALT, null, null},
            {null, null, null, Blocks.BLACKSTONE, null, null},
            {null, Blocks.TUFF, null, null, null, Blocks.SMOOTH_BASALT}};
    static final Block[] BED = {Blocks.TUFF, Blocks.CALCITE, Blocks.CALCITE, Blocks.DRIPSTONE_BLOCK};

    private static final long SALT = 0x486F7448616C6C21L;
    private static final long PART_SALT = 0x486F745061727421L;
    private static final long GROUND_SALT = 0x486F7447726F756EL;
    /** How many of the halls where one fits have a hot spring. */
    private static final double SHARE = 0.057;
    /** The narrowest hall with room for one. */
    private static final double LEAST_HALL = 9;
    /** The bed of a lake is split into squares this wide, with at most one group of magma in each. */
    private static final int CELL = 8;
    /** How deep magma still shows and bubbles. */
    private static final int DEEPEST = 6;

    private HotSpringHalls() {}

    // --- in the plan

    /** Whether a hot spring fits a hall: in plain rock, away from ice, lush caves, sulfur and hidden rooms. */
    static boolean fits(UndergroundRiver river, int index, WatercourseTerrain terrain) {
        Hall hall = river.halls.get(index);
        if (river.lava() || hall.rim().radius() < LEAST_HALL
                || river.treasure != null && river.treasure.hall() == index) {
            return false;
        }
        if (hall.theme() != UndergroundTheme.LIMESTONE && hall.theme() != UndergroundTheme.CRYSTAL
                && hall.theme() != UndergroundTheme.DEEP && hall.theme() != UndergroundTheme.HOT_SPRING) {
            return false;
        }
        Holder<Biome> cave = terrain.biome((int) Math.floor(hall.x()), hall.pool() + 4, (int) Math.floor(hall.z()));
        return !cave.is(Biomes.LUSH_CAVES) && !cave.is(Biomes.DEEP_DARK);
    }

    /** Turns a few halls of a finished river into hot springs. */
    static UndergroundRiver claim(UndergroundRiver river, WatercourseTerrain terrain) {
        List<Hall> halls = null;
        List<Beam> beams = null;
        for (int i = 0; i < river.halls.size(); i++) {
            var random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ SALT, i, 1));
            if (random.nextDouble() >= SHARE * terrain.settings().common(Setting.HOT_HALLS, Setting.HOT_HALLS_COMMON) || !fits(river, i, terrain)) continue;
            if (halls == null) {
                halls = new ArrayList<>(river.halls);
                beams = new ArrayList<>(river.beams);
            }
            Hall hall = halls.get(i);
            // The giant crystals of a geode don't belong here.
            beams.removeIf(beam -> beam.crystal()
                    && Math.hypot(beam.x0() - hall.x(), beam.z0() - hall.z()) < hall.rim().reach() + 2);
            Hall stepped = random.nextDouble() < 0.6 ? SulfurFalls.terraced(river, i, random) : hall;
            halls.set(i, stepped.themed(UndergroundTheme.HOT_SPRING));
        }
        if (halls == null) return river;
        return new UndergroundRiver(river.key, river.points, river.strands, river.drops, halls, river.springs, river.rocks,
                beams, river.impacts, river.ways, river.shafts, river.seeps, river.inflow, river.contacts, river.treasure);
    }

    private static SplittableRandom random(UndergroundRiver river, Hall hall) {
        return new SplittableRandom(WatercoursePlanner.mix(river.key ^ PART_SALT, (int) hall.x(), (int) hall.z()));
    }

    /** Whether the whole lake of a hall is hot, or only the pools beside it. */
    static boolean lake(UndergroundRiver river, Hall hall) {
        return random(river, hall).nextDouble() < (hall.drop() >= 0 ? 0.65 : 0.4);
    }

    /** Lays the basins and vents of a hall that is a hot spring. A vent's mouth is below zero. */
    static void pools(UndergroundPools pools, UndergroundRiver river, Hall hall) {
        var random = random(river, hall);
        random.nextDouble();
        int stairs = random.nextDouble() < 0.5 ? 1 + random.nextInt(2) : 0;
        int basins = random.nextDouble() < 0.65 || stairs == 0 ? 2 + random.nextInt(5) : 0;
        int vents = random.nextDouble() < 0.5 ? 1 + random.nextInt(3) : 0;
        for (int i = 0; i < 12 * stairs && stairs > 0; i++) {
            double angle = between(random, -Math.PI, Math.PI);
            double out = hall.rim().at(angle) * between(random, 0.6, 0.86);
            if (pools.lay(river, hall, null, random, hall.x() + Math.cos(angle) * out, hall.z() + Math.sin(angle) * out,
                    angle + Math.PI, 1.5, 2 + random.nextInt(2), 0.6)) {
                stairs--;
            }
        }
        for (int i = 0; i < 60 && basins + vents > 0; i++) {
            boolean vent = vents > 0;
            double angle = between(random, -Math.PI, Math.PI);
            double small = random.nextDouble();
            double radius = vent ? between(random, 0.85, 1.25) : 1.4 + 2.1 * small * small;
            double shore = hall.lakeAt(angle);
            // Near the walls the roof comes down too low for water, and lower still for a geyser.
            double wall = hall.rim().at(angle) * (vent ? 0.74 : 0.84) - radius * 0.5;
            if (wall < shore + radius + 1) continue;
            double out = between(random, shore + radius * 0.5, wall - 0.5);
            double x = Math.floor(hall.x() + Math.cos(angle) * out) + 0.5;
            double z = Math.floor(hall.z() + Math.sin(angle) * out) + 0.5;
            int level = hall.pool() + 1 + (int) (Math.max(0, out - shore) * 0.2) + (vent ? 1 : 0) + random.nextInt(2);
            if (!pools.fits(river, hall, null, x, z, radius + UndergroundPools.RIM, level, false)) continue;
            pools.basins().add(new Basin(x, z, UndergroundPools.outline(random, radius), level, 1, 0, vent ? -1 : 0, 0));
            if (vent) vents--;
            else basins--;
        }
    }

    // --- in the world

    /** The hot spring a place lies in, or null. */
    private static Hall hall(UndergroundRiver river, int x, int z) {
        for (Hall hall : river.halls) {
            if (hall.theme() != UndergroundTheme.HOT_SPRING) continue;
            double dx = x + 0.5 - hall.x();
            double dz = z + 0.5 - hall.z();
            if (Math.hypot(dx, dz) < hall.rim().at(Math.atan2(dz, dx)) + 1) return hall;
        }
        return null;
    }

    /** How far a place lies outside the nearest basin, vents included or not. */
    private static double basin(UndergroundRiver river, int x, int z) {
        double nearest = Double.MAX_VALUE;
        for (Basin basin : river.pools.basins()) nearest = Math.min(nearest, basin.beyond(x + 0.5, z + 0.5));
        return nearest;
    }

    /** Whether a column of water is hot: the lake where all of it is, and the pools above it, but never the river. */
    private static boolean hot(UndergroundRiver river, Hall hall, Column column, int x, int z) {
        if (!column.wet() || column.outside() || hall == null || column.look().theme() != UndergroundTheme.HOT_SPRING) return false;
        if (column.water() == hall.pool()) return lake(river, hall);
        return column.water() > hall.pool() && (basin(river, x, z) < 1
                || hall.terraces() > 0 && !UndergroundFeature.onItsWay(river, x, z));
    }

    private static HotSprings.Look look(UndergroundRiver river, Hall hall) {
        return HotSprings.Look.of(new SplittableRandom(WatercoursePlanner.mix(river.key ^ GROUND_SALT, (int) hall.x(), (int) hall.z())));
    }

    /**
     * The ground or the bed at a place: pale crust in and beside hot water, and a few glowing cracks in dark rock
     * further off, clear of the river and of every way through. Null leaves the rock of the hall.
     *
     * @param path whether people walk here
     */
    static BlockState ground(UndergroundRiver river, Column column, Column[] beside, int x, int z, boolean path) {
        Hall hall = hall(river, x, z);
        if (hall == null) return null;
        HotSprings.Look look = look(river, hall);
        if (column.wet()) return hot(river, hall, column, x, z) ? look.at(river.key, x, column.floor(), z) : null;
        double angle = Math.atan2(z + 0.5 - hall.z(), x + 0.5 - hall.x());
        double lake = lake(river, hall) ? Math.hypot(x + 0.5 - hall.x(), z + 0.5 - hall.z()) - hall.lakeAt(angle) : Double.MAX_VALUE;
        double away = Math.min(lake, basin(river, x, z));
        for (int i = 0; i < beside.length; i++) {
            Column pool = beside[i];
            if (pool != null && hot(river, hall, pool, x, z) && Math.abs(column.floor() - pool.water()) <= 1) away = 0;
        }
        double uneven = UndergroundRiver.noise(river.key ^ GROUND_SALT, x / 3.0, 0, z / 3.0);
        if (away < 1.7 + 1.3 * uneven) return look.at(river.key, x, column.floor(), z);
        if (away > 11 || path) return null;
        double vein = Math.abs(UndergroundRiver.noise(river.key ^ GROUND_SALT + 1, x / 6.5, 0, z / 6.5));
        double where = UndergroundRiver.noise(river.key ^ GROUND_SALT + 2, x / 11.0, 0, z / 11.0);
        if (where < -0.05 || vein > 0.17 || UndergroundFeature.onItsWay(river, x, z) || near(river, x, z)) return null;
        return vein < 0.065 && away > 2.2 ? Blocks.MAGMA_BLOCK.defaultBlockState() : look.dark();
    }

    /** How high above the water the walls still glow. */
    private static final int GLOWING = 14;

    /** Glowing cracks in the lower walls, fewer the higher up; null where there is none. */
    static BlockState wall(UndergroundRiver river, int x, int y, int z) {
        double broad = UndergroundRiver.noise(river.key ^ GROUND_SALT + 3, x / 12.0, y / 12.0, z / 12.0);
        if (broad < -0.05) return null;
        double vein = Math.abs(UndergroundRiver.noise(river.key ^ GROUND_SALT + 4, x / 8.0, y / 6.0, z / 8.0));
        if (vein > 0.05) return null;
        Hall hall = hall(river, x, z);
        if (hall == null || y < hall.pool() - 1 || vein > 0.05 * (1 - (y - hall.pool()) / (double) GLOWING) || near(river, x, z)) return null;
        return Blocks.MAGMA_BLOCK.defaultBlockState();
    }

    /** Whether a gallery leads past close by. */
    private static boolean near(UndergroundRiver river, int x, int z) {
        for (UndergroundRiver.Way way : river.tunnels()) {
            for (int i = 0; i < way.size(); i++) {
                if (Math.hypot(way.x()[i] - x - 0.5, way.z()[i] - z - 0.5) < way.half()[i] + 2.5) return true;
            }
        }
        return false;
    }

    /** Lays magma under calm hot water, in small groups. */
    static void pool(SulfurFalls.Site site, UndergroundRiver river, Column column, Column[] beside, int x, int z, boolean spray) {
        Hall hall = hall(river, x, z);
        if (spray || !hot(river, hall, column, x, z) || column.water() - column.floor() > DEEPEST
                || UndergroundFeature.onItsWay(river, x, z)) {
            return;
        }
        for (Column other : beside) if (other != null && other.wet() && other.water() != column.water()) return;
        if (!magma(river, x, z) || !HotSprings.natural(site.get(x, column.floor(), z))) return;
        site.set(x, column.floor(), z, Blocks.MAGMA_BLOCK.defaultBlockState());
        for (int y = column.floor() + 1; y <= column.water(); y++) {
            if (!site.get(x, y, z).is(Blocks.WATER)) return;
            // The top block stays plain water, so nobody swimming on it is pulled down.
            site.set(x, y, z, y == column.water() ? HotSprings.WARM_WATER : HotSprings.BUBBLES);
        }
    }

    private static boolean magma(UndergroundRiver river, int x, int z) {
        for (Basin basin : river.pools.basins()) {
            if (basin.beyond(x + 0.5, z + 0.5) > 0.5) continue;
            long roll = WatercoursePlanner.mix(river.key ^ GROUND_SALT, (int) Math.floor(basin.x()), (int) Math.floor(basin.z())) >>> 1;
            if (basin.mouth() < 0 || basin.rim().radius() < 1.4 || roll % 100 >= 95) return false;
            double angle = (roll >> 8 & 1023) / 163.0;
            double out = basin.rim().radius() * 0.35;
            return HotSprings.group(roll, basin.rim().radius() < 2.2 ? 0 : 0.4, x, z, basin.x() + Math.cos(angle) * out, basin.z() + Math.sin(angle) * out);
        }
        int cellX = Math.floorDiv(x, CELL);
        int cellZ = Math.floorDiv(z, CELL);
        long roll = WatercoursePlanner.mix(river.key ^ GROUND_SALT, cellX, cellZ) >>> 1;
        if (roll % 100 >= 80) return false;
        return HotSprings.group(roll, 0.4, x, z, cellX * CELL + 2 + (roll >> 8 & 1023) / 1023.0 * (CELL - 4),
                cellZ * CELL + 2 + (roll >> 20 & 1023) / 1023.0 * (CELL - 4));
    }

    /** A low boulder of dark rock in a group of them. */
    static BlockState boulder(UndergroundRiver river, int x, int z) {
        Hall hall = hall(river, x, z);
        if (hall == null || !WatercourseBeds.boulders(river.key, x, z)) return null;
        return look(river, hall).boulder();
    }

    /** Notes the hot water and the geysers of a chunk, for their steam. */
    static void remember(ChunkAccess chunk, UndergroundRiver river, Column[][] field) {
        if (river.halls.stream().noneMatch(hall -> hall.theme() == UndergroundTheme.HOT_SPRING)) return;
        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        List<BlockPos> water = new ArrayList<>();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                if (column == null || column.solid() || !hot(river, hall(river, x0 + dx, z0 + dz), column, x0 + dx, z0 + dz)) continue;
                // Not where a fall comes down.
                BlockPos surface = new BlockPos(x0 + dx, column.water(), z0 + dz);
                if (chunk.getFluidState(surface).isSource()) water.add(surface);
            }
        }
        if (water.isEmpty()) return;
        List<BlockPos> rock = new ArrayList<>();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                if (column == null || column.solid() || column.wet() || column.look().theme() != UndergroundTheme.HOT_SPRING) continue;
                BlockPos pos = new BlockPos(x0 + dx, column.floor(), z0 + dz);
                if (chunk.getBlockState(pos).is(Blocks.MAGMA_BLOCK)) rock.add(pos);
            }
        }
        HotSpringEffects.glow(chunk, rock);
        List<HotSprings.Geyser> geysers = new ArrayList<>();
        for (HotSprings.Geyser geyser : geysers(river)) if (water.contains(geyser.vent())) geysers.add(geyser);
        HotSpringEffects.add(chunk, water, geysers);
    }

    static List<HotSprings.Geyser> geysers(UndergroundRiver river) {
        List<HotSprings.Geyser> geysers = new ArrayList<>();
        for (Basin basin : river.pools.basins()) {
            if (basin.mouth() >= 0) continue;
            BlockPos vent = BlockPos.containing(basin.x(), basin.level(), basin.z());
            geysers.add(new HotSprings.Geyser(vent, 5 + (int) ((WatercoursePlanner.mix(river.key, vent.getX(), vent.getZ()) >>> 1) % 6)));
        }
        return geysers;
    }

    /** What a hall has, for the debug commands. */
    static String describe(UndergroundRiver river, Hall hall) {
        int stairs = 0;
        int basins = 0;
        int vents = 0;
        int magma = 0;
        for (Basin basin : river.pools.basins()) {
            if (Math.hypot(basin.x() - hall.x(), basin.z() - hall.z()) > hall.rim().reach()) continue;
            if (basin.mouth() < 0) vents++;
            else if (basin.mouth() == 0) basins++;
            else stairs++;
        }
        int reach = (int) hall.rim().reach();
        for (int x = (int) hall.x() - reach; x <= hall.x() + reach; x++) {
            for (int z = (int) hall.z() - reach; z <= hall.z() + reach; z++) {
                boolean pool = basin(river, x, z) < 0;
                boolean lake = !pool && lake(river, hall) && !UndergroundFeature.onItsWay(river, x, z)
                        && Math.hypot(x - hall.x(), z - hall.z()) < hall.lakeAt(Math.atan2(z - hall.z(), x - hall.x()));
                if ((pool || lake) && magma(river, x, z)) magma++;
            }
        }
        return (lake(river, hall) ? hall.drop() >= 0 ? "plunge " : "lake " : "") + (hall.terraces() > 0 ? "terraces " : "")
                + stairs + " stair basins, " + basins + " basins, " + vents + " geysers, " + magma + " magma"
                + geysers(river).stream().filter(geyser -> Math.hypot(geyser.vent().getX() - hall.x(), geyser.vent().getZ() - hall.z())
                < hall.rim().reach()).map(geyser -> " vent " + geyser.vent().toShortString()).collect(java.util.stream.Collectors.joining());
    }

    private static double between(SplittableRandom random, double low, double high) {
        return low + random.nextDouble() * (high - low);
    }
}
