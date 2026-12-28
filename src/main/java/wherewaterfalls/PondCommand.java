package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import wherewaterfalls.StillWater.Form;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Development command {@code /wwf ponds [radius]}: the still water along the courses around, with a place to look at each
 * from, and how many rivers and brooks have any.
 */
final class PondCommand {
    private PondCommand() {}

    static void register() {
        WaterfallPlatform.registerCommands(dispatcher -> dispatcher.register(Commands.literal("wwf")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("ponds")
                        .executes(context -> list(context.getSource(), 512))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 8192))
                                .executes(context -> list(context.getSource(),
                                        IntegerArgumentType.getInteger(context, "radius")))))));
    }

    private static int list(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        // Every cell a course within reach can start from, on several threads as this may be a lot of land.
        int cells = Math.ceilDiv(radius, WatercoursePlanner.CELL) + 2;
        var center = WatercoursePlanner.cellAt(x, z);
        java.util.stream.IntStream.range(0, (2 * cells + 1) * (2 * cells + 1)).parallel().forEach(i -> planner.shape(
                new Watercourse.Cell(center.x() + i % (2 * cells + 1) - cells, center.z() + i / (2 * cells + 1) - cells)));
        List<WatercourseShape> shapes = new ArrayList<>();
        planner.near(x, z, radius).parallelStream().forEach(course -> planner.shape(course.cell()).ifPresent(shape -> {
            RiverPonds.of(planner, shape);
            synchronized (shapes) {
                shapes.add(shape);
            }
        }));
        double millis = WatercoursePlanner.Stats.PONDS.millis();
        shapes.sort(Comparator.comparingLong(shape -> shape.course.cell().key()));
        int all = 0;
        for (boolean river : new boolean[]{true, false}) {
            Map<Form, Integer> counts = new EnumMap<>(Form.class);
            int with = 0;
            int courses = 0;
            int length = 0;
            for (WatercourseShape shape : shapes) {
                if (shape.river != river) continue;
                courses++;
                length += shape.length();
                List<StillWater> bodies = shape.ponds.known();
                if (!bodies.isEmpty()) with++;
                for (StillWater body : bodies) {
                    counts.merge(body.form, 1, Integer::sum);
                    all++;
                    reply(source, line(shape, body));
                }
            }
            StringBuilder text = new StringBuilder((river ? "Rivers: " : "Brooks: ") + courses + ", " + length + " blocks long, " + with + " with still water");
            counts.forEach((form, count) -> text.append(", ").append(count).append(' ').append(form.name().toLowerCase(Locale.ROOT)));
            reply(source, text.toString());
        }
        reply(source, String.format(Locale.ROOT, "Planned in %.0f ms on top of the courses", millis));
        return all;
    }

    static String line(WatercourseShape shape, StillWater body) {
        // From across the course, looking at the water.
        double dx = shape.xs[body.at] - body.middleX;
        double dz = shape.zs[body.at] - body.middleZ;
        double far = Math.max(0.1, Math.hypot(dx, dz));
        double back = Math.sqrt(body.area) * 0.6 + 16;
        double fromX = body.middleX + dx / far * back;
        double fromZ = body.middleZ + dz / far * back;
        double up = 9 + back * 0.55;
        double yaw = Math.toDegrees(Math.atan2(fromX - body.middleX, body.middleZ - fromZ));
        double pitch = Math.toDegrees(Math.atan2(up + 1, back));
        return String.format(Locale.ROOT, "%s of a %s, %d blocks, %s%s, by point %d: /tp @s %.1f %d %.1f %.0f %.0f",
                body.form.name().toLowerCase(Locale.ROOT), shape.river ? "river" : "brook", body.area,
                body.theme.name().toLowerCase(Locale.ROOT), body.extra.isEmpty() ? "" : ", " + body.extra, body.at, fromX,
                (int) (body.level + up), fromZ, yaw, pitch);
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
