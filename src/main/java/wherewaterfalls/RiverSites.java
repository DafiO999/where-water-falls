package wherewaterfalls;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Picks the places on a river where its water comes down far enough to make a fall worth having. */
final class RiverSites {
    private RiverSites() {}

    /** Drops with at most this many calm points between them come down together. */
    private static final int CALM = 9;
    /** The longest stretch of drops gathered at one site. */
    static final int MAX_SPAN = 44;
    /** The least a river and a narrow stream must drop for a site. */
    private static final int RIVER_DROP = 5;
    private static final int STREAM_DROP = 6;
    /** Half width from which water counts as a river. */
    private static final float RIVER_HALF = 2.4F;
    /** Path points left as they are between two sites. */
    private static final int SPACING = 48;
    /** Path points a site needs above its first drop and below its last one. */
    private static final int LEAD = 18;
    private static final int TAIL = 26;
    private static final int MIN_LEAD = 4;
    private static final int MIN_TAIL = 8;
    /** Where a stream falls right from its spring: the least it must drop, and the calm points left above the lip. */
    private static final int SPRING_DROP = 10;
    private static final int SPRING_LEAD = 3;
    /** How far from its spring such a stream may start to drop, and how many levels may stay above the lip. */
    private static final int SPRING_RUN = 8;
    private static final int SPRING_STEPS = 3;

    /**
     * A stretch of a river to make a fall of.
     *
     * @param from  the first path point of the stretch, still calm
     * @param first the first point below the first drop
     * @param last  the first point below the last drop
     * @param to    the end of the stretch, past its last point
     */
    record Site(RiverReader.Stem stem, int from, int first, int last, int to) {
        int drop() {
            return stem.level()[first - 1] - stem.level()[last];
        }

        int x() {
            return (int) Math.floor(stem.xs()[first]);
        }

        int z() {
            return (int) Math.floor(stem.zs()[first]);
        }

        /** Tall falls on wide water come first. */
        double worth() {
            return drop() * (1 + Math.min(stem.half()[first], 6) / 4) - 0.1 * (last - first);
        }
    }

    static List<Site> pick(RiverReader.Stem stem) {
        int[] level = stem.level();
        List<Site> found = new ArrayList<>();
        int i = 1;
        while (i < stem.own()) {
            if (level[i] >= level[i - 1]) {
                i++;
                continue;
            }
            int end = i;
            for (int j = i + 1; j < level.length && j - end <= CALM; j++) {
                if (level[j] < level[j - 1]) end = j;
            }
            // A long slope gives its steepest stretch, and what is left of it on either side may give more.
            split(stem, i, end, found);
            i = end + 1;
        }
        found.sort(Comparator.comparingDouble(Site::worth).reversed());
        List<Site> picked = new ArrayList<>();
        for (Site site : found) {
            boolean clear = true;
            for (Site other : picked) {
                clear &= site.first - other.last >= SPACING || other.first - site.last >= SPACING;
            }
            if (clear) picked.add(site);
        }
        return picked;
    }

    private static void split(RiverReader.Stem stem, int start, int end, List<Site> found) {
        int[] level = stem.level();
        int first = start;
        int last = end;
        if (end - start > MAX_SPAN) {
            double best = -1;
            for (int a = start; a <= end; a++) {
                if (level[a] >= level[a - 1]) continue;
                for (int b = a; b <= Math.min(end, a + MAX_SPAN); b++) {
                    if (level[b] >= level[b - 1]) continue;
                    double worth = level[a - 1] - level[b] - 0.12 * (b - a);
                    if (worth > best) {
                        best = worth;
                        first = a;
                        last = b;
                    }
                }
            }
        }
        // Lone small steps at either end stay part of the calm river.
        while (last > first && level[first - 1] - level[first] <= 1 && next(level, first, last) - first >= MIN_LEAD + 2) {
            first = next(level, first, last);
        }
        while (last > first && level[last - 1] - level[last] <= 1 && last - previous(level, first, last) >= MIN_TAIL) {
            last = previous(level, first, last);
        }
        int from = calm(level, first);
        int lead = MIN_LEAD;
        int least = stem.half()[first] >= RIVER_HALF ? RIVER_DROP : STREAM_DROP;
        if (first - from < MIN_LEAD && stem.risen() && first <= SPRING_RUN) {
            // The few points above the lip stay the spring; without a calm run there, its first small steps do.
            int lip = first;
            while (lip < last && lip - calm(level, lip) < SPRING_LEAD) lip = next(level, lip, last);
            if (level[first - 1] - level[lip - 1] > SPRING_STEPS || lip - calm(level, lip) < SPRING_LEAD) {
                lip = first;
                while (lip < last && lip < SPRING_LEAD) lip = next(level, lip, last);
            }
            first = lip;
            from = Math.min(calm(level, first), Math.max(0, first - SPRING_LEAD));
            lead = SPRING_LEAD;
            least = SPRING_DROP;
        }
        int to = last + 1;
        while (to < level.length && to - last < TAIL && level[to] == level[last]) to++;
        Site site = new Site(stem, from, first, last, to);
        if (site.drop() >= least && first < stem.own() && first - from >= lead && to - last >= MIN_TAIL) {
            found.add(site);
        }
        if (end - start <= MAX_SPAN) return;
        if (first - SPACING > start) split(stem, start, previous(level, start, first), found);
        int after = last + SPACING;
        while (after < end && level[after] >= level[after - 1]) after++;
        if (after < end) split(stem, after, end, found);
    }

