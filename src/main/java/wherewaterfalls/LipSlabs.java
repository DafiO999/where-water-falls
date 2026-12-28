package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import wherewaterfalls.settings.Setting;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Thin edges: where water goes over a lip, the last block it runs over is a waterlogged slab, so the edge looks half a
 * block thick. Every slab lies in the lower half of its block, on the rock below.
 *
 * <p>Lips are found in the finished land, from the water and rock that stand there, so every kind of fall has them without
 * knowing of it. What a lip was before can be told from what it became ({@link #undone}), and every lip is judged by the land
 * as it was before. That makes the result the same in whatever order chunks are finished.
 *
 * <p>Water stays as the game's own rules had it. A slab at the bottom of its block lets no water out below, and one in the bed
 * holds a source of its own, which stands only beside rock, still water and water that falls past. Water that lands on a
 * ledge spreads as far as a source does, so a slab may hold one there.
 */
final class LipSlabs {
    /** Whether lips are made of slabs. */
    static final boolean ON = true;
    /** Chunks whose lips were made thin, and the time it took. */
    static final WatercoursePlanner.Stats CHUNKS = new WatercoursePlanner.Stats();

    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState FALLING = WATER.setValue(BlockStateProperties.LEVEL, 8);
    /** How far down the face of a fall its rock is looked for, where the bed of the lip is loose or earth. */
    private static final int FACE = 5;
    /** How far running water looks for a way down. */
    private static final int LOOK = 4;
    /** The most blocks of water on a ledge that are looked at. */
    private static final int LEDGE = 160;

    /** What becomes of a lip. */
    enum Form {
        /** The bed under still water is a slab, with water over it. */
        BED,
        /** A slab in the still water of the lip, on its bed: over low steps, and where water in the bed would run out. */
        SHALLOW,
        /** A slab in the water that lands on a ledge. */
        LEDGE
    }

    /** A lip, its form, and why it has none, or why its bed stays. */
    record Lip(Form form, String why) {}

    private LipSlabs() {}

    // --- what stood there before ---

    /**
     * What stood in a place before this class changed it, or null where it changed nothing. Still water stands over the slab of
     * a bed, running water over one on a ledge, and none over one in the water of a lip.
     */
    static BlockState undone(BlockGetter level, BlockPos pos, BlockState state) {
        if (!ON || !wet(state)) return null;
        BlockState above = level.getBlockState(pos.above());
        if (above.getFluidState().isSource() || above.is(BlockTags.ICE)) return RockSlabs.rock(state);
        return above.getFluidState().isEmpty() ? WATER : FALLING;
    }

    /** What stands in a place, but for what this class changed there. */
    static BlockState instead(BlockGetter level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        BlockState before = undone(level, pos, state);
        return before == null ? state : before;
    }

    /** Whether a block is the slab of a thin edge. Its water can't run out below it. */
    static boolean wet(BlockState state) {
        return state.is(BlockTags.SLABS) && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.BOTTOM
                && state.getValue(BlockStateProperties.WATERLOGGED);
    }

    // --- finding lips ---

    /**
     * The lip a place is, or null where no water goes over an edge. Only what stood there before counts. Where water runs
     * on over a ledge of the fall, the edge of the ledge is one too.
     */
    static Lip lip(ServerLevel level, BlockPos pos) {
        boolean still = still(level, pos);
        if (!still && !flows(level, pos)) return null;
        BlockPos bed = pos.below();
        boolean tall = falls(level, pos);
        if (!still) {
            if (!tall || !rock(level, bed)) return null;
            // A slab was allowed there, and still water may be put into one as it is.
            if (lands(level, pos) && level.getFluidState(pos).isSource()) return new Lip(Form.LEDGE, null);
            String why = lands(level, pos) ? ledge(level, pos) : "running water";
            return new Lip(why == null ? Form.LEDGE : null, why);
        }
        if (!tall && !steps(level, pos)) return null;
        // Water that stands deep at the edge has it at its lowest block.
        if (tall && still(level, bed)) return null;
        if (!rock(level, bed)) return new Lip(null, tall ? "no bed" : "joins the water below");
        String bedless = tall ? bedless(level, bed) : null;
        if (tall && bedless == null) return new Lip(Form.BED, null);
        // Under still water it is taken for the slab of a bed afterwards, which it might as well be.
        return new Lip(Form.SHALLOW, bedless);
    }

    /** Whether water beside a place falls on past the block under it. */
    private static boolean falls(ServerLevel level, BlockPos pos) {
        for (Direction side : Direction.Plane.HORIZONTAL) if (over(level, pos, side)) return true;
        return false;
    }

    /** Whether the water on one side of a place falls on past the block under it. */
    static boolean over(ServerLevel level, BlockPos pos, Direction side) {
        BlockPos front = pos.relative(side);
        return flows(level, front.below()) && flows(level, front);
    }

    /** Whether a place is a lip that was made thin. */
    static boolean thin(ServerLevel level, BlockPos pos) {
        Lip lip = lip(level, pos);
        return lip != null && lip.form() != null && made(level, pos, lip.form());
    }

    /** Whether water beside a place runs onto still water one block lower. */
    private static boolean steps(ServerLevel level, BlockPos pos) {
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos front = pos.relative(side);
            if (flows(level, front) && still(level, front.below())) return true;
        }
        return false;
    }

    /** Whether the bed under a place becomes a slab with water in it. */
    static boolean beds(ServerLevel level, BlockPos pos) {
        Lip lip = ON && still(level, pos) ? lip(level, pos) : null;
        return lip != null && lip.form() == Form.BED;
    }

    /** Whether water comes down on rock in a place. */
    private static boolean lands(ServerLevel level, BlockPos pos) {
        return flows(level, pos) && flows(level, pos.above()) && rock(level, pos.below());
    }

    /** Whether a source stands in a place, or may once lips are thin. */
    private static boolean source(ServerLevel level, BlockPos pos) {
        return still(level, pos) || lands(level, pos) || rock(level, pos) && still(level, pos.above());
    }

    /** Whether water running through a place becomes a source, as it does between two of them over rock or still water. */
    private static boolean fills(ServerLevel level, BlockPos pos) {
        return (rock(level, pos.below()) || still(level, pos.below())) && between(level, pos);
    }

    /** Whether more than one source stands beside a place, or may once lips are thin. */
    private static boolean between(ServerLevel level, BlockPos pos) {
        int sources = 0;
        for (Direction side : Direction.Plane.HORIZONTAL) if (source(level, pos.relative(side))) sources++;
        return sources > 1;
    }

    /** Why the bed under a lip can't hold water of its own without sending it anywhere new, or null where it can. */
    private static String bedless(ServerLevel level, BlockPos bed) {
        if (!rock(level, bed.below())) return "thin rock";
        for (Direction side : Direction.Plane.HORIZONTAL) {
            BlockPos beside = bed.relative(side);
            if (rock(level, beside) || still(level, beside)) continue;
            if (!flows(level, beside) || !flows(level, beside.above())) return "open side";
            if (fills(level, beside)) return "corner";
        }
        return null;
    }

    /** Why water that lands on a ledge can't stand in a slab, or null where it can. */
    private static String ledge(ServerLevel level, BlockPos pos) {
        // The water of the ledge, as far as running water looks for a way down from where it lands.
        Map<BlockPos, Integer> water = new HashMap<>(Map.of(pos.immutable(), 0));
        Set<BlockPos> open = new HashSet<>();
        ArrayDeque<BlockPos> next = new ArrayDeque<>(water.keySet());
        while (!next.isEmpty()) {
            BlockPos at = next.poll();
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos beside = at.relative(side);
                if (rock(level, beside) || still(level, beside) && still(level, beside.above())) continue;
                if (fluid(level, beside).isEmpty()) {
                    open.add(at);
                    continue;
                }
                int far = lands(level, beside) ? 0 : water.get(at) + 1;
                // Water that falls on past the ledge looks no further.
                if (far > LOOK || !still(level, beside) && !rock(level, beside.below()) && !still(level, beside.below())) continue;
                if (water.getOrDefault(beside, Integer.MAX_VALUE) <= far) continue;
                if (water.size() >= LEDGE) return "wide ledge";
                water.put(beside, far);
                next.add(beside);
            }
        }
        Map<BlockPos, String> why = new HashMap<>();
        Set<BlockPos> slabs = new HashSet<>();
        for (BlockPos at : water.keySet()) {
            if (!lands(level, at) || !falls(level, at)) continue;
            // The water over a slab becomes still between two sources.
            if (between(level, at.above())) why.put(at, "corner above");
            else slabs.add(at);
        }
        // Where its way across the ledge is shut, running water turns to any open side.
        for (BlockPos start : open) {
            Set<BlockPos> near = new HashSet<>(Set.of(start));
            next.add(start);
            for (int far = 0; far <= LOOK; far++) {
                for (int left = next.size(); left > 0; left--) {
                    BlockPos at = next.poll();
                    if (slabs.remove(at)) why.put(at, "open side");
                    for (Direction side : Direction.Plane.HORIZONTAL) {
                        BlockPos beside = at.relative(side);
                        if (water.containsKey(beside) && near.add(beside)) next.add(beside);
                    }
                }
            }
            next.clear();
        }
        // Running water between two slabs becomes still, so both go, which may free or bind others.
        for (boolean changed = true; changed; ) {
            Set<BlockPos> bad = new HashSet<>();
            for (BlockPos at : water.keySet()) {
                if (slabs.contains(at) || level.getFluidState(at).isSource()) continue;
                int sources = 0;
                Set<BlockPos> beside = new HashSet<>();
                for (Direction side : Direction.Plane.HORIZONTAL) {
                    BlockPos other = at.relative(side);
                    if (slabs.contains(other)) beside.add(other);
                    else if (level.getFluidState(other).isSource() || rock(level, other) && still(level, other.above())) sources++;
                }
                if (sources + beside.size() > 1) bad.addAll(beside);
            }
            changed = slabs.removeAll(bad);
            bad.forEach(at -> why.put(at, "corner"));
        }
        return why.get(pos);
    }

    /**
     * The water that stood in a place. Still water at an edge that more water falls on counts as falling: the two can't be told
     * apart once a slab stands there, and spread alike.
     */
    private static FluidState fluid(ServerLevel level, BlockPos pos) {
        FluidState fluid = RockSlabs.before(level, pos).getFluidState();
        return fluid.isSourceOfType(Fluids.WATER) && rock(level, pos.below()) && flows(level, pos.above()) && falls(level, pos)
                ? FALLING.getFluidState() : fluid;
    }

    private static boolean still(ServerLevel level, BlockPos pos) {
        return fluid(level, pos).isSourceOfType(Fluids.WATER);
    }

    private static boolean flows(ServerLevel level, BlockPos pos) {
        return fluid(level, pos).is(Fluids.FLOWING_WATER);
    }

    private static boolean rock(ServerLevel level, BlockPos pos) {
        return WatercourseFeature.holds(RockSlabs.before(level, pos));
    }

    // --- laying them ---

    /** Makes the lips of the surface falls in a complete chunk thin, whose neighbours are complete too. */
    static void lay(ServerLevel level, LevelChunk chunk, WatercourseFeature.Column[][] field, FallenTrees.Share wood) {
        long start = System.nanoTime();
        for (int dx = 0; ON && dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                int[] range = range(field[dx + 1][dz + 1]);
                if (range != null) lay(level, chunk, dx, dz, range[0], range[1], wood);
            }
        }
        CHUNKS.add(System.nanoTime() - start);
    }

    /** The heights the water of a course can have a lip at in a column, or null. */
    static int[] range(WatercourseFeature.Column column) {
        if (column.kind() == WatercourseFeature.Kind.OUTLET) return new int[]{column.level(), column.level()};
        if (column.kind() != WatercourseFeature.Kind.WATER || column.hole()) return null;
        int top = column.shaft() ? (int) column.stand() : column.level();
        return new int[]{column.lowestWater(), column.face() == null ? top : Math.max(top, column.face().top())};
    }

    /** The same for the falls of an underground river. */
    static void lay(ServerLevel level, LevelChunk chunk, UndergroundRiver river, UndergroundFeature.Column[][] field) {
        long start = System.nanoTime();
        for (int dx = 0; ON && !river.lava() && dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                int[] range = range(field[dx + 1][dz + 1]);
                if (range != null) lay(level, chunk, dx, dz, range[0], range[1]);
            }
        }
        CHUNKS.add(System.nanoTime() - start);
    }

    /** The heights an underground river can have a lip at in a column, or null. */
    static int[] range(UndergroundFeature.Column column) {
        if (column == null || !column.wet()) return null;
        return new int[]{column.floor() + 1, Math.max(Math.max(column.water(), column.spring()),
                column.face() == null ? column.water() : column.face().top())};
    }

    /** Makes the lips in a column of a chunk thin, between two heights. */
    static void lay(ServerLevel level, LevelChunk chunk, int dx, int dz, int from, int to) {
        lay(level, chunk, dx, dz, from, to, null);
    }

    /** @param wood what lies in the water there, which stays as it is, or null */
    private static void lay(ServerLevel level, LevelChunk chunk, int dx, int dz, int from, int to, FallenTrees.Share wood) {
        if (!ON || !wanted(level, chunk.getPos().getMinBlockX() + dx, chunk.getPos().getMinBlockZ() + dz)) return;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(chunk.getPos().getMinBlockX() + dx, 0, chunk.getPos().getMinBlockZ() + dz);
        for (int y = to; y >= from; y--) {
            BlockState state = chunk.getBlockState(pos.setY(y));
            if (state.getFluidState().isEmpty()) continue;
            // Only over rock does a lip get a form, which most water of a fall or a lake is seen not to be by this alone.
            if (!rock(level, pos.below())) continue;
            if (wood != null && (wood.at(pos) || wood.at(pos.below()))) continue;
            Lip lip = lip(level, pos);
            if (lip != null && lip.form() != null && (lip.form() == Form.BED || plain(state))) lay(level, chunk, pos.immutable(), lip.form());
        }
    }

    /** Whether the settings want fine shapes at a place. Drawn for a few blocks at once, so that an edge doesn't change with every step. */
    static boolean wanted(ServerLevel level, int x, int z) {
        return Wanted.at(Era.of(level).settings, Setting.THIN_EDGES, Setting.THIN_EDGES_AMOUNT, level.getSeed(), x >> 3, z >> 3);
    }

    /** Whether a block is water a slab may take the place of. */
    private static boolean plain(BlockState state) {
        return state.is(Blocks.WATER) || state.is(Blocks.SEAGRASS) || state.is(Blocks.LIGHT) || wet(state);
    }

    private static void lay(ServerLevel level, LevelChunk chunk, BlockPos pos, Form form) {
        if (made(level, pos, form)) return;
        BlockPos bed = pos.below();
        chunk.setBlockState(form == Form.BED ? bed : pos, slab(level, bed).defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true),
                Block.UPDATE_SKIP_ON_PLACE);
        // Water plants can't stay on half a block.
        for (BlockPos at = pos; form == Form.BED && WatercourseTrees.drop(level, chunk, at) > 0; at = at.above()) {}
    }

    /** Whether a lip already has its form. */
    private static boolean made(ServerLevel level, BlockPos pos, Form form) {
        // In deep water the slab may lie one block lower than the shallowest edge would have it.
        return form != Form.BED && wet(level.getBlockState(pos)) || form != Form.LEDGE && wet(level.getBlockState(pos.below()));
    }

    // --- what they are made of ---

    /** The slab for a lip: of its bed where that is rock, or else of the rock the water falls down, or the nearest to it. */
    private static Block slab(ServerLevel level, BlockPos bed) {
        BlockState top = RockSlabs.before(level, bed);
        for (int down = 0; down < FACE; down++) {
            BlockState rock = RockSlabs.before(level, bed.below(down));
            Block slab = RockSlabs.slabOf(rock);
            if (slab == null) slab = near(rock);
            if (slab != null) return slab;
            if (!WatercourseFeature.holds(rock)) break;
        }
        return top.is(BlockTags.SAND) ? top.is(Blocks.RED_SAND) ? Blocks.RED_SANDSTONE_SLAB : Blocks.SANDSTONE_SLAB
                : bed.getY() < 0 ? Blocks.COBBLED_DEEPSLATE_SLAB : Blocks.STONE_SLAB;
    }

    /** Slabs for rocks that have none and get no dry ones either: under water their colour is near enough. */
    private static Block near(BlockState rock) {
        if (rock.is(BlockTags.ICE) || rock.is(Blocks.SNOW_BLOCK)) return Blocks.DIORITE_SLAB;
        if (rock.is(Blocks.PACKED_MUD) || rock.is(Blocks.TERRACOTTA) || rock.is(Blocks.DYED_TERRACOTTA.brown())) return Blocks.GRANITE_SLAB;
        if (rock.is(Blocks.DYED_TERRACOTTA.red())) return Blocks.RED_SANDSTONE_SLAB;
        if (rock.is(BlockTags.TERRACOTTA)) return Blocks.SMOOTH_SANDSTONE_SLAB;
        if (rock.is(Blocks.OBSIDIAN) || rock.is(Blocks.MAGMA_BLOCK)) return Blocks.BLACKSTONE_SLAB;
        if (rock.is(Blocks.AMETHYST_BLOCK) || rock.is(Blocks.BUDDING_AMETHYST)) return Blocks.SMOOTH_QUARTZ_SLAB;
        return rock.is(Blocks.SCULK) ? Blocks.COBBLED_DEEPSLATE_SLAB : null;
    }

    // --- counting them ---

    /** Counts the lips an audit finds, by kind of fall, how many of them are thin, and what is wrong with them. */
    static final class Tally {
        private static final class Kind {
            int lips;
            int thin;
            int missing;
            final int[] forms = new int[Form.values().length];
            final Map<String, Integer> plain = new TreeMap<>();
            final Map<String, Integer> thick = new TreeMap<>();
        }

        private final Map<String, Kind> kinds = new TreeMap<>();
        private final Map<String, Integer> slabs = new TreeMap<>();

        /** Looks at a block of the world; returns what is wrong with the lip there, or null. */
        String fault(ServerLevel level, BlockPos pos, String name) {
            Lip lip = lip(level, pos.immutable());
            if (lip == null) return null;
            Kind kind = kinds.computeIfAbsent(still(level, pos) ? name : name + ", ledges", key -> new Kind());
            kind.lips++;
            if (lip.form() == null) {
                kind.plain.merge(lip.why(), 1, Integer::sum);
                return null;
            }
            if (!made(level, pos.immutable(), lip.form())) {
                BlockState state = level.getBlockState(pos);
                String why = lip.form() == Form.BED || plain(state) ? null : state.is(BlockTags.ICE) ? "frozen" : "plants";
                // Water finds its last ways only once the land is finished, and a ledge it reaches then stays as it is.
                if (why == null && lip.form() == Form.LEDGE) why = "reached later";
                if (why == null && !wanted(level, pos.getX(), pos.getZ())) why = "not wanted";
                kind.plain.merge(why == null ? "missing" : why, 1, Integer::sum);
                if (why != null) return null;
                kind.missing++;
                return "no slab at the lip";
            }
            kind.thin++;
            kind.forms[lip.form().ordinal()]++;
            if (lip.why() != null) kind.thick.merge(lip.why(), 1, Integer::sum);
            BlockState slab = level.getBlockState(pos);
            if (!wet(slab)) slab = level.getBlockState(pos.below());
            slabs.merge(BuiltInRegistries.BLOCK.getKey(slab.getBlock()).getPath().replace("_slab", ""), 1, Integer::sum);
            return null;
        }

        String text() {
            int lips = 0, thin = 0, missing = 0;
            for (Kind kind : kinds.values()) {
                lips += kind.lips;
                thin += kind.thin;
                missing += kind.missing;
            }
            return String.format(Locale.ROOT, ", %d lips (%d thin, %d missing)", lips, thin, missing);
        }

        /** One line for each kind of fall. */
        java.util.List<String> lines() {
            java.util.List<String> lines = new java.util.ArrayList<>();
            kinds.forEach((name, kind) -> {
                StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "lips of %s: %d of %d thin, %.0f %%", name, kind.thin,
                        kind.lips, 100.0 * kind.thin / kind.lips));
                for (Form form : Form.values()) line.append(", ").append(kind.forms[form.ordinal()]).append(' ').append(form.name().toLowerCase(Locale.ROOT));
                if (!kind.thick.isEmpty()) line.append(" ").append(kind.thick);
                kind.plain.forEach((why, count) -> line.append("; ").append(count).append(' ').append(why));
                lines.add(line.toString());
            });
            if (!slabs.isEmpty()) lines.add("lip slabs: " + slabs);
            return lines;
        }
    }

    /** The kind of fall a column of a course belongs to, for the audit. */
    static String kind(WatercourseShape shape, WatercourseShape.Probe probe, int x, int z) {
        if (shape.circle != null) return "circle";
        if (probe.source()) {
            if (shape.great != null) return RingFalls.straight(shape.great) ? "ring" : "great horseshoe";
            if (shape.tiered != null) return "tiered";
            if (shape.spiral != null) return "spiral";
            if (shape.colossal != null) return "colossal";
            if (shape.keyhole != null) return "keyhole";
        }
        WatercourseShape.Step step = shape.ahead(probe.index(), x, z);
        String style = step == null ? "water without a step" : step.drop() == 1 ? "steps of one block" : step.style().name().toLowerCase(Locale.ROOT);
        String course = shape.cliff != null ? "cliff river" : shape.twin != null ? "twin" : shape.slide != null ? "slide"
                : shape.great != null ? "below a great horseshoe" : shape.course.cell().region() ? "river" : "brook";
        return course + ", " + style;
    }
}
