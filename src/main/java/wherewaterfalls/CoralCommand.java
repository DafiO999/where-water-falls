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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /wwf coral}: lists the coral falls around the player, compares the water and the coral of those in loaded land with
 * what was planned and stirs that water, and checks that they come out the same in any order.
 */
final class CoralCommand {
    private CoralCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("coral")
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

    private static List<CoralLagoon> near(CommandSourceStack source, int radius) {
        double x = source.getPosition().x;
        double z = source.getPosition().z;
        var falls = CoralFalls.of(source.getLevel());
        int size = CoralFalls.SQUARE;
        List<int[]> squares = new ArrayList<>();
        for (int i = Math.floorDiv((int) x - radius, size); i <= Math.floorDiv((int) x + radius, size); i++) {
            for (int j = Math.floorDiv((int) z - radius, size); j <= Math.floorDiv((int) z + radius, size); j++) squares.add(new int[]{i, j});
        }
        return squares.parallelStream().map(square -> falls.at(square[0], square[1])).filter(Objects::nonNull)
                .filter(lagoon -> Math.abs(lagoon.site.x() - x) <= radius && Math.abs(lagoon.site.z() - z) <= radius)
                .sorted(Comparator.comparingDouble(lagoon -> Math.hypot(lagoon.site.x() - x, lagoon.site.z() - z))).toList();
    }

    private static int list(CommandSourceStack source, int radius) {
        long start = System.nanoTime();
        List<CoralLagoon> found = near(source, radius);
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (CoralLagoon lagoon : found) {
            reply(source, lagoon.describe());
            for (int which = 0; which < 4; which++) reply(source, "  /tp @s " + lagoon.view(which));
            reply(source, "  /tp @s " + under(lagoon));
        }
        reply(source, found.size() + " coral falls within " + radius + " blocks (" + millis + " ms)");
        reply(source, String.format(Locale.ROOT, "Squares searched for coral falls: %d, %d of them on warm coasts, in %.0f ms",
                CoralFalls.SEARCHED.sum(), CoralFalls.LOOKED.sum(), CoralFalls.NANOS.sum() / 1e6));
        return found.size();
    }

