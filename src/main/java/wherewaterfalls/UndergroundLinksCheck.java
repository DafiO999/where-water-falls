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
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Development command {@code /wwf underground links}: compares the caves around an underground river with what they
 * were before it, and lists every place where a player can no longer get from one to the next, or into the river's own
 * caverns. A way counts when it is two blocks high. Only ways close by count, not one that leads all around.
 */
final class UndergroundLinksCheck {
    private static final byte WAS = 1;
    private static final byte NOW = 2;
    private static final byte HALL = 4;
    /** Loaded land beside the river that is looked at too. */
    private static final int MARGIN = 16;
    /** Ways are looked for in cubes of this size, and now also this far around them. */
    private static final int CUBE = 32;
    private static final int AROUND = 16;
    /** A space smaller than this many places to stand in is only a nook. */
    private static final int NOOK = 24;
    /** Cut ways closer together than this are one. */
    private static final int SAME = 12;

    private final ServerLevel level;
    private final UndergroundRiver river;
    private final int x0;
    private final int y0;
    private final int z0;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final byte[] marks;
    private final Map<Long, String> parts = new HashMap<>();
    private final Map<Long, UndergroundFeature.Column[][]> fields = new HashMap<>();
    private final int[] steps;
    /** Scratch for searches: which one last saw a place, and from where. */
    private final int[] seen;
    private final int[] group;
    private int search;

    /**
     * A way that is gone.
     *
     * @param hall whether it led into a cavern of the river
     * @param size places to stand in the smaller of the two spaces it joined, as far as was looked
     * @param from the last open place before what closes it
     */
    private record Cut(int x, int y, int z, boolean hall, int size, Map<String, Integer> by, int from, int length) {}

