package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.SourceType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Development command {@code /wwf sources}: how much water stands at the source of every course around the player,
 * against the width of the stream that leaves it. It reads the courses' shapes alone, so no land has to be generated.
 */
final class SourceReport {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");
    /** Path points from the source whose water counts as the source's own; further on it is the stream's. */
    private static final int OWN = 12;
    /** How far around a source its water is followed. */
    private static final int REACH = 80;

    private SourceReport() {}

    /**
     * The water at one source.
     *
     * @param area  columns of still water at the source's level that belong to the source
     * @param width how wide the stream is where nothing widens it
     * @param deep  the depth of the deepest of those columns
     * @param low   the share of the shore, in percent, where the land lies lower than the water by more than a block
     * @param cut   how far the highest land beside the water stands above it
     */
    private record Water(WatercourseShape shape, int area, double width, int deep, int low, int cut) {
        /** How many times wider than the stream a round pool of this area would be. */
        double times() {
            return 2 * Math.sqrt(area / Math.PI) / width;
        }

        String kind() {
            return (shape.river ? "river " : "brook ") + lower(shape.course.source().type())
                    + (shape.source == null ? "" : " " + shape.source.form.name().toLowerCase(Locale.ROOT));
        }

        String line() {
            return String.format(Locale.ROOT, "%s at %d %d %d: %d blocks of water, %.1f wide stream, %.1f times, %d deep, "
                    + "%d%% low shore, %d high", kind(), (int) Math.floor(shape.xs[0]), shape.level[0],
                    (int) Math.floor(shape.zs[0]), area, width, times(), deep, low, cut);
        }
    }

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("sources")
                .executes(context -> report(context.getSource(), 4))
                .then(Commands.argument("cells", IntegerArgumentType.integer(1, 24))
                        .executes(context -> report(context.getSource(),
                                IntegerArgumentType.getInteger(context, "cells"))))
                .then(Commands.literal("falls").then(Commands.argument("cells", IntegerArgumentType.integer(1, 24))
                        .executes(context -> falls(context.getSource(),
                                IntegerArgumentType.getInteger(context, "cells")))));
    }

    /** How far from the middle of a lip the water above it is counted. */
    private static final int LIP_REACH = 32;

    /** The finished columns of the land around a course, chunk by chunk, as the chunks carve them. */
    private static final class Land {
        private final WatercoursePlanner planner;
        private final Map<Long, WatercourseFeature.Column[][]> chunks = new java.util.HashMap<>();

        Land(WatercoursePlanner planner) {
            this.planner = planner;
        }

        WatercourseFeature.Column at(int x, int z) {
            int cx = x >> 4;
            int cz = z >> 4;
            WatercourseFeature.Column[][] field = chunks.computeIfAbsent(WatercourseTerrain.key(cx, cz), key -> {
                var plan = WatercourseFeature.Plan.of(planner, planner.shapesTouching(cx * 16 - 1, cz * 16 - 1,
                        cx * 16 + 16, cz * 16 + 16), cx, cz);
                return plan == null ? new WatercourseFeature.Column[0][] : plan.field();
            });
            return field.length == 0 ? WatercourseFeature.Column.NONE : field[(x & 15) + 1][(z & 15) + 1];
        }

        /** Whether open still water stands at a height of a column, not closed by the rock of a fall. */
        boolean open(int x, int z, int level) {
            var column = at(x, z);
            return column.wet() && column.level() == level
                    && (column.face() == null || !column.face().covers(level));
        }
    }

    /** The still water joined to a column within a reach of a place, as keys. */
    private static Set<Long> joined(Land land, int x, int z, int level, double middleX, double middleZ, int reach) {
        Set<Long> seen = new HashSet<>();
        List<int[]> open = new ArrayList<>();
        if (!land.open(x, z, level)) return seen;
        open.add(new int[]{x, z});
        seen.add(WatercourseTerrain.key(x, z));
        while (!open.isEmpty()) {
            int[] at = open.remove(open.size() - 1);
            for (int[] side : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int nx = at[0] + side[0];
                int nz = at[1] + side[1];
                if (Math.hypot(nx - middleX, nz - middleZ) > reach || !land.open(nx, nz, level)) continue;
                if (seen.add(WatercourseTerrain.key(nx, nz))) open.add(new int[]{nx, nz});
            }
        }
        return seen;
    }

    /** How wide the widest open place of some water is. */
    private static int broad(Set<Long> water) {
        int layers = 0;
        Set<Long> left = water;
        while (!left.isEmpty()) {
            Set<Long> inner = new HashSet<>();
            for (long key : left) {
                int x = (int) (key >> 32);
                int z = (int) key;
                if (left.contains(WatercourseTerrain.key(x + 1, z)) && left.contains(WatercourseTerrain.key(x - 1, z))
                        && left.contains(WatercourseTerrain.key(x, z + 1)) && left.contains(WatercourseTerrain.key(x, z - 1))) {
                    inner.add(key);
                }
            }
            layers++;
            left = inner;
        }
        return Math.max(0, 2 * layers - 1);
    }

    /**
     * The water a course begins in and that above each of its falls, once lips, strays and reliefs are worked out.
     * Where the land is loaded the water really standing there is counted as well; -1 stands for land that isn't.
     */
    private static int falls(CommandSourceStack source, int rings) {
        var level = source.getLevel();
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        Cell center = WatercoursePlanner.cellAt(x, z);
        List<Cell> cells = new ArrayList<>();
        for (int dx = -rings; dx <= rings; dx++) {
            for (int dz = -rings; dz <= rings; dz++) cells.add(new Cell(center.x() + dx, center.z() + dz));
        }
        int reach = rings * WatercoursePlanner.CELL;
        Cell low = WatercoursePlanner.regionAt(x - reach, z - reach);
        Cell high = WatercoursePlanner.regionAt(x + reach, z + reach);
        for (int rx = low.x(); rx <= high.x(); rx++) {
            for (int rz = low.z(); rz <= high.z(); rz++) cells.add(new Cell(rx, rz, true));
        }
        record Found(WatercourseShape shape, Set<Long> begins, List<String> lines) {}
        List<Found> found = cells.parallelStream().map(planner::shape).flatMap(Optional::stream).map(shape -> {
            Land land = new Land(planner);
            int sx = (int) Math.floor(shape.xs[0]);
            int sz = (int) Math.floor(shape.zs[0]);
            Set<Long> begins = joined(land, sx, sz, shape.level[0], sx, sz, REACH);
            begins.removeIf(key -> {
                var probe = shape.nearest((int) (key >> 32), (int) (long) key);
                return probe == null || probe.index() >= OWN;
            });
            List<String> lines = new ArrayList<>();
            for (WatercourseShape.Step step : shape.steps) {
                Set<Long> above = new HashSet<>();
                double mx = step.alongX() ? step.line() : step.center();
                double mz = step.alongX() ? step.center() : step.line();
                // From every column of the upper water that lies beside the lower.
                int around = (int) Math.ceil(step.lip()) + 4 + step.radius();
                for (int px = (int) mx - around; px <= mx + around; px++) {
                    for (int pz = (int) mz - around; pz <= mz + around; pz++) {
                        if (above.contains(WatercourseTerrain.key(px, pz)) || !land.open(px, pz, step.above())) continue;
                        boolean lip = false;
                        for (int[] side : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                            var beside = land.at(px + side[0], pz + side[1]);
                            // The relief of a fall can put a block or two of rock between them.
                            var next = land.at(px + 2 * side[0], pz + 2 * side[1]);
                            lip |= beside.wet() && beside.level() == step.below()
                                    || next.wet() && next.level() == step.below();
                        }
                        if (lip) above.addAll(joined(land, px, pz, step.above(), mx, mz, LIP_REACH));
                    }
                }
                lines.add(String.format(Locale.ROOT, "Fall %s|%d|%d|%d|%d|%d|%d|%.1f|%s|%s|%d|%d", shape.river ? "river" : "brook",
                        (int) mx, step.above(), (int) mz, shape.steps.indexOf(step), step.index(), step.drop(), 2 * step.lip(),
                        step.style(), shape.theme[step.index()], above.size(), broad(above)));
            }
            return new Found(shape, begins, lines);
        }).toList();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (Found one : found) {
            WatercourseShape shape = one.shape();
            int placed = 0;
            for (long key : one.begins()) {
                pos.set((int) (key >> 32), shape.level[0], (int) key);
                var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (chunk == null) {
                    placed = -1;
                    break;
                }
                var state = chunk.getBlockState(pos);
                if (state.getFluidState().isSource() || state.is(net.minecraft.tags.BlockTags.ICE)) placed++;
            }
            Water water = measure(shape, planner.terrain());
            var first = shape.steps.isEmpty() ? null : shape.steps.getFirst();
            LOGGER.info(String.format(Locale.ROOT, "Begin %s|%s|%s|%d|%d|%d|%.1f|%d|%d|%d|%d|%d|%d|%d|%.1f|%s",
                    shape.river ? "river" : "brook", shape.course.source().type(),
                    shape.source == null ? "NONE" : shape.source.form.name(), (int) Math.floor(shape.xs[0]), shape.level[0],
                    (int) Math.floor(shape.zs[0]), water.width(), shape.source == null ? -1 : shape.source.area,
                    water.area(), one.begins().size(), placed, broad(one.begins()), first == null ? -1 : first.index(),
                    first == null ? 0 : first.drop(), first == null ? 0 : 2 * first.lip(), shape.theme[0]));
            one.lines().forEach(LOGGER::info);
        }
        reply(source, found.size() + " courses measured to the end");
        return found.size();
    }

    private static int report(CommandSourceStack source, int rings) {
        return report(WatercoursePlanner.of(source.getLevel()), (int) Math.floor(source.getPosition().x),
                (int) Math.floor(source.getPosition().z), rings, text -> reply(source, text));
    }

    static int report(WatercoursePlanner planner, int x, int z, int rings, java.util.function.Consumer<String> out) {
        Cell center = WatercoursePlanner.cellAt(x, z);
        List<Cell> cells = new ArrayList<>();
        for (int dx = -rings; dx <= rings; dx++) {
            for (int dz = -rings; dz <= rings; dz++) cells.add(new Cell(center.x() + dx, center.z() + dz));
        }
        int reach = rings * WatercoursePlanner.CELL;
        Cell low = WatercoursePlanner.regionAt(x - reach, z - reach);
        Cell high = WatercoursePlanner.regionAt(x + reach, z + reach);
        for (int rx = low.x(); rx <= high.x(); rx++) {
            for (int rz = low.z(); rz <= high.z(); rz++) cells.add(new Cell(rx, rz, true));
        }
        List<Water> found = cells.parallelStream().map(planner::shape).flatMap(Optional::stream)
                .map(shape -> measure(shape, planner.terrain()))
                .sorted(Comparator.comparingDouble(Water::times)).toList();
        Map<String, List<Water>> kinds = new TreeMap<>();
        for (Water water : found) kinds.computeIfAbsent(water.kind(), key -> new ArrayList<>()).add(water);
        kinds.forEach((kind, list) -> {
            List<Integer> areas = list.stream().map(Water::area).sorted().toList();
            out.accept(String.format(Locale.ROOT, "%s: %d, water %d / %d / %d blocks (least, middle, most), at least "
                    + "%.1f and mostly %.1f times the stream's width", kind, list.size(), areas.getFirst(),
                    areas.get(areas.size() / 2), areas.getLast(), list.getFirst().times(),
                    list.get(list.size() / 2).times()));
            out.accept("  least: " + list.getFirst().line());
        });
        if (LOG_PLACEMENTS) found.forEach(water -> LOGGER.info("Source {}", water.line()));
        out.accept(found.size() + " sources measured");
        return found.size();
    }

    private static Water measure(WatercourseShape shape, WatercourseTerrain terrain) {
        int level = shape.level[0];
        int sx = (int) Math.floor(shape.xs[0]);
        int sz = (int) Math.floor(shape.zs[0]);
        Set<Long> seen = new HashSet<>();
        Set<Long> shore = new HashSet<>();
        List<int[]> open = new ArrayList<>();
        open.add(new int[]{sx, sz});
        seen.add(WatercourseTerrain.key(sx, sz));
        int area = 0;
        int deep = 0;
        while (!open.isEmpty()) {
            int[] at = open.remove(open.size() - 1);
            WatercourseShape.Probe probe = shape.nearest(at[0], at[1]);
            if (probe == null) continue;
            WatercourseFeature.Column column = WatercourseFeature.classify(List.of(shape), terrain, at[0], at[1]);
            if (!column.wet() || column.level() != level) {
                if (column.kind() == WatercourseFeature.Kind.BANK && probe.index() < OWN) {
                    shore.add(WatercourseTerrain.key(at[0], at[1]));
                }
                continue;
            }
            if (probe.index() < OWN) {
                area++;
                if (column.kind() == WatercourseFeature.Kind.WATER) deep = Math.max(deep, level - column.bed());
            }
            for (int[] side : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int nx = at[0] + side[0];
                int nz = at[1] + side[1];
                if (Math.abs(nx - sx) > REACH || Math.abs(nz - sz) > REACH) continue;
                if (seen.add(WatercourseTerrain.key(nx, nz))) open.add(new int[]{nx, nz});
            }
        }
        int low = 0;
        int cut = 0;
        for (long key : shore) {
            int ground = terrain.floor((int) (key >> 32), (int) key);
            if (ground < level - 1) low++;
            cut = Math.max(cut, ground - level);
        }
        float width = Float.MAX_VALUE;
        // Steps and pools widen the stream here and there, and clefts narrow it.
        for (int i = Math.min(OWN, shape.count - 1); i < shape.count; i++) {
            if (!shape.slot[i]) width = Math.min(width, 2 * shape.half[i]);
        }
        return new Water(shape, area, width, deep, shore.isEmpty() ? 0 : 100 * low / shore.size(), cut);
    }

    private static String lower(SourceType type) {
        return type.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
