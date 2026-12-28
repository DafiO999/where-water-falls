package wherewaterfalls;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The rock of a course in temperate country. Each course draws one of a few calm mixes and keeps it from its source to
 * its end: one main rock, a second one in broad layers or patches, and little else.
 */
enum TemperateLook {
    /** Plain stone with thin layers of andesite, like most hillsides. */
    HILLSIDE(30),
    /** Stone between thick beds of tuff. */
    TUFF_BEDS(20),
    /** Stone with broad patches of granite. */
    GRANITE(14),
    /** Andesite with a few layers of stone. */
    ANDESITE(16),
    /** Dark tuff over deepslate, which shows low down in the cut. */
    DARK(10),
    /** Stone under a thick coat of moss. */
    MOSSY(10);

    private static final long SALT = 0x54656D704C6F6F6BL;
    /** How many of a hundred courses look like this. */
    private final int share;

    TemperateLook(int share) {
        this.share = share;
    }

    /** The look of a course. */
    static TemperateLook of(long seed, long course) {
        int roll = (int) ((WatercoursePlanner.mix(seed ^ SALT ^ course, 0, 0) >>> 1) % 100);
        for (TemperateLook look : values()) {
            if (roll < look.share) return look;
            roll -= look.share;
        }
        return HILLSIDE;
    }

    /** The rock a cut shows at a place, where {@code drift} moves its layers up and down. */
    BlockState rock(long seed, int x, int y, int z, int drift) {
        return switch (this) {
            case HILLSIDE, MOSSY -> WatercourseTheme.TEMPERATE.band(seed, y + drift);
            case TUFF_BEDS -> state(layer(seed, y + drift, 4) < 38 ? Blocks.TUFF : Blocks.STONE);
            case GRANITE -> state(WatercourseBanks.noise(seed ^ SALT, x / 9.0, y / 6.0, z / 9.0) > 0.24
                    ? Blocks.GRANITE : Blocks.STONE);
            case ANDESITE -> state(layer(seed, y + drift, 3) < 26 ? Blocks.STONE : Blocks.ANDESITE);
            case DARK -> state(layer(seed, y + drift, 4) < 30 ? Blocks.DEEPSLATE : Blocks.TUFF);
        };
    }

    /** The rock a fall breaks over: that of the cut, with moss in patches where the land is wet. */
    BlockState face(long seed, int x, int y, int z, boolean moss) {
        double patch = WatercourseTheme.patch(seed, x, y, z);
        double least = this == MOSSY ? 0.24 : 0.5;
        if (moss && patch > least) {
            return state(patch > least + 0.17 ? Blocks.MOSS_BLOCK : Blocks.MOSSY_COBBLESTONE);
        }
        return rock(seed, x, y, z, WatercourseTheme.drift(seed, x, z));
    }

    /** A roll from 0 to 99 for the layer some blocks thick that a height lies in. */
    private static int layer(long seed, int y, int thick) {
        return (int) ((WatercoursePlanner.mix(seed ^ SALT, Math.floorDiv(y, thick), thick) >>> 1) % 100);
    }

    private static BlockState state(Block block) {
        return block.defaultBlockState();
    }
}
