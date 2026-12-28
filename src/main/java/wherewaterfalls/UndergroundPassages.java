package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Keeps natural caves connected where the rock that carries an underground river, or the banks of its water, would
 * close them. Wherever spaces of a cave would come apart, a low, uneven way stays open between them, as deep under the
 * river's floor as it can lie; where water took the only way, a short one is dug beside it.
 *
 * <p>A chunk joins what lies inside it. For caves that go on into the next chunk, both agree on one place of their
 * common face, which each finds from the plan and the caves noted before the river, so a way of any length holds
 * together whatever order the chunks generate in.
 */
final class UndergroundPassages {
    private static final int NONE = Integer.MIN_VALUE;
    private static final long SALT = 0x506173736167L;
    /** A space with fewer places to stand in than this is a nook that needs no way. */
    private static final int NOOK = 24;
    /** Rock a way keeps between itself and a floor above it, wherever it can. */
    private static final int THICK = 5;
    private static final int FILLED = 3;
    private static final int DUG = 12;
    private static final int THIN = 15;
    /** What a way costs more where it climbs straight up, and along the chunk's edge, where it can't be widened. */
    private static final int CLIMB = 14;
    private static final int RIM = 2;
    private static final int DEAREST = 6000;
    /** Blocks that may be dug for one way. */
    private static final int MOST_DUG = 48;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** What a chunk was like before the river, counted from its first column; reaches one column beyond it. */
    interface Before {
        boolean open(int dx, int y, int dz);
    }

    private final UndergroundRiver river;
    private final UndergroundFeature.Column[][] field;
    /** The plan alone, with {@code ring} columns around the chunk. */
    private final UndergroundFeature.Column[][] plan;
    private final int ring;
    private final Before caves;
    private final ChunkAccess access;
    private final int x0;
    private final int z0;
    private final int low;
    private final int layers;

    private final boolean[] was;
    private final boolean[] open;
    private final boolean[] free;
    private final boolean[] kept;
    private final List<BlockPos> dug = new ArrayList<>();
    private boolean digging;

    private UndergroundPassages(UndergroundRiver river, UndergroundFeature.Column[][] field,
                                UndergroundFeature.Column[][] plan, int ring, Before caves, ChunkAccess access, int low,
                                int high) {
        this.river = river;
        this.field = field;
        this.plan = plan;
        this.ring = ring;
        this.caves = caves;
        this.access = access;
        this.low = low;
        layers = high - low + 1;
        x0 = access.getPos().getMinBlockX();
        z0 = access.getPos().getMinBlockZ();
        was = new boolean[layers << 8];
        open = new boolean[layers << 8];
        free = new boolean[layers << 8];
        kept = new boolean[layers << 8];
    }

    /**
     * Takes the places that have to stay open out of {@code rock}, and returns those that have to be dug on top.
     *
     * @param low  the lowest height whose caves are noted
     * @param high the highest
     */
    static List<BlockPos> keep(UndergroundRiver river, UndergroundFeature.Column[][] field,
                               UndergroundFeature.Column[][] plan, int ring, Before caves, ChunkAccess access, int low,
                               int high, List<BlockPos> rock) {
        UndergroundPassages passages = new UndergroundPassages(river, field, plan, ring, caves, access, low, high);
        if (!passages.read(rock)) return List.of();
        passages.join();
        rock.removeIf(pos -> pos.getY() >= low && pos.getY() <= high
                && passages.kept[passages.at(pos.getX() - passages.x0, pos.getY(), pos.getZ() - passages.z0)]);
        return passages.dug;
    }

    private int at(int dx, int y, int dz) {
        return y - low << 8 | dz << 4 | dx;
    }

