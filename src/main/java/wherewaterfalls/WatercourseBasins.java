package wherewaterfalls;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Finds the dry basins a course would leave beside its water. Where the land falls away from the course its banks are
 * built up, and if the land rises again behind them, what lies in between becomes a hole below the water with no way
 * out. Such ground is filled up to where the basin would run over.
 *
 * <p>Reading the land is slow. So it is read every eight blocks, every four where it is lower than the water nearby, and
 * block by block only in the basins this finds.
 */
final class WatercourseBasins {
    private static final int CELL = 4;
    /** The least depth of a basin that is filled. Shallower ones are the ordinary ups and downs of land. */
    private static final double LEAST = 1.5;
    /** The most readings and blocks a basin may take up. A larger one is a valley. */
    private static final int MOST = 160;
    private static final int MOST_COLUMNS = 3000;
    /** How often a lower height is tried where a basin runs out through a gap between the readings. */
    private static final int TRIES = 6;
    /** How far from the water filled ground counts as lying, so nothing that belongs to a shore is put on it. */
    private static final double AWAY = 8;
    private static final long SALT = 0x426173696E576174L;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** Stands for the height of land the course doesn't reach, and of columns that aren't filled. */
    private static final int NONE = Integer.MIN_VALUE;

    private final int x0;
    private final int z0;
    private final int width;
    private final int length;
    /** The land as it was at each reading, or {@link #NONE} beyond the course's reach. High land is only known roughly. */
    private final int[] land;
    /** The height every column in a basin is filled to. */
    private final Long2IntOpenHashMap fills = new Long2IntOpenHashMap();

    WatercourseBasins(WatercourseShape shape, WatercourseTerrain terrain) {
        fills.defaultReturnValue(NONE);
        x0 = Math.floorDiv(shape.minX, CELL);
        z0 = Math.floorDiv(shape.minZ, CELL);
        width = Math.floorDiv(shape.maxX, CELL) - x0 + 2;
        length = Math.floorDiv(shape.maxZ, CELL) - z0 + 2;
        int size = width * length;
        land = new int[size];
        double[] filled = new double[size];
        double[] height = new double[size];
        boolean[] wet = new boolean[size];
        boolean[] done = new boolean[size];
        int[] water = new int[size];
        List<WatercourseShape> alone = List.of(shape);
        var next = new PriorityQueue<double[]>(Comparator.comparingDouble(entry -> entry[0]));
        java.util.Arrays.fill(water, NONE);
        for (int pass = 0; pass < 2; pass++) {
            for (int c = 0; c < size; c++) {
                int i = c / length;
                int j = c % length;
                boolean coarse = (i & 1) == 0 && (j & 1) == 0;
                if (coarse != (pass == 0)) continue;
                int x = (x0 + i) * CELL;
                int z = (z0 + j) * CELL;
                land[c] = NONE;
                // Chunks the course doesn't reach can't be changed: whatever comes up to the land there drains into it.
                if (i == 0 || j == 0 || i == width - 1 || j == length - 1
                        || !shape.intersects(x - CELL, z - CELL, x + CELL, z + CELL)
                        || shape.spiral != null && shape.spiral.owns(x, z) || shape.swallow != null && shape.swallow.owns(x, z)) {
                    done[c] = true;
                    continue;
                }
                if (pass == 1) {
                    int about = high(i, j, height, water, wet);
                    if (about != NONE) {
                        land[c] = about;
                        height[c] = about;
                        wet[c] = wet[(i & ~1) * length + (j & ~1)];
                        continue;
                    }
                }
                Column column = WatercourseFeature.shaped(alone, terrain, x, z);
                land[c] = terrain.floor(x, z);
                water[c] = column.kind() == Kind.NONE ? NONE : column.level();
                wet[c] = column.wet();
                height[c] = wet[c] ? column.level() : ground(terrain, column, x, z);
                if (!wet[c] && terrain.water(x, z)) {
                    wet[c] = true;
                    height[c] = Math.max(height[c], terrain.surface(x, z));
                }
            }
        }
        for (int c = 0; c < size; c++) {
            if (land[c] != NONE) continue;
            boolean meets = false;
            for (int[] side : SIDES) {
                int i = c / length + side[0];
                int j = c % length + side[1];
                meets |= i >= 0 && j >= 0 && i < width && j < length && land[i * length + j] != NONE;
            }
            // Only the land right at the edge is read.
            if (meets) next.add(new double[]{terrain.floor((x0 + c / length) * CELL, (z0 + c % length) * CELL), c});
        }
        while (!next.isEmpty()) {
            double[] entry = next.poll();
            int c = (int) entry[1];
            for (int[] side : SIDES) {
                int i = c / length + side[0];
                int j = c % length + side[1];
                if (i < 0 || j < 0 || i >= width || j >= length || done[i * length + j]) continue;
                int n = i * length + j;
                done[n] = true;
                filled[n] = Math.max(height[n], entry[0]);
                next.add(new double[]{filled[n], n});
            }
        }
        boolean[] looked = new boolean[size];
        for (int start = 0; start < size; start++) {
            if (looked[start] || filled[start] <= height[start]) continue;
            IntArrayList group = new IntArrayList();
            group.add(start);
            looked[start] = true;
            int deepest = start;
            boolean fits = true;
            boolean beside = false;
            for (int g = 0; g < group.size(); g++) {
                int c = group.getInt(g);
                if (filled[c] - height[c] > filled[deepest] - height[deepest]) deepest = c;
                // A basin with water in it is a pond, or a pool of the course.
                fits &= !wet[c];
                beside |= water[c] > height[c];
                for (int[] side : SIDES) {
                    int n = c + side[0] * length + side[1];
                    if (looked[n] || filled[n] <= height[n]) continue;
                    looked[n] = true;
                    group.add(n);
                }
            }
            if (!fits || !beside || filled[deepest] - height[deepest] < LEAST || group.size() > MOST) continue;
            int to = (int) Math.floor(filled[deepest]);
            for (int k = 0; k < TRIES && to - k - height[deepest] >= LEAST; k++) {
                if (fill(alone, terrain, (x0 + deepest / length) * CELL, (z0 + deepest % length) * CELL, to - k)) break;
            }
        }
    }