    /** A clear place under water with much of the reef before it. */
    private static String under(CoralLagoon lagoon) {
        String best = lagoon.view(0);
        double most = -1;
        int y = lagoon.sea - 2;
        for (int c = 0; c < lagoon.level.length; c++) {
            if (lagoon.level[c] != lagoon.sea) continue;
            for (int way = 0; way < 8; way++) {
                double dx = Math.cos(way * Math.PI / 4);
                double dz = Math.sin(way * Math.PI / 4);
                int seen = 0;
                for (int ahead = -1; ahead <= 13 && seen >= 0; ahead++) {
                    for (int side = -Math.max(1, ahead / 2); side <= Math.max(1, ahead / 2); side++) {
                        int n = lagoon.index(lagoon.x0 + c / lagoon.deep + (int) Math.round(ahead * dx - side * dz),
                                lagoon.z0 + c % lagoon.deep + (int) Math.round(ahead * dz + side * dx));
                        boolean clear = n >= 0 && lagoon.level[n] == lagoon.sea && lagoon.bed[n] < y - 1;
                        for (int up = -2; up <= 1 && n >= 0; up++) {
                            byte code = lagoon.reef.get(CoralLagoon.key(n, y + up));
                            if (code > 0 && code < CoralReef.PICKLES) {
                                seen++;
                                clear = false;
                            }
                        }
                        if (ahead < 4 && !clear) {
                            seen = -1;
                            break;
                        }
                    }
                }
                if (seen <= most) continue;
                most = seen;
                best = String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f 10", lagoon.x0 + c / lagoon.deep + 0.5, y - 0.9, lagoon.z0 + c % lagoon.deep + 0.5,
                        Math.toDegrees(Math.atan2(-dx, dz)));
            }
        }
        return best;
    }

    /** The water and coral around each lagoon at the last audit. */
    private static final Map<Long, Map<Long, BlockState>> AUDITS = new ConcurrentHashMap<>();

    private static int audit(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int faults = 0;
        for (CoralLagoon lagoon : near(source, radius)) {
            Map<Long, BlockState> seen = new HashMap<>();
            List<String> notes = new ArrayList<>();
            int missing = 0;
            int open = 0;
            int floating = 0;
            int stray = 0;
            int living = 0;
            int dying = 0;
            int lost = 0;
            int unloaded = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int c = 0; c < lagoon.level.length; c++) {
                int x = lagoon.x0 + c / lagoon.deep;
                int z = lagoon.z0 + c % lagoon.deep;
                if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) {
                    unloaded++;
                    continue;
                }
                for (int y = lagoon.bottom() - 6; y <= lagoon.top() + 14; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    var fluid = state.getFluidState();
                    boolean coral = state.is(BlockTags.CORAL_BLOCKS) || state.is(BlockTags.CORALS) || state.is(BlockTags.WALL_CORALS);
                    if (!fluid.isEmpty() || coral) seen.put(pos.asLong(), state);
                    if (coral) {
                        living++;
                        boolean wet = !fluid.isEmpty();
                        for (Direction side : Direction.values()) wet |= !level.getFluidState(pos.relative(side)).isEmpty();
                        if (!wet) {
                            dying++;
                            notes.addFirst("coral without water at " + pos.toShortString());
                        }
                    }
                    byte code = lagoon.reef.get(CoralLagoon.key(c, y));
                    if (code != 0 && !state.is(CoralReef.state(code).getBlock()) && lagoon.wet(c)) {
                        lost++;
                        notes.add("no " + CoralReef.state(code).getBlock().getDescriptionId() + " but " + state + " at " + pos.toShortString());
                    }
                    if (lagoon.wet(c)) {
                        boolean still = y > lagoon.bed[c] && y <= lagoon.level[c] && !CoralReef.rock(code);
                        boolean falls = y > lagoon.level[c] && y <= lagoon.spill[c];
                        if (still && !fluid.isSourceOfType(Fluids.WATER) || falls && (fluid.isEmpty() || fluid.isSource())) {
                            missing++;
                            notes.addFirst("planned " + (still ? "still" : "falling") + " but " + state + " at " + pos.toShortString());
                        }
                    }
                    if (fluid.isEmpty()) continue;
                    // Water that doesn't hold by itself shows at the next audit.
                    if (CoralCarver.touched(lagoon, c)) level.scheduleTick(pos.immutable(), fluid.getType(), 1);
                    boolean planned = lagoon.wet(c) ? y <= Math.max(lagoon.level[c], lagoon.spill[c]) : lagoon.open(c) && y <= lagoon.sea;
                    if (!planned && y > lagoon.ground(c) && CoralCarver.touched(lagoon, c)) {
                        stray++;
                        notes.add("stray water at " + pos.toShortString() + (fluid.isSource() ? " still" : " running"));
                    }
                    if (runs(level, pos.below())) {
                        floating++;
                        notes.addFirst("nothing below " + pos.toShortString());
                    } else if (fluid.isSourceOfType(Fluids.WATER)) {
                        for (Direction side : Direction.Plane.HORIZONTAL) {
                            if (!runs(level, pos.relative(side))) continue;
                            open++;
                            notes.addFirst("open side " + pos.toShortString() + " to " + side + (CoralCarver.touched(lagoon, c) ? "" : ", not ours"));
                            break;
                        }
                    }
                }
            }
            // Land that isn't there has nothing to compare.
            Map<Long, BlockState> before = unloaded > 0 ? null : AUDITS.put(lagoon.key, seen);
            int changed = 0;
            if (before != null) {
                var places = new java.util.HashSet<>(before.keySet());
                places.addAll(seen.keySet());
                for (long place : places) {
                    BlockState was = before.get(place);
                    BlockState is = seen.get(place);
                    if (Objects.equals(was, is) || grown(was) || grown(is)) continue;
                    changed++;
                    notes.addFirst("changed " + BlockPos.of(place).toShortString() + ": " + was + " to " + is);
                }
            }
            reply(source, lagoon.describe());
            reply(source, String.format(Locale.ROOT, "  %d water and coral, %d missing, %d open, %d floating, %d stray, %d living coral, %d of it without water, %d of the reef gone, %s%s",
                    seen.size(), missing, open, floating, stray, living, dying, lost, before == null ? unloaded > 0 ? "not compared" : "first audit" : changed + " changed",
                    unloaded > 0 ? ", " + unloaded + " columns not loaded" : ""));
            notes.stream().limit(14).forEach(note -> reply(source, "  " + note));
            faults += missing + open + floating + dying + changed;
        }
        reply(source, "Coral audit done, " + faults + " faults");
        return faults;
    }

    /** Plants of the sea that grow and spread by themselves. */
    private static boolean grown(BlockState state) {
        return state != null && (state.is(Blocks.KELP) || state.is(Blocks.KELP_PLANT) || state.is(Blocks.SEAGRASS) || state.is(Blocks.TALL_SEAGRASS)
                || state.is(Blocks.BUBBLE_COLUMN));
    }

    private static boolean runs(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.canBeReplaced(Fluids.WATER);
    }

    private static int check(CommandSourceStack source, int radius) {
        int x = Math.floorDiv((int) Math.floor(source.getPosition().x), CoralFalls.SQUARE);
        int z = Math.floorDiv((int) Math.floor(source.getPosition().z), CoralFalls.SQUARE);
        List<int[]> squares = new ArrayList<>();
        for (int i = -radius; i <= radius; i++) for (int j = -radius; j <= radius; j++) squares.add(new int[]{x + i, z + j});
        var ordered = CoralFalls.detached(source.getLevel());
        Map<int[], CoralLagoon> first = new HashMap<>();
        for (int[] square : squares) first.put(square, ordered.at(square[0], square[1]));
        List<int[]> shuffled = new ArrayList<>(squares);
        Collections.shuffle(shuffled, new Random(System.nanoTime()));
        var parallel = CoralFalls.detached(source.getLevel());
        shuffled.parallelStream().forEach(square -> parallel.at(square[0], square[1]));
        var shared = CoralFalls.of(source.getLevel());
        int lagoons = 0;
        int differ = 0;
        for (int[] square : squares) {
            CoralLagoon lagoon = first.get(square);
            if (lagoon != null) lagoons++;
            if (!CoralLagoon.same(lagoon, parallel.at(square[0], square[1])) || !CoralLagoon.same(lagoon, shared.at(square[0], square[1]))) differ++;
        }
        reply(source, "Coral falls of " + squares.size() + " squares in order, shuffled and from the shared cache: " + lagoons + " falls, "
                + (differ == 0 ? "all identical" : differ + " differ"));
        return differ == 0 ? 1 : 0;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
