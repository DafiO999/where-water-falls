package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.LevelChunk;
import wherewaterfalls.UndergroundFeature.Column;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

import java.util.function.BiPredicate;

/**
 * What grows without the sun in the halls of underground rivers, besides what each theme hangs and lays there itself. Lush halls
 * have cushions of azalea leaves, small dripleaves and tall grass, limestone and deep ones a few mushrooms, and here and there a
 * grove with a giant among them. Crystal, ice, sulfur and lava stay as bare as they are.
 */
final class CaveFlora {
    private static final long SALT = 0x43617665466C6F72L;
    private static final Block TORCHFLOWER = RiverFlora.named("torchflower");
    /** One of how many chunks has a grove of mushrooms, and how many places in it are tried for the giant in its middle. */
    private static final int GROVES = 5;
    private static final int PLACES = 8;

    private final UndergroundRiver river;
    private final Column[][] field;
    private final SulfurFalls.Site site;
    private final BiPredicate<Integer, Integer> path;
    private final int x0;
    private final int z0;

    private CaveFlora(UndergroundRiver river, Column[][] field, SulfurFalls.Site site, BiPredicate<Integer, Integer> path, int x0, int z0) {
        this.river = river;
        this.field = field;
        this.site = site;
        this.path = path;
        this.x0 = x0;
        this.z0 = z0;
    }

    /**
     * Plants the part of a river's halls that lies in one chunk, once all else stands there.
     *
     * @param path whether a place lies on a way in, where nothing may grow
     */
    static void grow(Settings settings, UndergroundRiver river, Column[][] field, SulfurFalls.Site site, BiPredicate<Integer, Integer> path, int x0, int z0) {
        if (!river.lava() && settings.on(Setting.PLANTS)) new CaveFlora(river, field, site, path, x0, z0).grow(settings);
    }

