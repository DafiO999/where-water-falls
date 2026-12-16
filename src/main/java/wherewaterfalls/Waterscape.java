package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SpeleothemThickness;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * Dresses the water that feeds a fall: lily pads, seagrass, reeds and soft banks around open ponds, and either a
 * dripstone grotto or a lush, glowing cave over pools inside a hill. Only air and water surfaces are decorated or
 * solid blocks swapped for other solid blocks, so the water stays exactly as contained as it was planned.
 */
final class Waterscape {
    private Waterscape() {}

    /** Reads and writes the planned world, and says which positions a feature may change. */
    interface Editor {
        BlockState get(BlockPos pos);

        void set(BlockPos pos, BlockState state);

        boolean editable(BlockPos pos);
    }

    enum CaveStyle { DRIPSTONE, LUSH }

    /** A loose, varied bed for still water. Clay and mud do not fall, so they are used where nothing holds sand up. */
    static BlockState bed(RandomSource random, boolean supported, boolean cave) {
        float roll = random.nextFloat();
        if (cave) {
            return roll < 0.45F && supported ? Blocks.GRAVEL.defaultBlockState()
                    : roll < 0.7F ? Blocks.CLAY.defaultBlockState() : Blocks.STONE.defaultBlockState();
        }
        if (roll < 0.3F) {
            return Blocks.CLAY.defaultBlockState();
        }
        if (roll < 0.5F) {
            return Blocks.MUD.defaultBlockState();
        }
        if (roll < 0.8F && supported) {
            return Blocks.GRAVEL.defaultBlockState();
        }
        return supported ? Blocks.SAND.defaultBlockState() : Blocks.CLAY.defaultBlockState();
    }

