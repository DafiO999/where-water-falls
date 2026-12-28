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
import java.util.Optional;

/** Development command {@code /wwf savanna [regions]}: the falls of savanna rivers around, and what each is made of. */
final class SavannaCommand {
    private SavannaCommand() {}

    static void register() {
        WaterfallPlatform.registerCommands(dispatcher -> dispatcher.register(Commands.literal("wwf")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("savanna")
                        .executes(context -> survey(context.getSource(), 1))
                        .then(Commands.argument("regions", IntegerArgumentType.integer(0, 8))
                                .executes(context -> survey(context.getSource(),
                                        IntegerArgumentType.getInteger(context, "regions")))))));
    }

    private static int survey(CommandSourceStack source, int rings) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        var center = WatercoursePlanner.regionAt(x, z);
        List<Watercourse.Cell> cells = new ArrayList<>();
        int brooks = WatercoursePlanner.REGION / WatercoursePlanner.CELL;
        for (int rx = center.x() - rings; rx <= center.x() + rings; rx++) {
            for (int rz = center.z() - rings; rz <= center.z() + rings; rz++) {
                cells.add(new Watercourse.Cell(rx, rz, true));
                for (int i = 0; i < brooks * brooks; i++) {
                    cells.add(new Watercourse.Cell(rx * brooks + i % brooks, rz * brooks + i / brooks));
                }
            }
        }
        long start = System.nanoTime();
        List<WatercourseShape> found = cells.parallelStream().map(planner::shape).flatMap(Optional::stream)
                .filter(shape -> java.util.Arrays.asList(shape.theme).contains(WatercourseTheme.SAVANNA)).toList();
        int[] rivers = new int[4];
        int[] streams = new int[4];
        for (WatercourseShape shape : found) {
            int[] counts = shape.river ? rivers : streams;
            counts[0]++;
            for (int k = 0; k < shape.steps.size(); k++) {
                WatercourseShape.Step step = shape.steps.get(k);
                if (shape.theme[step.index()] != WatercourseTheme.SAVANNA) continue;
                if (step.drop() >= 3) counts[1]++;
                if (step.drop() >= 7) counts[2]++;
                boolean chasm = step.style() == WatercourseShape.Style.CHASM;
                if (chasm) counts[3]++;
                if (!chasm && !shape.river) continue;
                int i = step.index();
                int before = i - (k > 0 ? shape.steps.get(k - 1).index() : 0);
                int after = (k + 1 < shape.steps.size() ? shape.steps.get(k + 1).index() : shape.count) - i;
                reply(source, String.format(Locale.ROOT, "%s %d %d %d: %s %d down, half %.1f lip %.1f, %d before, %d after; %s",
                        shape.river ? "river" : "brook", (int) shape.xs[i], step.above(), (int) shape.zs[i],
                        step.style().name().toLowerCase(Locale.ROOT), step.drop(), shape.half[Math.max(0, i - 50)],
                        step.lip(), before, after, chasm ? String.format(Locale.ROOT, "%.0f left %.0f right, %.1f wide, %d isles",
                                step.form().left(), step.form().right(), step.form().gap(), step.form().isles().size())
                                : land(planner.terrain(), shape, step)));
            }
        }
        for (int[] counts : new int[][]{rivers, streams}) {
            reply(source, String.format(Locale.ROOT, "%s through savanna: %d, their falls of 3 or more %d, of 7 or more %d, over chasms %d",
                    counts == rivers ? "rivers" : "brooks", counts[0], counts[1], counts[2], counts[3]));
        }
        int area = 2 * rings + 1;
        reply(source, area * area + " regions, " + (System.nanoTime() - start) / 1_000_000 + " ms");
        return rivers[3] + streams[3];
    }

    /** Ground heights against the water above, across the course: well above the lip, at it, and beyond a chasm. */
    private static String land(WatercourseTerrain terrain, WatercourseShape river, WatercourseShape.Step step) {
        StringBuilder text = new StringBuilder();
        int i = step.index();
        int a = Math.max(0, i - 8);
        int b = Math.min(river.count - 1, i + 8);
        double dx = river.xs[b] - river.xs[a];
        double dz = river.zs[b] - river.zs[a];
        double length = Math.max(1.0E-3, Math.hypot(dx, dz));
        for (int along : new int[]{-24, -8, 12, 24}) {
            text.append(along).append(':');
            for (int across = -30; across <= 30; across += 10) {
                double px = river.xs[i] + (dx * along - dz * across) / length;
                double pz = river.zs[i] + (dz * along + dx * across) / length;
                text.append(' ').append(terrain.floor((int) Math.floor(px), (int) Math.floor(pz)) - step.above());
            }
            text.append(" | ");
        }
        return text.toString();
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
