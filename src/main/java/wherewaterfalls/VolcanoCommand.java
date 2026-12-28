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
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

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
 * {@code /wwf volcano}: lists the volcanoes around the player, compares the lava of those in loaded land with what was
 * planned and stirs it, looks for fire and for what could burn, and checks that they come out the same in any order.
 */
final class VolcanoCommand {
    private VolcanoCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("volcano")
                .executes(context -> list(context.getSource(), 8192))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 65536))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(Commands.literal("audit").executes(context -> audit(context.getSource())))
                .then(Commands.literal("check").executes(context -> check(context.getSource(), 1))
                        .then(Commands.argument("squares", IntegerArgumentType.integer(0, 8))
                                .executes(context -> check(context.getSource(), IntegerArgumentType.getInteger(context, "squares")))));
    }

    private static List<int[]> squares(double x, double z, int radius) {
        int size = VolcanoFalls.SQUARE;
        List<int[]> squares = new ArrayList<>();
        for (int i = Math.floorDiv((int) x - radius, size); i <= Math.floorDiv((int) x + radius, size); i++) {
            for (int j = Math.floorDiv((int) z - radius, size); j <= Math.floorDiv((int) z + radius, size); j++) squares.add(new int[]{i, j});
        }
        return squares;
    }

    private static List<Volcano> near(CommandSourceStack source, int radius) {
        double x = source.getPosition().x;
        double z = source.getPosition().z;
        var falls = VolcanoFalls.of(source.getLevel());
        return squares(x, z, radius).parallelStream().map(square -> falls.at(square[0], square[1])).filter(Objects::nonNull)
                .filter(volcano -> Math.abs(volcano.x - x) <= radius && Math.abs(volcano.z - z) <= radius)
                .sorted(Comparator.comparingDouble(volcano -> Math.hypot(volcano.x - x, volcano.z - z))).toList();
    }

    private static int list(CommandSourceStack source, int radius) {
        long start = System.nanoTime();
        List<Volcano> found = near(source, radius);
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (Volcano volcano : found) {
            reply(source, volcano.describe());
            for (int which = 0; which < 3 + volcano.streams.size(); which++) reply(source, "  /tp @s " + volcano.view(which));
        }
        reply(source, found.size() + " volcanoes within " + radius + " blocks (" + millis + " ms)");
        reply(source, String.format(Locale.ROOT, "Squares searched for volcanoes: %d, %d with a mountain, in %.0f ms; %d worked out in %.0f ms; none because %s",
                VolcanoFalls.SEARCHED.sum(), VolcanoFalls.FOUND.sum(), VolcanoFalls.NANOS.sum() / 1e6, VolcanoFalls.MADE.sum(), VolcanoFalls.MADE_NANOS.sum() / 1e6, VolcanoFalls.FAULTS));
        return found.size();
    }

    /** The lava and water around each volcano at the last audit, and how much around it could burn. */
    private static final Map<Long, Map<Long, BlockState>> AUDITS = new ConcurrentHashMap<>();
    private static final Map<Long, Integer> WOOD = new ConcurrentHashMap<>();

    private static int audit(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        int faults = 0;
        for (Volcano volcano : near(source, 400)) {
            Map<Long, BlockState> seen = new HashMap<>();
            List<String> notes = new ArrayList<>();
            int lava = 0;
            int missing = 0;
            int open = 0;
            int stray = 0;
            int touching = 0;
            int fuel = 0;
            int fire = 0;
            int wood = 0;
            int hidden = 0;
            int unloaded = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int c = 0; c < volcano.level.length; c++) {
                int x = volcano.x0 + c / volcano.deep;
                int z = volcano.z0 + c % volcano.deep;
                LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
                if (chunk == null) {
                    unloaded++;
                    continue;
                }
                int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15) + 1;
                for (int y = Math.max(volcano.bottom(), volcano.ground(c) - 12); y <= Math.max(top, volcano.wet(c) ? volcano.spill[c] : 0); y++) {
                    BlockState state = chunk.getBlockState(pos.set(x, y, z));
                    if (state.is(BlockTags.FIRE)) {
                        fire++;
                        notes.addFirst("fire at " + pos.toShortString());
                    }
                    if (state.ignitedByLava() && y > volcano.ground(c)) wood++;
                    boolean still = volcano.wet(c) && y > volcano.bed[c] && y <= volcano.level[c];
                    boolean falls = volcano.wet(c) && y > volcano.level[c] && y <= volcano.spill[c];
                    if (still && state != LavaFalls.STILL || falls && state != (y == volcano.spill[c] ? LavaFalls.SPILL : LavaFalls.FALLING)) {
                        missing++;
                        notes.addFirst("planned " + (still ? "still" : "falling") + " but " + state + " at " + pos.toShortString());
                    }
                    var fluid = state.getFluidState();
                    if (fluid.isEmpty() || volcano.off[c] > 30) continue;
                    seen.put(pos.asLong(), state);
                    // What doesn't hold by itself shows at the next audit.
                    if (volcano.touched(c)) level.scheduleTick(pos.immutable(), fluid.getType(), 1);
                    if (!still && !falls && y > volcano.ground(c) && volcano.water[c] == Volcano.NONE && volcano.touched(c)
                            && !(y < level.getSeaLevel() && fluid.is(FluidTags.WATER) && volcano.off[c] > 4)) {
                        stray++;
                        notes.add("stray " + state + " at " + pos.toShortString());
                    }
                    if (!still && !falls) continue;
                    lava++;
                    fuel += LavaFalls.fuel(level, pos);
                    for (Direction side : Direction.values()) if (level.getFluidState(pos.relative(side)).is(FluidTags.WATER)) touching++;
                    // Falling lava has lava under it, and nothing runs aside from there.
                    for (Direction side : still ? VolcanoCarver.open(level, pos) : List.<Direction>of()) {
                        open++;
                        notes.addFirst("open side " + pos.toShortString() + " to " + side);
                    }
                }
                if (!volcano.wet(c) && volcano.off[c] < 1.5F && hidden(volcano, c)) {
                    hidden++;
                    if (hidden <= 3) notes.add("lava out of sight from " + x + " " + (volcano.ground(c) + 1) + " " + z);
                }
            }
            long key = WatercourseTerrain.key(volcano.x0, volcano.z0);
            // Land that isn't there has nothing to compare.
            Map<Long, BlockState> before = unloaded > 0 ? null : AUDITS.put(key, seen);
            Integer woodBefore = unloaded > 0 ? null : WOOD.put(key, wood);
            int changed = 0;
            if (before != null) {
                var places = new HashSet<>(before.keySet());
                places.addAll(seen.keySet());
                for (long place : places) {
                    if (Objects.equals(before.get(place), seen.get(place))) continue;
                    changed++;
                    notes.addFirst("changed " + BlockPos.of(place).toShortString() + ": " + before.get(place) + " to " + seen.get(place));
                }
            }
            reply(source, volcano.describe());
            reply(source, String.format(Locale.ROOT, "  %d lava, %d missing, %d open, %d stray, %d beside water, %d to burn near it, %d on fire, %d of wood and plants%s, %d hidden edges, %s%s",
                    lava, missing, open, stray, touching, fuel, fire, wood, woodBefore == null ? "" : " (" + woodBefore + " before)", hidden,
                    before == null ? unloaded > 0 ? "not compared" : "first audit" : changed + " changed", unloaded > 0 ? ", " + unloaded + " columns not loaded" : ""));
            notes.stream().limit(14).forEach(note -> reply(source, "  " + note));
            faults += missing + open + stray + touching + fuel + fire + changed;
        }
        reply(source, "Volcano audit done, " + faults + " faults");
        return faults;
    }

    /**
     * Whether someone who walks to an edge over lava can't see any of it five blocks before: the edge stands high over it, and
     * nothing further off shows either.
     */
    private static boolean hidden(Volcano volcano, int c) {
        for (int[] side : CoralFalls.SIDES) {
            int n = volcano.beside(c, side);
            if (n < 0 || !volcano.wet(n) || volcano.ground(c) - volcano.level[n] < 3) continue;
            int x = volcano.x0 + c / volcano.deep;
            int z = volcano.z0 + c % volcano.deep;
            int eye = volcano.index(x - 5 * side[0], z - 5 * side[1]);
            if (eye < 0 || volcano.wet(eye) || Math.abs(volcano.ground(eye) - volcano.ground(c)) > 3) continue;
            double from = volcano.ground(eye) + 2.6;
            boolean sees = false;
            for (int k = -4; k <= 4 && !sees; k++) {
                double steepest = Double.NEGATIVE_INFINITY;
                double angle = Math.atan2(side[1], side[0]) + k * 0.16;
                for (int far = 1; far <= 40 && !sees; far++) {
                    int at = volcano.index((int) Math.floor(volcano.x0 + eye / volcano.deep + 0.5 + far * Math.cos(angle)),
                            (int) Math.floor(volcano.z0 + eye % volcano.deep + 0.5 + far * Math.sin(angle)));
                    if (at < 0) break;
                    double slope = ((volcano.wet(at) ? Math.max(volcano.level[at], volcano.spill[at]) : volcano.ground(at)) + 1 - from) / far;
                    if (slope <= steepest) continue;
                    steepest = slope;
                    sees = volcano.wet(at);
                }
            }
            if (!sees) return true;
        }
        return false;
    }

    private static int check(CommandSourceStack source, int radius) {
        int x = Math.floorDiv((int) Math.floor(source.getPosition().x), VolcanoFalls.SQUARE);
        int z = Math.floorDiv((int) Math.floor(source.getPosition().z), VolcanoFalls.SQUARE);
        List<int[]> squares = new ArrayList<>();
        for (int i = -radius; i <= radius; i++) for (int j = -radius; j <= radius; j++) squares.add(new int[]{x + i, z + j});
        var ordered = VolcanoFalls.detached(source.getLevel());
        Map<int[], Volcano> first = new HashMap<>();
        for (int[] square : squares) first.put(square, ordered.at(square[0], square[1]));
        List<int[]> shuffled = new ArrayList<>(squares);
        Collections.shuffle(shuffled, new Random(System.nanoTime()));
        var parallel = VolcanoFalls.detached(source.getLevel());
        shuffled.parallelStream().forEach(square -> parallel.at(square[0], square[1]));
        var shared = VolcanoFalls.of(source.getLevel());
        int volcanoes = 0;
        int differ = 0;
        for (int[] square : squares) {
            Volcano volcano = first.get(square);
            if (volcano != null) volcanoes++;
            if (!Volcano.same(volcano, parallel.at(square[0], square[1])) || !Volcano.same(volcano, shared.at(square[0], square[1]))) differ++;
        }
        reply(source, "Volcanoes of " + squares.size() + " squares in order, shuffled and from the shared cache: " + volcanoes + " volcanoes, "
                + (differ == 0 ? "all identical" : differ + " differ"));
        return differ == 0 ? 1 : 0;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
