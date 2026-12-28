package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Lays the ground under a watercourse and along its shores the way vanilla lays its rivers, lakes and beaches: one
 * material that suits the land, a second one in wide soft patches that grow and shrink over the length of the river,
 * and now and then a small disk of clay. Everything follows from smooth noise and the world seed, so there are no
 * stray single blocks and no seams between chunks.
 */
final class WatercourseBeds {
    private static final long STRETCH_SALT = 0x5374726574636842L;
    private static final long PATCH_SALT = 0x5061746368426564L;
    private static final long DISK_SALT = 0x4469736B42656473L;
    private static final long SHORE_SALT = 0x53686F7265426564L;
    private static final long GROUP_SALT = 0x47726F7570426564L;
    /** Shores this close to the water can be beach. */
    private static final double BEACH_REACH = 3.5;

    private WatercourseBeds() {}

    /** The materials of a bed; {@code disk} is null where the land has none to lay. */
    private record Ground(Block main, Block second, Block disk) {}

    private static Ground ground(WatercourseTheme theme, Holder<Biome> biome) {
        if (biome.is(Biomes.MANGROVE_SWAMP)) return new Ground(Blocks.MUD, Blocks.MUD, Blocks.CLAY);
        if (biome.is(Biomes.SWAMP)) return new Ground(Blocks.DIRT, Blocks.MUD, Blocks.CLAY);
        return switch (theme) {
            case SANDSTONE -> new Ground(Blocks.RED_SAND, Blocks.TERRACOTTA, null);
            case OASIS -> new Ground(Blocks.SAND, Blocks.SANDSTONE, null);
            case ALPINE, GLACIER -> new Ground(Blocks.GRAVEL, Blocks.STONE, null);
            case BASALT -> new Ground(Blocks.GRAVEL, Blocks.SMOOTH_BASALT, null);
            case SAVANNA -> new Ground(Blocks.SAND, Blocks.DIRT, Blocks.CLAY);
            case CLOUD_FOREST -> new Ground(Blocks.DIRT, Blocks.SAND, Blocks.CLAY);
            case CHERRY -> new Ground(Blocks.SAND, Blocks.CALCITE, null);
            case HOT_SPRING -> new Ground(Blocks.CALCITE, Blocks.TUFF, null);
            case COASTAL -> !biome.value().hasPrecipitation() ? new Ground(Blocks.SAND, Blocks.SAND, null)
                    : new Ground(Blocks.GRAVEL, biome.value().getBaseTemperature() < 0.4F ? Blocks.STONE : Blocks.SAND, null);
            case TRAVERTINE -> new Ground(Blocks.SAND, Blocks.CALCITE, Blocks.CLAY);
            case TEMPERATE, CAVERN -> {
                if (!biome.value().hasPrecipitation()) yield new Ground(Blocks.SAND, Blocks.SAND, null);
                if (biome.is(Biomes.STONY_SHORE)) yield new Ground(Blocks.GRAVEL, Blocks.STONE, null);
                // Cool country has gravelly rivers, warmer country sandy ones.
                yield biome.value().getBaseTemperature() < 0.4F ? new Ground(Blocks.GRAVEL, Blocks.DIRT, Blocks.CLAY)
                        : new Ground(Blocks.SAND, Blocks.GRAVEL, Blocks.CLAY);
            }
        };
    }

    /** The bed under still water. Loose blocks are used only where something holds them up. */
    static BlockState bed(WorldGenLevel level, BlockPos pos, WatercourseTheme theme, boolean supported) {
        long seed = level.getSeed();
        int x = pos.getX();
        int z = pos.getZ();
        Ground ground = ground(theme, level.getBiome(pos));
        // How much of a stretch the second material covers, from next to nothing to about half.
        double share = 0.5 * WatercourseBanks.noise(seed ^ STRETCH_SALT, x / 60.0, z / 60.0);
        Block block = blobs(seed ^ PATCH_SALT, 11, x, z) > 0.24 - share ? ground.second : ground.main;
        if (ground.disk != null && blobs(seed ^ DISK_SALT, 8, x, z) > 0.52) block = ground.disk;
        return (supported ? block : firm(block)).defaultBlockState();
    }

