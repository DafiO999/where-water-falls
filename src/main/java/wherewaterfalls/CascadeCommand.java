package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.IntStream;

/**
 * Development command {@code /wwf cascades}: counts the steps of the courses and underground rivers around a place from
 * their plans alone, and follows the water of each from its source to find steps that rock closes.
 */
final class CascadeCommand {
    private static final int DRY = Integer.MIN_VALUE;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** Path points between two low steps that still look like one staircase. */
    private static final int STAIR = 12;
    /** A step needs water over this much of its width. */
    private static final double PROPER = 0.4;

    private CascadeCommand() {}

    /**
     * One step of a course.
     *
     * @param at     the path point below it
     * @param joined whether it is a further tier of the fall before it
     * @param width  how wide its water is meant to be
     */
    private record Step(int at, int x, int z, int above, int below, double width, boolean joined) {
        int drop() {
            return above - below;
        }
    }

    /** What was found on some courses. */
    private static final class Count {
        int courses;
        long length;
        int steps;
        final int[] heights = new int[6];
        int stairs;
        int tight;
        int shortest = Integer.MAX_VALUE;
        final List<Integer> gaps = new ArrayList<>();
        final List<String> blocked = new ArrayList<>();
        final List<String> narrow = new ArrayList<>();
        final List<String> worst = new ArrayList<>();

        void add(Count other) {
            courses += other.courses;
            length += other.length;
            steps += other.steps;
            for (int i = 0; i < heights.length; i++) heights[i] += other.heights[i];
            stairs += other.stairs;
            tight += other.tight;
            shortest = Math.min(shortest, other.shortest);
            gaps.addAll(other.gaps);
            blocked.addAll(other.blocked);
            narrow.addAll(other.narrow);
            worst.addAll(other.worst);
        }
    }

