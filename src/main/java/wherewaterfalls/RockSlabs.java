package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Half steps in bare rock: slabs of the same rock at the foot of steps, on worn edges, on boulders and here and there on
 * the floor of a hall, so rock beside falls doesn't end in full blocks everywhere.
 *
 * <p>Where they lie follows from the ground: its height is evened out over the blocks around a place, and where that comes
 * out about half a block higher or lower than the rock there, a slab makes up the difference. Broad noise leaves whole
 * stretches without any. In one place slabs are only added on top of rock, in another they only take the place of its top
 * block, so of every slab it is known what was there before. That makes the result the same in whatever order chunks are
 * finished: a neighbour's slabs are read as the ground they were made from.
 *
 * <p>Slabs only ever lie dry, on solid rock, where no water or lava could run.
 */
final class RockSlabs {
    /** Whether rock is given slabs. */
    static final boolean ON = true;

    private static final long GROUP_SALT = 0x536C616247726F75L;
    private static final long WEAR_SALT = 0x536C616257656172L;
    private static final long EDGE_SALT = 0x536C616245646765L;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** The noise under which a stretch has no slabs at all. */
    private static final double BARE = -0.5;
    /**
     * How far the evened out ground must differ from the rock, in blocks. Under the open sky slabs are fewer than in halls.
     */
    private static final double HALF_OUTSIDE = 0.28;
    private static final double HALF_INSIDE = 0.31;
    /** How much noise moves the evened out ground, in blocks. */
    private static final double ROUGH = 0.42;
    /** The most a wall or a drop beside a place counts for, in blocks. */
    private static final double MOST = 1.5;
    /** How far water looks for a way down when it spreads, and a block more. */
    private static final int SPREAD = 5;

    /**
     * The slab for each rock. Rocks missing here have none that suits: speckled granite is near the colour of plain terracotta
     * and mud, but stands out against both.
     */
    private static final Map<Block, Block> SLABS = new IdentityHashMap<>();
    /** A rock for each slab. */
    private static final Map<Block, BlockState> ROCKS = new IdentityHashMap<>();

