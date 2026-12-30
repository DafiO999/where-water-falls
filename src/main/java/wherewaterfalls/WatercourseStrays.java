package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Fills in still water that lies by itself in a few columns beside a course. The rock that closes part of a lip, the
 * ledges below a wall and an uneven shore can each cut the last blocks of a pool off from it, and what is left looks
 * like a spring somebody forgot there. Such columns become part of the bank beside them.
 *
 * <p>Whether water is cut off is decided on the columns as each chunk works them out by itself, so all chunks that a
 * few columns of water lie in agree on it.
 *
 * <p>{@code /wwf strays <radius>} lists the small waters left in the plans, those that falls run into included, and
 * whether chunks agree on the columns they share.
 */
final class WatercourseStrays {
    /** The most columns of water that count as stray when nothing runs into them. */
    static final int FEW = 12;
    /** How far away the bank that takes the place of such water is looked for. */
    private static final int NEAR = 4;
    /** The most chunks whose columns are kept until the chunks around them have asked for them. */
    private static final int KEPT = 256;
    private static final Map<WatercoursePlanner, Map<Long, Column[][]>> PLAIN =
            Collections.synchronizedMap(new WeakHashMap<>());

    private WatercourseStrays() {}

    /** The columns worked out last. Made here so that they don't hold on to the planner they are kept for. */
    private static Map<Long, Column[][]> kept(WatercoursePlanner planner) {
        return PLAIN.computeIfAbsent(planner, key -> Collections.synchronizedMap(new LinkedHashMap<>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, Column[][]> eldest) {
                return size() > KEPT;
            }
        }));
    }

    /**
     * Fills in the stray water among columns, whose first lies one block before {@code x0} and {@code z0} on both axes.
     *
     * @param chunk whether these are the columns of a chunk, as that chunk works them out
     */
    static void fill(WatercoursePlanner planner, List<WatercourseShape> shapes, Column[][] field, int x0, int z0,
                     boolean chunk) {
        View view = null;
        for (int fx = 0; fx < field.length; fx++) {
            for (int fz = 0; fz < field[fx].length; fz++) {
                if (field[fx][fz].kind() != Kind.WATER || HotSprings.pool(field[fx][fz]) || !narrow(field, fx, fz)) continue;
                if (view == null) {
                    for (WatercourseShape shape : shapes) if (shape.reworked()) return;
                    view = new View(planner, shapes);
                    if (chunk) view.keep(field, x0 >> 4, z0 >> 4);
                }
                int x = x0 + fx - 1;
                int z = z0 + fz - 1;
                if (view.stray(x, z)) field[fx][fz] = view.bank(x, z);
            }
        }
    }

    /**
     * Whether a column could be part of stray water, as far as the columns at hand tell. More water joined to it than a
     * few columns means that it isn't, whatever lies beyond them, which spares looking further in nearly all of them.
     */
    private static boolean narrow(Column[][] field, int fx, int fz) {
        int level = field[fx][fz].level();
        int[] xs = new int[FEW + 1];
        int[] zs = new int[FEW + 1];
        xs[0] = fx;
        zs[0] = fz;
        int count = 1;
        for (int i = 0; i < count; i++) {
            for (int x = Math.max(0, xs[i] - 1); x <= Math.min(field.length - 1, xs[i] + 1); x++) {
                for (int z = Math.max(0, zs[i] - 1); z <= Math.min(field[x].length - 1, zs[i] + 1); z++) {
                    if (!field[x][z].wet() || field[x][z].level() != level) continue;
                    boolean seen = false;
                    for (int k = 0; k < count && !seen; k++) seen = xs[k] == x && zs[k] == z;
                    if (seen) continue;
                    if (count > FEW) return false;
                    xs[count] = x;
                    zs[count++] = z;
                }
            }
        }
        return count <= FEW;
    }

    /** The columns of the land around, chunk by chunk, and which of their water is stray. */
    private static final class View {
        private final WatercoursePlanner planner;
        private final List<WatercourseShape> shapes;
        /** A course built on request is worked out as if it were alone. */
        private final boolean alone;
        private final Map<Long, Column[][]> own = new HashMap<>();
        private final Long2BooleanOpenHashMap known = new Long2BooleanOpenHashMap();

        View(WatercoursePlanner planner, List<WatercourseShape> shapes) {
            this.planner = planner;
            this.shapes = shapes;
            alone = shapes.stream().anyMatch(shape -> shape.alone);
        }

        Column at(int x, int z) {
            int cx = x >> 4;
            int cz = z >> 4;
            return own.computeIfAbsent(WatercourseTerrain.key(cx, cz), key -> alone ? plain(shapes, cx, cz) : shared(cx, cz))
                    [(x & 15) + 1][(z & 15) + 1];
        }

        /** Remembers columns that are worked out already, before anything in them is filled. */
        void keep(Column[][] field, int cx, int cz) {
            Column[][] plain = new Column[field.length][];
            for (int fx = 0; fx < field.length; fx++) plain[fx] = field[fx].clone();
            own.put(WatercourseTerrain.key(cx, cz), plain);
            if (!alone) kept(planner).put(WatercourseTerrain.key(cx, cz), plain);
        }

        private Column[][] shared(int cx, int cz) {
            Map<Long, Column[][]> kept = kept(planner);
            long key = WatercourseTerrain.key(cx, cz);
            Column[][] columns = kept.get(key);
            if (columns == null) {
                int x0 = SectionPos.sectionToBlockCoord(cx);
                int z0 = SectionPos.sectionToBlockCoord(cz);
                columns = plain(planner.shapesTouching(x0 - 1, z0 - 1, x0 + 16, z0 + 16), cx, cz);
                kept.put(key, columns);
            }
            return columns;
        }

        private Column[][] plain(List<WatercourseShape> shapes, int cx, int cz) {
            return WatercourseFeature.columns(shapes, planner.terrain(), SectionPos.sectionToBlockCoord(cx),
                    SectionPos.sectionToBlockCoord(cz), 16, 16);
        }

        /** Whether a column of water belongs to a few that no other water joins or runs into. */
        boolean stray(int x, int z) {
            long start = WatercourseTerrain.key(x, z);
            if (known.containsKey(start)) return known.get(start);
            int level = at(x, z).level();
            LongArrayList group = new LongArrayList();
            group.add(start);
            boolean stray = true;
            for (int i = 0; i < group.size() && stray; i++) {
                int cx = (int) (group.getLong(i) >> 32);
                int cz = (int) group.getLong(i);
                if (at(cx, cz).shaft()) stray = false;
                for (int dx = -1; dx <= 1 && stray; dx++) {
                    for (int dz = -1; dz <= 1 && stray; dz++) {
                        Column beside = at(cx + dx, cz + dz);
                        if (!beside.wet()) continue;
                        if (beside.level() == level) {
                            long next = WatercourseTerrain.key(cx + dx, cz + dz);
                            if (!group.contains(next)) group.add(next);
                            stray = beside.kind() == Kind.WATER && group.size() <= FEW;
                        } else if (beside.level() > level && (dx == 0 || dz == 0)) {
                            // Water that falls into it makes it a pool of the course, unless that is stray itself.
                            stray = beside.kind() == Kind.WATER && stray(cx + dx, cz + dz);
                        }
                    }
                }
            }
            for (long key : group) known.put(key, stray);
            return stray;
        }

        /** The bank that goes on over a column of stray water: that of the nearest ground, best at the same water. */
        Column bank(int x, int z) {
            Column water = at(x, z);
            Column best = null;
            double least = Double.MAX_VALUE;
            for (int dx = -NEAR; dx <= NEAR; dx++) {
                for (int dz = -NEAR; dz <= NEAR; dz++) {
                    Column beside = at(x + dx, z + dz);
                    if (beside.kind() != Kind.BANK) continue;
                    double cost = Math.hypot(dx, dz) + (beside.level() == water.level() ? 0 : 1) + (beside.excess() > 0 ? 0 : 0.5);
                    if (cost >= least) continue;
                    least = cost;
                    best = beside;
                }
            }
            return best != null ? best : Column.rim(water.level(), 0, water.theme(), water.course());
        }
    }

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("strays").then(Commands.argument("radius", IntegerArgumentType.integer(16, 4096))
                .executes(context -> planned(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))));
    }

    private static int planned(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        List<WatercourseShape> shapes = planner.shapesTouching(x - radius, z - radius, x + radius, z + radius);
        var chunks = new LongOpenHashSet();
        for (WatercourseShape shape : shapes) {
            for (int cx = Math.max(shape.minX, x - radius) >> 4; cx <= Math.min(shape.maxX, x + radius) >> 4; cx++) {
                for (int cz = Math.max(shape.minZ, z - radius) >> 4; cz <= Math.min(shape.maxZ, z + radius) >> 4; cz++) {
                    chunks.add(WatercourseTerrain.key(cx, cz));
                }
            }
        }
        var columns = new Long2ObjectOpenHashMap<Column>();
        var all = new Long2ObjectOpenHashMap<Column>();
        var rings = new ArrayList<Map.Entry<Long, Column>>();
        for (long chunk : chunks) {
            int cx = (int) (chunk >> 32);
            int cz = (int) chunk;
            int x0 = SectionPos.sectionToBlockCoord(cx);
            int z0 = SectionPos.sectionToBlockCoord(cz);
            var plan = WatercourseFeature.Plan.of(planner, planner.shapesTouching(x0 - 1, z0 - 1, x0 + 16, z0 + 16), cx, cz);
            if (plan == null) continue;
            for (int fx = 0; fx <= 17; fx++) {
                for (int fz = 0; fz <= 17; fz++) {
                    Column column = plan.field()[fx][fz];
                    long at = WatercourseTerrain.key(x0 + fx - 1, z0 + fz - 1);
                    if (fx % 17 == 0 || fz % 17 == 0) {
                        rings.add(Map.entry(at, column));
                        continue;
                    }
                    all.put(at, column);
                    // The relief of a fall can bite into the pool above it, or stand in the one below.
                    boolean closed = column.face() != null && column.face().covers(column.level());
                    if (column.wet() && !closed && !HotSprings.pool(column)) columns.put(at, column);
                }
            }
        }
        var seen = new LongOpenHashSet();
        int found = 0;
        for (long key : columns.keySet().toLongArray()) {
            if (!seen.add(key)) continue;
            LongArrayList group = new LongArrayList();
            group.add(key);
            for (int i = 0; i < group.size(); i++) {
                long at = group.getLong(i);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        long next = WatercourseTerrain.key((int) (at >> 32) + dx, (int) at + dz);
                        Column beside = columns.get(next);
                        if (beside != null && beside.level() == columns.get(at).level() && seen.add(next)) group.add(next);
                    }
                }
            }
            if (group.size() > FEW) continue;
            found++;
            String text = "stray " + (int) (key >> 32) + " " + columns.get(key).level() + " " + (int) key + " columns " + group.size();
            source.sendSuccess(() -> ChatPlaces.of(source, text), false);
        }
        int differ = 0;
        for (var ring : rings) {
            Column own = all.get((long) ring.getKey());
            if (own == null || own.kind() == ring.getValue().kind() && own.level() == ring.getValue().level()) continue;
            if (differ++ > 20) continue;
            String text = "differs " + (int) (ring.getKey() >> 32) + " " + own.level() + " " + (int) (long) ring.getKey() + " "
                    + own.kind() + ", beside it " + ring.getValue().kind() + " " + ring.getValue().level();
            source.sendSuccess(() -> ChatPlaces.of(source, text), false);
        }
        String agreed = "chunks differ on " + differ + " of " + rings.size() + " columns";
        source.sendSuccess(() -> ChatPlaces.of(source, agreed), false);
        int total = found;
        source.sendSuccess(() -> Component.literal("strays: " + total + " of " + shapes.size() + " courses"), false);
        return found;
    }
}
