package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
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
 * {@code /wwf pale}: lists the pale garden falls around the player, compares the water of those in loaded land with
 * what was planned and stirs it, and checks that they come out the same in any order.
 */
final class PaleCommand {
    private PaleCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("pale")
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

    private static List<PaleHollow> near(CommandSourceStack source, int radius) {
        double x = source.getPosition().x;
        double z = source.getPosition().z;
        var falls = PaleFalls.of(source.getLevel());
        int size = PaleFalls.SQUARE;
        List<int[]> squares = new ArrayList<>();
        for (int i = Math.floorDiv((int) x - radius, size); i <= Math.floorDiv((int) x + radius, size); i++) {
            for (int j = Math.floorDiv((int) z - radius, size); j <= Math.floorDiv((int) z + radius, size); j++) squares.add(new int[]{i, j});
        }
        return squares.parallelStream().map(square -> falls.at(square[0], square[1])).filter(Objects::nonNull)
                .filter(hollow -> Math.abs(hollow.site.x() - x) <= radius && Math.abs(hollow.site.z() - z) <= radius)
                .sorted(Comparator.comparingDouble(hollow -> Math.hypot(hollow.site.x() - x, hollow.site.z() - z))).toList();
    }

    private static int list(CommandSourceStack source, int radius) {
        long start = System.nanoTime();
        List<PaleHollow> found = near(source, radius);
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (PaleHollow hollow : found) {
            reply(source, hollow.describe());
            for (int which = 0; which < 4; which++) reply(source, "  /tp @s " + hollow.view(which));
        }
        reply(source, found.size() + " pale garden falls within " + radius + " blocks (" + millis + " ms)");
        reply(source, String.format(Locale.ROOT, "Squares searched for pale garden falls: %d, %d of them with a garden, in %.0f ms",
                PaleFalls.SEARCHED.sum(), PaleFalls.LOOKED.sum(), PaleFalls.NANOS.sum() / 1e6));
        return found.size();
    }

    /** The water of each place at the last audit. */
    private static final Map<Long, Map<Long, BlockState>> AUDITS = new ConcurrentHashMap<>();

