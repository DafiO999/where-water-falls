package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.LongPredicate;
import java.util.function.Predicate;

/**
 * The mod's own falls in land whose rivers another mod draws: the big falls and the special places, and brooks that run
 * down into those rivers. They are looked for as in any other land, but only made once the land is complete, where they
 * leave all water that is there already as it is: what they need for themselves has to be dry, and what flows out of
 * them ends in the first water it comes to.
 */
final class OwnFalls {
    private OwnFalls() {}

    /** The furthest a place may reach beyond the square its middle lies in, in chunks. */
    static final int MOST_MARGIN = 12;
    /** Blocks between a place and the water of another mod that isn't led into it. */
    private static final int CLEAR = 3;
    /** How far the land may differ from what the place was planned for, and in how much of it. */
    private static final int ROUGH = 5;
    private static final double ROUGH_SHARE = 0.12;
    /** How much of the banks of a course may be left out for the water of another mod. */
    private static final double MOST_LEFT = 0.25;
    /** How many columns of the water a wetland runs into may become land. */
    private static final int MOST_DRIED = 40;
    /** How much less rock than usual may be left between a planned place and a cavern. */
    private static final int THINNER = 3;
    /** How far a place may move where it doesn't fit, how often another is looked for, and how far those lie apart. */
    private static final int MOST_MOVED = 160;
    private static final int TRIES = 3;
    private static final int OTHER = 32;
    private static final long GRASS_SALT = 0x4772617373L;

    /** What stands in a chunk, for whatever has to know that later. */
    private static final WaterfallPlatform.Attachment<String> KIND = WaterfallPlatform.attachment("own_falls", Codec.STRING);

    /** Where a place went that was moved, kept where it was planned: the middle of it in blocks. */
    private static final WaterfallPlatform.Attachment<String> MOVED = WaterfallPlatform.attachment("own_falls_moved", Codec.STRING);

    static void register() {}

    /** The settings without the rivers of a world and all that hangs on them. */
    static Settings without(Settings settings) {
        return settings.with(Map.of(Setting.RIVERS, 0, Setting.BROOKS, 0, Setting.LONG_RIVERS, 0, Setting.LOST_RIVERS, 0,
                Setting.FORKS, 0, Setting.JOINED, 0, Setting.GREAT_LAKES, 0));
    }

