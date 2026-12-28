package wherewaterfalls;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Locale;
import java.util.SplittableRandom;

/**
 * The colours of one {@link SulfurSpring}: rings that begin yellow where the ground is hot and go over red and brown into
 * gray rock and the land. Each spring draws how broad its rings are and which rock its outer ones are of.
 */
final class SulfurSpringRock {
    /** The stain from which on the land is as it was. */
    static final float LAST = 1.3F;

    static final Block SULFUR = block("sulfur");
    static final Block CINNABAR = block("cinnabar");
    static final Block POTENT = block("potent_sulfur");
    /** Whether the game has sulfur, which came with Minecraft 26.2. */
    static final boolean KNOWN = SULFUR != null && CINNABAR != null && POTENT != null;

    /** Where the yellow, the red, the brown and the gray ring end. */
    final double[] ends = new double[4];
    final Block yellow;
    final Block red;
    final Block brown;
    final Block gray;
    /** Loose ground between the last ring and the land. */
    final Block loose;
    final boolean canyon;

    SulfurSpringRock(WatercourseTerrain terrain, SulfurSpring.Site site, SplittableRandom random) {
        int x = (int) Math.floor(site.x());
        int z = (int) Math.floor(site.z());
        Holder<Biome> biome = terrain.biome(x, terrain.floor(x, z), z);
        canyon = WaterfallBiomes.canyon(biome);
        boolean dry = canyon || WaterfallBiomes.savanna(biome) || WaterfallBiomes.desert(biome);
        ends[0] = 0.27 + 0.13 * random.nextDouble();
        ends[1] = ends[0] + 0.15 + 0.12 * random.nextDouble();
        ends[2] = ends[1] + 0.12 + 0.13 * random.nextDouble();
        ends[3] = ends[2] + 0.1 + 0.1 * random.nextDouble();
        yellow = KNOWN ? SULFUR : Blocks.DYED_TERRACOTTA.yellow();
        red = KNOWN ? CINNABAR : Blocks.DYED_TERRACOTTA.red();
        int roll = random.nextInt(3);
        brown = canyon || dry && roll == 0 ? Blocks.TERRACOTTA : roll == 1 ? Blocks.GRANITE : Blocks.DRIPSTONE_BLOCK;
        gray = canyon ? Blocks.DYED_TERRACOTTA.brown() : random.nextInt(3) == 0 ? Blocks.ANDESITE : Blocks.TUFF;
        loose = canyon ? Blocks.RED_SAND : dry ? Blocks.COARSE_DIRT : Blocks.GRAVEL;
    }

    private static Block block(String name) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).orElse(null);
    }

    /** The ring a stain lies in: 0 yellow, 1 red, 2 brown, 3 gray, and 4 where the land begins to show. */
    int ring(double stain) {
        for (int i = 0; i < 4; i++) if (stain < ends[i]) return i;
        return 4;
    }

    /** The rock of a ring, or null where the ground stays what it is. */
    BlockState rock(double stain) {
        return switch (ring(stain)) {
            case 0 -> yellow.defaultBlockState();
            case 1 -> red.defaultBlockState();
            case 2 -> brown.defaultBlockState();
            case 3 -> gray.defaultBlockState();
            default -> null;
        };
    }

    String describe() {
        return String.format(Locale.ROOT, "%s and %s, rings to %.2f %.2f %.2f %.2f", BuiltInRegistries.BLOCK.getKey(brown).getPath(),
                BuiltInRegistries.BLOCK.getKey(gray).getPath(), ends[0], ends[1], ends[2], ends[3]);
    }
}