    static {
        pair(Blocks.STONE, Blocks.STONE_SLAB);
        pair(Blocks.COBBLESTONE, Blocks.COBBLESTONE_SLAB);
        pair(Blocks.MOSSY_COBBLESTONE, Blocks.MOSSY_COBBLESTONE_SLAB);
        pair(Blocks.ANDESITE, Blocks.ANDESITE_SLAB);
        pair(Blocks.DIORITE, Blocks.DIORITE_SLAB);
        pair(Blocks.GRANITE, Blocks.GRANITE_SLAB);
        pair(Blocks.TUFF, Blocks.TUFF_SLAB);
        pair(Blocks.COBBLED_DEEPSLATE, Blocks.COBBLED_DEEPSLATE_SLAB);
        pair(Blocks.BLACKSTONE, Blocks.BLACKSTONE_SLAB);
        pair(Blocks.SANDSTONE, Blocks.SANDSTONE_SLAB);
        pair(Blocks.SMOOTH_SANDSTONE, Blocks.SMOOTH_SANDSTONE_SLAB);
        pair(Blocks.RED_SANDSTONE, Blocks.RED_SANDSTONE_SLAB);
        pair(Blocks.SMOOTH_RED_SANDSTONE, Blocks.SMOOTH_RED_SANDSTONE_SLAB);
        // These have none of their own; the slabs are the nearest in colour among those that look like natural rock.
        pair(Blocks.CALCITE, Blocks.SMOOTH_QUARTZ_SLAB);
        pair(Blocks.DEEPSLATE, Blocks.COBBLED_DEEPSLATE_SLAB);
        pair(Blocks.BASALT, Blocks.COBBLED_DEEPSLATE_SLAB);
        pair(Blocks.SMOOTH_BASALT, Blocks.COBBLED_DEEPSLATE_SLAB);
        pair(Blocks.POLISHED_BASALT, Blocks.COBBLED_DEEPSLATE_SLAB);
        pair(Blocks.DRIPSTONE_BLOCK, Blocks.GRANITE_SLAB);
        pair(Blocks.DYED_TERRACOTTA.orange(), Blocks.SMOOTH_RED_SANDSTONE_SLAB);
        // Mossy rubble lies on moss, which itself is never cut.
        pair(Blocks.MOSS_BLOCK, Blocks.MOSSY_COBBLESTONE_SLAB);
        // Known by name only: they came with Minecraft 26.2.
        BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace("sulfur_slab"))
                .ifPresent(slab -> pair(SulfurFalls.SULFUR, slab));
        BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace("cinnabar_slab"))
                .ifPresent(slab -> pair(SulfurFalls.CINNABAR, slab));
    }

    private RockSlabs() {}

    private static void pair(Block rock, Block slab) {
        SLABS.put(rock, slab);
        ROCKS.putIfAbsent(slab, rock.defaultBlockState());
    }

    // --- where they go ---

    /** Lays slabs on the rock around the surface falls of a complete chunk, whose neighbours are complete too. */
    static void lay(ServerLevel level, LevelChunk chunk, WatercourseFeature.Column[][] field) {
        if (!ON) return;
        Layer layer = new Layer(level, chunk, HALF_OUTSIDE);
        List<ColossalFalls.Fall> holes = holes(level, layer);
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                if (wets(holes, layer.x0 + dx, layer.z0 + dz) || !LipSlabs.wanted(level, layer.x0 + dx, layer.z0 + dz)) continue;
                var column = field[dx + 1][dz + 1];
                int from = switch (column.kind()) {
                    case NONE -> Integer.MAX_VALUE;
                    case WATER -> column.lowestWater() - 1;
                    case OUTLET -> column.level();
                    case BANK -> column.level() - 1;
                };
                if (from == Integer.MAX_VALUE) continue;
                int top = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, dx, dz);
                // A mountain raised for a colossal fall has caves of the game in it, which are none of the falls'.
                if (ColossalFalls.wall(column)) from = Math.max(from, top - 3);
                layer.column(dx, dz, from, top);
            }
        }
        layer.write();
    }

    /** The same for the halls, passages and mouths of an underground river. */
    static void lay(ServerLevel level, LevelChunk chunk, UndergroundRiver river, UndergroundFeature.Column[][] field) {
        if (!ON) return;
        Layer layer = new Layer(level, chunk, HALF_INSIDE);
        List<ColossalFalls.Fall> holes = holes(level, layer);
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                var column = field[dx + 1][dz + 1];
                if (column == null || column.solid() || !LipSlabs.wanted(level, layer.x0 + dx, layer.z0 + dz) || wets(holes, layer.x0 + dx, layer.z0 + dz)
                        || UndergroundTreasure.near(river, layer.x0 + dx, layer.z0 + dz)) {
                    continue;
                }
                int from = column.behind() == Integer.MIN_VALUE ? column.floor() : Math.min(column.floor(), column.ledge());
                layer.column(dx, dz, from, column.roof() - 1);
            }
        }
        layer.write();
    }

    /** The colossal falls that come down a hole near a chunk. */
    private static List<ColossalFalls.Fall> holes(ServerLevel level, Layer layer) {
        return WatercoursePlanner.of(level).colossals(layer.x0, layer.z0, layer.x0 + 15, layer.z0 + 15).stream()
                .filter(fall -> fall.cave).toList();
    }

    private static boolean wets(List<ColossalFalls.Fall> holes, int x, int z) {
        for (ColossalFalls.Fall fall : holes) if (fall.wets(x, z)) return true;
        return false;
    }

    /** Finds the places of a chunk first and changes them afterwards, so none depends on another. */
    private static final class Layer {
        private final ServerLevel level;
        private final LevelChunk chunk;
        private final double half;
        private final long seed;
        private final int x0;
        private final int z0;
        private final Map<BlockPos, BlockState> found = new java.util.LinkedHashMap<>();
        private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();

        Layer(ServerLevel level, LevelChunk chunk, double half) {
            this.half = half;
            this.level = level;
            this.chunk = chunk;
            seed = level.getSeed();
            x0 = chunk.getPos().getMinBlockX();
            z0 = chunk.getPos().getMinBlockZ();
        }

        /** Looks at every rock with open space over it between two heights of a column. */
        void column(int dx, int dz, int from, int to) {
            int x = x0 + dx;
            int z = z0 + dz;
            if (WatercourseBanks.noise(seed ^ GROUP_SALT, x / 13.0, z / 13.0) < BARE) return;
            boolean worn = worn(seed, x, z);
            BlockState rock = null;
            for (int y = from; y <= to + 1; y++) {
                BlockState state = before(level, at.set(x, y, z));
                // A slab from another place, or a post, still stands on the rock below it.
                if (rock != null && (level.getBlockState(at).isAir() && state.isAir() || isSlab(level.getBlockState(at)))) {
                    if (!worn) raise(x, y, z, rock);
                    else if (!rock.is(Blocks.MOSS_BLOCK)) wear(x, y - 1, z, rock);
                }
                rock = SLABS.containsKey(state.getBlock()) ? state : null;
            }
        }

        /** Lays a slab on top of a rock where the ground around it rises. */
        private void raise(int x, int y, int z, BlockState rock) {
            if (!level.getBlockState(at.set(x, y + 1, z)).isAir()) return;
            // Room to walk over it.
            if (!level.getBlockState(at.set(x, y + 2, z)).getCollisionShape(level, at).isEmpty()) return;
            if (rise(x, y - 1, z) < half || !dry(new BlockPos(x, y, z))) return;
            found.put(new BlockPos(x, y, z), slab(rock));
        }

        /** Takes half of a rock away where the ground around it falls off. */
        private void wear(int x, int y, int z, BlockState rock) {
            if (rise(x, y, z) > -half || !solid(x, y - 1, z)) return;
            if (!before(level, at.set(x, y - 1, z)).getFluidState().isEmpty() || !before(level, at.set(x, y + 1, z)).getFluidState().isEmpty()) return;
            for (int[] side : SIDES) {
                BlockState beside = LipSlabs.instead(level, at.set(x + side[0], y, z + side[1]));
                // It holds water, or something clings to it.
                if (wet(beside) || LipSlabs.beds(level, at.move(0, 1, 0)) || !beside.isAir() && !beside.isSolidRender() && !isSlab(beside) && !SharpDetails.isPost(beside)) return;
            }
            found.put(new BlockPos(x, y, z), slab(rock));
        }

        /** How much higher than a rock the ground around it lies, roughened by noise. */
        private double rise(int x, int y, int z) {
            double sum = 0;
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    if (ox == 0 && oz == 0) continue;
                    double height = solid(x + ox, y + 1, z + oz) ? solid(x + ox, y + 2, z + oz) ? MOST : 1
                            : solid(x + ox, y, z + oz) ? 0 : solid(x + ox, y - 1, z + oz) ? -1 : -MOST;
                    sum += height * (ox == 0 || oz == 0 ? 2 : 1);
                }
            }
            return sum / 16 + ROUGH * WatercourseBanks.noise(seed ^ EDGE_SALT, x / 3.7, y / 5.0, z / 3.7);
        }

        /** Whether a block is ground, or still water that lies level with it. */
        private boolean solid(int x, int y, int z) {
            BlockState state = before(level, at.set(x, y, z));
            return wet(state) || state.isSolidRender() && !state.is(BlockTags.LOGS);
        }

        /**
         * Whether no water or lava could spread to a place, or look for its way down across it. A fall that goes on
         * straight down does neither.
         */
        private boolean dry(BlockPos place) {
            if (!level.getFluidState(place.above()).isEmpty()) return false;
            Set<BlockPos> seen = new HashSet<>(Set.of(place));
            ArrayDeque<BlockPos> open = new ArrayDeque<>(seen);
            for (int far = 0; far < SPREAD; far++) {
                for (int left = open.size(); left > 0; left--) {
                    BlockPos from = open.poll();
                    for (int[] side : SIDES) {
                        BlockPos next = from.offset(side[0], 0, side[1]);
                        if (!seen.add(next)) continue;
                        FluidState fluid = before(level, next).getFluidState();
                        if (!fluid.isEmpty()) {
                            if (fluid.isSource() || before(level, next.below()).getFluidState().isEmpty()) return false;
                            continue;
                        }
                        BlockState state = before(level, next);
                        if (state.is(BlockTags.ICE)) return false;
                        if (state.getCollisionShape(level, next).isEmpty()) open.add(next);
                    }
                }
            }
            return true;
        }

        void write() {
            found.forEach((pos, slab) -> {
                if (!chunk.getBlockState(pos).equals(slab)) chunk.setBlockState(pos, slab, Block.UPDATE_SKIP_ON_PLACE);
            });
        }
    }

    /** Whether slabs in this place take the top of a rock away rather than add to it. */
    private static boolean worn(long seed, int x, int z) {
        return WatercourseBanks.noise(seed ^ WEAR_SALT, x / 6.5, z / 6.5) > 0;
    }

    private static boolean wet(BlockState state) {
        return !state.getFluidState().isEmpty() || state.is(BlockTags.ICE);
    }

    /** The slab that suits a rock, or null. */
    static Block slabOf(BlockState rock) {
        return SLABS.get(rock.getBlock());
    }

    /** A rock a slab suits. */
    static BlockState rock(BlockState slab) {
        return ROCKS.getOrDefault(slab.getBlock(), Blocks.STONE.defaultBlockState());
    }

    private static BlockState slab(BlockState rock) {
        return SLABS.get(rock.getBlock()).defaultBlockState().setValue(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM);
    }

    /** Whether a block looks like a slab of this class: a dry one of rock, lying at the bottom of its block. */
    private static boolean isSlab(BlockState state) {
        return ROCKS.containsKey(state.getBlock()) && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.BOTTOM
                && !state.getValue(BlockStateProperties.WATERLOGGED);
    }

    /** What stood in a place before slabs and posts were made of it: rock or air. */
    static BlockState before(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        BlockState lip = LipSlabs.undone(level, pos, state);
        if (lip != null) return lip;
        if (SharpDetails.isPost(state)) return Blocks.AIR.defaultBlockState();
        if (!ON || !isSlab(state)) return state;
        return worn(level.getSeed(), pos.getX(), pos.getZ()) ? ROCKS.get(state.getBlock()) : Blocks.AIR.defaultBlockState();
    }

    /** Counts the slabs an audit finds, by rock, and what is wrong with them. */
    static final class Tally {
        private final Map<String, Integer> kinds = new TreeMap<>();
        private int slabs;
        private int faulty;

        /** Looks at a block of the world; returns what is wrong with the slab there, or null. */
        String fault(ServerLevel level, BlockPos pos, BlockState state) {
            if (!isSlab(state)) return null;
            slabs++;
            kinds.merge(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().replace("_slab", ""), 1, Integer::sum);
            BlockPos place = pos.immutable();
            String fault = !level.getBlockState(place.below()).isSolidRender() ? "slab over nothing" : null;
            if (!level.getFluidState(place.above()).isEmpty()) fault = "slab under water";
            if (WatercourseTrees.loose(level, level.getBlockState(place.above()), place.above())) fault = "loose on slab";
            for (int[] side : SIDES) {
                BlockPos beside = place.offset(side[0], 0, side[1]);
                BlockState near = level.getBlockState(beside);
                if (near.getFluidState().isSource()) fault = "slab beside still water";
                else if (WatercourseTrees.loose(level, near, beside)) fault = "loose beside slab";
            }
            if (fault != null) faulty++;
            return fault;
        }

        String text() {
            List<String> parts = new ArrayList<>();
            kinds.forEach((kind, count) -> parts.add(count + " " + kind));
            return String.format(Locale.ROOT, ", %d dry slabs (%d faulty%s)", slabs, faulty,
                    parts.isEmpty() ? "" : ": " + String.join(", ", parts));
        }
    }
}
