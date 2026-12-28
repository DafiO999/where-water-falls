package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import wherewaterfalls.UndergroundRiver.Drop;
import wherewaterfalls.UndergroundRiver.Hall;
import wherewaterfalls.UndergroundRiver.Outline;
import wherewaterfalls.UndergroundRiver.Strand;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.Watercourse.Outlet;
import wherewaterfalls.Watercourse.OutletType;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.SplittableRandom;

/**
 * Brooks that run into a sinkhole and are gone, and burst out of a cliff further down as a fall. In between they run
 * through a cave that can be followed from one end to the other, and the valley above it lies dry.
 *
 * <p>Each is a brook that is there anyway and keeps its source and its end. Its first part is an ordinary course with a
 * {@link WatercourseShape.Sink}, the cave is an {@link UndergroundRiver} that this course flows into, and the last part
 * comes out of {@link KeyholeFalls}. Where the two ends lie is up to the land: a level stretch to sink in, a cliff
 * beside the brook's own way further down, and hill enough over all of the way between them.
 *
 * <p>This is a last layer, after all courses, underground rivers and keyhole falls. It asks for those, keeps clear of
 * them, and none of them knows of it.
 */
final class LostRivers {
    private static final long SALT = 0x4C6F737452697665L;
    /** Moves the cells of the lower parts away from those of all other courses. */
    private static final int CELLS = 3 << 25;
    /** How far apart the two ends may lie. */
    private static final int NEAREST = 60;
    private static final int FURTHEST = 400;
    /** How far a brook runs before it sinks, at least. */
    private static final double BEFORE = 40;
    /** The least depth of the shaft, and the least difference between the sinkhole and the pool at the cliff's foot. */
    private static final int SHAFT = 15;
    private static final int LEAST = SHAFT + 7;
    /** The deepest shaft. */
    private static final int DEEPEST = 44;
    /** Pairs of ends that are worked out for a brook at most, and cliffs of those. */
    private static final int TRIES = 10;
    /** Steep places of a square that are looked at. */
    private static final int CLIFFS = 24;
    /** The least rock and soil over the cave. */
    private static final int COVER = 5;
    private static final int STEP = 8;
    /** Rock between the water of the cave and an underground river below it, at least. */
    private static final int APART = 14;
    /** How uneven the land around a sinkhole may be. */
    private static final int UNEVEN = 9;
    /** Points before the mouth over which the cave runs level and straight. */
    private static final int STRAIGHT = 12;
    /** How far past the cell of the brook all of it may reach. */
    private static final int AROUND = 256;
    private static final int NONE = Integer.MIN_VALUE;

    private final WatercoursePlanner planner;
    private final WatercoursePlanner.Lru<Optional<Lost>> raws = new WatercoursePlanner.Lru<>(4096);
    private final WatercoursePlanner.Lru<List<int[]>> spots = new WatercoursePlanner.Lru<>(1024);
    private final WatercoursePlanner.Lru<Optional<Lost>> settled = new WatercoursePlanner.Lru<>(4096);

    LostRivers(WatercoursePlanner planner) {
        this.planner = planner;
    }

    /** One of them: the brook that sinks, the cave, and the brook that comes out of the cliff. */
    static final class Lost {
        final Watercourse old;
        final WatercourseShape upper;
        final UndergroundRiver river;
        final WatercourseShape lower;
        /** The keyhole falls whose cliff the water comes out of, which have it from here now, or null. */
        final WatercourseShape before;
        final int minX;
        final int minZ;
        final int maxX;
        final int maxZ;

        private Lost(WatercourseShape brook, WatercourseShape upper, UndergroundRiver river, WatercourseShape lower, WatercourseShape before) {
            this.old = brook.course;
            this.upper = upper;
            this.river = river;
            this.lower = lower;
            this.before = before;
            WatercourseShape gone = before == null ? lower : before;
            minX = Math.min(Math.min(river.minX, brook.minX), Math.min(upper.minX, Math.min(lower.minX, gone.minX)));
            minZ = Math.min(Math.min(river.minZ, brook.minZ), Math.min(upper.minZ, Math.min(lower.minZ, gone.minZ)));
            maxX = Math.max(Math.max(river.maxX, brook.maxX), Math.max(upper.maxX, Math.max(lower.maxX, gone.maxX)));
            maxZ = Math.max(Math.max(river.maxZ, brook.maxZ), Math.max(upper.maxZ, Math.max(lower.maxZ, gone.maxZ)));
        }

        String describe(WatercourseTerrain terrain) {
            var points = river.points;
            KeyholeFalls.Fall fall = lower.keyhole;
            int last = points.size() - 1;
            int drop = river.drops.stream().mapToInt(Drop::height).max().orElse(0);
            double length = 0;
            for (int i = 1; i < upper.xs.length; i++) length += Math.hypot(upper.xs[i] - upper.xs[i - 1], upper.zs[i] - upper.zs[i - 1]);
            double on = 0;
            for (int i = 1; i < lower.xs.length; i++) on += Math.hypot(lower.xs[i] - lower.xs[i - 1], lower.zs[i] - lower.zs[i - 1]);
            int sx = (int) Math.floor(upper.sink.x());
            int sz = (int) Math.floor(upper.sink.z());
            int half = points.size() / 2;
            return String.format(Locale.ROOT, "Lost river at %d %d (%s): %.0f blocks of brook %.1f wide, sinks at %d, %d down the shaft, cave of %d blocks with %d falls up to %d,"
                            + " %.0f blocks away out of a cliff %d lower: %s then %.0f blocks to its end (%s)%n  sinkhole /tp @s %d %d %d 0 60  hall /tp @s %.1f %d %.1f"
                            + "  cave /tp @s %.1f %d %.1f %.0f 10  mouth /tp @s %s  close /tp @s %s",
                    sx, sz, upper.theme[upper.theme.length - 1].name().toLowerCase(Locale.ROOT), length, 2 * upper.half[Math.max(0, upper.half.length - 14)],
                    upper.level[upper.level.length - 1], upper.level[upper.level.length - 1] - upper.sink.floor(), points.size(), river.drops.size(), drop,
                    Math.hypot(points.x[last] - points.x[0], points.z[last] - points.z[0]), upper.level[upper.level.length - 1] - fall.mainLevel(),
                    fall.describe(), on, lower.course.outlet().type().name().toLowerCase(Locale.ROOT),
                    sx, upper.level[upper.level.length - 1] + 14, sz - 8, river.halls.getFirst().x(), upper.sink.floor() + 3, river.halls.getFirst().z(),
                    points.x[half], points.level[half] + 1, points.z[half], Math.toDegrees(Math.atan2(-points.dx[half], points.dz[half])),
                    fall.view(terrain, 60, 12), fall.view(terrain, 22, 8));
        }

