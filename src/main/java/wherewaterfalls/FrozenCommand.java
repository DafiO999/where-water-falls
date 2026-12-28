package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import wherewaterfalls.FrozenFalls.Fall;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

/**
 * {@code /wwf frozen}: lists the frozen falls around the player, compares those in loaded land with what was planned, and
 * checks that they come out the same in any order. {@code /wwf frozen halls} lists those in caves, whose water the audit
 * and the check of underground rivers cover.
 */
final class FrozenCommand {
    private FrozenCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("frozen")
                .executes(context -> list(context.getSource(), 768))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(Commands.literal("halls").executes(context -> halls(context.getSource(), 3))
                        .then(Commands.argument("cells", IntegerArgumentType.integer(0, 16))
                                .executes(context -> halls(context.getSource(), IntegerArgumentType.getInteger(context, "cells")))))
                .then(Commands.literal("audit").executes(context -> audit(context.getSource(), 128))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 512))
                                .executes(context -> audit(context.getSource(), IntegerArgumentType.getInteger(context, "radius")))))
                .then(Commands.literal("check").executes(context -> check(context.getSource(), 3))
                        .then(Commands.argument("squares", IntegerArgumentType.integer(0, 16))
                                .executes(context -> check(context.getSource(), IntegerArgumentType.getInteger(context, "squares")))));
    }

    private static List<Fall> near(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var falls = FrozenFalls.of(source.getLevel());
        List<int[]> squares = new ArrayList<>();
        for (int i = Math.floorDiv(x - radius, FrozenFalls.SQUARE); i <= Math.floorDiv(x + radius, FrozenFalls.SQUARE); i++) {
            for (int j = Math.floorDiv(z - radius, FrozenFalls.SQUARE); j <= Math.floorDiv(z + radius, FrozenFalls.SQUARE); j++) {
                squares.add(new int[]{i, j});
            }
        }
        return squares.parallelStream().map(square -> falls.at(square[0], square[1])).filter(Objects::nonNull)
                .filter(fall -> Math.abs(fall.centerX() - x) <= radius && Math.abs(fall.centerZ() - z) <= radius)
                .sorted(Comparator.comparingDouble(fall -> Math.hypot(fall.centerX() - x, fall.centerZ() - z))).toList();
    }

    private static int list(CommandSourceStack source, int radius) {
        long start = System.nanoTime();
        List<Fall> found = near(source, radius);
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (Fall fall : found.subList(0, Math.min(40, found.size()))) {
            reply(source, fall.describe());
            reply(source, "  /tp @s " + fall.view(0.25, 1));
        }
        reply(source, found.size() + " frozen falls within " + radius + " blocks (" + millis + " ms)");
        reply(source, String.format(Locale.ROOT, "Squares searched for frozen falls: %d in %.0f ms", FrozenFalls.SEARCHED.sum(), FrozenFalls.NANOS.sum() / 1e6));
        reply(source, "Turned down: " + new java.util.TreeMap<>(FrozenFalls.TURNED_DOWN));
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

    /** The water and ice of each fall at the last audit. */
    private static final Map<Long, Map<Long, BlockState>> AUDITS = new ConcurrentHashMap<>();

    private static int audit(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int faults = 0;
        for (Fall fall : near(source, radius)) {
            Map<Long, BlockState> seen = new HashMap<>();
            List<String> notes = new ArrayList<>();
            int still = 0;
            int missing = 0;
            int bare = 0;
            int open = 0;
            int running = 0;
            int melting = 0;
            int unloaded = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int c = 0; c < fall.low.length; c++) {
                int x = fall.x0 + c / fall.deep;
                int z = fall.z0 + c % fall.deep;
                if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) {
                    unloaded++;
                    continue;
                }
                for (int y = fall.base - 8; y <= fall.top + 12; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    var fluid = state.getFluidState();
                    byte kind = fall.blocks.get(Fall.key(c, y));
                    boolean ice = state.is(Blocks.PACKED_ICE) || state.is(Blocks.BLUE_ICE) || FrozenIce.isBrittle(state) || FrozenIce.isIcicle(state);
                    if (ice || !fluid.isEmpty()) seen.put(pos.asLong(), state);
                    if (kind == FrozenFalls.WATER) {
                        still++;
                        if (!fluid.isSource()) {
                            missing++;
                            notes.add(0, "no water at " + x + " " + y + " " + z + " but " + state);
                        }
                    } else if (Fall.solid(kind) && kind != FrozenFalls.SOIL && !WatercourseFeature.holds(state)) {
                        bare++;
                        notes.add("planned " + kind + " but " + state + " at " + x + " " + y + " " + z);
                    }
                    // Ordinary ice melts beside light.
                    if (state.is(Blocks.ICE) && kind != 0) melting++;
                    if (fluid.isEmpty()) continue;
                    if (!fluid.isSource() && y > fall.base - 2) {
                        running++;
                        notes.add("water runs at " + x + " " + y + " " + z);
                    }
                    if (kind != FrozenFalls.WATER) continue;
                    boolean leaks = runs(level, pos.below()) || runs(level, pos.above());
                    for (Direction side : Direction.Plane.HORIZONTAL) leaks |= runs(level, pos.relative(side));
                    if (leaks) {
                        open++;
                        notes.add(0, "open water at " + x + " " + y + " " + z);
                    }
                }
            }
            int hanging = 0;
            for (FrozenFalls.Icicle icicle : fall.icicles) {
                BlockPos at = new BlockPos(fall.x0 + icicle.c() / fall.deep, icicle.y(), fall.z0 + icicle.c() % fall.deep);
                if (level.getChunkSource().hasChunk(at.getX() >> 4, at.getZ() >> 4) && FrozenIce.isIcicle(level.getBlockState(at))) hanging++;
            }
            Map<Long, BlockState> before = AUDITS.put(fall.key, seen);
            int changed = 0;
            if (before != null) {
                var places = new HashSet<>(before.keySet());
                places.addAll(seen.keySet());
                for (long place : places) {
                    if (Objects.equals(before.get(place), seen.get(place))) continue;
                    changed++;
                    notes.add("changed " + BlockPos.of(place).toShortString() + ": " + before.get(place) + " to " + seen.get(place));
                }
            }
            reply(source, fall.describe() + ": " + still + " water, " + missing + " missing, " + open + " open, " + running + " running, " + bare
                    + " without ice, " + melting + " could melt, " + hanging + " icicles hang, " + unloaded + " columns not loaded, "
                    + (before == null ? "first audit" : changed + " changed"));
            notes.stream().limit(10).forEach(note -> reply(source, "  " + note));
            faults += missing + open + running + changed + melting;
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

    private static boolean runs(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.canBeReplaced(Fluids.WATER);
    }

    private static int check(CommandSourceStack source, int radius) {
        int x = Math.floorDiv((int) Math.floor(source.getPosition().x), FrozenFalls.SQUARE);
        int z = Math.floorDiv((int) Math.floor(source.getPosition().z), FrozenFalls.SQUARE);
        List<int[]> squares = new ArrayList<>();
        for (int i = -radius; i <= radius; i++) for (int j = -radius; j <= radius; j++) squares.add(new int[]{x + i, z + j});
        var ordered = FrozenFalls.detached(source.getLevel());
        Map<int[], Fall> first = new HashMap<>();
        for (int[] square : squares) first.put(square, ordered.at(square[0], square[1]));
        List<int[]> shuffled = new ArrayList<>(squares);
        Collections.shuffle(shuffled, new Random(System.nanoTime()));
        var parallel = FrozenFalls.detached(source.getLevel());
        shuffled.parallelStream().forEach(square -> parallel.at(square[0], square[1]));
        var shared = FrozenFalls.of(source.getLevel());
        int falls = 0;
        int differ = 0;
        for (int[] square : squares) {
            Fall fall = first.get(square);
            if (fall != null) falls++;
            if (!Fall.same(fall, parallel.at(square[0], square[1])) || !Fall.same(fall, shared.at(square[0], square[1]))) differ++;
        }
        reply(source, "Frozen falls of " + squares.size() + " squares in order, shuffled and from the shared cache: " + falls + " falls, "
                + (differ == 0 ? "all identical" : differ + " differ"));
        return differ == 0 ? 1 : 0;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
