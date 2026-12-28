package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.SplittableRandom;

/**
 * Falls in the snow and in the high mountains: running water over the land's own rock. Each course draws which rock
 * it cuts through and how that lies, in layers or in patches. Their water never freezes over, and the only ice is a
 * tiny piece adrift here and there.
 */
final class IceFalls {
    private static final long LOOK_SALT = 0x49636546616C6C73L;
    private static final long FOLD_SALT = 0x466F6C64496365L;
    private static final long EDGE_SALT = 0x45646765496365L;
    private static final long FLOE_SALT = 0x466C6F65496365L;
    private static final long PLANT_SALT = 0x506C616E744963L;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** How far below the lowest water nearby a cut shows the course's rock. */
    private static final int DEPTH = 3;
    /** How deep the soil of a bank reaches below its top block before a cut shows rock. */
    private static final int SOIL = 2;

    /**
     * Mixes of rock for courses in the snow and in the mountains, one for each course; null is the land's own rock.
     * Those in the middle of a mix cover most of it, and each lies only beside the ones next to it.
     */
    private static final Block[][] SNOWY = {
            {Blocks.TUFF, null, null, null, Blocks.ANDESITE, Blocks.ANDESITE},
            {Blocks.ANDESITE, Blocks.ANDESITE, null, null, null, Blocks.CALCITE},
            {null, Blocks.TUFF, Blocks.TUFF, null, null, null},
            {null, null, Blocks.ANDESITE, Blocks.ANDESITE, Blocks.TUFF, Blocks.TUFF}};
    private static final Block[][] ALPINE = {
            {Blocks.ANDESITE, Blocks.ANDESITE, null, null, null, Blocks.DIORITE},
            {null, Blocks.DIORITE, Blocks.DIORITE, Blocks.CALCITE, Blocks.DIORITE, null},
            {null, null, null, Blocks.GRANITE, Blocks.GRANITE, Blocks.ANDESITE},
            {Blocks.TUFF, Blocks.ANDESITE, Blocks.ANDESITE, Blocks.ANDESITE, null, null},
            {Blocks.DIORITE, Blocks.DIORITE, Blocks.CALCITE, Blocks.CALCITE, Blocks.DIORITE, Blocks.DIORITE}};

    /** The side of the squares of water that each hold one piece of ice at the most. */
    private static final int FLOE_CELL = 9;
    /** Water that never freezes. */
    private static final BlockState OPEN_WATER = Blocks.LIGHT.defaultBlockState().setValue(BlockStateProperties.LEVEL, 0)
            .setValue(BlockStateProperties.WATERLOGGED, true);

    private IceFalls() {}

    /** Whether a theme is one of those dressed here. */
    static boolean wears(WatercourseTheme theme) {
        return theme == WatercourseTheme.GLACIER || theme == WatercourseTheme.ALPINE;
    }

    /** How the rock of one course lies: in layers that lean and fold, or in rounder patches. */
    private record Look(Block[] rock, boolean layered, double across, double thick, double leanX, double leanZ,
                        double fold) {
        BlockState rock(long seed, int x, int y, int z, BlockState natural) {
            double height = y;
            if (layered) {
                height += x * leanX + z * leanZ + fold * WatercourseBanks.noise(seed ^ FOLD_SALT, x / 23.0, z / 23.0);
            }
            double noise = 0.5 + 0.8 * WatercourseBanks.noise(seed ^ LOOK_SALT, x / across, height / thick, z / across);
            Block block = rock[Math.clamp((int) (noise * rock.length), 0, rock.length - 1)];
            return block == null ? natural : block.defaultBlockState();
        }
    }

