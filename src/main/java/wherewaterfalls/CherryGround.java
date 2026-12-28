package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.List;

/**
 * What lies around the pools of {@link CherryFalls}: pale, smooth stones in groups at the water's edge and at the lips, moss
 * between them, and the petals that came down there. They lie closest where the water stands still and thin out up the banks,
 * where the grass of the grove takes over.
 */
final class CherryGround {
    private static final long STONE_SALT = 0x4368657272795374L;
    private static final long MOSS_SALT = 0x43686572724D6F73L;
    private static final long PETAL_SALT = 0x4368657250657461L;
    /** How far from the water the ground is dressed. */
    private static final double REACH = 7;
    private static final double STONES = 2.6;

    private CherryGround() {}

    /** The rock a cut shows: stone as in the hills around, with pale layers in it. */
    static BlockState band(int pick) {
        return (pick < 72 ? Blocks.STONE : Blocks.CALCITE).defaultBlockState();
    }

    static BlockState stone(int roll) {
        return (roll < 68 ? Blocks.CALCITE : Blocks.STONE).defaultBlockState();
    }

    /** Dresses the top of one bank column, or of a ledge in the water. */
    static void grow(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int fx, int fz, int x, int z) {
        Column column = field[fx][fz];
        double excess = Math.max(0, column.excess());
        if (excess > REACH) return;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int y = column.level() + 12;
        while (y >= column.level() - 1 && !WatercourseFeature.holds(level.getBlockState(pos.set(x, y, z)))) y--;
        if (y < column.level() - 1) return;
        BlockPos ground = new BlockPos(x, y, z);
        BlockPos above = ground.above();
        BlockState top = level.getBlockState(ground);
        if (!level.getBlockState(above).isAir()) return;
        boolean soil = Waterscape.isSoil(top);
        if (!soil && !WatercourseTheme.bandable(top) && !top.is(Blocks.CALCITE) && !top.is(BlockTags.SAND)) return;
        long seed = level.getSeed();
        int over = y - column.level();
        boolean ledge = over == 0 && beside(field, fx, fz);
        double still = still(shapes, column, x, z);

        // Stones lie in groups, right at the water and by the lips.
        double heap = WatercourseBanks.noise(seed ^ STONE_SALT, x / 5.2, z / 5.2) + 0.45 * WatercourseBanks.noise(seed ^ STONE_SALT + 1, x / 2.1, z / 2.1);
        double moss = WatercourseBanks.noise(seed ^ MOSS_SALT, x / 5.6, z / 5.6) + 0.4 * WatercourseBanks.noise(seed ^ MOSS_SALT + 1, x / 2.2, z / 2.2);
        if (excess <= STONES && over <= 3 && heap > 0.3 + 0.16 * excess - 0.24 * (1 - still)) {
            BlockState stone = stone(WatercourseBeds.patch(seed ^ STONE_SALT, 3.4, x, y, z));
            set(level, ground, stone);
            if (heap > 0.6 + 0.1 * excess && over <= 1 && excess > 0.3) {
                set(level, above, stone);
            }
            return;
        }
        if (soil && over <= 5 && moss > (ledge ? -0.35 : -0.14 + 0.13 * excess) || !soil && excess < 2.5) {
            set(level, ground, Blocks.MOSS_BLOCK.defaultBlockState());
            soil = true;
        }
        if (!soil) return;
        long hash = WatercoursePlanner.mix(seed ^ PETAL_SALT, x, z);
        double drift = WatercourseBanks.noise(seed ^ PETAL_SALT, x / 4.4, z / 4.4) + 0.35 * WatercourseBanks.noise(seed ^ PETAL_SALT + 1, x / 1.8, z / 1.8);
        double low = Math.max(0, 1 - over / 5.0);
        double share = ledge ? 0.9 : (excess < 2 ? 0.55 : 0.3) + 0.75 * drift;
        if (!ledge) share *= (1 - excess / (REACH + 1)) * low * (0.35 + 0.65 * still);
        if (part(hash, 0) >= share) return;
        BlockState petals = RiverFlora.state(Blocks.PINK_PETALS, hash);
        if (petals.canSurvive(level, above)) set(level, above, petals);
    }

    /** Whether water stands beside a column at its own height. */
    private static boolean beside(Column[][] field, int fx, int fz) {
        int level = field[fx][fz].level();
        for (int[] side : WatercourseDecoration.SIDES) {
            Column beside = field[fx + side[0]][fz + side[1]];
            if (beside.kind() == Kind.WATER && beside.level() == level) return true;
        }
        return false;
    }

    /** How still the water by a column is: from 0 by a lip to 1 some way off. */
    private static double still(List<WatercourseShape> shapes, Column column, int x, int z) {
        double nearest = 9;
        for (WatercourseShape shape : shapes) {
            if (shape.course.cell().key() != column.course()) continue;
            for (var step : shape.steps) {
                if (Math.abs(step.past(x, z)) > nearest) continue;
                double aside = Math.max(0, Math.abs(step.across(x, z)) - step.lip());
                nearest = Math.min(nearest, Math.hypot(step.past(x, z), aside));
            }
        }
        return Math.clamp((nearest - 2) / 5, 0.0, 1.0);
    }

    private static double part(long hash, int which) {
        return (hash >>> 16 * which & 0xFFFF) / 65536.0;
    }

    private static void set(WorldGenLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, Block.UPDATE_CLIENTS);
    }
}
