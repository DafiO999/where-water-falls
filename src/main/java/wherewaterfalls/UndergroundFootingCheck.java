package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Development command {@code /wwf underground footing}: measures how much rock an underground river leaves between its
 * caverns and the open caves under, over and beside them, and names places to see the thinnest from the cave below.
 */
final class UndergroundFootingCheck {
    /** How far from a cavern an open cave still counts. */
    private static final int REACH = 24;
    /** A floor this thin over a cave looks like a shelf. */
    private static final int THIN = 4;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** Counts of floor thickness over a cave: up to 2, 3 to 4, 5 to 7, 8 or more. */
    private static final class Tally {
        private final int[] counts = new int[4];
        private long sum;

        void add(int thick) {
            counts[thick <= 2 ? 0 : thick <= 4 ? 1 : thick <= 7 ? 2 : 3]++;
            sum += thick;
        }

        @Override
        public String toString() {
            int all = Math.max(1, counts[0] + counts[1] + counts[2] + counts[3]);
            return String.format(Locale.ROOT, "%d/%d/%d/%d mean %.1f", counts[0], counts[1], counts[2], counts[3],
                    (double) sum / all);
        }
    }

    private UndergroundFootingCheck() {}

    static void register() {
        WaterfallPlatform.registerCommands(dispatcher -> dispatcher.register(Commands.literal("wwf")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("underground").then(Commands.literal("footing")
                        .executes(context -> measure(context.getSource(), 3))
                        .then(Commands.argument("views", IntegerArgumentType.integer(0, 20)).executes(context ->
                                measure(context.getSource(), IntegerArgumentType.getInteger(context, "views"))))))));
    }

    private static int measure(CommandSourceStack source, int views) {
        ServerLevel level = source.getLevel();
        UndergroundRiver river = UndergroundFeature.river(level, net.minecraft.core.BlockPos.containing(source.getPosition()));
        if (river == null) {
            reply(source, "footing: no underground river in this cell");
            return 0;
        }
        Tally water = new Tally();
        Tally floors = new Tally();
        Map<Long, int[]> thin = new HashMap<>();
        int unloaded = 0;
        int pairs = 0;
        int flat = 0;
        int roofs = 0;
        int thinRoofs = 0;
        int walls = 0;
        int thinWalls = 0;
        for (int cx = river.minX >> 4; cx <= river.maxX >> 4; cx++) {
            for (int cz = river.minZ >> 4; cz <= river.maxZ >> 4; cz++) {
                if (level.getChunkSource().getChunkNow(cx, cz) == null) {
                    unloaded++;
                    continue;
                }
                var field = UndergroundFeature.loaded(level, river, new ChunkPos(cx, cz));
                if (field == null) continue;
                int[][] under = new int[16][16];
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        var column = field[dx + 1][dz + 1];
                        if (column == null || column.solid() || column.outside()) continue;
                        int x = (cx << 4) + dx;
                        int z = (cz << 4) + dz;
                        int base = column.behind() == Integer.MIN_VALUE ? column.floor() : column.ledge();
                        int thick = run(level, x, base, z, 0, -1, 0, true, REACH);
                        int gap = thick >= REACH ? 0 : run(level, x, base - thick, z, 0, -1, 0, false, REACH);
                        if (thick > 0 && gap >= 2) {
                            (column.wet() ? water : floors).add(thick);
                            under[dx][dz] = base - thick;
                            if (thick <= THIN) thin.put(key(x, z), new int[]{x, base, z, thick, gap});
                            if (dx > 0 && under[dx - 1][dz] != 0) {
                                pairs++;
                                if (under[dx - 1][dz] == under[dx][dz]) flat++;
                            }
                            if (dz > 0 && under[dx][dz - 1] != 0) {
                                pairs++;
                                if (under[dx][dz - 1] == under[dx][dz]) flat++;
                            }
                        }
                        int roof = Math.max(column.roof(), column.spring()) + 1;
                        int over = run(level, x, roof, z, 0, 1, 0, true, 8);
                        if (over > 0 && over < 8 && run(level, x, roof + over, z, 0, 1, 0, false, 4) >= 3) {
                            roofs++;
                            if (over <= 2) thinRoofs++;
                        }
                        for (int[] side : SIDES) {
                            var beside = field[dx + 1 + side[0]][dz + 1 + side[1]];
                            for (int y = base + 1; y <= column.roof(); y++) {
                                if (!column.open(y) || beside != null && beside.open(y)) continue;
                                int wall = run(level, x + side[0], y, z + side[1], side[0], 0, side[1], true, 6);
                                if (wall == 0 || wall == 6 || run(level, x + side[0] * (wall + 1), y,
                                        z + side[1] * (wall + 1), side[0], 0, side[1], false, 3) < 3) {
                                    continue;
                                }
                                walls++;
                                if (wall <= 2) thinWalls++;
                            }
                        }
                    }
                }
            }
        }
        reply(source, String.format(Locale.ROOT, "footing: %d chunks not loaded; rock over caves (to 2/3-4/5-7/8+) water %s,"
                        + " floors %s; %d%% of undersides level; roofs %d of %d thin, walls %d of %d thin", unloaded, water, floors,
                pairs == 0 ? 0 : flat * 100 / pairs, thinRoofs, roofs, thinWalls, walls));
        List<List<int[]>> shelves = shelves(thin);
        for (List<int[]> shelf : shelves.subList(0, Math.min(views, shelves.size()))) {
            int[] middle = middle(shelf);
            reply(source, String.format(Locale.ROOT, "shelf of %d at %d %d %d, %d thick over %d: %s", shelf.size(),
                    middle[0], middle[1], middle[2], middle[3], middle[4], view(level, middle)));
        }
        return thin.size();
    }

    /** How many blocks in a row are rock, or open. */
    private static int run(ServerLevel level, int x, int y, int z, int dx, int dy, int dz, boolean rock, int most) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, y, z);
        int length = 0;
        while (length < most && WatercourseFeature.holds(level.getBlockState(pos)) == rock) {
            length++;
            pos.move(dx, dy, dz);
        }
        return length;
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }

    /** The thin floors joined into shelves, largest first. */
    private static List<List<int[]>> shelves(Map<Long, int[]> thin) {
        Set<Long> seen = new HashSet<>();
        List<List<int[]>> shelves = new ArrayList<>();
        for (int[] start : thin.values()) {
            if (!seen.add(key(start[0], start[2]))) continue;
            List<int[]> shelf = new ArrayList<>();
            ArrayDeque<int[]> queue = new ArrayDeque<>(List.of(start));
            while (!queue.isEmpty()) {
                int[] at = queue.poll();
                shelf.add(at);
                for (int[] side : SIDES) {
                    int[] next = thin.get(key(at[0] + side[0], at[2] + side[1]));
                    if (next != null && seen.add(key(next[0], next[2]))) queue.add(next);
                }
            }
            shelves.add(shelf);
        }
        shelves.sort((a, b) -> a.size() != b.size() ? b.size() - a.size() : a.getFirst()[0] != b.getFirst()[0]
                ? a.getFirst()[0] - b.getFirst()[0] : a.getFirst()[2] - b.getFirst()[2]);
        return shelves;
    }

    /** The column of a shelf nearest to its middle. */
    private static int[] middle(List<int[]> shelf) {
        double x = shelf.stream().mapToInt(at -> at[0]).average().orElseThrow();
        double z = shelf.stream().mapToInt(at -> at[2]).average().orElseThrow();
        int[] best = shelf.getFirst();
        for (int[] at : shelf) {
            if (Math.hypot(at[0] - x, at[2] - z) < Math.hypot(best[0] - x, best[2] - z)) best = at;
        }
        return best;
    }

    /** A place in the cave below that looks up at a shelf from as far as the cave allows. */
    private static String view(ServerLevel level, int[] shelf) {
        Vec3 target = new Vec3(shelf[0] + 0.5, shelf[1] - shelf[3] - 0.2, shelf[2] + 0.5);
        Vec3 best = null;
        double farthest = 0;
        for (int turn = 0; turn < 24; turn++) {
            double angle = turn * Math.PI / 12;
            for (double away = 4; away <= 18; away++) {
                for (int down = 1; down <= Math.min(9, shelf[4]); down += 2) {
                    Vec3 eye = target.add(Math.cos(angle) * away, 0.7 - down, Math.sin(angle) * away);
                    BlockPos at = BlockPos.containing(eye);
                    if (level.getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4) == null
                            || !level.getBlockState(at).isAir() || !level.getBlockState(at.above()).isAir()) {
                        continue;
                    }
                    double worth = away - Math.abs(down - 4) * 0.8;
                    if (worth > farthest && level.clip(new ClipContext(eye, target, ClipContext.Block.VISUAL,
                            ClipContext.Fluid.NONE, CollisionContext.empty())).getType() == HitResult.Type.MISS) {
                        farthest = worth;
                        best = eye;
                    }
                }
            }
        }
        if (best == null) return "no view";
        Vec3 look = target.subtract(best);
        return String.format(Locale.ROOT, "/tp @s %.1f %.1f %.1f %.0f %.0f", best.x, best.y - 1.6, best.z,
                Math.toDegrees(Math.atan2(look.z, look.x)) - 90,
                -Math.toDegrees(Math.atan2(look.y, Math.hypot(look.x, look.z))));
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