    /**
     * Decorates an open pond.
     *
     * @param surface the water blocks at the pond's surface level
     * @param calm    surface blocks far enough from the outflow for lily pads and reeds
     */
    static void dressPond(Editor editor, RandomSource random, Collection<BlockPos> surface, Predicate<BlockPos> calm,
                          boolean wet) {
        Set<BlockPos> water = Set.copyOf(surface);
        for (BlockPos pos : surface) {
            BlockPos above = pos.above();
            if (wet && calm.test(pos) && editor.editable(above) && editor.get(above).isAir()
                    && random.nextFloat() < 0.12F) {
                editor.set(above, Blocks.LILY_PAD.defaultBlockState());
            }
            plantSeagrass(editor, random, pos);
        }
        List<BlockPos> shore = new ArrayList<>();
        for (BlockPos pos : surface) {
            if (!calm.test(pos)) {
                continue;
            }
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                BlockPos bank = pos.relative(direction);
                if (!water.contains(bank) && !shore.contains(bank)) {
                    shore.add(bank);
                }
            }
        }
        for (BlockPos bank : shore) {
            BlockState ground = editor.get(bank);
            BlockPos above = bank.above();
            if (!editor.editable(bank) || !editor.editable(above) || !editor.get(above).isAir()
                    || !ground.getFluidState().isEmpty() || !SculptedFallFeature.isHolder(ground)) {
                continue;
            }
            boolean soil = ground.is(BlockTags.DIRT) || ground.is(BlockTags.SAND);
            float roll = random.nextFloat();
            if (soil && roll < 0.22F) {
                // A stand of sugar cane rooted at the water's edge.
                int height = 1 + random.nextInt(3);
                for (int k = 1; k <= height && editor.get(bank.above(k)).isAir() && editor.editable(bank.above(k)); k++) {
                    editor.set(bank.above(k), Blocks.SUGAR_CANE.defaultBlockState());
                }
            } else if (soil && roll < 0.42F && SculptedFallFeature.isHolder(editor.get(bank.below()))) {
                // Muddy and gravelly margins where the water laps the bank.
                editor.set(bank, random.nextBoolean() ? Blocks.MUD.defaultBlockState()
                        : random.nextBoolean() ? Blocks.GRAVEL.defaultBlockState() : Blocks.CLAY.defaultBlockState());
            } else if (ground.is(Blocks.GRASS_BLOCK) && roll < 0.62F && wet) {
                editor.set(above, random.nextFloat() < 0.6F ? Blocks.FERN.defaultBlockState()
                        : Blocks.SHORT_GRASS.defaultBlockState());
            } else if (roll < 0.7F && wet) {
                editor.set(above, Blocks.MOSS_CARPET.defaultBlockState());
            } else if (roll < 0.76F) {
                editor.set(above, wet ? Blocks.MOSSY_COBBLESTONE.defaultBlockState()
                        : Blocks.COBBLESTONE.defaultBlockState());
            }
        }
    }

    /** Seagrass sways on the bed wherever the water is at least two blocks deep. */
    static void plantSeagrass(Editor editor, RandomSource random, BlockPos surface) {
        BlockPos bottom = surface;
        while (editor.get(bottom.below()).is(Blocks.WATER) && editor.get(bottom.below()).getFluidState().isSource()) {
            bottom = bottom.below();
        }
        if (!bottom.equals(surface) && editor.editable(bottom) && random.nextFloat() < 0.35F
                && SculptedFallFeature.isHolder(editor.get(bottom.below()))) {
            editor.set(bottom, Blocks.SEAGRASS.defaultBlockState());
        }
    }

    /**
     * Decorates the air space over a cave pool: dripstone hangs from the roof or moss, glow berries and spore
     * blossoms fill a lush grotto. Hanging growth always stops a block above the water.
     */
    static void dressCave(Editor editor, RandomSource random, Collection<BlockPos> air, CaveStyle style) {
        Set<BlockPos> space = Set.copyOf(air);
        for (BlockPos pos : air) {
            BlockPos roof = pos.above();
            if (space.contains(roof) || !editor.editable(roof) || !SculptedFallFeature.isHolder(editor.get(roof))) {
                continue;
            }
            int clearance = 0;
            while (space.contains(pos.below(clearance)) && editor.get(pos.below(clearance)).isAir()) {
                clearance++;
            }
            boolean earthy = SculptedFallFeature.isSoft(editor.get(roof));
            if (style == CaveStyle.DRIPSTONE) {
                if (earthy || random.nextFloat() < 0.55F) {
                    editor.set(roof, Blocks.DRIPSTONE_BLOCK.defaultBlockState());
                }
                if (clearance >= 2 && random.nextFloat() < 0.4F) {
                    hangDripstone(editor::set, pos, Math.min(clearance - 1, 1 + random.nextInt(3)));
                } else if (random.nextFloat() < 0.12F) {
                    editor.set(pos, lichen(Direction.UP));
                }
            } else {
                float roll = random.nextFloat();
                if (earthy || roll < 0.55F) {
                    editor.set(roof, random.nextFloat() < 0.8F ? Blocks.MOSS_BLOCK.defaultBlockState()
                            : Blocks.ROOTED_DIRT.defaultBlockState());
                }
                if (clearance >= 2 && roll < 0.35F) {
                    hangVines(editor, random, pos, Math.min(clearance - 1, 1 + random.nextInt(3)));
                } else if (roll < 0.42F) {
                    editor.set(pos, Blocks.SPORE_BLOSSOM.defaultBlockState());
                } else if (roll < 0.6F) {
                    editor.set(pos, Blocks.HANGING_ROOTS.defaultBlockState());
                } else if (roll < 0.68F) {
                    editor.set(pos, lichen(Direction.UP));
                }
            }
        }
        // Walls of the grotto weather to match its roof; bare earth is always covered.
        for (BlockPos pos : air) {
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                BlockPos wall = pos.relative(direction);
                BlockState state = editor.get(wall);
                if (space.contains(wall) || !editor.editable(wall) || !SculptedFallFeature.isHolder(state)
                        || !state.getFluidState().isEmpty()
                        || (!SculptedFallFeature.isSoft(state) && random.nextFloat() > 0.3F)) {
                    continue;
                }
                if (style == CaveStyle.LUSH) {
                    editor.set(wall, Blocks.MOSS_BLOCK.defaultBlockState());
                } else {
                    editor.set(wall, random.nextFloat() < 0.6F ? Blocks.DRIPSTONE_BLOCK.defaultBlockState()
                            : Blocks.CALCITE.defaultBlockState());
                }
            }
        }
    }

    static void hangDripstone(BiConsumer<BlockPos, BlockState> place, BlockPos top, int length) {
        for (int k = 0; k < length; k++) {
            SpeleothemThickness thickness = k == length - 1 ? SpeleothemThickness.TIP
                    : k == 0 && length >= 3 ? SpeleothemThickness.BASE : SpeleothemThickness.FRUSTUM;
            BlockState state = with(with(Blocks.POINTED_DRIPSTONE.defaultBlockState(),
                    BlockStateProperties.VERTICAL_DIRECTION, Direction.DOWN),
                    BlockStateProperties.SPELEOTHEM_THICKNESS, thickness);
            place.accept(top.below(k), state);
        }
    }

    private static void hangVines(Editor editor, RandomSource random, BlockPos top, int length) {
        for (int k = 0; k < length; k++) {
            boolean tip = k == length - 1;
            Block block = tip ? Blocks.CAVE_VINES : Blocks.CAVE_VINES_PLANT;
            editor.set(top.below(k), with(block.defaultBlockState(), BlockStateProperties.BERRIES,
                    random.nextFloat() < 0.5F));
        }
    }

    private static BlockState lichen(Direction face) {
        return Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(face), true);
    }

    private static <T extends Comparable<T>> BlockState with(BlockState state, Property<T> property, T value) {
        return state.hasProperty(property) ? state.setValue(property, value) : state;
    }
}
