package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.ArrayList;
import java.util.List;

/**
 * The land around a course as it will be once every chunk is carved, worked out from the plans alone: how high the ground
 * stands, what is rock, and where water stands, flows and falls. {@link FallenTrees} lays its wood on it.
 */
final class WoodLand {
    /** What it cost to find the courses around chunks, which carving them needs too, and to work the chunks out. */
    static final WatercoursePlanner.Stats NEIGHBOURS = new WatercoursePlanner.Stats();
    static final WatercoursePlanner.Stats FIELDS = new WatercoursePlanner.Stats();
    static final int DRY = Integer.MIN_VALUE;
    /** Still water; flowing water is given by its strength from 1 to 7, and falling water by 8. */
    static final byte STILL = 9;
    static final byte FALLING = 8;

    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final Column[][] UNTOUCHED = {};

    final WatercourseTerrain terrain;
    private final WatercoursePlanner planner;
    private final WatercourseShape shape;
    private final Long2ObjectOpenHashMap<Column[][]> fields = new Long2ObjectOpenHashMap<>();
    private final Long2IntOpenHashMap grounds = new Long2IntOpenHashMap();
    /** The top of what has been laid on the ground already, by column. */
    private final Long2IntOpenHashMap piled = new Long2IntOpenHashMap();

    WoodLand(WatercoursePlanner planner, WatercourseShape shape) {
        this.planner = planner;
        this.shape = shape;
        terrain = planner.terrain();
    }

    private Column[][] field(int x, int z) {
        int cx = x >> 4;
        int cz = z >> 4;
        long key = WatercourseTerrain.key(cx, cz);
        Column[][] field = fields.get(key);
        if (field == null) {
            long start = System.nanoTime();
            List<WatercourseShape> shapes = planner.shapesTouching((cx << 4) - 1, (cz << 4) - 1, (cx << 4) + 16, (cz << 4) + 16);
            NEIGHBOURS.add(System.nanoTime() - start);
            start = System.nanoTime();
            // A chunk that doesn't know of this course would leave its share of a trunk out.
            long own = shape.course.cell().key();
            field = shapes.stream().anyMatch(other -> other.course.cell().key() == own) ? WatercourseFeature.Plan.kept(planner, shapes, cx, cz) : null;
            if (field == null) field = UNTOUCHED;
            fields.put(key, field);
            FIELDS.add(System.nanoTime() - start);
        }
        return field;
    }

    /** Whether the chunk of a column builds what lies there. */
    boolean built(int x, int z) {
        return field(x, z) != UNTOUCHED;
    }

    Column column(int x, int z) {
        Column[][] field = field(x, z);
        return field == UNTOUCHED ? Column.NONE : field[(x & 15) + 1][(z & 15) + 1];
    }

    /** Whether a column is this course's own, or no course's at all. */
    boolean own(int x, int z) {
        Column column = column(x, z);
        return column.kind() == Kind.NONE || column.course() == shape.course.cell().key() && column.theme() != WatercourseTheme.HOT_SPRING;
    }

    /** The highest rock or soil of a column, or the wood laid on it. */
    int height(int x, int z) {
        long key = WatercourseTerrain.key(x, z);
        return Math.max(ground(x, z), piled.getOrDefault(key, DRY));
    }

    /** The same without any wood. */
    int ground(int x, int z) {
        long key = WatercourseTerrain.key(x, z);
        if (grounds.containsKey(key)) return grounds.get(key);
        int ground = work(x, z);
        grounds.put(key, ground);
        return ground;
    }

    private int work(int x, int z) {
        Column column = column(x, z);
        int floor = terrain.floor(x, z);
        return switch (column.kind()) {
            case NONE -> floor;
            case OUTLET -> Math.min(column.bed(), floor);
            case WATER -> column.face() == null ? column.bed() : Math.max(column.bed(), column.face().crest());
            case BANK -> {
                List<int[]> held = new ArrayList<>();
                Column[][] field = field(x, z);
                for (int[] side : SIDES) field[(x & 15) + 1 + side[0]][(z & 15) + 1 + side[1]].wetRanges(held);
                // As it is carved: first what holds the water, then low ground built up, then high ground cut down.
                int solid = Integer.MIN_VALUE;
                for (int[] range : held) solid = Math.max(solid, range[1]);
                int raised = Math.max(solid, WatercourseBanks.raise(column, floor));
                if (raised <= floor) raised = Integer.MIN_VALUE;
                int top = Math.max(floor, raised);
                yield Math.min(top, Math.max(WatercourseBanks.cut(column, top), Math.max(solid, raised)));
            }
        };
    }

    void pile(int x, int y, int z) {
        long key = WatercourseTerrain.key(x, z);
        piled.put(key, Math.max(y, piled.getOrDefault(key, DRY)));
    }

    /** Forgets all wood laid so far. */
    void clear() {
        piled.clear();
    }

    /** The surface of the still water in a column, or {@link #DRY}. */
    int water(int x, int z) {
        Column column = column(x, z);
        if (column.wet()) return column.level();
        return terrain.water(x, z) && terrain.surface(x, z) > ground(x, z) ? terrain.surface(x, z) : DRY;
    }

    /** Whether water comes down a shaft or a hole here, or out of a cave, where no wood has any business. */
    boolean odd(int x, int z) {
        Column column = column(x, z);
        return column.kind() == Kind.WATER && (column.shaft() || column.hole() || column.foot() > column.level());
    }

    boolean solid(int x, int y, int z) {
        Column column = column(x, z);
        if (column.kind() != Kind.WATER) return y <= ground(x, z);
        if (column.face() != null && column.face().covers(y)) return column.face().rock(y);
        if (y > column.bed()) return false;
        return !column.recessed() || y > column.roof() || y <= column.floor();
    }

    /** The water in a place: {@link #STILL}, the strength of flowing water, or 0. */
    byte fluid(int x, int y, int z) {
        Column column = column(x, z);
        if (!column.wet()) return y > ground(x, z) && y <= water(x, z) ? STILL : 0;
        if (column.kind() == Kind.WATER) {
            var face = column.face();
            if (face != null && face.covers(y)) return face.flows(y) ? (byte) face.amount(y) : 0;
            if (y <= column.bed()) return column.recessed() && y > column.floor() && y <= column.under() ? STILL : 0;
        } else if (y <= ground(x, z)) return 0;
        if (y <= column.level()) return STILL;
        if (column.kind() == Kind.WATER && column.face() != null) return 0;
        int spill = DRY;
        Column[][] field = field(x, z);
        for (int[] side : SIDES) {
            Column beside = field[(x & 15) + 1 + side[0]][(z & 15) + 1 + side[1]];
            if (beside.wet()) spill = Math.max(spill, beside.level());
        }
        spill = column.spill(spill);
        return y > spill ? 0 : y == spill ? 7 : FALLING;
    }

    boolean open(int x, int y, int z) {
        return !solid(x, y, z) && fluid(x, y, z) == 0;
    }
}
