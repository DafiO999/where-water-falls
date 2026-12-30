package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Joins the water of a fall with the river another mod runs through its place. Where the two meet the river falls into
 * the fall's water or runs on out of it, and the stretch between becomes part of the fall. No river is ever cut off:
 * whatever is left of one has to touch the new water, and its lowest part must still be fed by it.
 */
final class RiverMerge {
    /** Columns where the fall's water may stand higher than a river right beside it, and run over into it. */
    private static final int MOST_SPILL = 4;
    /** How far a river may fall where it comes in. */
    private static final int MOST_FALL = 24;
    /** The fewest columns that count as a part of a river, rather than a puddle left beside the fall. */
    private static final int LEAST_PART = 12;
    private static final int NONE = Integer.MIN_VALUE;

    /** The columns of a river that become part of the fall. */
    final Set<Long> covered = new HashSet<>();
    /** The river's water that falls into the fall's or is run into, which has to be set going. */
    final List<BlockPos> meeting = new ArrayList<>();
    /** All banks, and those that gave way to a river. */
    int banks;
    int left;

    private final RiverReader.Land real;
    private final WatercourseTerrain planned;
    private final int x0;
    private final int z0;
    private final int wide;
    private final int deep;
    private final WatercourseFeature.Column[] columns;
    private final int[] foreign;

