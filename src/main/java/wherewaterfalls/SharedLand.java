package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;

/**
 * Adds falls to the rivers of a world whose water another mod draws. Those rivers can't be foreseen, so nothing is
 * carved while the land generates. Once a square of land and what surrounds it is complete, its rivers are read back
 * from the blocks, the best of their drops become falls in this mod's shapes and themes, and the rest is left alone.
 *
 * <p>The land is taken in squares of {@link #CELL} blocks. A fall belongs to the square its first drop lies in, and
 * the square is read with a margin around it, so a river running through is seen well past the edge.
 */
final class SharedLand {
    private SharedLand() {}

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");

    /** Marks for good the chunks generated with the mod, in which it may still change the land. */
    private static final WaterfallPlatform.Attachment<Boolean> OPEN =
            WaterfallPlatform.attachment("shared_open", Codec.BOOL);
    /** Marks a chunk whose square is still to be read. */
    private static final WaterfallPlatform.Attachment<Boolean> PENDING =
            WaterfallPlatform.attachment("shared_pending", Codec.BOOL);
    /** Marks the chunks a fall was made in. */
    private static final WaterfallPlatform.Attachment<Boolean> FALLS =
            WaterfallPlatform.attachment("shared_falls", Codec.BOOL);

    /** The side of a square in blocks, and in chunks. */
    private static final int CELL = 128;
    private static final int CELL_CHUNKS = CELL / 16;
    /** How far around its square the land is read, in chunks. */
    private static final int MARGIN_CHUNKS = 4;
    /** The least the water of a square must drop for it to be read at all. */
    private static final int LEAST_DROP = 5;
    /** Blocks between two falls that don't belong to the same drop. */
    private static final int SPACING = 40;
    /** Squares worked on at the same time. */
    private static final int MAX_ACTIVE = 3;
    /** How long a tick may go on with a place that is being made. */
    private static final long SHARE = 15_000_000;
    /** Rows of chunks read in a tick. */
    private static final int ROWS_PER_TICK = 4;
    /** Ticks players may have spent around a chunk for it still to count as untouched. */
    private static final long SETTLED_IN = 6000;

    private static final Map<ServerLevel, Map<Long, Square>> SQUARES = new WeakHashMap<>();
    /** The last chunk of each level whose water is being told apart. */
    private static final Map<ServerLevel, CompletableFuture<Boolean>> ASKED = new WeakHashMap<>();

    /** A square of land on its way to being read. */
    private static final class Square {
        final int x;
        final int z;
        /** Its loaded chunks, and the highest and lowest water in them. */
        final Set<Long> seen = new LinkedHashSet<>();
        int highest = Integer.MIN_VALUE;
        int lowest = Integer.MAX_VALUE;
        /** Whether it holds water that one of this mod's courses may be led together with. */
        boolean wanted;
        /** The chunks of which that is still being worked out. */
        final Map<Long, CompletableFuture<Boolean>> asked = new HashMap<>();
        /** The land around it, filled in row by row once it is complete. */
        RiverReader.Land land;
        int rows;
        /** The mod's own places in it, as the noise alone would have them, and how far around the square that needs the land. */
        CompletableFuture<List<OwnFalls.Place>> places;
        int margin = MARGIN_CHUNKS;
        /** The chunks read in which something may be made. */
        final Set<Long> free = new HashSet<>();
        CompletableFuture<Work> falls;
        /** What is left to do of the place being made. */
        java.util.Deque<Runnable> steps = new java.util.ArrayDeque<>();
        /** How many of its falls have been made or left out. */
        int made;

        Square(int x, int z) {
            this.x = x;
            this.z = z;
        }

        int fromChunkX() {
            return x * CELL_CHUNKS - margin;
        }

        int fromChunkZ() {
            return z * CELL_CHUNKS - margin;
        }

        /** The side of the land that is read, in chunks. */
        int chunks() {
            return CELL_CHUNKS + 2 * margin;
        }

        /** Takes only the places the land can be read for, and reads as much of it as they need. */
        void takeIn(List<OwnFalls.Place> found) {
            for (OwnFalls.Place place : found) {
                int needed = OwnFalls.margin(place, x * CELL, z * CELL, CELL);
                if (needed <= OwnFalls.MOST_MARGIN) margin = Math.max(margin, needed);
            }
        }
    }

