package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Counts the places where land cuts a course in two, from the plan alone, so nothing has to be generated.
 * {@code /wwf cuts <radius>} looks at every course that starts in the square and names three kinds of places: where the
 * water of a course ends and starts again ({@code parted}), falls that hardly any of the water above comes to
 * ({@code choked}), and stretches close together with higher ground between them ({@code ridge}).
 * {@code /wwf cuts map <size>} writes the columns around a place to a file.
 */
final class WatercourseCuts {
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private WatercourseCuts() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("cuts")
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 8192))
                        .executes(context -> planned(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(Commands.literal("map").then(Commands.argument("size", IntegerArgumentType.integer(8, 256))
                        .executes(context -> map(context.getSource(), IntegerArgumentType.getInteger(context, "size")))));
    }

    /** The finished plan of a piece of land, chunk by chunk as it is asked for. */
    private static final class Land {
        private final WatercoursePlanner planner;
        private final WatercourseTerrain terrain;
        private final Long2ObjectOpenHashMap<Column[][]> chunks = new Long2ObjectOpenHashMap<>();

        Land(WatercoursePlanner planner) {
            this.planner = planner;
            terrain = planner.terrain();
        }

        Column at(int x, int z) {
            int cx = x >> 4;
            int cz = z >> 4;
            long key = WatercourseTerrain.key(cx, cz);
            Column[][] field = chunks.get(key);
            if (field == null) {
                int x0 = SectionPos.sectionToBlockCoord(cx);
                int z0 = SectionPos.sectionToBlockCoord(cz);
                var plan = WatercourseFeature.Plan.of(planner, planner.shapesTouching(x0 - 1, z0 - 1, x0 + 16, z0 + 16), cx, cz);
                field = plan == null ? new Column[0][] : plan.field();
                chunks.put(key, field);
            }
            return field.length == 0 ? Column.NONE : field[(x & 15) + 1][(z & 15) + 1];
        }

        /** Whether a column shows water, still or running over the rock of a fall. */
        boolean open(int x, int z) {
            Column column = at(x, z);
            if (!column.wet()) return false;
            FallRelief.Face face = column.face();
            if (face == null || !face.rock(column.level())) return true;
            for (int y = column.level() + 1; y <= face.top(); y++) if (face.flows(y)) return true;
            return false;
        }

        boolean roofed(int x, int z) {
            Column column = at(x, z);
            return column.kind() == Kind.WATER && column.foot() > column.level() && column.excess() > 0;
        }

        /** The highest block of a column once it is made. */
        int top(int x, int z) {
            Column column = at(x, z);
            int ground = terrain.floor(x, z);
            if (column.wet()) return roofed(x, z) ? WatercourseBanks.cover(column, ground) : column.level();
            if (column.kind() == Kind.NONE) return ground;
            int holds = Integer.MIN_VALUE;
            for (int[] side : SIDES) {
                Column beside = at(x + side[0], z + side[1]);
                if (beside.wet()) holds = Math.max(holds, beside.level());
            }
            int raised = Math.max(ground, Math.max(holds, WatercourseBanks.raise(column, ground)));
            return Math.max(holds, WatercourseBanks.cut(column, raised));
        }
    }

    private static int planned(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        WatercoursePlanner planner = WatercoursePlanner.of(source.getLevel());
        var low = WatercoursePlanner.cellAt(x - radius, z - radius);
        var high = WatercoursePlanner.cellAt(x + radius, z + radius);
        List<Watercourse.Cell> cells = new ArrayList<>();
        for (int cx = low.x(); cx <= high.x(); cx++) {
            for (int cz = low.z(); cz <= high.z(); cz++) cells.add(new Watercourse.Cell(cx, cz));
        }
        cells.addAll(WatercoursePlanner.regionsTouching(x - radius, z - radius, x + radius, z + radius));
        // Only courses that start within the square, so squares side by side count each course once.
        List<WatercourseShape> shapes = cells.parallelStream().map(planner::shape).flatMap(java.util.Optional::stream)
                .filter(shape -> Math.floor(shape.xs[0]) >= x - radius && Math.floor(shape.xs[0]) < x + radius
                        && Math.floor(shape.zs[0]) >= z - radius && Math.floor(shape.zs[0]) < z + radius).toList();
        List<List<String>> found = shapes.parallelStream().map(shape -> cuts(planner, shape)).toList();
        int count = 0;
        for (List<String> lines : found) {
            for (String line : lines) {
                if (line.startsWith("cut")) count++;
                source.sendSuccess(() -> ChatPlaces.of(source, line), false);
            }
        }
        int total = count;
        source.sendSuccess(() -> Component.literal("cuts: " + total + " on " + shapes.size() + " courses"), false);
        return count;
    }

    /** A place where a course goes on in water that isn't joined to the water before it. */
    private record Parting(int part, String line) {}

    private static List<String> cuts(WatercoursePlanner planner, WatercourseShape shape) {
        Land land = new Land(planner);
        List<String> lines = new ArrayList<>();
        var part = new Long2IntOpenHashMap();
        int parts = 0;
        IntArrayList sizes = new IntArrayList(new int[] {0});
        List<Parting> partings = new ArrayList<>();
        int last = 0;
        int lastAt = -1;
        int dry = 0;
        int roofed = 0;
        String name = String.format(Locale.ROOT, "%s %s %s", WatercourseShape.dominant(shape.theme),
                shape.source == null ? shape.great != null ? "GREAT" : "NONE" : shape.source.form, shape.river ? "river" : "brook");
        for (int i = 0; i < shape.count; i++) {
            int x = (int) Math.floor(shape.xs[i]);
            int z = (int) Math.floor(shape.zs[i]);
            if (land.roofed(x, z)) roofed++;
            if (!land.open(x, z)) {
                dry++;
                continue;
            }
            long key = WatercourseTerrain.key(x, z);
            int in = part.get(key);
            boolean fresh = in == 0;
            if (in == 0) {
                in = ++parts;
                sizes.add(flood(land, part, key, in, shape));
            }
            if (last != 0 && in != last) {
                // Back in water it was in before, so what lay between was only a few blocks beside the stream.
                if (!fresh) {
                    int back = in;
                    partings.removeIf(parting -> parting.part > back && sizes.getInt(parting.part) <= WatercourseStrays.FEW);
                } else {
                    partings.add(new Parting(in, String.format(Locale.ROOT, "cut parted %d %d %d to %d at point %d of %d (from %d) %s", x,
                            shape.level[lastAt], z, shape.level[i], i, shape.count, lastAt, name)));
                }
            }
            last = in;
            lastAt = i;
        }
        for (Parting parting : partings) lines.add(parting.line);
        for (Step step : shape.steps) {
            if (step.drop() < 2) continue;
            int pours = pours(land, step);
            int i = step.index();
            // How wide the water is a little way up the course, where nothing holds it back yet.
            double wide = 2 * (step.style() == WatercourseShape.Style.HORSESHOE ? step.radius() : step.lip());
            lines.add(String.format(Locale.ROOT, "%s %.2f %d %d %d to %d %s wide %.1f pours %d at %d of %d %s", pours <= 2 ? "cut choked" : "lip",
                    pours / wide, (int) Math.floor(shape.xs[i]), step.above(), (int) Math.floor(shape.zs[i]), step.below(), step.style(), wide,
                    pours, i, shape.count, name));
        }
        if (dry + roofed > 0) {
            lines.add(String.format(Locale.ROOT, "info %d %d %d: %d of %d points dry, %d roofed %s", (int) shape.xs[0], shape.level[0],
                    (int) shape.zs[0], dry, shape.count, roofed, name));
        }
        ridge(land, shape, lines, name);
        return lines;
    }

    private static int pours(Land land, Step step) {
        var area = WatercourseRelief.Area.of(step);
        int pours = 0;
        for (int x = area.x0(); x <= area.x1(); x++) {
            for (int z = area.z0(); z <= area.z1(); z++) {
                Column column = land.at(x, z);
                if (!column.wet() || column.level() != step.below()) continue;
                boolean fed = false;
                for (int[] side : SIDES) {
                    fed |= land.open(x + side[0], z + side[1]) && land.at(x + side[0], z + side[1]).level() == step.above();
                }
                if (fed) pours++;
            }
        }
        return pours;
    }

    /** Stretches of a course that lie close together with ground between them that hides one from the other. */
    private static void ridge(Land land, WatercourseShape shape, List<String> lines, String name) {
        int worst = 0;
        String text = null;
        for (int i = 0; i < shape.count; i += 2) {
            for (int j = i + 12; j < shape.count; j += 2) {
                if (shape.level[i] - shape.level[j] < 2) continue;
                double away = Math.hypot(shape.xs[i] - shape.xs[j], shape.zs[i] - shape.zs[j]);
                if (away > 30 || j - i < 2.2 * away) continue;
                int bank = 0;
                int high = Integer.MIN_VALUE;
                for (double t = 0; t <= away; t++) {
                    int x = (int) Math.floor(shape.xs[i] + (shape.xs[j] - shape.xs[i]) * t / away);
                    int z = (int) Math.floor(shape.zs[i] + (shape.zs[j] - shape.zs[i]) * t / away);
                    if (land.at(x, z).wet()) continue;
                    bank++;
                    high = Math.max(high, land.top(x, z));
                }
                int over = high - shape.level[i];
                if (bank == 0 || bank > 14 || over < 1) continue;
                if (over * 10 + 20 - bank <= worst) continue;
                worst = over * 10 + 20 - bank;
                text = String.format(Locale.ROOT, "cut ridge %d %d %d and %d %d %d: %d wide, %d over, points %d %d of %d %s", (int) shape.xs[i],
                        shape.level[i], (int) shape.zs[i], (int) shape.xs[j], shape.level[j], (int) shape.zs[j], bank, over, i, j, shape.count, name);
            }
        }
        if (text != null) lines.add(text);
    }

    /** Marks all the water joined to a column and tells how many columns that is. */
    private static int flood(Land land, Long2IntOpenHashMap part, long start, int number, WatercourseShape shape) {
        LongArrayList waiting = new LongArrayList();
        waiting.add(start);
        part.put(start, number);
        int count = 1;
        while (!waiting.isEmpty()) {
            long at = waiting.removeLong(waiting.size() - 1);
            for (int[] side : SIDES) {
                int x = (int) (at >> 32) + side[0];
                int z = (int) at + side[1];
                if (x < shape.minX || x > shape.maxX || z < shape.minZ || z > shape.maxZ) continue;
                long next = WatercourseTerrain.key(x, z);
                if (part.containsKey(next) || !land.open(x, z)) continue;
                part.put(next, number);
                waiting.add(next);
                count++;
            }
        }
        return count;
    }

    /** Writes the plan around a place to a file: what each column is, its water level and its highest block. */
    private static int map(CommandSourceStack source, int size) {
        int x0 = (int) Math.floor(source.getPosition().x) - size / 2;
        int z0 = (int) Math.floor(source.getPosition().z) - size / 2;
        Land land = new Land(WatercoursePlanner.of(source.getLevel()));
        StringBuilder text = new StringBuilder(x0 + " " + z0 + " " + size + "\n");
        for (int z = z0; z < z0 + size; z++) {
            for (int x = x0; x < x0 + size; x++) {
                Column column = land.at(x, z);
                char kind = switch (column.kind()) {
                    case NONE -> '.';
                    case BANK -> 'b';
                    case OUTLET -> 'o';
                    case WATER -> land.roofed(x, z) ? 'c' : land.open(x, z) ? 'w' : 'r';
                };
                text.append(kind).append(column.level()).append(',').append(land.top(x, z)).append(',')
                        .append(land.terrain.floor(x, z)).append(' ');
            }
            text.append('\n');
        }
        Path file = Path.of("cuts-" + (x0 + size / 2) + "_" + (z0 + size / 2) + ".txt");
        try {
            Files.writeString(file, text);
        } catch (IOException e) {
            source.sendFailure(Component.literal(e.toString()));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("wrote " + file.toAbsolutePath()), false);
        return 1;
    }
}
