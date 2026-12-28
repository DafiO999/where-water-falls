package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import wherewaterfalls.Watercourse.Cell;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/** The debug commands for the great lakes of {@link GreatSources}. */
final class SeaCommand {
    private SeaCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("seas").executes(context -> list(context.getSource(), 2048))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))));
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }

    /** The great lakes within a square around the player, nearest first, each with places to see it from. */
    private static int list(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        long start = System.nanoTime();
        // The land is searched for falls on several threads first.
        planner.search(x - radius - GreatSources.FURTHEST, z - radius - GreatSources.FURTHEST, x + radius + GreatSources.FURTHEST, z + radius + GreatSources.FURTHEST);
        List<GreatSources.Lake> found = planner.seas(x - radius, z - radius, x + radius, z + radius).stream().map(shape -> shape.sea)
                .sorted(Comparator.comparingDouble(sea -> Math.hypot(sea.fall.x() - x, sea.fall.z() - z))).toList();
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (GreatSources.Lake sea : found) {
            reply(source, sea.describe());
            for (String view : sea.views()) reply(source, "  " + view);
            for (WatercourseShape river : planner.riversOf(sea)) {
                var from = river.course.source();
                reply(source, String.format(Locale.ROOT, "  river /tp @s %d %d %d, %d blocks long, down %d to %s with %d falls", from.x(), from.y() + 12, from.z(),
                        Math.round(river.course.length()), river.course.drop(), river.course.outlet().type().name().toLowerCase(Locale.ROOT), river.impacts.size()));
            }
        }
        reply(source, found.size() + " great lakes within " + radius + " blocks (" + millis + " ms)");
        return found.size();
    }

    static void cost(CommandSourceStack source) {
        var seas = WatercoursePlanner.Stats.SEAS;
        reply(source, String.format(Locale.ROOT, "Great lakes planned: %d in %.0f ms; %d brooks gave way, %d flow into one, %d run out of one; %d looked for rivers in %.0f ms",
                seas.count(), seas.millis(), WatercoursePlanner.Stats.SEAS_GIVEN.count(), WatercoursePlanner.Stats.SEAS_JOINED.count(),
                WatercoursePlanner.Stats.SEAS_LEFT.count(), WatercoursePlanner.Stats.SEA_RIVERS.count(), WatercoursePlanner.Stats.SEA_RIVERS.millis()));
    }

    /** Compares the great lakes over some cells between planners, for the check command. */
    static void compare(CommandSourceStack source, List<Cell> cells, WatercoursePlanner one, WatercoursePlanner two, WatercoursePlanner three,
                        List<String> differing) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (Cell cell : cells) {
            if (cell.region()) continue;
            minX = Math.min(minX, cell.x() * WatercoursePlanner.CELL);
            minZ = Math.min(minZ, cell.z() * WatercoursePlanner.CELL);
            maxX = Math.max(maxX, (cell.x() + 1) * WatercoursePlanner.CELL);
            maxZ = Math.max(maxZ, (cell.z() + 1) * WatercoursePlanner.CELL);
        }
        var keys = new TreeSet<Long>();
        int seas = 0;
        for (WatercoursePlanner planner : List.of(one, two, three)) {
            List<WatercourseShape> found = planner.seas(minX, minZ, maxX, maxZ);
            seas = found.size();
            for (WatercourseShape shape : found) keys.add(shape.sea.cell.key());
        }
        for (long key : keys) {
            Cell cell = new Cell((int) (key >> 32), (int) key);
            var a = one.shape(cell).map(shape -> shape.sea).orElse(null);
            if (!GreatSources.Lake.same(a, two.shape(cell).map(shape -> shape.sea).orElse(null))
                    || !GreatSources.Lake.same(a, three.shape(cell).map(shape -> shape.sea).orElse(null))) {
                differing.add("The great lake of cell " + (cell.x() - (1 << 24)) + ", " + cell.z() + " differs");
            }
            for (int i = 1; i <= GreatSources.RIVERS; i++) {
                Cell river = GreatSources.river(cell, i);
                if (!WatercourseCommand.sameShape(one.terrain(), one.shape(river), two.shape(river))
                        || !WatercourseCommand.sameShape(one.terrain(), one.shape(river), three.shape(river))) {
                    differing.add("River " + i + " out of the great lake of cell " + (cell.x() - (1 << 24)) + ", " + cell.z() + " differs");
                }
            }
        }
        if (seas > 0) reply(source, "Great lakes compared: " + seas);
    }
}