    /** All that is made in a square: the mod's own places first, then falls on the rivers there, then a brook of its own. */
    private record Work(List<OwnFalls.Place> places, List<Fall> falls, OwnFalls.Place brook) {
        int size() {
            return places.size() + falls.size() + 1;
        }

        OwnFalls.Place place(int i) {
            return i < places.size() ? places.get(i) : i == size() - 1 ? brook : null;
        }
    }

    /** A fall to be made, and what it makes of each chunk it reaches. */
    private record Fall(WatercourseShape shape, Map<Long, WatercourseFeature.Plan> plans, Currents.Wish current) {
        static Fall of(WatercoursePlanner planner, WatercourseShape shape) {
            Map<Long, WatercourseFeature.Plan> plans = new LinkedHashMap<>();
            for (int cx = shape.minX - 2 >> 4; cx <= shape.maxX + 2 >> 4; cx++) {
                for (int cz = shape.minZ - 2 >> 4; cz <= shape.maxZ + 2 >> 4; cz++) {
                    var plan = WatercourseFeature.Plan.of(planner, List.of(shape), cx, cz);
                    if (plan != null) plans.put(ChunkPos.pack(cx, cz), plan);
                }
            }
            return new Fall(shape, plans, Currents.plan(plans));
        }
    }

    static void register() {
        WaterfallPlatform.onChunkLoad(SharedLand::loaded, PENDING);
        // No place is left half made in a world that is closed.
        WaterfallPlatform.beforeStop(server -> {
            for (ServerLevel level : server.getAllLevels()) {
                for (Square square : SQUARES.getOrDefault(level, Map.of()).values()) {
                    while (!square.steps.isEmpty()) square.steps.poll().run();
                }
            }
        });
        WaterfallPlatform.afterLevelTick(SharedLand::tick);
    }

    /** Notes on a chunk being generated that its rivers are still to be read. */
    static void mark(ChunkAccess chunk) {
        OPEN.set(chunk, true);
        PENDING.set(chunk, true);
    }

    private static void loaded(ServerLevel level, LevelChunk chunk) {
        // Most land has no water above the sea, or only level water, and needs no closer look.
        int[] water = new int[256];
        read(chunk, water, new int[256], 0, 16);
        Era era = Era.of(level, chunk);
        WatercoursePlanner planner = era.rivers();
        int sea = level.getSeaLevel() - 1;
        if (!era.settings.on(Setting.FOREIGN_WATER) || !planner.shared() && !ForeignWater.wet(water, sea)) {
            PENDING.remove(chunk);
            return;
        }
        int cx = chunk.getPos().x();
        int cz = chunk.getPos().z();
        int x = Math.floorDiv(cx, CELL_CHUNKS);
        int z = Math.floorDiv(cz, CELL_CHUNKS);
        Square square = SQUARES.computeIfAbsent(level, key -> new LinkedHashMap<>())
                .computeIfAbsent(ChunkPos.pack(x, z), key -> new Square(x, z));
        square.seen.add(ChunkPos.pack(cx, cz));
        if (!planner.shared()) {
            WeepingWalls walls = era.walls();
            // One after the other: what they wait for is mostly the same plan, and the threads are needed for the land.
            var asked = ASKED.getOrDefault(level, CompletableFuture.completedFuture(false)).handleAsync((before, failed) ->
                    ForeignWater.notable(planner, walls, cx * 16, cz * 16, water, sea), Util.backgroundExecutor());
            ASKED.put(level, asked);
            square.asked.put(ChunkPos.pack(cx, cz), asked);
            return;
        }
        for (int surface : water) {
            if (surface < sea) continue;
            square.highest = Math.max(square.highest, surface);
            square.lowest = Math.min(square.lowest, surface);
        }
    }

