package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Counts two faults of watercourses that hold their water and still look wrong: rock or still water left standing
 * alone at a fall or thin between two sheets of it, and pools whose still water shows through their open side more
 * than a block deep.
 *
 * <p>{@code /wwf faults [radius]} looks at the blocks of the loaded world. {@code /wwf faults planned [radius]} works
 * out the same from the plans alone, so it covers many falls in land nobody has generated yet, and
 * {@code /wwf faults underground <cells>} does so for the underground rivers around the player.
 */
final class WatercourseFaults {
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** How far from the water's edge columns are looked at. */
    private static final double BESIDE = 3;
    /** The most columns that stand together and still count as a pillar. */
    private static final int PILLAR = 4;
    /**
     * How far still water stands above everything around it to count as a pillar, rock, whose fallen heaps are two
     * blocks high, and a post between two sheets of water above their pool.
     */
    private static final int STANDS = 2;
    private static final int ROCK_STANDS = 3;
    private static final int CORNER = 3;
    /** The most columns across a wall that counts as thin, and how far the ground falls away on both sides of it. */
    private static final int THIN = 4;
    private static final int WALL_STANDS = 6;
    private static final int EXAMPLES = 4;

    /**
     * One column at a watercourse.
     *
     * @param top   the highest block of ground or still water; falling water doesn't count
     * @param still whether that block is still water
     * @param wet   whether the course has water here, still or falling
     * @param bare  how many blocks of still water, one above the other, are open to a side
     */
    private record Cell(int top, boolean still, boolean wet, int bare) {}

