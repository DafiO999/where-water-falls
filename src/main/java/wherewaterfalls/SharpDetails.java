package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;

import java.util.List;
import java.util.function.BiConsumer;

/**
 * Two finishing touches. The spikes of rock in and beside falls end in a single thin post, and the water left lying in
 * the galleries of underground rivers is a thin layer over a slab of the rock around it instead of a full block.
 *
 * <p>Posts are put up in complete chunks, where the land stands as it will stay: whether a rock really is a free tip
 * can't be told from the plan. A post never holds water and never touches anything it could join. Slabs lie exactly
 * where a source would, so the ground that holds that water holds them too.
 */
final class SharpDetails {
    /** Whether spikes get a post. */
    static final boolean POSTS = true;
    /** Whether water in galleries lies over slabs. */
    static final boolean SLABS = true;

    private static final long POST_SALT = 0x5368617270506F73L;
    private static final long SLAB_SALT = 0x5765745468696E53L;
    private static final int NONE = Integer.MIN_VALUE;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** Banks this close to the water can hold spikes of a fall. */
    private static final double BESIDE = 4;
    /** How far around a spike falling water is looked for, and how far below and above its tip. */
    private static final int NEAR = 4;
    private static final int BELOW = 2;
    private static final int ABOVE = 5;
    /** Tips this close together share one post. */
    private static final int APART = 2;
    /** The tallest spike standing on the ground of a hall. */
    private static final int TALLEST = 6;
    /** The share of spikes with a post where they are most common, and how rare the stretches without any are. */
    private static final double SHARE = 0.9;
    private static final double BARE = -0.5;
    /** The same beside the falls of surface courses, where a post on every rock would make them look scattered. */
    private static final double SURFACE_SHARE = 0.5;
    private static final double SURFACE_BARE = -0.1;

    private SharpDetails() {}

    // --- posts ---