        boolean meets(int x0, int z0, int x1, int z1) {
            return minX <= x1 && x0 <= maxX && minZ <= z1 && z0 <= maxZ;
        }

        static boolean same(Lost a, Lost b) {
            if (a == null || b == null) return a == b;
            var p = a.river.points;
            var q = b.river.points;
            return a.old.equals(b.old) && java.util.Arrays.equals(p.x, q.x) && java.util.Arrays.equals(p.z, q.z)
                    && java.util.Arrays.equals(p.level, q.level) && java.util.Arrays.equals(p.half, q.half)
                    && java.util.Arrays.equals(p.wall, q.wall) && java.util.Arrays.equals(p.roof, q.roof)
                    && java.util.Arrays.equals(a.upper.half, b.upper.half) && java.util.Arrays.equals(a.upper.level, b.upper.level) && a.upper.sink.equals(b.upper.sink)
                    && java.util.Arrays.equals(a.lower.xs, b.lower.xs) && java.util.Arrays.equals(a.lower.zs, b.lower.zs)
                    && java.util.Arrays.equals(a.lower.half, b.lower.half) && java.util.Arrays.equals(a.lower.level, b.lower.level)
                    && a.river.drops.equals(b.river.drops) && a.river.halls.equals(b.river.halls) && a.river.impacts.equals(b.river.impacts)
                    && CaveFalls.same(a.river.forms, b.river.forms);
        }
    }

    /** What feeds the cave, what lies over it in place of the brook that ran there, and the hole it leads to. */
    record Way(Watercourse old, WatercourseShape upper, KeyholeFalls.Fall mouth) {
        /** Leaves the hole in the cliff, and the cave right behind it, to the brook that comes out of it. */
        void yield(UndergroundFeature.Column[][] field, ChunkPos chunk) {
            for (int i = 0; i < 18; i++) {
                for (int j = 0; j < 18; j++) {
                    if (mouth.owns(chunk.getMinBlockX() + i - 1, chunk.getMinBlockZ() + j - 1)) field[i][j] = null;
                }
            }
        }

        UndergroundBracing.Rock yield(UndergroundBracing.Rock rock) {
            return new UndergroundBracing.Rock(rock.places().stream().filter(pos -> !mouth.hollow(pos.getX(), pos.getY(), pos.getZ())).toList(),
                    rock.dug().stream().filter(pos -> !mouth.owns(pos.getX(), pos.getZ())).toList());
        }

        /** The courses over the cave, given those that would be there without it. */
        List<WatercourseShape> above(List<WatercourseShape> shapes) {
            List<WatercourseShape> now = new ArrayList<>(shapes);
            now.removeIf(shape -> shape.course.cell().equals(old.cell()));
            now.add(upper);
            return now;
        }
    }

    // --- what the others ask ---

    /** Those that may reach into a block area. */
    List<Lost> touching(int minX, int minZ, int maxX, int maxZ) {
        if (planner.shared()) return List.of();
        int reach = AROUND;
        Cell low = WatercoursePlanner.cellAt(minX - reach, minZ - reach);
        Cell high = WatercoursePlanner.cellAt(maxX + reach, maxZ + reach);
        List<Lost> found = new ArrayList<>();
        for (int x = low.x(); x <= high.x(); x++) {
            for (int z = low.z(); z <= high.z(); z++) {
                Lost lost = of(new Cell(x, z)).orElse(null);
                if (lost != null && lost.meets(minX, minZ, maxX, maxZ)) found.add(lost);
            }
        }
        return found;
    }

    /** The caves of lost rivers that lie in a chunk or right beside it. */
    List<UndergroundRiver> rivers(ChunkPos chunk) {
        int x0 = chunk.getMinBlockX();
        int z0 = chunk.getMinBlockZ();
        return touching(x0 - 8, z0 - 8, x0 + 23, z0 + 23).stream().map(lost -> lost.river)
                .filter(river -> river.intersects(x0 - 8, z0 - 8, x0 + 23, z0 + 23)).toList();
    }

    /** Puts the two parts of each brook that gets lost in place of the brook. */
    List<WatercourseShape> among(List<WatercourseShape> shapes, int minX, int minZ, int maxX, int maxZ) {
        for (Lost lost : touching(minX - 64, minZ - 64, maxX + 64, maxZ + 64)) {
            shapes.removeIf(shape -> shape.course.cell().equals(lost.old.cell())
                    || lost.before != null && shape.course.cell().equals(lost.before.course.cell()));
            if (lost.upper.intersects(minX, minZ, maxX, maxZ)) shapes.add(lost.upper);
            if (lost.lower.intersects(minX, minZ, maxX, maxZ)) shapes.add(lost.lower);
        }
        return shapes;
    }

    private long priority(Cell cell) {
        return WatercoursePlanner.mix(planner.terrain().seed() ^ SALT, cell.x(), cell.z());
    }

    /** What becomes of the brook of a cell if it gets lost; of two in each other's way the one that ranks higher stays. */
    Optional<Lost> of(Cell cell) {
        return settled.get(cell.key(), () -> {
            Lost own = raw(cell).orElse(null);
            if (own == null) return Optional.empty();
            int around = Math.ceilDiv(AROUND, WatercoursePlanner.CELL) * 2;
            for (int dx = -around; dx <= around; dx++) {
                for (int dz = -around; dz <= around; dz++) {
                    Cell other = new Cell(cell.x() + dx, cell.z() + dz);
                    if (dx == 0 && dz == 0 || priority(other) > priority(cell)) continue;
                    Lost near = raw(other).orElse(null);
                    if (near != null && near.meets(own.minX, own.minZ, own.maxX, own.maxZ)) return Optional.empty();
                }
            }
            return Optional.of(own);
        });
    }

