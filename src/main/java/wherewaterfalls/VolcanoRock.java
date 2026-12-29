package wherewaterfalls;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.SplittableRandom;

/**
 * The rock of one volcano: broad, bent layers of black and dark gray that turn paler with the distance from the lava, until
 * they are gone. Which rocks lead and how the layers lie is drawn for each.
 */
final class VolcanoRock {
    private final long seed;
    private final double dipX;
    private final double dipZ;
    /** How thick the layers are, and how much of the dark rock each kind makes up. */
    private final double thick;
    private final double basalt;
    private final double smooth;
    /** Whether slate or blackstone goes over into the paler rock further out. */
    private final Block between;
    private final Block pale;
    private final double obsidian;

    VolcanoRock(SplittableRandom random) {
        seed = random.nextLong();
        dipX = 0.3 * (random.nextDouble() - 0.5);
        dipZ = 0.3 * (random.nextDouble() - 0.5);
        thick = 4 + 4 * random.nextDouble();
        basalt = 0.05 + 0.35 * random.nextDouble();
        smooth = basalt + 0.18 + 0.2 * random.nextDouble();
        between = random.nextDouble() < 0.55 ? Blocks.DEEPSLATE : Blocks.BLACKSTONE;
        pale = random.nextDouble() < 0.7 ? Blocks.TUFF : Blocks.ANDESITE;
        obsidian = 0.45 + 0.35 * random.nextDouble();
    }

    /**
     * The rock at a place.
     *
     * @param heat how much of a volcano the ground is here, from 0 to 1
     * @param off  how far the lava is
     */
    BlockState at(int x, int y, int z, double heat, double off) {
        double bent = y + dipX * x + dipZ * z + 5 * WatercourseBanks.noise(seed, x / 31.0, z / 31.0);
        double layer = 0.6 * WatercourseBanks.noise(seed + 1, x / 40.0, bent / thick, z / 40.0) + 0.55 * WatercourseBanks.noise(seed + 2, x / 13.0, bent / 9, z / 13.0);
        double fades = heat + 0.2 * WatercourseBanks.noise(seed + 3, x / 12.0, bent / 6, z / 12.0);
        if (off < 4.5) {
            double crack = Math.abs(WatercourseBanks.noise(seed + 4, x / 6.0, y / 5.0, z / 6.0));
            if (crack < 0.075 * (1 - off / 4.5) && layer > -0.25) return Blocks.MAGMA_BLOCK.defaultBlockState();
            if (off < 2.5 && WatercourseBanks.noise(seed + 5, x / 4.0, y / 4.0, z / 4.0) > obsidian) return Blocks.OBSIDIAN.defaultBlockState();
        }
        if (fades > 0.44) return (layer > smooth ? Blocks.BASALT : layer > basalt - 0.1 ? Blocks.SMOOTH_BASALT : Blocks.BLACKSTONE).defaultBlockState();
        if (fades > 0.24) return (layer > basalt ? Blocks.SMOOTH_BASALT : layer > -0.3 ? between : pale).defaultBlockState();
        return (layer > 0.15 ? between : pale).defaultBlockState();
    }

    /** What lies on level ground: rock with loose stones and ash in broad patches. */
    BlockState top(int x, int y, int z, double heat, double off) {
        double loose = 0.7 * WatercourseBanks.noise(seed + 6, x / 10.0, z / 10.0) + 0.3 * WatercourseBanks.noise(seed + 7, x / 3.6, z / 3.6);
        if (off > 3 && loose > 0.3 + 0.15 * heat) return Blocks.GRAVEL.defaultBlockState();
        if (heat < 0.3 && loose < -0.34) return Blocks.COARSE_DIRT.defaultBlockState();
        return at(x, y, z, heat, off);
    }

    /** Lava that cooled in water. */
    BlockState cooled(int x, int y, int z, double off) {
        double patch = WatercourseBanks.noise(seed + 8, x / 4.2, y / 3.0, z / 4.2) - 0.05 * (off - 4);
        return (patch > 0.02 ? Blocks.OBSIDIAN : patch > -0.36 ? Blocks.COBBLESTONE : Blocks.BASALT).defaultBlockState();
    }
}
