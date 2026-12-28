package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import wherewaterfalls.UndergroundFeature.Column;
import wherewaterfalls.UndergroundRiver.Beam;
import wherewaterfalls.UndergroundRiver.Hall;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Underground rivers in the look of the game's sulfur caves: broad bands of sulfur and cinnabar with calm tuff between
 * them, spikes in clusters, and pools with rims of sulfur.
 *
 * <p>Which halls look like this is decided once the river is complete, with random numbers of its own, so every other
 * river stays as it was. Blocks and biome are looked up by name: they came with Minecraft 26.2, and in older versions
 * no hall takes the theme.
 */
final class SulfurFalls {
    static final Block SULFUR = block("sulfur", Blocks.TUFF);
    static final Block CINNABAR = block("cinnabar", Blocks.TUFF);
    static final Block CHISELED = block("chiseled_sulfur", Blocks.TUFF);
    private static final Block SPIKE = block("sulfur_spike", Blocks.POINTED_DRIPSTONE);
    private static final Block POTENT = block("potent_sulfur", Blocks.TUFF);
    private static final boolean KNOWN = POTENT != Blocks.TUFF;
    private static final ResourceKey<Biome> CAVES = ResourceKey.create(Registries.BIOME,
            Identifier.withDefaultNamespace("sulfur_caves"));

    /** Mixes of rock. As in the game, sulfur runs beside cinnabar along the same contours; null leaves the ground. */
    static final Block[][] ROCKS = {
            {null, CINNABAR, Blocks.TUFF, SULFUR, SULFUR, CINNABAR},
            {Blocks.TUFF, Blocks.TUFF, SULFUR, SULFUR, SULFUR, CINNABAR},
            {Blocks.TUFF, SULFUR, CINNABAR, CINNABAR, Blocks.TUFF, SULFUR},
            {SULFUR, SULFUR, Blocks.TUFF, Blocks.TUFF, SULFUR, CINNABAR}};
    static final Block[] BED = {Blocks.TUFF, SULFUR, SULFUR, SULFUR, CINNABAR};

    private static final long SALT = 0x53756C66757246L;
    private static final long LOOK_SALT = 0x53756C4C6F6F6BL;
    private static final long GROWTH_SALT = 0x53756C47726F77L;
    /** Share of the rivers away from sulfur caves that have some sulfur halls anyway. */
    private static final double ELSEWHERE = 0.07;
    /** How far beyond its walls a hall still takes the look of sulfur caves. */
    private static final int NEAR = 24;
    /** Gas and geysers rise through at most this much water. */
    private static final int DEEPEST_VENT = 4;
    /** The bed is split into squares this wide, with at most one vent in each. */
    private static final int VENT_CELL = 8;

    private SulfurFalls() {}

    /** Where the theme reads and changes blocks. */
    interface Site {
        BlockState get(int x, int y, int z);

        void set(int x, int y, int z, BlockState state);
    }

    /**
     * Fills a place in a pool with what the theme has in it: a vent, or in shallows a spike that rises out of the water.
     *
     * @return whether nothing else may grow there
     */
    static boolean pool(Site site, Column column, long key, int x, int z, boolean spray, RandomSource random) {
        if (column.outside()) return false;
        if (vent(site, key, column, x, z)) return true;
        int depth = column.water() - column.floor();
        if (spray || depth > 1 || cluster(key, x, z) < 0.35) return false;
        return stand(site, column.look(), key, x, column.floor(), z, column.roof() - column.water(), depth, random);
    }