    private Optional<Lost> raw(Cell cell) {
        return raws.get(cell.key(), () -> {
            // Where the water would run at first tells what can't be, long before all its neighbours have to be planned.
            if (!planner.wanted(Setting.LOST_RIVERS, Setting.LOST_RIVERS_COMMON, cell.x(), cell.z())) return Optional.empty();
            var first = planner.firstCourse(cell);
            if (first == null) return Optional.empty();
            boolean dry = first.outlet == OutletType.UNDERGROUND && !mouths(planner.terrain(), first.nodes, true, 0).isEmpty();
            if (!dry && mouths(planner.terrain(), first.nodes, false, 0).isEmpty()) return Optional.empty();
            WatercourseShape brook = planner.shape(cell).orElse(null);
            if (brook == null) return Optional.empty();
            long start = System.nanoTime();
            Lost lost = search(cell, brook);
            WatercoursePlanner.Stats.LOST.add(System.nanoTime() - start);
            return Optional.ofNullable(lost);
        });
    }

    // --- the search ---

    /**
     * A steep place where there may be a cliff the water comes out of.
     *
     * @param sinks the nodes of the brook where it may sink for this cliff
     */
    private record Mouth(int[] spot, List<Integer> sinks, double worth) {}

    private Lost search(Cell cell, WatercourseShape brook) {
        // Whatever sets a brook apart stays as it is.
        if (brook.great != null || brook.cliff != null || brook.twin != null || brook.tiered != null || brook.spiral != null
                || brook.colossal != null || brook.circle != null) return null;
        List<Node> nodes = brook.course.nodes();
        WatercourseTerrain terrain = planner.terrain();
        List<Mouth> ends = mouths(terrain, nodes, brook.sink != null, apart(brook));
        if (ends.isEmpty()) return null;
        UndergroundPlanner caverns = planner.caverns();
        if (caverns == null) return null;
        if (brook.sink != null) {
            // One that feeds an underground river already goes on there.
            UndergroundRiver river = caverns.at(nodes.getLast().x(), nodes.getLast().z()).orElse(null);
            if (river != null && river.inflow != null && river.inflow.sink().equals(brook.sink)) return null;
        }
        int tried = 0;
        for (Mouth one : ends) {
            if (tried++ == TRIES) break;
            long start = System.nanoTime();
            Lost lost = work(terrain, brook, one, caverns);
            WatercoursePlanner.Stats.LOST_CLOSE.add(System.nanoTime() - start);
            if (lost != null) return lost;
        }
        return null;
    }

    private List<int[]> spots(WatercourseTerrain terrain, int squareX, int squareZ) {
        return spots.get(WatercourseTerrain.key(squareX, squareZ), () -> KeyholeFalls.promising(terrain, squareX, squareZ, CLIFFS));
    }

    /** The lowest ground near a steep place and the way from there up into the hill, both roughly, or null where water stands. */
    private static double[] foot(WatercourseTerrain terrain, int[] spot) {
        int x = Math.floorDiv(spot[0] + STEP / 2, STEP) * STEP;
        int z = Math.floorDiv(spot[1] + STEP / 2, STEP) * STEP;
        int low = Integer.MAX_VALUE;
        double east = 0;
        double south = 0;
        boolean wet = false;
        for (int dx = -2; dx <= 2; dx += 2) {
            for (int dz = -2; dz <= 2; dz += 2) {
                int height = terrain.floor(x + dx * STEP, z + dz * STEP);
                east += height * dx;
                south += height * dz;
                if (height >= low) continue;
                low = height;
                wet = terrain.water(x + dx * STEP, z + dz * STEP);
            }
        }
        double steep = Math.hypot(east, south);
        return wet || low < terrain.seaLevel() || steep < 1 ? null : new double[]{low, east / steep, south / steep};
    }

    /** A brook's last node lies higher than the foot of a cliff, or there is nothing left of it below that. */
    private static int after(List<Node> nodes, boolean sinks, int below) {
        int after = sinks ? nodes.size() : 0;
        while (after < nodes.size() && nodes.get(after).level() > below) after++;
        return after;
    }

    /** The first node of a brook past its slide and its bowl, which stay with the part above the sinkhole. */
    private static int apart(WatercourseShape brook) {
        int last = brook.slide == null ? -1 : brook.slide.to;
        for (Step step : brook.steps) if (step.bowl() != null) last = Math.max(last, step.index() + 16);
        if (last < 0) return 0;
        List<Node> nodes = brook.course.nodes();
        int nearest = 0;
        for (int i = 1; i < nodes.size(); i++) {
            if (away(brook, last, nodes.get(i)) < away(brook, last, nodes.get(nearest))) nearest = i;
        }
        return nearest + 3;
    }

    private static double away(WatercourseShape brook, int point, Node node) {
        int i = Math.min(point, brook.count - 1);
        return Math.hypot(brook.xs[i] - node.x(), brook.zs[i] - node.z());
    }