    private static int audit(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int faults = 0;
        for (PaleHollow hollow : near(source, radius)) {
            Map<Long, BlockState> seen = new HashMap<>();
            List<String> notes = new ArrayList<>();
            int missing = 0;
            int open = 0;
            int floating = 0;
            int stray = 0;
            int loose = 0;
            int lava = 0;
            int unloaded = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int c = 0; c < hollow.level.length; c++) {
                int x = hollow.x0 + c / hollow.deep;
                int z = hollow.z0 + c % hollow.deep;
                if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) {
                    unloaded++;
                    continue;
                }
                for (int y = hollow.bottom() - 6; y <= hollow.top() + 12; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    var fluid = state.getFluidState();
                    if (fluid.is(FluidTags.WATER)) seen.put(pos.asLong(), state);
                    if (fluid.is(FluidTags.LAVA) && (PaleCarver.touched(hollow, c) || hollow.off[c] < 4)) {
                        lava++;
                        notes.addFirst("lava at " + pos.toShortString() + ", " + hollow.off[c] + " from the water, whose ground is " + hollow.ground(c));
                    }
                    if (PaleRock.isStrand(state) && !state.canSurvive(level, pos)) {
                        loose++;
                        notes.add("moss hangs from nothing at " + pos.toShortString());
                    }
                    if (hollow.wet(c)) {
                        boolean still = y > hollow.bed[c] && y <= hollow.level[c];
                        boolean falls = y > hollow.level[c] && y <= hollow.spill[c];
                        if (still && (!fluid.isSourceOfType(Fluids.WATER) || state.is(Blocks.BUBBLE_COLUMN)) || falls && (fluid.isEmpty() || fluid.isSource())) {
                            missing++;
                            notes.addFirst("planned " + (still ? "still" : "falling") + " but " + state + " at " + pos.toShortString());
                        }
                    }
                    if (fluid.isEmpty()) continue;
                    // Water that doesn't hold by itself shows at the next audit.
                    if (PaleCarver.touched(hollow, c)) level.scheduleTick(pos.immutable(), fluid.getType(), 1);
                    boolean planned = PaleCarver.planned(hollow, c, y) || hollow.wet(c) && y <= hollow.level[c];
                    if (!planned && (y > hollow.ground(c) || hollow.under[c] != PaleHollow.NONE && y >= hollow.under[c]) && PaleCarver.touched(hollow, c)) {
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
                            notes.addFirst("open side " + pos.toShortString() + " to " + side + (PaleCarver.touched(hollow, c) ? "" : ", not ours"));
                            break;
                        }
                    }
                }
            }
            int gone = 0;
            for (var entry : hollow.grove().blocks.long2ObjectEntrySet()) {
                pos.set(entry.getLongKey());
                if (unloaded == 0 && !level.getBlockState(pos).is(entry.getValue().getBlock())) gone++;
            }
            // Land that isn't there has nothing to compare.
            Map<Long, BlockState> before = unloaded > 0 ? null : AUDITS.put(hollow.key, seen);
            int changed = 0;
            if (before != null) {
                var places = new java.util.HashSet<>(before.keySet());
                places.addAll(seen.keySet());
                for (long place : places) {
                    BlockState was = before.get(place);
                    BlockState is = seen.get(place);
                    if (Objects.equals(was, is)) continue;
                    changed++;
                    notes.addFirst("changed " + BlockPos.of(place).toShortString() + ": " + was + " to " + is);
                }
            }
            reply(source, hollow.describe());
            reply(source, String.format(Locale.ROOT, "  %d water, %d missing, %d open, %d floating, %d stray, %d loose moss, %d lava, %s%s",
                    seen.size(), missing, open, floating, stray, loose, lava, before == null ? unloaded > 0 ? "not compared" : "first audit" : changed + " changed",
                    unloaded > 0 ? ", " + unloaded + " columns not loaded" : ""));
            reply(source, "  " + gone + " of " + hollow.grove().blocks.size() + " blocks of its trees and moss replaced by others");
            notes.stream().limit(14).forEach(note -> reply(source, "  " + note));
            faults += missing + open + floating + loose + changed;
        }
        reply(source, "Pale audit done, " + faults + " faults");
        return faults;
    }

    private static boolean runs(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.canBeReplaced(Fluids.WATER);
    }

    private static int check(CommandSourceStack source, int radius) {
        int x = Math.floorDiv((int) Math.floor(source.getPosition().x), PaleFalls.SQUARE);
        int z = Math.floorDiv((int) Math.floor(source.getPosition().z), PaleFalls.SQUARE);
        List<int[]> squares = new ArrayList<>();
        for (int i = -radius; i <= radius; i++) for (int j = -radius; j <= radius; j++) squares.add(new int[]{x + i, z + j});
        var ordered = PaleFalls.detached(source.getLevel());
        Map<int[], PaleHollow> first = new HashMap<>();
        for (int[] square : squares) first.put(square, ordered.at(square[0], square[1]));
        List<int[]> shuffled = new ArrayList<>(squares);
        Collections.shuffle(shuffled, new Random(System.nanoTime()));
        var parallel = PaleFalls.detached(source.getLevel());
        shuffled.parallelStream().forEach(square -> parallel.at(square[0], square[1]));
        var shared = PaleFalls.of(source.getLevel());
        int hollows = 0;
        int differ = 0;
        for (int[] square : squares) {
            PaleHollow hollow = first.get(square);
            if (hollow != null) hollows++;
            if (!PaleHollow.same(hollow, parallel.at(square[0], square[1])) || !PaleHollow.same(hollow, shared.at(square[0], square[1]))) differ++;
        }
        reply(source, "Pale garden falls of " + squares.size() + " squares in order, shuffled and from the shared cache: " + hollows + " falls, "
                + (differ == 0 ? "all identical" : differ + " differ"));
        return differ == 0 ? 1 : 0;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