    private static void tick(ServerLevel level) {
        Map<Long, Square> squares = SQUARES.get(level);
        if (squares == null || squares.isEmpty()) return;
        int active = 0;
        for (Iterator<Square> all = squares.values().iterator(); all.hasNext(); ) {
            Square square = all.next();
            // What has been begun is finished, even when nobody stays to see it.
            if (!square.steps.isEmpty()) {
                long began = System.nanoTime();
                while (!square.steps.isEmpty() && System.nanoTime() - began < SHARE) square.steps.poll().run();
                return;
            }
            square.seen.removeIf(key -> chunk(level, key) == null);
            for (var asked = square.asked.entrySet().iterator(); asked.hasNext(); ) {
                var one = asked.next();
                if (!one.getValue().isDone()) continue;
                asked.remove();
                LevelChunk chunk = chunk(level, one.getKey());
                if (one.getValue().join()) square.wanted = true;
                else if (chunk != null && !square.wanted) {
                    PENDING.remove(chunk);
                    square.seen.remove(one.getKey());
                }
            }
            if (square.seen.isEmpty()) {
                all.remove();
                continue;
            }
            if (active == MAX_ACTIVE) break;
            boolean falling = square.wanted || square.highest - square.lowest >= LEAST_DROP;
            if (!nearPlayer(level, square)) continue;
            Era era = era(level, square);
            // The mod's own places don't need any water to be there.
            if (!falling && !era.shared) continue;
            active++;
            if (square.places == null) {
                square.places = !era.shared ? CompletableFuture.completedFuture(List.of()) : CompletableFuture.supplyAsync(() ->
                        OwnFalls.find(era, square.x * CELL, square.z * CELL, CELL), Util.backgroundExecutor());
            }
            if (!square.places.isDone()) continue;
            if (!falling && square.places.join().isEmpty() && !era.own().rivers().brookWanted(square.x * CELL, square.z * CELL)) {
                done(level, square);
                all.remove();
                continue;
            }
            if (square.land == null) square.takeIn(square.places.join());
            if (!complete(level, square)) continue;
            WatercoursePlanner planner = era.rivers();
            UndergroundPlanner caverns = era.caves();
            WeepingWalls walls = era.walls();
            if (square.land == null || square.rows < square.chunks()) {
                readOn(level, square, ROWS_PER_TICK);
                continue;
            }
            if (square.falls == null) {
                square.falls = CompletableFuture.supplyAsync(() -> work(era, planner, caverns, walls, square, null),
                        Util.backgroundExecutor());
            }
            if (!square.falls.isDone()) continue;
            Work work = square.falls.join();
            while (square.made < work.size()) {
                int next = square.made++;
                OwnFalls.Place place = work.place(next);
                if (place != null) {
                    if (!open(level, era, place.chunks()) || !OwnFalls.opens(level, place)) continue;
                    square.steps = steps(level, place);
                    return;
                }
                if (next == work.size() - 1) continue;
                Fall fall = work.falls.get(next - work.places.size());
                if (!open(level, era, fall.plans.keySet())) continue;
                make(level, fall);
                // One a tick, to spread the work out.
                return;
            }
            done(level, square);
            all.remove();
            return;
        }
    }

    /** Notes on the chunks of a square that nothing more is to be made there. */
    private static void done(ServerLevel level, Square square) {
        for (int cx = square.x * CELL_CHUNKS; cx < (square.x + 1) * CELL_CHUNKS; cx++) {
            for (int cz = square.z * CELL_CHUNKS; cz < (square.z + 1) * CELL_CHUNKS; cz++) {
                LevelChunk chunk = chunk(level, ChunkPos.pack(cx, cz));
                if (chunk != null) PENDING.remove(chunk);
            }
        }
    }

    /** The era a square is read in: where lands with and without rivers of another mod meet, that of the former. */
    private static Era era(ServerLevel level, Square square) {
        // One made on request has none.
        Era first = square.seen.isEmpty() ? Era.of(level) : null;
        for (long key : square.seen) {
            Era era = Era.of(level, chunk(level, key));
            if (era.shared) return era;
            if (first == null) first = era;
        }
        return first;
    }

    /**
     * Whether a square's land and the chunks around it are all there, asking for those that aren't. The outermost ring
     * is only there so that nothing it generates can still reach into the land that is read.
     */
    private static boolean complete(ServerLevel level, Square square) {
        boolean complete = true;
        for (int cx = square.fromChunkX() - 1; cx <= square.fromChunkX() + square.chunks(); cx++) {
            for (int cz = square.fromChunkZ() - 1; cz <= square.fromChunkZ() + square.chunks(); cz++) {
                complete &= level.getChunkSource().getChunkNow(cx, cz) != null;
                // Lasts a tick, so the land is let go as soon as nothing asks for it.
                level.getChunkSource().addTicketWithRadius(TicketType.UNKNOWN, new ChunkPos(cx, cz), 0);
            }
        }
        return complete;
    }

