package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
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

    /** Rock that modded terrain is made of, such as volcanic basalt or other mods' stones and sandstones. */
    static final TagKey<Block> NATURAL_ROCK = TagKey.create(Registries.BLOCK,
            Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, "natural_rock"));
    /** Loose or soft natural ground from other mods, such as their grass blocks and salt flats. */
    static final TagKey<Block> NATURAL_SOIL = TagKey.create(Registries.BLOCK,
            Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, "natural_soil"));

    /** Natural ground of the land: stone, earth, sand and the like, from vanilla and other mods. */
    static boolean isTerrain(BlockState state) {
        return state.getFluidState().isEmpty() && (state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.DIRT)
                || state.is(BlockTags.TERRACOTTA) || state.is(Blocks.SANDSTONE) || state.is(Blocks.RED_SANDSTONE)
                || state.is(BlockTags.SAND) && state.isSolidRender() || state.is(Blocks.GRAVEL)
                || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.PACKED_ICE) || state.is(Blocks.CALCITE)
                || state.is(NATURAL_ROCK) || state.is(NATURAL_SOIL));
    }

    /** Ground that can hold water beside it: terrain, or any full block that isn't part of a tree. */
    static boolean isGround(BlockState state) {
        if (!state.getFluidState().isEmpty() || state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS)) {
            return false;
        }
        return isTerrain(state) || (state.isSolidRender() && !(state.getBlock() instanceof HugeMushroomBlock));
    }

    static boolean isHolder(BlockState state) {
        return state.getFluidState().isEmpty() && !state.isAir() && (isGround(state) || state.isSolidRender());
    }

    /** Earth of any kind, with or without something growing on it. Since 26.1 the dirt tag holds bare dirt only. */
    static boolean isSoil(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL)
                || state.is(Blocks.MYCELIUM) || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.MUD);
    }

    static boolean isSoft(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(Blocks.GRAVEL)
                || state.is(Blocks.CLAY) || state.is(Blocks.SNOW_BLOCK) || state.is(NATURAL_SOIL);
    }

    /** Plain overworld stone that a theme may band with its own rock. */
    static boolean isBandable(BlockState state) {
        return state.is(Blocks.STONE) || state.is(Blocks.ANDESITE) || state.is(Blocks.DIORITE)
                || state.is(Blocks.GRANITE) || state.is(Blocks.TUFF) || state.is(Blocks.DEEPSLATE);
    }

    /**
     * Decorates an open pond.
     *
     * @param surface the water blocks at the pond's surface level
     * @param calm    surface blocks far enough from the outflow for lily pads and reeds
     * @param seed    the world's seed, which places the patches of lily pads
     */
    static void dressPond(Editor editor, RandomSource random, Collection<BlockPos> surface, Predicate<BlockPos> calm,
                          boolean wet, long seed) {
        Set<BlockPos> water = Set.copyOf(surface);
        for (BlockPos pos : surface) {
            BlockPos above = pos.above();
            if (wet && calm.test(pos) && editor.editable(above) && editor.get(above).isAir()
                    && random.nextFloat() < lilies(editor, pos, seed)) {
                editor.set(above, Blocks.LILY_PAD.defaultBlockState());
            }
            plantSeagrass(editor, random, pos, seed);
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
                    || !ground.getFluidState().isEmpty() || !isHolder(ground)) {
                continue;
            }
            boolean soil = ground.is(BlockTags.DIRT) || ground.is(BlockTags.SAND);
            float roll = random.nextFloat();
            if (soil && roll < 0.01F * WatercourseDecoration.CANE) {
                // A stand of sugar cane rooted at the water's edge.
                int height = 1 + random.nextInt(3);
                for (int k = 1; k <= height && editor.get(bank.above(k)).isAir() && editor.editable(bank.above(k)); k++) {
                    editor.set(bank.above(k), Blocks.SUGAR_CANE.defaultBlockState());
                }
            } else if (ground.is(Blocks.GRASS_BLOCK) && roll < 0.1F && wet) {
                editor.set(above, random.nextFloat() < 0.25F ? Blocks.FERN.defaultBlockState()
                        : Blocks.SHORT_GRASS.defaultBlockState());
            }
        }
    }

    private static final long LILY_SALT = 0x4C696C7950616473L;
    /** How deep the water may be for lily pads, which keeps them by the shore. */
    private static final int LILY_DEPTH = 2;
    /** How far apart groups of lily pads can lie, how wide one is, and one of how many places for a group has it. */
    private static final int LILY_APART = 32;
    private static final double LILY_WIDE = 3.4;
    private static final int LILY_SELDOM = 2;

    /**
     * How likely a lily pad floats on a block of water. Most ponds have none and a few have one small group. Swamps have
     * more, which the game grows there by itself.
     */
    private static double lilies(Editor editor, BlockPos surface, long seed) {
        if (!group(seed ^ LILY_SALT, LILY_APART, LILY_WIDE, LILY_SELDOM, surface.getX(), surface.getZ())) return 0;
        return editor.get(surface.below(LILY_DEPTH)).is(Blocks.WATER) ? 0 : 0.3;
    }

    /**
     * Whether a place lies in a small round group of plants. In every square of land there is one place for a group.
     *
     * @param apart  how wide the squares are
     * @param wide   how far a group reaches from its middle
     * @param seldom one of how many squares has its group
     */
    static boolean group(long seed, int apart, double wide, int seldom, int x, int z) {
        long hash = WatercoursePlanner.mix(seed, Math.floorDiv(x, apart), Math.floorDiv(z, apart)) >>> 1;
        if (hash % seldom != 0) return false;
        // The whole of a group lies inside its square.
        int room = apart - 2 * (int) Math.ceil(wide);
        double dx = Math.floorMod(x, apart) - Math.ceil(wide) - (hash >>> 8) % room;
        double dz = Math.floorMod(z, apart) - Math.ceil(wide) - (hash >>> 24) % room;
        return dx * dx + dz * dz < wide * wide;
    }

    private static final long GRASS_SALT = 0x5365616772617373L;
    private static final long TALL_SALT = 0x54616C6C53656167L;

    /** Seagrass sways in loose patches on the bed where the water is at least two blocks deep. */
    static void plantSeagrass(Editor editor, RandomSource random, BlockPos surface, long seed) {
        BlockPos bottom = surface;
        while (editor.get(bottom.below()).is(Blocks.WATER) && editor.get(bottom.below()).getFluidState().isSource()) {
            bottom = bottom.below();
        }
        if (!bottom.equals(surface) && editor.editable(bottom) && random.nextFloat() < 0.3F
                && WatercourseBanks.noise(seed ^ GRASS_SALT, surface.getX() / 7.0, surface.getZ() / 7.0) > 0.1
                && isHolder(editor.get(bottom.below()))) {
            BlockPos over = bottom.above();
            // Where a block of open water is left over it, some of it grows tall.
            if (!over.equals(surface) && editor.editable(over)
                    && RiverFlora.part(WatercoursePlanner.mix(seed ^ TALL_SALT, surface.getX(), surface.getZ()), 0) < 0.3) {
                editor.set(bottom, Blocks.TALL_SEAGRASS.defaultBlockState());
                editor.set(over, Blocks.TALL_SEAGRASS.defaultBlockState().setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER));
                return;
            }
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
            if (space.contains(roof) || !editor.editable(roof) || !isHolder(editor.get(roof))) {
                continue;
            }
            int clearance = 0;
            while (space.contains(pos.below(clearance)) && editor.get(pos.below(clearance)).isAir()) {
                clearance++;
            }
            boolean earthy = isSoft(editor.get(roof));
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
                if (space.contains(wall) || !editor.editable(wall) || !isHolder(state)
                        || !state.getFluidState().isEmpty()
                        || (!isSoft(state) && random.nextFloat() > 0.3F)) {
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
