package wherewaterfalls;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;

/**
 * What a pale garden fall is made of: gray rock in broad, quiet patches, dark ground under the water, and the garden's own moss,
 * wood and flowers. Those came with 1.21.4, so they are looked up by name, and without them there are no such falls.
 */
final class PaleRock {
    private static final long PATCH = 30;
    private static final long MOSS = 31;
    private static final long BED = 32;

    private static final Block MOSS_BLOCK = named("pale_moss_block");
    private static final Block CARPET = named("pale_moss_carpet");
    private static final Block STRAND = named("pale_hanging_moss");
    private static final Block LOG = named("pale_oak_log");
    private static final Block LEAVES = named("pale_oak_leaves");
    private static final Block EYE = named("closed_eyeblossom");

    private PaleRock() {}

    private static Block named(String name) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).orElse(null);
    }

    /** Whether this version of the game has all a garden needs. */
    static boolean known() {
        return MOSS_BLOCK != null && CARPET != null && STRAND != null && LOG != null && LEAVES != null && EYE != null;
    }

    static BlockState moss() {
        return MOSS_BLOCK.defaultBlockState();
    }

    static BlockState carpet() {
        return CARPET.defaultBlockState();
    }

    static BlockState log() {
        return LOG.defaultBlockState();
    }

    static BlockState leaves() {
        return LEAVES.defaultBlockState();
    }

    /** An eyeblossom as it is by day. It opens by itself at night. */
    static BlockState eye() {
        return EYE.defaultBlockState();
    }

    /** A piece of a strand of moss, its end or one further up. */
    static BlockState strand(boolean end) {
        BlockState state = STRAND.defaultBlockState();
        return STRAND.getStateDefinition().getProperty("tip") instanceof BooleanProperty tip ? state.setValue(tip, end) : state;
    }

    static boolean isMoss(BlockState state) {
        return state.is(MOSS_BLOCK);
    }

    static boolean isStrand(BlockState state) {
        return state.is(STRAND);
    }

    static boolean isLeaves(BlockState state) {
        return state.is(LEAVES);
    }

    /** Bare rock: stone, and tuff in broad patches that lie a little flat. */
    static BlockState bare(long seed, int x, int y, int z) {
        double patch = WatercourseBanks.noise(seed + PATCH, x / 7.0, y / 4.5, z / 7.0) + 0.25 * WatercourseBanks.noise(seed + PATCH + 1, x / 2.6, y / 2.0, z / 2.6);
        return (patch > 0.24 ? Blocks.TUFF : Blocks.STONE).defaultBlockState();
    }

    /**
     * Rock with moss on it.
     *
     * @param much how much of it is covered: none at 0, nearly all at 1
     */
    static BlockState rock(long seed, int x, int y, int z, double much) {
        double patch = 0.7 * WatercourseBanks.noise(seed + MOSS, x / 3.6, y / 3.0, z / 3.6) + 0.3 * WatercourseBanks.noise(seed + MOSS + 1, x / 1.8, y / 1.8, z / 1.8);
        return patch > 0.62 - 1.15 * much ? moss() : bare(seed, x, y, z);
    }

    /** The bottom of still water: dark rock where it is deep, gravel and gray rock at the edge. */
    static BlockState bed(long seed, int x, int y, int z, int under) {
        double patch = WatercourseBanks.noise(seed + BED, x / 4.2, z / 4.2) + 0.3 * WatercourseBanks.noise(seed + BED + 1, x / 1.9, z / 1.9);
        if (under + 0.8 * patch < 1.6) return (patch > 0.2 ? Blocks.GRAVEL : Blocks.TUFF).defaultBlockState();
        return (patch > 0.3 ? Blocks.SMOOTH_BASALT : Blocks.DEEPSLATE).defaultBlockState();
    }
}