    /** Whether a player is near enough that most of a square's surroundings load for them anyway. */
    private static boolean nearPlayer(ServerLevel level, Square square) {
        int distance = Math.max(2, level.getServer().getPlayerList().getViewDistance() - MARGIN_CHUNKS);
        for (ServerPlayer player : level.players()) {
            int px = player.blockPosition().getX() >> 4;
            int pz = player.blockPosition().getZ() >> 4;
            int fromX = square.x * CELL_CHUNKS;
            int fromZ = square.z * CELL_CHUNKS;
            int dx = Math.max(0, Math.max(fromX - px, px - fromX - CELL_CHUNKS + 1));
            int dz = Math.max(0, Math.max(fromZ - pz, pz - fromZ - CELL_CHUNKS + 1));
            if (dx <= distance && dz <= distance) return true;
        }
        return false;
    }

    /** Reads the next rows of chunks of a square's land. */
    private static void readOn(ServerLevel level, Square square, int rows) {
        int size = square.chunks() * 16;
        Era era = era(level, square);
        if (square.land == null) {
            int[] water = new int[size * size];
            Arrays.fill(water, RiverReader.DRY);
            square.land = new RiverReader.Land(square.fromChunkX() * 16, square.fromChunkZ() * 16, size, water,
                    new int[size * size], level.getSeaLevel() - 1);
        }
        for (int end = Math.min(square.chunks(), square.rows + rows); square.rows < end; square.rows++) {
            for (int column = 0; column < square.chunks(); column++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(square.fromChunkX() + column,
                        square.fromChunkZ() + square.rows);
                int at = square.rows * 16 * size + column * 16;
                read(chunk, square.land.water(), square.land.ground(), at, size);
                UndergroundFeature.hide(level, chunk, square.land.water(), at, size);
                if (free(level, era, chunk)) square.free.add(ChunkPos.pack(chunk.getPos().x(), chunk.getPos().z()));
            }
        }
    }