    /** The least and most a spillway falls. */
    private static final int SPILL_LEAST = 7;
    private static final int SPILL_MOST = 40;
    /** The farthest the lower water may lie from the edge of the upper. */
    private static final int SPILL_RUN = 24;
    /** The widest rim a spillway cuts through, and how far that may stand above the water. */
    private static final int RIM = 8;
    private static final int RIM_HEIGHT = 5;
    /** Path points a spillway starts in the upper water and ends in the lower. */
    private static final int SPILL_LEAD = 4;
    private static final int SPILL_TAIL = 12;
    private static final int[][] DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /**
     * Finds the places in a square of land where high water could spill over its rim and drop straight into other
     * water below: a short cut through the rim, and a fall at the edge of the drop.
     */
    static List<Site> spills(RiverReader.Land land, int x0, int z0, int size) {
        List<Site> found = new ArrayList<>();
        for (int x = x0; x < x0 + size; x++) {
            for (int z = z0; z < z0 + size; z++) {
                int level = land.water(x, z);
                if (level == RiverReader.DRY || level < land.sea() + SPILL_LEAST) continue;
                for (int[] way : DIRECTIONS) {
                    if (land.water(x + way[0], z + way[1]) != RiverReader.DRY) continue;
                    Site site = spill(land, x, z, level, way[0], way[1]);
                    if (site != null) found.add(site);
                }
            }
        }
        return found;
    }

    private static Site spill(RiverReader.Land land, int x, int z, int level, int dx, int dz) {
        // Enough water behind the rim, and nothing but it.
        for (int i = 0; i < SPILL_LEAD; i++) {
            for (int side = -1; side <= 1; side++) {
                if (land.water(x - dx * i + dz * side, z - dz * i + dx * side) != level && (i > 0 || side == 0)) return null;
            }
        }
        int lip = 0;
        for (int i = 1; i <= RIM + 1; i++) {
            boolean holds = true;
            for (int side = -4; side <= 4; side++) {
                int cx = x + dx * i + dz * side;
                int cz = z + dz * i + dx * side;
                int water = land.water(cx, cz);
                int ground = land.ground(cx, cz);
                if (Math.abs(side) <= 2 && ground > level + RIM_HEIGHT) return null;
                holds &= water == level || water == RiverReader.DRY && ground >= level - 1;
            }
            if (!holds) break;
            lip = i;
        }
        if (lip == 0 || lip > RIM) return null;
        int foot = 0;
        int cut = 0;
        for (int i = lip + 1; i <= SPILL_RUN && foot == 0; i++) {
            int water = land.water(x + dx * i, z + dz * i);
            if (water != RiverReader.DRY) foot = i;
            else cut = Math.max(cut, land.ground(x + dx * i, z + dz * i));
        }
        if (foot == 0) return null;
        int below = land.water(x + dx * foot, z + dz * foot);
        int drop = level - below;
        if (drop < SPILL_LEAST || drop > SPILL_MOST) return null;
        // Past the lip the land has to fall away by itself.
        int middle = land.ground(x + dx * (lip + (foot - lip + 1) / 2), z + dz * (lip + (foot - lip + 1) / 2));
        if (cut > level + 1 || middle > below + drop / 2 + 1) return null;
        int tail = 0;
        while (tail < SPILL_TAIL && land.water(x + dx * (foot + tail), z + dz * (foot + tail)) == below) tail++;
        if (tail < 5) return null;
        // Where water already comes down beside it, one fall is enough.
        for (int i = -2; i <= foot; i++) {
            for (int side = -12; side <= 12; side++) {
                int water = land.water(x + dx * i + dz * side, z + dz * i + dx * side);
                if (water != RiverReader.DRY && water != level && water > below) return null;
            }
        }
        int count = SPILL_LEAD + foot + tail;
        float[] xs = new float[count];
        float[] zs = new float[count];
        int[] levels = new int[count];
        float[] half = new float[count];
        int first = SPILL_LEAD + lip;
        for (int i = 0; i < count; i++) {
            int along = i - SPILL_LEAD + 1;
            xs[i] = x + dx * along + 0.5F;
            zs[i] = z + dz * along + 0.5F;
            levels[i] = i < first ? level : below;
            half[i] = drop >= 14 ? 2.3F : 1.8F;
        }
        return new Site(new RiverReader.Stem(xs, zs, levels, half, count, false), 0, first, first, count);
    }

    /** Where the level water that ends at a drop starts, as far back as a site needs. */
    private static int calm(int[] level, int first) {
        int from = first - 1;
        while (from > 0 && first - from < LEAD && level[from - 1] == level[from]) from--;
        return from;
    }

    private static int next(int[] level, int from, int last) {
        for (int i = from + 1; i <= last; i++) if (level[i] < level[i - 1]) return i;
        return last;
    }

    private static int previous(int[] level, int first, int from) {
        for (int i = from - 1; i >= first; i--) if (level[i] < level[i - 1]) return i;
        return first;
    }
}
