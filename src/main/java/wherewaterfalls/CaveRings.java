package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.UndergroundFeature.Column;
import wherewaterfalls.UndergroundRiver.Drop;
import wherewaterfalls.UndergroundRiver.Hall;
import wherewaterfalls.UndergroundRiver.Way;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Rings of rock that lie in the halls of underground rivers, half sunk in the ground or in the lake. {@link RockRings} draws them.
 *
 * <p>They are chosen from the finished plan of a river and change nothing else about it. Every column they cross holds
 * one band of rock, as it does under a natural bridge, so the carver and the audit treat both alike. They keep clear of
 * falls, of the river's own way, of galleries and of chests.
 */
final class CaveRings {
    private static final long SALT = 0x4361766552696E67L;
    private static final int NONE = Integer.MIN_VALUE;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** The smallest hall that gets any, and how likely one gets a first, a second and a third by its size. */
    private static final double LEAST_HALL = 9;
    private static final double[] CHANCE = {0.7, 0.4, 0.2};
    private static final int TRIES = 120;
    /** How far any ring stays from water that falls. */
    private static final double CLEAR = 5;
    /** Rock over a hall that no watercourse is expected to cut through. */
    private static final int DEEP = 26;

    static final LongAdder NANOS = new LongAdder();
    static final LongAdder PLACED = new LongAdder();

    private enum Form {
        LEANING("Ring of rock in the ground"),
        REEF("Ring of rock in the lake");

        final String name;

        Form(String name) {
            this.name = name;
        }
    }

    /** One of them: its middle, its radius, the hall it is in and what it is made of. */
    private record Ring(Form form, boolean broken, double x, double y, double z, double radius, int hall, Block rock) {}

    private final List<Ring> rings = new ArrayList<>();
    /** The lowest and the highest block of rock of each column. */
    private final Long2LongOpenHashMap bands = new Long2LongOpenHashMap();
    /** Which ring each column belongs to. */
    private final Long2IntOpenHashMap owners = new Long2IntOpenHashMap();

    private CaveRings() {}

