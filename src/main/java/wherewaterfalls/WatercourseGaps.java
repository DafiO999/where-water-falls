package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.PriorityQueue;

/**
 * Counts two kinds of empty space at watercourses that look like mistakes: pits, dry ground that lies below the water
 * beside it with a rim all around, and flat walls of rock behind falling water.
 *
 * <p>{@code /wwf gaps [radius]} looks at the blocks of the loaded world, {@code /wwf gaps planned <radius>} works out the
 * same from the plans alone, for land nobody has generated yet.
 */
final class WatercourseGaps {
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int EXAMPLES = 12;
    /** How far from a pit water still counts as beside it: over a rim of a block or two. */
    private static final int BESIDE = 3;
    /** The least a fall drops for its wall to be looked at. */
    private static final int HIGH = 6;

    private WatercourseGaps() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("gaps")
                .executes(context -> look(context.getSource(), 96, false))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 256))
                        .executes(context -> look(context.getSource(), IntegerArgumentType.getInteger(context, "radius"), false)))
                .then(Commands.literal("planned")
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 1024))
                                .executes(context -> look(context.getSource(),
                                        IntegerArgumentType.getInteger(context, "radius"), true))));
    }

    /** The columns of a piece of land, as they stand in the world or as the plans make them. */
    private static final class Land {
        final int x0;
        final int z0;
        final int width;
        final int length;
        /** The highest block of ground or still water, and the surface of the still water, or the lowest number. */
        final int[] top;
        final int[] water;
        final Column[] columns;

        Land(int x0, int z0, int x1, int z1) {
            this.x0 = x0;
            this.z0 = z0;
            width = x1 - x0 + 1;
            length = z1 - z0 + 1;
            top = new int[width * length];
            water = new int[width * length];
            columns = new Column[width * length];
            java.util.Arrays.fill(top, Integer.MIN_VALUE);
            java.util.Arrays.fill(water, Integer.MIN_VALUE);
        }

        int at(int x, int z) {
            return x < x0 || z < z0 || x >= x0 + width || z >= z0 + length ? -1 : (x - x0) * length + z - z0;
        }
    }

    private static int look(CommandSourceStack source, int radius, boolean planned) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        List<WatercourseShape> shapes = planner.shapesTouching(x - radius, z - radius, x + radius, z + radius);
        List<WatercourseShape> great = shapes.stream().filter(shape -> shape.great != null).toList();
        Land land = land(level, planner, planned, x - radius, z - radius, x + radius, z + radius);
        String how = planned ? "planned" : "built";

        List<String> found = new ArrayList<>();
        int[] pits = new int[5];
        pits(land, great, pits, found);
        reply(source, String.format(Locale.ROOT, "%s: %d courses, %d great falls among them, %d pits of %d columns, %d of them"
                + " two or more deep, deepest %d, %d pits at great falls", how, shapes.size(), great.size(), pits[0], pits[1], pits[2],
                pits[3], pits[4]), found);

        found.clear();
        int[] walls = new int[5];
        for (WatercourseShape shape : shapes) {
            for (WatercourseShape.Step step : shape.steps) {
                if (step.drop() < HIGH) continue;
                WatercourseRelief.Area area = WatercourseRelief.Area.of(step);
                walls(level, planned, land, area.x0() - 1, area.z0() - 1, area.x1() + 1, area.z1() + 1, step.above(),
                        step.below(), step.style() + (step.recess() > 0 ? " with a hollow" : ""), walls, found);
            }
        }
        for (WatercourseShape shape : great) {
            HorseshoeLakes.Lake lake = shape.great;
            walls(level, planned, land, lake.minX, lake.minZ, lake.maxX, lake.maxZ, lake.above, lake.below, "great horseshoe",
                    walls, found);
        }
        reply(source, String.format(Locale.ROOT, "%s: %d falls of %d and more, %.1f blocks of flat wall behind each at its largest,"
                + " %d with 20 or more, %d with 40 or more, largest %d", how, walls[0], HIGH, walls[1] / (double) Math.max(1, walls[0]),
                walls[2], walls[3], walls[4]), found);
        return pits[0];
    }

    /** Sends a summary and the largest of what was found, each of which starts with its size. */
    private static void reply(CommandSourceStack source, String text, List<String> found) {
        source.sendSuccess(() -> Component.literal(text), false);
        found.stream().sorted(Comparator.comparing((String line) -> Integer.parseInt(line.substring(0, line.indexOf(' ')))).reversed())
                .limit(EXAMPLES).toList().forEach(line -> source.sendSuccess(() -> Component.literal(line), false));
    }

    /** Reads an area. What isn't loaded, or no course touches, has no height. */
    private static Land land(ServerLevel level, WatercoursePlanner planner, boolean planned, int x0, int z0, int x1, int z1) {
        Land land = new Land(x0, z0, x1, z1);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        WatercourseTerrain terrain = planner.terrain();
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
                int bx = SectionPos.sectionToBlockCoord(cx);
                int bz = SectionPos.sectionToBlockCoord(cz);
                if (!planned && !level.getChunkSource().hasChunk(cx, cz)) continue;
                List<WatercourseShape> shapes = planner.shapesTouching(bx - 1, bz - 1, bx + 16, bz + 16);
                var plan = WatercourseFeature.Plan.of(planner, shapes, cx, cz);
                // Land no course touches is left out, since reading it is slow.
                if (planned && plan == null) continue;
                for (int x = Math.max(x0, bx); x <= Math.min(x1, bx + 15); x++) {
                    for (int z = Math.max(z0, bz); z <= Math.min(z1, bz + 15); z++) {
                        int c = land.at(x, z);
                        land.columns[c] = plan == null ? Column.NONE : plan.field()[x - bx + 1][z - bz + 1];
                        if (planned) plan(shapes, terrain, level.getSeed(), plan, land, c, x, z, bx, bz);
                        else read(level, land, c, pos.set(x, 0, z));
                    }
                }
            }
        }
        return land;
    }

    private static void read(ServerLevel level, Land land, int c, BlockPos.MutableBlockPos pos) {
        int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, pos.getX(), pos.getZ()) - 1;
        boolean falls = false;
        while (y > level.getMinY() && !stands(level.getBlockState(pos.setY(y)))) {
            falls |= level.getFluidState(pos).is(net.minecraft.tags.FluidTags.WATER);
            y--;
        }
        land.top[c] = y;
        // Rock in a fall or under it is no pit, however high the pool it falls from lies.
        Column column = land.columns[c];
        if (falls || column.kind() == Kind.WATER && y >= column.level()) land.water[c] = y;
        BlockState state = level.getBlockState(pos.setY(y));
        if (!state.getFluidState().isEmpty() || state.is(BlockTags.ICE)) land.water[c] = y;
    }

    /** Whether a block is ground or still water, rather than air, falling water or something growing. */
    private static boolean stands(BlockState state) {
        if (!state.getFluidState().isEmpty()) return state.getFluidState().isSourceOfType(Fluids.WATER);
        return state.is(BlockTags.ICE) || WatercourseFeature.holds(state) && !state.is(BlockTags.LOGS)
                && !WaterfallCanopy.foliage(state);
    }

    /** The highest water planned in a chunk. */
    private static int highest(WatercourseFeature.Plan plan) {
        int highest = Integer.MIN_VALUE;
        for (Column[] row : plan.field()) for (Column column : row) if (column.wet()) highest = Math.max(highest, column.level());
        return highest;
    }

    private static void plan(List<WatercourseShape> shapes, WatercourseTerrain terrain, long seed,
                             WatercourseFeature.Plan plan, Land land, int c, int x, int z, int bx, int bz) {
        Column column = land.columns[c];
        // The noise is worked out every four blocks and runs evenly in between, so ground that is high at all four
        // corners is high between them too, and only low ground has to be read block by block.
        int floor = Integer.MAX_VALUE;
        for (int corner = 0; corner < 4; corner++) {
            floor = Math.min(floor, terrain.floor((x & ~3) + 4 * (corner & 1), (z & ~3) + 4 * (corner >> 1)));
        }
        int highest = highest(plan);
        boolean low = column.kind() != Kind.WATER && (floor < highest || highest == Integer.MIN_VALUE);
        if (low) floor = terrain.floor(x, z);
        int surface = low ? terrain.surface(x, z) : floor;
        int held = Integer.MIN_VALUE;
        for (int[] side : SIDES) {
            List<int[]> ranges = new ArrayList<>();
            plan.field()[x - bx + 1 + side[0]][z - bz + 1 + side[1]].wetRanges(ranges);
            for (int[] range : ranges) held = Math.max(held, range[1]);
        }
        switch (column.kind()) {
            case WATER -> {
                int crest = column.face() == null ? FallRelief.DRY : column.face().crest();
                land.top[c] = Math.max(column.level(), crest);
                // Rock in a fall stands in its water, however high the pool it falls from lies.
                land.water[c] = column.level();
            }
            case BANK -> {
                int top = floor;
                if (surface <= floor) {
                    top = Math.max(top, WatercourseBanks.raise(column, top));
                    top = Math.max(top, WatercourseBanks.closed(shapes, terrain, column, x, z, top));
                    top = WatercourseBanks.cut(column, top);
                } else if (column.excess() > 3) {
                    land.water[c] = surface;
                    top = surface;
                }
                land.top[c] = Math.max(top, held);
                if (land.top[c] > surface) land.water[c] = Integer.MIN_VALUE;
            }
            // Water that is there already is only there where the land has some.
            default -> {
                land.top[c] = Math.max(surface, held);
                if (surface > floor && surface >= held) land.water[c] = surface;
            }
        }
    }

    /**
     * Finds the ground water would stand on if the land were flooded from its edges, and keeps what lies dry below water
     * close by.
     */
    private static void pits(Land land, List<WatercourseShape> great, int[] counts, List<String> found) {
        int size = land.top.length;
        int[] filled = new int[size];
        boolean[] done = new boolean[size];
        var next = new PriorityQueue<long[]>(Comparator.comparingLong(entry -> entry[0]));
        for (int c = 0; c < size; c++) {
            int i = c / land.length;
            int j = c % land.length;
            boolean edge = i == 0 || j == 0 || i == land.width - 1 || j == land.length - 1 || land.top[c] == Integer.MIN_VALUE;
            if (!edge) continue;
            filled[c] = land.top[c];
            done[c] = true;
            next.add(new long[]{filled[c], c});
        }
        while (!next.isEmpty()) {
            long[] entry = next.poll();
            int c = (int) entry[1];
            for (int[] side : SIDES) {
                int n = land.at(land.x0 + c / land.length + side[0], land.z0 + c % land.length + side[1]);
                if (n < 0 || done[n]) continue;
                done[n] = true;
                filled[n] = Math.max(land.top[n], filled[c]);
                next.add(new long[]{filled[n], n});
            }
        }
        boolean[] looked = new boolean[size];
        for (int start = 0; start < size; start++) {
            if (looked[start] || filled[start] <= land.top[start] || land.water[start] != Integer.MIN_VALUE) continue;
            IntArrayList group = new IntArrayList();
            group.add(start);
            looked[start] = true;
            int lowest = Integer.MAX_VALUE;
            int beside = Integer.MIN_VALUE;
            int[] bounds = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
            int[] kinds = new int[Kind.values().length];
            for (int g = 0; g < group.size(); g++) {
                int c = group.getInt(g);
                int x = land.x0 + c / land.length;
                int z = land.z0 + c % land.length;
                lowest = Math.min(lowest, land.top[c]);
                bounds = new int[]{Math.min(bounds[0], x), Math.min(bounds[1], z), Math.max(bounds[2], x), Math.max(bounds[3], z)};
                if (land.columns[c] != null) kinds[land.columns[c].kind().ordinal()]++;
                for (int dx = -BESIDE; dx <= BESIDE; dx++) {
                    for (int dz = -BESIDE; dz <= BESIDE; dz++) {
                        int n = land.at(x + dx, z + dz);
                        if (n < 0) continue;
                        if (land.columns[n] == null || !land.columns[n].wet()) continue;
                        beside = Math.max(beside, Math.min(land.water[n], filled[c]));
                    }
                }
                for (int[] side : SIDES) {
                    int n = land.at(x + side[0], z + side[1]);
                    if (n < 0 || looked[n] || filled[n] <= land.top[n] || land.water[n] != Integer.MIN_VALUE) continue;
                    looked[n] = true;
                    group.add(n);
                }
            }
            int x = land.x0 + group.getInt(0) / land.length;
            int z = land.z0 + group.getInt(0) % land.length;
            int deep = beside - lowest;
            if (beside == Integer.MIN_VALUE || deep <= 0) continue;
            boolean greatly = great.stream().anyMatch(shape -> shape.great.nearest(null, x, z) != null);
            counts[0]++;
            counts[1] += group.size();
            if (deep >= 2) counts[2]++;
            counts[3] = Math.max(counts[3], deep);
            if (greatly) counts[4]++;
            StringBuilder planned = new StringBuilder();
            for (Kind kind : Kind.values()) {
                if (kinds[kind.ordinal()] > 0) planned.append(' ').append(kinds[kind.ordinal()]).append(' ').append(kind);
            }
            found.add(String.format(Locale.ROOT, "%d columns, %d below the water beside them, from %d %d to %d %d, lowest %d, planned as%s%s",
                    group.size(), deep, bounds[0], bounds[1], bounds[2], bounds[3], lowest, planned,
                    greatly ? ", at a great fall" : ""));
        }
    }

    /** Finds the largest flat rectangle in the rock under the upper water of a fall that air lies in front of. */
    private static void walls(ServerLevel level, boolean planned, Land land, int x0, int z0, int x1, int z1, int above, int below,
                              String what, int[] counts, List<String> found) {
        if (land.at(x0, z0) < 0 || land.at(x1, z1) < 0) return;
        int tall = above - below - 1;
        int width = x1 - x0 + 1;
        int length = z1 - z0 + 1;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        boolean[] solid = new boolean[width * length * tall];
        boolean[] open = new boolean[width * length * tall];
        for (int at = 0; at < width * length; at++) {
            int x = x0 + at / length;
            int z = z0 + at % length;
            int c = land.at(x, z);
            // Falls at the edge of the loaded land are left out.
            if (!planned && land.columns[c] == null) return;
            for (int j = 0; j < tall; j++) {
                int y = below + 1 + j;
                if (land.columns[c] == null) {
                    solid[at * tall + j] = true;
                } else if (planned) {
                    solid[at * tall + j] = solid(land, c, x, y, z, level.getSeed());
                    open[at * tall + j] = !solid[at * tall + j] && !falls(land, c, y, above);
                } else {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    solid[at * tall + j] = WatercourseFeature.holds(state);
                    open[at * tall + j] = !solid[at * tall + j] && state.getFluidState().isEmpty();
                }
            }
        }
        int largest = 0;
        int[] where = null;
        for (int[] side : SIDES) {
            boolean alongX = side[0] == 0;
            for (int plane = 0; plane < (alongX ? length : width); plane++) {
                int wide = alongX ? width : length;
                int[] run = new int[wide];
                for (int j = 0; j < tall; j++) {
                    for (int k = 0; k < wide; k++) {
                        int i = alongX ? k : plane;
                        int m = alongX ? plane : k;
                        int c = i * length + m;
                        boolean in = i + side[0] >= 0 && i + side[0] < width && m + side[1] >= 0 && m + side[1] < length;
                        int n = in ? (i + side[0]) * length + m + side[1] : -1;
                        Column rock = land.columns[land.at(x0 + i, z0 + m)];
                        boolean face = in && rock != null && rock.kind() == Kind.WATER && rock.level() == above
                                && solid[c * tall + j] && open[n * tall + j];
                        run[k] = face ? run[k] + 1 : 0;
                    }
                    for (int k = 0; k < wide; k++) {
                        int least = Integer.MAX_VALUE;
                        for (int to = k; to < wide && run[to] > 0; to++) {
                            least = Math.min(least, run[to]);
                            // Two blocks side by side at least: a single column is flat whatever it stands in.
                            if (to == k || least * (to - k + 1) <= largest) continue;
                            largest = least * (to - k + 1);
                            where = new int[]{x0 + (alongX ? (k + to) / 2 : plane), below + 1 + j,
                                    z0 + (alongX ? plane : (k + to) / 2), to - k + 1, least};
                        }
                    }
                }
            }
        }
        counts[0]++;
        counts[1] += largest;
        if (largest >= 20) counts[2]++;
        if (largest >= 40) counts[3]++;
        counts[4] = Math.max(counts[4], largest);
        if (where != null) {
            found.add(String.format(Locale.ROOT, "%d blocks flat, %d wide and %d high, top at %d %d %d: %s, %d down", largest, where[3],
                    where[4], where[0], where[1], where[2], what.toLowerCase(Locale.ROOT), above - below));
        }
    }

    /** Whether the plans let water run through an open block below the upper water. */
    private static boolean falls(Land land, int c, int y, int above) {
        Column column = land.columns[c];
        if (column.kind() != Kind.WATER || column.recessed()) return false;
        if (column.face() != null && column.face().covers(y)) return column.face().flows(y);
        if (column.level() == above) return y > column.bed();
        for (int[] side : SIDES) {
            int n = land.at(land.x0 + c / land.length + side[0], land.z0 + c % land.length + side[1]);
            if (n >= 0 && land.columns[n] != null && land.columns[n].kind() == Kind.WATER && land.columns[n].level() == above) return true;
        }
        return false;
    }

    private static boolean solid(Land land, int c, int x, int y, int z, long seed) {
        Column column = land.columns[c];
        if (column.recessed()) {
            Column[] beside = new Column[SIDES.length];
            for (int i = 0; i < SIDES.length; i++) {
                int n = land.at(x + SIDES[i][0], z + SIDES[i][1]);
                beside[i] = n < 0 || land.columns[n] == null ? Column.NONE : land.columns[n];
            }
            if (WatercourseHollows.boss(column, beside, x, y, z, seed)) return true;
        }
        if (column.kind() != Kind.WATER) return y <= land.top[c];
        if (column.face() != null && column.face().covers(y)) return column.face().rock(y);
        return y <= column.bed() && !(column.recessed() && y > column.under() && y <= column.roof());
    }
}