    /** Reads the open water and the ground of a chunk's columns, seeing past trees and plants. */
    private static void read(LevelChunk chunk, int[] water, int[] ground, int at, int stride) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int lowest = chunk.getMinY();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int i = at + z * stride + x;
                water[i] = RiverReader.DRY;
                ground[i] = lowest;
                pos.set(x, 0, z);
                for (int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z); y >= lowest; y--) {
                    BlockState state = chunk.getBlockState(pos.setY(y));
                    if (state.getFluidState().is(FluidTags.WATER)) {
                        if (water[i] == RiverReader.DRY) water[i] = y;
                    } else if (state.is(BlockTags.ICE) && water[i] == RiverReader.DRY
                            && chunk.getBlockState(pos.setY(y - 1)).getFluidState().is(FluidTags.WATER)) {
                        // A frozen river has water under its ice; a glacier has not.
                        water[i] = y;
                    } else if (Waterscape.isGround(state)) {
                        ground[i] = y;
                        break;
                    }
                }
            }
        }
    }

    /** All that a square gets. Reads only the land, so any thread may work it out. */
    private static Work work(Era era, WatercoursePlanner planner, UndergroundPlanner caverns, WeepingWalls walls, Square square, List<String> notes) {
        List<OwnFalls.Place> places = new ArrayList<>();
        Set<Long> taken = new HashSet<>();
        java.util.function.LongPredicate open = chunk -> square.free.contains(chunk) && !taken.contains(chunk);
        for (OwnFalls.Place place : square.places.join()) {
            StringBuilder why = notes == null ? null : new StringBuilder();
            OwnFalls.Place fitted = OwnFalls.fit(era, place, square.land, open, why);
            if (notes != null) notes.add(fitted != null ? fitted.describe() + (why.isEmpty() ? "" : " - moved, as " + place.describe() + " didn't fit: " + why) : place.describe() + " - left out: " + why);
            if (fitted == null) continue;
            places.add(fitted);
            taken.addAll(fitted.chunks());
        }
        List<Fall> falls = falls(planner, caverns, walls, square, notes);
        // Its own places come first where both want the same land.
        Set<Long> kept = new HashSet<>(taken);
        if (era.shared) {
            for (OwnFalls.Place place : OwnFalls.find(era, (square.x - 2) * CELL, (square.z - 2) * CELL, 5 * CELL)) {
                // Few lands have room for the grand ones, so the rivers of the squares around leave them theirs.
                // One of this square that found no room leaves its land to them.
                boolean here = Math.floorDiv(place.middleX(), CELL) == square.x && Math.floorDiv(place.middleZ(), CELL) == square.z;
                if (place.grand() && !here) kept.addAll(place.around());
            }
        }
        falls.removeIf(fall -> !java.util.Collections.disjoint(fall.plans.keySet(), kept));
        for (Fall fall : falls) taken.addAll(fall.plans.keySet());
        // Brooks can rise anywhere, so they leave the places of the squares around to what is planned there.
        if (era.shared) {
            for (OwnFalls.Place place : OwnFalls.find(era, square.x * CELL - CELL, square.z * CELL - CELL, 3 * CELL)) taken.addAll(place.around());
        }
        StringBuilder why = notes == null ? null : new StringBuilder();
        OwnFalls.Place brook = era.shared ? OwnFalls.brook(era, square.x * CELL, square.z * CELL, CELL, square.land, open, why) : null;
        if (notes != null && (brook != null || !why.isEmpty())) notes.add(brook != null ? brook.describe() : "Brook left out: " + why);
        return new Work(places, falls, brook);
    }

    /** The falls a square's rivers get, the best first. Reads only the land, so any thread may work them out. */
    private static List<Fall> falls(WatercoursePlanner planner, UndergroundPlanner caverns, WeepingWalls walls, Square square,
                                    List<String> notes) {
        RiverReader.Land land = square.land;
        List<RiverSites.Site> sites = new ArrayList<>();
        boolean shared = planner.shared();
        if (shared) for (RiverReader.Stem stem : RiverReader.read(land)) sites.addAll(RiverSites.pick(stem));
        sites.sort(Comparator.comparingDouble(RiverSites.Site::worth).reversed());
        // The falls of the rivers themselves come first, then at most one new way over a rim and one to other water.
        List<RiverSites.Site> spills = shared ? RiverSites.spills(land, square.x * CELL, square.z * CELL, CELL) : new ArrayList<>();
        spills.sort(Comparator.comparingDouble(RiverSites.Site::worth).reversed());
        if (shared) {
            long seed = planner.terrain().seed();
            sites.removeIf(site -> !Wanted.at(planner.settings(), Setting.FOREIGN_WATER_COMMON, seed, site.x(), site.z()));
            spills.removeIf(site -> !Wanted.at(planner.settings(), Setting.FOREIGN_WATER_COMMON, seed, site.x(), site.z()));
        }
        int rivers = sites.size();
        sites.addAll(spills);
        int over = sites.size();
        long start = System.nanoTime();
        sites.addAll(ForeignWater.ways(land, square.x * CELL, square.z * CELL, CELL, planner.terrain().seed(), planner.settings(), shared ? null
                : ForeignWater.owners(planner, walls, land.x0(), land.z0(), land.x0() + land.size() - 1, land.z0() + land.size() - 1), notes));
        ForeignWater.SQUARES.add(System.nanoTime() - start);
        List<RiverSites.Site> taken = new ArrayList<>();
        List<Fall> falls = new ArrayList<>();
        for (int i = 0; i < sites.size(); i++) {
            RiverSites.Site site = sites.get(i);
            boolean own = Math.floorDiv(site.x(), CELL) == square.x && Math.floorDiv(site.z(), CELL) == square.z;
            boolean clear = taken.stream().allMatch(other -> Math.hypot(other.x() - site.x(), other.z() - site.z())
                    >= SPACING + (other.last() - other.first() + site.last() - site.first()) / 2.0);
            if (!clear) continue;
            StringBuilder why = notes == null ? null : new StringBuilder();
            WatercourseShape shape = WatercourseShape.rework(site, land, planner.terrain(), why);
            if (shape != null && !caverns.clear(shape, planner.terrain())) {
                if (why != null) why.append("a cavern under it: ").append(shape.describe());
                shape = null;
            }
            if (notes != null && own) {
                notes.add(String.format(java.util.Locale.ROOT, "%d %d %s %d over %d: %s", site.x(), site.z(),
                        i < rivers ? "drop" : i < over ? "spillway" : "way over", site.drop(), site.last() - site.first(), shape == null ? "no room, " + why : shape.describe()));
            }
            if (shape == null) continue;
            // Falls of the squares around count for the spacing, but are made with their own square.
            taken.add(site);
            if (own) falls.add(Fall.of(planner, shape));
            if (i >= over) break;
            if (i >= rivers) i = over - 1;
        }
        return falls;
    }

    /** Whether all the land of a fall was generated for it, is untouched, and has no fall yet. */
    private static boolean open(ServerLevel level, Era era, java.util.Collection<Long> chunks) {
        for (long key : chunks) {
            LevelChunk chunk = chunk(level, key);
            if (chunk == null || !free(level, era, chunk)) return false;
        }
        return true;
    }

    private static boolean free(ServerLevel level, Era era, LevelChunk chunk) {
        return OPEN.get(chunk) != null && chunk.getInhabitedTime() <= SETTLED_IN && !era.strange(chunk) && FALLS.get(chunk) == null;
    }

    /** Takes the land of one of the mod's own places for it, and returns what is to be done there. */
    private static java.util.Deque<Runnable> steps(ServerLevel level, OwnFalls.Place place) {
        for (long key : place.chunks()) FALLS.set(chunk(level, key), true);
        var steps = OwnFalls.steps(level, place);
        if (!LOG_PLACEMENTS) return steps;
        for (WatercourseShape shape : place.shapes) WatercourseFeature.remember(level, shape);
        long[] spent = new long[2];
        var timed = new java.util.ArrayDeque<Runnable>();
        for (Runnable step : steps) {
            timed.add(() -> {
                long start = System.nanoTime();
                step.run();
                long took = System.nanoTime() - start;
                spent[0] += took;
                spent[1] = Math.max(spent[1], took);
            });
        }
        timed.add(() -> LOGGER.info("Made its own {}, seen from {}, {} chunks in {} ms, {} at once; {}", place.describe(),
                place.shapes.isEmpty() ? "above" : place.shapes.getFirst().view(), place.chunks().size(),
                spent[0] / 1_000_000, spent[1] / 1_000_000, OwnFalls.changed(level, place)));
        return timed;
    }

    /** Whether what belongs in a chunk may still be made. */
    static boolean waiting(ChunkAccess chunk) {
        return PENDING.get(chunk) != null;
    }

    /** What became of one of the mod's own places, as far as the land around its middle is loaded. */
    static String state(ServerLevel level, OwnFalls.Place place) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(place.middleX() >> 4, place.middleZ() >> 4);
        if (chunk == null) return "not loaded";
        int[] middle = OwnFalls.middle(chunk, place);
        if (level.getChunkSource().getChunkNow(middle[0] >> 4, middle[1] >> 4) == null) return "made";
        return OwnFalls.stands(level, new BlockPos(middle[0], 0, middle[1]), place.name()) ? "made"
                : PENDING.get(chunk) != null ? "still to be made" : "left out";
    }

    /** Where one of the mod's own places really is, as far as that is known. */
    static int[] middle(ServerLevel level, OwnFalls.Place place) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(place.middleX() >> 4, place.middleZ() >> 4);
        return chunk == null ? new int[]{place.middleX(), place.middleZ()} : OwnFalls.middle(chunk, place);
    }

    private static boolean apart(ServerLevel level, java.util.Collection<Long> chunks) {
        for (long key : chunks) {
            LevelChunk chunk = chunk(level, key);
            if (chunk == null || FALLS.get(chunk) != null) return false;
        }
        return true;
    }

    private static void make(ServerLevel level, Fall fall) {
        long start = System.nanoTime();
        List<WatercourseShape> shapes = List.of(fall.shape);
        // Everything is cleared before anything is carved, so no chunk meets the old water of the next.
        fall.plans.forEach((key, plan) -> plan.clear(level, chunk(level, key), shapes));
        fall.plans.forEach((key, plan) -> {
            LevelChunk chunk = chunk(level, key);
            plan.carve(level, chunk, shapes);
            FALLS.set(chunk, true);
        });
        fall.plans.forEach((key, plan) -> snow(level, key, plan));
        Currents.ask(level, fall.current);
        if (LOG_PLACEMENTS) {
            WatercourseFeature.remember(level, fall.shape);
            LOGGER.info("Made a fall seen from {}: {}, {} chunks in {} ms", fall.shape.view(), fall.shape.describe(),
                    fall.plans.size(), (System.nanoTime() - start) / 1_000_000);
        }
    }

    /** Lays snow on the new banks where the land lies under it; that of the rest was laid when it was generated. */
    private static void snow(ServerLevel level, long key, WatercourseFeature.Plan plan) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                if (plan.field()[dx + 1][dz + 1].kind() != WatercourseFeature.Kind.BANK) continue;
                int x = ChunkPos.getX(key) * 16 + dx;
                int z = ChunkPos.getZ(key) * 16 + dz;
                pos.set(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z), z);
                if (!level.getBiome(pos).value().shouldSnow(level, pos)) continue;
                level.setBlock(pos, Blocks.SNOW.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                BlockState under = level.getBlockState(pos.move(0, -1, 0));
                if (under.hasProperty(BlockStateProperties.SNOWY)) {
                    level.setBlock(pos, under.setValue(BlockStateProperties.SNOWY, true), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            }
        }
    }

    /** Makes the falls of every loaded square around a place at once, for the debug command. */
    static List<String> reworkNow(ServerLevel level, int x, int z, int radius) {
        List<String> notes = new ArrayList<>();
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        UndergroundPlanner caverns = UndergroundPlanner.of(level);
        for (int cx = Math.floorDiv(x - radius, CELL); cx <= Math.floorDiv(x + radius, CELL); cx++) {
            for (int cz = Math.floorDiv(z - radius, CELL); cz <= Math.floorDiv(z + radius, CELL); cz++) {
                Square square = new Square(cx, cz);
                long searched = System.nanoTime();
                square.places = CompletableFuture.completedFuture(planner.shared() ? OwnFalls.find(planner.era(), cx * CELL, cz * CELL, CELL) : List.of());
                square.takeIn(square.places.join());
                notes.add(String.format(java.util.Locale.ROOT, "Square %d %d: %d places of its own found in %d ms", cx * CELL, cz * CELL,
                        square.places.join().size(), (System.nanoTime() - searched) / 1_000_000));
                if (!complete(level, square)) {
                    notes.add("Not loaded: " + cx * CELL + " " + cz * CELL);
                    continue;
                }
                long start = System.nanoTime();
                readOn(level, square, square.chunks());
                long read = System.nanoTime();
                Work work = work(planner.era(), planner, caverns, WeepingWalls.of(level), square, notes);
                List<Fall> falls = work.falls;
                long shaped = System.nanoTime();
                for (OwnFalls.Place place : work.places) {
                    if (OwnFalls.opens(level, place)) steps(level, place).forEach(Runnable::run);
                    else notes.add(place.describe() + " - left out: no hall under it");
                }
                for (Fall fall : falls) {
                    if (!apart(level, fall.plans.keySet())) {
                        notes.add("Too close to another: " + fall.shape.course.source());
                        continue;
                    }
                    make(level, fall);
                    if (!LOG_PLACEMENTS) WatercourseFeature.remember(level, fall.shape);
                }
                if (work.brook != null) steps(level, work.brook).forEach(Runnable::run);
                notes.add(String.format(java.util.Locale.ROOT, "Square %d %d: %d falls, read %d ms, planned %d ms, made %d ms",
                        cx * CELL, cz * CELL, falls.size(), (read - start) / 1_000_000, (shaped - read) / 1_000_000,
                        (System.nanoTime() - shaped) / 1_000_000));
            }
        }
        return notes;
    }

    private static LevelChunk chunk(ServerLevel level, long key) {
        return level.getChunkSource().getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key));
    }
}