    /** Gives a finished river its rings. */
    static UndergroundRiver place(UndergroundRiver river, WatercourseTerrain terrain, UndergroundPlanner planner) {
        long start = System.nanoTime();
        CaveRings found = new CaveRings();
        double common = terrain.settings().common(Setting.ROCK_RINGS, Setting.ROCK_RINGS_COMMON);
        for (int i = 0; i < river.halls.size(); i++) {
            if (river.treasure != null && river.treasure.hall() == i) continue;
            Hall hall = river.halls.get(i);
            double size = hall.rim().radius();
            var random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ SALT, i, 0));
            var place = new Place(river, hall, i, terrain, planner, new Long2ObjectOpenHashMap<>(), near(river, hall), ways(river, hall));
            for (double chance : CHANCE) {
                var own = random.split();
                if (size < LEAST_HALL || random.nextDouble() > chance * Math.min(1, size / 20) * common) continue;
                boolean done = false;
                Form first = own.nextDouble() < 0.35 ? Form.LEANING : Form.REEF;
                Form[] kinds = {first, first == Form.REEF ? Form.LEANING : Form.REEF};
                for (Form form : kinds) for (int tries = 0; tries < TRIES && !done; tries++) done = place.add(found, form, own.split());
            }
        }
        river.rings = found;
        PLACED.add(found.rings.size());
        NANOS.add(System.nanoTime() - start);
        return river;
    }

    /** Whether one stands in a hall. */
    boolean stand(int hall) {
        return rings.stream().anyMatch(ring -> ring.hall == hall);
    }

    static boolean same(CaveRings a, CaveRings b) {
        return a == b || a != null && b != null && a.rings.equals(b.rings) && a.bands.equals(b.bands);
    }

    /** A column of a river with the rock of a ring that crosses it. */
    Column across(Column column, int x, int z) {
        long key = WatercourseTerrain.key(x, z);
        if (!bands.containsKey(key) || column.low() != NONE || column.behind() != NONE) return column;
        long band = bands.get(key);
        int low = Math.max((int) (band >> 32), column.floor() + 1);
        int high = Math.min((int) band, column.roof());
        return high < low ? column : column.crossed(low, high, false);
    }

    /** The rock of the ring at a block, or null where there is none. Each has one of its own, or it would be lost in front of its hall. */
    BlockState rock(int x, int y, int z) {
        long key = WatercourseTerrain.key(x, z);
        if (!bands.containsKey(key)) return null;
        long band = bands.get(key);
        if (y < (int) (band >> 32) || y > (int) band) return null;
        Block rock = rings.get(owners.get(key)).rock;
        boolean moss = rock == Blocks.STONE && y == (int) band && UndergroundRiver.noise(SALT, x / 3.0, y, z / 3.0) > -0.1;
        return (moss ? Blocks.MOSS_BLOCK : rock).defaultBlockState();
    }

    /** Of the rocks that suit a hall, the one that is least seen around a place. */
    private static Block stone(UndergroundRiver river, Ring ring) {
        var look = river.look(ring.hall);
        Block[] fitting = switch (look.theme()) {
            case LIMESTONE -> new Block[]{Blocks.TUFF, Blocks.CALCITE, Blocks.DRIPSTONE_BLOCK};
            case LUSH -> new Block[]{Blocks.STONE};
            case CRYSTAL -> new Block[]{Blocks.CALCITE, Blocks.SMOOTH_BASALT};
            case DEEP, HOT_SPRING -> new Block[]{Blocks.CALCITE, Blocks.TUFF};
            case ICE -> new Block[]{Blocks.TUFF, Blocks.ANDESITE};
            case LAVA -> new Block[]{Blocks.TUFF, Blocks.SMOOTH_BASALT, Blocks.BLACKSTONE};
            case SULFUR -> new Block[]{Blocks.TUFF, Blocks.CALCITE};
        };
        Block best = fitting[0];
        int least = Integer.MAX_VALUE;
        for (Block block : fitting) {
            int seen = 0;
            for (int i = 0; i < 96; i++) {
                double angle = i * RockRings.FULL / 16;
                int x = block(ring.x + Math.cos(angle) * (ring.radius + 6));
                int z = block(ring.z + Math.sin(angle) * (ring.radius + 6));
                if (look.rock(river.key, x, block(ring.y) - 6 + 3 * (i / 16), z, Blocks.STONE.defaultBlockState()).is(block)) seen++;
            }
            if (seen < least) {
                least = seen;
                best = block;
            }
        }
        return best;
    }

    private static int[][] near(UndergroundRiver river, Hall hall) {
        int reach = (int) hall.rim().reach() + 12;
        return river.pointsNear(block(hall.x()) - reach, block(hall.z()) - reach, block(hall.x()) + reach, block(hall.z()) + reach);
    }

    private static List<Way> ways(UndergroundRiver river, Hall hall) {
        int reach = (int) hall.rim().reach() + 12;
        return river.waysNear(block(hall.x()) - reach, block(hall.z()) - reach, block(hall.x()) + reach, block(hall.z()) + reach);
    }

    private static int block(double value) {
        return (int) Math.floor(value);
    }

    /** Looks for room in one hall. */
    private record Place(UndergroundRiver river, Hall hall, int index, WatercourseTerrain terrain, UndergroundPlanner planner,
                         Long2ObjectOpenHashMap<Optional<Column>> known, int[][] near, List<Way> ways) {
        Column column(int x, int z) {
            return known.computeIfAbsent(WatercourseTerrain.key(x, z),
                    key -> Optional.ofNullable(UndergroundFeature.planned(river, near, ways, x, z))).orElse(null);
        }

        boolean open(int x, int z) {
            Column column = column(x, z);
            return column != null && !column.solid();
        }

        /** The ground or the bed of a place, or {@link #NONE} in the rock around the hall. */
        int floor(double px, double pz) {
            return open(block(px), block(pz)) ? column(block(px), block(pz)).floor() : NONE;
        }

        boolean wet(double px, double pz) {
            return open(block(px), block(pz)) && column(block(px), block(pz)).wet();
        }

        /** Whether a block lies in the rock around the open space of the hall. */
        boolean rock(int x, int y, int z) {
            Column column = column(x, z);
            return column == null || column.solid() || y <= column.floor() || y > column.roof();
        }

        boolean add(CaveRings all, Form form, SplittableRandom random) {
            int pool = hall.pool();
            double angle = RockRings.FULL * random.nextDouble();
            double wide = hall.rim().at(angle);
            double radius = 3.5 + Math.max(0, Math.min(8.5, 0.32 * hall.rim().radius()) - 3.5) * random.nextDouble();
            double share = form == Form.REEF ? Math.max(0, hall.lakeAt(angle) / wide - (radius + 1) / wide) * Math.sqrt(random.nextDouble())
                    : 0.2 + 0.65 * random.nextDouble();
            double x = hall.x() + Math.cos(angle) * wide * share;
            double z = hall.z() + Math.sin(angle) * wide * share;
            int floor = floor(x, z);
            if (floor == NONE || wet(x, z) != (form == Form.REEF)) return false;
            double tilt = form == Form.REEF ? 0.08 * random.nextDouble() : 0.15 + 0.3 * random.nextDouble();
            double y = form == Form.REEF ? pool + 0.7 : floor + 0.5 + radius * Math.sin(tilt) * (0.1 + 0.3 * random.nextDouble());
            if (crowded(x, z, radius)) return false;
            for (Ring other : all.rings) if (other.hall == index && Math.hypot(other.x - x, other.z - z) < other.radius + radius + 7) return false;

            var drawn = new RockRings(random.split());
            boolean broken = random.nextDouble() < 0.4;
            double gap = RockRings.FULL * random.nextDouble();
            double open = broken ? 0.16 + 0.3 * random.nextDouble() : 0;
            drawn.at(x, y, z, radius, tilt).ring(gap, open, form == Form.REEF ? 1.5 : 1);
            if (broken && form == Form.LEANING) {
                double[] at = drawn.point(gap);
                drawn.fallen(at[0], at[2], 4, this::floor);
            }
            if (form == Form.REEF) ground(drawn.blocks);
            if (drawn.settle((bx, by, bz) -> rock(bx, by, bz)) < 0.9) return false;
            Long2LongOpenHashMap bands = bands(drawn.blocks, form, floor);
            if (bands == null || cut(x, y + radius, z, radius)) return false;
            var ring = new Ring(form, broken, x, y, z, radius, index, null);
            for (long key : bands.keySet()) all.owners.put(key, all.rings.size());
            all.bands.putAll(bands);
            all.rings.add(new Ring(form, broken, x, y, z, radius, index, stone(river, ring)));
            return true;
        }

        /** Carries what lies in the lake down to its bed. */
        private void ground(Long2ObjectOpenHashMap<IntArrayList> blocks) {
            for (long key : blocks.keySet().toLongArray()) {
                int x = (int) (key >> 32);
                int z = (int) key;
                if (!open(x, z)) continue;
                int low = Integer.MAX_VALUE;
                for (int y : blocks.get(key)) low = Math.min(low, y);
                for (int y = column(x, z).floor() + 1; y < low; y++) RockArcs.put(blocks, x, y, z);
            }
        }

        /** Whether falling water, a way in or a chest lies close to a ring, or water comes in from above. */
        private boolean crowded(double x, double z, double radius) {
            for (Drop drop : river.drops) {
                for (int lip : new int[]{drop.firstLip(), drop.lip()}) {
                    if (Math.hypot(river.points.x[lip] - x, river.points.z[lip] - z)
                            < river.points.half[lip] + CLEAR + 0.2 * drop.height() + radius) return true;
                }
            }
            for (var spring : river.springs) if (Math.hypot(spring.x() + 0.5 - x, spring.z() + 0.5 - z) < radius * 1.3 + 4) return true;
            for (var shaft : river.shafts) if (Math.hypot(shaft.x() - x, shaft.z() - z) < shaft.rim().reach() + radius * 1.3 + 2) return true;
            for (var form : river.forms) if (form.near(x, z, radius * 1.3 + 3)) return true;
            for (var find : river.finds) if (find.away(x, z) < radius * 1.3 + 4) return true;
            for (var room : river.rooms) if (room.away(x, z) < radius * 1.3 + 3) return true;
            for (Way way : ways) {
                for (int i = 0; i < way.size(); i++) {
                    if (Math.hypot(way.x()[i] - x, way.z()[i] - z) < way.half()[i] + radius * 1.3 + 2) return true;
                }
            }
            return river.inflow != null && river.inflow.away(x, z) < radius * 1.3 + 10;
        }

        /** The rock as one band for each column, or null where it would be in the way or doesn't look like its form. */
        private Long2LongOpenHashMap bands(Long2ObjectOpenHashMap<IntArrayList> blocks, Form form, int ground) {
            Long2LongOpenHashMap bands = new Long2LongOpenHashMap();
            var whole = new Long2ObjectOpenHashMap<IntArrayList>();
            int pool = hall.pool();
            int seen = 0;
            for (long key : blocks.keySet().toLongArray()) {
                int x = (int) (key >> 32);
                int z = (int) key;
                if (!open(x, z)) continue;
                Column column = column(x, z);
                if (column.behind() != NONE || column.low() != NONE || column.outside() || column.sunk()) return null;
                for (int[] side : SIDES) {
                    Column beside = column(x + 2 * side[0], z + 2 * side[1]);
                    if (beside != null && !beside.solid() && beside.wet() && beside.water() != pool) return null;
                }
                int low = NONE;
                int high = NONE;
                int from = NONE;
                int last = NONE;
                for (int y : blocks.get(key)) {
                    if (y <= column.floor() || y > column.roof()) continue;
                    // One band has to do: of a ring and a piece of it on the ground below, the thicker one stays.
                    if (from == NONE || y > last + 3) from = y;
                    last = y;
                    if (low == NONE || from == low || last - from >= high - low) {
                        low = from;
                        high = last;
                    }
                }
                if (low == NONE) continue;
                // It lies on the ground or in the shallows: where either falls away, it would hang over them.
                if (form == Form.LEANING && (column.floor() < ground - 3 || column.wet() && low > pool + 1)) return null;
                if (form == Form.LEANING && column.wet()) low = column.floor() + 1;
                if (column.wet()) {
                    if (column.water() != pool) return null;
                    // Nothing hangs right over the water.
                    if (low > pool && low <= pool + 2) low = pool;
                    if (low <= pool && UndergroundFeature.onItsWay(river, x, z)) return null;
                }
                seen++;
                bands.put(key, (long) low << 32 | high & 0xFFFFFFFFL);
                for (int y = low; y <= high; y++) RockArcs.put(whole, x, y, z);
            }
            if (seen < 12) return null;
            var check = new RockRings(new SplittableRandom(0));
            check.blocks.putAll(whole);
            int size = whole.values().stream().mapToInt(IntArrayList::size).sum();
            // All but crumbs has to hold on to the hall as it is carved.
            if (check.settle((bx, by, bz) -> touches(bx, by, bz)) < 1
                    || check.blocks.values().stream().mapToInt(IntArrayList::size).sum() < 0.94 * size) return null;
            bands.clear();
            check.blocks.forEach((Long key, IntArrayList heights) ->
                    bands.put((long) key, (long) heights.getInt(0) << 32 | heights.getInt(heights.size() - 1) & 0xFFFFFFFFL));
            return bands;
        }

        private boolean touches(int x, int y, int z) {
            if (rock(x, y - 1, z) || rock(x, y + 1, z)) return true;
            for (int[] side : SIDES) if (rock(x + side[0], y, z + side[1])) return true;
            return false;
        }

        /** Whether a watercourse of the surface may cut through the rock around it. */
        private boolean cut(double x, double top, double z, double radius) {
            int high = block(top) + 3;
            if (UndergroundPlanner.ground(terrain, x, z) - high > DEEP) return false;
            List<int[]> spots = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                spots.add(new int[]{block(x + radius * Math.cos(i * Math.PI / 4)), block(z + radius * Math.sin(i * Math.PI / 4)), high});
            }
            return planner.surface().crosses(spots);
        }

        /** A place in the hall that sees a ring, as x, y, z, yaw and pitch. */
        String view(Ring ring) {
            double best = 0;
            String view = "";
            for (int i = 0; i < 24; i++) {
                double angle = i * Math.PI / 12;
                for (int up = -3; up <= 7; up += 2) {
                    double y = Math.max(ring.y + up, hall.pool() + 3);
                    for (double away = ring.radius + 14; away > ring.radius + 5; away -= 1.5) {
                        double x = ring.x + Math.cos(angle) * away;
                        double z = ring.z + Math.sin(angle) * away;
                        boolean clear = true;
                        for (int side = -2; side <= 2 && clear; side++) {
                            int ex = block(x - Math.sin(angle) * side);
                            int ez = block(z + Math.cos(angle) * side);
                            clear = open(ex, ez) && !rock(ex, block(y), ez) && column(ex, ez).roof() > y + 3 && column(ex, ez).spill() == NONE;
                        }
                        for (double s = 0; s <= away && clear; s += 1) {
                            int bx = block(x - Math.cos(angle) * s);
                            int bz = block(z - Math.sin(angle) * s);
                            int by = block(y + (ring.y - y) * s / away);
                            clear = open(bx, bz) && !rock(bx, by, bz) && (s > 2 || !rock(bx, by + 1, bz));
                            if (away - s < ring.radius * 1.3 + 2) break;
                        }
                        double worth = away + 0.7 * Math.abs(up);
                        if (!clear || worth <= best) continue;
                        best = worth;
                        view = String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", x, y - 1.6, z,
                                Math.toDegrees(Math.atan2(Math.cos(angle), -Math.sin(angle))), Math.toDegrees(Math.atan2(y - ring.y, away)));
                    }
                }
            }
            return view.isEmpty() ? String.format(Locale.ROOT, "%.1f %.1f %.1f 0 60", ring.x, ring.y + 3, ring.z) : view;
        }
    }

    // --- the command ---

    /** {@code caves [radius]} under {@code /wwf arcs}: the same for the halls of underground rivers. */
    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("caves").executes(context -> list(context.getSource(), 512))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 2048))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))));
    }

    private static int list(CommandSourceStack source, int radius) {
        double x = source.getPosition().x;
        double z = source.getPosition().z;
        var planner = UndergroundPlanner.of(source.getLevel());
        int cell = UndergroundPlanner.CELL;
        record Found(UndergroundRiver river, Ring ring) {}
        List<Found> found = new ArrayList<>();
        int halls = 0;
        for (int cx = Math.floorDiv(block(x) - radius, cell); cx <= Math.floorDiv(block(x) + radius, cell); cx++) {
            for (int cz = Math.floorDiv(block(z) - radius, cell); cz <= Math.floorDiv(block(z) + radius, cell); cz++) {
                UndergroundRiver river = planner.cell(cx, cz).orElse(null);
                if (river == null) continue;
                halls += river.halls.size();
                for (Ring ring : river.rings.rings) {
                    if (Math.abs(ring.x - x) <= radius && Math.abs(ring.z - z) <= radius) found.add(new Found(river, ring));
                }
            }
        }
        found.sort(Comparator.comparingDouble(one -> Math.hypot(one.ring.x - x, one.ring.z - z)));
        for (Found one : found) {
            Ring ring = one.ring;
            Hall hall = one.river.halls.get(ring.hall);
            var place = new Place(one.river, hall, ring.hall, null, planner, new Long2ObjectOpenHashMap<>(), near(one.river, hall), ways(one.river, hall));
            reply(source, String.format(Locale.ROOT, "%s in a cave at %d %d %d: %d wide%s, %s", ring.form.name, block(ring.x), block(ring.y),
                    block(ring.z), Math.round(2 * ring.radius), ring.broken ? ", broken" : "", hall.theme().name().toLowerCase(Locale.ROOT)));
            reply(source, "  /tp @s " + place.view(ring));
        }
        reply(source, String.format(Locale.ROOT, "%d rock rings in caves within %d blocks, %d halls", found.size(), radius, halls));
        return found.size();
    }

    static String cost() {
        return String.format(Locale.ROOT, "Rock rings in caves: %d in %.0f ms", PLACED.sum(), NANOS.sum() / 1.0e6);
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
