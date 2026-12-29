package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SpeleothemThickness;

import java.util.function.BiConsumer;

/**
 * The blocks frozen falls are made of. Packed and blue ice never melt. Icicles, ice crystals and brittle ice came with
 * Minecraft 26.4; versions before it go without them and have packed ice where one could break in.
 */
final class FrozenIce {
    static final BlockState PACKED = Blocks.PACKED_ICE.defaultBlockState();
    static final BlockState BLUE = Blocks.BLUE_ICE.defaultBlockState();
    static final BlockState SNOW = Blocks.SNOW_BLOCK.defaultBlockState();
    /** Null in versions without them. */
    private static final Block ICICLE = find("icicle");
    private static final Block CRYSTAL = find("ice_crystal");
    private static final Block BRITTLE = find("brittle_ice");
    /** An icicle further down than its first block falls where the light of blocks is brighter than this. */
    static final int DIM = 4;

    private FrozenIce() {}

    private static Block find(String name) {
        return BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace(name)).orElse(null);
    }

    static boolean icicles() {
        return ICICLE != null;
    }

    static boolean isIcicle(BlockState state) {
        return ICICLE != null && state.is(ICICLE);
    }

    static boolean isBrittle(BlockState state) {
        return BRITTLE != null && state.is(BRITTLE);
    }

    /** Whether there is ice that breaks. */
    static boolean breaks() {
        return BRITTLE != null;
    }

    /** Ice that breaks under whoever walks on it. */
    static BlockState brittle() {
        return BRITTLE == null ? PACKED : BRITTLE.defaultBlockState();
    }

    /** A crystal that grows away from what it stands on, or null. */
    static BlockState crystal(Direction out) {
        return CRYSTAL == null ? null : with(CRYSTAL.defaultBlockState(), BlockStateProperties.FACING, out);
    }

    /** One block of a hanging icicle, {@code k} below its first, or null. */
    static BlockState icicle(int k, int length) {
        if (ICICLE == null) return null;
        SpeleothemThickness thickness = k == length - 1 ? SpeleothemThickness.TIP : k == length - 2 ? SpeleothemThickness.FRUSTUM
                : k == 0 ? SpeleothemThickness.BASE : SpeleothemThickness.MIDDLE;
        BlockState state = with(ICICLE.defaultBlockState(), BlockStateProperties.VERTICAL_DIRECTION, Direction.DOWN);
        return with(with(state, BlockStateProperties.SPELEOTHEM_THICKNESS, thickness), BlockStateProperties.ATTACHED, k == 0);
    }

    /** The block for one of the kinds of {@link FrozenCurtain}. */
    static BlockState state(byte kind) {
        return switch (kind) {
            case FrozenCurtain.PACKED -> PACKED;
            case FrozenCurtain.BLUE -> BLUE;
            case FrozenCurtain.SNOW -> SNOW;
            case FrozenCurtain.BRITTLE -> brittle();
            default -> Blocks.AIR.defaultBlockState();
        };
    }

    /**
     * Hangs an icicle from a block over a place, as long as there is room and no light that would melt it.
     *
     * @return how long it became
     */
    static int hang(BlockGetter level, BiConsumer<BlockPos, BlockState> writer, int x, int y, int z, int length) {
        if (!icicles()) return 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, y + 1, z);
        BlockState over = level.getBlockState(pos);
        if (!WatercourseFeature.holds(over) || over.getBlock() instanceof FallingBlock) return 0;
        int room = 0;
        while (room < length + 1 && level.getBlockState(pos.setY(y - room)).isAir()) room++;
        // It never touches what lies under it.
        length = Math.min(length, room - 1);
        for (int k = 1; k < length; k++) if (lit(level, x, y - k, z)) length = k;
        for (int k = 0; k < length; k++) writer.accept(new BlockPos(x, y - k, z), icicle(k, length));
        return Math.max(0, length);
    }

    /** Whether lichen or anything else that glows is close enough to melt an icicle. */
    private static boolean lit(BlockGetter level, int x, int y, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    int away = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
                    if (away <= 2 && level.getBlockState(pos.set(x + dx, y + dy, z + dz)).getLightEmission() - away > DIM) return true;
                }
            }
        }
        return false;
    }

    /** Whether ice may take the place of what is there: rock, soil, snow and plants, never ore or anything built. */
    static boolean replaceable(BlockState state) {
        return state.isAir() || UndergroundTheme.replaceable(state) || Waterscape.isTerrain(state) || Waterscape.isSoil(state)
                || state.canBeReplaced() || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.CLAY) || state.is(Blocks.ICE);
    }

    private static <T extends Comparable<T>> BlockState with(BlockState state, Property<T> property, T value) {
        return state.hasProperty(property) ? state.setValue(property, value) : state;
    }

    /** Smooth noise between -1 and 1. */
    static double noise(long seed, double x, double y, double z) {
        return UndergroundRiver.noise(seed, x, y, z);
    }

    /** A number from 0 up to 1 for a block. */
    static double roll(long seed, int x, int y, int z) {
        return (WatercoursePlanner.mix(seed + y * 0x632BE59BD9B4E019L, x, z) >>> 11) * 0x1.0p-53;
    }
}
