package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /wwf wetland}: lists the falls in the swamps around the player, compares the water of those in loaded land with
 * what was planned and stirs it, and checks that they come out the same in any order.
 */
final class WetlandCommand {
    private WetlandCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("wetland")
                .executes(context -> list(context.getSource(), 1024))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 32768))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(Commands.literal("audit").executes(context -> audit(context.getSource(), 160))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 512))
                                .executes(context -> audit(context.getSource(), IntegerArgumentType.getInteger(context, "radius")))))
                .then(Commands.literal("check").executes(context -> check(context.getSource(), 1))
                        .then(Commands.argument("squares", IntegerArgumentType.integer(0, 16))
                                .executes(context -> check(context.getSource(), IntegerArgumentType.getInteger(context, "squares")))));
    }

    private static List<WetlandSteps> near(CommandSourceStack source, int radius) {
        double x = source.getPosition().x;
        double z = source.getPosition().z;
        var falls = WetlandFalls.of(source.getLevel());
        int size = WetlandFalls.SQUARE;
        List<int[]> squares = new ArrayList<>();
        for (int i = Math.floorDiv((int) x - radius, size); i <= Math.floorDiv((int) x + radius, size); i++) {
            for (int j = Math.floorDiv((int) z - radius, size); j <= Math.floorDiv((int) z + radius, size); j++) squares.add(new int[]{i, j});
        }
        return squares.parallelStream().map(square -> falls.at(square[0], square[1])).filter(Objects::nonNull)
                .filter(steps -> Math.abs(steps.site.x() - x) <= radius && Math.abs(steps.site.z() - z) <= radius)
                .sorted(Comparator.comparingDouble(steps -> Math.hypot(steps.site.x() - x, steps.site.z() - z))).toList();
    }

    private static int list(CommandSourceStack source, int radius) {
        long start = System.nanoTime();
        List<WetlandSteps> found = near(source, radius);
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (WetlandSteps steps : found) {
            reply(source, steps.describe());
            for (int which = 0; which < 5; which++) reply(source, "  /tp @s " + steps.view(which));
        }
        long mangroves = found.stream().filter(steps -> steps.kind == WetlandFalls.Kind.MANGROVE).count();
        reply(source, found.size() + " wetland falls within " + radius + " blocks, " + mangroves + " of them among mangroves (" + millis + " ms)");
        reply(source, String.format(Locale.ROOT, "Squares searched for wetland falls: %d, %d of them with swamp, in %.0f ms",
                WetlandFalls.SEARCHED.sum(), WetlandFalls.LOOKED.sum(), WetlandFalls.NANOS.sum() / 1e6));
        return found.size();
    }

    /** The water around each place at the last audit. */
    private static final Map<Long, Map<Long, BlockState>> AUDITS = new ConcurrentHashMap<>();

    private static int audit(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int faults = 0;
        for (WetlandSteps steps : near(source, radius)) {
            Map<Long, BlockState> seen = new HashMap<>();
            List<String> notes = new ArrayList<>();
            int missing = 0;
            int open = 0;
            int floating = 0;
            int stray = 0;
            int grown = 0;
            int unloaded = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int c = 0; c < steps.columns(); c++) {
                if (!steps.touched(c)) continue;
                int x = steps.x(c);
                int z = steps.z(c);
                if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) {
                    unloaded++;
                    continue;
                }
                for (int y = steps.sea - 5; y <= steps.top() + 14; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    var fluid = state.getFluidState();
                    if (steps.wet(c)) {
                        boolean still = y > steps.bed[c] && y <= steps.level[c];
                        boolean falls = y > steps.level[c] && y <= steps.spill[c];
                        if (still && !fluid.isSourceOfType(Fluids.WATER) || falls && (fluid.isEmpty() || fluid.isSource())) {
                            boolean solid = state.is(BlockTags.LOGS) || state.isSolidRender() && still;
                            if (solid) grown++;
                            else {
                                missing++;
                                notes.addFirst("planned " + (still ? "still" : "falling") + " but " + state + " at " + pos.toShortString());
                            }
                        }
                    }
                    if (fluid.isEmpty()) continue;
                    seen.put(pos.asLong(), state);
                    // Water that doesn't hold by itself shows at the next audit.
                    level.scheduleTick(pos.immutable(), fluid.getType(), 1);
                    boolean planned = steps.wet(c) ? y <= Math.max(steps.level[c], steps.spill[c]) : y <= steps.sea;
                    if (!planned && !state.is(Blocks.MANGROVE_ROOTS) && y > steps.ground(c)) {
                        stray++;
                        notes.add("stray water at " + pos.toShortString() + (fluid.isSource() ? " still" : " running"));
                    }
                    // Water in roots stays in them.
                    if (state.is(Blocks.MANGROVE_ROOTS)) continue;
                    if (runs(level, pos.below())) {
                        floating++;
                        notes.addFirst("nothing below " + pos.toShortString());
                    } else if (fluid.isSourceOfType(Fluids.WATER)) {
                        for (Direction side : Direction.Plane.HORIZONTAL) {
                            if (!runs(level, pos.relative(side))) continue;
                            open++;
                            notes.addFirst("open side " + pos.toShortString() + " to " + side);
                            break;
                        }
                    }
                }
            }
            // Land that isn't there has nothing to compare.
            Map<Long, BlockState> before = unloaded > 0 ? null : AUDITS.put(steps.key, seen);
            int changed = 0;
            if (before != null) {
                var places = new HashSet<>(before.keySet());
                places.addAll(seen.keySet());
                for (long place : places) {
                    BlockState was = before.get(place);
                    BlockState is = seen.get(place);
                    if (Objects.equals(was, is) || plant(was) || plant(is)) continue;
                    changed++;
                    notes.addFirst("changed " + BlockPos.of(place).toShortString() + ": " + was + " to " + is);
                }
            }
            reply(source, steps.describe());
            reply(source, String.format(Locale.ROOT, "  %d water, %d missing, %d open, %d floating, %d stray, %d taken by trees, %s%s",
                    seen.size(), missing, open, floating, stray, grown, before == null ? unloaded > 0 ? "not compared" : "first audit" : changed + " changed",
                    unloaded > 0 ? ", " + unloaded + " columns not loaded" : ""));
            notes.stream().limit(10).forEach(note -> reply(source, "  " + note));
            faults += missing + open + floating + stray + changed;
        }
        reply(source, "Wetland audit done, " + faults + " faults");
        return faults;
    }

    /** Plants of the water that grow and spread by themselves. */
    private static boolean plant(BlockState state) {
        return state != null && (state.is(Blocks.SEAGRASS) || state.is(Blocks.TALL_SEAGRASS) || state.is(Blocks.BUBBLE_COLUMN));
    }

    private static boolean runs(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.canBeReplaced(Fluids.WATER);
    }

    private static int check(CommandSourceStack source, int radius) {
        int x = Math.floorDiv((int) Math.floor(source.getPosition().x), WetlandFalls.SQUARE);
        int z = Math.floorDiv((int) Math.floor(source.getPosition().z), WetlandFalls.SQUARE);
        List<int[]> squares = new ArrayList<>();
        for (int i = -radius; i <= radius; i++) for (int j = -radius; j <= radius; j++) squares.add(new int[]{x + i, z + j});
        var ordered = WetlandFalls.detached(source.getLevel());
        Map<int[], WetlandSteps> first = new HashMap<>();
        for (int[] square : squares) first.put(square, ordered.at(square[0], square[1]));
        List<int[]> shuffled = new ArrayList<>(squares);
        Collections.shuffle(shuffled, new Random(System.nanoTime()));
        var parallel = WetlandFalls.detached(source.getLevel());
        shuffled.parallelStream().forEach(square -> parallel.at(square[0], square[1]));
        var shared = WetlandFalls.of(source.getLevel());
        int falls = 0;
        int differ = 0;
        for (int[] square : squares) {
            WetlandSteps steps = first.get(square);
            if (steps != null) falls++;
            if (!WetlandSteps.same(steps, parallel.at(square[0], square[1])) || !WetlandSteps.same(steps, shared.at(square[0], square[1]))) differ++;
        }
        reply(source, "Wetland falls of " + squares.size() + " squares in order, shuffled and from the shared cache: " + falls + " falls, "
                + (differ == 0 ? "all identical" : differ + " differ"));
        return differ == 0 ? 1 : 0;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
