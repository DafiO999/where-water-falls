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
 * {@code /wwf sulfur}: lists the sulfur springs around the player, compares the water of those in loaded land with what was
 * planned and stirs it, and checks that they come out the same in any order.
 */
final class SulfurSpringCommand {
    private SulfurSpringCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("sulfur")
                .executes(context -> list(context.getSource(), 2048))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 32768))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(Commands.literal("audit").executes(context -> audit(context.getSource(), 160))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 512))
                                .executes(context -> audit(context.getSource(), IntegerArgumentType.getInteger(context, "radius")))))
                .then(Commands.literal("check").executes(context -> check(context.getSource(), 1))
                        .then(Commands.argument("squares", IntegerArgumentType.integer(0, 16))
                                .executes(context -> check(context.getSource(), IntegerArgumentType.getInteger(context, "squares")))));
    }

    private static List<SulfurSpring> near(CommandSourceStack source, int radius) {
        double x = source.getPosition().x;
        double z = source.getPosition().z;
        var springs = SulfurSprings.of(source.getLevel());
        int size = SulfurSprings.SQUARE;
        List<int[]> squares = new ArrayList<>();
        for (int i = Math.floorDiv((int) x - radius, size); i <= Math.floorDiv((int) x + radius, size); i++) {
            for (int j = Math.floorDiv((int) z - radius, size); j <= Math.floorDiv((int) z + radius, size); j++) squares.add(new int[]{i, j});
        }
        return squares.parallelStream().map(square -> springs.at(square[0], square[1])).filter(Objects::nonNull)
                .filter(spring -> Math.abs(spring.site.x() - x) <= radius && Math.abs(spring.site.z() - z) <= radius)
                .sorted(Comparator.comparingDouble(spring -> Math.hypot(spring.site.x() - x, spring.site.z() - z))).toList();
    }

    private static int list(CommandSourceStack source, int radius) {
        List<SulfurSpring> found = near(source, radius);
        for (SulfurSpring spring : found) {
            reply(source, spring.describe());
            for (int which = 0; which < SulfurSpring.VIEWS; which++) reply(source, "  /tp @s " + spring.view(which));
        }
        reply(source, found.size() + " sulfur springs within " + radius + " blocks");
        reply(source, String.format(Locale.ROOT, "Squares searched for sulfur springs: %d, %d of them in fitting land, in %.0f ms",
                SulfurSprings.SEARCHED.sum(), SulfurSprings.LOOKED.sum(), SulfurSprings.NANOS.sum() / 1e6));
        return found.size();
    }

    /** The water of each spring at the last audit. */
    private static final Map<Long, Map<Long, BlockState>> AUDITS = new ConcurrentHashMap<>();

    private static int audit(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int faults = 0;
        for (SulfurSpring spring : near(source, radius)) {
            Map<Long, BlockState> seen = new HashMap<>();
            List<String> notes = new ArrayList<>();
            int missing = 0;
            int open = 0;
            int floating = 0;
            int stray = 0;
            int unloaded = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int c = 0; c < spring.level.length; c++) {
                int x = spring.x(c);
                int z = spring.z(c);
                if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) {
                    unloaded++;
                    continue;
                }
                for (int y = spring.bottom() - 4; y <= spring.top() + 8; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    var fluid = state.getFluidState();
                    boolean own = spring.touched(c) && y > spring.ground(c);
                    boolean still = own && spring.wet(c) && y <= spring.level[c];
                    boolean falls = own && !still && y <= spring.top(c);
                    if (still && !fluid.isSourceOfType(Fluids.WATER) || falls && (fluid.isEmpty() || fluid.isSource())) {
                        missing++;
                        notes.addFirst("planned " + (still ? "still" : "running") + " but " + state + " at " + pos.toShortString());
                    }
                    if (fluid.isEmpty()) continue;
                    // A pool's own bubbles come and go.
                    seen.put(pos.asLong(), state.is(Blocks.BUBBLE_COLUMN) ? Blocks.WATER.defaultBlockState() : state);
                    // Water that doesn't hold by itself shows at the next audit.
                    if (spring.touched(c)) level.scheduleTick(pos.immutable(), fluid.getType(), 1);
                    if (own && !still && !falls) {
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
                            notes.addFirst("open side " + pos.toShortString() + " to " + side + (spring.touched(c) ? "" : ", not ours"));
                            break;
                        }
                    }
                }
            }
            // Land that isn't there has nothing to compare.
            Map<Long, BlockState> before = unloaded > 0 ? null : AUDITS.put(spring.key, seen);
            int changed = 0;
            if (before != null) {
                var places = new java.util.HashSet<>(before.keySet());
                places.addAll(seen.keySet());
                for (long place : places) {
                    if (Objects.equals(before.get(place), seen.get(place))) continue;
                    changed++;
                    notes.addFirst("changed " + BlockPos.of(place).toShortString() + ": " + before.get(place) + " to " + seen.get(place));
                }
            }
            reply(source, spring.describe());
            reply(source, String.format(Locale.ROOT, "  %d water, %d missing, %d open, %d floating, %d stray, %s%s", seen.size(), missing, open, floating, stray,
                    before == null ? unloaded > 0 ? "not compared" : "first audit" : changed + " changed",
                    unloaded > 0 ? ", " + unloaded + " columns not loaded" : ""));
            notes.stream().limit(14).forEach(note -> reply(source, "  " + note));
            faults += missing + open + floating + stray + changed;
        }
        reply(source, "Sulfur audit done, " + faults + " faults");
        return faults;
    }

    private static boolean runs(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.canBeReplaced(Fluids.WATER);
    }

    private static int check(CommandSourceStack source, int radius) {
        int x = Math.floorDiv((int) Math.floor(source.getPosition().x), SulfurSprings.SQUARE);
        int z = Math.floorDiv((int) Math.floor(source.getPosition().z), SulfurSprings.SQUARE);
        List<int[]> squares = new ArrayList<>();
        for (int i = -radius; i <= radius; i++) for (int j = -radius; j <= radius; j++) squares.add(new int[]{x + i, z + j});
        var ordered = SulfurSprings.detached(source.getLevel());
        Map<int[], SulfurSpring> first = new HashMap<>();
        for (int[] square : squares) first.put(square, ordered.at(square[0], square[1]));
        List<int[]> shuffled = new ArrayList<>(squares);
        Collections.shuffle(shuffled, new Random(System.nanoTime()));
        var parallel = SulfurSprings.detached(source.getLevel());
        shuffled.parallelStream().forEach(square -> parallel.at(square[0], square[1]));
        var shared = SulfurSprings.of(source.getLevel());
        int springs = 0;
        int differ = 0;
        for (int[] square : squares) {
            SulfurSpring spring = first.get(square);
            if (spring != null) springs++;
            if (!SulfurSpring.same(spring, parallel.at(square[0], square[1])) || !SulfurSpring.same(spring, shared.at(square[0], square[1]))) differ++;
        }
        reply(source, "Sulfur springs of " + squares.size() + " squares in order, shuffled and from the shared cache: " + springs + " springs, "
                + (differ == 0 ? "all identical" : differ + " differ"));
        return differ == 0 ? 1 : 0;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
