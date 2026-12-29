package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HugeMushroomBlock;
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
 * {@code /wwf mushroom}: lists the mushroom falls around the player, compares the water and the mushrooms of those in loaded
 * land with what was planned and stirs that water, and checks that they come out the same in any order.
 */
final class MushroomCommand {
    private MushroomCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("mushroom")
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

    private static List<MushroomBrook> near(CommandSourceStack source, int radius) {
        double x = source.getPosition().x;
        double z = source.getPosition().z;
        var falls = MushroomFalls.of(source.getLevel());
        int size = MushroomFalls.SQUARE;
        List<int[]> squares = new ArrayList<>();
        for (int i = Math.floorDiv((int) x - radius, size); i <= Math.floorDiv((int) x + radius, size); i++) {
            for (int j = Math.floorDiv((int) z - radius, size); j <= Math.floorDiv((int) z + radius, size); j++) squares.add(new int[]{i, j});
        }
        return squares.parallelStream().map(square -> falls.at(square[0], square[1])).filter(Objects::nonNull)
                .filter(brook -> Math.abs(brook.fallX - x) <= radius && Math.abs(brook.fallZ - z) <= radius)
                .sorted(Comparator.comparingDouble(brook -> Math.hypot(brook.fallX - x, brook.fallZ - z))).toList();
    }

    private static int list(CommandSourceStack source, int radius) {
        long start = System.nanoTime();
        List<MushroomBrook> found = near(source, radius);
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (MushroomBrook brook : found) {
            reply(source, brook.describe());
            for (int which = 0; which < 4; which++) reply(source, "  /tp @s " + brook.view(which));
        }
        reply(source, found.size() + " mushroom falls within " + radius + " blocks (" + millis + " ms)");
        reply(source, String.format(Locale.ROOT, "Squares searched for mushroom falls: %d, %d of them with an island, in %.0f ms",
                MushroomFalls.SEARCHED.sum(), MushroomFalls.LOOKED.sum(), MushroomFalls.NANOS.sum() / 1e6));
        return found.size();
    }

    /** The water, the mushrooms and the ground around each place at the last audit. */
    private static final Map<Long, Map<Long, BlockState>> AUDITS = new ConcurrentHashMap<>();