    private static Look look(WatercourseTheme theme, long seed, long course) {
        SplittableRandom random = new SplittableRandom(WatercoursePlanner.mix(seed ^ LOOK_SALT, (int) (course >> 32),
                (int) course));
        Block[][] mixes = theme == WatercourseTheme.ALPINE ? ALPINE : SNOWY;
        Block[] rock = mixes[random.nextInt(mixes.length)];
        boolean layered = random.nextDouble() < 0.65;
        double across = layered ? 18 + random.nextDouble() * 22 : 8 + random.nextDouble() * 8;
        double thick = layered ? 2.2 + random.nextDouble() * 3.5 : across * (0.6 + random.nextDouble() * 0.6);
        double lean = random.nextDouble() * 0.45;
        double way = random.nextDouble() * Math.PI * 2;
        return new Look(rock, layered, across, thick, Math.cos(way) * lean, Math.sin(way) * lean,
                2 + random.nextDouble() * 7);
    }

    /** The rock a fall of a course breaks over. */
    static BlockState face(Column column, long seed, int x, int y, int z, BlockState natural) {
        return look(column.theme(), seed, column.course()).rock(seed, x, y, z, natural);
    }

    /** Rock that has fallen from a course's walls, for a roll from 0 to 99. */
    static BlockState boulder(WatercourseTheme theme, int roll) {
        return (roll < 45 ? Blocks.STONE : roll < 78 ? Blocks.COBBLESTONE
                : theme == WatercourseTheme.GLACIER ? Blocks.SNOW_BLOCK : Blocks.ANDESITE).defaultBlockState();
    }

    /** Ground to build with where the land is ice: walls that hold water are rock, with snow lying on them. */
    static BlockState ground(BlockState state, boolean top) {
        if (!state.is(BlockTags.ICE)) return state;
        return (top ? Blocks.SNOW_BLOCK : Blocks.STONE).defaultBlockState();
    }

    /** Shows rock in a column of a cut in place of deeper soil and the land's own ice: the course's beside a fall. */
    static void dress(WorldGenLevel level, Column[][] field, int fx, int fz, BlockPos.MutableBlockPos pos, int top,
                      double near) {
        Column column = field[fx][fz];
        boolean bank = column.kind() == Kind.BANK;
        long seed = level.getSeed();
        int x = pos.getX();
        int z = pos.getZ();
        // The rock runs out into the land's own in an uneven edge.
        boolean bowl = PunchbowlFalls.rocky(column);
        if (bank && !bowl && column.excess() > 6 + 4 * WatercourseBanks.noise(seed ^ EDGE_SALT, x / 5.0, z / 5.0)) return;
        int low = bank ? column.level() : column.lowestWater();
        for (int[] side : SIDES) {
            Column neighbour = field[fx + side[0]][fz + side[1]];
            if (neighbour.kind() == Kind.WATER) low = Math.min(low, neighbour.lowestWater());
        }
        if (bowl) low = Math.min(low, (int) column.foot());
        low -= DEPTH;
        int high = bank ? Math.max(top, column.level() + 2) : column.bed() - 1;
        int surface = high;
        while (surface > low && level.getBlockState(pos.setY(surface)).isAir()) surface--;
        Look look = look(column.theme(), seed, column.course());
        for (int y = low; y <= high; y++) {
            BlockState state = level.getBlockState(pos.setY(y));
            boolean ice = state.is(BlockTags.ICE);
            if (bank && ice && y == surface) {
                set(level, pos, Blocks.SNOW_BLOCK.defaultBlockState());
            } else if (WatercourseTheme.bandable(state) || ice || bank && y < surface - (bowl ? 0 : SOIL) && state.is(BlockTags.DIRT)) {
                BlockState natural = WatercourseTheme.bandable(state) ? state : Blocks.STONE.defaultBlockState();
                BlockState rock = FallGround.shows(near, seed, x, y, z) ? look.rock(seed, x, y, z, natural) : natural;
                if (rock != state) set(level, pos, rock);
            }
        }
    }

