package wherewaterfalls.client;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Finds where all falling water around the player lands, in what their game has loaded, a few chunks each tick. */
final class FallWater {
    /** How many chunks around the player are looked at, and how many ticks it takes to look at all of them once. */
    private static final int RADIUS = 6;
    private static final int ROUND = 30;
    private static final int HIGHEST = 384;

    /**
     * One column of water that falls without a break and lands in the open.
     *
     * @param shore the block right above the pool or the ground it lands on
     * @param drop  how many blocks it falls down to there
     */
    record Column(int x, int z, int shore, int drop) {}

    private final Map<Long, List<Column>> chunks = new HashMap<>();
    private int next;

    void tick(ClientLevel level, Vec3 eye) {
        int middleX = (int) Math.floor(eye.x) >> 4;
        int middleZ = (int) Math.floor(eye.z) >> 4;
        int side = RADIUS * 2 + 1;
        for (int i = 0; i < side * side / ROUND + 1; i++) {
            next = (next + 1) % (side * side);
            int x = middleX - RADIUS + next % side;
            int z = middleZ - RADIUS + next / side;
            LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
            List<Column> found = chunk == null ? List.of() : look(level, chunk, x << 4, z << 4);
            if (found.isEmpty()) chunks.remove(ChunkPos.pack(x, z));
            else chunks.put(ChunkPos.pack(x, z), found);
        }
        if (next < side) {
            // What was left behind.
            chunks.values().removeIf(columns -> Math.abs((columns.get(0).x >> 4) - middleX) > RADIUS || Math.abs((columns.get(0).z >> 4) - middleZ) > RADIUS);
        }
    }

    Collection<List<Column>> columns() {
        return chunks.values();
    }

    private static List<Column> look(ClientLevel level, LevelChunk chunk, int x0, int z0) {
        List<Column> found = new ArrayList<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        LevelChunkSection[] sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            // Most hold none, which their list of kinds of blocks tells at once.
            if (sections[i].hasOnlyAir() || !sections[i].maybeHas(FallWater::moves)) continue;
            int y0 = chunk.getSectionYFromSectionIndex(i) << 4;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        BlockState state = sections[i].getBlockState(x, y, z);
                        if (!moves(state) || falls(level, pos.set(x0 + x, y0 + y - 1, z0 + z))) continue;
                        Column column = falls(state) ? climb(level, x0 + x, y0 + y, z0 + z, pos) : step(level, x0 + x, y0 + y, z0 + z, pos);
                        if (column != null) found.add(column);
                    }
                }
            }
        }
        return found;
    }

    /** Follows a column up from its lowest block. Null where it lands in other water or in rock. */
    private static Column climb(ClientLevel level, int x, int bottom, int z, BlockPos.MutableBlockPos pos) {
        // Water goes on falling under the surface of a pool, so the edge is where it first stands in the open.
        int shore = bottom;
        while (!shore(level, x, shore, z, pos)) {
            if (++shore >= bottom + HIGHEST || !falls(level, pos.set(x, shore, z))) return null;
        }
        int top = shore + 1;
        while (top < bottom + HIGHEST && falls(level, pos.set(x, top, z))) top++;
        return new Column(x, z, shore, top - shore);
    }

    /** Whether water in this block stands in the open right above something it lands on. */
    private static boolean shore(ClientLevel level, int x, int y, int z, BlockPos.MutableBlockPos pos) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            if (open(level, pos.set(x + side.getStepX(), y, z + side.getStepZ())) && lands(level, pos.move(Direction.DOWN))) return true;
        }
        return false;
    }

    /** Water that runs over the edge of one pool right onto the next, one block lower, never counts as falling in the game. */
    private static Column step(ClientLevel level, int x, int y, int z, BlockPos.MutableBlockPos pos) {
        if (!level.getFluidState(pos.set(x, y - 1, z)).is(FluidTags.WATER)) return null;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            if (!open(level, pos.set(x + side.getStepX(), y, z + side.getStepZ()))) continue;
            pos.move(Direction.DOWN);
            if (level.getFluidState(pos).is(FluidTags.WATER) && lands(level, pos)) return new Column(x, z, y, 1);
        }
        return null;
    }

    /** Whether water that falls beside this block lands on it. Where it only runs over a step on its way down, it doesn't. */
    static boolean lands(ClientLevel level, BlockPos pos) {
        FluidState fluid = level.getFluidState(pos);
        if (!fluid.is(FluidTags.WATER)) return level.getBlockState(pos).isSolidRender();
        if (fluid.isSource()) return true;
        if (fluid.getValue(FlowingFluid.FALLING)) return false;
        // A thin sheet lies on rock or on another pool.
        BlockPos below = pos.below();
        return level.getBlockState(below).isSolidRender() || level.getFluidState(below).is(FluidTags.WATER) && !falls(level, below);
    }

    static boolean open(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && !state.isSolidRender();
    }

    static boolean moves(ClientLevel level, BlockPos pos) {
        return moves(level.getBlockState(pos));
    }

    private static boolean moves(BlockState state) {
        FluidState fluid = state.getFluidState();
        return fluid.is(FluidTags.WATER) && !fluid.isSource();
    }

    static boolean falls(ClientLevel level, BlockPos pos) {
        return falls(level.getBlockState(pos));
    }

    private static boolean falls(BlockState state) {
        FluidState fluid = state.getFluidState();
        return fluid.is(FluidTags.WATER) && fluid.getValue(FlowingFluid.FALLING);
    }
}
