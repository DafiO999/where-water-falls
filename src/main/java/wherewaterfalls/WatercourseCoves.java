package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.List;

/**
 * Finds the low ground beside the water a course flows into that lies below that water and is dry all the same. The
 * game leaves such hollows where higher ground closes them in. Next to a course, whose own water and banks stand at
 * the level of the water outside, they would be pits with a thin rim around them.
 *
 * <p>So the water goes on into them as a cove, down to the ground that is there. A hollow of a few columns is filled
 * up to the shore instead. Every hollow is taken as a whole or not at all, so the ground around it holds the water.
 */
final class WatercourseCoves {
    /** The furthest apart readings of the noise lie that the game draws even lines between. */
    private static final int CELL = 4;
    /** The most columns a hollow may have. A larger one is land of its own. */
    private static final int MOST = 1600;
    /** From how many columns on a hollow becomes water. Fewer would be a puddle, or stray water. */
    private static final int LEAST = WatercourseStrays.FEW + 4;
    /** How far around a cove low ground is looked for column by column. */
    private static final int NEAR = 5;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int NONE = Integer.MIN_VALUE;

    /** The level of the water, or the lowest number for a course that ends in none. */
    private final int level;
    /** The ground of every column in a hollow. */
    private final Long2IntOpenHashMap floors = new Long2IntOpenHashMap();
    /** Whether each of those columns becomes water. */
    private final Long2BooleanOpenHashMap flooded = new Long2BooleanOpenHashMap();

    WatercourseCoves(WatercourseShape shape, WatercourseTerrain terrain, int level) {
        this.level = level;
        floors.defaultReturnValue(NONE);
        if (shape.lowX0 > shape.lowX1) return;
        LongOpenHashSet looked = new LongOpenHashSet();
        for (int cx = Math.floorDiv(Math.max(shape.lowX0, shape.minX), CELL); cx * CELL <= Math.min(shape.lowX1, shape.maxX); cx++) {
            for (int cz = Math.floorDiv(Math.max(shape.lowZ0, shape.minZ), CELL); cz * CELL <= Math.min(shape.lowZ1, shape.maxZ); cz++) {
                int x = cx * CELL;
                int z = cz * CELL;
                // Ground that is high at all corners of a cell is high in between, so only cells with a low one matter.
                if (!shape.beside(x, z, level) || !low(terrain, x, z)) continue;
                for (int dx = 1 - CELL; dx < CELL; dx++) {
                    for (int dz = 1 - CELL; dz < CELL; dz++) {
                        long start = WatercourseTerrain.key(x + dx, z + dz);
                        if (!looked.contains(start) && low(terrain, x + dx, z + dz)) add(shape, terrain, start, looked);
                    }
                }
            }
        }
    }

    /** Whether the ground of a column lies below the water and isn't under it. */
    private boolean low(WatercourseTerrain terrain, int x, int z) {
        return terrain.floor(x, z) < level && terrain.surface(x, z) < level;
    }

    /** Takes in the hollow around a column, unless it is too large or leads out of what the course may change. */
    private void add(WatercourseShape shape, WatercourseTerrain terrain, long start, LongOpenHashSet looked) {
        LongArrayList group = new LongArrayList();
        group.add(start);
        looked.add(start);
        boolean closed = true;
        for (int i = 0; i < group.size(); i++) {
            int x = (int) (group.getLong(i) >> 32);
            int z = (int) group.getLong(i);
            if (x <= shape.lowX0 || z <= shape.lowZ0 || x >= shape.lowX1 || z >= shape.lowZ1 || group.size() > MOST) {
                closed = false;
                break;
            }
            for (int[] side : SIDES) {
                long next = WatercourseTerrain.key(x + side[0], z + side[1]);
                if (looked.contains(next) || !low(terrain, x + side[0], z + side[1])) continue;
                looked.add(next);
                group.add(next);
            }
        }
        if (!closed) return;
        boolean floods = group.size() >= LEAST;
        for (long key : group) {
            floors.put(key, terrain.floor((int) (key >> 32), (int) key));
            flooded.put(key, floods);
        }
        if (!floods) return;
        // A narrow cave can open between the readings right beside the new water.
        for (long key : group) {
            int x = (int) (key >> 32);
            int z = (int) key;
            boolean shore = false;
            for (int[] side : SIDES) shore |= !looked.contains(WatercourseTerrain.key(x + side[0], z + side[1]));
            if (!shore) continue;
            for (int dx = -NEAR; dx <= NEAR; dx++) {
                for (int dz = -NEAR; dz <= NEAR; dz++) {
                    long near = WatercourseTerrain.key(x + dx, z + dz);
                    if (!looked.contains(near) && low(terrain, x + dx, z + dz)) add(shape, terrain, near, looked);
                }
            }
        }
    }

    /** What the hollows of some courses make of a column that would be land otherwise. */
    static Column apply(List<WatercourseShape> shapes, WatercourseTerrain terrain, int x, int z, Column column) {
        if (column.kind() != Kind.NONE && column.kind() != Kind.BANK) return column;
        for (WatercourseShape shape : shapes) {
            if (shape.sea != null) continue;
            WatercourseCoves coves = shape.coves(terrain);
            int floor = coves.floors.get(WatercourseTerrain.key(x, z));
            // Ground that holds higher water stays what it is.
            if (floor == NONE || column.kind() == Kind.BANK && column.level() != coves.level) continue;
            WatercourseTheme theme = column.kind() == Kind.BANK ? column.theme() : shape.theme[shape.count - 1];
            long course = shape.course.cell().key();
            if (coves.flooded.get(WatercourseTerrain.key(x, z))) return Column.cove(coves.level, floor, theme, course);
            return Column.filled(coves.level, Math.max(1, column.excess()), theme, course);
        }
        return column;
    }
}
