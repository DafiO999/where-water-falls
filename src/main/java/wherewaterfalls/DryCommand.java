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
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;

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
 * {@code /wwf dry}: lists the dry rivers around the player, looks for water, holes and anything floating in those in loaded
 * land, and checks that they come out the same in any order.
 */
final class DryCommand {
    private static final int VIEWS = 7;

    private DryCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("dry")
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

    private static List<DryRiver> near(CommandSourceStack source, int radius) {
        double x = source.getPosition().x;
        double z = source.getPosition().z;
        var rivers = DryRivers.of(source.getLevel());
        int size = DryRivers.SQUARE;
        List<int[]> squares = new ArrayList<>();
        for (int i = Math.floorDiv((int) x - radius, size); i <= Math.floorDiv((int) x + radius, size); i++) {
            for (int j = Math.floorDiv((int) z - radius, size); j <= Math.floorDiv((int) z + radius, size); j++) squares.add(new int[]{i, j});
        }
        return squares.parallelStream().map(square -> rivers.at(square[0], square[1])).filter(Objects::nonNull)
                .filter(river -> Math.abs(river.main.x() - x) <= radius && Math.abs(river.main.z() - z) <= radius)
                .sorted(Comparator.comparingDouble(river -> Math.hypot(river.main.x() - x, river.main.z() - z))).toList();
    }

    private static int list(CommandSourceStack source, int radius) {
        long start = System.nanoTime();
        List<DryRiver> found = near(source, radius);
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (DryRiver river : found) {
            reply(source, river.describe());
            for (int which = 0; which < VIEWS; which++) reply(source, "  /tp @s " + river.view(which));
        }
        reply(source, found.size() + " dry rivers within " + radius + " blocks (" + millis + " ms)");
        reply(source, String.format(Locale.ROOT, "Squares searched for dry rivers: %d, %d of them in dry land, %d places, %d taken by other water, in %.0f ms",
                DryRivers.SEARCHED.sum(), DryRivers.LOOKED.sum(), DryRivers.FITTING.sum(), DryRivers.CROWDED.sum(), DryRivers.NANOS.sum() / 1e6));
        return found.size();
    }

    /** The blocks around each dry river at the last audit. */
    private static final Map<Long, Map<Long, BlockState>> AUDITS = new ConcurrentHashMap<>();