    private WatercourseFaults() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("faults")
                .executes(context -> blocks(context.getSource(), 96))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 256))
                        .executes(context -> blocks(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(Commands.literal("underground")
                        .then(Commands.argument("cells", IntegerArgumentType.integer(0, 4))
                                .executes(context -> underground(context.getSource(),
                                        IntegerArgumentType.getInteger(context, "cells")))))
                .then(Commands.literal("planned")
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 4096))
                                .executes(context -> planned(context.getSource(),
                                        IntegerArgumentType.getInteger(context, "radius")))));
    }

    /** The faults in the loaded land. */
    private static int blocks(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        List<WatercourseShape> shapes = new ArrayList<>(WatercoursePlanner.of(level)
                .shapesTouching(x - radius, z - radius, x + radius, z + radius));
        for (WatercourseShape shape : WatercourseFeature.placed(level)) {
            if (shape.intersects(x - radius, z - radius, x + radius, z + radius)) shapes.add(shape);
        }
        var cells = new Long2ObjectOpenHashMap<Cell>();
        for (WatercourseShape shape : shapes) {
            int more = shape.ponds.known().isEmpty() ? 0 : RiverPonds.REACH;
            for (int cx = Math.max(shape.minX - more, x - radius); cx <= Math.min(shape.maxX + more, x + radius); cx++) {
                for (int cz = Math.max(shape.minZ - more, z - radius); cz <= Math.min(shape.maxZ + more, z + radius); cz++) {
                    WatercourseShape.Probe probe = shape.nearest(cx, cz);
                    boolean course = probe != null && !shape.kept(probe.index()) && probe.inside() <= BESIDE;
                    if (!course && !RiverPonds.holds(shape, cx, cz)) continue;
                    // The shaft of a sinkhole falls into a cave, whose floor is none of the course's.
                    if (shape.sinkAt(cx, cz) || !level.getChunkSource().hasChunk(cx >> 4, cz >> 4)) continue;
                    cells.computeIfAbsent(WatercourseTerrain.key(cx, cz), key -> cell(level, key));
                }
            }
        }
        return report(source, "built", falls(shapes, x, z, radius), cells);
    }

    private static Cell cell(ServerLevel level, long key) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x(key), 0, z(key));
        int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX(), pos.getZ()) - 1;
        boolean wet = false;
        while (y > level.getMinY()) {
            BlockState state = level.getBlockState(pos.setY(y));
            wet |= state.getFluidState().is(net.minecraft.tags.FluidTags.WATER);
            if (stands(state)) break;
            y--;
        }
        boolean still = level.getFluidState(pos.setY(y)).isSourceOfType(Fluids.WATER);
        int bare = 0;
        int run = 0;
        for (int at = y; still && level.getFluidState(pos.setY(at)).isSourceOfType(Fluids.WATER); at--) {
            boolean open = false;
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos beside = pos.relative(side);
                open |= level.getChunkSource().hasChunk(beside.getX() >> 4, beside.getZ() >> 4) && !stands(level.getBlockState(beside))
                        && !level.getBlockState(beside).isSolidRender();
            }
            run = open ? run + 1 : 0;
            bare = Math.max(bare, run);
        }
        return new Cell(y, still, wet, bare);
    }

    /** Whether a block is ground or still water, rather than air, falling water or something growing. */
    private static boolean stands(BlockState state) {
        if (!state.getFluidState().isEmpty()) return state.getFluidState().isSourceOfType(Fluids.WATER);
        return state.is(BlockTags.ICE) || WatercourseFeature.holds(state) && !state.is(BlockTags.LOGS)
                && !WaterfallCanopy.foliage(state);
    }

    /** The faults the plans would build, whether or not their land has been generated. */
    private static int planned(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        List<WatercourseShape> shapes = planner.shapesTouching(x - radius, z - radius, x + radius, z + radius);
        var chunks = new LongOpenHashSet();
        for (WatercourseShape shape : shapes) {
            for (int cx = shape.minX >> 4; cx <= shape.maxX >> 4; cx++) {
                for (int cz = shape.minZ >> 4; cz <= shape.maxZ >> 4; cz++) chunks.add(WatercourseTerrain.key(cx, cz));
            }
        }
        var cells = new Long2ObjectOpenHashMap<Cell>();
        for (long chunk : chunks) {
            int x0 = SectionPos.sectionToBlockCoord(x(chunk));
            int z0 = SectionPos.sectionToBlockCoord(z(chunk));
            var plan = WatercourseFeature.Plan.of(planner, planner.shapesTouching(x0 - 1, z0 - 1, x0 + 16, z0 + 16),
                    x(chunk), z(chunk));
            if (plan == null) continue;
            for (int fx = 1; fx <= 16; fx++) {
                for (int fz = 1; fz <= 16; fz++) {
                    Cell cell = cell(planner.terrain(), level.getSeed(), plan.field(), fx, fz, x0 + fx - 1, z0 + fz - 1);
                    if (cell != null) cells.put(WatercourseTerrain.key(x0 + fx - 1, z0 + fz - 1), cell);
                }
            }
        }
        // The courses that touch the area are looked at from end to end.
        return report(source, "planned", falls(shapes, x, z, Integer.MAX_VALUE), cells);
    }

    private static Cell cell(WatercourseTerrain terrain, long seed, WatercourseFeature.Column[][] field, int fx, int fz,
                             int x, int z) {
        WatercourseFeature.Column column = field[fx][fz];
        switch (column.kind()) {
            case WATER -> {
                int open = column.level();
                for (int[] side : SIDES) {
                    WatercourseFeature.Column beside = field[fx + side[0]][fz + side[1]];
                    if (beside.wet()) open = Math.min(open, beside.level());
                }
                return new Cell(column.level(), true, true, column.level() - Math.max(open, column.bed()));
            }
            case OUTLET -> {
                return new Cell(column.level(), true, true, 0);
            }
            case BANK -> {
                if (column.excess() > BESIDE) return null;
                int top = terrain.floor(x, z);
                top = Math.max(top, WatercourseBanks.raise(column, top));
                top = WatercourseBanks.cut(column, top);
                for (int[] side : SIDES) {
                    WatercourseFeature.Column beside = field[fx + side[0]][fz + side[1]];
                    if (beside.wet()) top = Math.max(top, beside.level());
                }
                return new Cell(top, false, false, 0);
            }
            default -> {
                return null;
            }
        }
    }

    /** The faults of the underground rivers in the cells around the player, from their plans. */
    private static int underground(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        UndergroundPlanner planner = UndergroundPlanner.of(level);
        int cellX = Math.floorDiv((int) Math.floor(source.getPosition().x), UndergroundPlanner.CELL);
        int cellZ = Math.floorDiv((int) Math.floor(source.getPosition().z), UndergroundPlanner.CELL);
        var cells = new Long2ObjectOpenHashMap<Cell>();
        int falls = 0;
        for (int i = cellX - radius; i <= cellX + radius; i++) {
            for (int j = cellZ - radius; j <= cellZ + radius; j++) {
                UndergroundRiver river = planner.cell(i, j).orElse(null);
                if (river == null) continue;
                falls += river.drops.size();
                for (int cx = river.minX >> 4; cx <= river.maxX >> 4; cx++) {
                    for (int cz = river.minZ >> 4; cz <= river.maxZ >> 4; cz++) {
                        var field = UndergroundFeature.loaded(level, new net.minecraft.world.level.ChunkPos(cx, cz));
                        if (field == null) continue;
                        for (int fx = 1; fx <= 16; fx++) {
                            for (int fz = 1; fz <= 16; fz++) {
                                cells.put(WatercourseTerrain.key((cx << 4) + fx - 1, (cz << 4) + fz - 1),
                                        cell(field, fx, fz));
                            }
                        }
                    }
                }
            }
        }
        return report(source, "underground", falls, cells);
    }

    /** Higher than any ground, for the rock around an underground river and the columns that carry its roof. */
    private static final int WALL = 10_000;

    private static Cell cell(UndergroundFeature.Column[][] field, int fx, int fz) {
        UndergroundFeature.Column column = field[fx][fz];
        if (column == null || column.solid()) return new Cell(WALL, false, false, 0);
        if (!column.wet()) return new Cell(column.floor(), false, false, 0);
        int open = column.water();
        for (int[] side : SIDES) {
            UndergroundFeature.Column beside = field[fx + side[0]][fz + side[1]];
            if (beside != null && beside.wet()) open = Math.min(open, beside.water());
        }
        return new Cell(column.water(), true, true, column.water() - Math.max(open, column.floor()));
    }

    /** The drops of two blocks or more in an area. */
    private static int falls(List<WatercourseShape> shapes, int x, int z, int radius) {
        int falls = 0;
        for (WatercourseShape shape : shapes) {
            for (WatercourseShape.Step step : shape.steps) {
                if (step.drop() >= 2 && Math.abs(shape.xs[step.index()] - x) <= radius
                        && Math.abs(shape.zs[step.index()] - z) <= radius) falls++;
            }
        }
        return falls;
    }

    private static int report(CommandSourceStack source, String what, int falls, Long2ObjectOpenHashMap<Cell> cells) {
        List<String> examples = new ArrayList<>();
        var seen = new LongOpenHashSet();
        int rock = 0;
        int water = 0;
        int posts = 0;
        int bare = 0;
        int deepest = 0;
        int thin = 0;
        for (var entry : cells.long2ObjectEntrySet()) {
            Cell cell = entry.getValue();
            long key = entry.getLongKey();
            if (cell.bare() > 1) {
                bare++;
                deepest = Math.max(deepest, cell.bare());
                note(examples, "open pool", key, cell);
            }
            if (thin(cells, key, cell)) {
                thin++;
                note(examples, "thin wall", key, cell);
            }
            if (post(cells, key, cell)) {
                posts++;
                note(examples, "post of rock", key, cell);
            } else if (!seen.contains(key) && alone(cells, key, cell, seen)) {
                if (cell.still()) water++;
                else rock++;
                note(examples, cell.still() ? "pillar with water" : "pillar of rock", key, cell);
            }
        }
        String text = String.format(Locale.ROOT, "%s: %d falls in %d sheets, %d pillars of rock, %d with still water, %d posts"
                + " between sheets, %d columns of thin wall, %d columns of open pool, deepest %d", what, falls,
                sheets(cells), rock, water, posts, thin, bare, deepest);
        source.sendSuccess(() -> Component.literal(text), false);
        examples.forEach(example -> source.sendSuccess(() -> Component.literal(example), false));
        return rock + water + posts + thin + bare;
    }

    /** Keeps the first few places of each kind of fault. */
    private static void note(List<String> examples, String what, long key, Cell cell) {
        if (examples.stream().filter(example -> example.startsWith(what)).count() >= EXAMPLES) return;
        examples.add(what + " at " + x(key) + " " + cell.top() + " " + z(key) + (cell.bare() > 1 ? ", " + cell.bare() + " deep" : ""));
    }

    /**
     * Whether a column belongs to a few that stand together above everything around them, with water on most sides.
     * Rock that leans on the wall behind a fall belongs to that wall and is never alone.
     */
    private static boolean alone(Long2ObjectOpenHashMap<Cell> cells, long key, Cell cell, LongOpenHashSet seen) {
        if (cell.top() == WALL) return false;
        LongArrayList group = new LongArrayList();
        group.add(key);
        int around = 0;
        int wet = 0;
        for (int i = 0; i < group.size(); i++) {
            for (int[] side : SIDES) {
                long next = WatercourseTerrain.key(x(group.getLong(i)) + side[0], z(group.getLong(i)) + side[1]);
                if (group.contains(next)) continue;
                Cell beside = cells.get(next);
                // Past the edge of what is looked at lies the land itself.
                if (beside == null) return false;
                if (beside.top() > cell.top() - (cell.still() ? STANDS : ROCK_STANDS)) {
                    if (group.size() == PILLAR) return false;
                    group.add(next);
                    continue;
                }
                around++;
                if (beside.wet()) wet++;
            }
        }
        if (2 * wet < around) return false;
        seen.addAll(group);
        return true;
    }

    /**
     * Whether a column is a post of rock between two sheets of falling water: one block thick with a drop on both
     * sides, or set into the corner of a lip with the pool above on two sides and a drop on the others.
     */
    private static boolean post(Long2ObjectOpenHashMap<Cell> cells, long key, Cell cell) {
        if (cell.still()) return false;
        int pool = 0;
        boolean[] drop = new boolean[SIDES.length];
        for (int i = 0; i < SIDES.length; i++) {
            Cell beside = cells.get(WatercourseTerrain.key(x(key) + SIDES[i][0], z(key) + SIDES[i][1]));
            if (beside == null) return false;
            if (beside.still() && Math.abs(beside.top() - cell.top()) <= 1) pool++;
            else if (beside.top() <= cell.top() - CORNER) drop[i] = falling(cells, x(key) + SIDES[i][0], z(key) + SIDES[i][1], beside);
        }
        boolean thin = drop[0] && drop[1] || drop[2] && drop[3];
        return pool >= 1 && thin || pool >= 2 && (drop[0] || drop[1]) && (drop[2] || drop[3]);
    }

    /** Whether a column belongs to a wall of a few blocks, of rock or water, with low ground or water on both sides. */
    private static boolean thin(Long2ObjectOpenHashMap<Cell> cells, long key, Cell cell) {
        if (cell.top() == WALL) return false;
        for (int axis = 0; axis < SIDES.length; axis += 2) {
            int[] low = new int[2];
            for (int way = 0; way < 2; way++) {
                int[] side = SIDES[axis + way];
                for (int far = 1; far <= THIN && low[way] == 0; far++) {
                    Cell beside = cells.get(WatercourseTerrain.key(x(key) + far * side[0], z(key) + far * side[1]));
                    if (beside == null) break;
                    if (beside.top() <= cell.top() - WALL_STANDS) low[way] = far;
                }
            }
            if (low[0] > 0 && low[1] > 0 && low[0] + low[1] - 1 <= THIN) return true;
        }
        return false;
    }

    /** Whether water falls into a column from a pool beside it. */
    private static boolean falling(Long2ObjectOpenHashMap<Cell> cells, int x, int z, Cell cell) {
        if (!cell.wet()) return false;
        for (int[] side : SIDES) {
            Cell beside = cells.get(WatercourseTerrain.key(x + side[0], z + side[1]));
            if (beside != null && beside.still() && beside.top() >= cell.top() + STANDS) return true;
        }
        return false;
    }

    /** How many separate sheets of falling water there are, counting those that touch at a corner as one. */
    private static int sheets(Long2ObjectOpenHashMap<Cell> cells) {
        var falling = new LongOpenHashSet();
        for (var entry : cells.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            if (falling(cells, x(key), z(key), entry.getValue())) falling.add(key);
        }
        int sheets = 0;
        LongArrayList next = new LongArrayList();
        while (!falling.isEmpty()) {
            sheets++;
            next.add(falling.iterator().nextLong());
            falling.remove(next.getLong(0));
            while (!next.isEmpty()) {
                long key = next.removeLong(next.size() - 1);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        long beside = WatercourseTerrain.key(x(key) + dx, z(key) + dz);
                        if (falling.remove(beside)) next.add(beside);
                    }
                }
            }
        }
        return sheets;
    }

    private static int x(long key) {
        return (int) (key >> 32);
    }

    private static int z(long key) {
        return (int) key;
    }
}