    /**
     * @param sinks whether the brook runs into a sinkhole at its end, where it then stays
     * @param first the first node where it may sink otherwise
     */
    private List<Mouth> mouths(WatercourseTerrain terrain, List<Node> nodes, boolean sinks, int first) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = NONE, maxZ = NONE;
        double run = 0;
        List<Integer> places = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            Node node = nodes.get(i);
            if (i > 0) run += Math.hypot(node.x() - nodes.get(i - 1).x(), node.z() - nodes.get(i - 1).z());
            if (sinks ? i < nodes.size() - 1 : i < first || run < BEFORE) continue;
            // No cliff has its foot below the sea.
            if (node.level() < terrain.seaLevel() + LEAST) continue;
            places.add(i);
            minX = Math.min(minX, node.x());
            minZ = Math.min(minZ, node.z());
            maxX = Math.max(maxX, node.x());
            maxZ = Math.max(maxZ, node.z());
        }
        List<Mouth> found = new ArrayList<>();
        Map<Integer, Boolean> even = new java.util.HashMap<>();
        if (places.isEmpty()) return found;
        int square = KeyholeFalls.SQUARE;
        for (int x = Math.floorDiv(minX - FURTHEST, square); x <= Math.floorDiv(maxX + FURTHEST, square); x++) {
            for (int z = Math.floorDiv(minZ - FURTHEST, square); z <= Math.floorDiv(maxZ + FURTHEST, square); z++) {
                for (int[] spot : spots(terrain, x, z)) {
                    // Whether any part of the brook is within reach costs nothing to know, the ground around does.
                    if (places.stream().noneMatch(i -> {
                        double away = Math.hypot(nodes.get(i).x() - spot[0], nodes.get(i).z() - spot[1]);
                        return away >= NEAREST && away <= FURTHEST;
                    })) continue;
                    double[] foot = foot(terrain, spot);
                    // Below the end of the brook there is no way left to that end.
                    if (foot == null || !sinks && nodes.getLast().level() > foot[0] + 4) continue;
                    List<Integer> fit = new ArrayList<>();
                    double nearest = FURTHEST;
                    for (int i : places) {
                        Node node = nodes.get(i);
                        double dx = node.x() - spot[0];
                        double dz = node.z() - spot[1];
                        double away = Math.hypot(dx, dz);
                        if (away < NEAREST || away > FURTHEST || node.level() - foot[0] < LEAST || dx * foot[1] + dz * foot[2] < 0.1 * away
                                || !sinks && !even.computeIfAbsent(i, key -> level(terrain, node) <= UNEVEN)) continue;
                        fit.add(i);
                        nearest = Math.min(nearest, away);
                    }
                    if (fit.isEmpty()) continue;
                    // The water has to find back to what is left of the brook below the cliff.
                    double back = sinks ? 0 : 260;
                    for (int i = nodes.size() - 1; !sinks && i > 0 && nodes.get(i).level() <= foot[0]; i--) {
                        back = Math.min(back, Math.hypot(nodes.get(i).x() - spot[0], nodes.get(i).z() - spot[1]));
                    }
                    found.add(new Mouth(spot, fit, 0.05 * spot[2] - 0.01 * nearest - 0.05 * back));
                }
            }
        }
        found.sort(Comparator.comparingDouble((Mouth one) -> -one.worth).thenComparingInt(one -> one.spot[0]).thenComparingInt(one -> one.spot[1]));
        return found;
    }

    /** How uneven the land around a place is, where the pool of a sinkhole should lie. */
    private static double level(WatercourseTerrain terrain, Node node) {
        double uneven = Math.max(0, node.ground() - node.level() - 1);
        for (int dx = -STEP; dx <= STEP; dx += STEP) {
            for (int dz = -STEP; dz <= STEP; dz += STEP) {
                uneven = Math.max(uneven, node.level() - terrain.floor(node.x() + dx, node.z() + dz));
            }
        }
        return uneven;
    }

    private Lost work(WatercourseTerrain terrain, WatercourseShape brook, Mouth ends, UndergroundPlanner caverns) {
        List<Node> nodes = brook.course.nodes();
        KeyholeFalls.Site site = KeyholeFalls.read(terrain, ends.spot);
        if (site == null || site.below() < terrain.seaLevel()
                || terrain.water((int) Math.floor(site.x() - 12 * Math.cos(site.in())), (int) Math.floor(site.z() - 12 * Math.sin(site.in())))) return null;
        long seed = WatercoursePlanner.mix(terrain.seed() ^ SALT, site.x(), site.z());
        Cell cell = brook.course.cell();
        if (terrain.nearVillage(site.x(), site.z())
                || WaterfallBiomes.floating(terrain.biome(site.x(), site.below(), site.z()))) return null;
        KeyholeFalls.Fall fall = new KeyholeFalls.Fall(terrain, site, new Cell(cell.x() + CELLS, cell.z() + CELLS));
        if (!fall.sound) return null;
        int out = fall.mainLevel();
        List<Integer> sinks = ends.sinks.stream().filter(i -> nodes.get(i).level() - SHAFT >= out).toList();
        // Whether the hill has a way at all is known soon; what else lies there takes long to plan.
        if (sinks.isEmpty() || through(terrain, nodes, sinks, fall, out, seed, null) == null) return null;
        List<WatercourseShape> others = new ArrayList<>(planner.coursesTouching(Math.min(brook.minX, fall.minX) - 40, Math.min(brook.minZ, fall.minZ) - 40,
                Math.max(brook.maxX, fall.maxX) + 40, Math.max(brook.maxZ, fall.maxZ) + 40));
        others.removeIf(other -> other.course.cell().equals(cell));
        List<WatercourseShape> joining = others.stream().filter(other -> cell.equals(other.course.outlet().joins())).toList();
        for (WatercourseShape other : others) {
            for (int x = fall.minX; x <= fall.maxX; x += 6) {
                for (int z = fall.minZ; z <= fall.maxZ; z += 6) {
                    if (!fall.near(x, z, 12)) continue;
                    WatercourseShape.Probe probe = other.nearest(x, z);
                    if (probe != null && probe.inside() < 12) return null;
                }
            }
        }
        boolean[] blocked = {false};
        Lost lost = dig(terrain, brook, site, fall, sinks, seed, null, caverns, joining, others, blocked);
        return blocked[0] ? dig(terrain, brook, site, fall, sinks, seed, caverns, caverns, joining, others, blocked) : lost;
    }

    /**
     * @param around  the caverns that the way through the hill leaves aside, or null to try the best way first
     * @param blocked told whether caverns were all that stood in the way
     */
    private Lost dig(WatercourseTerrain terrain, WatercourseShape brook, KeyholeFalls.Site site, KeyholeFalls.Fall fall, List<Integer> sinks, long seed,
                     UndergroundPlanner around, UndergroundPlanner caverns, List<WatercourseShape> joining, List<WatercourseShape> others, boolean[] blocked) {
        List<Node> nodes = brook.course.nodes();
        Cell cell = brook.course.cell();
        int out = fall.mainLevel();
        var random = new SplittableRandom(seed);
        Through through = through(terrain, nodes, sinks, fall, out, seed, around);
        if (through == null) return null;
        List<double[]> line = through.line;
        Node end = nodes.get(through.sink);
        int deepest = Math.max(out, end.level() - DEEPEST);
        int highest = Math.min(end.level() - SHAFT, deepest + 26);
        Levels levels = highest < deepest ? null : levels(terrain, line, deepest, highest, out, random);
        if (levels == null) return null;
        int in = levels.in;
        Watercourse first = new Watercourse(cell, brook.course.source(), List.copyOf(nodes.subList(0, through.sink + 1)),
                WatercoursePlanner.segments(nodes.subList(0, through.sink + 1)), new Outlet(OutletType.UNDERGROUND, end.x(), in, end.z(), null));
        WatercourseShape upper = WatercourseShape.build(first, terrain, end.level(), null, null, planner.taken(cell, first));
        if (upper == null || upper.sink == null || upper.slide == null != (brook.slide == null)
                || bowls(upper) != bowls(brook)) return null;
        fall.stream(upper.half[Math.max(0, upper.half.length - 14)]);
        WatercourseShape lower = planner.lostCourse(terrain, fall, brook.course, after(nodes, brook.sink != null, site.below()), others);
        if (lower == null) return null;
        // What flows into this brook still finds its water where it comes in.
        for (WatercourseShape side : joining) if (!meets(side, upper) && !meets(side, lower)) return null;
        var holes = planner.keyholesTouching(fall.minX, fall.minZ, fall.maxX, fall.maxZ);
        WatercourseShape before = null;
        for (WatercourseShape other : holes) {
            // Those at the very same cliff are the ones that this water now comes out of.
            if (other.keyhole.site.equals(site)) before = other;
            else if (other.keyhole.covers(fall.minX, fall.minZ, fall.maxX, fall.maxZ)) return null;
        }
        UndergroundRiver river = river(terrain, upper, fall, line, levels, random.split(), seed);
        if (river == null) return null;
        blocked[0] = around == null && !clear(river, caverns, others);
        if (blocked[0] || around != null && !clear(river, caverns, others)) return null;
        UndergroundRiver shaped = CaveFalls.shape(river, terrain, caverns);
        if (shaped != river && clear(shaped, caverns, others)) river = shaped;
        if (!caverns.clear(upper, terrain) || KeyholeFalls.above(lower, caverns) < KeyholeFalls.CAVERN) return null;
        Lost lost = new Lost(brook, upper, river, lower, before);
        int reach = AROUND;
        int x0 = cell.x() * WatercoursePlanner.CELL;
        int z0 = cell.z() * WatercoursePlanner.CELL;
        if (lost.minX < x0 - reach || lost.minZ < z0 - reach || lost.maxX > x0 + WatercoursePlanner.CELL + reach || lost.maxZ > z0 + WatercoursePlanner.CELL + reach) return null;
        return fall.join(river) ? lost : null;
    }

    private static long bowls(WatercourseShape brook) {
        return brook.steps.stream().filter(step -> step.bowl() != null).count();
    }

    private static boolean meets(WatercourseShape side, WatercourseShape brook) {
        int last = side.count - 1;
        int x = (int) Math.floor(side.xs[last]);
        int z = (int) Math.floor(side.zs[last]);
        WatercourseShape.Probe probe = brook.nearest(x, z);
        return probe != null && probe.inside() < 0 && brook.levelAt(x, z) == side.level[last] && !brook.sinkAt(x, z);
    }

    // --- the cave ---

    private record Visit(int x, int z, double cost, double length, Visit from, int order) {}

    /** A way through the hill, a point for every block from the node of the brook where it sinks to the mouth. */
    private record Through(int sink, List<double[]> line) {}

    /** The level the cave begins at, and where it goes down by how much. */
    private record Levels(int in, int[] lips, int[] downs) {}

    /** The way of the water through the hill, or null where it would come out of it before it reaches the brook. */
    private static Through through(WatercourseTerrain terrain, List<Node> nodes, List<Integer> sinks, KeyholeFalls.Fall fall, int out, long seed, UndergroundPlanner caverns) {
        double[] back = fall.back();
        double px = back[0] + back[2] * STRAIGHT;
        double pz = back[1] + back[3] * STRAIGHT;
        Map<Long, Integer> places = new java.util.HashMap<>();
        for (int i : sinks) places.putIfAbsent(lattice(nodes.get(i).x(), nodes.get(i).z()), i);
        var open = new PriorityQueue<Visit>(Comparator.comparingDouble(Visit::cost).thenComparingInt(Visit::order));
        var seen = new LongOpenHashSet();
        int order = 0;
        // From the mouth, where the hill is thinnest, so what can't be is known soon.
        for (int dx = 0; dx <= 1; dx++) {
            for (int dz = 0; dz <= 1; dz++) {
                int x = (Math.floorDiv((int) Math.floor(px), STEP) + dx) * STEP;
                int z = (Math.floorDiv((int) Math.floor(pz), STEP) + dz) * STEP;
                if (terrain.floor(x, z) >= out + 5 + COVER && !fall.near(x, z, 7)) open.add(new Visit(x, z, Math.hypot(x - px, z - pz), 0, null, order++));
            }
        }
        Map<Long, Boolean> taken = new java.util.HashMap<>();
        java.util.function.BiPredicate<Integer, Integer> free = (x, z) -> {
            for (int dx = -12; dx <= 12; dx += 24) {
                for (int dz = -12; dz <= 12; dz += 24) {
                    int cx = x + dx >> 4;
                    int cz = z + dz >> 4;
                    if (caverns != null && taken.computeIfAbsent(ChunkPos.pack(cx, cz), key -> taken(caverns, cx, cz, out))) return false;
                }
            }
            return true;
        };
        // How far a brook is lost is drawn, as far as the hill has more than one place for it.
        double wanted = NEAREST + (WatercoursePlanner.mix(seed, 5, 7) >>> 11) * 0x1.0p-53 * 0.6 * (FURTHEST - NEAREST);
        Visit last = null;
        while (!open.isEmpty() && seen.size() < 4000) {
            Visit at = open.poll();
            if (last != null && at.length > last.length + wanted) break;
            if (!seen.add(WatercourseTerrain.key(at.x, at.z))) continue;
            if (places.containsKey(WatercourseTerrain.key(at.x, at.z)) && at.length >= NEAREST
                    && (last == null || Math.abs(at.length - wanted) < Math.abs(last.length - wanted))) last = at;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int x = at.x + dx * STEP;
                    int z = at.z + dz * STEP;
                    if (dx == 0 && dz == 0 || seen.contains(WatercourseTerrain.key(x, z))) continue;
                    double step = STEP * Math.hypot(dx, dz);
                    if (at.length + step > 1.3 * FURTHEST || fall.near(x, z, 9)) continue;
                    double over = terrain.floor(x, z) - out - 6 - COVER;
                    if (over < 0 || terrain.water(x, z) || !free.test(x, z)) continue;
                    double winding = 1.3 * (1 + WatercourseBanks.noise(seed + 21, x / 38.0, z / 38.0));
                    open.add(new Visit(x, z, at.cost + step * (1 + winding + 0.12 * Math.max(0, 6 - over)), at.length + step, at, order++));
                }
            }
        }
        if (last == null) return null;
        List<double[]> way = new ArrayList<>();
        for (Visit at = last; at != null; at = at.from) way.add(new double[]{at.x + 0.5, at.z + 0.5});
        way.add(new double[]{px, pz});
        way.add(new double[]{back[0], back[1]});
        int sink = places.get(WatercourseTerrain.key(last.x, last.z));
        // Bends lead a brook off the lattice, by half a step at most.
        way.set(0, new double[]{nodes.get(sink).x() + 0.5, nodes.get(sink).z() + 0.5});
        List<double[]> line = resample(way);
        for (int pass = 0; pass < 40; pass++) {
            for (int i = 1; i < line.size() - STRAIGHT; i++) {
                double[] a = line.get(i - 1);
                double[] b = line.get(i);
                double[] c = line.get(i + 1);
                b[0] = (a[0] + 2 * b[0] + c[0]) / 4;
                b[1] = (a[1] + 2 * b[1] + c[1]) / 4;
            }
        }
        return new Through(sink, resample(line));
    }

    /** How high the cave may begin, and where it has to go down so that the hill stays over it; or null. */
    private static Levels levels(WatercourseTerrain terrain, List<double[]> line, int deepest, int highest, int out, SplittableRandom random) {
        int size = line.size();
        int from = 20;
        int to = size - STRAIGHT - 6;
        if (to - from < 16) return null;
        // The highest water each point can have.
        int[] most = new int[size];
        int hall = highest;
        for (int i = 0; i < size; i++) {
            double[] a = line.get(Math.max(0, i - 2));
            double[] b = line.get(Math.min(size - 1, i + 2));
            double span = Math.max(1.0E-6, Math.hypot(b[0] - a[0], b[1] - a[1]));
            int least = Integer.MAX_VALUE;
            for (int side = -4; side <= 4; side += i % 2 == 0 ? 4 : 8) {
                least = Math.min(least, terrain.floor((int) Math.floor(line.get(i)[0] - (b[1] - a[1]) / span * side), (int) Math.floor(line.get(i)[1] + (b[0] - a[0]) / span * side)));
            }
            most[i] = least - COVER - 4;
            if (most[i] < out) return null;
            if (i < from) hall = Math.min(hall, most[i] - 1);
        }
        if (hall < deepest) return null;
        for (int attempt = 0; attempt < 4; attempt++) {
            int in = deepest + (int) Math.round(Math.pow(random.nextDouble(), 0.7) * (hall - deepest) * (3 - attempt) / 3);
            int left = in - out;
            if (left == 0) return new Levels(in, new int[0], new int[0]);
            int steps = Math.clamp((int) Math.round(left / between(random, 2.5, 6)), 1, Math.max(1, (to - from) / 11));
            if (left > 8 * steps) steps = Math.ceilDiv(left, 8);
            if (steps > (to - from) / 11) continue;
            int[] lips = new int[steps];
            int[] downs = new int[steps];
            int water = in;
            boolean fits = true;
            for (int k = 0; k < steps && fits; k++) {
                int rest = steps - k - 1;
                downs[k] = Math.clamp((int) Math.round(left / (rest + 1.0) * between(random, 0.6, 1.5)), Math.max(1, left - 8 * rest), Math.min(8, left - rest));
                left -= downs[k];
                int earliest = k == 0 ? from : lips[k - 1] + 10;
                int last = to - 11 * rest;
                for (int i = 0; i <= last; i++) if (most[i] < water) last = i - 3;
                fits = last >= earliest;
                if (!fits) break;
                lips[k] = Math.clamp(from + (int) ((k + between(random, 0.25, 0.75)) * (to - from) / steps), earliest, last);
                water -= downs[k];
            }
            if (fits) return new Levels(in, lips, downs);
        }
        return null;
    }

    private static long lattice(int x, int z) {
        return WatercourseTerrain.key(Math.floorDiv(x + STEP / 2, STEP) * STEP, Math.floorDiv(z + STEP / 2, STEP) * STEP);
    }

    private static List<double[]> resample(List<double[]> way) {
        List<double[]> line = new ArrayList<>();
        line.add(way.getFirst().clone());
        double left = 1;
        for (int i = 1; i < way.size(); i++) {
            double[] a = way.get(i - 1);
            double[] b = way.get(i);
            double span = Math.hypot(b[0] - a[0], b[1] - a[1]);
            double at = left;
            for (; at <= span; at += 1) line.add(new double[]{a[0] + (b[0] - a[0]) * at / span, a[1] + (b[1] - a[1]) * at / span});
            left = at - span;
        }
        return line;
    }

    private static double between(SplittableRandom random, double low, double high) {
        return low + random.nextDouble() * (high - low);
    }

    /** The cave: a hall under the sinkhole, and a passage that winds down from it to the hole in the cliff. */
    private static UndergroundRiver river(WatercourseTerrain terrain, WatercourseShape upper, KeyholeFalls.Fall fall, List<double[]> line,
                                          Levels levels, SplittableRandom random, long seed) {
        int in = levels.in;
        WatercourseShape.Sink sink = upper.sink;
        int pool = upper.level[upper.level.length - 1];
        int size = line.size();
        if (size < NEAREST - 10) return null;
        double half = Math.max(1.6, fall.stream() * between(random, 1, 1.2) + 0.3);
        double[] ahead = line.get(Math.min(size - 1, 12));
        double way = Math.atan2(ahead[1] - sink.z(), ahead[0] - sink.x());
        // The hall the water falls into.
        double radius = between(random, 8.5, 14.5);
        double stretch = between(random, 1, 1.35);
        double axis = between(random, 0, Math.PI);
        double[] bumps = {between(random, 0, 0.14), between(random, 0, 6.28), between(random, 0, 0.16), between(random, 0, 6.28), between(random, 0, 0.12), between(random, 0, 6.28), between(random, 0, 0.12), between(random, 0, 6.28)};
        double water0 = between(random, 0.6, 0.78);
        double turned = axis + between(random, -0.4, 0.4);
        double longer = stretch * between(random, 0.92, 1.06);
        double swing = way + between(random, -0.7, 0.7);
        double off = between(random, 0.5, 3.5);
        int high = Math.min(in + 9 + random.nextInt(9), pool - 9);
        double hx = 0;
        double hz = 0;
        int top = NONE;
        Outline rim = null;
        Outline lake = null;
        // Where the hill is thin the hall is a small one.
        for (double scale = 1; scale > 0.55 && top < in + 5; scale -= 0.14) {
            hx = sink.x() + Math.cos(swing) * off * scale;
            hz = sink.z() + Math.sin(swing) * off * scale;
            rim = new Outline(radius * scale, stretch, axis, bumps[0], bumps[1], bumps[2], bumps[3], 0, 0);
            lake = new Outline(Math.max(radius * scale * water0, 4.4), longer, turned, bumps[4], bumps[5], bumps[6], bumps[7], 0, 0);
            top = high;
            for (int k = 0; k < 12; k++) {
                double angle = k * Math.PI / 6;
                for (double share = 0.5; share <= 0.9; share += 0.4) {
                    double r = rim.at(angle) * share;
                    top = Math.min(top, terrain.floor((int) Math.floor(hx + Math.cos(angle) * r), (int) Math.floor(hz + Math.sin(angle) * r)) - COVER - 2);
                }
            }
        }
        if (top < in + 5) return null;
        UndergroundTheme[] themes = {UndergroundTheme.LIMESTONE, UndergroundTheme.LUSH, UndergroundTheme.LIMESTONE, UndergroundTheme.CRYSTAL, UndergroundTheme.DEEP, UndergroundTheme.ICE};
        BlockPos ground = new BlockPos((int) Math.floor(hx), terrain.floor((int) Math.floor(hx), (int) Math.floor(hz)), (int) Math.floor(hz));
        UndergroundTheme theme = UndergroundTheme.choose(random, themes[random.nextInt(themes.length)], terrain.biome(ground.getX(), in + 4, ground.getZ()),
                terrain.biome(ground.getX(), ground.getY(), ground.getZ()), ground, terrain.seaLevel(), in);
        Hall hall = new Hall(hx, hz, rim, lake, in, top, 0, 0, between(random, 0.3, 0.6), 0, 0, false, -1, theme);

        var points = new UndergroundRiver.Points(size);
        int[] room = new int[size];
        for (int i = 0; i < size; i++) {
            double[] a = line.get(Math.max(0, i - 2));
            double[] b = line.get(Math.min(size - 1, i + 2));
            double span = Math.max(1.0E-6, Math.hypot(b[0] - a[0], b[1] - a[1]));
            points.x[i] = line.get(i)[0];
            points.z[i] = line.get(i)[1];
            points.dx[i] = (b[0] - a[0]) / span;
            points.dz[i] = (b[1] - a[1]) / span;
            points.drop[i] = -1;
        }
        // Down in steps, with calm water between them and none near either end.
        List<Drop> drops = new ArrayList<>();
        java.util.Arrays.fill(points.level, in);
        int water = in;
        for (int k = 0; k < levels.lips.length; k++) {
            int lip = levels.lips[k];
            int down = levels.downs[k];
            drops.add(new Drop(lip, lip, water, water - down, UndergroundRiver.Fall.CURTAIN, between(random, -0.5, 0.5), between(random, -1, 2), between(random, 0, 1), -1));
            water -= down;
            for (int i = lip + 1; i < size; i++) points.level[i] = water;
        }
        double shore = between(random, 1.6, 3.4);
        double height = between(random, 4, 7.5);
        for (int i = 0; i < size; i++) {
            double swell = 0.5 * WatercourseBanks.noise(seed + 22, i / 9.0, 0.5);
            double wide = 1.6 * Math.max(0, WatercourseBanks.noise(seed + 23, i / 27.0, 0.5));
            points.half[i] = (float) (half + 0.6 * swell + 0.5 * wide);
            points.wall[i] = (float) (half + shore + swell + 1.6 * wide);
            points.depth[i] = 2;
            points.roof[i] = (int) Math.round(height + 1.5 * swell + 2.5 * wide);
            points.hall[i] = 0;
        }
        for (int d = 0; d < drops.size(); d++) {
            Drop drop = drops.get(d);
            for (int i = Math.max(0, drop.lip() - 7); i <= Math.min(size - 1, drop.lip() + 7); i++) {
                if (points.drop[i] < 0 || Math.abs(drops.get(points.drop[i]).lip() - i) > Math.abs(drop.lip() - i)) points.drop[i] = d;
            }
            for (int i = Math.max(0, drop.lip() - 2); i <= Math.min(size - 1, drop.lip() + 9); i++) {
                int past = i - drop.lip() - 1;
                points.half[i] = Math.max(points.half[i], 1.9F);
                points.wall[i] = Math.max(points.wall[i], points.half[i] + 1.6F);
                if (past < 0) continue;
                points.roof[i] = Math.max(points.roof[i], drop.height() + 3 - past / 2);
                if (past < 4) points.depth[i] = 3;
            }
        }
        // Behind the hole the cave is as narrow as the one it runs into.
        for (int i = size - STRAIGHT; i < size; i++) {
            double t = (i - size + STRAIGHT + 1.0) / STRAIGHT;
            points.wall[i] = (float) Math.min(points.wall[i], points.half[i] + 1.3 + (1 - t) * shore);
            points.roof[i] = Math.min(points.roof[i], 4);
        }
        for (int i = 0; i < size; i++) {
            int least = Integer.MAX_VALUE;
            double reach = 0.7 * points.wall[i];
            for (int side = -1; side <= 1; side++) {
                least = Math.min(least, terrain.floor((int) Math.floor(points.x[i] - points.dz[i] * reach * side), (int) Math.floor(points.z[i] + points.dx[i] * reach * side)));
                if (i % 2 == 1) break;
            }
            room[i] = least - COVER - points.level[i];
            int needed = 4;
            int before = points.drop[i] < 0 ? NONE : i - drops.get(points.drop[i]).lip() - 1;
            if (before >= 0 && before < 3) needed = drops.get(points.drop[i]).height() + 2;
            if (room[i] < needed) return null;
            points.roof[i] = Math.min(points.roof[i], room[i]);
        }
        List<WaterfallEffects.Impact> impacts = new ArrayList<>();
        impacts.add(new WaterfallEffects.Impact(BlockPos.containing(sink.x(), in + 1, sink.z()), 3, Math.clamp(pool - in, 3, 192), Direction.NORTH, top - in));
        for (Drop drop : drops) {
            if (drop.height() < 3) continue;
            int i = drop.lip();
            impacts.add(new WaterfallEffects.Impact(BlockPos.containing(points.x[i] + 1.3 * points.dx[i], drop.pool() + 1, points.z[i] + 1.3 * points.dz[i]),
                    Math.clamp((int) points.half[i], 1, 13), drop.height(), Direction.getApproximateNearest(points.dx[i], 0, points.dz[i]), points.roof[i] + drop.height()));
        }
        var inflow = new UndergroundRiver.Inflow(sink, pool, null, null, new Way(upper.course, upper, fall));
        return new UndergroundRiver(seed, points, List.of(new Strand(0, size - 1, false)), drops, List.of(hall), List.of(), List.of(), List.of(), impacts,
                List.of(), List.of(), List.of(), inflow, 0);
    }

    /** Whether the cave stays out of every other cavern, and well below the courses over it. */
    private boolean clear(UndergroundRiver river, UndergroundPlanner caverns, List<WatercourseShape> others) {
        var points = river.points;
        WatercourseTerrain terrain = planner.terrain();
        for (int cx = river.minX - 4 >> 4; cx <= river.maxX + 4 >> 4; cx++) {
            for (int cz = river.minZ - 4 >> 4; cz <= river.maxZ + 4 >> 4; cz++) {
                int x0 = cx << 4;
                int z0 = cz << 4;
                if (near(river, x0 - 8, z0 - 8, x0 + 23, z0 + 23) && taken(caverns, cx, cz, points.level[points.size() - 1])) {
                    return false;
                }
            }
        }
        for (int i = 0; i < points.size(); i += 3) {
            for (int side = -1; side <= 1 && !others.isEmpty(); side++) {
                int x = (int) Math.floor(points.x[i] - points.dz[i] * side * points.wall[i]);
                int z = (int) Math.floor(points.z[i] + points.dx[i] * side * points.wall[i]);
                var column = WatercourseFeature.course(others, terrain, x, z);
                if (column.kind() == WatercourseFeature.Kind.OUTLET || column.kind() == WatercourseFeature.Kind.WATER
                        && column.lowestWater() - 8 < points.level[i] + points.roof[i]
                        || column.kind() == WatercourseFeature.Kind.BANK && column.foot() - 8 < points.level[i] + points.roof[i]) return false;
            }
        }
        return true;
    }

    /** Whether the river of a chunk's cell comes too near to a cave whose water lies no lower than a level, or is lava. */
    private static boolean taken(UndergroundPlanner caverns, int cx, int cz, int level) {
        UndergroundRiver river = caverns.at(cx << 4, cz << 4).orElse(null);
        int x0 = (cx << 4) - 8;
        int z0 = (cz << 4) - 8;
        if (river == null || !river.intersects(x0, z0, x0 + 31, z0 + 31)) return false;
        for (UndergroundFeature.Column[] row : UndergroundFeature.planned(river, x0, z0, 32)) {
            for (UndergroundFeature.Column column : row) if (column != null && (river.lava() || column.roof() > level - APART)) return true;
        }
        return false;
    }

    private static boolean near(UndergroundRiver river, int x0, int z0, int x1, int z1) {
        if (!river.intersects(x0, z0, x1, z1)) return false;
        for (UndergroundFeature.Column[] row : UndergroundFeature.planned(river, x0, z0, x1 - x0 + 1)) {
            for (UndergroundFeature.Column column : row) if (column != null) return true;
        }
        return false;
    }

    // --- for the debug commands ---

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("lost").executes(context -> list(context.getSource(), 2048))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))));
    }

    /** The brooks that get lost within a square around the player, nearest first, each with places to see it from. */
    private static int list(CommandSourceStack source, int radius) {
        LostRivers lost = WatercoursePlanner.of(source.getLevel()).lost;
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        long start = System.nanoTime();
        List<Lost> found = lost.within(x, z, radius);
        for (Lost one : found) reply(source, one.describe(lost.planner.terrain()));
        reply(source, String.format(Locale.ROOT, "%d lost rivers within %d blocks (%d ms)", found.size(), radius, (System.nanoTime() - start) / 1_000_000));
        return found.size();
    }

    List<Lost> within(int x, int z, int radius) {
        Cell low = WatercoursePlanner.cellAt(x - radius, z - radius);
        Cell high = WatercoursePlanner.cellAt(x + radius, z + radius);
        List<Cell> cells = new ArrayList<>();
        for (int i = low.x(); i <= high.x(); i++) for (int j = low.z(); j <= high.z(); j++) cells.add(new Cell(i, j));
        return cells.parallelStream().map(this::of).flatMap(Optional::stream)
                .sorted(Comparator.comparingDouble(one -> Math.hypot(one.upper.sink.x() - x, one.upper.sink.z() - z))).toList();
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
