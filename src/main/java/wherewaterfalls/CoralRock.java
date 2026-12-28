package wherewaterfalls;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.SplittableRandom;

/**
 * The rock around a coral fall. The coast there is what is left of an old reef: one pale or gray rock that suits the land,
 * a second one in broad patches, and old dead coral in layers, most of it low over the water.
 */
final class CoralRock {
    private final long seed;
    private final int sea;
    private final Block main;
    private final Block second;
    private final Block[] old = new Block[2];
    /** How much of it is old coral, and how far its layers dip. */
    private final double share;
    private final double dipX;
    private final double dipZ;
    final Block sand;
    final Block sandstone;
    /** Whether moss and vines grow there, or hardly anything does. */
    final boolean green;
    final boolean dry;

    CoralRock(Holder<Biome> land, int sea, SplittableRandom random) {
        seed = random.nextLong();
        this.sea = sea;
        boolean red = WaterfallBiomes.canyon(land);
        boolean desert = WaterfallBiomes.desert(land);
        dry = red || desert || WaterfallBiomes.savanna(land);
        green = WaterfallBiomes.jungle(land) || !dry && random.nextDouble() < 0.6 || land.is(Biomes.MANGROVE_SWAMP);
        sand = red ? Blocks.RED_SAND : Blocks.SAND;
        sandstone = red ? Blocks.RED_SANDSTONE : Blocks.SANDSTONE;
        double roll = random.nextDouble();
        if (red) {
            main = Blocks.RED_SANDSTONE;
            second = roll < 0.5 ? Blocks.TERRACOTTA : Blocks.SMOOTH_RED_SANDSTONE;
        } else if (desert || roll < 0.3) {
            main = Blocks.SANDSTONE;
            second = roll < 0.15 ? Blocks.CALCITE : Blocks.SMOOTH_SANDSTONE;
        } else if (roll < 0.62) {
            main = Blocks.STONE;
            second = green ? Blocks.CALCITE : Blocks.ANDESITE;
        } else {
            main = Blocks.CALCITE;
            second = roll < 0.8 ? Blocks.SMOOTH_SANDSTONE : Blocks.DIORITE;
        }
        int first = random.nextInt(CoralReef.OLD.length);
        old[0] = CoralReef.OLD[first];
        old[1] = CoralReef.OLD[(first + 1 + random.nextInt(CoralReef.OLD.length - 1)) % CoralReef.OLD.length];
        share = 0.18 + 0.22 * random.nextDouble();
        dipX = 0.24 * (random.nextDouble() - 0.5);
        dipZ = 0.24 * (random.nextDouble() - 0.5);
    }

    /** The rock at a place. */
    BlockState rock(int x, int y, int z) {
        double bent = y + dipX * x + dipZ * z;
        double layer = 0.75 * WatercourseBanks.noise(seed, x / 9.0, bent / 3.6, z / 9.0) + 0.35 * WatercourseBanks.noise(seed + 1, x / 3.7, bent / 2.6, z / 3.7);
        double low = 0.38 * Math.clamp(1 - (y - sea) / 6.0, 0, 1);
        if (layer > 0.52 - share - low) return coral(x, y, z);
        double patch = WatercourseBanks.noise(seed + 2, x / 10.0, bent / 5.0, z / 10.0);
        return (patch > 0.34 ? second : main).defaultBlockState();
    }

    /** Old coral, one kind in most places and another in patches. */
    BlockState coral(int x, int y, int z) {
        return old[WatercourseBanks.noise(seed + 3, x / 6.0, y / 5.0, z / 6.0) > 0.3 ? 1 : 0].defaultBlockState();
    }

    /** Rock that stands under water: more of it is coral. */
    BlockState under(int x, int y, int z) {
        return WatercourseBanks.noise(seed + 4, x / 5.0, y / 3.0, z / 5.0) > -0.15 ? coral(x, y, z) : sandstone.defaultBlockState();
    }
}