    private static Block block(String name, Block missing) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).orElse(missing);
    }

    // --- in the plan

    /**
     * Gives a finished river's halls in and near sulfur caves this theme, and those of a few rivers elsewhere. It comes
     * after everything else is planned: its pools would keep some ways in out, and another river would take its place.
     */
    static UndergroundRiver claim(UndergroundRiver river, WatercourseTerrain terrain) {
        if (!KNOWN || river.lava()) return river;
        long key = river.key;
        List<Hall> halls = new ArrayList<>(river.halls);
        List<Beam> beams = new ArrayList<>(river.beams);
        double common = terrain.settings().common(Setting.SULFUR, Setting.SULFUR_COMMON);
        if (common == 0) return river;
        boolean chosen = new SplittableRandom(WatercoursePlanner.mix(key ^ SALT, 0, 0)).nextDouble() < ELSEWHERE * common;
        for (int i = 0; i < halls.size(); i++) {
            Hall hall = halls.get(i);
            var random = new SplittableRandom(WatercoursePlanner.mix(key ^ SALT, i, 1));
            Holder<Biome> cave = terrain.biome(floor(hall.x()), hall.pool() + 4, floor(hall.z()));
            if (cave.is(Biomes.LUSH_CAVES) || cave.is(Biomes.DEEP_DARK)) continue;
            boolean stray = chosen && hall.theme() != UndergroundTheme.ICE && random.nextDouble() < 0.8;
            if (!stray && !(near(hall, terrain) && Wanted.at(terrain.settings(), Setting.SULFUR_COMMON, key, i, 0))) continue;
            // The giant crystals of a geode don't belong here.
            beams.removeIf(beam -> beam.crystal()
                    && Math.hypot(beam.x0() - hall.x(), beam.z0() - hall.z()) < hall.rim().reach() + 2);
            halls.set(i, terraced(river, i, random).themed(UndergroundTheme.SULFUR));
        }
        if (halls.equals(river.halls)) return river;
        return new UndergroundRiver(key, river.points, river.strands, river.drops, halls, river.springs, river.rocks,
                beams, river.impacts, river.ways, river.shafts, river.seeps, river.inflow, river.contacts, river.treasure);
    }

    private static boolean near(Hall hall, WatercourseTerrain terrain) {
        double reach = hall.rim().reach() + NEAR;
        for (int side = -1; side < 6; side++) {
            double angle = side * Math.PI / 3;
            int x = floor(hall.x() + (side < 0 ? 0 : Math.cos(angle) * reach));
            int z = floor(hall.z() + (side < 0 ? 0 : Math.sin(angle) * reach));
            // A hall close under the land can lie right above them.
            if (terrain.biome(x, hall.pool() + 4, z).is(CAVES) || terrain.biome(x, hall.pool() - NEAR, z).is(CAVES)) return true;
        }
        return false;
    }

    /** Lets steps of shallow pools climb the side of most halls that is furthest from the river and from the ways in. */
    static Hall terraced(UndergroundRiver river, int index, SplittableRandom random) {
        Hall hall = river.halls.get(index);
        var points = river.points;
        if (hall.terraces() > 0 || hall.rim().radius() < 8 || random.nextDouble() > 0.8
                || river.treasure != null && river.treasure.hall() == index) {
            return hall;
        }
        double best = -1;
        double way = 0;
        for (int i = 0; i < 6; i++) {
            double angle = random.nextDouble() * Math.PI * 2;
            if (entered(river, hall, angle)) continue;
            double x = hall.x() + Math.cos(angle) * hall.rim().at(angle) * 0.7;
            double z = hall.z() + Math.sin(angle) * hall.rim().at(angle) * 0.7;
            double clear = Double.MAX_VALUE;
            for (int k = 0; k < points.size(); k++) {
                clear = Math.min(clear, Math.hypot(points.x[k] - x, points.z[k] - z) - points.half[k]);
            }
            if (clear > best) {
                best = clear;
                way = angle;
            }
        }
        if (best < 0) return hall;
        return new Hall(hall.x(), hall.z(), hall.rim(), hall.lake(), hall.pool(), hall.top(), hall.tilt(),
                hall.tiltAngle(), hall.sharp(), 2 + random.nextInt(3), way, hall.wraps(), hall.drop(), hall.theme());
    }

    /** Whether a gallery or a dry tunnel comes into a hall on this side. */
    private static boolean entered(UndergroundRiver river, Hall hall, double side) {
        for (UndergroundRiver.Way way : river.tunnels()) {
            for (int i = 0; i < way.size(); i++) {
                double dx = way.x()[i] - hall.x();
                double dz = way.z()[i] - hall.z();
                double angle = Math.atan2(dz, dx);
                if (Math.hypot(dx, dz) < hall.rim().at(angle) + 2 && Math.cos(angle - side) > 0.1) return true;
            }
        }
        return false;
    }

    static UndergroundTheme.Look look(long key) {
        var random = new SplittableRandom(WatercoursePlanner.mix(key ^ LOOK_SALT, 0, 0));
        boolean layered = random.nextDouble() < 0.6;
        double across = layered ? between(random, 20, 38) : between(random, 12, 22);
        double thick = layered ? between(random, 3, 6.5) : across * between(random, 0.6, 1);
        double lean = random.nextDouble() * random.nextDouble() * 0.7;
        double way = random.nextDouble() * Math.PI * 2;
        return new UndergroundTheme.Look(UndergroundTheme.SULFUR, ROCKS[random.nextInt(ROCKS.length)], layered, across,
                thick, Math.cos(way) * lean, Math.sin(way) * lean, between(random, 2, 11),
                random.nextDouble() < 0.6 ? 2 + random.nextInt(4) : 1, between(random, 0.5, 1.8),
                between(random, 0.5, 1.8), between(random, 0.8, 1.7));
    }

    // --- in the world

    /** The ground beside a pool: a rim of sulfur, or null for the rock of the hall. */
    static BlockState rim(Column column, Column[] beside) {
        for (Column pool : beside) {
            if (pool != null && pool.wet() && Math.abs(column.floor() - pool.water()) <= 1) return SULFUR.defaultBlockState();
        }
        return null;
    }

    /** How deep a place lies in a cluster of spikes; those above and below it answer each other. */
    private static double cluster(long key, int x, int z) {
        return UndergroundRiver.noise(key ^ GROWTH_SALT, x / 4.5, 0, z / 4.5);
    }

    /** Hangs a spike from the roof in {@code top}. */
    static void hang(Site site, UndergroundTheme.Look look, long key, int x, int top, int z, int height, RandomSource random) {
        double cluster = cluster(key, x, z);
        double roll = random.nextDouble() / look.hanging();
        if (cluster < 0.12 ? roll > 0.02 : roll > 0.16 + cluster * 0.6) return;
        int length = free(site, x, top, z, -1, length(cluster, Math.min(4, height / 2 - 1), random), 0);
        if (length == 0) return;
        site.set(x, top + 1, z, SULFUR.defaultBlockState());
        spike(site, x, top, z, -1, length, 0);
    }

    /** Lets a spike stand on the ground {@code floor}, in water that is {@code depth} deep; tells whether one does. */
    static boolean stand(Site site, UndergroundTheme.Look look, long key, int x, int floor, int z, int height, int depth,
                      RandomSource random) {
        double cluster = cluster(key, x, z);
        double roll = random.nextDouble() / look.standing();
        if (height < 5 || (cluster < 0.15 ? roll > 0.01 : roll > 0.06 + cluster * 0.45)) return false;
        int length = free(site, x, floor + 1, z, 1, depth + length(cluster, Math.min(3, height / 2 - 1), random), depth);
        if (length <= depth) return false;
        site.set(x, floor, z, SULFUR.defaultBlockState());
        spike(site, x, floor + 1, z, 1, length, depth);
        return true;
    }

    /** How long a spike can grow here: rock left in the open space can hold back water behind it, and stays. */
    private static int free(Site site, int x, int y, int z, int step, int most, int depth) {
        int length = 0;
        while (length < most && (length < depth ? site.get(x, y + length * step, z).is(Blocks.WATER)
                : site.get(x, y + length * step, z).isAir())) {
            length++;
        }
        return length;
    }

    private static int length(double cluster, int most, RandomSource random) {
        return Math.max(1, Math.min(most, 1 + (int) (Math.max(0, cluster) * 5 + random.nextDouble() * 1.6)));
    }

    /** The same shapes as a dripstone has, which the game's own spikes share. */
    private static void spike(Site site, int x, int y, int z, int step, int length, int depth) {
        Waterscape.hangDripstone((at, state) -> {
            int k = y - at.getY();
            site.set(x, y + k * step, z, SPIKE.withPropertiesOf(state)
                    .setValue(BlockStateProperties.VERTICAL_DIRECTION, step > 0 ? Direction.UP : Direction.DOWN)
                    .setValue(BlockStateProperties.WATERLOGGED, k < depth));
        }, new BlockPos(x, y, z), length);
    }

    /** A single spike standing on the ground. */
    static BlockState point() {
        return SPIKE.defaultBlockState().setValue(BlockStateProperties.VERTICAL_DIRECTION, Direction.UP);
    }

    static boolean isSpike(BlockState state) {
        return KNOWN && state.is(SPIKE);
    }

    /**
     * Puts potent sulfur into the bed of a pool, which gives off gas as in the game's sulfur pools, and in a few places
     * over magma, where it is a geyser as in its springs. Both need still water above them, no deeper than four blocks.
     *
     * @return whether there is a vent here, which nothing may grow on
     */
    static boolean vent(Site site, long key, Column column, int x, int z) {
        int depth = column.water() - column.floor();
        if (depth < 1 || depth > DEEPEST_VENT || column.roof() < column.water() + 3) return false;
        int cellX = Math.floorDiv(x, VENT_CELL);
        int cellZ = Math.floorDiv(z, VENT_CELL);
        long roll = WatercoursePlanner.mix(key ^ GROWTH_SALT, cellX, cellZ);
        if (x != cellX * VENT_CELL + (int) (roll & 7) || z != cellZ * VENT_CELL + (int) (roll >> 3 & 7)) return false;
        int kind = (int) (roll >> 6 & 31);
        if (kind > 11) return false;
        boolean geyser = kind < 2 && depth > 1;
        if (geyser) site.set(x, column.floor() - 1, z, Blocks.MAGMA_BLOCK.defaultBlockState());
        site.set(x, column.floor(), z, gas(geyser));
        return true;
    }

    /** What gas rises from in the bed of a pool, or what erupts now and then over magma. */
    static BlockState gas(boolean geyser) {
        return with(POTENT.defaultBlockState(), "potent_sulfur_state", geyser ? "dormant" : "wet");
    }

    private static BlockState with(BlockState state, String name, String value) {
        Property<?> property = state.getBlock().getStateDefinition().getProperty(name);
        return property == null ? state : with(state, property, value);
    }

    private static <T extends Comparable<T>> BlockState with(BlockState state, Property<T> property, String value) {
        return property.getValue(value).map(found -> state.setValue(property, found)).orElse(state);
    }

    /**
     * What a mouth's ground or side turns to: here and there sulfur in tuff, as around the game's sulfur springs.
     *
     * @param usual what it would be otherwise, or null for what is there
     */
    static BlockState outside(long key, BlockState usual, int x, int y, int z) {
        double patch = UndergroundRiver.noise(key ^ SALT, x / 5.5, y / 4.0, z / 5.5);
        if (patch > 0.38) return SULFUR.defaultBlockState();
        return patch > 0.18 ? Blocks.TUFF.defaultBlockState() : usual;
    }

    private static double between(SplittableRandom random, double low, double high) {
        return low + random.nextDouble() * (high - low);
    }

    private static int floor(double value) {
        return (int) Math.floor(value);
    }
}
