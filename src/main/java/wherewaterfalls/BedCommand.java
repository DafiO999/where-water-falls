package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Development command {@code /wwf beds [regions]}: how even the beds of the courses around are. It reads the plans, not
 * the land, one stretch of level water at a time. {@code /wwf beds land <radius>} reads the land itself, and so compares
 * these beds with those of the game's own rivers.
 */
final class BedCommand {
    /** The smallest stretch that counts, in columns. */
    private static final int LEAST = 60;
    private static final int TILE = 48;
    /** How many of the flattest stretches are listed. */
    private static final int LISTED = 12;
    /** Open columns from which one depth all over is a tray. */
    private static final int TRAY = 40;

    private BedCommand() {}

    /**
     * Water of one level that hangs together.
     *
     * @param source whether most of it is likely the water a course starts from, or that of a great fall
     * @param depths how many depths cover at least a fiftieth of it
     * @param flat   the largest area of one single depth
     * @param even   columns in the middle of five by five with the same depth
     * @param open   columns in the middle of five by five of water
     * @param lie    how the bed goes up and down
     */
    private record Stretch(WatercourseTheme theme, boolean source, boolean river, int x, int y, int z, int area, int depths, int deepest,
                           int flat, int even, int open, Lie lie) {
        String kind() {
            return source ? "source" : river ? "river" : "brook";
        }

        double share() {
            return (double) flat / area;
        }

        /** Broad water with next to no other depth than one. */
        boolean tray() {
            return open >= TRAY && flat >= 0.85 * area;
        }
    }

    /**
     * How much a bed goes up and down.
     *
     * @param pairs   neighbouring columns of the same water
     * @param steps   those of them that differ in depth
     * @param inner   columns with water on all four sides
     * @param singles those of them that stand above all four, or lie below them
     * @param ridges  those of them that stand above both neighbours in one direction, or lie below them
     * @param patches the sizes of the areas of one depth
     * @param deep    how many columns are so deep, by how far they lie from the shore
     */
    private record Lie(int pairs, int steps, int inner, int singles, int ridges, int[] patches, int[][] deep) {
        /** Distances from the shore that are told apart. */
        static final int FAR = 13;

        static String of(List<Lie> all) {
            int[] sizes = all.stream().flatMapToInt(lie -> java.util.Arrays.stream(lie.patches)).sorted().toArray();
            long area = java.util.Arrays.stream(sizes).asLongStream().sum();
            long small = java.util.Arrays.stream(sizes).filter(size -> size <= 3).count();
            long seen = 0;
            int half = 0;
            for (int i = 0; i < sizes.length && 2 * seen < area; i++) {
                half = sizes[i];
                seen += half;
            }
            StringBuilder deep = new StringBuilder();
            for (int far = 1; far < FAR; far++) {
                long[] depths = new long[64];
                for (Lie lie : all) {
                    for (int i = 0; i < 64; i++) depths[i] += lie.deep[far][i];
                }
                long columns = java.util.Arrays.stream(depths).sum();
                if (columns == 0) continue;
                int middle = 0;
                for (long below = depths[0]; 2 * below < columns; below += depths[middle]) middle++;
                deep.append(' ').append(middle);
            }
            return String.format(Locale.ROOT, "steps %.1f%%, singles %.1f, ridges %.1f and patches to 3 %.1f per 1000, "
                            + "half lies in patches from %d, median depth from the shore in%s",
                    100.0 * all.stream().mapToLong(Lie::steps).sum() / Math.max(1, all.stream().mapToLong(Lie::pairs).sum()),
                    1000.0 * all.stream().mapToLong(Lie::singles).sum() / Math.max(1, all.stream().mapToLong(Lie::inner).sum()),
                    1000.0 * all.stream().mapToLong(Lie::ridges).sum() / Math.max(1, all.stream().mapToLong(Lie::inner).sum()),
                    1000.0 * small / Math.max(1, area), half, deep);
        }
    }

