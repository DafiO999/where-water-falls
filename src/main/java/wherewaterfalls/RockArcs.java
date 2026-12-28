package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.WatercourseShape.Step;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * Rings of weathered rock that lie by the water: half sunk in the ground, or in a pool and just through its surface. Some
 * have broken, and what fell from them lies beside them. {@link RockRings} draws each from its own seed, so no two are
 * alike.
 *
 * <p>They are only something to look at. None comes near falling water, and none holds any water back. A ring is planned
 * from the shapes alone, once for a whole course, and every chunk builds its own share.
 */
final class RockArcs {
    private static final long SALT = 0x526F636B41726373L;
    /** The lowest fall that draws rings to it. */
    private static final int LEAST_DROP = 4;
    /** How likely a fall has a ring near it, and a great fall its first and second one. */
    private static final double AT_FALL = 0.32;
    private static final double[] AT_GREAT = {0.8, 0.45};
    /** The most rings of one course, and how far apart they lie. */
    private static final int MOST = 3;
    private static final int APART = 36;
    /** Places tried for each. */
    private static final int TRIES = 18;
    /** How far any ring stays from water that falls. */
    private static final int CLEAR = 5;
    /** The furthest a ring reaches from its middle. */
    private static final int REACH = 17;
    /** How deep under a ring rock is still laid. */
    private static final int FOOTING = 3;
    /** How far the ground falls away under one that leans in it, at the most. */
    private static final int SLOPE = 2;
    private static final int DRY = Integer.MIN_VALUE;

    private RockArcs() {}

    /** How a ring lies. */
    private enum Form {
        /** One side of it in the ground. */
        LEANING("Ring of rock in the ground"),
        /** In the water, just through its surface. */
        REEF("Ring of rock in the water");

        final String name;

        Form(String name) {
            this.name = name;
        }
    }

    /**
     * One ring.
     *
     * @param y      the ground or the water it lies in
     * @param high   how far its middle lies above that
     * @param blocks the heights of its rock in each column, lowest first
     */
    private record Arc(Form form, boolean broken, int x, int y, int z, int across, int high, WatercourseTheme theme,
                       long course, Long2ObjectOpenHashMap<IntArrayList> blocks) {
        boolean meets(int minX, int minZ, int maxX, int maxZ) {
            return x - REACH <= maxX && x + REACH >= minX && z - REACH <= maxZ && z + REACH >= minZ;
        }
    }

    /** The rings of one course, kept with its shape. */
    static final class Group {
        private final List<Arc> arcs;

        private Group(List<Arc> arcs) {
            this.arcs = arcs;
        }

        static boolean same(Group a, Group b) {
            return a.arcs.equals(b.arcs);
        }
    }

    /** Whether a ring lies close to a place. */
    static boolean near(Group group, int x, int z) {
        return group.arcs.stream().anyMatch(arc -> Math.hypot(arc.x - x, arc.z - z) < REACH + 6);
    }

    // --- planning ---

    static Group of(WatercoursePlanner planner, WatercourseShape shape) {
        Group found = shape.rockArcs;
        if (found != null) return found;
        // Planned without a lock, as this may ask for other courses. Two threads come to the same rings.
        long start = System.nanoTime();
        found = new Group(plan(planner, shape.cherry == null ? shape : shape.cherry.old));
        if (shape.cherry != null) found = new Group(found.arcs.stream().filter(arc -> !shape.cherry.near(arc.x, arc.z, 24)).toList());
        WatercoursePlanner.Stats.ARCS.add(System.nanoTime() - start);
        shape.rockArcs = found;
        return found;
    }

    private static List<Arc> plan(WatercoursePlanner planner, WatercourseShape shape) {
        // The view along a cliff river stays open, and a river that was already there stays as it is.
        if (shape.cliff != null || shape.reworked() || shape.alone || shaped(shape) || !planner.settings().on(Setting.ARCHES)) return List.of();
        long seed = WatercoursePlanner.mix(planner.terrain().seed() ^ SALT ^ shape.course.cell().salt(), shape.course.cell().x(),
                shape.course.cell().z());
        var random = new SplittableRandom(seed);
        List<Integer> wanted = new ArrayList<>();
        if (shape.great != null) {
            for (double chance : AT_GREAT) if (random.nextDouble() < chance) wanted.add(-1);
        } else {
            for (Step step : shape.steps) if (step.drop() >= LEAST_DROP && random.nextDouble() < AT_FALL) wanted.add(step.index());
        }
        if (wanted.isEmpty()) return List.of();
        Place place = new Place(shape, List.of(shape), planner.terrain(), planner);
        List<Arc> arcs = new ArrayList<>();
        for (int step : wanted) {
            var own = random.split();
            for (int tries = 0; tries < TRIES && arcs.size() < MOST; tries++) {
                Arc arc = place.by(step, own.split());
                if (arc == null || !Wanted.at(planner.settings(), Setting.ARCHES_COMMON, seed, step, 0) || arcs.stream().anyMatch(other -> Math.hypot(other.x - arc.x, other.z - arc.z) < APART)) continue;
                arcs.add(arc);
                break;
            }
        }
        return List.copyOf(arcs);
    }

