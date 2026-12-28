package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.IntStream;

/**
 * {@code /wwf frozen}: lists the rivers and brooks around the player that froze, compares the ice of those in loaded land
 * with what was planned, and checks that the same ones freeze in any order. {@code /wwf frozen halls} lists the frozen
 * falls in caves. The audits of rivers above and below ground cover the water of both.
 */
final class FrozenCommand {
    private FrozenCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("frozen")
                .executes(context -> list(context.getSource(), 768))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 8192))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(Commands.literal("halls").executes(context -> halls(context.getSource(), 3))
                        .then(Commands.argument("cells", IntegerArgumentType.integer(0, 16))
                                .executes(context -> halls(context.getSource(), IntegerArgumentType.getInteger(context, "cells")))))
                .then(Commands.literal("audit").executes(context -> audit(context.getSource(), 128))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 512))
                                .executes(context -> audit(context.getSource(), IntegerArgumentType.getInteger(context, "radius")))))
                .then(Commands.literal("check").executes(context -> check(context.getSource(), 1024))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 8192))
                                .executes(context -> check(context.getSource(), IntegerArgumentType.getInteger(context, "radius")))));
    }

    private static List<WatercourseShape> near(CommandSourceStack source, WatercoursePlanner planner, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        return planner.shapesTouching(x - radius, z - radius, x + radius, z + radius).stream().filter(shape -> shape.count > 0).toList();
    }

    private static String describe(WatercourseShape shape) {
        var highest = shape.steps.stream().max(Comparator.comparingInt(step -> step.above() - step.below())).orElseThrow();
        int at = Math.min(highest.index(), shape.count - 1);
        return String.format(Locale.ROOT, "frozen %s at %.0f %d %.0f: %d blocks long, highest fall %d, %s", shape.river ? "river" : "brook", shape.xs[at],
                highest.below(), shape.zs[at], shape.course.length(), highest.above() - highest.below(), shape.describe());
    }

    private static int list(CommandSourceStack source, int radius) {
        long start = System.nanoTime();
        WatercoursePlanner planner = WatercoursePlanner.of(source.getLevel());
        double x = source.getPosition().x;
        double z = source.getPosition().z;
        Map<String, Integer> why = new TreeMap<>();
        List<WatercourseShape> found = new ArrayList<>();
        int snowy = 0;
        for (WatercourseShape shape : near(source, planner, radius)) {
            String refusal = FrozenRivers.refusal(planner, shape);
            why.merge(refusal == null ? "could freeze" : refusal, 1, Integer::sum);
            if (shape.theme[0] == WatercourseTheme.GLACIER) snowy++;
            if (FrozenRivers.froze(planner, shape)) found.add(shape);
        }
        found.sort(Comparator.comparingDouble(shape -> Math.hypot(shape.xs[shape.count / 2] - x, shape.zs[shape.count / 2] - z)));
        for (WatercourseShape shape : found.subList(0, Math.min(40, found.size()))) {
            reply(source, describe(shape));
            reply(source, "  /tp @s " + shape.view());
        }
        reply(source, found.size() + " frozen courses within " + radius + " blocks, " + snowy + " rise in the snow (" + (System.nanoTime() - start) / 1_000_000 + " ms)");
        reply(source, "All courses: " + why);
        return found.size();
    }

    /** The underground rivers of the cells around the player. */
    private static List<UndergroundRiver> rivers(CommandSourceStack source, int radius) {
        UndergroundPlanner planner = UndergroundPlanner.of(source.getLevel());
        int cellX = Math.floorDiv((int) Math.floor(source.getPosition().x), UndergroundPlanner.CELL);
        int cellZ = Math.floorDiv((int) Math.floor(source.getPosition().z), UndergroundPlanner.CELL);
        int side = 2 * radius + 1;
        return IntStream.range(0, side * side).parallel().mapToObj(i -> planner.cell(cellX - radius + i / side, cellZ - radius + i % side))
                .flatMap(Optional::stream).toList();
    }

    private static int halls(CommandSourceStack source, int radius) {
        double x = source.getPosition().x;
        double z = source.getPosition().z;
        int side = 2 * radius + 1;
        List<UndergroundRiver> rivers = rivers(source, radius);
        record Found(UndergroundRiver river, FrozenHalls.Frozen frozen, double away) {}
        List<Found> found = new ArrayList<>();
        int icy = 0;
        for (UndergroundRiver river : rivers) {
            icy += (int) river.halls.stream().filter(hall -> hall.theme() == UndergroundTheme.ICE).count();
            for (var frozen : river.frozen) {
                var hall = river.halls.get(frozen.hall());
                found.add(new Found(river, frozen, Math.hypot(hall.x() - x, hall.z() - z)));
            }
        }
        found.sort(Comparator.comparingDouble(Found::away));
        for (Found one : found.subList(0, Math.min(30, found.size()))) {
            reply(source, one.frozen.describe(one.river));
            for (int turn = -1; turn <= 1; turn++) reply(source, "  /tp @s " + FrozenHalls.view(one.river, one.frozen, turn));
        }
        reply(source, found.size() + " frozen halls among " + icy + " halls of ice, " + rivers.size() + " underground rivers in " + side * side + " cells");
        return found.size();
    }

    /** Compares each column of the frozen courses with its plan: no water but under thin ice, ice where water stood, icicles under the lips. */
    private static int audit(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        long seed = level.getSeed();
        int faults = 0;
        for (WatercourseShape shape : near(source, planner, radius)) {
            if (!FrozenRivers.froze(planner, shape)) continue;
            int ice = 0;
            int bare = 0;
            int wet = 0;
            int thin = 0;
            int melting = 0;
            int hanging = 0;
            int unloaded = 0;
            List<String> notes = new ArrayList<>();
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int cx = shape.minX >> 4; cx <= shape.maxX >> 4; cx++) {
                for (int cz = shape.minZ >> 4; cz <= shape.maxZ >> 4; cz++) {
                    if (!level.getChunkSource().hasChunk(cx, cz)) {
                        unloaded++;
                        continue;
                    }
                    var field = WatercourseFeature.loaded(level, new ChunkPos(cx, cz));
                    if (field == null) continue;
                    var frozen = FrozenRivers.among(planner, List.of(shape));
                    for (int c = 0; c < 256; c++) {
                        int x = (cx << 4) + (c >> 4);
                        int z = (cz << 4) + (c & 15);
                        var frost = FrozenRivers.frost(frozen, field, (c >> 4) + 1, (c & 15) + 1, x, z, seed);
                        if (frost == null) continue;
                        var column = frost.column();
                        boolean own = column.kind() == WatercourseFeature.Kind.WATER;
                        for (int y = own ? column.lowestWater() : column.level() + 1; y <= Math.max(frost.spill(), column.level()) + 2; y++) {
                            BlockState state = level.getBlockState(pos.set(x, y, z));
                            if (FrozenRivers.ice(state)) ice++;
                            else if (FrozenIce.isIcicle(state)) hanging++;
                            else if (state.is(Blocks.ICE)) melting++;
                            else if (state.getFluidState().is(FluidTags.WATER)) {
                                if (FrozenIce.isBrittle(level.getBlockState(pos.setY(y + 1)))) thin++;
                                else {
                                    wet++;
                                    notes.add("water at " + x + " " + y + " " + z + ": " + state);
                                }
                            } else if (own && !column.recessed() && column.face() == null && y <= column.level() && !WatercourseFeature.holds(state)) {
                                bare++;
                                notes.add("no ice at " + x + " " + y + " " + z + " but " + state);
                            }
                        }
                    }
                }
            }
            reply(source, describe(shape) + ": " + ice + " ice, " + hanging + " icicles, " + thin + " water under thin ice, " + wet + " open water, " + bare
                    + " without ice, " + melting + " could melt, " + unloaded + " chunks not loaded");
            notes.stream().limit(8).forEach(note -> reply(source, "  " + note));
            faults += wet + bare + melting;
        }
        for (UndergroundRiver river : rivers(source, 1)) {
            for (var frozen : river.frozen) {
                var hall = river.halls.get(frozen.hall());
                if (Math.hypot(hall.x() - source.getPosition().x, hall.z() - source.getPosition().z) > radius) continue;
                reply(source, frozen.describe(river) + ": " + FrozenHalls.compare(level, chunk -> level.getChunkSource().hasChunk((int) chunk, (int) (chunk >> 32)), river, frozen));
            }
        }
        reply(source, "Frozen audit done, " + faults + " faults");
        return faults;
    }

    private static int check(CommandSourceStack source, int radius) {
        List<Long> first = keys(near(source, WatercoursePlanner.detached(source.getLevel()), radius), WatercoursePlanner.detached(source.getLevel()), false);
        WatercoursePlanner other = WatercoursePlanner.detached(source.getLevel());
        List<Long> second = keys(near(source, other, radius), other, true);
        WatercoursePlanner shared = WatercoursePlanner.of(source.getLevel());
        List<Long> third = keys(near(source, shared, radius), shared, false);
        boolean same = first.equals(second) && first.equals(third);
        reply(source, "Frozen courses within " + radius + " blocks in order, shuffled and from the shared cache: " + first.size() + ", " + (same ? "all identical" : "they differ"));
        return same ? 1 : 0;
    }

    /** The keys of those that froze, sorted. */
    private static List<Long> keys(List<WatercourseShape> shapes, WatercoursePlanner planner, boolean shuffled) {
        List<WatercourseShape> order = new ArrayList<>(shapes);
        if (shuffled) Collections.shuffle(order);
        return (shuffled ? order.parallelStream() : order.stream()).filter(shape -> FrozenRivers.froze(planner, shape)).map(shape -> shape.course.cell().key())
                .sorted().toList();
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