    private UndergroundLinksCheck(ServerLevel level, UndergroundRiver river) {
        this.level = level;
        this.river = river;
        x0 = river.minX - MARGIN;
        z0 = river.minZ - MARGIN;
        sizeX = river.maxX + MARGIN - x0 + 1;
        sizeZ = river.maxZ + MARGIN - z0 + 1;
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int i = 0; i < river.points.size(); i++) {
            low = Math.min(low, river.points.level[i]);
            high = Math.max(high, river.points.level[i] + river.points.roof[i]);
        }
        for (var hall : river.halls) high = Math.max(high, hall.top());
        y0 = Math.max(level.getMinY(), low - 40);
        sizeY = high + 24 - y0 + 1;
        marks = new byte[sizeX * sizeY * sizeZ];
        seen = new int[marks.length];
        group = new int[marks.length];
        steps = new int[]{1, -1, sizeX, -sizeX, sizeX * sizeZ, -sizeX * sizeZ};
    }

    static void register() {
        WaterfallPlatform.registerCommands(dispatcher -> dispatcher.register(Commands.literal("wwf")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("underground").then(Commands.literal("links")
                        .executes(context -> measure(context.getSource(), 5))
                        .then(Commands.argument("views", IntegerArgumentType.integer(0, 60)).executes(context ->
                                measure(context.getSource(), IntegerArgumentType.getInteger(context, "views"))))))));
    }

    private static int measure(CommandSourceStack source, int views) {
        UndergroundRiver river = UndergroundFeature.river(source.getLevel(), net.minecraft.core.BlockPos.containing(source.getPosition()));
        if (river == null) {
            reply(source, "links: no underground river in this cell");
            return 0;
        }
        UndergroundLinksCheck check = new UndergroundLinksCheck(source.getLevel(), river);
        String space = check.read();
        List<Cut> cuts = check.cuts();
        int halls = (int) cuts.stream().filter(Cut::hall).count();
        Map<String, Integer> by = new TreeMap<>();
        for (Cut cut : cuts) by.merge(main(cut), 1, Integer::sum);
        // Mineshafts, geodes and what else the game puts into caves after the river.
        int game = by.entrySet().stream().filter(one -> one.getKey().startsWith("land") || one.getKey().startsWith("hall"))
                .mapToInt(Map.Entry::getValue).sum();
        reply(source, String.format(Locale.ROOT, "links: %d cut by the river and %d by the game, %d between caves and %d into caverns, %d of them large; by %s; %s",
                cuts.size() - game, game, cuts.size() - halls, halls, cuts.stream().filter(cut -> cut.size >= 200).count(), by, space));
        for (Cut cut : cuts.subList(0, Math.min(views, cuts.size()))) {
            reply(source, String.format(Locale.ROOT, "cut %s at %d %d %d, space of %d behind it, %d long, %s: %s",
                    cut.hall ? "into a cavern" : "between caves", cut.x, cut.y, cut.z, cut.size, cut.length, cut.by,
                    check.view(cut)));
        }
        return cuts.size();
    }

    private static String main(Cut cut) {
        return cut.by.entrySet().stream().max(Map.Entry.<String, Integer>comparingByValue()
                .thenComparing(Map.Entry.comparingByKey())).map(Map.Entry::getKey).orElse("nothing");
    }

    private int at(int x, int y, int z) {
        return ((y - y0) * sizeZ + z - z0) * sizeX + x - x0;
    }

    private int x(int at) {
        return at % sizeX + x0;
    }

    private int z(int at) {
        return at / sizeX % sizeZ + z0;
    }

    private int y(int at) {
        return at / (sizeX * sizeZ) + y0;
    }

    /** Reads the land as it was and as it is; tells how much of the caves was filled. */
    private String read() {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        long open = 0;
        Map<String, Integer> filled = new TreeMap<>();
        for (int cx = x0 >> 4; cx <= x0 + sizeX - 1 >> 4; cx++) {
            for (int cz = z0 >> 4; cz <= z0 + sizeZ - 1 >> 4; cz++) {
                var chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                ChunkPos at = new ChunkPos(cx, cz);
                var field = UndergroundFeature.loaded(level, river, at);
                if (field != null) fields.put(ChunkPos.pack(cx, cz), field);
                var before = UndergroundBracing.before(chunk);
                if (field != null) {
                    UndergroundBracing.parts(river, field, at, chunk, (x, z) -> level.getChunkSource().getChunkNow(x, z))
                            .forEach((place, part) -> parts.put(place.asLong(), part));
                }
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        int x = (cx << 4) + dx;
                        int z = (cz << 4) + dz;
                        if (x < x0 || x >= x0 + sizeX || z < z0 || z >= z0 + sizeZ) continue;
                        var column = field == null ? null : field[dx + 1][dz + 1];
                        int top = Math.min(y0 + sizeY - 1, chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, dx, dz));
                        for (int y = y0; y <= top; y++) {
                            byte mark = 0;
                            var state = chunk.getBlockState(pos.set(x, y, z));
                            if (state.getFluidState().isEmpty() && !WatercourseFeature.holds(state)) mark |= NOW;
                            // A flooded cave leads nowhere on foot, and its water is walled off on purpose.
                            boolean flooded = !state.getFluidState().isEmpty()
                                    && (column == null || !column.still(y) && !column.falling(y));
                            if (!flooded && before.test(pos)) mark |= WAS;
                            if (column != null && column.open(y) && !column.still(y) && !column.falling(y)) mark |= HALL;
                            marks[at(x, y, z)] = mark;
                            if ((mark & WAS) == 0) continue;
                            open++;
                            if ((mark & NOW) == 0) filled.merge(part(x, y, z), 1, Integer::sum);
                        }
                    }
                }
            }
        }
        return filled + " of " + open + " open blocks filled";
    }

    /** What made a place solid. */
    private String part(int x, int y, int z) {
        String part = parts.get(BlockPos.asLong(x, y, z));
        if (part != null) return part;
        var field = fields.get(ChunkPos.pack(x >> 4, z >> 4));
        String now = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(level.getBlockState(new BlockPos(x, y, z)).getBlock()).getPath();
        String land = "land " + now;
        if (field == null) return land;
        var column = field[(x & 15) + 1][(z & 15) + 1];
        if (column == null) return land;
        for (int[] side : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            var beside = field[(x & 15) + 1 + side[0]][(z & 15) + 1 + side[1]];
            if (beside != null && beside.wet() && y > beside.floor() && y <= Math.max(beside.water(), beside.spill())) return "bank";
        }
        if (column.solid()) return land;
        if (y <= column.floor() && y > column.floor() - UndergroundFeature.FOOTING) return "floor";
        return column.open(y) ? "hall " + now : land;
    }

    private boolean stood(int at) {
        int above = at + sizeX * sizeZ;
        return above < marks.length && (marks[at] & (WAS | HALL)) != 0 && (marks[above] & (WAS | HALL)) != 0;
    }

    private boolean stands(int at) {
        int above = at + sizeX * sizeZ;
        return above < marks.length && (marks[at] & marks[above] & NOW) != 0;
    }

    private List<Cut> cuts() {
        List<Cut> found = new ArrayList<>();
        int step = CUBE / 2;
        for (int y = y0; y < y0 + sizeY; y += step) {
            for (int z = z0; z < z0 + sizeZ; z += step) {
                for (int x = x0; x < x0 + sizeX; x += step) cube(x, y, z, found);
            }
        }
        // The largest first; every cut is found again in the cubes beside its own.
        found.sort((a, b) -> b.size != a.size ? b.size - a.size : a.length != b.length ? a.length - b.length : a.from - b.from);
        List<Cut> cuts = new ArrayList<>();
        for (Cut cut : found) {
            if (cuts.stream().noneMatch(other -> Math.abs(other.x - cut.x) <= SAME && Math.abs(other.y - cut.y) <= SAME
                    && Math.abs(other.z - cut.z) <= SAME)) {
                cuts.add(cut);
            }
        }
        return cuts;
    }

    /** A box of places, both ends included. */
    private record Box(int x0, int y0, int z0, int x1, int y1, int z1) {}

    private Box box(int x, int y, int z, int more) {
        return new Box(Math.max(x0, x - more), Math.max(y0, y - more), Math.max(z0, z - more),
                Math.min(x0 + sizeX - 1, x + CUBE - 1 + more), Math.min(y0 + sizeY - 1, y + CUBE - 1 + more),
                Math.min(z0 + sizeZ - 1, z + CUBE - 1 + more));
    }

    private int go(int at, int step, Box box) {
        int x = x(at) + (step == 0 ? 1 : step == 1 ? -1 : 0);
        int z = z(at) + (step == 2 ? 1 : step == 3 ? -1 : 0);
        int y = y(at) + (step == 4 ? 1 : step == 5 ? -1 : 0);
        return x < box.x0 || x > box.x1 || y < box.y0 || y > box.y1 || z < box.z0 || z > box.z1 ? -1 : at + steps[step];
    }

    private void cube(int cx, int cy, int cz, List<Cut> found) {
        Box box = box(cx, cy, cz, 0);
        boolean lost = false;
        for (int y = box.y0; y <= box.y1 && !lost; y++) {
            for (int z = box.z0; z <= box.z1 && !lost; z++) {
                for (int x = box.x0; x <= box.x1 && !lost; x++) lost = stood(at(x, y, z)) && !stands(at(x, y, z));
            }
        }
        if (!lost) return;
        Box wide = box(cx, cy, cz, AROUND);
        int[] queue = new int[(wide.x1 - wide.x0 + 1) * (wide.y1 - wide.y0 + 1) * (wide.z1 - wide.z0 + 1)];
        // The spaces there are now, each with a number of its own.
        int now = ++search;
        int spaces = 0;
        List<Integer> sizes = new ArrayList<>();
        for (int y = wide.y0; y <= wide.y1; y++) {
            for (int z = wide.z0; z <= wide.z1; z++) {
                for (int x = wide.x0; x <= wide.x1; x++) {
                    int start = at(x, y, z);
                    if (seen[start] == now || !stands(start)) continue;
                    int head = 0;
                    int tail = 0;
                    queue[tail++] = start;
                    seen[start] = now;
                    while (head < tail) {
                        int at = queue[head++];
                        group[at] = spaces;
                        for (int k = 0; k < 6; k++) {
                            int next = go(at, k, wide);
                            if (next < 0 || seen[next] == now || !stands(next)) continue;
                            seen[next] = now;
                            queue[tail++] = next;
                        }
                    }
                    sizes.add(tail);
                    spaces++;
                }
            }
        }
        int[] space = new int[queue.length];
        // The spaces there were, and into which of those of now each has come apart.
        int was = ++search;
        for (int y = box.y0; y <= box.y1; y++) {
            for (int z = box.z0; z <= box.z1; z++) {
                for (int x = box.x0; x <= box.x1; x++) {
                    int start = at(x, y, z);
                    if (seen[start] == was || !stood(start)) continue;
                    int head = 0;
                    int tail = 0;
                    queue[tail++] = start;
                    int[] kept = new int[spaces];
                    space(start, now, was, kept, space, 0);
                    while (head < tail) {
                        int at = queue[head++];
                        for (int k = 0; k < 6; k++) {
                            int next = go(at, k, box);
                            if (next < 0 || seen[next] == was || !stood(next)) continue;
                            space(next, now, was, kept, space, tail);
                            queue[tail++] = next;
                        }
                    }
                    int pieces = 0;
                    for (int size : kept) if (size >= NOOK) pieces++;
                    if (pieces > 1) apart(Arrays.copyOf(queue, tail), space, kept, sizes, box, found);
                }
            }
        }
    }

    private void space(int at, int now, int was, int[] kept, int[] space, int index) {
        space[index] = seen[at] == now && stands(at) ? group[at] : -1;
        if (space[index] >= 0) kept[space[index]]++;
        seen[at] = was;
    }

    /** Finds the shortest lost way from each piece of a space to the largest. */
    private void apart(int[] places, int[] space, int[] kept, List<Integer> sizes, Box box, List<Cut> found) {
        Map<Integer, Integer> index = new HashMap<>();
        for (int i = 0; i < places.length; i++) index.put(places[i], i);
        int main = 0;
        for (int i = 1; i < kept.length; i++) if (kept[i] > kept[main]) main = i;
        for (int piece = 0; piece < kept.length; piece++) {
            if (piece == main || kept[piece] < NOOK) continue;
            int[] from = new int[places.length];
            Arrays.fill(from, -2);
            int[] queue = new int[places.length];
            int head = 0;
            int tail = 0;
            for (int i = 0; i < places.length; i++) {
                if (space[i] != piece) continue;
                from[i] = -1;
                queue[tail++] = i;
            }
            int end = -1;
            while (head < tail && end < 0) {
                int i = queue[head++];
                for (int k = 0; k < 6 && end < 0; k++) {
                    int next = go(places[i], k, box);
                    Integer j = next < 0 ? null : index.get(next);
                    if (j == null || from[j] != -2) continue;
                    from[j] = i;
                    queue[tail++] = j;
                    if (space[j] >= 0 && space[j] != piece && kept[space[j]] >= NOOK) end = j;
                }
            }
            if (end < 0) continue;
            Map<String, Integer> by = new TreeMap<>();
            List<Integer> way = new ArrayList<>();
            int last = end;
            for (int i = from[end]; i >= 0 && space[i] != piece; i = from[i]) {
                way.add(places[i]);
                last = from[i];
            }
            for (int at : way) {
                for (int one : new int[]{at, at + sizeX * sizeZ}) {
                    if ((marks[one] & NOW) == 0) by.merge(part(x(one), y(one), z(one)), 1, Integer::sum);
                }
            }
            if (way.isEmpty()) continue;
            int middle = way.get(way.size() / 2);
            boolean hall = (marks[places[end]] & HALL) != 0 || (marks[places[last]] & HALL) != 0
                    || way.stream().anyMatch(at -> (marks[at] & HALL) != 0);
            found.add(new Cut(x(middle), y(middle), z(middle), hall, Math.min(sizes.get(piece), sizes.get(space[end])), by,
                    places[last], way.size()));
        }
    }

    /** A place in the open that looks at where a way is closed. */
    private String view(Cut cut) {
        Vec3 target = new Vec3(cut.x + 0.5, cut.y + 1, cut.z + 0.5);
        Vec3 near = new Vec3(x(cut.from) + 0.5, y(cut.from) + 1.2, z(cut.from) + 0.5);
        Vec3 best = null;
        double farthest = 0;
        for (int x = x(cut.from) - 12; x <= x(cut.from) + 12; x++) {
            for (int z = z(cut.from) - 12; z <= z(cut.from) + 12; z++) {
                for (int y = y(cut.from) - 5; y <= y(cut.from) + 7; y++) {
                    BlockPos at = new BlockPos(x, y, z);
                    if (level.getChunkSource().getChunkNow(x >> 4, z >> 4) == null || !level.getBlockState(at).isAir()
                            || !level.getBlockState(at.above()).isAir()) {
                        continue;
                    }
                    Vec3 eye = new Vec3(x + 0.5, y + 1.6, z + 0.5);
                    double away = eye.distanceTo(near);
                    double worth = away - Math.abs(eye.y - near.y - 1);
                    if (away > 13 || worth <= farthest || level.clip(new ClipContext(eye, near, ClipContext.Block.VISUAL,
                            ClipContext.Fluid.NONE, CollisionContext.empty())).getType() != HitResult.Type.MISS) {
                        continue;
                    }
                    farthest = worth;
                    best = eye;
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
