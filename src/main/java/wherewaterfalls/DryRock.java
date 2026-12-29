package wherewaterfalls;

import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.SplittableRandom;

/**
 * What a dry river is made of: the rock its lips and walls stand in, the sand, gravel and dried mud in its bed, the pale
 * crust that standing water left, and the two kinds of round stones it carried down.
 */
final class DryRock {
    /** The land it lies in. */
    enum Kind { DESERT, CANYON, SAVANNA }

    private final long seed;
    final Kind kind;
    private final Block main;
    private final Block second;
    private final double thick;
    private final double fold;
    /** How often the water left a pale streak where it fell. */
    private final double stains;
    final Block sand;
    private final Block pale;
    private final Block faint;
    private final Block crack;
    final Block[] stones = new Block[2];
    final Block[] slabs = new Block[2];

    /** The land a biome is, or null for one that a dry river only runs on into. */
    static Kind kind(Holder<Biome> land) {
        return WaterfallBiomes.canyon(land) ? Kind.CANYON : WaterfallBiomes.savanna(land) ? Kind.SAVANNA : WaterfallBiomes.desert(land) ? Kind.DESERT : null;
    }

    DryRock(Kind land, SplittableRandom random) {
        seed = random.nextLong();
        kind = land;
        double roll = random.nextDouble();
        switch (kind) {
            case DESERT -> {
                main = Blocks.SANDSTONE;
                second = Blocks.SMOOTH_SANDSTONE;
                sand = Blocks.SAND;
            }
            case CANYON -> {
                main = Blocks.RED_SANDSTONE;
                second = roll < 0.6 ? Blocks.TERRACOTTA : Blocks.SMOOTH_RED_SANDSTONE;
                sand = Blocks.RED_SAND;
            }
            default -> {
                main = Blocks.STONE;
                second = roll < 0.5 ? Blocks.GRANITE : Blocks.ANDESITE;
                sand = Blocks.SAND;
            }
        }
        thick = 2.4 + 2.2 * random.nextDouble();
        fold = 0.5 + 1.2 * random.nextDouble();
        stains = 0.12 + 0.3 * random.nextDouble();
        pale = Blocks.CALCITE;
        faint = kind == Kind.DESERT ? Blocks.SMOOTH_SANDSTONE : kind == Kind.CANYON ? Blocks.DYED_TERRACOTTA.white() : Blocks.DIORITE;
        crack = kind == Kind.CANYON ? Blocks.DYED_TERRACOTTA.brown() : Blocks.COARSE_DIRT;
        Block[][] round = kind == Kind.DESERT ? new Block[][]{{Blocks.SMOOTH_SANDSTONE, Blocks.SMOOTH_SANDSTONE_SLAB}, {Blocks.ANDESITE, Blocks.ANDESITE_SLAB}, {Blocks.GRANITE, Blocks.GRANITE_SLAB}}
                : kind == Kind.CANYON ? new Block[][]{{Blocks.SMOOTH_RED_SANDSTONE, Blocks.SMOOTH_RED_SANDSTONE_SLAB}, {Blocks.GRANITE, Blocks.GRANITE_SLAB}, {Blocks.SMOOTH_SANDSTONE, Blocks.SMOOTH_SANDSTONE_SLAB}}
                : new Block[][]{{Blocks.ANDESITE, Blocks.ANDESITE_SLAB}, {Blocks.STONE, Blocks.STONE_SLAB}, {Blocks.GRANITE, Blocks.GRANITE_SLAB}};
        int first = random.nextInt(3);
        int other = (first + 1 + random.nextInt(2)) % 3;
        stones[0] = round[first][0];
        slabs[0] = round[first][1];
        stones[1] = round[other][0];
        slabs[1] = round[other][1];
    }

    String name() {
        return kind == Kind.DESERT ? "desert" : kind == Kind.CANYON ? "badlands" : "savanna";
    }

    /** The rock at a place, where {@code now} is what the land has there. Bands of clay stay as they are. */
    BlockState rock(int x, int y, int z, BlockState now) {
        if (kind == Kind.CANYON && now.is(BlockTags.TERRACOTTA)) return now;
        if (kind == Kind.SAVANNA && Waterscape.isBandable(now)) return now;
        return rock(x, y, z);
    }

    BlockState rock(int x, int y, int z) {
        double height = y + fold * WatercourseBanks.noise(seed, x / 23.0, z / 23.0) + 0.4 * WatercourseBanks.noise(seed + 1, x / 6.0, z / 6.0);
        int layer = (int) Math.floor(height / thick);
        // Broad layers, most of them of the first rock.
        return ((WatercoursePlanner.mix(seed + 2, layer, 0) >>> 8) % 100 < 36 ? second : main).defaultBlockState();
    }

    /** Rock that the water ran over for ages. */
    BlockState worn(int x, int y, int z) {
        if (kind == Kind.SAVANNA) return rock(x, y, z);
        return (kind == Kind.DESERT ? Blocks.SMOOTH_SANDSTONE : Blocks.SMOOTH_RED_SANDSTONE).defaultBlockState();
    }

    /** Whether a pale streak runs down the rock here. Along the whole height of a fall it is the same. */
    boolean stained(double aside) {
        return WatercourseBanks.noise(seed + 3, aside / 1.45, 0.5) > 0.62 - stains;
    }

    /** The crust along an old water line: faint for the most part, whiter in a few places, and null in its many gaps. */
    BlockState line(int x, int z) {
        double strong = WatercourseBanks.noise(seed + 4, x / 4.6, z / 4.6);
        return strong > 0.08 ? null : (strong > -0.3 ? faint : pale).defaultBlockState();
    }

    BlockState crust() {
        return pale.defaultBlockState();
    }

    /** Mud that dried and burst into plates, darker in between. */
    BlockState mud(int x, int z) {
        double first = 100;
        double second = 100;
        double size = 4.3;
        int a = (int) Math.floor(x / size);
        int b = (int) Math.floor(z / size);
        for (int i = a - 1; i <= a + 1; i++) {
            for (int j = b - 1; j <= b + 1; j++) {
                long hash = WatercoursePlanner.mix(seed + 5, i, j);
                double px = (i + 0.15 + 0.7 * ((hash & 0xFFFF) / 65536.0)) * size;
                double pz = (j + 0.15 + 0.7 * ((hash >>> 16 & 0xFFFF) / 65536.0)) * size;
                double away = Math.hypot(x + 0.5 - px, z + 0.5 - pz);
                if (away < first) {
                    second = first;
                    first = away;
                } else second = Math.min(second, away);
            }
        }
        if (second - first < 0.95) return crack.defaultBlockState();
        return Blocks.PACKED_MUD.defaultBlockState();
    }

    /** Fine ground the last water left between the gravel. */
    BlockState silt() {
        return Blocks.PACKED_MUD.defaultBlockState();
    }

    BlockState earth(BlockState surface) {
        return kind == Kind.SAVANNA ? Blocks.COARSE_DIRT.defaultBlockState() : surface;
    }

    /** What lies under loose ground. */
    BlockState under() {
        return (kind == Kind.DESERT ? Blocks.SANDSTONE : kind == Kind.CANYON ? Blocks.RED_SANDSTONE : Blocks.STONE).defaultBlockState();
    }
}