    /** Puts posts on the spikes around the surface falls of a complete chunk, whose neighbours are complete too. */
    static void sharpen(ServerLevel level, LevelChunk chunk, WatercourseFeature.Column[][] field) {
        if (!POSTS) return;
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                var column = field[dx + 1][dz + 1];
                boolean rock = column.kind() == WatercourseFeature.Kind.WATER ? column.face() != null
                        : column.kind() == WatercourseFeature.Kind.BANK && column.excess() <= BESIDE;
                if (rock) sharpen(level, chunk, dx, chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, dx, dz), dz, false, true);
            }
        }
    }

    /** The same for the falls and the standing spikes of an underground river. */
    static void sharpen(ServerLevel level, LevelChunk chunk, UndergroundFeature.Column[][] field) {
        if (!POSTS) return;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                var column = field[dx + 1][dz + 1];
                if (column == null || column.solid() || column.outside()) continue;
                int foot = column.wet() ? column.face() == null ? NONE : column.face().crest() : column.floor();
                if (foot == NONE) continue;
                int y = foot;
                pos.set(chunk.getPos().getMinBlockX() + dx, y, chunk.getPos().getMinBlockZ() + dz);
                while (y < foot + TALLEST && chunk.getBlockState(pos.setY(y + 1)).isSolidRender()) y++;
                sharpen(level, chunk, dx, y, dz, y > foot, false);
            }
        }
    }

    private static void sharpen(ServerLevel level, LevelChunk chunk, int dx, int y, int dz, boolean spike, boolean surface) {
        BlockPos tip = new BlockPos(chunk.getPos().getMinBlockX() + dx, y, chunk.getPos().getMinBlockZ() + dz);
        // Where a surface course and a river's mouth share a chunk, a slab may already lie here.
        BlockState post = post(level.getBlockState(tip));
        if (post == null || !LipSlabs.wanted(level, tip.getX(), tip.getZ()) || !tip(level, tip, spike) || !chosen(level.getSeed(), tip, surface) || !spike && !falls(level, tip)) return;
        if (surface && low(level, tip)) return;
        // Of tips close together one gets the post: side by side two would join, and a row of them looks like a fence.
        for (BlockPos other : BlockPos.betweenClosed(tip.offset(-APART, 0, -APART), tip.offset(APART, 0, APART))) {
            if (rank(level.getSeed(), other) > rank(level.getSeed(), tip) && tip(level, other, spike)) return;
        }
        if (!level.getBlockState(tip.above()).equals(post)) chunk.setBlockState(tip.above(), post, Block.UPDATE_SKIP_ON_PLACE);
    }

    /**
     * Whether a block is the top of a spike with room for a post: a rock that at most one side leans on, or the outer
     * corner of a steep ledge. Nothing around the post is as high as it, would join it or run differently because of it.
     */
    private static boolean tip(ServerLevel level, BlockPos tip, boolean spike) {
        // Slabs laid in a neighbouring chunk that was finished before this one count as the ground they were made from.
        BlockState rock = RockSlabs.before(level, tip);
        if (!rock.isSolidRender() || post(rock) == null || !free(RockSlabs.before(level, tip.above()))
                || !free(RockSlabs.before(level, tip.above(2)))) {
            return false;
        }
        int open = 0, steep = 0;
        for (int[] side : SIDES) {
            BlockPos beside = tip.offset(side[0], 0, side[1]);
            BlockState state = RockSlabs.before(level, beside.above());
            FluidState fluid = state.getFluidState();
            FluidState under = RockSlabs.before(level, beside).getFluidState();
            if (!isPost(state) && !state.getCollisionShape(level, beside.above()).isEmpty()) return false;
            // Water that falls on goes straight down; any other here could have run where the post stands.
            if (!fluid.isEmpty() && (fluid.isSource() || under.isEmpty())) return false;
            if (!open(level, beside)) continue;
            open++;
            if (open(level, beside.below())) steep++;
        }
        return open >= SIDES.length - 1 ? spike || steep > 0 : steep == SIDES.length - 2;
    }

    private static boolean open(ServerLevel level, BlockPos pos) {
        BlockState state = RockSlabs.before(level, pos);
        return state.getCollisionShape(level, pos).isEmpty() || isPost(state);
    }

    /** Whether a post can take a block's place, or already stands there. */
    private static boolean free(BlockState state) {
        return state.isAir() || state.is(Blocks.MOSS_CARPET) || isPost(state);
    }

    static boolean isPost(BlockState state) {
        return state.is(BlockTags.WALLS) || state.is(BlockTags.FENCES);
    }

    /** Whether water falls close by, more than down a single step. */
    private static boolean falls(ServerLevel level, BlockPos tip) {
        for (BlockPos pos : BlockPos.betweenClosed(tip.offset(-NEAR, -BELOW, -NEAR), tip.offset(NEAR, ABOVE, NEAR))) {
            if (falling(level, pos) && falling(level, pos.above())) return true;
        }
        return false;
    }

    private static boolean falling(ServerLevel level, BlockPos pos) {
        FluidState fluid = level.getFluidState(pos);
        return !fluid.isEmpty() && !fluid.isSource() && fluid.getValue(FlowingFluid.FALLING);
    }

    /** Whether a rock only just stands out of still water, like those at the foot of a fall. */
    private static boolean low(ServerLevel level, BlockPos tip) {
        for (int[] side : SIDES) {
            if (RockSlabs.before(level, tip.offset(side[0], -1, side[1])).getFluidState().isSource()
                    || RockSlabs.before(level, tip.offset(side[0], 0, side[1])).getFluidState().isSource()) return true;
        }
        return false;
    }

    private static boolean chosen(long seed, BlockPos tip, boolean surface) {
        return WatercourseBanks.noise(seed ^ POST_SALT, tip.getX() / 9.0, tip.getZ() / 9.0) > (surface ? SURFACE_BARE : BARE)
                && (rank(seed, tip) >>> 40) / (double) (1 << 23) < (surface ? SURFACE_SHARE : SHARE);
    }

    private static long rank(long seed, BlockPos pos) {
        return WatercoursePlanner.mix(seed ^ POST_SALT, pos.getX(), pos.getZ()) >>> 1;
    }

    /** The post that suits a rock, or null where none does. */
    private static BlockState post(BlockState rock) {
        Block wall = rock.is(Blocks.STONE) || rock.is(Blocks.COBBLESTONE) ? Blocks.COBBLESTONE_WALL
                : rock.is(Blocks.ANDESITE) ? Blocks.ANDESITE_WALL
                : rock.is(Blocks.TUFF) ? Blocks.TUFF_WALL
                : rock.is(Blocks.MOSSY_COBBLESTONE) || rock.is(Blocks.MOSS_BLOCK) ? Blocks.MOSSY_COBBLESTONE_WALL
                : rock.is(Blocks.DEEPSLATE) || rock.is(Blocks.COBBLED_DEEPSLATE) || rock.is(Blocks.BASALT)
                || rock.is(Blocks.SMOOTH_BASALT) ? Blocks.COBBLED_DEEPSLATE_WALL
                : rock.is(Blocks.BLACKSTONE) ? Blocks.BLACKSTONE_WALL
                : rock.is(Blocks.CALCITE) || rock.is(Blocks.DIORITE) ? Blocks.DIORITE_WALL
                : rock.is(Blocks.GRANITE) || rock.is(Blocks.DRIPSTONE_BLOCK) ? Blocks.GRANITE_WALL
                : rock.is(Blocks.SANDSTONE) ? Blocks.SANDSTONE_WALL
                : rock.is(Blocks.RED_SANDSTONE) || rock.is(BlockTags.TERRACOTTA) ? Blocks.RED_SANDSTONE_WALL : null;
        return wall == null ? null : wall.defaultBlockState();
    }

    /** Counts what an audit finds of posts and slabs, and what is wrong with them. */
    static final class Tally {
        private int posts;
        private int joined;
        private int slabs;
        private int bare;

        /** Looks at a block of the world; returns whether it is a post that joins something or holds water. */
        boolean joined(ServerLevel level, BlockPos pos, BlockState state) {
            if (!isPost(state) || !state.is(block(post(level.getBlockState(pos.below()))))) return false;
            posts++;
            boolean wrong = !state.equals(state.getBlock().defaultBlockState())
                    || !state.equals(Block.updateFromNeighbourShapes(state, level, pos));
            if (wrong) joined++;
            return wrong;
        }

        /** Looks at a column of an underground river; returns whether its slab is gone or dry. */
        boolean dry(ServerLevel level, UndergroundRiver river, UndergroundFeature.Column[][] field, int dx, int dz,
                    BlockPos pos) {
            if (!thin(river, river.ways, field, dx + 1, dz + 1, pos.getX(), pos.getZ())) return false;
            BlockPos at = pos.atY(field[dx + 1][dz + 1].water());
            BlockState state = level.getBlockState(at);
            if (state.is(Blocks.SEA_PICKLE) || slab(level, river, field[dx + 1][dz + 1], at) == null) return false;
            slabs++;
            // The bed can have changed to dirt or ore since, so any slab under water will do.
            if (state.is(BlockTags.SLABS) && state.getFluidState().isSource()) return false;
            bare++;
            return true;
        }

        String text() {
            return ", " + posts + " posts (" + joined + " joined)" + (slabs == 0 ? "" : ", " + slabs + " wet slabs (" + bare
                    + " missing)");
        }

        private static Block block(BlockState state) {
            return state == null ? Blocks.AIR : state.getBlock();
        }
    }

    // --- slabs ---

    /** Lays the slabs of a chunk under the water of its galleries; returns how many blocks that took. */
    static int lay(UndergroundRiver river, List<UndergroundRiver.Way> ways, UndergroundFeature.Column[][] field, int x0,
                   int z0, BlockGetter level, BiConsumer<BlockPos, BlockState> writer) {
        if (!SLABS || ways.isEmpty()) return 0;
        int laid = 0;
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                if (!thin(river, ways, field, dx + 1, dz + 1, x0 + dx, z0 + dz)) continue;
                var column = field[dx + 1][dz + 1];
                BlockPos pos = new BlockPos(x0 + dx, column.water(), z0 + dz);
                // Glowing pickles stay as they are.
                if (!level.getBlockState(pos).is(Blocks.WATER)) continue;
                BlockState slab = slab(level, river, column, pos);
                if (slab == null) continue;
                writer.accept(pos, slab);
                laid++;
            }
        }
        return laid;
    }

    /**
     * Whether the water of a column lies thin over a slab: in every puddle, and here and there along the shallow edge
     * of a gallery's last pool and its brook. Water that spills over beside it needs its whole block.
     */
    private static boolean thin(UndergroundRiver river, List<UndergroundRiver.Way> ways, UndergroundFeature.Column[][] field,
                                int i, int j, int x, int z) {
        var column = field[i][j];
        if (!SLABS || river.lava() || column == null || !column.wet() || column.water() - column.floor() != 1 || column.spill() != NONE
                || column.face() != null || column.low() != NONE || column.behind() != NONE || column.sunk()) {
            return false;
        }
        boolean shore = false;
        for (int[] side : SIDES) {
            var beside = field[i + side[0]][j + side[1]];
            if (beside == null || !beside.wet()) shore = true;
            else if (beside.water() != column.water()) return false;
        }
        for (var way : ways) {
            if (way.mouth() == null) continue;
            for (var puddle : way.mouth().remains()) if (puddle.x() == x && puddle.z() == z) return true;
        }
        return shore && column.spring() == NONE && gallery(river, ways, x + 0.5, z + 0.5)
                && UndergroundRiver.noise(river.key ^ SLAB_SALT, x / 3.4, 0, z / 3.4) > -0.12;
    }

    /** Whether a place lies in a gallery's last pool or its brook. */
    private static boolean gallery(UndergroundRiver river, List<UndergroundRiver.Way> ways, double x, double z) {
        for (var seep : river.seeps) {
            if (Math.hypot(x - seep.x(), z - seep.z()) < seep.rim().at(Math.atan2(z - seep.z(), x - seep.x())) + 1) return true;
        }
        for (var way : ways) {
            var brook = way.mouth() == null ? null : way.mouth().brook();
            for (int i = 0; brook != null && i < brook.x().length; i++) {
                if (Math.hypot(x - brook.x()[i], z - brook.z()[i]) < brook.half()[i] + 1) return true;
            }
        }
        return false;
    }

    /** A slab under water of the rock a column lies in, or null where the game has none that suits. */
    private static BlockState slab(BlockGetter level, UndergroundRiver river, UndergroundFeature.Column column, BlockPos pos) {
        BlockState bed = level.getBlockState(pos.below());
        if (icy(bed)) return null;
        Block slab = slab(bed);
        // Near the land a gallery runs through the land's own rock.
        if (slab == null && column.floor() < column.natural()) {
            BlockState rock = column.look().rock(river.key, pos.getX(), column.floor(), pos.getZ(), bed);
            if (icy(rock)) return null;
            slab = slab(rock);
        }
        if (slab == null) slab = pos.getY() < 0 ? Blocks.COBBLED_DEEPSLATE_SLAB : Blocks.COBBLESTONE_SLAB;
        return slab.defaultBlockState().setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM)
                .setValue(BlockStateProperties.WATERLOGGED, true);
    }

    private static boolean icy(BlockState state) {
        return state.is(BlockTags.ICE) || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.POWDER_SNOW);
    }

    private static Block slab(BlockState rock) {
        return rock.is(Blocks.STONE) ? Blocks.STONE_SLAB
                : rock.is(Blocks.COBBLESTONE) || rock.is(Blocks.GRAVEL) ? Blocks.COBBLESTONE_SLAB
                : rock.is(Blocks.MOSSY_COBBLESTONE) || rock.is(Blocks.MOSS_BLOCK) ? Blocks.MOSSY_COBBLESTONE_SLAB
                : rock.is(Blocks.ANDESITE) ? Blocks.ANDESITE_SLAB
                : rock.is(Blocks.DIORITE) || rock.is(Blocks.CALCITE) ? Blocks.DIORITE_SLAB
                : rock.is(Blocks.GRANITE) || rock.is(Blocks.DRIPSTONE_BLOCK) ? Blocks.GRANITE_SLAB
                : rock.is(Blocks.TUFF) ? Blocks.TUFF_SLAB
                : rock.is(Blocks.DEEPSLATE) || rock.is(Blocks.SMOOTH_BASALT) ? Blocks.COBBLED_DEEPSLATE_SLAB
                : rock.is(Blocks.BLACKSTONE) ? Blocks.BLACKSTONE_SLAB
                : rock.is(Blocks.SANDSTONE) || rock.is(Blocks.SAND) ? Blocks.SANDSTONE_SLAB
                : rock.is(Blocks.RED_SANDSTONE) || rock.is(Blocks.RED_SAND) ? Blocks.RED_SANDSTONE_SLAB : null;
    }
}
