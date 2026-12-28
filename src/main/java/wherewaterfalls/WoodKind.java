package wherewaterfalls;

import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.SplittableRandom;

/**
 * The wood that lies about in a biome: that of the trees which grow there.
 *
 * @param log      the trunk
 * @param shortest the length of the shortest trunk that lies about, as in the game's own fallen trees
 * @param longest  the length of the longest
 * @param giant    whether the tree also grows two blocks thick
 */
record WoodKind(BlockState log, int shortest, int longest, boolean giant) {
    /** Biomes some of the versions this is built for don't have. */
    private static final ResourceKey<Biome> PALE_GARDEN = biome("pale_garden");
    private static final ResourceKey<Biome> DAPPLED_FOREST = biome("dappled_forest");

    /** How wooded a biome is where wood lies as often as anywhere, and where hardly a tree grows. */
    private static final double FOREST = 1;
    private static final double GROVES = 0.55;
    private static final double OPEN = 0.22;

    /** What lies about somewhere: how likely any does, from 0 to 1, and whether only driftwood does. */
    record Stock(double share, boolean drift) {
        static final Stock NONE = new Stock(0, false);
    }

    private static ResourceKey<Biome> biome(String name) {
        return ResourceKey.create(Registries.BIOME, Identifier.withDefaultNamespace(name));
    }

    static Stock stock(Holder<Biome> biome) {
        if (biome.is(Biomes.WINDSWEPT_FOREST) || biome.is(Biomes.SWAMP) || biome.is(Biomes.SPARSE_JUNGLE) || biome.is(Biomes.WOODED_BADLANDS)
                || biome.is(Biomes.GROVE)) return new Stock(GROVES, false);
        if (biome.is(BiomeTags.IS_FOREST) || biome.is(BiomeTags.IS_TAIGA) || WaterfallBiomes.jungle(biome) || biome.is(PALE_GARDEN)
                || biome.is(DAPPLED_FOREST) || biome.is(Biomes.CHERRY_GROVE) || biome.is(Biomes.MANGROVE_SWAMP)) return new Stock(FOREST, false);
        if (WaterfallBiomes.savanna(biome)) return new Stock(0.3, false);
        if (biome.is(Biomes.PLAINS) || biome.is(Biomes.SUNFLOWER_PLAINS) || biome.is(Biomes.MEADOW) || biome.is(Biomes.SNOWY_PLAINS)
                || biome.is(Biomes.WINDSWEPT_HILLS) || biome.is(BiomeTags.IS_RIVER)) return new Stock(OPEN, false);
        // Nothing grows here; what lies here came with the water.
        if (WaterfallBiomes.desert(biome) || WaterfallBiomes.canyon(biome) || biome.is(BiomeTags.IS_BEACH)) return new Stock(0.12, true);
        return Stock.NONE;
    }

    /** The wood of one tree of a biome. */
    static WoodKind of(Holder<Biome> biome, SplittableRandom random) {
        double roll = random.nextDouble();
        if (biome.is(PALE_GARDEN)) return named("pale_oak", 4, 8, true);
        if (biome.is(DAPPLED_FOREST)) return named("poplar", 5, 8, false);
        if (biome.is(Biomes.CHERRY_GROVE)) return CHERRY;
        if (biome.is(Biomes.MANGROVE_SWAMP)) return MANGROVE;
        if (WaterfallBiomes.jungle(biome)) return roll < 0.85 ? JUNGLE : OAK;
        if (WaterfallBiomes.savanna(biome)) return roll < 0.8 ? ACACIA : OAK;
        if (biome.is(Biomes.DARK_FOREST)) return roll < 0.72 ? DARK_OAK : roll < 0.9 ? OAK : BIRCH;
        if (biome.is(Biomes.BIRCH_FOREST) || biome.is(Biomes.OLD_GROWTH_BIRCH_FOREST)) return BIRCH;
        if (biome.is(Biomes.WINDSWEPT_FOREST) || biome.is(Biomes.WINDSWEPT_HILLS)) return roll < 0.6 ? SPRUCE : OAK;
        if (biome.is(BiomeTags.IS_TAIGA) || biome.is(Biomes.GROVE) || biome.is(Biomes.SNOWY_PLAINS) || biome.value().getBaseTemperature() < 0.3F) {
            return SPRUCE;
        }
        if (biome.is(Biomes.FOREST) || biome.is(Biomes.FLOWER_FOREST) || biome.is(Biomes.MEADOW)) return roll < 0.72 ? OAK : BIRCH;
        return OAK;
    }

    /** Wood the water has carried far: without its bark, and in short pieces. */
    static WoodKind drift(SplittableRandom random) {
        return kind(random.nextDouble() < 0.6 ? Blocks.STRIPPED_BIRCH_LOG : Blocks.STRIPPED_OAK_LOG, 3, 6, false);
    }

    private static final WoodKind OAK = kind(Blocks.OAK_LOG, 4, 7, false);
    private static final WoodKind BIRCH = kind(Blocks.BIRCH_LOG, 5, 8, false);
    private static final WoodKind SPRUCE = kind(Blocks.SPRUCE_LOG, 6, 10, true);
    private static final WoodKind JUNGLE = kind(Blocks.JUNGLE_LOG, 4, 11, true);
    private static final WoodKind ACACIA = kind(Blocks.ACACIA_LOG, 4, 7, false);
    private static final WoodKind DARK_OAK = kind(Blocks.DARK_OAK_LOG, 4, 8, true);
    private static final WoodKind CHERRY = kind(Blocks.CHERRY_LOG, 4, 8, false);
    private static final WoodKind MANGROVE = kind(Blocks.MANGROVE_LOG, 4, 8, false);

    private static WoodKind kind(Block log, int shortest, int longest, boolean giant) {
        return new WoodKind(log.defaultBlockState(), shortest, longest, giant);
    }

    /** Trees that came with later versions, or oak where they are missing. */
    private static WoodKind named(String tree, int shortest, int longest, boolean giant) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(tree + "_log"))
                .map(log -> kind(log, shortest, longest, giant)).orElse(OAK);
    }

    String name() {
        return BuiltInRegistries.BLOCK.getKey(log.getBlock()).getPath().replace("_log", "");
    }

    int length(SplittableRandom random) {
        return shortest + random.nextInt(longest - shortest + 1);
    }

    /** A block of the trunk that runs along an axis. */
    BlockState along(Direction.Axis axis) {
        return log.setValue(RotatedPillarBlock.AXIS, axis);
    }
}
