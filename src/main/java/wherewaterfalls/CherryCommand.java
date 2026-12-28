package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import wherewaterfalls.Watercourse.Cell;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** {@code /wwf cherry <cells>}: counts the brooks in the cherry groves around the player, and lists those with {@link CherryFalls}. */
final class CherryCommand {
    private CherryCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("cherry").then(Commands.argument("cells", IntegerArgumentType.integer(0, 60))
                .executes(context -> count(context.getSource(), IntegerArgumentType.getInteger(context, "cells"))));
    }

    /** A brook that runs through a grove for so many path points. */
    private record Found(WatercourseShape shape, int points, List<CherryFalls.Brook> brooks) {}

    private static int count(CommandSourceStack source, int rings) {
        WatercoursePlanner planner = WatercoursePlanner.of(source.getLevel());
        Cell center = WatercoursePlanner.cellAt((int) Math.floor(source.getPosition().x), (int) Math.floor(source.getPosition().z));
        List<Cell> cells = new ArrayList<>();
        for (int dx = -rings; dx <= rings; dx++) {
            for (int dz = -rings; dz <= rings; dz++) cells.add(new Cell(center.x() + dx, center.z() + dz));
        }
        long count = CherryFalls.STATS.count();
        double millis = CherryFalls.STATS.millis();
        List<Found> all = cells.parallelStream().map(cell -> {
            WatercourseShape shape = planner.shape(cell).orElse(null);
            if (shape == null) return null;
            List<CherryFalls.Brook> brooks = planner.cherries.of(cell);
            boolean[] grove = CherryFalls.grove(planner.terrain(), shape);
            int points = 0;
            for (int i = 0; grove != null && i < grove.length; i++) if (grove[i]) points++;
            return points == 0 ? null : new Found(shape, points, brooks);
        }).filter(java.util.Objects::nonNull).toList();
        Map<Integer, Integer> drops = new TreeMap<>();
        int stretches = 0;
        int pools = 0;
        for (Found found : all) {
            if (found.brooks.isEmpty()) {
                int at = 0;
                boolean[] grove = CherryFalls.grove(planner.terrain(), found.shape);
                while (!grove[at]) at++;
                reply(source, String.format(Locale.ROOT, "None at %.0f %d %.0f: %d points in the grove, %s", found.shape.xs[at], found.shape.level[at],
                        found.shape.zs[at], found.points, planner.cherries.why(found.shape)));
                continue;
            }
            for (CherryFalls.Brook brook : found.brooks) {
                int trees = CherryTrees.plan(planner, brook.now).size();
                for (CherryFalls.Lay lay : brook.lays) {
                    stretches++;
                    pools += lay.pools().size();
                    StringBuilder steps = new StringBuilder();
                    for (var step : lay.steps()) {
                        drops.merge(step.drop(), 1, Integer::sum);
                        steps.append(' ').append(step.drop());
                    }
                    WatercourseShape now = brook.now;
                    int middle = (lay.from() + lay.to()) / 2;
                    int foot = Math.min(now.count - 1, lay.to() - 1);
                    double dx = now.xs[middle] - now.xs[foot];
                    double dz = now.zs[middle] - now.zs[foot];
                    reply(source, String.format(Locale.ROOT, "Cherry falls at %.0f %d %.0f: %d long, %d pools, drops%s, %d trees; /tp @s %.1f %d %.1f %.0f 25", now.xs[middle],
                            now.level[middle], now.zs[middle], lay.to() - lay.from(), lay.pools().size(), steps, trees, now.xs[foot], now.level[foot] + 9, now.zs[foot],
                            Math.toDegrees(Math.atan2(-dx, dz))));
                }
            }
        }
        long with = all.stream().filter(found -> !found.brooks.isEmpty()).count();
        reply(source, String.format(Locale.ROOT, "%d cells, %d brooks in groves, %d of them long enough, %d with cherry falls in %d stretches, %d pools, drops %s; searched %d brooks in %.0f ms",
                cells.size(), all.size(), all.stream().filter(found -> found.points >= 34).count(), with, stretches, pools, drops,
                CherryFalls.STATS.count() - count, CherryFalls.STATS.millis() - millis));
        return (int) with;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