    private RiverMerge(Map<Long, WatercourseFeature.Plan> plans, RiverReader.Land real, WatercourseTerrain planned) {
        this.real = real;
        this.planned = planned;
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long key : plans.keySet()) {
            minX = Math.min(minX, ChunkPos.getX(key) << 4);
            minZ = Math.min(minZ, ChunkPos.getZ(key) << 4);
            maxX = Math.max(maxX, (ChunkPos.getX(key) << 4) + 15);
            maxZ = Math.max(maxZ, (ChunkPos.getZ(key) << 4) + 15);
        }
        x0 = minX - 1;
        z0 = minZ - 1;
        wide = maxX - minX + 3;
        deep = maxZ - minZ + 3;
        columns = new WatercourseFeature.Column[wide * deep];
        foreign = new int[wide * deep];
        java.util.Arrays.fill(columns, WatercourseFeature.Column.NONE);
        plans.forEach((key, plan) -> {
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    columns[at((ChunkPos.getX(key) << 4) + dx, (ChunkPos.getZ(key) << 4) + dz)] = plan.field()[dx + 1][dz + 1];
                }
            }
        });
        for (int i = 0; i < foreign.length; i++) foreign[i] = OwnFalls.foreign(real, planned, x0 + i / deep, z0 + i % deep);
    }

    private int at(int x, int z) {
        return x < x0 || z < z0 || x >= x0 + wide || z >= z0 + deep ? -1 : (x - x0) * deep + z - z0;
    }

    private boolean water(int i) {
        return i >= 0 && columns[i].kind() == WatercourseFeature.Kind.WATER;
    }

    private boolean bank(int i) {
        return i >= 0 && columns[i].kind() == WatercourseFeature.Kind.BANK;
    }

    private int river(int x, int z) {
        int i = at(x, z);
        return i < 0 ? RiverReader.DRY : foreign[i];
    }

    /**
     * Fits what is planned to the rivers there.
     *
     * @param why takes a note of what is in the way, or null
     * @return how the two meet, or null where they can't
     */
    static RiverMerge of(Map<Long, WatercourseFeature.Plan> plans, RiverReader.Land real, WatercourseTerrain planned, StringBuilder why) {
        if (plans.isEmpty()) return null;
        RiverMerge merge = new RiverMerge(plans, real, planned);
        String wrong = merge.giveWay();
        if (wrong == null) wrong = merge.meet();
        if (wrong == null && !merge.covered.isEmpty()) wrong = merge.whole();
        if (wrong == null) merge.touch();
        if (wrong != null) {
            if (why != null) why.append(wrong);
            return null;
        }
        plans.forEach((key, plan) -> {
            for (int dx = 0; dx <= 17; dx++) {
                for (int dz = 0; dz <= 17; dz++) {
                    int i = merge.at((ChunkPos.getX(key) << 4) + dx - 1, (ChunkPos.getZ(key) << 4) + dz - 1);
                    if (plan.field()[dx][dz].kind() != WatercourseFeature.Kind.BANK) continue;
                    if (merge.gone.contains(i)) plan.field()[dx][dz] = WatercourseFeature.Column.NONE;
                    else if (merge.kept.containsKey(i)) plan.field()[dx][dz] = merge.kept.get(i);
                }
            }
        });
        return merge;
    }

    /** The banks that only close the ground beside the fall's water, as they are then. */
    private final Map<Integer, WatercourseFeature.Column> kept = new java.util.HashMap<>();

    /** The banks that are left out. */
    private final Set<Integer> gone = new HashSet<>();

    /** Leaves out the banks that would lie on a river or cut into the ground that holds it, unless they hold the fall's water. */
    private String giveWay() {
        for (int i = 0; i < columns.length; i++) {
            if (!bank(i)) continue;
            banks++;
            int x = x0 + i / deep;
            int z = z0 + i % deep;
            int ground = real.ground(x, z);
            int there = foreign[i];
            int top = WatercourseBanks.cut(columns[i], ground);
            int beside = NONE;
            boolean opens = false;
            for (int[] side : CoralFalls.SIDES) {
                int next = at(x + side[0], z + side[1]);
                if (water(next)) beside = Math.max(beside, columns[next].level());
                else opens |= river(x + side[0], z + side[1]) != RiverReader.DRY && river(x + side[0], z + side[1]) > top;
            }
            if (there == RiverReader.DRY && !opens) continue;
            boolean holds = beside == NONE || (there == RiverReader.DRY ? ground >= beside : there >= beside - 1);
            if (holds) {
                // The ground stays as high as it is, but no cave in it may open to the fall's water.
                var level = columns[i].between(ground, ground);
                if (beside != NONE && there == RiverReader.DRY && WatercourseBanks.cut(level, ground) == ground
                        && WatercourseBanks.raise(level, ground) == ground) kept.put(i, level);
                else gone.add(i);
                left++;
            } else if (there == RiverReader.DRY || WatercourseBanks.raise(columns[i], ground) < beside) {
                return "a river beside it at " + x + " " + z;
            }
        }
        for (int i : gone) columns[i] = WatercourseFeature.Column.NONE;
        return null;
    }

    /** Finds where the fall takes the place of a river, and where the two run into each other. */
    private String meet() {
        int spills = 0;
        for (int i = 0; i < columns.length; i++) {
            int x = x0 + i / deep;
            int z = z0 + i % deep;
            if (foreign[i] != RiverReader.DRY && (water(i) && columns[i].level() != foreign[i] || bank(i))) covered.add(ChunkPos.pack(x, z));
            if (!water(i)) continue;
            int level = columns[i].level();
            for (int[] side : CoralFalls.SIDES) {
                int nx = x + side[0];
                int nz = z + side[1];
                int next = at(nx, nz);
                int river = river(nx, nz);
                if (river == RiverReader.DRY || water(next) || bank(next)) continue;
                if (river < level - 1 && ++spills > MOST_SPILL) return "it would run over into the river at " + nx + " " + river + " " + nz;
                if (river > level + MOST_FALL) return "a river far above it at " + nx + " " + river + " " + nz;
            }
        }
        return null;
    }

    /** Notes the water that has to be set going where the two meet. */
    private void touch() {
        for (int i = 0; i < columns.length; i++) {
            if (!water(i)) continue;
            int x = x0 + i / deep;
            int z = z0 + i % deep;
            int level = columns[i].level();
            for (int[] side : CoralFalls.SIDES) {
                int next = at(x + side[0], z + side[1]);
                int river = river(x + side[0], z + side[1]);
                if (river == RiverReader.DRY || water(next) || bank(next)) continue;
                for (int y = level + 1; y <= river; y++) meeting.add(new BlockPos(x + side[0], y, z + side[1]));
                for (int y = Math.max(river, columns[i].bed()) + 1; y <= level; y++) meeting.add(new BlockPos(x, y, z));
            }
        }
    }

    /**
     * Opens the bank that shuts a part of a river off from the fall's water above it, so that it is fed over that gap.
     *
     * @return the lowest water of the part, and how far the fall's stands over it, or null where there is no such bank
     */
    private int[] notch(List<Integer> piece) {
        int n = real.size();
        List<Integer> shut = new ArrayList<>();
        for (int one : piece) {
            for (int[] side : CoralFalls.SIDES) {
                int next = at(real.x0() + one % n + side[0], real.z0() + one / n + side[1]);
                if (bank(next) && foreign[next] != RiverReader.DRY && above(next) != NONE && !shut.contains(next)) shut.add(next);
            }
        }
        if (shut.isEmpty()) return null;
        // In the middle of that bank, where the river is widest beside it.
        double mx = shut.stream().mapToInt(i -> i / deep).average().orElseThrow();
        double mz = shut.stream().mapToInt(i -> i % deep).average().orElseThrow();
        shut.sort(java.util.Comparator.comparingDouble(i -> Math.hypot(i / deep - mx, i % deep - mz)));
        int first = shut.getFirst();
        if (above(first) - foreign[first] > MOST_FALL) return null;
        int[] found = {foreign[first], above(first) - foreign[first]};
        for (int i : shut) {
            if (Math.abs(i / deep - first / deep) > 1 || Math.abs(i % deep - first % deep) > 1) continue;
            gone.add(i);
            covered.remove(ChunkPos.pack(x0 + i / deep, z0 + i % deep));
            columns[i] = WatercourseFeature.Column.NONE;
        }
        return found;
    }

    /** The highest of the fall's water right beside a column. */
    private int above(int i) {
        int level = NONE;
        for (int[] side : CoralFalls.SIDES) {
            int next = at(x0 + i / deep + side[0], z0 + i % deep + side[1]);
            if (water(next)) level = Math.max(level, columns[next].level());
        }
        return level;
    }

    /** Checks that nothing is left of a river that the fall's water doesn't run on into. */
    private String whole() {
        int n = real.size();
        int[] part = new int[n * n];
        boolean[] seen = new boolean[n * n];
        for (long key : List.copyOf(covered)) {
            int start = real.at(ChunkPos.getX(key), ChunkPos.getZ(key));
            if (seen[start]) continue;
            // All the water that hung together with this column, taken apart into what is left of it.
            List<Integer> body = flood(start, seen, null, 0);
            List<int[]> parts = new ArrayList<>();
            List<List<Integer>> pieces = new ArrayList<>();
            for (int at : body) {
                if (part[at] != 0 || taken(at)) continue;
                List<Integer> piece = flood(at, null, part, at + 1);
                int touch = NONE;
                int over = NONE;
                for (int one : piece) {
                    int x = real.x0() + one % n;
                    int z = real.z0() + one / n;
                    for (int[] side : CoralFalls.SIDES) {
                        int next = at(x + side[0], z + side[1]);
                        if (!water(next)) continue;
                        touch = touch == NONE ? real.water()[one] : Math.min(touch, real.water()[one]);
                        over = Math.max(over, columns[next].level() - real.water()[one]);
                    }
                }
                if (piece.size() < LEAST_PART) continue;
                parts.add(new int[]{at, touch, over});
                pieces.add(piece);
            }
            if (parts.size() < 2) continue;
            int[] lowest = null;
            for (int[] one : parts) {
                int[] fed = one[1] == NONE ? notch(pieces.get(parts.indexOf(one))) : null;
                if (fed != null) System.arraycopy(fed, 0, one, 1, 2);
                if (one[1] == NONE) return "it would cut the river off at " + (real.x0() + one[0] % n) + " " + (real.z0() + one[0] / n);
                if (lowest == null || one[1] < lowest[1]) lowest = one;
            }
            if (lowest[2] < -1) return "the river would not run on at " + (real.x0() + lowest[0] % n) + " " + (real.z0() + lowest[0] / n);
        }
        return null;
    }

    /** Whether a column of the land that was read is the fall's now. */
    private boolean taken(int at) {
        int i = at(real.x0() + at % real.size(), real.z0() + at / real.size());
        return water(i) || bank(i);
    }

    /** All water that hangs together with a column: as it was, or without what the fall takes where the parts are marked. */
    private List<Integer> flood(int start, boolean[] seen, int[] part, int mark) {
        int n = real.size();
        List<Integer> found = new ArrayList<>();
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        queue.add(start);
        if (part == null) seen[start] = true;
        else part[start] = mark;
        while (!queue.isEmpty()) {
            int at = queue.poll();
            found.add(at);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int x = at % n + dx;
                    int z = at / n + dz;
                    if (x < 0 || z < 0 || x >= n || z >= n) continue;
                    int to = z * n + x;
                    if (real.water()[to] == RiverReader.DRY || (part == null ? seen[to] : part[to] != 0 || taken(to))) continue;
                    if (part == null) seen[to] = true;
                    else part[to] = mark;
                    queue.add(to);
                }
            }
        }
        return found;
    }
}