    /**
     * The least height of the coarse readings around a finer one, if all of them are land higher than the water nearby or
     * all lie in water, and {@link #NONE} if the land has to be read here.
     */
    private int high(int i, int j, double[] height, int[] water, boolean[] wet) {
        double least = Double.MAX_VALUE;
        int highest = NONE;
        int around = 0;
        int under = 0;
        for (int a = (i & ~1) - 2; a <= (i & ~1) + 4; a += 2) {
            for (int b = (j & ~1) - 2; b <= (j & ~1) + 4; b += 2) {
                if (a < 0 || b < 0 || a >= width || b >= length) continue;
                int c = a * length + b;
                highest = Math.max(highest, water[c]);
                if (a < i - 1 || a > i + 1 || b < j - 1 || b > j + 1) continue;
                if (land[c] == NONE) return NONE;
                least = Math.min(least, height[c]);
                around++;
                if (wet[c]) under++;
            }
        }
        return under == around || under == 0 && (highest == NONE || least > highest) ? (int) least : NONE;
    }

    /** Fills the ground below a height around a column, unless that runs out of the basin or into other water. */
    private boolean fill(List<WatercourseShape> alone, WatercourseTerrain terrain, int startX, int startZ, int to) {
        LongOpenHashSet looked = new LongOpenHashSet();
        LongArrayList group = new LongArrayList();
        group.add(WatercourseTerrain.key(startX, startZ));
        looked.add(group.getLong(0));
        for (int i = 0; i < group.size(); i++) {
            int x = (int) (group.getLong(i) >> 32);
            int z = (int) group.getLong(i);
            for (int[] side : SIDES) {
                int nx = x + side[0];
                int nz = z + side[1];
                if (!looked.add(WatercourseTerrain.key(nx, nz))) continue;
                Column column = WatercourseFeature.shaped(alone, terrain, nx, nz);
                // Water that stands higher is held by its own rim.
                if (column.wet() && column.level() >= to) continue;
                if (!column.wet() && !terrain.water(nx, nz) && ground(terrain, column, nx, nz) >= to) continue;
                if (column.wet() || terrain.water(nx, nz) || at(nx, nz) == NONE || group.size() >= MOST_COLUMNS) return false;
                group.add(WatercourseTerrain.key(nx, nz));
            }
        }
        for (long key : group) fills.put(key, to);
        return true;
    }

    /** The highest block of a column of land once the course has shaped it. */
    private static int ground(WatercourseTerrain terrain, Column column, int x, int z) {
        int floor = terrain.floor(x, z);
        if (column.kind() != Kind.BANK) return floor;
        int raised = WatercourseBanks.raise(column, floor);
        return WatercourseBanks.cut(column, raised);
    }

    /** The land at the reading right below a column in both directions, or {@link #NONE} beyond the course's reach. */
    private int at(int x, int z) {
        int i = Math.floorDiv(x, CELL) - x0;
        int j = Math.floorDiv(z, CELL) - z0;
        return i < 0 || j < 0 || i >= width || j >= length ? NONE : land[i * length + j];
    }

    /** What the basins beside some courses make of a column of land. */
    static Column apply(List<WatercourseShape> shapes, WatercourseTerrain terrain, int x, int z, Column column) {
        if (column.kind() != Kind.NONE && column.kind() != Kind.BANK) return column;
        for (WatercourseShape shape : shapes) {
            // A river that was there already lies in land that suits it.
            if (shape.reworked() || shape.colossal != null || shape.sea != null) continue;
            int to = shape.basins(terrain).fills.get(WatercourseTerrain.key(x, z));
            if (to == NONE) continue;
            // Not quite level, as no other ground is.
            to += (int) Math.max(0, Math.round(1.2 * WatercourseBanks.noise(terrain.seed() ^ SALT, x / 5.5, z / 5.5) + 0.1));
            boolean bank = column.kind() == Kind.BANK;
            return Column.filled(to, Math.max(AWAY, column.excess()), bank ? column.theme() : shape.theme[0],
                    shape.course.cell().key());
        }
        return column;
    }

    /**
     * Whether the land comes up to a height around a low column: at three of the readings around it, or close by on
     * three sides. On a slope it does neither. Tells the mouth of a cave from ground that is low by itself.
     */
    boolean around(int x, int z, int height) {
        int corners = 0;
        for (int k = 0; k < 4; k++) if (at(x + CELL * (k & 1), z + CELL * (k >> 1)) >= height) corners++;
        if (corners >= 3) return true;
        int sides = 0;
        for (int[] side : SIDES) {
            int cx = x + CELL / 2;
            int cz = z + CELL / 2;
            if (at(cx + CELL * side[0], cz + CELL * side[1]) >= height
                    || at(cx + 2 * CELL * side[0], cz + 2 * CELL * side[1]) >= height) sides++;
        }
        return sides >= 3;
    }
}