    /**
     * Keeps the water of a chunk's courses open in the snow. Only plain water freezes, so its surface holds a light
     * block that gives no light: that is not seen or felt, and the water stays a full source.
     */
    static void thaw(WorldGenLevel level, Column[][] field, int x0, int z0) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                if (column.kind() != Kind.WATER) continue;
                pos.set(x0 + dx, column.level(), z0 + dz);
                if (still(level.getBlockState(pos)) && freezes(level, pos)) set(level, pos, OPEN_WATER);
            }
        }
    }

    private static boolean freezes(WorldGenLevel level, BlockPos pos) {
        return level.getBiome(pos).value().coldEnoughToSnow(pos, level.getSeaLevel());
    }

    private static boolean still(BlockState state) {
        return state.is(Blocks.WATER) && state.getFluidState().isSource();
    }

    /** A tiny piece of ice adrift in a calm pool: one block, or two side by side, with much open water between them. */
    static boolean floe(WorldGenLevel level, Column column, int x, int z, BlockPos.MutableBlockPos pos) {
        if (column.theme() != WatercourseTheme.GLACIER || !column.wide()) return false;
        long roll = WatercoursePlanner.mix(level.getSeed() ^ FLOE_SALT, Math.floorDiv(x, FLOE_CELL),
                Math.floorDiv(z, FLOE_CELL)) >>> 1;
        if (roll % 3 != 0) return false;
        int dx = Math.floorMod(x, FLOE_CELL) - (int) (roll / 3 % (FLOE_CELL - 1));
        int dz = Math.floorMod(z, FLOE_CELL) - (int) (roll / 100 % (FLOE_CELL - 1));
        int kind = (int) (roll / 1000 % 4);
        if (!(dx == 0 && dz == 0 || kind == 0 && dx == 1 && dz == 0 || kind == 1 && dx == 0 && dz == 1)) return false;
        if (!still(level.getBlockState(pos.set(x, column.level(), z))) || !freezes(level, pos)) return false;
        set(level, pos, Blocks.PACKED_ICE.defaultBlockState());
        return true;
    }

    /** What lies and grows on an alpine bank: scree, boulders, low spruce scrub and flowers in the grass. */
    static void alpine(WorldGenLevel level, Column column, BlockPos ground, BlockState top, boolean firm) {
        long seed = level.getSeed() ^ PLANT_SALT;
        int x = ground.getX();
        int z = ground.getZ();
        BlockPos above = ground.above();
        boolean soil = Waterscape.isSoil(top);
        boolean grass = top.is(Blocks.GRASS_BLOCK);
        if (WatercourseBeds.boulders(level.getSeed(), x, z)) {
            set(level, above, boulder(WatercourseTheme.ALPINE, WatercourseBeds.patch(seed, 5, x, z)));
            return;
        }
        int scree = WatercourseBeds.patch(seed + 1, 6, x, z);
        if (scree < 13 && firm && (soil || WatercourseTheme.bandable(top))) {
            set(level, ground, (scree < 4 ? Blocks.COBBLESTONE : Blocks.GRAVEL).defaultBlockState());
            return;
        }
        if (!soil || level.getBiome(above).value().coldEnoughToSnow(above, level.getSeaLevel())) return;
        double scrub = WatercourseBanks.noise(seed + 2, x / 2.4, z / 2.4);
        if (column.excess() > 1 && scrub > 0.62 && WatercourseBanks.noise(seed + 2, x / 16.0, z / 16.0) > 0.15) {
            BlockState leaves = Blocks.SPRUCE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
            set(level, above, leaves);
            if (scrub > 0.76 && level.getBlockState(above.above()).isAir()) set(level, above.above(), leaves);
            return;
        }
        if (!grass) return;
        int roll = (int) ((WatercoursePlanner.mix(seed, x, z) >>> 1) % 100);
        if (WatercourseBeds.patch(seed + 3, 6, x, z) > 86 && roll < 25) {
            // One kind of flower for a long stretch of the water.
            int kind = WatercourseBeds.patch(seed + 4, 45, x, z);
            set(level, above, (kind < 40 ? Blocks.AZURE_BLUET : kind < 65 ? Blocks.OXEYE_DAISY : Blocks.CORNFLOWER)
                    .defaultBlockState());
        } else if (roll < 6) {
            set(level, above, (roll < 1 ? Blocks.FERN : Blocks.SHORT_GRASS).defaultBlockState());
        }
    }

    private static void set(WorldGenLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, Block.UPDATE_CLIENTS);
    }
}