    private static int audit(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int faults = 0;
        for (DryRiver river : near(source, radius)) {
            Map<Long, BlockState> seen = new HashMap<>();
            List<String> notes = new ArrayList<>();
            int wet = 0;
            int holes = 0;
            int falling = 0;
            int floating = 0;
            int gone = 0;
            int unloaded = 0;
            int columns = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int c = 0; c < river.out.length; c++) {
                if (!river.touched(c)) continue;
                int x = river.x0 + c / river.deep;
                int z = river.z0 + c % river.deep;
                if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) {
                    unloaded++;
                    continue;
                }
                columns++;
                int ground = river.ground[c];
                boolean hollow = river.hollowFrom[c] != DryRiver.NONE;
                int low = hollow ? river.hollowFrom[c] : ground + 1;
                for (int y = low - 4; y <= ground + 12; y++) {
                    BlockState state = level.getBlockState(pos.set(x, y, z));
                    // Leaves and grass change by themselves.
                    if (!state.isAir() && state.isSolidRender() || !state.getFluidState().isEmpty()) seen.put(pos.asLong(), state);
                    boolean puddle = y == river.puddle[c];
                    // Water of a cave below the ground is none of the river's.
                    boolean under = !hollow && y < DryCarver.foot(river, c, ground) - 1;
                    if (puddle != !state.getFluidState().isEmpty() && !under) {
                        wet++;
                        notes.addFirst((puddle ? "no puddle at " : "water at ") + pos.toShortString() + " " + state);
                    }
                    if (puddle) {
                        for (Direction side : Direction.values()) {
                            BlockState beside = level.getBlockState(pos.relative(side));
                            if (side != Direction.UP && beside.getFluidState().isEmpty() && !beside.isSolidRender()) notes.addFirst("puddle open at " + pos.toShortString() + " to " + side);
                        }
                        level.scheduleTick(pos.immutable(), state.getFluidState().getType(), 1);
                    }
                    boolean air = state.isAir() || state.canBeReplaced();
                    if (river.inBed(c) && y >= low - 3 && y <= (hollow ? low - 1 : ground) && air) {
                        holes++;
                        notes.addFirst("hole at " + pos.toShortString());
                    }
                    if (state.getBlock() instanceof FallingBlock && level.getBlockState(pos.below()).canBeReplaced()) {
                        falling++;
                        notes.addFirst("loose over nothing at " + pos.toShortString() + " " + state.getBlock());
                    }
                    byte code = river.remains.at(c, y);
                    if (code != 0 && !state.is(river.remains.state(code).getBlock())) {
                        gone++;
                        notes.add("no " + river.remains.state(code).getBlock().getDescriptionId() + " but " + state + " at " + pos.toShortString());
                    }
                    if (!air && y > ground && !held(level, pos)) {
                        floating++;
                        notes.addFirst("floating " + pos.toShortString() + " " + state);
                    }
                }
            }
            // Land that isn't there has nothing to compare.
            Map<Long, BlockState> before = unloaded > 0 ? null : AUDITS.put(river.key, seen);
            int changed = 0;
            if (before != null) {
                var places = new HashSet<>(before.keySet());
                places.addAll(seen.keySet());
                for (long place : places) {
                    BlockState was = before.get(place);
                    BlockState is = seen.get(place);
                    if (Objects.equals(was, is) || earth(was) && earth(is)) continue;
                    changed++;
                    notes.addFirst("changed " + BlockPos.of(place).toShortString() + ": " + was + " to " + is);
                }
            }
            reply(source, river.describe());
            reply(source, String.format(Locale.ROOT, "  %d columns, %d wet, %d holes, %d loose over nothing, %d floating, %d gone, %s%s", columns, wet, holes, falling, floating,
                    gone, before == null ? unloaded > 0 ? "not compared" : "first audit" : changed + " changed", unloaded > 0 ? ", " + unloaded + " columns not loaded" : ""));
            notes.stream().limit(14).forEach(note -> reply(source, "  " + note));
            faults += wet + holes + falling + floating + changed;
        }
        reply(source, "Dry audit done, " + faults + " faults");
        return faults;
    }

    /** Grass spreads over dirt, and dies under what lies on it. */
    private static boolean earth(BlockState state) {
        return state != null && (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT));
    }

    /** Whether a block touches another on any side. */
    private static boolean held(ServerLevel level, BlockPos pos) {
        for (Direction side : Direction.values()) {
            BlockState beside = level.getBlockState(pos.relative(side));
            if (!beside.isAir() && beside.getFluidState().isEmpty()) return true;
        }
        // The trunk of an acacia leans: its logs meet at their edges.
        if (!level.getBlockState(pos).is(BlockTags.LOGS)) return false;
        for (BlockPos beside : BlockPos.betweenClosed(pos.offset(-1, -1, -1), pos.offset(1, -1, 1))) {
            if (level.getBlockState(beside).is(BlockTags.LOGS)) return true;
        }
        return false;
    }

    private static int check(CommandSourceStack source, int radius) {
        int x = Math.floorDiv((int) Math.floor(source.getPosition().x), DryRivers.SQUARE);
        int z = Math.floorDiv((int) Math.floor(source.getPosition().z), DryRivers.SQUARE);
        List<int[]> squares = new ArrayList<>();
        for (int i = -radius; i <= radius; i++) for (int j = -radius; j <= radius; j++) squares.add(new int[]{x + i, z + j});
        var ordered = DryRivers.detached(source.getLevel());
        Map<int[], DryRiver> first = new HashMap<>();
        for (int[] square : squares) first.put(square, ordered.at(square[0], square[1]));
        List<int[]> shuffled = new ArrayList<>(squares);
        Collections.shuffle(shuffled, new Random(System.nanoTime()));
        var parallel = DryRivers.detached(source.getLevel());
        shuffled.parallelStream().forEach(square -> parallel.at(square[0], square[1]));
        var shared = DryRivers.of(source.getLevel());
        int rivers = 0;
        int differ = 0;
        for (int[] square : squares) {
            DryRiver river = first.get(square);
            if (river != null) rivers++;
            if (!DryRiver.same(river, parallel.at(square[0], square[1])) || !DryRiver.same(river, shared.at(square[0], square[1]))) differ++;
        }
        reply(source, "Dry rivers of " + squares.size() + " squares in order, shuffled and from the shared cache: " + rivers + " rivers, "
                + (differ == 0 ? "all identical" : differ + " differ"));
        return differ == 0 ? 1 : 0;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