    /** Whether a course belongs to one of the big falls that shape the land around them, where no ring has room. */
    private static boolean shaped(WatercourseShape shape) {
        return shape.tiered != null || shape.spiral != null || shape.colossal != null || shape.circle != null || shape.twin != null
                || shape.keyhole != null || shape.sea != null;
    }

    /** Looks for room for the rings of a course. */
    private record Place(WatercourseShape shape, List<WatercourseShape> shapes, WatercourseTerrain terrain, WatercoursePlanner planner) {
        /** The level of the water a course has or makes in a column, or {@link #DRY}. */
        private int water(int x, int z) {
            int level = DRY;
            double least = 0;
            for (WatercourseShape other : shapes) {
                WatercourseShape.Probe probe = other.nearest(x, z);
                if (probe == null || probe.inside() > least) continue;
                least = probe.inside();
                int great = other.great == null ? DRY : other.great.water(x, z);
                level = great != DRY ? great : probe.source() ? other.source == null ? DRY : other.source.level
                        : other.spot(probe.index(), x, z, probe.inside()).level();
            }
            return level;
        }

        /** Whether all water around a place lies at one level, so none falls there. */
        private int calm(double x, double z, double reach, int apart) {
            int level = DRY;
            int r = (int) Math.ceil(reach);
            for (int dx = -r; dx <= r; dx += apart) {
                for (int dz = -r; dz <= r; dz += apart) {
                    if (dx * dx + dz * dz > r * r) continue;
                    int here = water((int) Math.floor(x) + dx, (int) Math.floor(z) + dz);
                    if (here == DRY) continue;
                    if (level != DRY && level != here) return Integer.MAX_VALUE;
                    level = here;
                }
            }
            return level;
        }

        /** The finished ground of a column, under its water. */
        private int ground(double px, double pz) {
            int x = (int) Math.floor(px);
            int z = (int) Math.floor(pz);
            // Without coves, basins and hot pools, which take long to work out: they are looked at where it counts.
            Column column = WatercourseFeature.shaped(shapes, terrain, x, z);
            if (column.kind() == Kind.WATER) return column.recessed() ? DRY : column.bed();
            int floor = terrain.floor(x, z);
            if (column.kind() != Kind.BANK) return floor;
            return WatercourseBanks.cut(column, WatercourseBanks.raise(column, floor));
        }

        /** A ring by a fall of the course's own path or, for {@code step} below 0, by a great one. */
        Arc by(int step, SplittableRandom random) {
            Form form = form(random.nextDouble());
            double roll = random.nextDouble();
            double radius = 4 + 4.2 * roll * Math.sqrt(roll);
            double side = random.nextBoolean() ? 1 : -1;
            double x;
            double z;
            if (step < 0) {
                var site = shape.great.site;
                double angle = RockRings.FULL * random.nextDouble();
                double far = site.radius() * (random.nextDouble() < 0.6 ? 0.75 * Math.sqrt(random.nextDouble()) : 1.1 + 0.8 * random.nextDouble());
                x = site.x() + Math.cos(angle) * far;
                z = site.z() + Math.sin(angle) * far;
            } else {
                int along = step + (random.nextDouble() < 0.8 ? 6 + random.nextInt(24) : -8 - random.nextInt(14));
                if (along < 4 || along >= shape.length() - 14) return null;
                double out = Math.atan2(shape.zs[along + 2] - shape.zs[along - 2], shape.xs[along + 2] - shape.xs[along - 2]) + side * Math.PI / 2;
                double half = shape.half[along];
                // A brook has no room for one in its water.
                if (half < radius + 1) form = Form.LEANING;
                double off = form == Form.REEF ? Math.max(0, half - radius) * random.nextDouble() : half + radius + 6 * random.nextDouble();
                x = shape.xs[along] + Math.cos(out) * off;
                z = shape.zs[along] + Math.sin(out) * off;
            }
            // What the course itself says comes first, before anything has to be known about others around it.
            if (!level(x, z, radius)) return null;
            int middleX = (int) Math.floor(x);
            int middleZ = (int) Math.floor(z);
            long start = System.nanoTime();
            var around = planner.shapesTouching(middleX - REACH, middleZ - REACH, middleX + REACH, middleZ + REACH);
            WatercoursePlanner.Stats.ARC_NEIGHBOURS.add(System.nanoTime() - start);
            if (RiverPonds.near(around, middleX, middleZ, (int) radius + 4)) return null;
            for (WatercourseShape other : around) {
                if (shaped(other) || other.slide != null && other.slide.near(middleX, middleZ) > 0
                        || PunchbowlFalls.near(other, middleX, middleZ) > 0) return null;
            }
            return new Place(shape, around, terrain, planner).laid(form, x, z, radius, random);
        }

