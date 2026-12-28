package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.WatercourseShape.Style;

import java.util.List;
import java.util.SplittableRandom;

/** What savanna falls are made of and what grows by them: red and brown rock, coarse dirt and dry grass. */
final class SavannaGround {
    private static final long LOOK_SALT = 0x4C6F6F6B53617661L;
    private static final long GRASS_SALT = 0x4472794772617373L;
    private static final long SHRUB_SALT = 0x5368727562536176L;

    private SavannaGround() {}

    /**
     * Mixes of rock: what most of a cut is made of, what lies in it in broad layers or patches, and what shows in a few
     * places.
     */
    private static final Block[][] ROCKS = {
            // Red earth, baked hard.
            {Blocks.TERRACOTTA, Blocks.PACKED_MUD, Blocks.DYED_TERRACOTTA.brown()},
            // Ochre cliffs.
            {Blocks.RED_SANDSTONE, Blocks.TERRACOTTA, Blocks.DYED_TERRACOTTA.orange()},
            // Pink-brown granite with mud between its layers.
            {Blocks.GRANITE, Blocks.PACKED_MUD, Blocks.TERRACOTTA},
            // Brown rock, darker below the spray.
            {Blocks.DRIPSTONE_BLOCK, Blocks.GRANITE, Blocks.DYED_TERRACOTTA.brown()},
            // Deep red clay.
            {Blocks.TERRACOTTA, Blocks.DYED_TERRACOTTA.red(), Blocks.GRANITE}};

    /**
     * How the rock along one course looks.
     *
     * @param share how much of it the second rock takes up, as the noise value above which it lies
     */
    record Look(Block[] rock, long seed, double across, double thick, double leanX, double leanZ, double fold,
                double share) {
        BlockState rock(int x, int y, int z) {
            double height = y + x * leanX + z * leanZ + fold * WatercourseBanks.noise(seed, x / 21.0, z / 21.0);
            if (WatercourseBanks.noise(seed + 1, x / 9.0, height / 2.1, z / 9.0) > 0.6) return rock[2].defaultBlockState();
            double layer = WatercourseBanks.noise(seed + 2, x / across, height / thick, z / across);
            return rock[layer > share ? 1 : 0].defaultBlockState();
        }
    }

    /** The look of the course with this key. */
    static Look look(long seed, long course) {
        var random = new SplittableRandom(WatercoursePlanner.mix(seed ^ LOOK_SALT, (int) (course >> 32), (int) course));
        Block[] rock = ROCKS[random.nextInt(ROCKS.length)];
        // Mostly layers, seldom rounder patches.
        boolean layered = random.nextDouble() < 0.8;
        double across = layered ? 18 + 20 * random.nextDouble() : 8 + 6 * random.nextDouble();
        double thick = layered ? 2.6 + 3 * random.nextDouble() : 7 + 4 * random.nextDouble();
        double lean = 0.22 * random.nextDouble() * random.nextDouble();
        double way = 2 * Math.PI * random.nextDouble();
        return new Look(rock, random.nextLong(), across, thick, lean * Math.cos(way), lean * Math.sin(way),
                1 + 4 * random.nextDouble(), 0.02 + 0.2 * random.nextDouble());
    }

    /** Ground and plants on top of a bank: worn earth and dry grass, both in patches, and boulders in groups. */
    static void accent(WorldGenLevel level, BlockPos ground, BlockState top, int roll, int patch, boolean boulder,
                       BlockState rock) {
        BlockPos above = ground.above();
        long seed = level.getSeed();
        if (boulder) {
            set(level, above, rock);
            return;
        }
        if (!Waterscape.isSoil(top)) return;
        if (patch < 13 && top.is(Blocks.GRASS_BLOCK)) set(level, ground, Blocks.COARSE_DIRT.defaultBlockState());
        double dry = WatercourseBanks.noise(seed ^ GRASS_SALT, ground.getX() / 5.5, ground.getZ() / 5.5);
        if (dry > 0.4 && roll < 12 + 30 * dry) {
            set(level, above, (roll % 3 == 0 ? Blocks.TALL_DRY_GRASS : Blocks.SHORT_DRY_GRASS).defaultBlockState());
        } else if (roll < 1) {
            set(level, above, Blocks.BUSH.defaultBlockState());
        }
    }

    /** Blocks between two shrubs at the least, and how much of the places for one have it. */
    private static final int SHRUBS = 4;