    static void register() {
        WaterfallPlatform.registerCommands(dispatcher -> dispatcher.register(Commands.literal("wwf")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("beds")
                        .executes(context -> start(context.getSource(), lines -> survey(context.getSource(), 0, lines)))
                        .then(Commands.literal("under").then(Commands.argument("radius", IntegerArgumentType.integer(1, 128))
                                .executes(context -> under(context.getSource(),
                                        IntegerArgumentType.getInteger(context, "radius")))))
                        .then(Commands.literal("land").then(Commands.argument("radius", IntegerArgumentType.integer(1, 400))
                                .executes(context -> land(context.getSource(),
                                        IntegerArgumentType.getInteger(context, "radius")))))
                        .then(Commands.literal("map").then(Commands.argument("radius", IntegerArgumentType.integer(1, 60))
                                .executes(context -> map(context.getSource(),
                                        IntegerArgumentType.getInteger(context, "radius")))))
                        .then(Commands.literal("own").then(Commands.argument("radius", IntegerArgumentType.integer(TILE, 4000))
                                .executes(context -> {
                                    int radius = IntegerArgumentType.getInteger(context, "radius");
                                    return start(context.getSource(), lines -> own(context.getSource(), radius, lines));
                                })))
                        .then(Commands.argument("regions", IntegerArgumentType.integer(0, 8))
                                .executes(context -> {
                                    int regions = IntegerArgumentType.getInteger(context, "regions");
                                    return start(context.getSource(), lines -> survey(context.getSource(), regions, lines));
                                })))));
    }

    /** {@code /wwf beds under <radius>}: how much of the beds in the land around lies over caves and other hollows. */
    private static int under(CommandSourceStack source, int radius) {
        var level = source.getLevel();
        int x0 = (int) Math.floor(source.getPosition().x) - radius;
        int z0 = (int) Math.floor(source.getPosition().z) - radius;
        var planner = WatercoursePlanner.of(level);
        var shapes = planner.shapesTouching(x0, z0, x0 + 2 * radius, z0 + 2 * radius);
        var columns = WatercourseFeature.columns(shapes, planner.terrain(), x0, z0, 2 * radius, 2 * radius);
        int beds = 0;
        int open = 0;
        int thin = 0;
        int shelves = 0;
        List<String> places = new ArrayList<>();
        var pos = new net.minecraft.core.BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 2 * radius; dx++) {
            for (int dz = 0; dz < 2 * radius; dz++) {
                var column = columns[dx + 1][dz + 1];
                if (column.kind() != WatercourseFeature.Kind.WATER || column.recessed() || column.shaft()) continue;
                beds++;
                int bed = column.bed();
                pos.set(x0 + dx, bed, z0 + dz);
                if (!WatercourseFeature.holds(level.getBlockState(pos))) {
                    open++;
                    if (places.size() < 6) places.add("no bed at " + pos.toShortString() + ": " + level.getBlockState(pos));
                }
                if (WatercourseFeature.holds(level.getBlockState(pos.setY(bed - 1)))) continue;
                thin++;
                boolean ground = false;
                for (int y = bed - 2; y > bed - 6; y--) ground |= WatercourseFeature.holds(level.getBlockState(pos.setY(y)));
                if (!ground) continue;
                shelves++;
                if (places.size() < 6) places.add("shelf over " + pos.setY(bed - 1).toShortString() + ": " + level.getBlockState(pos));
            }
        }
        String text = String.format(Locale.ROOT, "beds under: %d columns, %d without a bed, %d one block thick, %d of them with ground close below",
                beds, open, thin, shelves);
        source.sendSuccess(() -> ChatPlaces.of(source, text), false);
        places.forEach(place -> source.sendSuccess(() -> ChatPlaces.of(source, place), false));
        return thin;
    }

    /**
     * {@code /wwf beds land <radius>}: the beds of the water that lies open in the loaded land around, that of courses
     * and the game's own, apart from seas.
     */
    private static int land(CommandSourceStack source, int radius) {
        var level = source.getLevel();
        int x0 = (int) Math.floor(source.getPosition().x) - radius;
        int z0 = (int) Math.floor(source.getPosition().z) - radius;
        var planner = WatercoursePlanner.of(level);
        var shapes = planner.shapesTouching(x0, z0, x0 + 2 * radius, z0 + 2 * radius);
        var columns = WatercourseFeature.columns(shapes, planner.terrain(), x0, z0, 2 * radius, 2 * radius);
        Map<String, Long2IntOpenHashMap> waters = new java.util.LinkedHashMap<>();
        for (String name : new String[]{"courses", "own rivers", "other own water"}) {
            var water = new Long2IntOpenHashMap();
            water.defaultReturnValue(Integer.MIN_VALUE);
            waters.put(name, water);
        }
        var pos = new net.minecraft.core.BlockPos.MutableBlockPos();
        for (int dx = 0; dx < 2 * radius; dx++) {
            for (int dz = 0; dz < 2 * radius; dz++) {
                int x = x0 + dx;
                int z = z0 + dz;
                if (!level.hasChunk(x >> 4, z >> 4)) continue;
                int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z);
                // Lily pads lie on the water, and falls run down into it.
                for (int down = 0; down < 2 && level.getFluidState(pos.set(x, y, z)).isEmpty(); down++) y--;
                if (!level.getFluidState(pos.set(x, y, z)).is(net.minecraft.tags.FluidTags.WATER)
                        || !level.getFluidState(pos).isSource()) continue;
                int depth = 0;
                while (depth < 63 && level.getFluidState(pos.set(x, y - depth, z)).is(net.minecraft.tags.FluidTags.WATER)) depth++;
                var kind = columns[dx + 1][dz + 1].kind();
                var biome = level.getBiome(pos.set(x, y, z));
                String name = kind == WatercourseFeature.Kind.WATER ? "courses"
                        : biome.is(net.minecraft.tags.BiomeTags.IS_RIVER) ? "own rivers"
                        : biome.is(net.minecraft.tags.BiomeTags.IS_OCEAN) ? null : "other own water";
                if (name != null) waters.get(name).put(WatercourseTerrain.key(x, z), y * 64 + depth);
            }
        }
        waters.forEach((name, water) -> {
            List<Stretch> found = stretches(water, key -> null, key -> false, false);
            if (!found.isEmpty()) source.sendSuccess(() -> ChatPlaces.of(source, "land " + line(name, found)), false);
        });
        source.sendSuccess(() -> Component.literal("beds land done"), false);
        return 1;
    }

    /** {@code /wwf beds map <radius>}: the planned depths around, a line for each block to the south. */
    private static int map(CommandSourceStack source, int radius) {
        var planner = WatercoursePlanner.of(source.getLevel());
        int x0 = (int) Math.floor(source.getPosition().x) - radius;
        int z0 = (int) Math.floor(source.getPosition().z) - radius;
        var columns = WatercourseFeature.columns(planner.shapesTouching(x0, z0, x0 + 2 * radius, z0 + 2 * radius), planner.terrain(),
                x0, z0, 2 * radius, 2 * radius);
        for (int dz = 0; dz < 2 * radius; dz++) {
            StringBuilder line = new StringBuilder("map ");
            for (int dx = 0; dx < 2 * radius; dx++) {
                var column = columns[dx + 1][dz + 1];
                line.append(column.kind() != WatercourseFeature.Kind.WATER ? '.'
                        : Character.forDigit(Math.min(35, column.level() - column.bed()), 36));
            }
            source.sendSuccess(() -> ChatPlaces.of(source, line.toString()), false);
        }
        return 1;
    }

    /** The deepest an own river counts as one; below that a drowned cave opens in its bed, which is left out. */
    private static final int RIVER_DEPTH = 14;
    private static final int LEFT_OUT = 63;

    /** {@code /wwf beds own <radius>}: the beds of the game's own rivers around, read from the terrain noise. */
    private static void own(CommandSourceStack source, int radius, List<String> lines) {
        var world = WatercourseTerrain.World.of(source.getLevel());
        int x0 = (int) Math.floor(source.getPosition().x) - radius;
        int z0 = (int) Math.floor(source.getPosition().z) - radius;
        int tiles = 2 * radius / TILE;
        var water = new Long2IntOpenHashMap();
        water.defaultReturnValue(Integer.MIN_VALUE);
        java.util.stream.IntStream.range(0, tiles * tiles).parallel().mapToObj(tile -> {
            var terrain = new WatercourseTerrain(world);
            var found = new Long2IntOpenHashMap();
            for (int dx = 0; dx < TILE; dx++) {
                for (int dz = 0; dz < TILE; dz++) {
                    int x = x0 + tile % tiles * TILE + dx;
                    int z = z0 + tile / tiles * TILE + dz;
                    if (!terrain.biome(x, world.seaLevel() - 1, z).is(net.minecraft.tags.BiomeTags.IS_RIVER)) continue;
                    int depth = terrain.surface(x, z) - terrain.floor(x, z);
                    if (depth > 0) found.put(WatercourseTerrain.key(x, z), terrain.surface(x, z) * 64 + (depth > RIVER_DEPTH ? LEFT_OUT : depth));
                }
            }
            return found;
        }).toList().forEach(water::putAll);
        List<Stretch> found = stretches(water, key -> null, key -> false, false);
        if (!found.isEmpty()) lines.add(line("own rivers", found));
        found.stream().sorted(Comparator.comparingInt(stretch -> -stretch.area)).limit(LISTED).forEach(stretch -> lines.add(
                String.format(Locale.ROOT, "own river %d %d %d: %d columns to %d deep", stretch.x, stretch.y, stretch.z, stretch.area, stretch.deepest)));
        lines.add("beds own done");
    }

    /** Works beside the server, which would take a tick this long for a crash. */
    private static int start(CommandSourceStack source, java.util.function.Consumer<List<String>> survey) {
        Thread.ofPlatform().daemon().name("wwf beds").start(() -> {
            List<String> lines = new ArrayList<>();
            try {
                survey.accept(lines);
            } catch (RuntimeException failure) {
                lines.add("beds failed: " + failure);
            }
            source.getServer().execute(() -> lines.forEach(line -> source.sendSuccess(() -> ChatPlaces.of(source, line), false)));
        });
        return 1;
    }

    private static void survey(CommandSourceStack source, int rings, List<String> lines) {
        long start = System.nanoTime();
        var planner = WatercoursePlanner.of(source.getLevel());
        var center = WatercoursePlanner.regionAt((int) Math.floor(source.getPosition().x), (int) Math.floor(source.getPosition().z));
        List<Watercourse.Cell> cells = new ArrayList<>();
        int brooks = WatercoursePlanner.REGION / WatercoursePlanner.CELL;
        for (int rx = center.x() - rings; rx <= center.x() + rings; rx++) {
            for (int rz = center.z() - rings; rz <= center.z() + rings; rz++) {
                cells.add(new Watercourse.Cell(rx, rz, true));
                for (int i = 0; i < brooks * brooks; i++) {
                    cells.add(new Watercourse.Cell(rx * brooks + i % brooks, rz * brooks + i / brooks));
                }
            }
        }
        List<Stretch> all = cells.parallelStream().map(planner::shape).flatMap(Optional::stream)
                .flatMap(shape -> stretches(shape, planner.terrain()).stream()).toList();
        Map<WatercourseTheme, List<Stretch>> themes = new EnumMap<>(WatercourseTheme.class);
        for (Stretch stretch : all) themes.computeIfAbsent(stretch.theme, key -> new ArrayList<>()).add(stretch);
        themes.forEach((theme, found) -> {
            for (String kind : new String[]{"river", "brook", "source"}) {
                List<Stretch> some = found.stream().filter(stretch -> stretch.kind().equals(kind)).toList();
                if (!some.isEmpty()) lines.add(line(theme.name().toLowerCase(Locale.ROOT) + ' ' + kind + 's', some));
            }
        });
        if (!all.isEmpty()) lines.add(line("all", all));
        all.stream().sorted(Comparator.comparingInt((Stretch stretch) -> -stretch.even)).limit(LISTED).forEach(stretch -> lines.add(
                String.format(Locale.ROOT, "flat %s %s %d %d %d: %d columns, %d depths to %d, one depth over %d, even %d of %d",
                        stretch.theme.name().toLowerCase(Locale.ROOT), stretch.kind(), stretch.x, stretch.y,
                        stretch.z, stretch.area, stretch.depths, stretch.deepest, stretch.flat, stretch.even, stretch.open)));
        all.stream().sorted(Comparator.comparingInt((Stretch stretch) -> -stretch.lie.singles)).limit(LISTED).forEach(stretch -> lines.add(
                String.format(Locale.ROOT, "bumpy %s %s %d %d %d: %d columns, %d singles", stretch.theme.name().toLowerCase(Locale.ROOT),
                        stretch.kind(), stretch.x, stretch.y, stretch.z, stretch.area, stretch.lie.singles)));
        lines.add("beds done: " + cells.size() + " cells, " + (System.nanoTime() - start) / 1_000_000 + " ms");
    }

    private static String line(String name, List<Stretch> some) {
        long area = some.stream().mapToLong(Stretch::area).sum();
        long open = some.stream().mapToLong(Stretch::open).sum();
        double[] shares = some.stream().mapToDouble(Stretch::share).sorted().toArray();
        return String.format(Locale.ROOT, "%s: %d stretches, %d columns, %.1f depths, deepest %d, 1-2 depths %d%%, one depth covers "
                        + "median %.0f%% and most %d, even %.1f%% of open, %d of %d broad ones trays; %s", name, some.size(), area,
                some.stream().mapToInt(Stretch::depths).average().orElse(0), some.stream().mapToInt(Stretch::deepest).max().orElse(0),
                100 * some.stream().filter(stretch -> stretch.depths <= 2).count() / some.size(), 100 * shares[shares.length / 2],
                some.stream().mapToInt(Stretch::flat).max().orElse(0),
                100.0 * some.stream().mapToLong(Stretch::even).sum() / Math.max(1, open),
                some.stream().filter(Stretch::tray).count(), some.stream().filter(stretch -> stretch.open >= TRAY).count(),
                Lie.of(some.stream().map(Stretch::lie).toList()));
    }

    private static List<Stretch> stretches(WatercourseShape shape, WatercourseTerrain terrain) {
        // Water level and depth of each column, packed.
        Long2IntOpenHashMap water = new Long2IntOpenHashMap();
        water.defaultReturnValue(Integer.MIN_VALUE);
        Map<Long, WatercourseTheme> themes = new java.util.HashMap<>();
        for (int x0 = shape.minX; x0 <= shape.maxX; x0 += TILE) {
            for (int z0 = shape.minZ; z0 <= shape.maxZ; z0 += TILE) {
                if (!shape.intersects(x0, z0, x0 + TILE - 1, z0 + TILE - 1)) continue;
                var columns = WatercourseFeature.columns(List.of(shape), terrain, x0, z0, TILE, TILE);
                for (int dx = 0; dx < TILE; dx++) {
                    for (int dz = 0; dz < TILE; dz++) {
                        var column = columns[dx + 1][dz + 1];
                        if (column.kind() != WatercourseFeature.Kind.WATER || column.shaft()) continue;
                        long key = WatercourseTerrain.key(x0 + dx, z0 + dz);
                        water.put(key, column.level() * 64 + Math.min(63, column.level() - column.bed()));
                        themes.put(key, column.theme());
                    }
                }
            }
        }
        return stretches(water, themes::get, key -> {
            var probe = shape.nearest(x(key), z(key));
            return probe != null && probe.source();
        }, shape.river);
    }

    private static List<Stretch> stretches(Long2IntOpenHashMap water, java.util.function.LongFunction<WatercourseTheme> theme,
                                           java.util.function.LongPredicate source, boolean river) {
        List<Stretch> found = new ArrayList<>();
        LongOpenHashSet seen = new LongOpenHashSet();
        LongOpenHashSet counted = new LongOpenHashSet();
        for (long first : water.keySet().toLongArray()) {
            LongArrayList stretch = spread(water, seen, first, 64);
            if (stretch.size() < LEAST) continue;
            int[] depths = new int[64];
            int flat = 0;
            int even = 0;
            int open = 0;
            var patches = new it.unimi.dsi.fastutil.ints.IntArrayList();
            for (long key : stretch) {
                depths[water.get(key) & 63]++;
                int patch = spread(water, counted, key, 1).size();
                if (patch > 0 && (water.get(key) & 63) != LEFT_OUT) patches.add(patch);
                flat = Math.max(flat, patch);
                int same = around(water, key);
                if (same > 0) open++;
                if (same > 1) even++;
            }
            int kinds = 0;
            int deepest = 0;
            for (int depth = 1; depth < 64; depth++) {
                if (depths[depth] == 0) continue;
                deepest = depth;
                if (depths[depth] * 50 >= stretch.size()) kinds++;
            }
            long middle = stretch.getLong(stretch.size() / 2);
            found.add(new Stretch(theme.apply(middle), source.test(middle), river, x(middle), Math.floorDiv(water.get(middle), 64), z(middle),
                    stretch.size(), kinds, deepest, flat, even, open, lie(water, stretch, patches.toIntArray())));
        }
        return found;
    }

    private static Lie lie(Long2IntOpenHashMap water, LongArrayList stretch, int[] patches) {
        int[][] sides = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}};
        int pairs = 0;
        int steps = 0;
        int inner = 0;
        int singles = 0;
        int ridges = 0;
        var far = new Long2IntOpenHashMap();
        LongArrayList edge = new LongArrayList();
        for (long key : stretch) {
            int own = water.get(key);
            boolean out = (own & 63) == LEFT_OUT;
            int wet = 0;
            int over = 0;
            int under = 0;
            int[] lies = new int[4];
            for (int side = 0; side < 4; side++) {
                int beside = water.get(WatercourseTerrain.key(x(key) + sides[side][0], z(key) + sides[side][1]));
                if (beside == Integer.MIN_VALUE || Math.floorDiv(beside, 64) != Math.floorDiv(own, 64)) continue;
                wet++;
                lies[side] = Integer.compare(beside, own);
                if (beside > own) over++;
                if (beside < own) under++;
                if ((beside & 63) == LEFT_OUT) out = true;
                if (side > 1 || out) continue;
                pairs++;
                if (beside != own) steps++;
            }
            if (wet < 4) {
                far.put(key, 1);
                edge.add(key);
                continue;
            }
            if (out) continue;
            inner++;
            if (over == 4 || under == 4) singles++;
            if (lies[0] * lies[2] > 0 || lies[1] * lies[3] > 0) ridges++;
        }
        int[][] deep = new int[Lie.FAR][64];
        for (int at = 0; at < edge.size(); at++) {
            long key = edge.getLong(at);
            int off = far.get(key);
            if ((water.get(key) & 63) != LEFT_OUT) deep[Math.min(off, Lie.FAR - 1)][water.get(key) & 63]++;
            for (int[] side : sides) {
                long next = WatercourseTerrain.key(x(key) + side[0], z(key) + side[1]);
                int beside = water.get(next);
                if (beside == Integer.MIN_VALUE || Math.floorDiv(beside, 64) != Math.floorDiv(water.get(key), 64) || far.containsKey(next)) continue;
                far.put(next, off + 1);
                edge.add(next);
            }
        }
        return new Lie(pairs, steps, inner, singles, ridges, patches, deep);
    }

    /** The columns that hang together with one whose value is the same once divided by {@code grain}. */
    private static LongArrayList spread(Long2IntOpenHashMap water, LongOpenHashSet seen, long first, int grain) {
        LongArrayList found = new LongArrayList();
        if (!seen.add(first)) return found;
        found.add(first);
        int value = Math.floorDiv(water.get(first), grain);
        for (int at = 0; at < found.size(); at++) {
            int x = x(found.getLong(at));
            int z = z(found.getLong(at));
            for (int[] side : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                long key = WatercourseTerrain.key(x + side[0], z + side[1]);
                int beside = water.get(key);
                if (beside != Integer.MIN_VALUE && Math.floorDiv(beside, grain) == value && seen.add(key)) found.add(key);
            }
        }
        return found;
    }

    /** 0 where five by five columns aren't all one water, 2 where they are as deep as each other, and otherwise 1. */
    private static int around(Long2IntOpenHashMap water, long key) {
        int own = water.get(key);
        boolean same = true;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int beside = water.get(WatercourseTerrain.key(x(key) + dx, z(key) + dz));
                if (beside == Integer.MIN_VALUE || Math.floorDiv(beside, 64) != Math.floorDiv(own, 64)) return 0;
                same &= beside == own;
            }
        }
        return same ? 2 : 1;
    }

    private static int x(long key) {
        return (int) (key >> 32);
    }

    private static int z(long key) {
        return (int) key;
    }
}
