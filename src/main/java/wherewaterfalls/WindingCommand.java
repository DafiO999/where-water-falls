package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Development command {@code /wwf winding [radius]}: how much the courses around wind and how their widths vary. With
 * placements logged, it also writes every course's path to the log, for drawing maps.
 */
final class WindingCommand {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final boolean LOG_PATHS = Boolean.getBoolean("wherewaterfalls.logPlacements");
    /** How far a stretch may stray from the line between its ends and still look straight. */
    private static final double STRAIGHT = 1.5;

    private WindingCommand() {}

    static void register() {
        WaterfallPlatform.registerCommands(dispatcher -> dispatcher.register(Commands.literal("wwf")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("winding")
                        .executes(context -> winding(context.getSource(), 512))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 4096))
                                .executes(context -> winding(context.getSource(),
                                        IntegerArgumentType.getInteger(context, "radius")))))));
    }

    private static int winding(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        // Every cell a course within reach can start from, on several threads as this may be a lot of land.
        int cells = Math.ceilDiv(radius, WatercoursePlanner.CELL) + 2;
        var center = WatercoursePlanner.cellAt(x, z);
        java.util.stream.IntStream.range(0, (2 * cells + 1) * (2 * cells + 1)).parallel().forEach(i -> planner.shape(
                new Watercourse.Cell(center.x() + i % (2 * cells + 1) - cells, center.z() + i / (2 * cells + 1) - cells)));
        List<WatercourseShape> shapes = new ArrayList<>();
        for (Watercourse course : planner.near(x, z, radius)) planner.shape(course.cell()).ifPresent(shapes::add);
        for (boolean river : new boolean[]{false, true}) {
            int count = 0;
            double ratio = 0;
            double run = 0;
            double share = 0;
            double longest = 0;
            for (WatercourseShape shape : shapes) {
                if (shape.river != river) continue;
                double winds = shape.length() / direct(shape);
                int straight = straight(shape);
                count++;
                ratio += winds;
                run += straight;
                share += (double) straight / shape.length();
                longest = Math.max(longest, straight);
                var from = shape.course.source();
                var to = shape.course.outlet();
                reply(source, String.format(Locale.ROOT, "%s %d %d %d to %s %d %d %d: %d long, winds %.2f, straight for %d, "
                                + "%d steps, width %s%s", river ? "River" : "Brook", from.x(), from.y(), from.z(), to.type(), to.x(),
                        to.y(), to.z(), shape.length(), winds, straight, shape.steps.size(), widths(shape), pinched(shape)));
                if (LOG_PATHS) LOGGER.info("Path {}", path(shape));
            }
            if (count == 0) continue;
            reply(source, String.format(Locale.ROOT, "%d %s: length %.2f times the direct way, longest straight stretch "
                    + "%.0f on average (%.0f%% of the course), %.0f at most", count, river ? "rivers" : "brooks", ratio / count,
                    run / count, 100 * share / count, longest));
        }
        return shapes.size();
    }

    private static double direct(WatercourseShape shape) {
        int last = shape.length() - 1;
        return Math.max(1, Math.hypot(shape.xs[last] - shape.xs[0], shape.zs[last] - shape.zs[0]));
    }

    /** The longest stretch of a course that never strays far from the line between its ends. */
    private static int straight(WatercourseShape shape) {
        int best = 0;
        for (int from = 0; from + best < shape.length(); from++) {
            while (from + best + 1 < shape.length() && level(shape, from, from + best + 1)) best++;
        }
        return best;
    }

    private static boolean level(WatercourseShape shape, int from, int to) {
        double dx = shape.xs[to] - shape.xs[from];
        double dz = shape.zs[to] - shape.zs[from];
        double length = Math.max(1.0E-3, Math.hypot(dx, dz));
        for (int i = from + 1; i < to; i++) {
            double off = ((shape.xs[i] - shape.xs[from]) * dz - (shape.zs[i] - shape.zs[from]) * dx) / length;
            if (Math.abs(off) > STRAIGHT) return false;
        }
        return true;
    }

    /** The narrowest, middling and widest water of a course. */
    private static String widths(WatercourseShape shape) {
        float[] sorted = shape.half.clone();
        java.util.Arrays.sort(sorted);
        return String.format(Locale.ROOT, "%.1f to %.1f, mostly %.1f", 2 * sorted[0], 2 * sorted[sorted.length - 1],
                2 * sorted[sorted.length / 2]);
    }

    /** Where the water of two turns of a course runs together, if it does anywhere. */
    private static String pinched(WatercourseShape shape) {
        for (int i = 0; i < shape.length(); i++) {
            for (int j = i + 1; j < shape.length(); j++) {
                double wide = shape.half[i] + shape.half[j];
                double apart = Math.hypot(shape.xs[i] - shape.xs[j], shape.zs[i] - shape.zs[j]);
                if (apart < wide + 1 && j - i > 2.5 * (wide + 1)) {
                    return String.format(Locale.ROOT, ", PINCHED at %.0f %.0f", shape.xs[i], shape.zs[i]);
                }
            }
        }
        return "";
    }

    private static String path(WatercourseShape shape) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < shape.length(); i += 2) {
            text.append(String.format(Locale.ROOT, "%.1f,%.1f,%d,%.1f ", shape.xs[i], shape.zs[i], shape.level[i],
                    shape.half[i]));
        }
        return text.toString();
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
