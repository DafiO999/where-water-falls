package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;

import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The debug command {@code /wwf flora [radius]}: what grows by the watercourses around a place, how much of it by the
 * distance from the water, how much the land has further off, and which of it nothing holds.
 */
final class FloraCommand {
    /** How far from the water each ring of shore ends. */
    private static final double[] RINGS = {2, 5, 9, Double.MAX_VALUE};
    /** Everything that grows, by its name, but for the leaves of trees. */
    private static final Pattern PLANT = Pattern.compile("(short|tall)_(dry_)?grass|grass|(large_)?fern|.*bush|red_shrub|.*(tulip|orchid|daisy|bluet|blossom|dandelion|petals|vines?)"
            + "|poppy|allium|cornflower|lily_.*|lilac|peony|.*flowers?|wither_rose|pitcher_plant|leaf_litter|.*(brown|red|shelf)_mushroom|.*moss_carpet|pale_hanging_moss"
            + "|(flowering_)?azalea|glow_lichen|hanging_roots|(small|big)_dripleaf|sugar_cane|bamboo(_sapling)?|cactus|(tall_)?seagrass|kelp|sea_pickle");

    private FloraCommand() {}

    static void register() {
        WaterfallPlatform.registerCommands(dispatcher -> dispatcher.register(Commands.literal("wwf")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("flora")
                        .then(Commands.literal("find").then(Commands.argument("radius", IntegerArgumentType.integer(64, 4096))
                                .executes(context -> find(context.getSource(), IntegerArgumentType.getInteger(context, "radius")))))
                        .then(Commands.literal("caves").executes(context -> caves(context.getSource(), 80)))
                        .executes(context -> count(context.getSource(), 96))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(8, 512))
                                .executes(context -> count(context.getSource(), IntegerArgumentType.getInteger(context, "radius")))))));
    }

    /** Lists for every biome within a square the falls that lie in it, the one with most shore of that biome around it first. */
    private static int find(CommandSourceStack source, int radius) {
        int x0 = (int) Math.floor(source.getPosition().x);
        int z0 = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        record Place(int points, String text) {}
        Map<String, java.util.List<Place>> places = new TreeMap<>();
        for (Watercourse course : planner.near(x0, z0, radius)) {
            var shape = planner.shape(course.cell()).orElse(null);
            if (shape == null) continue;
            String[] biomes = new String[shape.count];
            for (int i = 0; i < shape.count; i++) {
                biomes[i] = planner.terrain().biome((int) shape.xs[i], source.getLevel().getSeaLevel() + 14, (int) shape.zs[i]).unwrapKey()
                        .map(key -> key.toString().replaceAll(".*[:/ ]|]", "")).orElse("?");
            }
            for (WatercourseShape.Step step : shape.steps) {
                if (step.drop() < 5) continue;
                int own = 0;
                for (int i = Math.max(0, step.index() - 50); i < Math.min(shape.count, step.index() + 50); i++) if (biomes[i].equals(biomes[step.index()])) own++;
                places.computeIfAbsent(biomes[step.index()], key -> new java.util.ArrayList<>()).add(new Place(own, String.format(Locale.ROOT, "%d %d %d (drop %d, %d) %s",
                        (int) shape.xs[step.index()], step.above(), (int) shape.zs[step.index()], step.drop(), own, view(shape, step))));
            }
        }
        places.forEach((biome, found) -> reply(source, "flora in " + biome + ": " + found.size() + ": " + found.stream()
                .sorted(Comparator.comparingInt(place -> -place.points())).limit(5).map(Place::text).collect(Collectors.joining("; "))));
        return places.size();
    }

    /** Where to stand to see a fall and the shores below it: down the water and well over it. */
    private static String view(WatercourseShape shape, WatercourseShape.Step step) {
        int at = Math.min(shape.count - 1, step.index() + 16 + step.drop() / 2);
        double dx = shape.xs[step.index()] - shape.xs[at];
        double dz = shape.zs[step.index()] - shape.zs[at];
        int over = 7 + step.drop() / 4;
        return String.format(Locale.ROOT, "%.0f %d %.0f %.0f %.0f", shape.xs[at], step.above() - step.drop() + over, shape.zs[at], Math.toDegrees(Math.atan2(-dx, dz)),
                Math.toDegrees(Math.atan2(over + 1.6 - step.drop() * 0.4, Math.hypot(dx, dz))));
    }

    private static int count(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int x0 = (int) Math.floor(source.getPosition().x);
        int z0 = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(level);
        var shapes = planner.shapesTouching(x0 - radius, z0 - radius, x0 + radius, z0 + radius);
        int[] columns = new int[RINGS.length + 2];
        Map<String, int[]> kinds = new TreeMap<>();
        Map<String, Integer> loose = new TreeMap<>();
        StringBuilder where = new StringBuilder();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = x0 - radius; x <= x0 + radius; x++) {
            for (int z = z0 - radius; z <= z0 + radius; z++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
                if (chunk == null) continue;
                Column column = WatercourseFeature.classify(shapes, planner.terrain(), x, z);
                int surface = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
                int ring = 0;
                int from;
                if (column.kind() == Kind.WATER) {
                    ring = RINGS.length;
                    from = column.lowestWater();
                } else if (column.kind() == Kind.BANK) {
                    while (column.excess() > RINGS[ring]) ring++;
                    from = column.level() - 1;
                } else {
                    // The land the course leaves alone, where it is land.
                    int ground = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x & 15, z & 15);
                    if (!chunk.getBlockState(pos.set(x, ground + 1, z)).getFluidState().isEmpty()) continue;
                    ring = RINGS.length + 1;
                    from = level.getSeaLevel();
                }
                columns[ring]++;
                for (int y = from; y <= surface; y++) {
                    BlockState state = chunk.getBlockState(pos.set(x, y, z));
                    if (state.isAir()) continue;
                    String name = name(state);
                    boolean shrub = state.is(BlockTags.LEAVES) && state.getValue(LeavesBlock.PERSISTENT);
                    if (!shrub && !PLANT.matcher(name).matches()) continue;
                    // A plant of several blocks counts once.
                    if (chunk.getBlockState(pos.setY(y - 1)).is(state.getBlock()) && !shrub) continue;
                    pos.setY(y);
                    kinds.computeIfAbsent(name, key -> new int[columns.length])[ring]++;
                    if (!shrub && WatercourseTrees.loose(level, state, pos)) {
                        if (loose.merge(name, 1, Integer::sum) <= 2) where.append(' ').append(name).append(' ').append(pos.toShortString().replace(",", "")).append(';');
                    }
                }
            }
        }
        String[] names = {"to 2", "to 5", "to 9", "further", "water", "land"};
        int all = 0;
        for (int ring = 0; ring < columns.length; ring++) {
            int at = ring;
            int plants = kinds.values().stream().mapToInt(counts -> counts[at]).sum();
            all += plants;
            reply(source, String.format(Locale.ROOT, "flora %s: %d columns, %d plants, %.1f per 1000: %s", names[ring], columns[ring], plants,
                    1000.0 * plants / Math.max(1, columns[ring]), kinds.entrySet().stream().filter(entry -> entry.getValue()[at] > 0)
                            .sorted(Comparator.comparingInt(entry -> -entry.getValue()[at]))
                            .map(entry -> entry.getKey() + " " + entry.getValue()[at]).collect(Collectors.joining(", "))));
        }
        reply(source, String.format(Locale.ROOT, "flora planted in %d chunks, %.1f ms", RiverFlora.STATS.count(), RiverFlora.STATS.millis()));
        reply(source, "flora loose: " + loose + where);
        return all;
    }

    /** Counts what grows deep under the land, in every cave around. */
    private static int caves(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int x0 = (int) Math.floor(source.getPosition().x);
        int z0 = (int) Math.floor(source.getPosition().z);
        Map<String, Integer> kinds = new TreeMap<>();
        Map<String, String> loose = new TreeMap<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int floors = 0;
        for (int x = x0 - radius; x <= x0 + radius; x++) {
            for (int z = z0 - radius; z <= z0 + radius; z++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
                if (chunk == null) continue;
                int top = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x & 15, z & 15) - 8;
                BlockState below = null;
                for (int y = level.getMinY(); y <= top; y++) {
                    BlockState state = chunk.getBlockState(pos.set(x, y, z));
                    if (below != null && below.isSolidRender() && state.getCollisionShape(level, pos).isEmpty()) floors++;
                    boolean again = below != null && below.is(state.getBlock());
                    below = state;
                    if (state.isAir() || again) continue;
                    String name = name(state);
                    if (!PLANT.matcher(name).matches() && !name.endsWith("_leaves") && !name.contains("mushroom") && !name.equals("spore_blossom")
                            && !name.contains("azalea") && !name.equals("torchflower")) continue;
                    kinds.merge(name, 1, Integer::sum);
                    if (!name.endsWith("_leaves") && WatercourseTrees.loose(level, state, pos)) loose.putIfAbsent(name, pos.toShortString().replace(",", ""));
                }
            }
        }
        reply(source, "flora caves: " + floors + " floors, " + kinds.entrySet().stream().sorted(Comparator.comparingInt(entry -> -entry.getValue()))
                .map(entry -> entry.getKey() + " " + entry.getValue()).collect(Collectors.joining(", ")) + "; loose " + loose);
        return floors;
    }

    private static String name(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
