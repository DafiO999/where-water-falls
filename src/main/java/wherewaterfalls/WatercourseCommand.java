package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Util;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.Watercourse.Segment;
import wherewaterfalls.Watercourse.SegmentType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Development command {@code /wwf} for inspecting watercourse plans in game: list and locate them, trace them with
 * particles or concrete markers, and check that planning gives the same courses whatever order cells are planned in.
 */
final class WatercourseCommand {
    private static final int SHOW_INTERVAL = 5;
    private static final int SHOW_RADIUS = 256;
    private static final int MARK_RADIUS = 160;
    private static final int LOCATE_RINGS = 8;
    private static final int SOURCE_COLOR = 0xFFFFFF;
    private static final int OUTLET_COLOR = 0x40FF40;
    private static final Map<ServerLevel, List<Trace>> TRACES = new ConcurrentHashMap<>();

    private WatercourseCommand() {}

    private record Point(double x, double y, double z, int color) {}

    private record Trace(List<Point> points, long until) {}

    static void register() {
        WaterfallPlatform.registerCommands(dispatcher -> dispatcher.register(Commands.literal("wwf")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("plans")
                        .executes(context -> plans(context.getSource(), SHOW_RADIUS))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 1024))
                                .executes(context -> plans(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("locate").executes(context -> locate(context.getSource())))
                .then(SinkCommand.command())
                .then(SettingsCommand.command())
                .then(Commands.literal("rivers")
                        .executes(context -> rivers(context.getSource(), 1))
                        .then(Commands.argument("regions", IntegerArgumentType.integer(0, 4))
                                .executes(context -> rivers(context.getSource(), integer(context, "regions")))))
                .then(find())
                .then(Commands.literal("horseshoes")
                        .executes(context -> horseshoes(context.getSource(), 2048))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                                .executes(context -> horseshoes(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("tiered")
                        .executes(context -> tiered(context.getSource(), 2048))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(64, 16384))
                                .executes(context -> tiered(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("cliffs")
                        .executes(context -> cliffs(context.getSource(), 2048))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                                .executes(context -> cliffs(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("twins")
                        .executes(context -> twins(context.getSource(), 2048))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                                .executes(context -> twins(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("links")
                        .executes(context -> links(context.getSource(), 1024))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 4096))
                                .executes(context -> links(context.getSource(), integer(context, "radius")))
                                .then(Commands.literal("why").executes(context -> {
                                    var at = context.getSource().getPosition();
                                    var found = WatercoursePlanner.refusals(context.getSource().getLevel(), (int) Math.floor(at.x), (int) Math.floor(at.z),
                                            integer(context, "radius"));
                                    for (String line : found) reply(context.getSource(), line);
                                    return found.size();
                                }))))
                .then(Commands.literal("slides")
                        .executes(context -> slides(context.getSource(), 1024))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                                .executes(context -> slides(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("punchbowls")
                        .executes(context -> punchbowls(context.getSource(), 1024))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                                .executes(context -> punchbowls(context.getSource(), integer(context, "radius")))))
                .then(LongRivers.command())
                .then(RingFalls.command())
                .then(RockArcs.command())
                .then(Commands.literal("spirals")
                        .executes(context -> spirals(context.getSource(), 2048))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                                .executes(context -> spirals(context.getSource(), integer(context, "radius")))))
                .then(SeaCommand.command())
                .then(Commands.literal("colossal")
                        .executes(context -> colossal(context.getSource(), 4096))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 32768))
                                .executes(context -> colossal(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("spots")
                        .executes(context -> spots(context.getSource(), 4096))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(1024, 16384))
                                .executes(context -> spots(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("circles")
                        .executes(context -> circles(context.getSource(), 2048))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                                .executes(context -> circles(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("keyholes")
                        .executes(context -> keyholes(context.getSource(), 1024))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 16384))
                                .executes(context -> keyholes(context.getSource(), integer(context, "radius")))))
                .then(LostRivers.command())
                .then(RiverForks.command())
                .then(WeepingCommand.command())
                .then(CoralCommand.command())
                .then(FrozenCommand.command())
                .then(VolcanoCommand.command())
                .then(SulfurSpringCommand.command())
                .then(WetlandCommand.command())
                .then(PaleCommand.command())
                .then(DryCommand.command())
                .then(MushroomCommand.command())
                .then(SourceReport.command())
                .then(FallenTrees.command())
                .then(TreasureCommand.command())
                .then(Commands.literal("blocks").executes(context -> {
                    var src = context.getSource();
                    BlockPos at = BlockPos.containing(src.getPosition());
                    StringBuilder text = new StringBuilder(at.getX() + " " + at.getZ() + ":");
                    for (int dy = 3; dy >= -4; dy--) {
                        BlockState state = src.getLevel().getBlockState(at.above(dy));
                        text.append(' ').append(at.getY() + dy).append('=').append(state.toString()
                                .replace("Block{minecraft:", "").replace("}", ""));
                    }
                    reply(src, text.toString());
                    return 1;
                }))
                .then(Commands.literal("cave").executes(context -> {
                    var src = context.getSource();
                    int x = (int) Math.floor(src.getPosition().x);
                    int z = (int) Math.floor(src.getPosition().z);
                    var terrain = WatercoursePlanner.of(src.getLevel()).terrain();
                    int floor = terrain.floor(x, z);
                    reply(src, "floor " + floor + ", cave " + terrain.cavern(x, z, floor));
                    reply(src, terrain.describeColumn(x, z, floor + 2, floor - 70));
                    return 1;
                }))
                .then(Commands.literal("show")
                        .executes(context -> show(context.getSource(), 60))
                        .then(Commands.argument("seconds", IntegerArgumentType.integer(1, 600))
                                .executes(context -> show(context.getSource(), integer(context, "seconds")))))
                .then(Commands.literal("mark").executes(context -> mark(context.getSource())))
                .then(Commands.literal("cost").executes(context -> cost(context.getSource(), false))
                        .then(Commands.literal("reset").executes(context -> cost(context.getSource(), true))))
                .then(Commands.literal("steps").executes(context -> steps(context.getSource())))
                .then(Commands.literal("column").executes(context -> column(context.getSource())))
                .then(Commands.literal("repair").executes(context -> {
                    BlockPos at = BlockPos.containing(context.getSource().getPosition());
                    int restored = WatercourseFeature.restore(context.getSource().getLevel(),
                            context.getSource().getLevel().getChunkAt(at));
                    reply(context.getSource(), "Put back " + restored + " blocks in this chunk");
                    return restored;
                }))
                .then(Commands.literal("themes")
                        .executes(context -> themes(context.getSource(), SHOW_RADIUS))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 2048))
                                .executes(context -> themes(context.getSource(), integer(context, "radius")))))
                .then(theme())
                .then(HotSpringCommand.command())
                .then(CherryCommand.command())
                .then(Commands.literal("styles")
                        .executes(context -> styles(context.getSource(), 512))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 2048))
                                .executes(context -> styles(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("own").executes(context -> own(context.getSource(), 1024))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(128, 8192))
                                .executes(context -> own(context.getSource(), integer(context, "radius")))))
                .then(camp())
                .then(Commands.literal("landings").then(Commands.argument("radius", IntegerArgumentType.integer(1, 300))
                        .executes(context -> landings(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("landmarks").executes(context -> landmarks(context.getSource(), 1024))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(64, 8192))
                                .executes(context -> landmarks(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("rework")
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 256))
                                .executes(context -> rework(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("audit")
                        .executes(context -> audit(context.getSource(), 96))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 400))
                                .executes(context -> audit(context.getSource(), integer(context, "radius")))))
                .then(WatercourseFaults.command())
                .then(WatercourseStrays.command())
                .then(WatercourseCuts.command())
                .then(WatercourseGaps.command())
                .then(LipCommand.command())
                .then(Commands.literal("trees")
                        .executes(context -> trees(context.getSource(), 96))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 256))
                                .executes(context -> trees(context.getSource(), integer(context, "radius")))))
                .then(Commands.literal("check")
                        .executes(context -> check(context.getSource(), 2))
                        .then(Commands.argument("cells", IntegerArgumentType.integer(0, 4))
                                .executes(context -> check(context.getSource(), integer(context, "cells")))))));
        WaterfallPlatform.afterLevelTick(WatercourseCommand::tick);
    }

    private static int integer(CommandContext<CommandSourceStack> context, String name) {
        return IntegerArgumentType.getInteger(context, name);
    }

    private static int plans(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        long start = System.nanoTime();
        List<Watercourse> courses = WatercoursePlanner.of(level).near(x, z, radius);
        long millis = (System.nanoTime() - start) / 1_000_000;
        reply(source, courses.size() + " watercourses within " + radius + " blocks (" + millis + " ms)");
        for (Watercourse course : courses) reply(source, describe(course, x, z));
        return courses.size();
    }

    private static final int FIND_RINGS = 8;

    /** Finds the falls of a kind that come into a block area. */
    private interface Finder<T> {
        List<T> in(WatercoursePlanner planner, int minX, int minZ, int maxX, int maxZ);
    }

    /** The falls of a kind within a square around the player, nearest first, each with places to see it from. */
    private static <T> int list(CommandSourceStack source, int radius, String what, Finder<T> finder, ToDoubleFunction<T> atX,
                                ToDoubleFunction<T> atZ, Function<T, String> describe, Function<T, List<String>> views) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        long start = System.nanoTime();
        List<T> found = finder.in(WatercoursePlanner.of(source.getLevel()), x - radius, z - radius, x + radius, z + radius).stream()
                .filter(one -> Math.abs(atX.applyAsDouble(one) - x) <= radius && Math.abs(atZ.applyAsDouble(one) - z) <= radius)
                .sorted(Comparator.comparingDouble(one -> Math.hypot(atX.applyAsDouble(one) - x, atZ.applyAsDouble(one) - z)))
                .toList();
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (T one : found) {
            reply(source, describe.apply(one));
            for (String view : views.apply(one)) reply(source, "  /tp @s " + view);
        }
        reply(source, found.size() + " " + what + " within " + radius + " blocks (" + millis + " ms)");
        return found.size();
    }

    /** The great horseshoe falls within a square around the player, nearest first, each with a place to see it from. */
    private static int horseshoes(CommandSourceStack source, int radius) {
        return list(source, radius, "great horseshoes", WatercoursePlanner::greatFalls, lake -> lake.site.x(), lake -> lake.site.z(), HorseshoeLakes.Lake::describe, lake -> List.of(lake.view()));
    }

    /** The cliff rivers within a square around the player, nearest first, each with a place to see it from. */
    private static int cliffs(CommandSourceStack source, int radius) {
        return list(source, radius, "cliff rivers", WatercoursePlanner::cliffs, cut -> cut.place.x(), cut -> cut.place.z(), CliffRivers.Cut::describe, cut -> List.of(cut.view()));
    }

    /** The twin falls within a square around the player, nearest first, each with a place to see both of them from. */
    private static int twins(CommandSourceStack source, int radius) {
        return list(source, radius, "twin falls", WatercoursePlanner::twins, pair -> pair.x, pair -> pair.z, TwinFalls.Pair::describe, pair -> List.of(pair.view()));
    }

    /** The slide falls within a square around the player, nearest first, each with a place to see it from. */
    private static int slides(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        List<Watercourse> courses = planner.near(x, z, radius);
        List<SlideFalls.Slide> found = courses.parallelStream()
                .flatMap(course -> planner.shape(course.cell()).stream())
                .filter(shape -> shape.slide != null)
                .map(shape -> shape.slide)
                .sorted(java.util.Comparator.comparingDouble(slide -> Math.hypot(slide.x() - x, slide.z() - z)))
                .toList();
        for (SlideFalls.Slide slide : found) {
            reply(source, slide.describe());
            reply(source, "  /tp @s " + slide.view(45));
        }
        reply(source, found.size() + " slides on " + courses.size() + " courses within " + radius + " blocks");
        return found.size();
    }

    /** The punchbowl falls around the player, nearest first, with a place to look into each. */
    private static int punchbowls(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        long start = System.nanoTime();
        List<Cell> cells = new ArrayList<>();
        Cell low = WatercoursePlanner.cellAt(x - radius, z - radius);
        Cell high = WatercoursePlanner.cellAt(x + radius, z + radius);
        for (int cx = low.x() - 1; cx <= high.x() + 1; cx++) for (int cz = low.z() - 1; cz <= high.z() + 1; cz++) cells.add(new Cell(cx, cz));
        record Found(WatercourseShape shape, WatercourseShape.Step step, double away) {}
        List<Found> found = cells.parallelStream().map(planner::shape).flatMap(Optional::stream).map(shape -> {
            WatercourseShape.Step step = shape.bowled;
            return step == null ? null : new Found(shape, step, Math.hypot(step.bowl().x() - x, step.bowl().z() - z));
        }).filter(one -> one != null && one.away() <= radius).sorted(java.util.Comparator.comparingDouble(Found::away)).toList();
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (Found one : found) {
            var bowl = one.step().bowl();
            reply(source, String.format(Locale.ROOT, "%s punchbowl at %.0f %d %.0f: %d down, %.0f by %.0f wide, notch %.1f, shore %.1f, hollow %.1f",
                    lower(one.shape().theme[one.step().index()]), bowl.middleX(), one.step().below(), bowl.middleZ(), one.step().drop(),
                    2 * bowl.radius() * bowl.along(), 2 * bowl.radius() * bowl.across(), 2 * bowl.notch(), bowl.shore(), bowl.hollow()));
            reply(source, "  /tp @s " + bowl.view(one.step().below()));
            reply(source, "  inside: /tp @s " + bowl.inside(one.step().below()));
        }
        reply(source, found.size() + " punchbowls within " + radius + " blocks (" + millis + " ms)");
        return found.size();
    }

    /** The tiered falls within a square around the player, nearest first, each with a place to see it from. */
    private static int tiered(CommandSourceStack source, int radius) {
        return list(source, radius, "tiered falls", WatercoursePlanner::tieredFalls, falls -> falls.site.x(), falls -> falls.site.z(), TieredFalls.Falls::describe, falls -> List.of(falls.view()));
    }

    /** The spiral falls within a square around the player, nearest first, each with places to see it from. */
    private static int spirals(CommandSourceStack source, int radius) {
        return list(source, radius, "spirals", WatercoursePlanner::spirals, spiral -> spiral.site.x(), spiral -> spiral.site.z(), SpiralFalls.Spiral::describe, SpiralFalls.Spiral::views);
    }

    /** How many big falls of each kind there are around the player, beside how many the land had room for. */
    private static int spots(CommandSourceStack source, int radius) {
        var planner = WatercoursePlanner.of(source.getLevel());
        int reach = Math.max(1, radius / FallSpots.SQUARE);
        int middleX = Math.floorDiv((int) Math.floor(source.getPosition().x), FallSpots.SQUARE);
        int middleZ = Math.floorDiv((int) Math.floor(source.getPosition().z), FallSpots.SQUARE);
        List<int[]> squares = new ArrayList<>();
        for (int x = middleX - reach; x < middleX + reach; x++) for (int z = middleZ - reach; z < middleZ + reach; z++) squares.add(new int[]{x, z});
        long start = System.nanoTime();
        List<FallSpots.Spot> found = squares.parallelStream().map(square -> planner.spot(square[0], square[1]))
                .filter(java.util.Objects::nonNull).map(FallSpots.Spot::of).toList();
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (FallSpots.Kind kind : FallSpots.Kind.values()) {
            long room = squares.parallelStream().filter(square -> planner.found(kind, square[0], square[1]) != null).count();
            reply(source, kind.name().toLowerCase(Locale.ROOT) + ": " + found.stream().filter(spot -> kind.of(spot.fall())).count()
                    + " of " + room + " squares with room");
        }
        double least = Double.MAX_VALUE;
        for (FallSpots.Spot a : found) for (FallSpots.Spot b : found) if (a != b) least = Math.min(least, a.apart(b));
        reply(source, found.size() + " big falls in " + squares.size() + " squares, the nearest two "
                + (least == Double.MAX_VALUE ? "-" : Math.round(least)) + " blocks apart (" + millis + " ms)");
        return found.size();
    }

    /** The colossal falls within a square around the player, nearest first, each with places to see it from. */
    private static int colossal(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        // Each square of the land is searched on its own, so several are at once.
        List<int[]> squares = new ArrayList<>();
        for (int a = Math.floorDiv(x - radius, ColossalFalls.SQUARE); a <= Math.floorDiv(x + radius, ColossalFalls.SQUARE); a++) {
            for (int b = Math.floorDiv(z - radius, ColossalFalls.SQUARE); b <= Math.floorDiv(z + radius, ColossalFalls.SQUARE); b++) {
                squares.add(new int[]{a, b});
            }
        }
        squares.parallelStream().forEach(square -> planner.colossalOf(square[0], square[1]));
        return list(source, radius, "colossal falls", WatercoursePlanner::colossals, fall -> fall.site.x(), fall -> fall.site.z(),
                ColossalFalls.Fall::describe, ColossalFalls.Fall::views);
    }

    /** The full circle falls within a square around the player, nearest first, each with places to see it from. */
    private static int circles(CommandSourceStack source, int radius) {
        return list(source, radius, "circle falls", WatercoursePlanner::circles, circle -> circle.site.x(), circle -> circle.site.z(), CircleFalls.Circle::describe, CircleFalls.Circle::views);
    }

    /** The keyhole falls within a square around the player, nearest first, each with a place to see it from. */
    private static int keyholes(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        long start = System.nanoTime();
        List<int[]> squares = new ArrayList<>();
        for (int i = Math.floorDiv(x - radius, KeyholeFalls.SQUARE); i <= Math.floorDiv(x + radius, KeyholeFalls.SQUARE); i++) {
            for (int j = Math.floorDiv(z - radius, KeyholeFalls.SQUARE); j <= Math.floorDiv(z + radius, KeyholeFalls.SQUARE); j++) {
                squares.add(new int[]{i, j});
            }
        }
        List<WatercourseShape> found = squares.parallelStream().map(square -> planner.keyhole(square[0], square[1]))
                .flatMap(Optional::stream)
                .filter(shape -> Math.abs(shape.keyhole.site.x() - x) <= radius && Math.abs(shape.keyhole.site.z() - z) <= radius)
                .sorted(java.util.Comparator.comparingDouble(
                        shape -> Math.hypot(shape.keyhole.site.x() - x, shape.keyhole.site.z() - z)))
                .toList();
        long millis = (System.nanoTime() - start) / 1_000_000;
        var terrain = planner.terrain();
        var caverns = UndergroundPlanner.of(source.getLevel());
        for (WatercourseShape shape : found) {
            reply(source, shape.keyhole.describe() + " " + shape.theme[0].name().toLowerCase(Locale.ROOT) + ", brook of "
                    + shape.length() + " into " + shape.course.outlet().type().name().toLowerCase(Locale.ROOT)
                    + (KeyholeFalls.above(shape, caverns) == Integer.MAX_VALUE ? "" : ", cavern " + KeyholeFalls.above(shape, caverns) + " below"));
            reply(source, "  /tp @s " + shape.keyhole.view(terrain, 60, 12) + "  close /tp @s " + shape.keyhole.view(terrain, 22, 8) + "  inside /tp @s " + shape.keyhole.within());
        }
        reply(source, found.size() + " keyhole falls within " + radius + " blocks (" + millis + " ms)");
        return found.size();
    }

    /** The rivers of the regions around the player, nearest first, with the brooks that join each one. */
    private static int rivers(CommandSourceStack source, int rings) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(level);
        Cell center = WatercoursePlanner.regionAt(x, z);
        List<Cell> regions = new ArrayList<>();
        for (int dx = -rings; dx <= rings; dx++) {
            for (int dz = -rings; dz <= rings; dz++) regions.add(new Cell(center.x() + dx, center.z() + dz, true));
        }
        long start = System.nanoTime();
        List<Watercourse> found = regions.parallelStream()
                .map(planner::plan)
                .flatMap(Optional::stream)
                .sorted(java.util.Comparator.comparingDouble(course -> WatercoursePlanner.distance(course, x, z)))
                .toList();
        long millis = (System.nanoTime() - start) / 1_000_000;
        reply(source, found.size() + " rivers in " + regions.size() + " regions (" + millis + " ms)");
        for (Watercourse river : found) {
            reply(source, describe(river, x, z));
            planner.shape(river.cell()).ifPresent(shape -> {
                WatercourseShape.Step tallest = shape.steps.stream()
                        .max(java.util.Comparator.comparingInt(WatercourseShape.Step::drop)).orElse(null);
                if (tallest == null) return;
                int i = tallest.index();
                reply(source, String.format(Locale.ROOT, "  carved: %d steps, main theme %s, tallest %s %d down at %d %d %d",
                        shape.steps.size(), lower(WatercourseShape.dominant(shape.theme)), describe(tallest),
                        tallest.drop(), (int) Math.floor(shape.xs[i]), tallest.above(), (int) Math.floor(shape.zs[i])));
            });
        }
        return found.size();
    }

    /** {@code find <kind> [cells]}, with one word for each kind of source and outlet. */
    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> find() {
        var find = Commands.literal("find");
        List<Enum<?>> kinds = new java.util.ArrayList<>(List.of(Watercourse.SourceType.values()));
        kinds.addAll(List.of(Watercourse.OutletType.values()));
        for (Enum<?> kind : kinds) {
            String word = lower(kind);
            find.then(Commands.literal(word)
                    .executes(context -> find(context.getSource(), word, FIND_RINGS))
                    .then(Commands.argument("cells", IntegerArgumentType.integer(1, 24))
                            .executes(context -> find(context.getSource(), word,
                                    IntegerArgumentType.getInteger(context, "cells")))));
        }
        return find;
    }

    /** {@code theme <name> [cells]}: the nearest courses with a stretch in that theme. */
    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> theme() {
        var command = Commands.literal("theme");
        for (WatercourseTheme theme : WatercourseTheme.values()) {
            command.then(Commands.literal(lower(theme))
                    .executes(context -> theme(context.getSource(), theme, FIND_RINGS))
                    .then(Commands.argument("cells", IntegerArgumentType.integer(1, 24))
                            .executes(context -> theme(context.getSource(), theme,
                                    IntegerArgumentType.getInteger(context, "cells")))));
        }
        return command;
    }

    private static int theme(CommandSourceStack source, WatercourseTheme theme, int rings) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(level);
        Cell center = WatercoursePlanner.cellAt(x, z);
        List<Cell> cells = new ArrayList<>();
        for (int dx = -rings; dx <= rings; dx++) {
            for (int dz = -rings; dz <= rings; dz++) cells.add(new Cell(center.x() + dx, center.z() + dz));
        }
        long start = System.nanoTime();
        List<int[]> found = cells.parallelStream()
                .map(planner::shape)
                .flatMap(Optional::stream)
                .map(shape -> nearestOfTheme(shape, theme, x, z))
                .filter(java.util.Objects::nonNull)
                .sorted(java.util.Comparator.comparingLong(at -> (long) (at[0] - x) * (at[0] - x) + (long) (at[2] - z) * (at[2] - z)))
                .toList();
        long millis = (System.nanoTime() - start) / 1_000_000;
        reply(source, found.size() + " courses with a " + lower(theme) + " stretch within " + rings + " cells ("
                + millis + " ms)");
        for (int[] at : found.subList(0, Math.min(5, found.size()))) {
            reply(source, String.format(Locale.ROOT, "%d %d %d: %d points, %d steps", at[0], at[1], at[2], at[3], at[4]));
        }
        return found.size();
    }

    /** The middle of a shape's stretch in a theme with how many points and steps it has there, or null. */
    private static int[] nearestOfTheme(WatercourseShape shape, WatercourseTheme theme, int x, int z) {
        int points = 0;
        int middle = -1;
        for (int i = 0; i < shape.count; i++) {
            if (shape.theme[i] != theme) continue;
            points++;
            if (middle < 0) middle = i;
        }
        if (points == 0) return null;
        middle = Math.min(shape.count - 1, middle + points / 2);
        long steps = shape.steps.stream().filter(step -> shape.theme[step.index()] == theme).count();
        return new int[]{(int) Math.floor(shape.xs[middle]), shape.level[middle], (int) Math.floor(shape.zs[middle]),
                points, (int) steps};
    }

    /** How much of the courses within a radius is in each theme, with the nearest stretch of each. */
    private static int themes(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        Map<WatercourseTheme, int[]> totals = new java.util.EnumMap<>(WatercourseTheme.class);
        Map<WatercourseTheme, int[]> nearest = new java.util.EnumMap<>(WatercourseTheme.class);
        int courses = 0;
        for (Watercourse course : planner.near(x, z, radius)) {
            Optional<WatercourseShape> found = planner.shape(course.cell());
            if (found.isEmpty()) continue;
            WatercourseShape shape = found.get();
            courses++;
            totals.computeIfAbsent(WatercourseShape.dominant(shape.theme), key -> new int[3])[2]++;
            for (int i = 0; i < shape.count; i++) totals.computeIfAbsent(shape.theme[i], key -> new int[3])[0]++;
            for (WatercourseShape.Step step : shape.steps) {
                totals.computeIfAbsent(shape.theme[step.index()], key -> new int[3])[1]++;
            }
            for (WatercourseTheme theme : WatercourseTheme.values()) {
                int[] at = nearestOfTheme(shape, theme, x, z);
                int[] best = nearest.get(theme);
                if (at != null && (best == null || (long) (at[0] - x) * (at[0] - x) + (long) (at[2] - z) * (at[2] - z)
                        < (long) (best[0] - x) * (best[0] - x) + (long) (best[2] - z) * (best[2] - z))) {
                    nearest.put(theme, at);
                }
            }
        }
        reply(source, courses + " carved courses within " + radius + " blocks");
        totals.forEach((theme, total) -> {
            int[] at = nearest.get(theme);
            reply(source, String.format(Locale.ROOT, "%s: %d points, %d steps, main theme of %d; nearest at %d %d %d",
                    lower(theme), total[0], total[1], total[2], at[0], at[1], at[2]));
        });
        return courses;
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    /**
     * Finds the nearest course with a given kind of source or outlet within some cells, planning the cells on
     * several threads, since the kinds that are rare near one spot need many cells planned to turn up.
     */
    private static int find(CommandSourceStack source, String kind, int rings) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(level);
        Cell center = WatercoursePlanner.cellAt(x, z);
        List<Cell> cells = new java.util.ArrayList<>();
        for (int dx = -rings; dx <= rings; dx++) {
            for (int dz = -rings; dz <= rings; dz++) cells.add(new Cell(center.x() + dx, center.z() + dz));
        }
        long start = System.nanoTime();
        List<Watercourse> found = cells.parallelStream()
                .map(planner::plan)
                .flatMap(Optional::stream)
                .filter(course -> lower(course.source().type()).equals(kind) || lower(course.outlet().type()).equals(kind))
                .sorted(java.util.Comparator.comparingDouble(course -> WatercoursePlanner.distance(course, x, z)))
                .toList();
        long millis = (System.nanoTime() - start) / 1_000_000;
        reply(source, found.size() + " courses of that kind within " + rings + " cells (" + millis + " ms)");
        for (Watercourse course : found.subList(0, Math.min(5, found.size()))) reply(source, describe(course, x, z));
        return found.size();
    }

    private static int locate(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(level);
        Cell center = WatercoursePlanner.cellAt(x, z);
        Watercourse nearest = null;
        for (int ring = 0; ring <= LOCATE_RINGS; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    Optional<Watercourse> course = planner.plan(new Cell(center.x() + dx, center.z() + dz));
                    if (course.isPresent() && (nearest == null || WatercoursePlanner.distance(course.get(), x, z)
                            < WatercoursePlanner.distance(nearest, x, z))) {
                        nearest = course.get();
                    }
                }
            }
            // A course from the next ring out can still pass closer, so look one ring further before answering.
            if (nearest != null && ring > 0) break;
        }
        if (nearest == null) {
            source.sendFailure(Component.literal("No watercourse within " + LOCATE_RINGS + " cells"));
            return 0;
        }
        reply(source, describe(nearest, x, z));
        return 1;
    }

    private static int show(CommandSourceStack source, int seconds) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        List<Watercourse> courses = WatercoursePlanner.of(level).near(x, z, SHOW_RADIUS);
        List<Point> points = new ArrayList<>();
        for (Watercourse course : courses) points.addAll(trace(course));
        TRACES.computeIfAbsent(level, key -> new CopyOnWriteArrayList<>())
                .add(new Trace(points, level.getGameTime() + seconds * 20L));
        reply(source, "Tracing " + courses.size() + " watercourses for " + seconds + " s: white source, blue channel, "
                + "cyan cascade, red fall, green outlet");
        return courses.size();
    }

    private static int mark(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        List<Watercourse> courses = WatercoursePlanner.of(level).near(x, z, MARK_RADIUS);
        int placed = 0;
        for (Watercourse course : courses) {
            for (Point point : trace(course)) {
                int px = (int) Math.floor(point.x());
                int pz = (int) Math.floor(point.z());
                if (!level.getChunkSource().hasChunk(px >> 4, pz >> 4)) continue;
                // On top of any tree canopy, so the trace can be seen from above.
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, px, pz);
                // Sources and outlets get a pillar so the ends of a course stand out.
                int height = point.color() == SOURCE_COLOR || point.color() == OUTLET_COLOR ? 6 : 1;
                for (int dy = 0; dy < height; dy++) {
                    level.setBlock(new BlockPos(px, y + dy, pz), marker(point.color()), Block.UPDATE_CLIENTS);
                    placed++;
                }
            }
        }
        reply(source, "Marked " + courses.size() + " watercourses with " + placed + " concrete blocks on top of the ground and trees");
        return placed;
    }

    /** The courses around the player that were led over into another nearby, nearest first, with the ways they went. */
    private static int links(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        long start = System.nanoTime();
        List<CourseLinks.Link> found = planner.linksNear(x, z, radius);
        long courses = planner.near(x, z, radius).stream().filter(course ->
                Math.hypot(course.outlet().x() - x, course.outlet().z() - z) <= radius).count();
        long millis = (System.nanoTime() - start) / 1_000_000;
        for (CourseLinks.Link link : found) {
            var from = link.way().getFirst();
            var to = link.to().nodes.get(link.node());
            var shape = planner.shape(link.raw().cell);
            reply(source, String.format(Locale.ROOT, "%s from %d %d %d turns off at %d %d %d into %s at %d %d %d, %.0f blocks apart%s",
                    link.raw().cell.region() ? "River" : "Brook", link.raw().source.x(), link.raw().source.y(), link.raw().source.z(),
                    from.x(), from.level(), from.z(), link.to().cell.region() ? "a river" : "a brook", to.x(),
                    planner.shape(link.to().cell).map(joined -> joined.levelAt(to.x(), to.z())).orElse(to.level()), to.z(),
                    Math.hypot(from.x() - to.x(), from.z() - to.z()), shape.isPresent() ? "" : ", NOT SHAPED"));
        }
        reply(source, found.size() + " courses led over into others within " + radius + " blocks, of " + courses
                + " that end there (" + millis + " ms)");
        return found.size();
    }

    /** Reports the time spent routing courses and carving chunks since the last reset. */
    private static int cost(CommandSourceStack source, boolean reset) {
        var routes = WatercoursePlanner.Stats.ROUTES;
        var empty = WatercoursePlanner.Stats.CHUNKS;
        var carved = WatercoursePlanner.Stats.CARVED;
        long chunks = empty.count() + carved.count();
        reply(source, String.format(Locale.ROOT,
                "%d routes in %.0f ms (%.1f ms each); %d chunks in %.0f ms (%.2f ms each), %d carved (%.2f ms each)",
                routes.count(), routes.millis(), routes.millis() / Math.max(1, routes.count()),
                chunks, empty.millis() + carved.millis(), (empty.millis() + carved.millis()) / Math.max(1, chunks),
                carved.count(), carved.millis() / Math.max(1, carved.count())));
        var lookups = WatercoursePlanner.Stats.LOOKUPS;
        reply(source, String.format(Locale.ROOT, "Lookups with routing and shaping: %.0f ms; carving: %.0f ms",
                lookups.millis(), empty.millis() + carved.millis() - lookups.millis()));
        var repairs = WatercoursePlanner.Stats.REPAIRS;
        reply(source, "Tributaries planned: " + WatercoursePlanner.Stats.JOINS.count() + ", brooks into rivers: "
                + WatercoursePlanner.Stats.RIVER_JOINS.count());
        var rivers = WatercoursePlanner.Stats.RIVERS;
        var great = WatercoursePlanner.Stats.GREAT;
        var close = WatercoursePlanner.Stats.GREAT_CLOSE;
        reply(source, String.format(Locale.ROOT, "Squares searched for great falls: %d in %.0f ms, %d of them closely in %.0f ms",
                great.count(), great.millis(), close.count(), close.millis()));
        var cliffs = WatercoursePlanner.Stats.CLIFFS;
        var cuts = WatercoursePlanner.Stats.CLIFFS_CLOSE;
        reply(source, String.format(Locale.ROOT, "Squares searched for cliff rivers: %d in %.0f ms, %d of them closely in %.0f ms",
                cliffs.count(), cliffs.millis(), cuts.count(), cuts.millis()));
        var twins = WatercoursePlanner.Stats.TWINS;
        var pairs = WatercoursePlanner.Stats.TWINS_CLOSE;
        reply(source, String.format(Locale.ROOT, "Squares searched for twin falls: %d in %.0f ms, %d of them closely in %.0f ms",
                twins.count(), twins.millis(), pairs.count(), pairs.millis()));
        var links = WatercoursePlanner.Stats.LINKS;
        reply(source, String.format(Locale.ROOT, "Courses that looked for others nearby: %d in %.0f ms", links.count(), links.millis()));
        reply(source, String.format(Locale.ROOT, "Chunks looked at for other water: %d in %.0f ms; squares searched for ways over to it: %d in %.0f ms",
                ForeignWater.CHUNKS.count(), ForeignWater.CHUNKS.millis(), ForeignWater.SQUARES.count(), ForeignWater.SQUARES.millis()));
        reply(source, String.format(Locale.ROOT, "Courses searched for slides: %d in %.0f ms, %d drawn in %.0f ms",
                SlideFalls.SEARCHES.count(), SlideFalls.SEARCHES.millis(), SlideFalls.SHEETS.count(), SlideFalls.SHEETS.millis()));
        reply(source, LongRivers.cost());
        reply(source, String.format(Locale.ROOT, "Chunks searched for lips: %d in %.1f ms", LipSlabs.CHUNKS.count(), LipSlabs.CHUNKS.millis()));
        reply(source, RingFalls.cost());
        reply(source, RockArcs.cost());
        reply(source, FallenTrees.cost());
        reply(source, TreasureCommand.cost());
        reply(source, CaveRings.cost());
        var slopes = WatercoursePlanner.Stats.TIERED;
        var tiers = WatercoursePlanner.Stats.TIERED_CLOSE;
        reply(source, String.format(Locale.ROOT, "Squares searched for tiered falls: %d in %.0f ms, %d of them closely in %.0f ms",
                slopes.count(), slopes.millis(), tiers.count(), tiers.millis()));
        var spirals = WatercoursePlanner.Stats.SPIRALS;
        var spiralsClose = WatercoursePlanner.Stats.SPIRALS_CLOSE;
        reply(source, String.format(Locale.ROOT, "Squares searched for spirals: %d in %.0f ms, %d of them closely in %.0f ms",
                spirals.count(), spirals.millis(), spiralsClose.count(), spiralsClose.millis()));
        SeaCommand.cost(source);
        var colossal = WatercoursePlanner.Stats.COLOSSAL;
        var colossalClose = WatercoursePlanner.Stats.COLOSSAL_CLOSE;
        reply(source, String.format(Locale.ROOT, "Squares searched for colossal falls: %d in %.0f ms, %d of them closely in %.0f ms; %d brooks gave way",
                colossal.count(), colossal.millis(), colossalClose.count(), colossalClose.millis(),
                WatercoursePlanner.Stats.COLOSSAL_GIVEN.count()));
        var circles = WatercoursePlanner.Stats.CIRCLES;
        var holes = WatercoursePlanner.Stats.CIRCLES_CLOSE;
        reply(source, String.format(Locale.ROOT, "Squares searched for circle falls: %d in %.0f ms, %d of them closely in %.0f ms",
                circles.count(), circles.millis(), holes.count(), holes.millis()));
        var springs = WatercoursePlanner.Stats.KEYHOLES;
        var mouths = WatercoursePlanner.Stats.KEYHOLES_CLOSE;
        reply(source, String.format(Locale.ROOT, "Squares searched for keyhole falls: %d in %.0f ms, %d of them closely in %.0f ms",
                springs.count(), springs.millis(), mouths.count(), mouths.millis()));
        var ponds = WatercoursePlanner.Stats.PONDS;
        reply(source, String.format(Locale.ROOT, "Courses looked over for ponds and lakes: %d in %.0f ms", ponds.count(), ponds.millis()));
        var lost = WatercoursePlanner.Stats.LOST;
        var lostClose = WatercoursePlanner.Stats.LOST_CLOSE;
        reply(source, String.format(Locale.ROOT, "Brooks searched for a cliff to come out of again: %d in %.0f ms, %d of them closely in %.0f ms",
                lost.count(), lost.millis(), lostClose.count(), lostClose.millis()));
        var forks = WatercoursePlanner.Stats.FORKS;
        reply(source, String.format(Locale.ROOT, "Rivers and brooks searched for a place to part: %d in %.0f ms", forks.count(), forks.millis()));
        reply(source, String.format(Locale.ROOT, "Rivers routed: %d in %.0f ms (%.0f ms each)", rivers.count(),
                rivers.millis(), rivers.millis() / Math.max(1, rivers.count())));
        var sources = WatercoursePlanner.Stats.SOURCES;
        reply(source, String.format(Locale.ROOT, "Sources found: %d in %.0f ms (%.1f ms each)", sources.count(),
                sources.millis(), sources.millis() / Math.max(1, sources.count())));
        var caves = WatercoursePlanner.Stats.CAVES;
        reply(source, String.format(Locale.ROOT, "Caves below courses: %d found in %d columns checked",
                Math.round(caves.millis() * 1.0e6), caves.count()));
        reply(source, String.format(Locale.ROOT, "Repairs once chunks were complete: %d blocks in %d chunks, %d chunks checked",
                Math.round(repairs.millis() * 1.0e6), repairs.count(), WatercoursePlanner.Stats.CHECKED.count()));
        if (reset) WatercoursePlanner.Stats.reset();
        return (int) chunks;
    }

    /** Shows what the carver makes of the player's column and its four neighbours, and the blocks there now. */
    private static int column(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int y = (int) Math.floor(source.getPosition().y);
        int z = (int) Math.floor(source.getPosition().z);
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        List<WatercourseShape> shapes = standing(level, x, z, 1);
        var terrain = planner.terrain();
        int[][] offsets = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] offset : offsets) {
            int cx = x + offset[0];
            int cz = z + offset[1];
            WatercourseFeature.Column column = WatercourseFeature.classify(shapes, terrain, cx, cz);
            StringBuilder blocks = new StringBuilder();
            for (int dy = 4; dy >= -6; dy--) {
                BlockState state = level.getBlockState(new BlockPos(cx, y + dy, cz));
                String name = state.isAir() ? "." : state.getFluidState().isEmpty()
                        ? state.getBlock().getName().getString().substring(0, 2)
                        : state.getFluidState().isSource() ? "W" : "w";
                blocks.append(name).append(' ');
            }
            reply(source, String.format(Locale.ROOT, "%d %d: %s %s level %d bed %d%s | %d..%d: %s", cx, cz,
                    lower(column.theme()), column.kind(), column.level(), column.bed(),
                    column.recessed() ? " recess " + column.floor() + ".." + column.under() + " roof " + column.roof() : "",
                    y + 4, y - 6, blocks));
        }
        return 1;
    }

    private static String describe(WatercourseShape.Step step) {
        String text = name(step.style()).toLowerCase(Locale.ROOT);
        return step.recess() > 0 ? text + " with a recess" : text;
    }

    /** Counts the styles of every drop within a radius and gives the nearest example of each. */
    private static int styles(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        Map<String, Integer> counts = new java.util.TreeMap<>();
        Map<String, int[]> nearest = new java.util.HashMap<>();
        for (Watercourse course : planner.near(x, z, radius)) {
            Optional<WatercourseShape> shape = planner.shape(course.cell());
            if (shape.isEmpty()) continue;
            for (WatercourseShape.Step step : shape.get().steps) {
                String name = describe(step);
                counts.merge(name, 1, Integer::sum);
                int sx = (int) Math.floor(shape.get().xs[step.index()]);
                int sz = (int) Math.floor(shape.get().zs[step.index()]);
                long distance = (long) (sx - x) * (sx - x) + (long) (sz - z) * (sz - z);
                int[] best = nearest.get(name);
                if (best == null || distance < (long) (best[0] - x) * (best[0] - x) + (long) (best[2] - z) * (best[2] - z)) {
                    nearest.put(name, new int[]{sx, step.above(), sz, step.drop()});
                }
            }
        }
        counts.forEach((name, count) -> {
            int[] at = nearest.get(name);
            reply(source, String.format(Locale.ROOT, "%s: %d, nearest at %d %d %d (%d down)", name, count, at[0], at[1],
                    at[2], at[3]));
        });
        return counts.size();
    }

    /** Lists where the nearest carved course drops, highest first. */
    private static int steps(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        List<WatercourseShape> shapes = standing(level, x, z, 160);
        WatercourseShape nearest = null;
        double best = Double.MAX_VALUE;
        for (WatercourseShape shape : shapes) {
            double distance = WatercoursePlanner.distance(shape.course, x, z);
            if (distance < best) {
                best = distance;
                nearest = shape;
            }
        }
        if (nearest == null) {
            source.sendFailure(Component.literal("No carved watercourse within 160 blocks"));
            return 0;
        }
        reply(source, nearest.steps.size() + " steps over " + nearest.length() + " blocks");
        for (WatercourseShape.Step step : nearest.steps) {
            int i = step.index();
            reply(source, String.format(Locale.ROOT, "%d %d %d: %s %s, %d down", (int) Math.floor(nearest.xs[i]),
                    step.above(), (int) Math.floor(nearest.zs[i]), lower(nearest.theme[i]), describe(step),
                    step.drop()));
        }
        return nearest.steps.size();
    }

    /** Lists the mod's own falls around the player in a world whose rivers another mod draws, the nearest first. */
    private static int own(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        Era era = Era.of(level);
        if (!era.shared) {
            source.sendFailure(Component.literal("No other mod draws the rivers here"));
            return 0;
        }
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        java.util.concurrent.CompletableFuture.supplyAsync(() -> OwnFalls.find(era, x - radius, z - radius, 2 * radius),
                Util.backgroundExecutor()).thenAcceptAsync(places -> {
            places.sort(Comparator.comparingDouble(place -> Math.hypot(place.middleX() - x, place.middleZ() - z)));
            int listed = 0;
            for (OwnFalls.Place place : places) {
                String state = SharedLand.state(level, place);
                // Nothing is there to be seen.
                if (state.equals("left out")) continue;
                listed++;
                int[] middle = SharedLand.middle(level, place);
                boolean moved = middle[0] != place.middleX() || middle[1] != place.middleZ();
                reply(source, String.format(Locale.ROOT, "%s (%d blocks): %s", moved ? place.name() + " " + middle[0] + " " + middle[1] : place.describe(),
                        Math.round(Math.hypot(middle[0] - x, middle[1] - z)), state));
            }
            reply(source, listed + " places within " + radius + " blocks");
        }, level.getServer()).whenComplete((done, failure) -> {
            if (failure != null) com.mojang.logging.LogUtils.getLogger().error("Could not look for places", failure);
        });
        return 1;
    }

    /** Makes a camp, with a shelter that suits the land or one of them by its name. */
    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> camp() {
        var number = Commands.argument("number", IntegerArgumentType.integer(0)).executes(context -> camp(context.getSource(), integer(context, "number"), null));
        for (String shelter : HermitCamp.forms()) {
            number.then(Commands.literal(shelter).executes(context -> camp(context.getSource(), integer(context, "number"), shelter)));
        }
        return Commands.literal("camp").then(number);
    }

    private static int camp(CommandSourceStack source, int number, String shelter) {
        var at = HermitCamps.make(source.getLevel(), BlockPos.containing(source.getPosition()), number, true, shelter);
        reply(source, at == null ? "No room for a camp" : "Camp at " + at.toShortString());
        return at == null ? 0 : 1;
    }

    /** Where water lands in the land around that is loaded, the highest falls first. */
    private static int landings(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        var middle = source.getPosition();
        List<WaterfallEffects.Impact> found = new ArrayList<>();
        for (int cx = (int) middle.x - radius >> 4; cx <= (int) middle.x + radius >> 4; cx++) {
            for (int cz = (int) middle.z - radius >> 4; cz <= (int) middle.z + radius >> 4; cz++) {
                var chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk != null) found.addAll(WaterfallEffects.impacts(chunk));
            }
        }
        found.sort(Comparator.comparingInt(impact -> -impact.height()));
        for (var impact : found.subList(0, Math.min(25, found.size()))) {
            reply(source, String.format(Locale.ROOT, "%s, %d high%s", impact.base().toShortString(), impact.height(), impact.cavern() > 0 ? ", in a cave" : ""));
        }
        reply(source, found.size() + " landings");
        return found.size();
    }

    /** The special falls around, and whether they are there. */
    private static int landmarks(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        Era era = Era.of(level);
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            List<Landmark> found = new ArrayList<>(Landmark.in(era, x - radius, z - radius, x + radius, z + radius));
            found.forEach(Landmark::prepare);
            return found;
        }, Util.backgroundExecutor()).thenAcceptAsync(found -> {
            found.sort(Comparator.comparingDouble(one -> one.from(x, z)));
            for (Landmark one : found) {
                Landmark.State state = one.look(level);
                var at = one.at(level);
                var foot = Discoveries.foot(level, one);
                reply(source, String.format(Locale.ROOT, "%s %d %d (%d blocks): %s", one.kind.id(), at.getX(), at.getZ(), Math.round(one.from(x, z)),
                        switch (state) {
                            case THERE -> "there";
                            case MISSING -> "not there";
                            case TO_COME -> "not loaded";
                        } + (HermitCamps.wanted(level, one) ? ", with a camp" : "") + (foot == null ? "" : ", lands at " + foot.toShortString())));
                if (state == Landmark.State.MISSING) com.mojang.logging.LogUtils.getLogger().info("Signs of {} {} {}:{}", one.kind.id(), one.x, one.z, one.signs(level));
            }
            reply(source, found.size() + " special falls within " + radius + " blocks");
        }, level.getServer()).whenComplete((done, failure) -> {
            if (failure != null) com.mojang.logging.LogUtils.getLogger().error("Could not look for special falls", failure);
        });
        return 1;
    }

    /** Makes falls of the drops on the rivers around the player now, whatever the age of the land. */
    private static int rework(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        List<String> made = SharedLand.reworkNow(source.getLevel(), x, z, radius);
        for (String line : made) reply(source, line);
        return made.size();
    }

    /** The courses within a square around a position, for changing. */
    private static List<WatercourseShape> standing(ServerLevel level, int x, int z, int radius) {
        WatercoursePlanner planner = WatercoursePlanner.of(level);
        return new ArrayList<>(planner.shapesTouching(x - radius, z - radius, x + radius, z + radius));
    }

    /** Checks the trees and plants beside the courses near the player. */
    private static int trees(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        List<String> report = WatercourseTrees.audit(source.getLevel(), standing(source.getLevel(), x, z, radius), x, z,
                radius);
        report.forEach(line -> reply(source, line));
        return report.size() - 1;
    }

    /** The water in each level's last audit, by position. */
    private static final Map<ServerLevel, Map<Long, BlockState>> AUDITS = Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * Checks the carved water of the courses near the player: sources that can run out sideways or down, water with
     * nothing under it, and, against the previous audit, every water block that has changed since.
     */
    private static int audit(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        List<WatercourseShape> shapes = standing(level, x, z, radius);
        // Courses placed by the old features' IDs are checked too.
        for (WatercourseShape shape : WatercourseFeature.placed(level)) {
            if (shape.intersects(x - radius, z - radius, x + radius, z + radius)) shapes.add(shape);
        }
        var terrain = WatercoursePlanner.of(level).terrain();
        Map<Long, BlockState> water = new java.util.HashMap<>();
        List<String> leaks = new ArrayList<>();
        int leakCount = 0;
        int floating = 0;
        int sources = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        var details = new SharpDetails.Tally();
        var slabs = new RockSlabs.Tally();
        var lips = new LipSlabs.Tally();
        Map<Long, WatercourseFeature.Column[][]> fields = new java.util.HashMap<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        // One height range for every column, so a column two courses share is always scanned the same way.
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (WatercourseShape shape : shapes) {
            low = Math.min(low, shape.course.outlet().y() - 12);
            if (shape.circle != null) low = Math.min(low, shape.circle.below - 4);
            high = Math.max(high, shape.course.source().y() + 4);
            if (shape.keyhole != null) high = Math.max(high, shape.keyhole.highest() + 4);
            for (StillWater body : shape.ponds.known()) high = Math.max(high, body.level + 2);
        }
        for (WatercourseShape shape : shapes) {
            int more = shape.ponds.known().isEmpty() ? 0 : RiverPonds.REACH;
            for (int cx = Math.max(shape.minX - more, x - radius); cx <= Math.min(shape.maxX + more, x + radius); cx++) {
                for (int cz = Math.max(shape.minZ - more, z - radius); cz <= Math.min(shape.maxZ + more, z + radius); cz++) {
                    if (!level.getChunkSource().hasChunk(cx >> 4, cz >> 4)) continue;
                    WatercourseShape.Probe at = shape.nearest(cx, cz);
                    // Past its falls a river that was already there is not this mod's water.
                    if (at == null ? !RiverPonds.holds(shape, cx, cz) : shape.kept(at.index())) continue;
                    if (!seen.add(BlockPos.asLong(cx, 0, cz))) continue;
                    // Down to a little below the deepest water any course puts here, not into caves far beneath.
                    int bottom = Integer.MAX_VALUE;
                    for (WatercourseShape other : shapes) {
                        WatercourseShape.Probe probe = other.nearest(cx, cz);
                        if (probe != null) bottom = Math.min(bottom, other.level[probe.index()] - 16);
                        if (other.sinkAt(cx, cz)) bottom = Math.min(bottom, other.sink.floor() - 4);
                        if (other.circle != null) bottom = Math.min(bottom, other.circle.below - 4);
                    }
                    bottom = Math.min(bottom, RiverPonds.bottom(shapes, cx, cz));
                    List<int[]> carved = new ArrayList<>();
                    var column = WatercourseFeature.classify(shapes, terrain, cx, cz);
                    column.wetRanges(carved);
                    String kind = column.theme() == WatercourseTheme.HOT_SPRING ? "hot spring" : at == null ? "still water" : LipSlabs.kind(shape, at, cx, cz);
                    var chunk = new net.minecraft.world.level.ChunkPos(cx >> 4, cz >> 4);
                    var field = fields.computeIfAbsent(net.minecraft.world.level.ChunkPos.pack(cx >> 4, cz >> 4), key -> WatercourseFeature.loaded(level, chunk));
                    int[] edges = field == null ? null : LipSlabs.range(field[(cx & 15) + 1][(cz & 15) + 1]);
                    for (int y = Math.max(low, bottom); y <= high; y++) {
                        BlockState state = level.getBlockState(pos.set(cx, y, cz));
                        if (details.joined(level, pos, state) && leaks.size() < 6) leaks.add("joined post " + cx + " " + y + " " + cz);
                        String fault = slabs.fault(level, pos, state);
                        if (fault != null && leaks.size() < 6) leaks.add(fault + " " + cx + " " + y + " " + cz);
                        if (edges != null && y >= edges[0] && y <= edges[1]) {
                            fault = lips.fault(level, pos, kind);
                            if (fault != null && leaks.size() < 6) leaks.add(fault + " " + cx + " " + y + " " + cz);
                        }
                        var fluid = state.getFluidState();
                        if (fluid.isEmpty()) continue;
                        water.put(pos.asLong(), state);
                        if (fluid.isSource()) sources++;
                        int height = y;
                        boolean own = carved.stream().anyMatch(range -> height >= range[0] && height <= range[1]);
                        if (!LipSlabs.wet(state) && open(level, pos.below(), own)) {
                            floating++;
                            if (leaks.size() < 6) leaks.add("floating " + cx + " " + y + " " + cz);
                        } else if (fluid.isSource()) {
                            for (var direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                                if (open(level, pos.relative(direction), own)) {
                                    leakCount++;
                                    if (leaks.size() < 6) leaks.add("open side " + cx + " " + y + " " + cz);
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        }
        Map<Long, BlockState> previous = AUDITS.put(level, water);
        StringBuilder text = new StringBuilder(String.format(Locale.ROOT,
                "%d courses, %d water blocks (%d sources), %d open sides, %d with nothing below",
                shapes.size(), water.size(), sources, leakCount, floating)).append(details.text()).append(slabs.text())
                .append(lips.text());
        if (previous != null) {
            int changed = 0;
            java.util.Set<Long> keys = new java.util.HashSet<>(previous.keySet());
            keys.addAll(water.keySet());
            for (Long key : keys) {
                BlockState before = previous.get(key);
                if (java.util.Objects.equals(before, water.get(key))) continue;
                changed++;
                if (leaks.size() < 12) {
                    BlockPos at = BlockPos.of(key);
                    leaks.add("changed " + at.getX() + " " + at.getY() + " " + at.getZ() + ": "
                            + (before == null ? "none" : before.toString()) + " to "
                            + level.getBlockState(at));
                }
            }
            text.append(String.format(Locale.ROOT, "; %d changed since the last audit", changed));
        }
        reply(source, text.toString());
        leaks.forEach(leak -> reply(source, leak));
        lips.lines().forEach(line -> reply(source, line));
        return leakCount + floating;
    }

    /**
     * Whether water next to this position could run into it. The courses' own water needs solid ground; other water,
     * such as a spring in a bank that bamboo grew in front of, is held by anything the game doesn't let water into.
     */
    private static boolean open(ServerLevel level, BlockPos pos, boolean own) {
        BlockState state = level.getBlockState(pos);
        if (!own && !state.canBeReplaced(net.minecraft.world.level.material.Fluids.WATER)) return false;
        return state.getFluidState().isEmpty() && !WatercourseFeature.holds(state)
                && (state.isAir() || state.canBeReplaced() || !state.isCollisionShapeFullBlock(level, pos));
    }

    private static int check(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        Cell center = WatercoursePlanner.cellAt((int) Math.floor(source.getPosition().x),
                (int) Math.floor(source.getPosition().z));
        List<Cell> cells = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) cells.add(new Cell(center.x() + dx, center.z() + dz));
        }
        cells.add(WatercoursePlanner.regionAt((int) Math.floor(source.getPosition().x),
                (int) Math.floor(source.getPosition().z)));
        var ordered = WatercoursePlanner.detached(level);
        long start = System.nanoTime();
        Map<Cell, Optional<Watercourse>> first = new ConcurrentHashMap<>();
        // One thread asks for one cell after the other, while the rest plan them in any order from another cache.
        var inOrder = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            for (Cell cell : cells) first.put(cell, ordered.plan(cell));
            return (System.nanoTime() - start) / 1_000_000;
        });

        List<Cell> shuffled = new ArrayList<>(cells);
        Collections.shuffle(shuffled, new Random(System.nanoTime()));
        var parallel = WatercoursePlanner.detached(level);
        Map<Cell, Optional<Watercourse>> second = new ConcurrentHashMap<>();
        shuffled.parallelStream().forEach(cell -> second.put(cell, parallel.plan(cell)));
        long parallelMillis = (System.nanoTime() - start) / 1_000_000;
        long orderedMillis = inOrder.join();

        var shared = WatercoursePlanner.of(level);
        int courses = (int) first.values().stream().filter(Optional::isPresent).count();
        List<String> differing = Collections.synchronizedList(new ArrayList<>());
        cells.parallelStream().forEach(cell -> {
            Optional<Watercourse> plan = first.get(cell);
            String name = "Cell " + cell.x() + ", " + cell.z();
            if (!plan.equals(second.get(cell)) || !plan.equals(shared.plan(cell))) {
                differing.add(name + " planned differently");
            } else if (!sameShape(ordered.terrain(), ordered.shape(cell), parallel.shape(cell))
                    || !sameShape(ordered.terrain(), ordered.shape(cell), shared.shape(cell))) {
                differing.add(name + " shaped differently");
            } else if (plan.isPresent() && !sameReliefs(ordered, parallel, shared, cell)) {
                differing.add(name + " has different falls");
            } else if (plan.isPresent() && !samePonds(ordered, parallel, shared, cell)) {
                differing.add(name + " has different ponds");
            }
        });
        // The keyhole falls of the squares these cells lie in come after all of them.
        List<int[]> squares = new ArrayList<>();
        for (int i = Math.floorDiv((center.x() - radius) * WatercoursePlanner.CELL, KeyholeFalls.SQUARE);
                i <= Math.floorDiv((center.x() + radius + 1) * WatercoursePlanner.CELL, KeyholeFalls.SQUARE); i++) {
            for (int j = Math.floorDiv((center.z() - radius) * WatercoursePlanner.CELL, KeyholeFalls.SQUARE);
                    j <= Math.floorDiv((center.z() + radius + 1) * WatercoursePlanner.CELL, KeyholeFalls.SQUARE); j++) {
                squares.add(new int[]{i, j});
            }
        }
        SeaCommand.compare(source, cells, ordered, parallel, shared, differing);
        long holes = squares.parallelStream().filter(square -> {
            var one = ordered.keyhole(square[0], square[1]);
            var fresh = parallel.keyhole(square[0], square[1]);
            var two = shared.keyhole(square[0], square[1]);
            if (!sameShape(ordered.terrain(), one, fresh) || !sameShape(ordered.terrain(), one, two)
                    || one.isPresent() && !WatercourseRelief.same(ordered, one.get(), shared, two.get())) {
                differing.add("Keyhole falls of square " + square[0] + ", " + square[1] + " differ");
            }
            return one.isPresent();
        }).count();
        // The brooks that get lost come after those.
        long lost = cells.parallelStream().filter(cell -> {
            var one = ordered.lost.of(cell).orElse(null);
            if (!LostRivers.Lost.same(one, parallel.lost.of(cell).orElse(null)) || !LostRivers.Lost.same(one, shared.lost.of(cell).orElse(null))) {
                differing.add("Lost river of cell " + cell.x() + ", " + cell.z() + " differs");
            }
            return one != null;
        }).count();
        List<Cell> parting = new ArrayList<>(cells);
        parting.addAll(WatercoursePlanner.regionsTouching((center.x() - radius) * WatercoursePlanner.CELL, (center.z() - radius) * WatercoursePlanner.CELL,
                (center.x() + radius + 1) * WatercoursePlanner.CELL, (center.z() + radius + 1) * WatercoursePlanner.CELL));
        long forks = parting.stream().distinct().toList().parallelStream().filter(cell -> {
            var one = ordered.forks.of(cell).orElse(null);
            if (!RiverForks.Fork.same(one, parallel.forks.of(cell).orElse(null)) || !RiverForks.Fork.same(one, shared.forks.of(cell).orElse(null))) {
                differing.add("Fork of cell " + cell.x() + ", " + cell.z() + " differs");
            }
            return one != null;
        }).count();
        long cherries = cells.parallelStream().filter(cell -> {
            var one = ordered.cherries.of(cell);
            for (var other : List.of(parallel, shared)) {
                var two = other.cherries.of(cell);
                boolean same = one.size() == two.size();
                for (int i = 0; same && i < one.size(); i++) {
                    same = CherryFalls.Brook.same(one.get(i), two.get(i)) && WatercourseRelief.same(ordered, one.get(i).now, other, two.get(i).now);
                }
                if (!same) differing.add("Cherry falls of cell " + cell.x() + ", " + cell.z() + " differ");
            }
            return !one.isEmpty();
        }).count();
        for (String line : differing) source.sendFailure(ChatPlaces.of(source, line));
        if (cherries > 0) reply(source, "Cherry falls compared: " + cherries);
        if (forks > 0) reply(source, "Forks compared: " + forks);
        if (lost > 0) reply(source, "Lost rivers compared: " + lost);
        int differences = differing.size();
        if (holes > 0) reply(source, "Keyhole falls compared: " + holes);
        reply(source, "Planned " + cells.size() + " cells in order, shuffled in parallel and from the shared cache: "
                + courses + " watercourses, " + (differences == 0 ? "all identical" : differences + " differ")
                + ". Fresh planning took " + orderedMillis + " ms in order and " + parallelMillis + " ms in parallel.");
        return differences == 0 ? 1 : 0;
    }

    private static boolean sameReliefs(WatercoursePlanner a, WatercoursePlanner b, WatercoursePlanner c, Cell cell) {
        if (a.shape(cell).isEmpty()) return true;
        WatercourseShape shape = a.shape(cell).get();
        return WatercourseRelief.same(a, shape, b, b.shape(cell).get())
                && WatercourseRelief.same(a, shape, c, c.shape(cell).get());
    }

    private static boolean samePonds(WatercoursePlanner a, WatercoursePlanner b, WatercoursePlanner c, Cell cell) {
        if (a.shape(cell).isEmpty()) return true;
        var ponds = RiverPonds.of(a, a.shape(cell).get());
        return RiverPonds.same(ponds, RiverPonds.of(b, b.shape(cell).get())) && RiverPonds.same(ponds, RiverPonds.of(c, c.shape(cell).get()));
    }

    static boolean sameShape(WatercourseTerrain terrain, Optional<WatercourseShape> a, Optional<WatercourseShape> b) {
        if (a.isEmpty() || b.isEmpty()) return a.isEmpty() == b.isEmpty();
        WatercourseShape x = a.get();
        WatercourseShape y = b.get();
        return java.util.Arrays.equals(x.level, y.level) && java.util.Arrays.equals(x.half, y.half)
                && java.util.Arrays.equals(x.depth, y.depth) && java.util.Arrays.equals(x.xs, y.xs)
                && WatercourseFloor.same(x.floor, y.floor)
                && java.util.Arrays.equals(x.zs, y.zs) && x.steps.equals(y.steps)
                && java.util.Arrays.equals(x.slot, y.slot) && java.util.Objects.equals(x.sink, y.sink)
                && java.util.Arrays.equals(x.theme, y.theme) && x.impacts.equals(y.impacts)
                && SourceWater.same(x.source, y.source) && HorseshoeLakes.Lake.same(x.great, y.great)
                && HotSprings.same(HotSprings.of(x, terrain), HotSprings.of(y, terrain))
                && CliffRivers.Cut.same(x.cliff, y.cliff) && TwinFalls.Arm.same(x.twin, y.twin) && SlideFalls.Slide.same(x.slide, y.slide)
                && TieredFalls.Falls.same(x.tiered, y.tiered) && SpiralFalls.Spiral.same(x.spiral, y.spiral) && ColossalFalls.Fall.same(x.colossal, y.colossal) && CircleFalls.Circle.same(x.circle, y.circle) && GreatSources.Lake.same(x.sea, y.sea) && KeyholeFalls.Fall.same(x.keyhole, y.keyhole)
                && LongRivers.same(x, y);
    }

    private static void tick(ServerLevel level) {
        List<Trace> traces = TRACES.get(level);
        if (traces == null || traces.isEmpty()) return;
        long time = level.getGameTime();
        traces.removeIf(trace -> trace.until() < time);
        if (time % SHOW_INTERVAL != 0) return;
        for (Trace trace : traces) {
            for (Point point : trace.points()) {
                level.sendParticles(new DustParticleOptions(point.color(), 1.5F), true, true, point.x(), point.y(),
                        point.z(), 1, 0, 0, 0, 0);
            }
        }
    }

    /** Points every two blocks along a course, at its water level, coloured by the kind of stretch. */
    private static List<Point> trace(Watercourse course) {
        List<Point> points = new ArrayList<>();
        List<Node> nodes = course.nodes();
        for (Segment segment : course.segments()) {
            int color = color(segment.type());
            for (int i = segment.from(); i < segment.to(); i++) {
                Node a = nodes.get(i);
                Node b = nodes.get(i + 1);
                double length = Math.hypot(b.x() - a.x(), b.z() - a.z());
                for (double t = 0; t < length; t += 2) {
                    double f = t / length;
                    points.add(new Point(a.x() + 0.5 + (b.x() - a.x()) * f, a.level() + 1.2 + (b.level() - a.level()) * f,
                            a.z() + 0.5 + (b.z() - a.z()) * f, color));
                }
            }
        }
        Node first = nodes.getFirst();
        Node last = nodes.getLast();
        points.add(new Point(first.x() + 0.5, first.level() + 1.2, first.z() + 0.5, SOURCE_COLOR));
        points.add(new Point(last.x() + 0.5, last.level() + 1.2, last.z() + 0.5, OUTLET_COLOR));
        return points;
    }

    private static int color(SegmentType type) {
        return switch (type) {
            case CHANNEL -> 0x3F76E4;
            case CASCADE -> 0x40E0E0;
            case FALL -> 0xFF4040;
        };
    }

    private static BlockState marker(int color) {
        return switch (color) {
            case SOURCE_COLOR -> Blocks.CONCRETE.white().defaultBlockState();
            case OUTLET_COLOR -> Blocks.CONCRETE.lime().defaultBlockState();
            case 0x40E0E0 -> Blocks.CONCRETE.cyan().defaultBlockState();
            case 0xFF4040 -> Blocks.CONCRETE.red().defaultBlockState();
            default -> Blocks.CONCRETE.lightBlue().defaultBlockState();
        };
    }

    private static String describe(Watercourse course, int x, int z) {
        var source = course.source();
        var outlet = course.outlet();
        String into = switch (outlet.type()) {
            case SEA -> "the sea";
            case RIVER -> "a river";
            case LAKE -> "a lake";
            case TRIBUTARY -> (outlet.joins().region() ? "the river of region " : "the course of cell ")
                    + outlet.joins().x() + ", " + outlet.joins().z();
            case UNDERGROUND -> "a cave";
            case POOL -> "a pool of its own";
        };
        long cascades = course.count(SegmentType.CASCADE);
        long falls = course.count(SegmentType.FALL);
        int tallest = course.segments().stream().filter(segment -> segment.type() == SegmentType.FALL)
                .mapToInt(Segment::drop).max().orElse(0);
        return String.format(Locale.ROOT, "%s at %d %d %d into %s at %d %d %d: %d blocks long, %d down, %d cascades, "
                        + "%d falls (tallest %d), %.0f blocks away",
                (course.cell().region() ? "River from a " + name(source.type()).toLowerCase(Locale.ROOT)
                        : name(source.type())), source.x(), source.y(), source.z(), into, outlet.x(), outlet.y(), outlet.z(),
                course.length(), course.drop(), cascades, falls, tallest, WatercoursePlanner.distance(course, x, z));
    }

    private static String name(Enum<?> value) {
        String text = value.name().toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> ChatPlaces.of(source, text), false);
    }
}