    /** Takes away what stands low in a complete chunk and lost its hold as edges and slabs were laid. */
    static int tidy(ServerLevel level, LevelChunk chunk, UndergroundRiver river, Column[][] field) {
        if (river.lava()) return 0;
        int gone = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                if (column == null || column.solid()) continue;
                pos.set(chunk.getPos().getMinBlockX() + dx, 0, chunk.getPos().getMinBlockZ() + dz);
                for (int y = column.floor() + 1; y <= column.floor() + 4; y++) gone += WatercourseTrees.drop(level, chunk, pos.setY(y));
            }
        }
        return gone;
    }

    private void grow(Settings settings) {
        int[] grove = grove();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                Column column = field[dx + 1][dz + 1];
                if (column == null || column.solid() || column.outside() || column.low() != UndergroundFeature.NONE) continue;
                UndergroundTheme theme = column.look().theme();
                boolean lush = theme == UndergroundTheme.LUSH;
                if (!lush && theme != UndergroundTheme.LIMESTONE && theme != UndergroundTheme.DEEP) continue;
                int x = x0 + dx;
                int z = z0 + dz;
                if (!Wanted.at(settings, Setting.PLANTS_AMOUNT, river.key, x, z)) continue;
                long hash = WatercoursePlanner.mix(river.key ^ SALT, x, z);
                if (column.wet()) {
                    if (lush && column.water() - column.floor() == 1 && still(dx, dz)) dripleaf(x, column.water(), z, hash);
                    continue;
                }
                if (column.roof() - column.floor() < 3 || column.floor() >= column.natural() || path.test(x, z)) continue;
                int y = column.floor() + 1;
                if (!site.get(x, y - 1, z).isSolidRender()) continue;
                if (site.get(x, y, z).isAir()) {
                    if (lush) garden(column, x, y, z, hash);
                    else if (dark(dx, dz)) mushrooms(x, y, z, hash, grove);
                }
                if (RiverFlora.SHELF != null && theme != UndergroundTheme.DEEP) shelves(dx, dz, x, y, z, hash);
            }
        }
    }

    private double noise(int salt, int x, int z, double size) {
        return WatercourseBanks.noise(river.key ^ SALT + salt, x / size, z / size);
    }

    /** Cushions of azalea leaves, small dripleaves, tall grass, and now and then a flower the land above has lost. */
    private void garden(Column column, int x, int y, int z, long hash) {
        BlockState ground = site.get(x, y - 1, z);
        boolean earth = Waterscape.isSoil(ground);
        if (!earth && !ground.is(Blocks.CLAY)) return;
        double roll = RiverFlora.part(hash, 0);
        double cushion = noise(1, x, z, 3.2);
        if (cushion > 0.52 && noise(2, x, z, 14) > -0.2) {
            // Rounded, and higher in the middle.
            Block leaves = roll < 0.3 ? Blocks.FLOWERING_AZALEA_LEAVES : Blocks.AZALEA_LEAVES;
            site.set(x, y, z, RiverFlora.leaves(leaves));
            if (cushion > 0.7 && column.roof() - y >= 3 && site.get(x, y + 1, z).isAir()) site.set(x, y + 1, z, RiverFlora.leaves(leaves));
            return;
        }
        if (TORCHFLOWER != null && earth && roll < 0.45 && Waterscape.group(river.key ^ SALT + 3, 48, 1.9, 5, x, z)) {
            site.set(x, y, z, TORCHFLOWER.defaultBlockState());
            return;
        }
        double patch = noise(4, x, z, 4.5);
        if (patch > 0.32 && roll < 0.36) {
            if (ground.is(Blocks.MOSS_BLOCK) || ground.is(Blocks.CLAY)) tall(x, y, z, facing(Blocks.SMALL_DRIPLEAF.defaultBlockState(), hash));
        } else if (earth && patch < -0.15 && roll < 0.2) {
            tall(x, y, z, Blocks.TALL_GRASS.defaultBlockState());
        }
    }

    private static BlockState facing(BlockState state, long hash) {
        return state.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.from2DDataValue((int) (hash >>> 7) & 3));
    }

    private void tall(int x, int y, int z, BlockState lower) {
        if (!site.get(x, y, z).isAir() || !site.get(x, y + 1, z).isAir()) return;
        site.set(x, y, z, lower);
        site.set(x, y + 1, z, lower.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER));
    }

    /** Whether the water of a column lies as high as all the water beside it, away from the edges of falls. */
    private boolean still(int dx, int dz) {
        for (int a = dx; a <= dx + 2; a++) {
            for (int b = dz; b <= dz + 2; b++) {
                Column beside = field[a][b];
                if (beside == null) return false;
                if (!beside.solid() && (beside.spill() != UndergroundFeature.NONE
                        || (beside.wet() ? beside.water() : beside.floor() + 1) < field[dx + 1][dz + 1].water())) return false;
            }
        }
        return true;
    }

    /** Small dripleaves rooted in shallow water. */
    private void dripleaf(int x, int y, int z, long hash) {
        if (noise(5, x, z, 4) < 0.3 || RiverFlora.part(hash, 0) > 0.3) return;
        BlockState bed = site.get(x, y - 1, z);
        if (!bed.is(Blocks.CLAY) && !bed.is(Blocks.MOSS_BLOCK) || !site.get(x, y, z).is(Blocks.WATER) || !site.get(x, y + 1, z).isAir()) return;
        BlockState lower = facing(Blocks.SMALL_DRIPLEAF.defaultBlockState(), hash);
        site.set(x, y, z, lower.setValue(BlockStateProperties.WATERLOGGED, true));
        site.set(x, y + 1, z, lower.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER));
    }

    /** Whether neither the day nor what glows in the water shines on a column. */
    private boolean dark(int dx, int dz) {
        for (int a = Math.max(0, dx - 2); a <= Math.min(17, dx + 4); a++) {
            for (int b = Math.max(0, dz - 2); b <= Math.min(17, dz + 4); b++) {
                Column column = field[a][b];
                if (column != null && !column.solid() && (column.outside() || column.wet())) return false;
            }
        }
        return true;
    }

    /** Mushrooms in small groups, one kind to a group, and close together around a giant one. */
    private void mushrooms(int x, int y, int z, long hash, int[] grove) {
        boolean near = grove != null && Math.hypot(x - grove[0], z - grove[2]) < 7;
        if (!near && noise(6, x, z, 4) < 0.5 || RiverFlora.part(hash, 0) > (near ? 0.13 : 0.22)) return;
        boolean red = noise(7, x, z, 11) > (near ? 0 : 0.2);
        site.set(x, y, z, (red ? Blocks.RED_MUSHROOM : Blocks.BROWN_MUSHROOM).defaultBlockState());
    }

    /** Grows one giant mushroom in some of the chunks, where the hall has room for it, and says where it stands, or null. */
    private int[] grove() {
        long hash = WatercoursePlanner.mix(river.key ^ SALT + 8, x0, z0) >>> 1;
        if (hash % GROVES != 0) return null;
        boolean red = (hash >>> 32 & 1) == 0;
        int wide = red ? 2 : 3;
        for (int turn = 0; turn < PLACES; turn++) {
            long at = WatercoursePlanner.mix(hash, turn, 0) >>> 1;
            int dx = wide + (int) ((at >>> 8) % (16 - 2 * wide));
            int dz = wide + (int) ((at >>> 16) % (16 - 2 * wide));
            Column middle = field[dx + 1][dz + 1];
            if (middle == null || middle.solid() || middle.wet() || middle.outside() || path.test(x0 + dx, z0 + dz)) continue;
            UndergroundTheme theme = middle.look().theme();
            if (theme != UndergroundTheme.LIMESTONE && theme != UndergroundTheme.DEEP) continue;
            int foot = middle.floor() + 1;
            int cap = foot + 4 + (int) ((at >>> 24) % 3);
            if (!roomy(dx, dz, foot, cap, wide)) continue;
            giant(x0 + dx, z0 + dz, foot, cap, wide, red);
            return new int[]{x0 + dx, foot, z0 + dz};
        }
        return null;
    }

    private boolean roomy(int dx, int dz, int foot, int cap, int wide) {
        if (!site.get(x0 + dx, foot - 1, z0 + dz).isSolidRender()) return false;
        for (int y = foot; y <= cap; y++) if (!site.get(x0 + dx, y, z0 + dz).isAir()) return false;
        for (int ox = -wide; ox <= wide; ox++) {
            for (int oz = -wide; oz <= wide; oz++) {
                Column column = field[dx + 1 + ox][dz + 1 + oz];
                if (column == null || column.solid() || column.roof() <= cap || column.low() != UndergroundFeature.NONE) return false;
                for (int y = wide == 2 ? cap - 3 : cap; y <= cap; y++) if (!site.get(x0 + dx + ox, y, z0 + dz + oz).isAir()) return false;
            }
        }
        return true;
    }

    /** The game's own two shapes: a flat brown disc, or a red dome of three rows under a lid. */
    private void giant(int x, int z, int foot, int cap, int wide, boolean red) {
        for (int y = foot; y < cap; y++) {
            site.set(x, y, z, Blocks.MUSHROOM_STEM.defaultBlockState().setValue(HugeMushroomBlock.UP, false).setValue(HugeMushroomBlock.DOWN, false));
        }
        for (int ox = -wide; ox <= wide; ox++) {
            for (int oz = -wide; oz <= wide; oz++) {
                boolean rimX = Math.abs(ox) == wide;
                boolean rimZ = Math.abs(oz) == wide;
                if (rimX && rimZ) continue;
                if (red && (rimX || rimZ)) {
                    for (int y = cap - 3; y < cap; y++) shell(Blocks.RED_MUSHROOM_BLOCK, x + ox, y, z + oz, ox, oz, wide, y == cap - 1);
                } else {
                    shell(red ? Blocks.RED_MUSHROOM_BLOCK : Blocks.BROWN_MUSHROOM_BLOCK, x + ox, cap, z + oz, ox, oz, red ? 1 : wide, true);
                }
            }
        }
    }

    /** A block of a cap, with its skin on the sides that look outwards. */
    private void shell(Block block, int x, int y, int z, int ox, int oz, int wide, boolean up) {
        boolean corner = wide > 1;
        site.set(x, y, z, block.defaultBlockState().setValue(HugeMushroomBlock.UP, up).setValue(HugeMushroomBlock.DOWN, false)
                .setValue(HugeMushroomBlock.WEST, ox == -wide || corner && ox == 1 - wide && Math.abs(oz) == wide)
                .setValue(HugeMushroomBlock.EAST, ox == wide || corner && ox == wide - 1 && Math.abs(oz) == wide)
                .setValue(HugeMushroomBlock.NORTH, oz == -wide || corner && oz == 1 - wide && Math.abs(ox) == wide)
                .setValue(HugeMushroomBlock.SOUTH, oz == wide || corner && oz == wide - 1 && Math.abs(ox) == wide));
    }

    /** Shelf mushrooms on the foot of a wall, a few together. */
    private void shelves(int dx, int dz, int x, int y, int z, long hash) {
        if (noise(9, x, z, 4) < 0.55) return;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            Column wall = field[dx + 1 + side.getStepX()][dz + 1 + side.getStepZ()];
            if (wall != null && !wall.solid() && wall.floor() < y + 1) continue;
            for (int k = 1; k <= 3; k++) {
                if (RiverFlora.part(WatercoursePlanner.mix(hash, k, side.ordinal()), 0) > 0.2 || !site.get(x, y + k, z).isAir()) continue;
                // Rock with more on top of it, which nothing wears down to a slab later.
                if (!site.get(x + side.getStepX(), y + k, z + side.getStepZ()).isSolidRender()
                        || !site.get(x + side.getStepX(), y + k + 1, z + side.getStepZ()).isSolidRender()) continue;
                site.set(x, y + k, z, RiverFlora.SHELF.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, side.getOpposite())
                        .setValue(BlockStateProperties.AGE_1, (int) (hash >>> 11) & 1));
                break;
            }
        }
    }
}
