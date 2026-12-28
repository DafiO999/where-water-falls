package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import wherewaterfalls.WeepingWalls.Wall;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /wwf weeping}: lists the weeping walls around the player, compares the water of those in loaded land with what was
 * planned, and checks that they come out the same in any order.
 */
final class WeepingCommand {
    private WeepingCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("weeping")
                .executes(context -> list(context.getSource(), 768))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(Commands.literal("audit").executes(context -> audit(context.getSource(), 128))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 512))
                                .executes(context -> audit(context.getSource(), IntegerArgumentType.getInteger(context, "radius")))))
                .then(Commands.literal("check").executes(context -> check(context.getSource(), 3))
                        .then(Commands.argument("squares", IntegerArgumentType.integer(0, 16))
                                .executes(context -> check(context.getSource(), IntegerArgumentType.getInteger(context, "squares")))));
    }

    private static List<Wall> near(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var walls = WeepingWalls.of(source.getLevel());
        List<int[]> squares = new ArrayList<>();
        for (int i = Math.floorDiv(x - radius, WeepingWalls.SQUARE); i <= Math.floorDiv(x + radius, WeepingWalls.SQUARE); i++) {
            for (int j = Math.floorDiv(z - radius, WeepingWalls.SQUARE); j <= Math.floorDiv(z + radius, WeepingWalls.SQUARE); j++) {
                squares.add(new int[]{i, j});
            }
        }
        return squares.parallelStream().map(square -> walls.at(square[0], square[1])).filter(java.util.Objects::nonNull)
                .filter(wall -> Math.abs(wall.centerX() - x) <= radius && Math.abs(wall.centerZ() - z) <= radius)
                .sorted(Comparator.comparingDouble(wall -> Math.hypot(wall.centerX() - x, wall.centerZ() - z))).toList();
    }

    private static int list(CommandSourceStack source, int radius) {
        long start = System.nanoTime();
        List<Wall> found = near(source, radius);
        long millis = (System.nanoTime() - start) / 1_000_000;
        var terrain = WatercoursePlanner.of(source.getLevel()).terrain();
        for (Wall wall : found) {
            reply(source, wall.describe());
            reply(source, "  /tp @s " + wall.view(terrain));
        }
        reply(source, found.size() + " weeping walls within " + radius + " blocks (" + millis + " ms)");
        reply(source, String.format(Locale.ROOT, "Squares searched for weeping walls: %d in %.0f ms, %d worked out in %.0f ms",
                WeepingWalls.SEARCHED.sum(), WeepingWalls.SEARCH_NANOS.sum() / 1e6, WeepingWalls.BUILT.sum(), WeepingWalls.BUILD_NANOS.sum() / 1e6));
        reply(source, WeepingWalls.READS.sum() + " columns read in " + WeepingWalls.READ_NANOS.sum() / 1000000 + " ms");
        return found.size();
    }

    /** The water in the land around each wall at the last audit. */
    private static final Map<Long, Map<Long, BlockState>> AUDITS = new ConcurrentHashMap<>();

    private static int audit(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int faults = 0;
        for (Wall wall : near(source, radius)) {
            Map<Long, BlockState> water = new HashMap<>();
            List<String> notes = new ArrayList<>();
            var lips = new LipSlabs.Tally();
            int missing = 0;
            int open = 0;
            int floating = 0;
            int stray = 0;
            int land = 0;
            int hanging = 0;
            BlockPos strayed = null;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int c = 0; c < wall.ground.length; c++) {
                if (wall.ground[c] == WeepingWalls.OUTSIDE) continue;
                int x = wall.x0 + c / wall.deep;
                int z = wall.z0 + c % wall.deep;
                if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) continue;
                for (int y = wall.lowest(); y <= wall.highest() + 1; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    var fluid = state.getFluidState();
                    byte kind = wall.water.get(Wall.key(c, y));
                    boolean ice = state.is(net.minecraft.tags.BlockTags.ICE);
                    if (kind != 0 && fluid.isEmpty() && !ice || kind == WeepingWalls.STILL && !ice && !fluid.isSource()
                            || (kind == WeepingWalls.SPILL || kind == WeepingWalls.FALLING) && fluid.isSource()) {
                        missing++;
                        StringBuilder column = new StringBuilder();
                        for (int k = y - 3; k <= y + 4; k++) {
                            column.append(wall.water.get(Wall.key(c, k))).append(k <= wall.ground[c] ? "r " : " ")
                                    .append(level.getBlockState(new BlockPos(x, k, z)).getBlock().getDescriptionId().replaceAll(".*\\.", "")).append(", ");
                        }
                        notes.addFirst("planned " + kind + " but " + state + " at " + x + " " + y + " " + z + ", from 3 below: " + column);
                    }
                    if (fluid.isEmpty()) continue;
                    water.put(pos.asLong(), state);
                    if (kind == WeepingWalls.FALLING) {
                        boolean clings = false;
                        for (Direction side : Direction.Plane.HORIZONTAL) {
                            // A thin edge took the place of rock.
                            BlockState next = LipSlabs.instead(level, pos.relative(side));
                            clings |= WatercourseFeature.holds(next) || next.getFluidState().isSource();
                        }
                        if (!clings) {
                            hanging++;
                            notes.addFirst("no rock beside " + x + " " + y + " " + z);
                        }
                    }
                    // The plan doesn't know every shore of the sea and of rivers at its level.
                    boolean known = fluid.isSource() && y < level.getSeaLevel() && !wall.changed(c);
                    if (kind == 0 && y > wall.ground[c] && !known) {
                        stray++;
                        strayed = pos.immutable();
                        notes.add("stray water at " + x + " " + y + " " + z + (fluid.isSource() ? " still" : " running"));
                    }
                    if (wall.wet[c]) {
                        String fault = lips.fault(level, pos, "weeping");
                        if (fault != null) notes.addFirst(fault + " " + x + " " + y + " " + z);
                    }
                    if (!LipSlabs.wet(state) && runs(level, pos.below())) {
                        floating++;
                        notes.add("nothing below " + x + " " + y + " " + z);
                    } else if (fluid.isSourceOfType(Fluids.WATER)) {
                        for (Direction side : Direction.Plane.HORIZONTAL) {
                            if (!runs(level, pos.relative(side))) continue;
                            // Springs and shores of the land that the wall leaves alone are none of its faults.
                            int n = wall.index(x + side.getStepX(), z + side.getStepZ());
                            if ((kind == 0 || kind == WeepingWalls.LAKE) && !wall.changed(c) && (n < 0 || !wall.changed(n))) {
                                land++;
                                notes.add("the land's own water open at " + x + " " + y + " " + z + " to " + side);
                                continue;
                            }
                            open++;
                            notes.addFirst("open side " + x + " " + y + " " + z + " kind " + kind + " to " + level.getBlockState(pos.relative(side)));
                            break;
                        }
                    }
                }
            }
            if (strayed != null) notes.addFirst("stray water comes from " + spring(level, wall, strayed));
            Map<Long, BlockState> before = AUDITS.put(wall.key, water);
            int changed = 0;
            if (before != null) {
                var places = new java.util.HashSet<>(before.keySet());
                places.addAll(water.keySet());
                for (long place : places) {
                    if (java.util.Objects.equals(before.get(place), water.get(place))) continue;
                    changed++;
                    notes.add("changed " + BlockPos.of(place).toShortString() + ": " + before.get(place) + " to " + water.get(place));
                }
            }
            reply(source, wall.describe() + ": " + water.size() + " water, " + missing + " missing, " + open + " open, " + floating
                    + " floating, " + hanging + " hanging, " + stray + " stray, " + land + " open in the land, " + (before == null ? "first audit" : changed + " changed"));
            lips.lines().forEach(line -> reply(source, "  " + line));
            notes.stream().limit(12).forEach(note -> reply(source, "  " + note));
            faults += missing + open + floating + changed;
        }
        reply(source, "Weeping audit done, " + faults + " faults");
        return faults;
    }

    /** The nearest still water other than the wall's own that running water is joined to, and what is around it. */
    private static String spring(ServerLevel level, Wall wall, BlockPos from) {
        List<BlockPos> queue = new ArrayList<>(List.of(from));
        var seen = new java.util.HashSet<>(queue);
        for (int i = 0; i < queue.size() && queue.size() < 5000; i++) {
            BlockPos at = queue.get(i);
            int c = wall.index(at.getX(), at.getZ());
            if (c >= 0 && wall.water.get(Wall.key(c, at.getY())) != 0) continue;
            if (level.getFluidState(at).isSource()) {
                StringBuilder around = new StringBuilder(at.toShortString());
                for (Direction side : Direction.values()) around.append(", ").append(side.getName()).append(' ').append(level.getBlockState(at.relative(side)));
                return around.toString();
            }
            for (Direction side : Direction.values()) {
                BlockPos next = at.relative(side);
                if (side != Direction.DOWN && !level.getFluidState(next).isEmpty() && seen.add(next)) queue.add(next);
            }
        }
        return "nowhere";
    }

    private static boolean runs(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.canBeReplaced(Fluids.WATER);
    }

    private static int check(CommandSourceStack source, int radius) {
        int x = Math.floorDiv((int) Math.floor(source.getPosition().x), WeepingWalls.SQUARE);
        int z = Math.floorDiv((int) Math.floor(source.getPosition().z), WeepingWalls.SQUARE);
        List<int[]> squares = new ArrayList<>();
        for (int i = -radius; i <= radius; i++) for (int j = -radius; j <= radius; j++) squares.add(new int[]{x + i, z + j});
        var ordered = WeepingWalls.detached(source.getLevel());
        Map<int[], Wall> first = new HashMap<>();
        long start = System.nanoTime();
        double search = WeepingWalls.SEARCH_NANOS.sum() / 1e6;
        double build = WeepingWalls.BUILD_NANOS.sum() / 1e6;
        for (int[] square : squares) first.put(square, ordered.at(square[0], square[1]));
        reply(source, String.format(Locale.ROOT, "In order: %.0f ms, search %.0f ms, building %.0f ms", (System.nanoTime() - start) / 1e6,
                WeepingWalls.SEARCH_NANOS.sum() / 1e6 - search, WeepingWalls.BUILD_NANOS.sum() / 1e6 - build));
        List<int[]> shuffled = new ArrayList<>(squares);
        Collections.shuffle(shuffled, new Random(System.nanoTime()));
        var parallel = WeepingWalls.detached(source.getLevel());
        shuffled.parallelStream().forEach(square -> parallel.at(square[0], square[1]));
        var shared = WeepingWalls.of(source.getLevel());
        int walls = 0;
        int differ = 0;
        for (int[] square : squares) {
            Wall wall = first.get(square);
            if (wall != null) walls++;
            if (!Wall.same(wall, parallel.at(square[0], square[1])) || !Wall.same(wall, shared.at(square[0], square[1]))) differ++;
        }
        reply(source, "Weeping walls of " + squares.size() + " squares in order, shuffled and from the shared cache: " + walls + " walls, "
                + (differ == 0 ? "all identical" : differ + " differ"));
        return differ == 0 ? 1 : 0;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