    private static int audit(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int faults = 0;
        for (MushroomBrook brook : near(source, radius)) {
            Map<Long, BlockState> seen = new HashMap<>();
            List<String> notes = new ArrayList<>();
            int missing = 0;
            int open = 0;
            int floating = 0;
            int stray = 0;
            int gone = 0;
            int water = 0;
            int unloaded = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int c = 0; c < brook.level.length; c++) {
                int x = brook.x(c);
                int z = brook.z(c);
                if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) {
                    unloaded++;
                    continue;
                }
                for (int y = brook.bottom(); y <= brook.top() + MushroomCarver.ROOM; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    BlockState grown = brook.grown.get(pos.asLong());
                    if (grown != null && grown != state) {
                        gone++;
                        notes.addFirst("no " + grown + " but " + state + " at " + pos.toShortString());
                    }
                    var fluid = state.getFluidState();
                    if (!fluid.isEmpty() || grown != null || state.getBlock() instanceof HugeMushroomBlock || brook.touched(c) && y == brook.ground(c)) {
                        seen.put(pos.asLong(), state);
                    }
                    if (brook.wet(c) && grown == null) {
                        boolean still = y > brook.bed[c] && y <= brook.level[c];
                        boolean falls = y > brook.level[c] && y <= brook.spill[c];
                        if (still && !fluid.isSourceOfType(Fluids.WATER) || falls && (fluid.isEmpty() || fluid.isSource())) {
                            missing++;
                            notes.addFirst("planned " + (still ? "still" : "falling") + " but " + state + " at " + pos.toShortString());
                        }
                    }
                    if (fluid.isEmpty()) continue;
                    water++;
                    boolean ours = brook.touched(c) || grown != null;
                    // Water that doesn't hold by itself shows at the next audit.
                    if (ours) level.scheduleTick(pos.immutable(), fluid.getType(), 1);
                    if (ours && grown == null && y > brook.ground(c) && !MushroomCarver.planned(brook, c, y)) {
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
                            notes.addFirst("open side " + pos.toShortString() + " to " + side + (ours ? "" : ", not ours"));
                            break;
                        }
                    }
                }
            }
            int dark = 0;
            for (var entry : brook.grown.long2ObjectEntrySet()) {
                BlockPos at = BlockPos.of(entry.getLongKey());
                if (entry.getValue().getFluidState().isEmpty() || unloaded > 0) continue;
                int light = level.getBrightness(LightLayer.SKY, at);
                int beside = 0;
                for (Direction side : Direction.Plane.HORIZONTAL) beside = Math.max(beside, level.getBrightness(LightLayer.SKY, at.relative(side)));
                if (light >= beside - 3) continue;
                dark++;
                notes.addFirst("dark at " + at.toShortString() + ": " + light + " beside " + beside);
            }
            int loose = loose(brook);
            // Land that isn't there has nothing to compare.
            Map<Long, BlockState> before = unloaded > 0 ? null : AUDITS.put(brook.seed, seen);
            int changed = 0;
            if (before != null) {
                var places = new HashSet<>(before.keySet());
                places.addAll(seen.keySet());
                for (long place : places) {
                    BlockState was = before.get(place);
                    BlockState is = seen.get(place);
                    if (Objects.equals(was, is) || plant(was) || plant(is)) continue;
                    // Mycelium turns to dirt under the giant mushrooms that the game itself grew there.
                    BlockState over = level.getBlockState(BlockPos.of(place).above());
                    if (was != null && was.is(Blocks.MYCELIUM) && over.getBlock() instanceof HugeMushroomBlock && !brook.grown.containsKey(BlockPos.of(place).above().asLong())) continue;
                    changed++;
                    notes.addFirst("changed " + BlockPos.of(place).toShortString() + ": " + was + " to " + is + " under " + over);
                }
            }
            reply(source, brook.describe());
            reply(source, String.format(Locale.ROOT, "  %d water, %d missing, %d open, %d floating, %d stray, %d grown, %d of it gone, %d loose, %d dark, %s%s",
                    water, missing, open, floating, stray, brook.grown.size(), gone, loose, dark,
                    before == null ? unloaded > 0 ? "not compared" : "first audit" : changed + " changed", unloaded > 0 ? ", " + unloaded + " columns not loaded" : ""));
            notes.stream().limit(14).forEach(note -> reply(source, "  " + note));
            faults += missing + open + floating + gone + loose + dark + changed;
        }
        reply(source, "Mushroom audit done, " + faults + " faults");
        return faults;
    }

    /** How many blocks of what grows don't hang together with the ground, over edges and corners as the game's own caps do. */
    static int loose(MushroomBrook brook) {
        var held = new HashSet<Long>();
        var next = new java.util.ArrayDeque<Long>();
        for (var entry : brook.grown.long2ObjectEntrySet()) {
            long at = entry.getLongKey();
            for (Direction side : Direction.values()) {
                long beside = BlockPos.offset(at, side);
                int c = brook.index(BlockPos.getX(beside), BlockPos.getZ(beside));
                if (side == Direction.UP || c < 0 || BlockPos.getY(beside) > brook.ground(c) || !entry.getValue().getFluidState().isEmpty()) continue;
                if (held.add(at)) next.add(at);
            }
        }
        while (!next.isEmpty()) {
            long at = next.poll();
            for (int i = 0; i < 27; i++) {
                long beside = BlockPos.offset(at, i / 9 - 1, i / 3 % 3 - 1, i % 3 - 1);
                if (brook.grown.containsKey(beside) && held.add(beside)) next.add(beside);
            }
        }
        return brook.grown.size() - held.size();
    }

    /** Plants that grow and spread by themselves. */
    private static boolean plant(BlockState state) {
        return state != null && (state.is(Blocks.KELP) || state.is(Blocks.KELP_PLANT) || state.is(Blocks.SEAGRASS) || state.is(Blocks.TALL_SEAGRASS)
                || state.is(Blocks.BUBBLE_COLUMN));
    }

    private static boolean runs(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.canBeReplaced(Fluids.WATER);
    }

    private static int check(CommandSourceStack source, int radius) {
        int x = Math.floorDiv((int) Math.floor(source.getPosition().x), MushroomFalls.SQUARE);
        int z = Math.floorDiv((int) Math.floor(source.getPosition().z), MushroomFalls.SQUARE);
        List<int[]> squares = new ArrayList<>();
        for (int i = -radius; i <= radius; i++) for (int j = -radius; j <= radius; j++) squares.add(new int[]{x + i, z + j});
        var ordered = MushroomFalls.detached(source.getLevel());
        Map<int[], MushroomBrook> first = new HashMap<>();
        for (int[] square : squares) first.put(square, ordered.at(square[0], square[1]));
        List<int[]> shuffled = new ArrayList<>(squares);
        Collections.shuffle(shuffled, new Random(System.nanoTime()));
        var parallel = MushroomFalls.detached(source.getLevel());
        shuffled.parallelStream().forEach(square -> parallel.at(square[0], square[1]));
        var shared = MushroomFalls.of(source.getLevel());
        int brooks = 0;
        int differ = 0;
        for (int[] square : squares) {
            MushroomBrook brook = first.get(square);
            if (brook != null) brooks++;
            if (!MushroomBrook.same(brook, parallel.at(square[0], square[1])) || !MushroomBrook.same(brook, shared.at(square[0], square[1]))) differ++;
        }
        reply(source, "Mushroom falls of " + squares.size() + " squares in order, shuffled and from the shared cache: " + brooks + " falls, "
                + (differ == 0 ? "all identical" : differ + " differ"));
        return differ == 0 ? 1 : 0;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