        private static Form form(double roll) {
            return roll < 0.35 ? Form.LEANING : Form.REEF;
        }

        /** Whether there is water by a ring, all of it at one level. */
        private boolean level(double x, double z, double radius) {
            // Roughly: once the place is found to suit, all of it is looked at.
            int level = calm(x, z, 1.3 * radius + CLEAR, 3);
            return level != DRY && level != Integer.MAX_VALUE;
        }

        /** A ring laid at such a place once all water around is known, or null where the ground doesn't suit it. */
        private Arc laid(Form form, double x, double z, double radius, SplittableRandom random) {
            int level = calm(x, z, 1.3 * radius + CLEAR, 1);
            if (level == DRY || level == Integer.MAX_VALUE) return null;
            int middleX = (int) Math.floor(x);
            int middleZ = (int) Math.floor(z);
            boolean wet = water(middleX, middleZ) != DRY;
            int ground = ground(x, z);
            if (ground == DRY || Math.abs(ground - level) > 9 || wet != (form == Form.REEF)) return null;
            WatercourseShape.Probe probe = shape.nearest(middleX, middleZ);
            if (probe == null || HotSprings.column(shapes, terrain, middleX, middleZ) != null) return null;

            for (int i = 0; i < 8 && form == Form.LEANING; i++) {
                double px = x + radius * Math.cos(i * Math.PI / 4);
                double pz = z + radius * Math.sin(i * Math.PI / 4);
                int land = ground(px, pz);
                if (land < ground - SLOPE || land > ground + 4 || water((int) Math.floor(px), (int) Math.floor(pz)) != DRY) return null;
            }

            var drawn = new RockRings(random.split());
            boolean broken = random.nextDouble() < 0.4;
            double gap = RockRings.FULL * random.nextDouble();
            double open = broken ? 0.16 + 0.3 * random.nextDouble() : 0;
            int foot = wet ? level : ground;
            double y = level + 0.7;
            if (form == Form.REEF) {
                drawn.at(x, y, z, radius, 0.08 * random.nextDouble()).ring(gap, open, 1.5);
            } else {
                double tilt = 0.15 + 0.3 * random.nextDouble();
                y = ground + 0.5 + radius * Math.sin(tilt) * (0.1 + 0.3 * random.nextDouble());
                drawn.at(x, y, z, radius, tilt).ring(gap, open, 1);
            }
            if (broken && form == Form.LEANING) {
                double[] at = drawn.point(gap);
                drawn.fallen(at[0], at[2], 4, this::ground);
            }
            var lands = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
            if (form == Form.REEF) {
                int dry = 0;
                for (long key : drawn.blocks.keySet().toLongArray()) {
                    if (water((int) (key >> 32), (int) key) == DRY && ++dry > drawn.blocks.size() / 5) return null;
                    int bed = land(lands, key);
                    if (bed == DRY || bed < level - 5) return null;
                    for (int by = bed; by <= level; by++) put(drawn.blocks, (int) (key >> 32), by, (int) key);
                }
            }
            if (drawn.settle((bx, by, bz) -> by <= land(lands, WatercourseTerrain.key(bx, bz))) < 0.9) return null;
            int seen = 0;
            for (var entry : drawn.blocks.long2ObjectEntrySet()) {
                int land = land(lands, entry.getLongKey());
                int over = entry.getValue().getInt(entry.getValue().size() - 1);
                if (land == DRY) return null;
                // It lies on the ground: where that falls away or the water begins, it would stand on legs.
                if (form == Form.LEANING && (land < foot - SLOPE || water((int) (entry.getLongKey() >> 32), (int) entry.getLongKey()) != DRY)) return null;
                if (over > land) seen++;
            }
            if (seen < 12) return null;
            return new Arc(form, broken, middleX, foot, middleZ, (int) Math.round(2 * radius), (int) Math.round(Math.max(1, y - foot)),
                    shape.theme[probe.index()], shape.course.cell().key(), drawn.blocks);
        }

