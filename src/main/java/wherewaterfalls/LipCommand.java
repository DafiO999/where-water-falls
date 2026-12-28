package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** {@code /wwf lips [radius]}: the thin edges of falls in the loaded land around, each with a place to see it from. */
final class LipCommand {
    /** Lips this close to one that is listed already belong to it. */
    private static final int APART = 14;
    private static final int LISTED = 12;
    /** How far out from an edge and how far above it the eyes are, nearest last. */
    private static final double[][] STANDS = {{6, 1.5}, {5, 2.5}, {4, 1.5}, {3, 1.5}, {2, 1.5}};

    private LipCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("lips")
                .executes(context -> list(context.getSource(), 96))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 256))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(Commands.literal("stir").then(Commands.argument("radius", IntegerArgumentType.integer(16, 256))
                        .executes(context -> stir(context.getSource(), IntegerArgumentType.getInteger(context, "radius")))));
    }

    /**
     * Wakes the water on and beside every thin edge, as a block placed next to it would, so an audit afterwards shows
     * whether it really stays.
     */
    private static int stir(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        java.util.Set<BlockPos> woken = new java.util.HashSet<>();
        for (BlockPos lip : lips(level, BlockPos.containing(source.getPosition()), radius)) {
            for (BlockPos pos : BlockPos.betweenClosed(lip.offset(-2, -3, -2), lip.offset(2, 1, 2))) {
                var fluid = level.getFluidState(pos);
                if (!fluid.isEmpty() && woken.add(pos.immutable())) level.scheduleTick(pos.immutable(), fluid.getType(), 5);
            }
        }
        reply(source, woken.size() + " blocks of water woken");
        return woken.size();
    }

    private static int list(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        BlockPos center = BlockPos.containing(source.getPosition());
        List<BlockPos> lips = lips(level, center, radius);
        // The nearest first, and of each edge only one place.
        lips.sort(Comparator.comparingDouble(lip -> lip.distSqr(center)));
        List<BlockPos> listed = new ArrayList<>();
        for (BlockPos lip : lips) {
            if (listed.size() >= LISTED) break;
            if (listed.stream().anyMatch(other -> other.closerThan(lip, APART))) continue;
            String view = view(level, lip);
            if (view == null) continue;
            listed.add(lip);
            long wide = lips.stream().filter(other -> other.getY() == lip.getY() && other.closerThan(lip, APART)).count();
            reply(source, String.format(Locale.ROOT, "Thin edge at %d %d %d, %d blocks of it nearby", lip.getX(), lip.getY(), lip.getZ(), wide));
            reply(source, "  /tp @s " + view);
        }
        reply(source, String.format(Locale.ROOT, "%d thin edge blocks within %d blocks, %d places listed", lips.size(), radius, listed.size()));
        return lips.size();
    }

    /** Every thin edge in the loaded land around a place. */
    private static List<BlockPos> lips(ServerLevel level, BlockPos center, int radius) {
        List<BlockPos> lips = new ArrayList<>();
        for (int cx = center.getX() - radius >> 4; cx <= center.getX() + radius >> 4; cx++) {
            for (int cz = center.getZ() - radius >> 4; cz <= center.getZ() + radius >> 4; cz++) {
                if (level.getChunkSource().getChunkNow(cx, cz) == null) continue;
                ChunkPos chunk = new ChunkPos(cx, cz);
                var surface = WatercourseFeature.loaded(level, chunk);
                var under = UndergroundFeature.loaded(level, chunk);
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        if (surface != null) add(level, lips, (cx << 4) + dx, (cz << 4) + dz, LipSlabs.range(surface[dx + 1][dz + 1]));
                        if (under != null) add(level, lips, (cx << 4) + dx, (cz << 4) + dz, LipSlabs.range(under[dx + 1][dz + 1]));
                    }
                }
            }
        }
        for (WeepingWalls.Wall wall : WeepingWalls.of(level).touching(center.getX() - radius, center.getZ() - radius,
                center.getX() + radius, center.getZ() + radius)) {
            for (int c = 0; c < wall.wet.length; c++) {
                int x = wall.x0 + c / wall.deep;
                int z = wall.z0 + c % wall.deep;
                if (!wall.wet[c] || level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) continue;
                add(level, lips, x, z, new int[]{wall.lowest(), wall.highest() + 1});
            }
        }
        return lips;
    }

    private static void add(ServerLevel level, List<BlockPos> lips, int x, int z, int[] range) {
        if (range == null) return;
        for (int y = range[0]; y <= range[1]; y++) {
            BlockPos pos = new BlockPos(x, y, z);
            if (LipSlabs.thin(level, pos)) lips.add(pos);
        }
    }

    /** A place in the open in front of a lip that looks back at it, or null where there is no room for one. */
    private static String view(ServerLevel level, BlockPos lip) {
        String view = view(level, lip, 1);
        return view == null ? view(level, lip, 0) : view;
    }

    /** The same with this much room on both sides. */
    private static String view(ServerLevel level, BlockPos lip, int room) {
        for (double[] stand : STANDS) {
            for (Direction side : Direction.Plane.HORIZONTAL) {
                if (!LipSlabs.over(level, lip, side)) continue;
                boolean clear = true;
                for (int out = 2; clear && out <= stand[0]; out++) {
                    int up = (int) Math.floor(0.5 + stand[1] * out / stand[0]);
                    for (int aside = -room; clear && aside <= room; aside++) {
                        clear = level.getBlockState(lip.relative(side, out).relative(side.getClockWise(), aside).above(up)).isAir();
                    }
                }
                if (!clear) continue;
                // A player's eyes are 1.62 above the feet.
                return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", lip.getX() + 0.5 + side.getStepX() * stand[0],
                        lip.getY() + 0.5 + stand[1] - 1.62, lip.getZ() + 0.5 + side.getStepZ() * stand[0],
                        side.getOpposite().toYRot(), Math.toDegrees(Math.atan2(stand[1] + 0.5, stand[0])));
            }
        }
        return null;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