    static void register() {
        WaterfallPlatform.registerCommands(dispatcher -> dispatcher.register(Commands.literal("wwf")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("cascades").executes(context -> count(context.getSource(), 4))
                        .then(Commands.argument("cells", IntegerArgumentType.integer(0, 16)).executes(context ->
                                count(context.getSource(), IntegerArgumentType.getInteger(context, "cells")))))));
    }

    private static int count(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        long began = System.nanoTime();
        var under = UndergroundPlanner.detached(source.getLevel(), true);
        var planner = WatercoursePlanner.detached(source.getLevel());
        List<Watercourse.Cell> cells = new ArrayList<>();
        var middle = WatercoursePlanner.cellAt(x, z);
        for (int i = -radius; i <= radius; i++) {
            for (int j = -radius; j <= radius; j++) cells.add(new Watercourse.Cell(middle.x() + i, middle.z() + j));
        }
        int regions = Math.ceilDiv(radius, 8);
        var region = WatercoursePlanner.regionAt(x, z);
        for (int i = -regions; i <= regions; i++) {
            for (int j = -regions; j <= regions; j++) {
                cells.add(new Watercourse.Cell(region.x() + i, region.z() + j, true));
            }
        }
        List<WatercourseShape> shapes = cells.parallelStream().map(planner::shape).flatMap(java.util.Optional::stream)
                .toList();
        Count brooks = new Count();
        Count rivers = new Count();
        shapes.parallelStream().map(shape -> surface(planner, shape)).toList().forEach(brooks::add);
        // Rivers are counted among the rest and once more on their own.
        shapes.parallelStream().filter(shape -> shape.river).map(shape -> surface(planner, shape)).toList()
                .forEach(rivers::add);

        int reach = Math.ceilDiv(radius, 2);
        int cellX = Math.floorDiv(x, UndergroundPlanner.CELL);
        int cellZ = Math.floorDiv(z, UndergroundPlanner.CELL);
        int side = 2 * reach + 1;
        Count caves = new Count();
        IntStream.range(0, side * side).parallel()
                .mapToObj(i -> under.cell(cellX - reach + i / side, cellZ - reach + i % side))
                .flatMap(java.util.Optional::stream).map(river -> underground(under, river)).toList()
                .forEach(caves::add);
        report(source, "surface", brooks);
        report(source, "of these rivers", rivers);
        report(source, "underground", caves);
        reply(source, "cascades counted in " + (System.nanoTime() - began) / 1_000_000_000 + " s");
        return brooks.blocked.size() + caves.blocked.size();
    }

    private static void report(CommandSourceStack source, String name, Count count) {
        count.gaps.sort(null);
        int median = count.gaps.isEmpty() ? 0 : count.gaps.get(count.gaps.size() / 2);
        reply(source, String.format(Locale.ROOT, "%s: %d courses, %d long, %d steps, %.2f per 100 blocks; heights 1: %d, "
                        + "2: %d, 3: %d, 4: %d, 5 or more: %d; staircases %d, steps in them %d; gaps: shortest %d, median %d; "
                        + "blocked %d, narrow %d", name, count.courses, count.length, count.steps,
                100.0 * count.steps / Math.max(1, count.length), count.heights[1], count.heights[2], count.heights[3],
                count.heights[4], count.heights[5], count.stairs, count.tight,
                count.shortest == Integer.MAX_VALUE ? 0 : count.shortest, median, count.blocked.size(),
                count.narrow.size()));
        for (String note : count.blocked.subList(0, Math.min(40, count.blocked.size()))) reply(source, "blocked: " + note);
        for (String note : count.narrow.subList(0, Math.min(25, count.narrow.size()))) reply(source, "narrow: " + note);
        for (String note : count.worst.subList(0, Math.min(12, count.worst.size()))) reply(source, "staircase: " + note);
    }

    private static Count surface(WatercoursePlanner planner, WatercourseShape shape) {
        // The water of the course and of what it meets.
        Long2IntOpenHashMap water = new Long2IntOpenHashMap();
        water.defaultReturnValue(DRY);
        for (int cx = shape.minX >> 4; cx <= shape.maxX >> 4; cx++) {
            for (int cz = shape.minZ >> 4; cz <= shape.maxZ >> 4; cz++) {
                int x0 = SectionPos.sectionToBlockCoord(cx);
                int z0 = SectionPos.sectionToBlockCoord(cz);
                if (!shape.intersects(x0, z0, x0 + 15, z0 + 15)) continue;
                var plan = WatercourseFeature.Plan.of(planner, planner.shapesTouching(x0 - 1, z0 - 1, x0 + 16, z0 + 16),
                        cx, cz);
                if (plan == null) continue;
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        var column = plan.field()[dx + 1][dz + 1];
                        if (column.wet()) {
                            water.put(ChunkPos.pack(x0 + dx, z0 + dz), column.level());
                        }
                    }
                }
            }
        }
        List<Step> steps = new ArrayList<>();
        WatercourseShape.Step last = null;
        for (WatercourseShape.Step step : shape.steps) {
            boolean joined = last != null && step.style() == WatercourseShape.Style.FAN
                    && last.style() == WatercourseShape.Style.FAN && step.index() - last.index() <= 3;
            steps.add(new Step(step.index(), (int) Math.floor(shape.xs[step.index()]),
                    (int) Math.floor(shape.zs[step.index()]), step.above(), step.below(), 2 * step.lip(), joined));
            last = step;
        }
        Count count = new Count();
        count.courses = 1;
        count.length = shape.length();
        tally(count, steps);
        follow(count, steps, water, (int) Math.floor(shape.xs[0]), (int) Math.floor(shape.zs[0]), shape.level[0]);
        return count;
    }

    private static Count underground(UndergroundPlanner planner, UndergroundRiver river) {
        Long2IntOpenHashMap water = new Long2IntOpenHashMap();
        water.defaultReturnValue(DRY);
        for (int cx = river.minX >> 4; cx <= river.maxX >> 4; cx++) {
            for (int cz = river.minZ >> 4; cz <= river.maxZ >> 4; cz++) {
                var field = UndergroundFeature.field(planner, river, new ChunkPos(cx, cz), (a, b) -> null, new LongAdder());
                if (field == null) continue;
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        var column = field[dx + 1][dz + 1];
                        if (column == null || !column.wet()) continue;
                        water.put(ChunkPos.pack((cx << 4) + dx, (cz << 4) + dz), column.water());
                    }
                }
            }
        }
        Count count = new Count();
        count.courses = 1;
        var points = river.points;
        for (int s = 0; s < river.strands.size(); s++) {
            var strand = river.strands.get(s);
            List<Step> steps = new ArrayList<>();
            int before = -1;
            for (int i = strand.from(); i <= strand.to(); i++) {
                boolean end = i == strand.to();
                if (end && !strand.open()) break;
                int drop = points.drop[i];
                int below = end ? river.drops.get(drop).pool() : points.level[i + 1];
                if (below >= points.level[i]) continue;
                steps.add(new Step(i + 1 - strand.from(), (int) Math.floor(points.x[i]), (int) Math.floor(points.z[i]),
                        points.level[i], below, 2 * points.half[i], drop >= 0 && drop == before));
                before = drop;
            }
            // The steps of side streams fall straight into halls; only their being open counts.
            if (s == 0) {
                count.length = river.length();
                tally(count, steps);
            }
            follow(count, steps, water, (int) Math.floor(points.x[strand.from()]),
                    (int) Math.floor(points.z[strand.from()]), points.level[strand.from()]);
        }
        return count;
    }

    private static void tally(Count count, List<Step> steps) {
        Step last = null;
        int run = 0;
        for (int i = 0; i <= steps.size(); i++) {
            Step step = i < steps.size() ? steps.get(i) : null;
            boolean goes = step != null && step.drop() <= 2 && (run == 0 || step.at - last.at <= STAIR);
            if (!goes) {
                if (run >= 3) {
                    count.stairs++;
                    count.tight += run;
                    count.worst.add(run + " low steps down to " + last.x + " " + last.above + " " + last.z);
                }
                run = step != null && step.drop() <= 2 ? 1 : 0;
            } else {
                run++;
            }
            if (step == null) break;
            count.steps++;
            count.heights[Math.min(5, step.drop())]++;
            if (last != null && !step.joined) {
                count.shortest = Math.min(count.shortest, step.at - last.at);
                count.gaps.add(step.at - last.at);
            }
            last = step;
        }
    }

    /** Lets water run from a course's source over its planned columns, and notes the steps too little of it falls down. */
    private static void follow(Count count, List<Step> steps, Long2IntOpenHashMap water, int x, int z, int level) {
        LongOpenHashSet seen = new LongOpenHashSet();
        flood(seen, water, x, z, 6, level, Integer.MAX_VALUE);
        for (Step step : steps) {
            int poured = 0;
            boolean arrives = false;
            double near = step.width + 14;
            for (long at : seen) {
                if (water.get(at) >= step.above || Math.abs(ChunkPos.getX(at) - step.x) > near
                        || Math.abs(ChunkPos.getZ(at) - step.z) > near) {
                    continue;
                }
                // It may come down in a basin above the pool, as long as it runs on from there.
                arrives |= water.get(at) <= step.below;
                for (int[] side : SIDES) {
                    long from = ChunkPos.pack(ChunkPos.getX(at) + side[0], ChunkPos.getZ(at) + side[1]);
                    if (!seen.contains(from) || water.get(from) < step.above) continue;
                    poured++;
                    break;
                }
            }
            if (!arrives) poured = 0;
            if (poured >= step.width * PROPER) continue;
            (poured == 0 ? count.blocked : count.narrow).add(String.format(Locale.ROOT,
                    "%d %d %d, %d down, %d columns pour of %.0f", step.x, step.above, step.z, step.drop(), poured, step.width));
            // One closed step is one fault, however many steps follow it.
            if (poured == 0) flood(seen, water, step.x, step.z, 9, step.below, step.below);
        }
    }

    /** Adds the water between two levels near a place, and everything it runs on to. */
    private static void flood(LongOpenHashSet seen, Long2IntOpenHashMap water, int x, int z, int reach, int level,
                              int highest) {
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                long at = ChunkPos.pack(x + dx, z + dz);
                if (water.get(at) >= level && water.get(at) <= highest && seen.add(at)) queue.enqueue(at);
            }
        }
        while (!queue.isEmpty()) {
            long at = queue.dequeueLong();
            int own = water.get(at);
            for (int[] side : SIDES) {
                long to = ChunkPos.pack(ChunkPos.getX(at) + side[0], ChunkPos.getZ(at) + side[1]);
                int next = water.get(to);
                if (next != DRY && next <= own && seen.add(to)) queue.enqueue(to);
            }
        }
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(Objects.requireNonNull(text)), false);
    }
}