        private int land(it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap known, long key) {
            return known.computeIfAbsent(key, at -> ground((int) (key >> 32) + 0.5, (int) key + 0.5));
        }

    }

    static void put(Long2ObjectOpenHashMap<IntArrayList> blocks, int x, int y, int z) {
        IntArrayList column = blocks.computeIfAbsent(WatercourseTerrain.key(x, z), key -> new IntArrayList());
        if (!column.contains(y)) column.add(y);
    }

    // --- building ---

    /** Stands the feet of arcs in the water of a chunk's columns, where {@code field[0][0]} lies at x0, z0. */
    static void stand(WatercoursePlanner planner, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        int x1 = x0 + field.length - 1;
        int z1 = z0 + field[0].length - 1;
        for (WatercourseShape shape : shapes) {
            for (Arc arc : of(planner, shape).arcs) {
                if (!arc.meets(x0, z0, x1, z1)) continue;
                arc.blocks.forEach((Long key, IntArrayList heights) -> {
                    int fx = (int) (key >> 32) - x0;
                    int fz = key.intValue() - z0;
                    if (fx < 0 || fz < 0 || fx >= field.length || fz >= field[0].length) return;
                    Column column = field[fx][fz];
                    if (column.kind() != Kind.WATER || column.recessed() || column.shaft() || column.level() > arc.y + 9
                            || heights.getInt(0) > column.level()) return;
                    // The rock that comes through the surface. What stays under it is left out, as a column of rock
                    // has nothing but air above it.
                    int top = heights.getInt(0);
                    for (int y : heights) if (y <= column.level() || y == top + 1) top = y;
                    if (top < column.level()) return;
                    field[fx][fz] = column.with(FallRelief.Face.rock(column.bed() + 1, top, column.level()));
                });
            }
        }
    }

    /** Builds what lies in a chunk of the arcs of some courses, once the courses themselves are carved. */
    static void build(WorldGenLevel level, List<WatercourseShape> shapes, Column[][] field, int x0, int z0) {
        WatercoursePlanner planner = WatercoursePlanner.of(level.getLevel());
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (WatercourseShape shape : shapes) {
            for (Arc arc : of(planner, shape).arcs) {
                if (!arc.meets(x0, z0, x0 + 15, z0 + 15)) continue;
                arc.blocks.forEach((Long key, IntArrayList heights) -> {
                    int x = (int) (key >> 32);
                    int z = key.intValue();
                    if (x < x0 || z < z0 || x > x0 + 15 || z > z0 + 15) return;
                    build(level, arc, field[x - x0 + 1][z - z0 + 1], heights, pos.set(x, 0, z));
                });
            }
        }
    }

    private static void build(WorldGenLevel level, Arc arc, Column column, IntArrayList heights, BlockPos.MutableBlockPos pos) {
        boolean stands = column.kind() == Kind.WATER && column.face() != null;
        int lowest = heights.getInt(0);
        for (int y : heights) lay(level, arc, pos.setY(y), stands && column.face().rock(y));
        if (column.wet() && !stands) return;
        // What an arc stands on may lie a little lower than its plan says.
        int from = stands ? column.bed() + 1 : lowest - FOOTING;
        if (!stands && lowest > arc.y + 1) return;
        int ground = lowest - 1;
        while (ground >= from && !stands && !WatercourseFeature.holds(level.getBlockState(pos.setY(ground)))) ground--;
        if (!stands && ground < from) return;
        for (int y = lowest - 1; y > (stands ? column.bed() : ground); y--) lay(level, arc, pos.setY(y), stands);
    }

    /** Lays one block of an arc where nothing but air, plants or the ground is in its way. */
    private static void lay(WorldGenLevel level, Arc arc, BlockPos.MutableBlockPos pos, boolean sure) {
        BlockState now = level.getBlockState(pos);
        boolean soil = Waterscape.isSoil(now);
        if (!sure && !now.getFluidState().isEmpty() || now.is(BlockTags.LOGS)) return;
        if (!sure && !soil && WatercourseFeature.holds(now)) return;
        level.setBlock(pos, rock(level, arc, pos), Block.UPDATE_CLIENTS);
    }