    /** Noise of two sizes together, whose hills are rounded blobs about {@code size} blocks across. */
    private static double blobs(long seed, double size, int x, int z) {
        return 0.62 * WatercourseBanks.noise(seed, x / size, z / size)
                + 0.38 * WatercourseBanks.noise(seed + 1, x / (size * 0.57) + 0.4, z / (size * 0.57) + 0.4);
    }

    /** The rock a loose block turns to, for places where nothing would hold it up. */
    private static Block firm(Block block) {
        return block == Blocks.SAND ? Blocks.SANDSTONE : block == Blocks.RED_SAND ? Blocks.RED_SANDSTONE
                : block == Blocks.GRAVEL ? Blocks.STONE : block;
    }

    /**
     * Carries the bed up onto low, earthy ground beside the water in places, as a small beach.
     *
     * @param top the highest block of the bank, right beside the level of the water
     */
    static void beach(WorldGenLevel level, BlockPos top, WatercourseTheme theme, double excess) {
        BlockState state = level.getBlockState(top);
        if (excess > BEACH_REACH || !Waterscape.isSoil(state) || state.is(Blocks.MOSS_BLOCK)) return;
        double wide = WatercourseBanks.noise(level.getSeed() ^ SHORE_SALT, top.getX() / 11.0, top.getZ() / 11.0);
        // Wide in the middle of a beach, running out to nothing at its ends.
        if (wide < 0.12 || excess > (wide - 0.12) * 9) return;
        BlockState below = level.getBlockState(top.below());
        if (!WatercourseFeature.holds(below) || !level.getBlockState(top.above()).isAir()) return;
        // Clay and the bed's other patches stay under water, and bare dirt is no beach.
        Block main = ground(theme, level.getBiome(top)).main;
        if (main == Blocks.DIRT) return;
        boolean supported = !(below.getBlock() instanceof FallingBlock) || below.is(BlockTags.SAND) || below.is(Blocks.GRAVEL);
        level.setBlock(top, (supported ? main : firm(main)).defaultBlockState(), Block.UPDATE_CLIENTS);
    }

    /**
     * A number from 0 to 99, each about as common as the next, that drifts from one place to the next over
     * {@code size} blocks. Where a plain roll would scatter single blocks, this one gathers them in patches.
     */
    static int patch(long seed, double size, int x, int z) {
        return rank(WatercourseBanks.noise(seed, x / size, z / size));
    }

    /** The same on the face of a wall. */
    static int patch(long seed, double size, int x, int y, int z) {
        return rank(WatercourseBanks.noise(seed, x / size, y / size, z / size) * 1.2);
    }

    private static int rank(double noise) {
        return Math.clamp((int) (100 / (1 + Math.exp(-4 * noise))), 0, 99);
    }

    /** Fallen rock as the land has it: grey rock would look out of place in a desert. */
    static BlockState fallen(WorldGenLevel level, BlockPos pos, BlockState rock) {
        boolean grey = rock.is(Blocks.COBBLESTONE) || rock.is(Blocks.MOSSY_COBBLESTONE) || rock.is(Blocks.STONE);
        return grey && !level.getBiome(pos).value().hasPrecipitation() ? Blocks.SANDSTONE.defaultBlockState() : rock;
    }

    /** Whether a boulder of a group lies here: a few blocks close together, and most of a course has none. */
    static boolean boulders(long seed, int x, int z) {
        return WatercourseBanks.noise(seed ^ GROUP_SALT, x / 19.0, z / 19.0) > 0.4
                && WatercourseBanks.noise(seed ^ GROUP_SALT, x / 2.4, z / 2.4) > 0.52;
    }
}