    /**
     * Keeps what lies in the spray of a large fall green, and its islands: grass, bushes and low shrubs instead of dry
     * earth.
     */
    static void decorate(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        for (WatercourseShape shape : shapes) {
            for (Step step : shape.savanna) {
                if (step.style() != Style.CHASM || !near(step.form(), x0, z0)) continue;
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        Column column = field[dx + 1][dz + 1];
                        if (column.kind() != Kind.BANK || column.course() != shape.course.cell().key()) continue;
                        grow(level, step, x0 + dx, z0 + dz, dx, dz, column);
                    }
                }
            }
        }
    }

    private static boolean near(SavannaFalls.Form form, int x0, int z0) {
        double reach = form.reach() + Math.max(form.left(), form.right()) + 30;
        return Math.abs(x0 + 8 - form.x()) < reach && Math.abs(z0 + 8 - form.z()) < reach;
    }

    private static void grow(WorldGenLevel level, Step step, int x, int z, int dx, int dz, Column column) {
        boolean isle = step.form().isle(step, x, z, step.past(x, z)) > 0;
        if (!isle && !step.form().green(x, z)) return;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, step.above() + 12, z);
        while (pos.getY() > column.level() && clear(level.getBlockState(pos))) pos.move(0, -1, 0);
        BlockPos ground = pos.immutable();
        BlockState top = level.getBlockState(ground);
        boolean wooded = isle && step.form().wooded(step, x, z);
        // Low islands of soil: the sand and the boulders of ordinary banks don't belong on them.
        if (wooded && ground.getY() > step.above() && WatercourseFeature.holds(top)) {
            while (ground.getY() > step.above() + 1) {
                set(level, ground, Blocks.AIR.defaultBlockState());
                ground = ground.below();
            }
            set(level, ground, Blocks.GRASS_BLOCK.defaultBlockState());
            if (level.getBlockState(ground.below()).getBlock() instanceof FallingBlock) set(level, ground.below(), Blocks.DIRT.defaultBlockState());
            top = level.getBlockState(ground);
        }
        if (!Waterscape.isSoil(top)) return;
        if (!top.is(Blocks.GRASS_BLOCK)) set(level, ground, Blocks.GRASS_BLOCK.defaultBlockState());
        for (int k = 1; k <= 2; k++) {
            if (!level.getBlockState(ground.above(k)).isAir()) set(level, ground.above(k), Blocks.AIR.defaultBlockState());
        }
        long hash = WatercoursePlanner.mix(level.getSeed() ^ SHRUB_SALT, x, z);
        int roll = (int) ((hash >>> 33) % 100);
        double thick = WatercourseBanks.noise(level.getSeed() ^ SHRUB_SALT, x / 6.0, z / 6.0);
        // A whole shrub stands inside the chunk that grows it.
        if (thick > (wooded ? -0.6 : 0) && dx > 1 && dz > 1 && dx < 14 && dz < 14 && (hash >>> 20) % 3 == 0
                && chosen(level.getSeed(), x, z)) {
            tree(level, ground, hash);
        } else if (thick > (wooded ? -0.6 : -0.15) && dx > 0 && dz > 0 && dx < 15 && dz < 15 && chosen(level.getSeed(), x, z)) {
            shrub(level, ground, hash);
        } else if (roll < 30) {
            set(level, ground.above(), Blocks.SHORT_GRASS.defaultBlockState());
        } else if (roll < 38) {
            set(level, ground.above(), Blocks.BUSH.defaultBlockState());
        } else if (roll < 44) {
            DoublePlantBlock.placeAt(level, Blocks.TALL_GRASS.defaultBlockState(), ground.above(), Block.UPDATE_CLIENTS);
        }
    }

    private static boolean clear(BlockState state) {
        return state.isAir() || state.canBeReplaced() && state.getFluidState().isEmpty() || state.is(Blocks.BUSH);
    }

    /** Whether a shrub stands here: at one place in every small square of land. */
    private static boolean chosen(long seed, int x, int z) {
        long hash = WatercoursePlanner.mix(seed ^ SHRUB_SALT + 1, Math.floorDiv(x, SHRUBS), Math.floorDiv(z, SHRUBS)) >>> 1;
        return Math.floorMod(x, SHRUBS) == hash % SHRUBS && Math.floorMod(z, SHRUBS) == (hash >> 8) % SHRUBS;
    }

    /** A low acacia shrub: one block of trunk in a cap of leaves. */
    private static void shrub(WorldGenLevel level, BlockPos ground, long hash) {
        BlockState leaves = Blocks.ACACIA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        set(level, ground.above(), Blocks.ACACIA_LOG.defaultBlockState());
        for (int ox = -1; ox <= 1; ox++) {
            for (int oz = -1; oz <= 1; oz++) {
                if (ox != 0 && oz != 0 && (hash >> (ox + 1 + 3 * (oz + 1)) & 1) == 0) continue;
                BlockPos side = ground.offset(ox, 1, oz);
                if (clear(level.getBlockState(side))) set(level, side, leaves);
            }
        }
        if (clear(level.getBlockState(ground.above(2)))) set(level, ground.above(2), leaves);
    }

    /** A small acacia: a short trunk under a flat crown. */
    private static void tree(WorldGenLevel level, BlockPos ground, long hash) {
        BlockState leaves = Blocks.ACACIA_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        int tall = 2 + (int) ((hash >>> 24) % 3);
        for (int k = 1; k <= tall; k++) if (!clear(level.getBlockState(ground.above(k)))) return;
        for (int k = 1; k <= tall; k++) set(level, ground.above(k), Blocks.ACACIA_LOG.defaultBlockState());
        for (int ox = -2; ox <= 2; ox++) {
            for (int oz = -2; oz <= 2; oz++) {
                int out = Math.abs(ox) + Math.abs(oz);
                if (out == 4 || out == 3 && (hash >> (ox + 2 + 5 * (oz + 2)) & 1) == 0) continue;
                BlockPos side = ground.offset(ox, tall, oz);
                if (clear(level.getBlockState(side))) set(level, side, leaves);
                if (out <= 1 && clear(level.getBlockState(side.above()))) set(level, side.above(), leaves);
            }
        }
    }

    private static void set(WorldGenLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, Block.UPDATE_CLIENTS);
    }
}
