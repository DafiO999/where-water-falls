package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import wherewaterfalls.Watercourse.Cell;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Development commands for {@link HotSprings}: {@code /wwf hotsprings <cells>} counts the courses around the player that
 * could have one and lists those that do, {@code halls} the same for halls underground, both from their plans alone, and {@code /wwf hotsprings look <radius>} looks at
 * the hot water that really stands in the loaded land.
 */
final class HotSpringCommand {
    private HotSpringCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("hotsprings")
                .then(Commands.argument("cells", IntegerArgumentType.integer(1, 40))
                        .executes(context -> count(context.getSource(), IntegerArgumentType.getInteger(context, "cells"))))
                .then(Commands.literal("halls").then(Commands.argument("cells", IntegerArgumentType.integer(0, 12))
                        .executes(context -> halls(context.getSource(), IntegerArgumentType.getInteger(context, "cells")))))
                .then(Commands.literal("look").then(Commands.argument("radius", IntegerArgumentType.integer(16, 256))
                        .executes(context -> look(context.getSource(), IntegerArgumentType.getInteger(context, "radius")))));
    }

    private record Found(boolean fits, WatercourseShape shape, HotSprings spring) {}

    private static int count(CommandSourceStack source, int rings) {
        WatercoursePlanner planner = WatercoursePlanner.of(source.getLevel());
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
        cells.parallelStream().forEach(planner::shape);
        long before = HotSprings.NANOS.sum();
        List<Found> all = cells.parallelStream().map(planner::shape).flatMap(Optional::stream)
                .map(shape -> new Found(HotSprings.fits(shape, planner.terrain()), shape, HotSprings.of(shape, planner.terrain())))
                .toList();
        long fits = all.stream().filter(Found::fits).count();
        List<Found> hot = all.stream().filter(found -> found.spring() != null).toList();
        Map<String, Integer> parts = new TreeMap<>();
        for (Found found : hot) for (HotSprings.Part part : found.spring().parts) parts.merge(part.name().toLowerCase(Locale.ROOT), 1, Integer::sum);
        for (Found found : hot) {
            double[] at = found.spring().place();
            int px = (int) Math.floor(at[0]);
            int pz = (int) Math.floor(at[2]);
            String biome = planner.terrain().biome(px, (int) at[1], pz).unwrapKey().map(key -> key.identifier().getPath()).orElse("?");
            reply(source, String.format(Locale.ROOT, "Spring %d %d %d %s %s: %s", px, (int) at[1], pz, biome,
                    found.shape().river ? "river" : "brook", found.spring().describe()));
        }
        long magma = hot.stream().map(Found::spring).filter(HotSprings::magma).count();
        reply(source, all.size() + " courses, " + fits + " in fitting land, " + hot.size() + " hot springs, " + magma
                + " with magma " + parts + ", planned in "
                + (HotSprings.NANOS.sum() - before) / 1_000_000 + " ms");
        return hot.size();
    }

    private static int halls(CommandSourceStack source, int rings) {
        UndergroundPlanner planner = UndergroundPlanner.of(source.getLevel());
        var terrain = WatercoursePlanner.of(source.getLevel()).terrain();
        int cellX = Math.floorDiv((int) Math.floor(source.getPosition().x), UndergroundPlanner.CELL);
        int cellZ = Math.floorDiv((int) Math.floor(source.getPosition().z), UndergroundPlanner.CELL);
        int side = 2 * rings + 1;
        List<UndergroundRiver> rivers = java.util.stream.IntStream.range(0, side * side).parallel()
                .mapToObj(i -> planner.cell(cellX - rings + i / side, cellZ - rings + i % side))
                .flatMap(Optional::stream).toList();
        int all = 0;
        int fits = 0;
        int hot = 0;
        for (UndergroundRiver river : rivers) {
            for (int i = 0; i < river.halls.size(); i++) {
                all++;
                if (HotSpringHalls.fits(river, i, terrain)) fits++;
                UndergroundRiver.Hall hall = river.halls.get(i);
                if (hall.theme() != UndergroundTheme.HOT_SPRING) continue;
                hot++;
                reply(source, String.format(Locale.ROOT, "Hall %d %d %d, %d wide, %d high: %s", (int) hall.x(), hall.pool(), (int) hall.z(),
                        (int) (hall.rim().radius() * 2), hall.top() - hall.pool(), HotSpringHalls.describe(river, hall)));
            }
        }
        reply(source, rivers.size() + " rivers, " + all + " halls, " + fits + " fitting, " + hot + " hot halls");
        return hot;
    }

    private static int look(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        BlockPos at = BlockPos.containing(source.getPosition());
        int water = 0;
        int magma = 0;
        int bubbles = 0;
        int frozen = 0;
        int snow = 0;
        int geysers = 0;
        int cold = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int cx = at.getX() - radius >> 4; cx <= at.getX() + radius >> 4; cx++) {
            for (int cz = at.getZ() - radius >> 4; cz <= at.getZ() + radius >> 4; cz++) {
                var chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                geysers += HotSpringEffects.geysers(chunk).size();
                for (long surface : HotSpringEffects.water(chunk)) {
                    water++;
                    pos.set(surface);
                    var state = level.getBlockState(pos);
                    if (state.is(net.minecraft.tags.BlockTags.ICE)) frozen++;
                    else if (!state.getFluidState().isSource()) cold++;
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            for (int dy = 0; dy <= 2; dy++) {
                                var near = level.getBlockState(pos.set(BlockPos.getX(surface) + dx, BlockPos.getY(surface) + dy,
                                        BlockPos.getZ(surface) + dz));
                                if (near.is(net.minecraft.tags.BlockTags.SNOW) && snow++ < 6) {
                                    reply(source, "snow at " + pos.toShortString() + ": " + near + " beside " + BlockPos.of(surface).toShortString());
                                }
                            }
                        }
                    }
                    pos.set(surface);
                    for (int k = 0; k < 8 && !level.getFluidState(pos.move(0, -1, 0)).isEmpty(); k++) {
                        if (level.getBlockState(pos).is(Blocks.BUBBLE_COLUMN)) bubbles++;
                    }
                    if (level.getBlockState(pos).is(Blocks.MAGMA_BLOCK)) magma++;
                }
            }
        }
        reply(source, "Hot water: " + water + " columns, " + cold + " gone, " + frozen + " frozen, " + snow + " snow beside them, "
                + magma + " over magma, " + bubbles + " bubbling, " + geysers + " geysers");
        return water;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(Objects.requireNonNull(text)), false);
    }
}