    /** Whether a place of one kind was made where a block lies. */
    static boolean stands(ServerLevel level, BlockPos pos, String kind) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk != null && kind.equals(KIND.get(chunk));
    }

    /** A piece of finished land as it was before anything was made there, and what is to be made. */
    static final class Site {
        private final RiverReader.Land land;
        private final Place place;
        private final Set<Long> finished = new HashSet<>();

        Site(RiverReader.Land land, Place place) {
            this.land = land;
            this.place = place;
        }

        RiverReader.Land land() {
            return land;
        }

        boolean finished(ChunkAccess chunk) {
            return finished.contains(ChunkPos.pack(chunk.getPos().x(), chunk.getPos().z()));
        }

        List<WatercourseShape> shapes(int minX, int minZ, int maxX, int maxZ) {
            List<WatercourseShape> found = new ArrayList<>(2);
            for (WatercourseShape shape : place.shapes) if (shape.intersects(minX, minZ, maxX, maxZ)) found.add(shape);
            return found;
        }

        WatercourseShape shape(Cell cell) {
            for (WatercourseShape shape : place.shapes) if (shape.course.cell().equals(cell)) return shape;
            return null;
        }

        /** The big fall it is made for, asked by the cell that holds it. */
        Object held(Cell cell) {
            return place.cells.contains(cell) ? place.thing : null;
        }

        <T> List<T> big(Class<T> kind) {
            return kind.isInstance(place.thing) ? List.of(kind.cast(place.thing)) : List.of();
        }

        <T> List<T> places(Class<T> kind, Predicate<T> covers) {
            List<T> found = new ArrayList<>(1);
            if (kind.isInstance(place.thing) && covers.test(kind.cast(place.thing))) found.add(kind.cast(place.thing));
            return found;
        }
    }

    /** A kind of place looked for again on finished land, near where the noise alone had one. */
    static final class Nearby {
        private final RiverReader.Land land;
        private final WatercourseTerrain planned;
        private final Place place;
        private final LongPredicate open;
        /** The middles of those that didn't fit either. */
        private final List<int[]> tried;
        private final WatercoursePlanner.Stats kind;
        private final int squareX;
        private final int squareZ;

        Nearby(RiverReader.Land land, WatercourseTerrain planned, Place place, LongPredicate open, List<int[]> tried) {
            this.land = land;
            this.planned = planned;
            this.place = place;
            this.open = open;
            this.tried = tried;
            Object thing = place.thing;
            int size = thing instanceof KeyholeFalls.Fall ? KeyholeFalls.SQUARE : thing instanceof ColossalFalls.Fall ? ColossalFalls.SQUARE
                    : thing instanceof CliffRivers.Cut ? CliffRivers.SQUARE : FallSpots.SQUARE;
            kind = thing instanceof KeyholeFalls.Fall ? WatercoursePlanner.Stats.KEYHOLES : thing instanceof ColossalFalls.Fall ? WatercoursePlanner.Stats.COLOSSAL
                    : thing instanceof CliffRivers.Cut ? WatercoursePlanner.Stats.CLIFFS : thing instanceof TieredFalls.Falls ? WatercoursePlanner.Stats.TIERED
                    : thing instanceof SpiralFalls.Spiral ? WatercoursePlanner.Stats.SPIRALS : thing instanceof CircleFalls.Circle ? WatercoursePlanner.Stats.CIRCLES
                    : thing instanceof TwinFalls.Pair ? WatercoursePlanner.Stats.TWINS
                    : thing instanceof HorseshoeLakes.Lake lake ? lake.form == null ? WatercoursePlanner.Stats.GREAT : WatercoursePlanner.Stats.RINGS : null;
            squareX = Math.floorDiv(place.middleX(), size);
            squareZ = Math.floorDiv(place.middleZ(), size);
        }

        int squareX() {
            return squareX;
        }

        int squareZ() {
            return squareZ;
        }

        /** Beyond the land that was read, its edge goes on as it is. */
        int ground(int x, int z) {
            return land.ground(within(x, land.x0()), within(z, land.z0()));
        }

        int water(int x, int z) {
            return land.water(within(x, land.x0()), within(z, land.z0()));
        }

        private int within(int at, int from) {
            return Math.max(from, Math.min(from + land.size() - 1, at));
        }

        boolean wants(WatercoursePlanner.Stats kind, int x, int z) {
            return kind == this.kind && x == squareX && z == squareZ;
        }

        /** Whether a big fall has room around a spot. */
        boolean room(int x, int z, int reach) {
            if (!near(x, z)) return false;
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) if (!free(x + dx * reach, z + dz * reach)) return false;
            return true;
        }

        private boolean near(int x, int z) {
            if (Math.hypot(x - place.middleX(), z - place.middleZ()) > MOST_MOVED) return false;
            for (int[] other : tried) if (Math.hypot(x - other[0], z - other[1]) < OTHER) return false;
            return true;
        }

        private boolean free(int x, int z) {
            return land.holds(x, z) && open.test(ChunkPos.pack(x >> 4, z >> 4));
        }

        boolean allows(Object thing) {
            Place found = special(thing);
            if (!near(found.middleX(), found.middleZ()) || !holds(land, found)) return false;
            for (long chunk : found.chunks()) if (!open.test(chunk)) return false;
            return wrong(found, land, planned) == null;
        }
    }

    /** Something to be made: a special place, a big fall with its water, or a brook. */
    static final class Place {
        /** The place or big fall, or null for a brook. */
        final Object thing;
        /** The cells a big fall is planned in. */
        final List<Cell> cells;
        final List<WatercourseShape> shapes;
        final int minX;
        final int minZ;
        final int maxX;
        final int maxZ;
        /** What it is made in, once the land has room for it. */
        private Era era;
        /** Where it was planned, if that is not where it is. */
        private Place first;
        /** The current its water gets. */
        private Currents.Wish current;
        /** How its water meets the rivers there. */
        private RiverMerge merge;
        /** What its courses make of each chunk. */
        private Map<Long, WatercourseFeature.Plan> plans = Map.of();

        private Place(Object thing, List<Cell> cells, List<WatercourseShape> shapes, int minX, int minZ, int maxX, int maxZ) {
            this.thing = thing;
            this.cells = cells;
            this.shapes = shapes;
            this.minX = minX;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxZ = maxZ;
        }

        private static Place of(Object thing, List<Cell> cells, List<WatercourseShape> shapes) {
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (WatercourseShape shape : shapes) {
                minX = Math.min(minX, shape.minX);
                minZ = Math.min(minZ, shape.minZ);
                maxX = Math.max(maxX, shape.maxX);
                maxZ = Math.max(maxZ, shape.maxZ);
            }
            return new Place(thing, cells, shapes, minX, minZ, maxX, maxZ);
        }

        int middleX() {
            return minX + maxX >> 1;
        }

        int middleZ() {
            return minZ + maxZ >> 1;
        }

        /** The chunks it is made in. */
        List<Long> chunks() {
            return shapes.isEmpty() ? around() : List.copyOf(plans.keySet());
        }

        /** All chunks from one end of it to the other. */
        List<Long> around() {
            List<Long> chunks = new ArrayList<>();
            for (int cx = minX >> 4; cx <= maxX >> 4; cx++) for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) chunks.add(ChunkPos.pack(cx, cz));
            return chunks;
        }

        /** The kind of falls it is. */
        String name() {
            if (thing == null) return "brook";
            if (thing instanceof KeyholeFalls.Fall) return "keyhole";
            if (thing instanceof ColossalFalls.Fall) return "colossal";
            if (thing instanceof HorseshoeLakes.Lake lake) return lake.form == null ? "horseshoe" : "ring";
            if (thing instanceof TieredFalls.Falls) return "tiered";
            if (thing instanceof SpiralFalls.Spiral) return "spiral";
            if (thing instanceof CircleFalls.Circle) return "circle";
            if (thing instanceof TwinFalls.Pair) return "twins";
            if (thing instanceof CliffRivers.Cut) return "cliff river";
            if (thing instanceof Volcano) return "volcano";
            if (thing instanceof SulfurSpring) return "sulfur";
            if (thing instanceof WetlandSteps) return "wetland";
            if (thing instanceof DryRiver) return "dry";
            if (thing instanceof PaleHollow) return "pale";
            if (thing instanceof MushroomBrook) return "mushroom";
            return thing instanceof CoralLagoon ? "coral" : "weeping";
        }

        /** Whether it is one of the rare ones that need much room. */
        boolean grand() {
            return thing instanceof Volcano || !shapes.isEmpty() && !name().equals("keyhole") && !name().equals("brook");
        }

        String describe() {
            return name() + " " + middleX() + " " + middleZ() + (shapes.isEmpty() ? "" : ": " + shapes.getFirst().describe());
        }
    }

    // --- looking for them ---

    /** The places whose middle lies in a square of land, as the noise alone would have them. Takes a while. */
    static List<Place> find(Era land, int x0, int z0, int size) {
        Era own = land.own();
        int x1 = x0 + size - 1;
        int z1 = z0 + size - 1;
        List<Place> found = new ArrayList<>();
        WatercoursePlanner planner = own.rivers();
        Cell low = WatercoursePlanner.cellAt(x0 - WatercoursePlanner.CELL, z0 - WatercoursePlanner.CELL);
        Cell high = WatercoursePlanner.cellAt(x1 + WatercoursePlanner.CELL, z1 + WatercoursePlanner.CELL);
        for (int x = low.x(); x <= high.x(); x++) {
            for (int z = low.z(); z <= high.z(); z++) {
                Cell cell = new Cell(x, z);
                Object big = planner.big(cell);
                if (big == null || big instanceof TwinFalls.Pair twins && !twins.cell.equals(cell)) continue;
                List<Cell> cells = big instanceof TwinFalls.Pair twins ? List.of(twins.cell, twins.cell2) : List.of(cell);
                List<WatercourseShape> shapes = new ArrayList<>(2);
                for (Cell one : cells) planner.shape(one).ifPresent(shapes::add);
                if (shapes.size() == cells.size()) found.add(Place.of(big, cells, shapes));
            }
        }
        for (Volcano one : own.volcanoes().touching(x0, z0, x1, z1)) found.add(place(one, one.x0, one.z0, one.wide, one.deep));
        for (SulfurSpring one : own.sulfur().touching(x0, z0, x1, z1)) found.add(place(one, one.x0, one.z0, one.wide, one.deep));
        for (WetlandSteps one : own.wetlands().touching(x0, z0, x1, z1)) {
            found.add(new Place(one, List.of(), List.of(), one.minX, one.minZ, one.maxX, one.maxZ));
        }
        for (DryRiver one : own.dry().touching(x0, z0, x1, z1)) found.add(place(one, one.x0, one.z0, one.wide, one.deep));
        for (PaleHollow one : own.hollows().touching(x0, z0, x1, z1)) found.add(place(one, one.x0, one.z0, one.wide, one.deep));
        for (MushroomBrook one : own.mushrooms().touching(x0, z0, x1, z1)) found.add(place(one, one.x0, one.z0, one.wide, one.deep));
        for (CoralLagoon one : own.lagoons().touching(x0, z0, x1, z1)) found.add(place(one, one.x0, one.z0, one.wide, one.deep));
        for (WeepingWalls.Wall one : own.walls().touching(x0, z0, x1, z1)) found.add(place(one, one.x0, one.z0, one.wide, one.deep));
        for (WatercourseShape one : planner.keyholesTouching(x0, z0, x1, z1)) {
            found.add(Place.of(one.keyhole, List.of(one.course.cell()), List.of(one)));
        }
        found.removeIf(place -> place.middleX() < x0 || place.middleX() > x1 || place.middleZ() < z0 || place.middleZ() > z1);
        return found;
    }

    /** A big fall or a special place as something that could be made, or null where its course has no shape. */
    static Place of(WatercoursePlanner planner, Object thing) {
        if (thing instanceof WatercourseShape one) return Place.of(one.keyhole, List.of(one.course.cell()), List.of(one));
        if (!Landmark.big(thing)) return special(thing);
        List<Cell> cells = FallSpots.cells(thing);
        List<WatercourseShape> shapes = new ArrayList<>(2);
        for (Cell one : cells) planner.shape(one).ifPresent(shapes::add);
        return shapes.size() == cells.size() ? Place.of(thing, cells, shapes) : null;
    }

    /** The kind of falls that was made in a chunk, or null. */
    static String kind(ChunkAccess chunk) {
        return KIND.get(chunk);
    }

    private static Place place(Object thing, int x0, int z0, int wide, int deep) {
        return new Place(thing, List.of(), List.of(), x0, z0, x0 + wide - 1, z0 + deep - 1);
    }

    /** How many chunks around a square have to be read for a place in it, or more than {@link #MOST_MARGIN}. */
    static int margin(Place place, int x0, int z0, int size) {
        int beyond = Math.max(Math.max(x0 - place.minX, place.maxX - (x0 + size - 1)), Math.max(z0 - place.minZ, place.maxZ - (z0 + size - 1)));
        return Math.ceilDiv(beyond + 16, 16);
    }

    // --- fitting them into the land ---

    /** A place as the finished land has room for it, there or nearby, or null. */
    static Place fit(Era land, Place place, RiverReader.Land real, LongPredicate open, StringBuilder why) {
        Place here = fitted(land, place, real, open, why);
        // A volcano is far too large to find room for in a piece of land.
        if (here != null || place.thing instanceof Volcano) return here;
        List<int[]> tried = new ArrayList<>();
        tried.add(place.cells.isEmpty() ? new int[]{place.middleX(), place.middleZ()} : FallSpots.middle(place.thing));
        for (int i = 0; i < TRIES; i++) {
            Place other = again(land, place, real, open, tried);
            if (other == null) break;
            tried.add(new int[]{other.middleX(), other.middleZ()});
            if (why != null) why.append("; ").append(other.middleX()).append(' ').append(other.middleZ()).append(": ");
            Place there = fitted(land, other, real, open, why);
            if (there == null) continue;
            there.first = place;
            return there;
        }
        return null;
    }

    /** Looks for a place of the same kind on the land as it is, or returns null. */
    private static Place again(Era land, Place place, RiverReader.Land real, LongPredicate open, List<int[]> tried) {
        Era look = land.near(new Nearby(real, land.own().rivers().terrain(), place, open, List.copyOf(tried)));
        try (Era.Work ignored = Era.in(look)) {
            if (!place.cells.isEmpty()) {
                Object fall = look.rivers().again(place.thing);
                if (fall == null) return null;
                List<Cell> cells = fall instanceof KeyholeFalls.Fall ? place.cells : FallSpots.cells(fall);
                int[] middle = FallSpots.middle(fall);
                return new Place(fall, cells, List.of(), middle[0], middle[1], middle[0], middle[1]);
            }
            int x0 = real.x0();
            int z0 = real.z0();
            int x1 = x0 + real.size() - 1;
            int z1 = z0 + real.size() - 1;
            Object thing = place.thing;
            List<?> found = thing instanceof SulfurSpring ? look.sulfur().touching(x0, z0, x1, z1) : thing instanceof WetlandSteps ? look.wetlands().touching(x0, z0, x1, z1)
                    : thing instanceof DryRiver ? look.dry().touching(x0, z0, x1, z1) : thing instanceof PaleHollow ? look.hollows().touching(x0, z0, x1, z1)
                    : thing instanceof MushroomBrook ? look.mushrooms().touching(x0, z0, x1, z1) : thing instanceof CoralLagoon ? look.lagoons().touching(x0, z0, x1, z1)
                    : look.walls().touching(x0, z0, x1, z1);
            return found.stream().map(OwnFalls::special).min(java.util.Comparator.comparingDouble(
                    one -> Math.hypot(one.middleX() - place.middleX(), one.middleZ() - place.middleZ()))).orElse(null);
        }
    }

    private static Place special(Object thing) {
        if (thing instanceof SulfurSpring one) return place(one, one.x0, one.z0, one.wide, one.deep);
        if (thing instanceof WetlandSteps one) return new Place(one, List.of(), List.of(), one.minX, one.minZ, one.maxX, one.maxZ);
        if (thing instanceof DryRiver one) return place(one, one.x0, one.z0, one.wide, one.deep);
        if (thing instanceof PaleHollow one) return place(one, one.x0, one.z0, one.wide, one.deep);
        if (thing instanceof MushroomBrook one) return place(one, one.x0, one.z0, one.wide, one.deep);
        if (thing instanceof CoralLagoon one) return place(one, one.x0, one.z0, one.wide, one.deep);
        if (thing instanceof WeepingWalls.Wall one) return place(one, one.x0, one.z0, one.wide, one.deep);
        throw new IllegalArgumentException("Not a special place: " + thing);
    }

    /**
     * A place as the finished land has room for it where it is, or null.
     *
     * @param open whether something may still be made in a chunk
     * @param why  takes a note of what is in the way, or null
     */
    private static Place fitted(Era land, Place place, RiverReader.Land real, LongPredicate open, StringBuilder why) {
        Era own = land.own();
        if (place.cells.isEmpty()) {
            for (long chunk : place.chunks()) if (!open.test(chunk)) return no(why, "land that isn't free");
            if (!holds(real, place)) return no(why, "too far out");
            String wrong = wrong(place, real, own.rivers().terrain());
            if (wrong != null) return no(why, wrong);
            place.era = land.at(new Site(real, place));
            return place;
        }
        Era look = land.at(new Site(real, new Place(place.thing, place.cells, List.of(), 0, 0, 0, 0)));
        List<WatercourseShape> shapes = new ArrayList<>();
        try (Era.Work ignored = Era.in(look)) {
            if (place.thing instanceof KeyholeFalls.Fall keyhole) {
                WatercourseShape shape = look.rivers().keyhole(keyhole);
                if (shape != null) shapes.add(shape);
            } else for (Cell cell : place.cells) look.rivers().shape(cell).ifPresent(shapes::add);
        }
        if (shapes.size() != place.cells.size()) return no(why, "water in the way, or no room for its own");
        return shaped(land, Place.of(place.thing, place.cells, shapes), real, open, why);
    }

    /** The brook of a square of land, or null. */
    static Place brook(Era land, int x0, int z0, int size, RiverReader.Land real, LongPredicate open, StringBuilder why) {
        Era look = land.at(new Site(real, new Place(null, List.of(), List.of(), 0, 0, 0, 0)));
        int edge = 24;
        LongPredicate points = key -> {
            int x = (int) (key >> 32);
            int z = (int) key;
            return x >= real.x0() + edge && z >= real.z0() + edge && x < real.x0() + real.size() - edge && z < real.z0() + real.size() - edge
                    && open.test(ChunkPos.pack(x >> 4, z >> 4));
        };
        Place[] found = new Place[1];
        try (Era.Work ignored = Era.in(look)) {
            look.rivers().brook(x0, z0, size, points, shape -> {
                if (why != null) why.append(why.isEmpty() ? "" : "; ");
                found[0] = shaped(land, Place.of(null, List.of(shape.course.cell()), List.of(shape)), real, open, why);
                return found[0] != null;
            });
        }
        return found[0];
    }

    private static Place no(StringBuilder why, String reason) {
        if (why != null) why.append(reason);
        return null;
    }

    private static boolean holds(RiverReader.Land real, Place place) {
        return real.holds(place.minX - CLEAR, place.minZ - CLEAR) && real.holds(place.maxX + CLEAR, place.maxZ + CLEAR);
    }

    /** Works out what courses make of the land, and whether all other water there stays as it is. */
    private static Place shaped(Era land, Place place, RiverReader.Land real, LongPredicate open, StringBuilder why) {
        if (!holds(real, place)) return no(why, "too far out");
        Era era = land.at(new Site(real, place));
        try (Era.Work ignored = Era.in(era)) {
            WatercoursePlanner planner = era.rivers();
            if (place.thing == null) {
                List<WatercourseShape> cherry = planner.cherries.among(new ArrayList<>(place.shapes));
                if (cherry.getFirst() != place.shapes.getFirst()) return shaped(land, Place.of(null, place.cells, cherry), real, open, why);
            }
            for (WatercourseShape shape : place.shapes) if (!era.caves().clear(shape, planner.terrain(), place.thing == null ? 0 : THINNER)) return no(why, "a cavern under it");
            WatercourseTerrain planned = land.own().rivers().terrain();
            Map<Long, WatercourseFeature.Plan> plans = new LinkedHashMap<>();
            for (int cx = place.minX - 2 >> 4; cx <= place.maxX + 2 >> 4; cx++) {
                for (int cz = place.minZ - 2 >> 4; cz <= place.maxZ + 2 >> 4; cz++) {
                    long key = ChunkPos.pack(cx, cz);
                    var plan = WatercourseFeature.Plan.whole(planner, cx, cz);
                    if (plan == null) continue;
                    if (!open.test(key)) return no(why, "land that isn't free");
                    plans.put(key, plan);
                }
            }
            place.merge = RiverMerge.of(plans, real, planned, why);
            if (place.merge == null) return null;
            if (place.merge.left > place.merge.banks * MOST_LEFT) return no(why, "too much water beside it");
            place.plans = plans;
            place.current = Currents.plan(plans);
        }
        place.era = era;
        return place;
    }

    /** The water another mod gave a column, or {@link RiverReader#DRY}. That of the land itself is planned with. */
    static int foreign(RiverReader.Land real, WatercourseTerrain planned, int x, int z) {
        int water = real.water(x, z);
        return water == RiverReader.DRY || planned.water(x, z) && Math.abs(planned.surface(x, z) - water) <= 1 ? RiverReader.DRY : water;
    }

    /** What keeps a special place from being made in the land as it is, or null for nothing. */
    private static String wrong(Place place, RiverReader.Land real, WatercourseTerrain planned) {
        boolean shore = place.thing instanceof CoralLagoon || place.thing instanceof WetlandSteps;
        int looked = 0;
        int rough = 0;
        int dried = 0;
        for (int x = place.minX - CLEAR; x <= place.maxX + CLEAR; x++) {
            for (int z = place.minZ - CLEAR; z <= place.maxZ + CLEAR; z++) {
                int water = real.water(x, z);
                if (water != RiverReader.DRY && near(place.thing, x, z) && foreign(real, planned, x, z) != RiverReader.DRY) {
                    // On a shore it runs into that water, and only a little of its edge may become land.
                    boolean dries = place.thing instanceof WetlandSteps steps && part(steps.index(x, z), c -> steps.changed(c) && steps.level[c] == WetlandSteps.NONE);
                    if (!shore || water > real.sea() || dries && ++dried > MOST_DRIED) return "water at " + x + " " + water + " " + z;
                }
                if (((x | z) & 3) != 0 || !part(place.thing, x, z)) continue;
                looked++;
                if (Math.abs(planned.floor(x, z) - real.ground(x, z)) > ROUGH) rough++;
            }
        }
        return rough > looked * ROUGH_SHARE ? "land unlike what was planned for, " + rough + " of " + looked : null;
    }

    private static boolean near(Object thing, int x, int z) {
        for (int dx = -CLEAR; dx <= CLEAR; dx += CLEAR) for (int dz = -CLEAR; dz <= CLEAR; dz += CLEAR) if (part(thing, x + dx, z + dz)) return true;
        return false;
    }

    /** Whether a special place changes a column. */
    private static boolean part(Object thing, int x, int z) {
        if (thing instanceof Volcano one) return part(one.index(x, z), one::touched);
        if (thing instanceof SulfurSpring one) return part(one.index(x, z), one::touched);
        if (thing instanceof WetlandSteps one) return part(one.index(x, z), one::touched);
        if (thing instanceof DryRiver one) return part(one.index(x, z), c -> one.out[c] <= DryRiver.AROUND);
        if (thing instanceof PaleHollow one) return part(one.index(x, z), c -> PaleCarver.touched(one, c));
        if (thing instanceof MushroomBrook one) return part(one.index(x, z), one::touched);
        if (thing instanceof CoralLagoon one) return part(one.index(x, z), c -> CoralCarver.touched(one, c));
        return thing instanceof WeepingWalls.Wall one && part(one.index(x, z), one::changed);
    }

    private static boolean part(int column, IntPredicate touched) {
        return column >= 0 && touched.test(column);
    }

    // --- making them ---

    /** Whether the hall a place falls into is there. Land made before there were any such falls has none. */
    static boolean opens(ServerLevel level, Place place) {
        for (WatercourseShape shape : place.shapes) {
            WatercourseShape.Sink sink = UndergroundPlanner.mouth(shape);
            if (sink == null) continue;
            BlockPos pos = BlockPos.containing(sink.x(), sink.floor(), sink.z());
            LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk == null || chunk.getFluidState(pos).isEmpty()) return false;
        }
        return true;
    }

    /**
     * What has to be done to make a place in the complete land it was fitted to, in order. No two steps need the same tick.
     */
    static Deque<Runnable> steps(ServerLevel level, Place place) {
        Deque<Runnable> steps = new ArrayDeque<>();
        List<Long> chunks = place.chunks();
        Consumer<Runnable> add = step -> steps.add(() -> {
            try (Era.Work ignored = Era.in(place.era)) {
                step.run();
            }
        });
        if (place.shapes.isEmpty()) {
            for (long key : chunks) add.accept(() -> clear(level, place, key));
            Consumer<Long> build = key -> {
                build(level, place.thing, new ChunkPos(ChunkPos.getX(key), ChunkPos.getZ(key)));
                place.era.site.finished.add(key);
            };
            // A volcano is large, and most of it rock. Only what lava can run from is made at once, when all around it stands.
            List<Long> last = chunks.stream().filter(key -> !(place.thing instanceof Volcano volcano) || molten(volcano, key)).toList();
            for (long key : chunks) if (!last.contains(key)) add.accept(() -> build.accept(key));
            add.accept(() -> last.forEach(build));
        } else {
            place.plans.forEach((key, plan) -> add.accept(() -> plan.makeWay(level, chunk(level, key))));
            // The old water of a river goes before anything is carved, so no chunk meets that of the next.
            RiverReader.Land before = place.era.site.land;
            if (!place.merge.covered.isEmpty()) {
                place.plans.forEach((key, plan) -> add.accept(() -> plan.clear(level, chunk(level, key), before::ground, before::water,
                        (x, z) -> place.merge.covered.contains(ChunkPos.pack(x, z)))));
            }
            // Still water stays where it is until something beside it changes, so only the falls have to wait for the rest.
            List<BlockPos> flowing = new ArrayList<>();
            place.plans.forEach((key, plan) -> add.accept(() -> plan.columns(level, chunk(level, key), place.shapes, flowing)));
            place.plans.forEach((key, plan) -> add.accept(() -> plan.close(level, chunk(level, key), before::ground)));
            add.accept(() -> {
                flowing.forEach(pos -> level.scheduleTick(pos, Fluids.FLOWING_WATER, 0));
                for (BlockPos pos : place.merge.meeting) {
                    var there = level.getFluidState(pos);
                    if (!there.isEmpty()) level.scheduleTick(pos, there.getType(), 1);
                }
            });
            place.plans.forEach((key, plan) -> add.accept(() -> plan.dress(level, chunk(level, key), place.shapes)));
            for (long key : chunks) add.accept(() -> WatercourseFeature.restore(level, chunk(level, key)));
        }
        for (long key : chunks) {
            add.accept(() -> {
                LevelChunk chunk = chunk(level, key);
                LoadedChunks.finishNow(level, chunk);
                grass(level, place, chunk);
                if (place.thing != null) KIND.set(chunk, place.name());
            });
        }
        if (!place.shapes.isEmpty()) add.accept(() -> Currents.ask(level, place.current));
        if (place.thing == null) add.accept(() -> Discoveries.noteStream(level, place.shapes.getFirst().course));
        if (place.first != null) {
            add.accept(() -> MOVED.set(level.getChunk(place.first.middleX() >> 4, place.first.middleZ() >> 4), place.middleX() + " " + place.middleZ()));
        }
        return steps;
    }

    /** Where a place really is: the middle of it, moved or not. */
    static int[] middle(ChunkAccess chunk, Place place) {
        String moved = MOVED.get(chunk);
        if (moved == null) return new int[]{place.middleX(), place.middleZ()};
        String[] parts = moved.split(" ");
        return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
    }

    /** Whether a volcano has any lava in a chunk. */
    private static boolean molten(Volcano volcano, long chunk) {
        for (int i = 0; i < 256; i++) {
            int c = volcano.index((ChunkPos.getX(chunk) << 4) + (i >> 4), (ChunkPos.getZ(chunk) << 4) + (i & 15));
            if (c >= 0 && (volcano.level[c] != Volcano.NONE || volcano.spill[c] != Volcano.NONE)) return true;
        }
        return false;
    }

    /** Lets grass grow on ground that was made bare. That of the land around grew before there was any fall. */
    private static void grass(ServerLevel level, Place place, LevelChunk chunk) {
        if (!place.era.settings.on(Setting.PLANTS)) return;
        var plan = place.plans.get(ChunkPos.pack(chunk.getPos().x(), chunk.getPos().z()));
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 256; i++) {
            int x = chunk.getPos().getMinBlockX() + (i >> 4);
            int z = chunk.getPos().getMinBlockZ() + (i & 15);
            if (plan != null ? plan.field()[(i >> 4) + 1][(i & 15) + 1].kind() != WatercourseFeature.Kind.BANK : !part(place.thing, x, z)) continue;
            // In tufts, as the game grows it.
            if (WatercourseBanks.noise(level.getSeed() ^ GRASS_SALT, x / 5.0, z / 5.0) < 0.05 || (WatercoursePlanner.mix(GRASS_SALT, x, z) & 3) == 0) continue;
            pos.set(x, level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z), z);
            if (level.getBlockState(pos).isAir() && level.getBlockState(pos.below()).is(Blocks.GRASS_BLOCK)) {
                level.setBlock(pos, Blocks.SHORT_GRASS.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            }
        }
    }

    /** How many columns of another mod's water in the chunks of a place are gone, for the log. */
    static String changed(ServerLevel level, Place place) {
        RiverReader.Land before = place.era.site.land;
        WatercourseTerrain planned = place.era.land.own().rivers().terrain();
        int wet = 0;
        List<String> gone = new ArrayList<>();
        for (long key : place.chunks()) {
            for (int i = 0; i < 256; i++) {
                int x = (ChunkPos.getX(key) << 4) + (i >> 4);
                int z = (ChunkPos.getZ(key) << 4) + (i & 15);
                int water = foreign(before, planned, x, z);
                if (water == RiverReader.DRY) continue;
                wet++;
                BlockPos pos = new BlockPos(x, water, z);
                // Running water settles by a block as soon as anything beside it changes.
                if (level.getFluidState(pos).isEmpty() && level.getFluidState(pos.below()).isEmpty()) gone.add(x + " " + water + " " + z);
            }
        }
        return gone.size() + " of " + wet + " columns of other water gone" + (gone.isEmpty() ? "" : ", as at " + gone.getFirst());
    }

    private static LevelChunk chunk(ServerLevel level, long key) {
        // Read again if everyone has gone away while the place is being made.
        return level.getChunk(ChunkPos.getX(key), ChunkPos.getZ(key));
    }

    /** Fells the trees that stand where a special place changes the land. */
    private static void clear(ServerLevel level, Place place, long key) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 256; i++) {
            int x = (ChunkPos.getX(key) << 4) + (i >> 4);
            int z = (ChunkPos.getZ(key) << 4) + (i & 15);
            if (!part(place.thing, x, z)) continue;
            int ground = place.era.site.land.ground(x, z);
            if (level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1 > ground) WaterfallCanopy.fell(level, pos.set(x, ground + 1, z));
        }
    }

    private static void build(ServerLevel level, Object thing, ChunkPos chunk) {
        if (thing instanceof Volcano) VolcanoCarver.place(level, chunk);
        else if (thing instanceof SulfurSpring) SulfurSpringCarver.place(level, chunk);
        else if (thing instanceof WetlandSteps) WetlandCarver.place(level, chunk);
        else if (thing instanceof DryRiver) DryCarver.place(level, chunk);
        else if (thing instanceof PaleHollow) PaleCarver.place(level, chunk);
        else if (thing instanceof MushroomBrook) MushroomCarver.place(level, chunk);
        else if (thing instanceof CoralLagoon) CoralCarver.place(level, chunk);
        else WeepingWallCarver.place(level, chunk);
    }
}