    /** The rock of an arc: the theme's own, as the falls of its course have it, with moss where the land is wet. */
    private static BlockState rock(WorldGenLevel level, Arc arc, BlockPos pos) {
        long seed = level.getSeed();
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        WatercourseTheme theme = arc.theme;
        var biome = level.getBiome(pos).value();
        BlockState natural = (biome.hasPrecipitation() ? Blocks.STONE : Blocks.SANDSTONE).defaultBlockState();
        boolean moss = WatercourseDecoration.lush(level, theme, pos);
        return switch (theme) {
            case TEMPERATE -> biome.hasPrecipitation() ? TemperateLook.of(seed, arc.course).face(seed, x, y, z, moss) : natural;
            case SAVANNA -> SavannaGround.look(seed, arc.course).rock(x, y, z);
            case TRAVERTINE -> TravertineFalls.face(TravertineFalls.look(seed, arc.course), seed, x, y, z, moss);
            case HOT_SPRING -> Blocks.TUFF.defaultBlockState();
            case ALPINE, GLACIER -> natural;
            default -> theme.face(seed, x, y, z, natural, moss);
        };
    }

    // --- the command ---

    /** {@code /wwf arcs [radius]}: the arcs of rock around the player, nearest first, each with a place to see it from. */
    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("arcs").executes(context -> list(context.getSource(), 512))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 4096))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(CaveRings.command());
    }

    private static int list(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        var planner = WatercoursePlanner.of(source.getLevel());
        List<WatercourseShape> shapes = planner.shapesTouching(x - radius, z - radius, x + radius, z + radius);
        long start = System.nanoTime();
        List<Arc> found = shapes.stream().flatMap(shape -> of(planner, shape).arcs.stream())
                .filter(arc -> Math.abs(arc.x - x) <= radius && Math.abs(arc.z - z) <= radius)
                .sorted(Comparator.comparingDouble(arc -> Math.hypot(arc.x - x, arc.z - z))).toList();
        WatercourseTerrain terrain = planner.terrain();
        double millis = (System.nanoTime() - start) / 1.0e6;
        for (Arc arc : found) {
            double back = 9 + 0.7 * arc.across;
            double side = 0.25 * Math.PI * (arc.x & 7);
            double px = 0;
            double pz = 0;
            int py = Integer.MAX_VALUE;
            // From the side where the land lies lower.
            for (int way = -1; way <= 1; way += 2) {
                double x1 = arc.x + way * Math.cos(side) * back;
                double z1 = arc.z + way * Math.sin(side) * back;
                int high = arc.y + 5 + 3 + arc.high / 2;
                for (int k = 0; k < 4; k++) {
                    high = Math.max(high, terrain.floor((int) (arc.x + (x1 - arc.x) * (0.55 + 0.15 * k)), (int) (arc.z + (z1 - arc.z) * (0.55 + 0.15 * k))) + 5);
                }
                if (high >= py) continue;
                py = high;
                px = x1;
                pz = z1;
            }
            reply(source, String.format(Locale.ROOT, "%s at %d %d %d: %d wide, %d high%s, %s", arc.form.name, arc.x, arc.y, arc.z, arc.across, arc.high, arc.broken ? ", broken" : "",
                    arc.theme.name().toLowerCase(Locale.ROOT)));
            reply(source, String.format(Locale.ROOT, "  /tp @s %.0f %d %.0f %.0f %.0f", px, py, pz,
                    Math.toDegrees(Math.atan2(-(arc.x - px), arc.z - pz)), Math.toDegrees(Math.atan2(py + 1.6 - arc.y - 0.5 * arc.high, back))));
        }
        reply(source, String.format(Locale.ROOT, "%d rock rings within %d blocks on %d courses, planned in %.0f ms", found.size(), radius,
                shapes.size(), millis));
        return found.size();
    }

    /** What planning them has cost so far, for {@code /wwf cost}. */
    static String cost() {
        var arcs = WatercoursePlanner.Stats.ARCS;
        var others = WatercoursePlanner.Stats.ARC_NEIGHBOURS;
        return String.format(Locale.ROOT, "Courses given rock rings: %d in %.0f ms, %.0f ms of it to find %d times what lies around",
                arcs.count(), arcs.millis(), others.millis(), others.count());
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