    /** Reads the chunk; false when nothing of its caves is closed. */
    private boolean read(List<BlockPos> rock) {
        Set<BlockPos> filled = new HashSet<>(rock);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        boolean closed = false;
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                var column = field[dx + 1][dz + 1];
                for (int y = low; y < low + layers; y++) {
                    int at = at(dx, y, dz);
                    boolean cave = caves.open(dx, y, dz);
                    boolean hall = column != null && column.open(y);
                    was[at] = cave || hall;
                    if (hall) {
                        open[at] = free[at] = !column.still(y) && !column.falling(y);
                        continue;
                    }
                    if (!cave) continue;
                    pos.set(x0 + dx, y, z0 + dz);
                    boolean held = held(dx, y, dz);
                    open[at] = !held && !filled.contains(pos);
                    closed |= !open[at];
                    free[at] = open[at] || !held && !bed(column, y) && !access.getFluidState(pos).is(FluidTags.LAVA);
                }
            }
        }
        return closed;
    }

    /** Whether a place is made solid to hold water or because it is part of a floor, a wall or a roof. */
    private boolean held(int dx, int y, int dz) {
        var column = field[dx + 1][dz + 1];
        if (column != null && !column.solid()) {
            if (column.outside()) return false;
            if (y <= column.floor() && y > column.floor() - UndergroundFeature.FOOTING) return true;
            if (y > column.floor() && y <= Math.max(column.roof(), column.spring())) return true;
            if (column.behind() != NONE && (y == column.ledge() || y == column.behind() + 1)) return true;
            if (y == column.roof() + 1 && column.wet() && column.roof() == column.water()) return true;
        }
        for (int[] side : SIDES) {
            var beside = field[dx + 1 + side[0]][dz + 1 + side[1]];
            if (beside == null || !beside.wet()) continue;
            if (y > beside.floor() && y <= Math.max(beside.water(), beside.spill())) return true;
            if (beside.face() != null && beside.face().hold() != NONE && y > beside.face().pool()
                    && y <= beside.face().hold()) {
                return true;
            }
            if (beside.spring() != NONE && y >= beside.spring() - 1 && y <= beside.spring()) return true;
        }
        return false;
    }

    /** Whether a place lies in or right under the bed of a column's water. */
    private static boolean bed(UndergroundFeature.Column column, int y) {
        return column != null && column.wet() && y >= column.floor() - 2 && y <= Math.max(column.water(), column.spill());
    }

    /** Whether digging would come too close to water here. */
    private boolean guarded(int dx, int y, int dz) {
        for (int a = -1; a <= 1; a++) for (int b = -1; b <= 1; b++) if (wets(field[dx + 1 + a][dz + 1 + b], y)) return true;
        return false;
    }

    /** Whether the water of a column needs the rock beside or under it at a height. */
    private static boolean wets(UndergroundFeature.Column column, int y) {
        if (column == null || !column.wet()) return false;
        if (column.sunk()) return y >= column.floor() - 2;
        int top = Math.max(column.water(), column.spill()) + 1;
        if (column.face() != null && column.face().hold() != NONE) top = Math.max(top, column.face().hold() + 1);
        if (column.spring() != NONE && y >= column.spring() - 2 && y <= column.spring() + 1) return true;
        return y >= column.floor() - 2 && y <= top;
    }

    // --- the places neighbours agree on

    /**
     * Finds the places where caves go on into a neighbouring chunk, one for each opening of the common face. False
     * where no floor is near the face, so nothing is closed there on either side.
     */
    private boolean doors(int side, List<Integer> doors) {
        int[] way = SIDES[side];
        int depth = way[0] + way[1] > 0 ? 15 : 0;
        int beyond = depth + way[0] + way[1];
        // Both chunks have noted their caves around the floors they both see near the face.
        int from = Integer.MAX_VALUE;
        int to = NONE;
        for (int t = 0; t < 16; t++) {
            for (int away = -ring + 1; away <= ring; away++) {
                int k = (way[0] + way[1] > 0 ? 15 : -1) + away;
                var column = way[0] != 0 ? plan[k + ring][t + ring] : plan[t + ring][k + ring];
                if (column == null || column.solid() || column.outside()) continue;
                from = Math.min(from, UndergroundBracing.base(column) - UndergroundBracing.DEEPEST);
                to = Math.max(to, column.roof() + 6);
            }
        }
        if (to == NONE) return false;
        from = Math.max(from, low);
        to = Math.min(to, low + layers - 2);
        if (from >= to) return false;
        int rows = to - from + 1;
        boolean[] passes = new boolean[(rows + 1) * 16];
        for (int row = 0; row <= rows; row++) {
            for (int t = 0; t < 16; t++) {
                passes[row * 16 + t] = way[0] != 0 ? passes(depth, from + row, t) && passes(beyond, from + row, t)
                        : passes(t, from + row, depth) && passes(t, from + row, beyond);
            }
        }
        boolean[] seen = new boolean[rows * 16];
        int[] queue = new int[rows * 16];
        for (int start = 0; start < seen.length; start++) {
            if (seen[start] || !passes[start] || !passes[start + 16]) continue;
            int head = 0;
            int tail = 0;
            queue[tail++] = start;
            seen[start] = true;
            int best = -1;
            int least = Integer.MAX_VALUE;
            while (head < tail) {
                int i = queue[head++];
                int t = i & 15;
                int y = from + (i >> 4);
                int cost = way[0] != 0 ? Math.max(worth(depth, y, t), worth(beyond, y, t))
                        : Math.max(worth(t, y, depth), worth(t, y, beyond));
                cost = cost * 16 + Math.abs(t * 2 - 15);
                if (cost < least) {
                    least = cost;
                    best = i;
                }
                for (int k = 0; k < 4; k++) {
                    int next = k == 0 ? i + 16 : k == 1 ? i - 16 : k == 2 ? i + 1 : i - 1;
                    if (next < 0 || next >= seen.length || k > 1 && next >> 4 != i >> 4 || seen[next] || !passes[next]
                            || !passes[next + 16]) {
                        continue;
                    }
                    seen[next] = true;
                    queue[tail++] = next;
                }
            }
            int t = best & 15;
            int y = from + (best >> 4);
            doors.add(way[0] != 0 ? at(depth, y, t) : at(t, y, depth));
        }
        return true;
    }

    /** Whether a cave or the cavern can stay open here, by the plan and the noted caves alone. */
    private boolean passes(int dx, int y, int dz) {
        var column = plan[dx + ring][dz + ring];
        if (column != null && column.open(y)) return !column.still(y);
        if (!caves.open(dx, y, dz)) return false;
        if (column != null && !column.solid() && !column.outside()
                && y > column.floor() - UndergroundFeature.FOOTING && y <= column.roof()) {
            return false;
        }
        if (bed(column, y)) return false;
        for (int[] side : SIDES) {
            var beside = plan[dx + ring + side[0]][dz + ring + side[1]];
            if (beside != null && beside.wet() && y > beside.floor() && y <= beside.water()) return false;
        }
        return true;
    }

    /** How much a way through here takes from the rock under the river, by the plan alone. */
    private int worth(int dx, int y, int dz) {
        var column = plan[dx + ring][dz + ring];
        if (column != null && column.open(y)) return 0;
        int worth = 0;
        if (column != null && !column.solid() && !column.outside()) {
            int thick = UndergroundBracing.base(column) - y - 1;
            if (thick >= 0) worth += 1 + THIN * Math.max(0, THICK - thick);
        }
        // On the ground of the cave rather than high up in it.
        for (int down = 1; down <= 3 && caves.open(dx, y - down, dz); down++) worth++;
        return worth;
    }

    // --- joining

    /** The spaces that places to stand in belong to, two blocks high; 0 where there is none. */
    private int[] spaces(boolean[] place, List<Integer> sizes) {
        int[] space = new int[place.length];
        int[] queue = new int[place.length];
        sizes.add(0);
        for (int start = 0; start < place.length - 256; start++) {
            if (space[start] != 0 || !place[start] || !place[start + 256]) continue;
            int head = 0;
            int tail = 0;
            int number = sizes.size();
            queue[tail++] = start;
            space[start] = number;
            while (head < tail) {
                int at = queue[head++];
                for (int k = 0; k < 6; k++) {
                    int next = k == 4 ? at + 256 : k == 5 ? at - 256 : beside(at, k);
                    if (next < 0 || next >= place.length - 256 || space[next] != 0 || !place[next] || !place[next + 256]) continue;
                    space[next] = number;
                    queue[tail++] = next;
                }
            }
            sizes.add(tail);
        }
        return space;
    }

    /** The place beside another at the same height, or -1 beyond the chunk. */
    private static int beside(int at, int side) {
        int dx = (at & 15) + SIDES[side][0];
        int dz = (at >> 4 & 15) + SIDES[side][1];
        return dx < 0 || dx > 15 || dz < 0 || dz > 15 ? -1 : at & ~255 | dz << 4 | dx;
    }

    private void join() {
        List<Integer> sizes = new ArrayList<>();
        int[] space = spaces(open, sizes);
        List<Integer> doors = new ArrayList<>();
        // However small a space is here, it can be the end of a large one where it goes on over the edge.
        Set<Integer> ends = new HashSet<>();
        for (int side = 0; side < 4; side++) {
            if (doors(side, doors)) continue;
            for (int at = 0; at < space.length; at++) if (space[at] != 0 && beside(at, side) < 0) ends.add(space[at]);
        }
        // What has to be joined: every space that is more than a nook, and every door that doesn't open into one.
        int[] goal = new int[space.length];
        for (int at = 0; at < goal.length; at++) if (sizes.get(space[at]) >= NOOK || ends.contains(space[at])) goal[at] = space[at];
        int goals = sizes.size();
        for (int door : doors) {
            if (door + 256 >= goal.length || goal[door] != 0 || !free[door] || !free[door + 256]) continue;
            goal[door] = goals++;
        }
        List<Integer> before = new ArrayList<>();
        int[] cave = spaces(was, before);
        List<Set<Integer>> found = new ArrayList<>();
        for (int i = 0; i < before.size(); i++) found.add(new HashSet<>());
        for (int at = 0; at < goal.length; at++) if (goal[at] != 0 && cave[at] != 0) found.get(cave[at]).add(goal[at]);
        for (int number = 1; number < before.size(); number++) {
            Set<Integer> left = found.get(number);
            if (left.size() < 2) continue;
            int first = left.stream().min((a, b) -> {
                int sizeA = a < sizes.size() ? sizes.get(a) : 0;
                int sizeB = b < sizes.size() ? sizes.get(b) : 0;
                return sizeA != sizeB ? sizeB - sizeA : a - b;
            }).orElseThrow();
            Set<Integer> joined = new HashSet<>(Set.of(first));
            left.remove(first);
            digging = true;
            join(cave, number, goal, joined, left);
            // What can't be reached without digging a lot stays joined through the cave itself, however close to the floor.
            digging = false;
            if (!left.isEmpty()) join(cave, number, goal, joined, left);
        }
    }

    /** Joins the spaces that one cave came apart into, the nearest first; leaves those it finds no way to. */
    private void join(int[] cave, int number, int[] goal, Set<Integer> joined, Set<Integer> left) {
        Set<Integer> given = new HashSet<>();
        int[] cost = new int[goal.length];
        int[] from = new int[goal.length];
        Arrays.fill(cost, Integer.MAX_VALUE);
        // The cost, then the place, so equal ways are always taken in the same order.
        PriorityQueue<Long> queue = new PriorityQueue<>();
        for (int one : joined) start(goal, cave, number, one, cost, from, queue);
        while (!queue.isEmpty() && given.size() < left.size()) {
            long next = queue.poll();
            int at = (int) next;
            int spent = (int) (next >> 32);
            if (spent != cost[at]) continue;
            if (spent > DEAREST) return;
            if (cave[at] == number && left.contains(goal[at])) {
                if (given.contains(goal[at])) continue;
                if (lay(at, from, cost, queue)) {
                    left.remove(goal[at]);
                    joined.add(goal[at]);
                    start(goal, cave, number, goal[at], cost, from, queue);
                } else {
                    given.add(goal[at]);
                }
                continue;
            }
            for (int side = 0; side < 4; side++) {
                int beside = beside(at, side);
                if (beside < 0) continue;
                for (int up = -1; up <= 1; up++) step(at, beside + up * 256, up, spent, cost, from, queue);
            }
            step(at, at + 256, 2, spent, cost, from, queue);
            step(at, at - 256, 2, spent, cost, from, queue);
        }
    }

    private static void start(int[] goal, int[] cave, int number, int from, int[] cost, int[] back, PriorityQueue<Long> queue) {
        for (int at = 0; at < goal.length; at++) {
            if (goal[at] != from || cave[at] != number || cost[at] == 0) continue;
            cost[at] = 0;
            back[at] = -1;
            queue.add((long) at);
        }
    }

    private void step(int at, int next, int up, int spent, int[] cost, int[] from, PriorityQueue<Long> queue) {
        if (next < 0 || next + 512 >= open.length || at + 512 >= open.length || cost[next] == 0) return;
        int more = place(next);
        if (more < 0) return;
        if (up == 1 || up == -1) {
            // Room for the head on the lower side of a step.
            int head = place(up > 0 ? at + 512 : next + 512, true);
            if (head < 0) return;
            more += head;
        } else if (up == 2 && !(stands(at) && stands(next))) {
            more += CLIMB;
        }
        int all = spent + 1 + more;
        if (all >= cost[next]) return;
        cost[next] = all;
        from[next] = at;
        queue.add((long) all << 32 | next);
    }

    private boolean stands(int at) {
        return (open[at] || kept[at]) && (open[at + 256] || kept[at + 256]);
    }

    /** What it takes to stand in a place, or -1 where that can't be. */
    private int place(int at) {
        int feet = place(at, false);
        int head = feet < 0 ? -1 : place(at + 256, true);
        return head < 0 ? -1 : feet + head;
    }

    private int place(int at, boolean head) {
        if (open[at] || kept[at]) return 0;
        int dx = at & 15;
        int dz = at >> 4 & 15;
        int y = low + (at >> 8);
        int cost;
        if (free[at]) cost = FILLED;
        else if (digging && digs(dx, y, dz)) cost = DUG;
        else return -1;
        if (dx == 0 || dx == 15 || dz == 0 || dz == 15) cost += RIM;
        return head ? cost + THIN * Math.max(0, THICK - thick(dx, y, dz)) : cost;
    }

    /** How much rock is left between a place and the floor above it. */
    private int thick(int dx, int y, int dz) {
        var column = field[dx + 1][dz + 1];
        if (column == null || column.solid() || column.outside()) return THICK;
        int base = UndergroundBracing.base(column);
        return base < y ? THICK : base - y;
    }

    /** Whether rock can be dug away without letting anything run or fall in. */
    private boolean digs(int dx, int y, int dz) {
        // What lies beyond the chunk's edge may have changed already.
        if (dx == 0 || dx == 15 || dz == 0 || dz == 15 || y <= access.getMinY() + 6) return false;
        var column = field[dx + 1][dz + 1];
        if (column != null && !column.solid() && (column.wet() || column.outside() || column.behind() != NONE
                || y > column.floor()) && y > UndergroundBracing.base(column) - UndergroundFeature.FOOTING
                && y <= Math.max(column.roof(), column.spring()) + 2) {
            return false;
        }
        if (UndergroundTreasure.near(river, x0 + dx, z0 + dz) || guarded(dx, y, dz)
                || y > access.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, dx, dz) - 8) {
            return false;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x0 + dx, y, z0 + dz);
        BlockState state = access.getBlockState(pos);
        if (WatercourseFeature.holds(state) && !Waterscape.isTerrain(state)) return false;
        if (!state.getFluidState().isEmpty()) return false;
        for (int[] side : SIDES) {
            if (!access.getFluidState(pos.set(x0 + dx + side[0], y, z0 + dz + side[1])).isEmpty()) return false;
        }
        BlockState above = access.getBlockState(pos.set(x0 + dx, y + 1, z0 + dz));
        return above.getFluidState().isEmpty() && !(above.getBlock() instanceof FallingBlock);
    }

    /** Opens a way back from the place it reached; false where too much would have to be dug. */
    private boolean lay(int end, int[] from, int[] cost, PriorityQueue<Long> queue) {
        List<Integer> way = new ArrayList<>();
        for (int at = end; at >= 0; at = from[at]) way.add(at);
        Set<Integer> places = new java.util.LinkedHashSet<>();
        for (int i = 0; i < way.size(); i++) {
            int at = way.get(i);
            places.add(at);
            places.add(at + 256);
            if (i == 0) continue;
            int last = way.get(i - 1);
            if ((last & 255) != (at & 255) && last >> 8 != at >> 8) places.add(Math.min(last, at) >> 8 == at >> 8 ? at + 512 : last + 512);
        }
        long digs = places.stream().filter(at -> !free[at] && !open[at] && !kept[at]).count();
        if (digs > MOST_DUG) return false;
        for (int at : places) keep(at);
        for (int at : way) {
            widen(at);
            if (cost[at] == 0) continue;
            cost[at] = 0;
            queue.add((long) at);
        }
        return true;
    }

    private void keep(int at) {
        if (open[at] || kept[at]) return;
        kept[at] = true;
        if (!free[at]) dug.add(new BlockPos(x0 + (at & 15), low + (at >> 8), z0 + (at >> 4 & 15)));
    }

    /** Lets a way be wider and higher in some places than in others. */
    private void widen(int at) {
        if (stands(at) && !kept[at]) return;
        int dx = at & 15;
        int dz = at >> 4 & 15;
        int y = low + (at >> 8);
        for (int a = -2; a <= 2; a++) {
            for (int b = -2; b <= 2; b++) {
                int x = dx + a;
                int z = dz + b;
                if (x < 0 || x > 15 || z < 0 || z > 15) continue;
                double rough = UndergroundRiver.noise(river.key ^ SALT, (x0 + x) / 3.0, y / 4.0, (z0 + z) / 3.0);
                double left = 1.7 + rough * 0.9 - Math.hypot(a, b);
                if (left <= 0) continue;
                for (int up = 0; up <= (left > 0.8 ? 2 : 1); up++) {
                    int next = at(x, y + up, z);
                    if (next >= open.length || open[next] || kept[next] || thick(x, y + up, z) < THICK) continue;
                    if (free[next] || left > 0.6 && dug.size() < MOST_DUG * 3 && digs(x, y + up, z)) keep(next);
                }
            }
        }
    }
}
