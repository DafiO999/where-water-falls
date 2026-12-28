package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.loot.LootTable;
import wherewaterfalls.UndergroundFeature.Column;
import wherewaterfalls.UndergroundRiver.Drop;
import wherewaterfalls.UndergroundRiver.Fall;
import wherewaterfalls.UndergroundRiver.Hall;
import wherewaterfalls.UndergroundRiver.Points;
import wherewaterfalls.UndergroundRiver.Rock;
import wherewaterfalls.UndergroundRiver.Shaft;
import wherewaterfalls.UndergroundRiver.Spring;
import wherewaterfalls.UndergroundRiver.Way;
import wherewaterfalls.settings.Setting;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

/**
 * Leaves chests and barrels in plain sight in the halls of some underground rivers: on an island, beside or behind a
 * fall or on a shelf over the water. What each hall already looks like decides which of
 * these it has, so the places differ as much as the halls do. Only where a lake has no island may one be raised for a
 * chest.
 *
 * <p>They are chosen once the river is finished and change nothing else about it. The rooms of
 * {@link UndergroundTreasure} are the better finds, and hidden; those at side streams are in {@link UndergroundRooms}.
 */
final class UndergroundFinds {
    /** Where a chest stands. */
    enum Place {
        /** On an island in a lake. */
        ISLAND,
        /** In the hollow behind a sheet of water. */
        VEIL,
        /** On rock beside a fall. */
        LEDGE,
        /** On dry rock over the water, away from the falls. */
        SHELF
    }

    /**
     * A chest or barrel in plain sight.
     *
     * @param raised whether its island was raised for it
     * @param ground the ground it stands on
     * @param toX    the direction it faces, and from there the way to the water
     * @param reach  how far it is to the water that way, where the way was levelled, or 0
     * @param shore  the height of that water
     * @param lights which of the eight places around it have a light, a bit for each
     */
    record Find(Place place, boolean raised, int hall, int x, int z, int ground, double toX, double toZ, double reach,
                int shore, int lights) {
        BlockPos chest() {
            return new BlockPos(x, ground + 1, z);
        }

        Direction facing() {
            return Direction.getApproximateNearest(toX, 0, toZ);
        }

        /** How far a place lies from the chest and its way to the water. */
        double away(double px, double pz) {
            double dx = px - x - 0.5;
            double dz = pz - z - 0.5;
            double along = Math.clamp(dx * toX + dz * toZ, 0, reach);
            return Math.hypot(dx - toX * along, dz - toZ * along);
        }
    }

    private static final ResourceKey<LootTable> LOOT = ResourceKey.create(Registries.LOOT_TABLE,
            Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, "chests/underground_find"));
    private static final long SALT = 0x506C61696E536974L;
    private static final long LOOT_SALT = 0x4C6F6F7446696EL;
    private static final long BARREL_SALT = 0x42617272656C73L;
    private static final int NONE = Integer.MIN_VALUE;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] AROUND = {{1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}, {1, -1}};
    /** Share of the rivers with one, two, three, four and more halls that get chests in plain sight. */
    private static final double[] CHANCE = {0.65, 0.8, 0.9, 0.95, 1};
    /** The most treasures of a river, hidden ones included. */
    private static final int MOST = 5;
    /**
     * How likely each place is looked for first, in the order of {@link Place}, and an island to be raised. The last weight stood
     * for the niches of side streams, which have rooms now; it is still drawn, so that all else stays where it was.
     */
    private static final double[] WEIGHT = {8, 5, 2.2, 1.6, 2.4};
    private static final double RAISED = 9;
    /** How far the rock of an island is cut down for a chest and the way up to it. */
    private static final int CUT = 2;
    /** How many places an island is tried at, and the water left between it and the shore. */
    private static final int RAISES = 160;
    private static final double SHOAL = 1.4;
    /** Open blocks over the ground a chest stands on. */
    private static final int ROOM = 4;
    /** How far from lava a chest stands, further than it sets anything on fire. */
    private static final int FIRE = 4;
    /** How far from a skylight a chest stands. */
    private static final int SPREAD = 6;
    /** Places looked at when finding out whether a chest can be walked to. */
    private static final int STEPS = 500;
    /** Rock over a place that no watercourse is expected to cut through. */
    private static final int DEEP = 26;

    private final WatercourseTerrain terrain;
    private final UndergroundPlanner planner;
    private final List<Find> finds = new ArrayList<>();
    private UndergroundRiver river;

    private UndergroundFinds(UndergroundRiver river, WatercourseTerrain terrain, UndergroundPlanner planner) {
        this.river = river;
        this.terrain = terrain;
        this.planner = planner;
    }

    /** The river with chests in plain sight, or as it is if it gets none. */
    static UndergroundRiver place(UndergroundRiver river, WatercourseTerrain terrain, UndergroundPlanner planner) {
        long start = System.nanoTime();
        UndergroundRiver placed = new UndergroundFinds(river, terrain, planner).place();
        UndergroundTreasure.PLAN_NANOS.add(System.nanoTime() - start);
        return placed;
    }

    private UndergroundRiver place() {
        var random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ SALT, 0, 0));
        List<Integer> halls = new ArrayList<>();
        for (int i = 0; i < river.halls.size(); i++) {
            if (river.treasure == null || river.treasure.hall() != i) halls.add(random.nextInt(halls.size() + 1), i);
        }
        int size = Math.min(halls.size(), CHANCE.length);
        if (size == 0 || random.nextDouble() >= CHANCE[size - 1] * terrain.settings().common(Setting.FINDS, Setting.FINDS_COMMON)) return river;
        // Big rivers have more to find, though rarely something in every hall.
        int wanted = switch (size) {
            case 1 -> 1;
            case 2 -> 1 + random.nextInt(2);
            case 3 -> random.nextDouble() < 0.3 ? 3 : 2;
            case 4 -> 2 + random.nextInt(2);
            default -> 3 + random.nextInt(2);
        };
        if (river.treasure != null) wanted = Math.min(wanted, MOST - 1);
        for (int hall : halls) {
            if (finds.size() >= wanted) break;
            Find find = search(hall, random.split());
            if (find != null) finds.add(find);
        }
        return finds.isEmpty() ? river : river.with(river.rocks, finds);
    }

    /** Looks through the kinds of places in an order of its own for every hall and takes the first there is. */
    private Find search(int hall, SplittableRandom random) {
        double[] turn = new double[WEIGHT.length + 1];
        for (int i = 0; i < turn.length; i++) {
            turn[i] = -Math.log(1 - random.nextDouble()) / (i < WEIGHT.length ? WEIGHT[i] : RAISED);
        }
        var ground = new Ground(river, river.halls.get(hall));
        for (int left = turn.length; left > 0; left--) {
            int next = 0;
            for (int i = 1; i < turn.length; i++) if (turn[i] < turn[next]) next = i;
            turn[next] = Double.MAX_VALUE;
            SplittableRandom own = random.split();
            // Nobody swims to an island in lava, behind a sheet of it or up to where it rises.
            if (next == Place.values().length) continue;
            if (river.lava() && next != Place.LEDGE.ordinal() && next != Place.SHELF.ordinal()) continue;
            Find find = next == WEIGHT.length ? raised(hall, own) : switch (Place.values()[next]) {
                case ISLAND -> island(ground, hall, own);
                case VEIL -> veil(ground, hall, own);
                case LEDGE -> ledge(ground, hall, own);
                case SHELF -> shelf(ground, hall, own);
            };
            if (find != null) return find;
        }
        return null;
    }

    // --- the ground of a hall

    /** The columns of a hall as the plan has them, each worked out when it is first asked for. */
    static class Ground {
        private final UndergroundRiver river;
        private final int[][] near;
        private final List<Way> ways;
        private final Long2ObjectOpenHashMap<java.util.Optional<Column>> known = new Long2ObjectOpenHashMap<>();

        Ground(UndergroundRiver river, Hall hall) {
            this(river, block(hall.x()), block(hall.z()), (int) hall.rim().reach() + 30);
        }

        Ground(UndergroundRiver river, int x, int z, int reach) {
            this.river = river;
            near = river.pointsNear(x - reach, z - reach, x + reach, z + reach);
            ways = river.waysNear(x - reach, z - reach, x + reach, z + reach);
        }

        Column column(int x, int z) {
            return known.computeIfAbsent((long) x << 32 | z & 0xFFFFFFFFL, key -> java.util.Optional.ofNullable(made(x, z))).orElse(null);
        }

        Column made(int x, int z) {
            return UndergroundFeature.planned(river, near, ways, x, z);
        }

        boolean open(int x, int z) {
            Column column = column(x, z);
            return column != null && !column.solid();
        }

        boolean wet(int x, int z) {
            Column column = column(x, z);
            return column != null && column.wet();
        }

        /** The height of dry ground, raised where the water beside it needs holding, or {@link #NONE}. */
        int floor(int x, int z) {
            if (!open(x, z) || wet(x, z)) return NONE;
            int floor = column(x, z).floor();
            for (int[] side : SIDES) {
                if (wet(x + side[0], z + side[1])) floor = Math.max(floor, column(x + side[0], z + side[1]).water());
            }
            return column(x, z).roof() < floor + 2 ? NONE : floor;
        }

        /**
         * Whether one can walk to a place from the water without digging, or from a way in where the river is lava.
         *
         * @param not water that leads nowhere, such as a pool in a room, or null
         */
        boolean reached(int x, int z, int floor, BiPredicate<Integer, Integer> not) {
            var seen = new LongOpenHashSet();
            var queue = new ArrayDeque<int[]>();
            queue.add(new int[]{x, z, floor});
            while (!queue.isEmpty() && seen.size() < STEPS) {
                int[] at = queue.poll();
                if (river.lava() && entered(at[0] + 0.5, at[1] + 0.5)) return true;
                for (int[] side : SIDES) {
                    int nx = at[0] + side[0];
                    int nz = at[1] + side[1];
                    if (!seen.add((long) nx << 32 | nz & 0xFFFFFFFFL)) continue;
                    if (wet(nx, nz)) {
                        if (not != null && not.test(nx, nz)) continue;
                        // Out of the water one only climbs onto ground at its surface.
                        if (!river.lava() && column(nx, nz).water() >= at[2]) return true;
                        continue;
                    }
                    int next = floor(nx, nz);
                    if (next == NONE || next < at[2] - 1 || next > at[2] + 3) continue;
                    queue.add(new int[]{nx, nz, next});
                }
            }
            return false;
        }

        private boolean entered(double x, double z) {
            for (Way way : river.ways) {
                for (int i = 0; i < way.size(); i++) if (near(x, z, way.x()[i], way.z()[i], way.half()[i])) return true;
            }
            return false;
        }
    }

    /** The height a chest could stand at in a place, or {@link #NONE} where it has no room or would be in the way. */
    private int stands(Ground ground, int x, int z) {
        int floor = ground.floor(x, z);
        if (floor == NONE) return NONE;
        Column column = ground.column(x, z);
        if (column.low() != NONE || column.behind() != NONE || column.outside() || column.sunk()
                || column.roof() < floor + ROOM) {
            return NONE;
        }
        int level = 0;
        for (int[] at : AROUND) {
            boolean wet = ground.wet(x + at[0], z + at[1]);
            if (wet && (at[0] == 0 || at[1] == 0)) return NONE;
            int beside = ground.floor(x + at[0], z + at[1]);
            if (beside != NONE && Math.abs(beside - floor) <= 1 && ground.column(x + at[0], z + at[1]).behind() == NONE) level++;
        }
        if (level < 4) return NONE;
        if (river.lava()) {
            for (int dx = -FIRE; dx <= FIRE; dx++) {
                for (int dz = -FIRE; dz <= FIRE; dz++) if (ground.wet(x + dx, z + dz)) return NONE;
            }
        }
        return crowded(x + 0.5, z + 0.5) || cut(x, z, floor + ROOM + 1) ? NONE : floor;
    }

    /** Whether a way in, a thin fall or water from the surface comes by. */
    private boolean crowded(double x, double z) {
        for (Way way : river.tunnels()) {
            for (int i = 0; i < way.size(); i++) if (near(x, z, way.x()[i], way.z()[i], way.half()[i] + 1.5)) return true;
        }
        for (Spring spring : river.springs) if (near(x, z, spring.x() + 0.5, spring.z() + 0.5, 3.5)) return true;
        for (UndergroundRooms.Room room : river.rooms) if (room.away(x, z) < 3) return true;
        // Water from the land above often runs in over the edge of a skylight, and spreads where it comes down.
        for (Shaft shaft : river.shafts) if (near(x, z, shaft.x(), shaft.z(), shaft.rim().reach() + SPREAD)) return true;
        return river.inflow != null && river.inflow.away(x, z) < 8;
    }

    /** Whether a watercourse of the surface needs the rock up to a height. */
    private boolean cut(int x, int z, int top) {
        return UndergroundPlanner.ground(terrain, x, z) - top <= DEEP
                && planner.surface().crosses(List.of(new int[]{x, z, top}), river.inflow);
    }

    // --- places a hall already has

    private Find island(Ground ground, int hall, SplittableRandom random) {
        Hall lake = river.halls.get(hall);
        for (Rock rock : river.rocks) {
            if (rock.pillar() || Math.hypot(rock.x() - lake.x(), rock.z() - lake.z()) > lake.rim().reach()) continue;
            Find find = landed(ground, hall, rock, false, random);
            if (find != null) return find;
        }
        return null;
    }

    /** A chest on an island, with a way up from the water: the rock itself stands a block too high to climb out on. */
    private Find landed(Ground ground, int hall, Rock rock, boolean raised, SplittableRandom random) {
        int pool = river.halls.get(hall).pool();
        for (int i = 0; i < 12; i++) {
            double angle = random.nextDouble() * Math.PI * 2;
            double away = rock.radius() * 0.6 * random.nextDouble();
            int x = block(rock.x() + Math.cos(angle) * away);
            int z = block(rock.z() + Math.sin(angle) * away);
            int floor = stands(ground, x, z);
            if (floor <= pool) continue;
            double best = Double.MAX_VALUE;
            double turn = 0;
            double reach = 0;
            double first = random.nextDouble() * Math.PI * 2;
            for (int k = 0; k < 12; k++) {
                double way = first + k * Math.PI / 6;
                double shore = water(ground, x, z, way, rock.radius() * 2 + 3);
                // Room for a step down every block, cut into the rock where it is steep, and no longer than it has to be.
                double spare = shore - (floor - pool) - 1.5;
                if (shore < 2 || spare < -CUT || Math.abs(spare) + k * 0.1 >= best || falls(x + 0.5 + Math.cos(way) * shore,
                        z + 0.5 + Math.sin(way) * shore, 2)) {
                    continue;
                }
                int wx = block(x + 0.5 + Math.cos(way) * shore);
                int wz = block(z + 0.5 + Math.sin(way) * shore);
                if (ground.column(wx, wz).water() != pool) continue;
                best = Math.abs(spare) + k * 0.1;
                turn = way;
                reach = shore;
            }
            if (reach > 0) {
                int stand = Math.max(pool + 1, Math.min(floor, pool + (int) Math.floor(reach - 1.5)));
                if (stand < floor - CUT) continue;
                var find = new Find(Place.ISLAND, raised, hall, x, z, stand, Math.cos(turn), Math.sin(turn), reach, pool,
                        lights(random, Math.cos(turn), Math.sin(turn)));
                UndergroundRiver cut = ground.river.with(ground.river.rocks, List.of(find));
                if (new Ground(cut, river.halls.get(hall)).reached(x, z, stand, null)) return find;
            }
        }
        return null;
    }

    /** How far it is to the water in a direction, over open ground alone, or -1. */
    private static double water(Ground ground, int x, int z, double way, double most) {
        for (double s = 1; s <= most; s += 0.5) {
            int px = block(x + 0.5 + Math.cos(way) * s);
            int pz = block(z + 0.5 + Math.sin(way) * s);
            if (!ground.open(px, pz) || ground.column(px, pz).low() != NONE) return -1;
            if (ground.wet(px, pz)) return s;
        }
        return -1;
    }

    /** Whether water comes down close to a place. */
    private boolean falls(double x, double z, double reach) {
        for (Drop drop : river.drops) {
            int lip = drop.lip();
            if (near(x, z, river.points.x[lip], river.points.z[lip], river.points.half[lip] + 3 + reach)) return true;
        }
        for (Spring spring : river.springs) if (near(x, z, spring.x() + 0.5, spring.z() + 0.5, 1.5 + reach)) return true;
        return false;
    }

    private Find veil(Ground ground, int hall, SplittableRandom random) {
        Points points = river.points;
        for (Drop drop : river.drops) {
            if (drop.hall() != hall || drop.kind() != Fall.VEIL) continue;
            int lip = drop.lip();
            for (int i = 0; i < 16; i++) {
                double back = between(random, 0.5, 3.4);
                double side = points.half[lip] * between(random, -0.85, 0.85);
                int x = block(points.x[lip] - points.dx[lip] * back - points.dz[lip] * side);
                int z = block(points.z[lip] - points.dz[lip] * back + points.dx[lip] * side);
                if (!hollow(ground, x, z) || crowded(x + 0.5, z + 0.5)) continue;
                Direction out = Direction.getApproximateNearest(points.dx[lip], 0, points.dz[lip]);
                int free = 0;
                for (int[] at : AROUND) if (hollow(ground, x + at[0], z + at[1])) free++;
                // Its lid needs room, and whoever opens it a place to stand.
                if (free < 4 || !hollow(ground, x + out.getStepX(), z + out.getStepZ())) continue;
                int floor = ground.column(x, z).ledge();
                if (cut(x, z, drop.upper() + 1)) continue;
                return new Find(Place.VEIL, false, hall, x, z, floor, out.getStepX(), out.getStepZ(), 0, drop.pool(),
                        lights(random, out.getStepX(), out.getStepZ()));
            }
        }
        return null;
    }

    private static boolean hollow(Ground ground, int x, int z) {
        Column column = ground.column(x, z);
        return column != null && !column.solid() && column.behind() != NONE && column.behind() >= column.ledge() + 3;
    }

    private Find ledge(Ground ground, int hall, SplittableRandom random) {
        Points points = river.points;
        List<Drop> falls = river.drops.stream().filter(drop -> drop.hall() == hall && drop.height() >= 5).toList();
        for (int i = 0; i < 30 && !falls.isEmpty(); i++) {
            Drop drop = falls.get(random.nextInt(falls.size()));
            int lip = drop.lip();
            double side = (points.half[lip] + between(random, 2, 7.5)) * (random.nextBoolean() ? 1 : -1);
            double along = between(random, -3, 9);
            int x = block(points.x[lip] + points.dx[lip] * along - points.dz[lip] * side);
            int z = block(points.z[lip] + points.dz[lip] * along + points.dx[lip] * side);
            int floor = stands(ground, x, z);
            if (floor <= drop.pool() || !ground.reached(x, z, floor, null)) continue;
            Find find = facing(ground, Place.LEDGE, hall, x, z, floor, points.x[lip] + points.dx[lip] * 4 - x,
                    points.z[lip] + points.dz[lip] * 4 - z, random);
            if (find != null) return find;
        }
        return null;
    }

    private Find shelf(Ground ground, int hall, SplittableRandom random) {
        Hall lake = river.halls.get(hall);
        for (int i = 0; i < 45; i++) {
            double angle = random.nextDouble() * Math.PI * 2;
            double away = lake.rim().at(angle) * between(random, 0.5, 0.98);
            int x = block(lake.x() + Math.cos(angle) * away);
            int z = block(lake.z() + Math.sin(angle) * away);
            int floor = ground.floor(x, z);
            if (floor < lake.pool() + 2 || floor > lake.pool() + 11 || falls(x + 0.5, z + 0.5, 3)
                    || stands(ground, x, z) == NONE) {
                continue;
            }
            boolean over = false;
            for (int s = 2; s < 10 && !over; s++) {
                over = ground.wet(block(x + 0.5 - Math.cos(angle) * s), block(z + 0.5 - Math.sin(angle) * s));
            }
            if (!over || !ground.reached(x, z, floor, null)) continue;
            Find find = facing(ground, Place.SHELF, hall, x, z, floor, -Math.cos(angle), -Math.sin(angle), random);
            if (find != null) return find;
        }
        return null;
    }

    /** A chest turned as nearly in a direction as leaves room to stand before it, or null where there is none. */
    private static Find facing(Ground ground, Place place, int hall, int x, int z, int floor, double toX, double toZ,
                               SplittableRandom random) {
        int[] best = null;
        for (int[] side : SIDES) {
            int front = ground.floor(x + side[0], z + side[1]);
            if (front == NONE || Math.abs(front - floor) > 1) continue;
            if (best == null || side[0] * toX + side[1] * toZ > best[0] * toX + best[1] * toZ) best = side;
        }
        return best == null ? null : new Find(place, false, hall, x, z, floor, best[0], best[1], 0, floor,
                lights(random, best[0], best[1]));
    }

    // --- an island of its own

    /** Raises an island in a lake that has room for one: a broad rock with lower ones at its sides. */
    private Find raised(int hall, SplittableRandom random) {
        Hall lake = river.halls.get(hall);
        for (Rock rock : river.rocks) {
            if (!rock.pillar() && Math.hypot(rock.x() - lake.x(), rock.z() - lake.z()) < lake.rim().reach()) return null;
        }
        int built = 0;
        for (int i = 0; i < RAISES && built < 2; i++) {
            double angle = random.nextDouble() * Math.PI * 2;
            // Broad ones first; small ones fit beside the river's way through the lake.
            double radius = between(random, 2.4, 2.6 + (1.4 + lake.rim().radius() * 0.11) * (1 - i / (double) RAISES));
            double away = (lake.lakeAt(angle) - radius - SHOAL) * Math.sqrt(random.nextDouble());
            double x = lake.x() + Math.cos(angle) * away;
            double z = lake.z() + Math.sin(angle) * away;
            Rock middle = new Rock(x, z, radius, 1 + random.nextInt(2));
            if (away < 0 || !room(lake, middle)) continue;
            List<Rock> rocks = new ArrayList<>(List.of(middle));
            double first = random.nextDouble() * Math.PI * 2;
            for (int k = 1 + random.nextInt(3); k > 0; k--) {
                double way = first + k * between(random, 1.4, 2.6);
                double off = radius * between(random, 0.55, 0.95);
                Rock beside = new Rock(x + Math.cos(way) * off, z + Math.sin(way) * off,
                        radius * between(random, 0.45, 0.8), random.nextInt(2));
                if (room(lake, beside)) rocks.add(beside);
            }
            built++;
            List<Rock> all = new ArrayList<>(river.rocks);
            all.addAll(rocks);
            UndergroundRiver other = river.with(all, List.of());
            Find find = landed(new Ground(other, lake), hall, rocks.getFirst(), true, random);
            if (find == null) continue;
            river = other;
            return find;
        }
        return null;
    }

    /** Whether a rock would stand in still, open water. */
    private boolean room(Hall lake, Rock rock) {
        double x = rock.x();
        double z = rock.z();
        double radius = rock.radius();
        double angle = Math.atan2(z - lake.z(), x - lake.x());
        if (lake.lakeAt(angle) - Math.hypot(x - lake.x(), z - lake.z()) < radius + SHOAL - 0.01) return false;
        if (lake.terraces() > 0 && Math.cos(angle - lake.terraceAngle()) > 0.4) return false;
        Points points = river.points;
        for (int i = 0; i < points.size(); i++) {
            if (near(x, z, points.x[i], points.z[i], radius + (points.level[i] != lake.pool() ? points.wall[i] + 4
                    : Math.min(points.half[i], 2) + 0.5))) {
                return false;
            }
        }
        for (Drop drop : river.drops) {
            if (drop.hall() < 0 || river.halls.get(drop.hall()) != lake) continue;
            int lip = drop.lip();
            double dx = x - points.x[lip];
            double dz = z - points.z[lip];
            double along = dx * points.dx[lip] + dz * points.dz[lip];
            double side = Math.abs(dz * points.dx[lip] - dx * points.dz[lip]);
            if (along > -8 && along < 11 + radius && side < points.half[lip] + radius + 3) return false;
        }
        for (Rock other : river.rocks) if (near(x, z, other.x(), other.z(), radius + other.radius() + 2.5)) return false;
        for (Spring spring : river.springs) if (near(x, z, spring.x() + 0.5, spring.z() + 0.5, radius + 3)) return false;
        for (Way way : river.tunnels()) {
            for (int i = 0; i < way.size(); i++) if (near(x, z, way.x()[i], way.z()[i], radius + way.half()[i] + 2)) return false;
        }
        for (UndergroundRooms.Room room : river.rooms) if (room.away(x, z) < radius + 2) return false;
        if (river.inflow != null && river.inflow.away(x, z) < radius + 7) return false;
        for (int side = -1; side < 8; side++) {
            double way = side * Math.PI / 4;
            double px = side < 0 ? x : x + Math.cos(way) * (radius + 1);
            double pz = side < 0 ? z : z + Math.sin(way) * (radius + 1);
            if (river.pools.at(px, pz, 0) != null || river.pools.beyond(px, pz, 0) < 1) return false;
        }
        return true;
    }

    /** One or two of the places around a chest, never the one before it. */
    private static int lights(SplittableRandom random, double toX, double toZ) {
        Direction front = Direction.getApproximateNearest(toX, 0, toZ);
        int lights = 0;
        for (int left = 1 + random.nextInt(2); left > 0; ) {
            int i = random.nextInt(AROUND.length);
            if (AROUND[i][0] * front.getStepX() + AROUND[i][1] * front.getStepZ() > 0 || (lights & 1 << i) != 0) continue;
            lights |= 1 << i;
            left--;
        }
        return lights;
    }

    // --- in the world

    /** Levels the ground around the chests and lays the ways up to those on islands. */
    static Column level(UndergroundRiver river, Column column, int x, int z) {
        for (Find find : river.finds) {
            int dx = x - find.x;
            int dz = z - find.z;
            double far = find.reach + 5;
            if (find.place == Place.VEIL || Math.abs(dx) > far || Math.abs(dz) > far) continue;
            if (column != null && !column.solid() && !column.wet()) column = smooth(find, column, dx, dz);
        }
        return column;
    }

    private static Column smooth(Find find, Column column, int dx, int dz) {
        int floor = column.floor();
        if (Math.max(Math.abs(dx), Math.abs(dz)) <= 1) {
            if (floor >= find.ground - 1 && floor <= find.ground + 1 + (find.place == Place.ISLAND ? CUT : 0)) floor = find.ground;
        } else if (find.reach > 0) {
            double along = dx * find.toX + dz * find.toZ;
            double across = Math.abs(dz * find.toX - dx * find.toZ);
            if (along > 0 && along < find.reach + 1 && across < 1.5) {
                // The last step before the water has to lie at its surface, or nobody gets out on it.
                floor = Math.min(floor, find.shore + (int) Math.max(0, find.reach - along - 0.25));
            }
        }
        if (floor == column.floor()) return column;
        return new Column(false, floor, NONE, NONE, Math.max(column.roof(), floor + 2), column.behind(), column.ledge(), NONE,
                column.low(), column.high(), column.gem(), column.look(), column.natural(), column.outside(), false);
    }

    /** Whether a place belongs to a chest, so that nothing grows there. */
    static boolean near(UndergroundRiver river, int x, int z) {
        for (Find find : river.finds) if (find.away(x + 0.5, z + 0.5) < 1.6) return true;
        return false;
    }

    /**
     * Sets up the chests in the columns of one chunk. What is in them follows from the loot table and a seed of their
     * own, so it is the same whichever chunk comes first.
     *
     * @param field the chunk's columns with a ring around them
     * @param again whether the chunk is complete, and only a chest that something else took the place of is put back
     */
    static void furnish(UndergroundRiver river, Column[][] field, int x0, int z0, BlockGetter level,
                        BiConsumer<BlockPos, BlockState> writer, boolean again) {
        for (Find find : river.finds) {
            if (find.x + 1 < x0 || find.x - 1 > x0 + 15 || find.z + 1 < z0 || find.z - 1 > z0 + 15) continue;
            int ground = ground(find, field, find.x - x0, find.z - z0);
            if (ground != NONE) {
                BlockPos chest = new BlockPos(find.x, ground + 1, find.z);
                if (level.getBlockState(chest.above()).isSolidRender()) writer.accept(chest.above(), Blocks.AIR.defaultBlockState());
                BlockState container = container(river, find);
                if (!again || !level.getBlockState(chest).is(container.getBlock())) {
                    footing(level, writer, chest.below(), river.look(find.hall).theme());
                    writer.accept(chest, container);
                    RandomizableContainer.setBlockEntityLootTable(level, RandomSource.create(
                            WatercoursePlanner.mix(river.key ^ LOOT_SALT, find.x, find.z)), chest, LOOT);
                    if (level instanceof net.minecraft.world.level.WorldGenLevel land) Riches.settle(land.getLevel(), level, chest, LOOT, Setting.FINDS_RICH);
                }
            }
            for (int i = 0; i < AROUND.length && !again; i++) {
                if ((find.lights & 1 << i) == 0) continue;
                int x = find.x + AROUND[i][0];
                int z = find.z + AROUND[i][1];
                int floor = ground(find, field, x - x0, z - z0);
                if (floor == NONE || Math.abs(floor - find.ground) > 1) continue;
                UndergroundTheme theme = river.look(find.hall).theme();
                BlockPos light = new BlockPos(x, floor + 1, z);
                footing(level, writer, light.below(), theme);
                writer.accept(light, light(river, theme, x, z));
            }
        }
    }

    /** Whether a barrel stands in a chest's place, about two times in five. */
    static boolean barrel(UndergroundRiver river, Find find) {
        return Math.floorMod(WatercoursePlanner.mix(river.key ^ BARREL_SALT, find.x, find.z), 5L) < 2;
    }

    /** A chest, or a barrel standing upright or lying with its lid to whoever comes. */
    private static BlockState container(UndergroundRiver river, Find find) {
        if (!barrel(river, find)) {
            return Blocks.CHEST.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, find.facing());
        }
        boolean upright = Math.floorMod(WatercoursePlanner.mix(river.key ^ BARREL_SALT, find.z, find.x), 2L) == 0;
        return Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, upright ? Direction.UP : find.facing());
    }

    /** The ground of a chest's place in one of the chunk's own columns, or {@link #NONE} where something else came of it. */
    private static int ground(Find find, Column[][] field, int dx, int dz) {
        if (dx < 0 || dx > 15 || dz < 0 || dz > 15) return NONE;
        Column column = field[dx + 1][dz + 1];
        if (column == null || column.solid()) return NONE;
        if (find.place == Place.VEIL) {
            return column.behind() != NONE && column.ledge() == find.ground && column.open(find.ground + 1)
                    && column.open(find.ground + 2) ? find.ground : NONE;
        }
        return column.wet() || !column.open(column.floor() + 1) ? NONE : column.floor();
    }

    private static void footing(BlockGetter level, BiConsumer<BlockPos, BlockState> writer, BlockPos pos,
                                UndergroundTheme theme) {
        BlockState state = level.getBlockState(pos);
        if (!state.isSolidRender() || state.getBlock() instanceof FallingBlock) {
            writer.accept(pos, UndergroundTreasure.tile(theme).defaultBlockState());
        }
    }

    /** Bright enough to be seen from across a hall, but not to melt the ice around it. */
    private static BlockState light(UndergroundRiver river, UndergroundTheme theme, int x, int z) {
        int roll = (int) Math.floorMod(WatercoursePlanner.mix(river.key ^ LOOT_SALT, x, z), 6L);
        if (theme == UndergroundTheme.DEEP || theme == UndergroundTheme.LAVA) return Blocks.SOUL_LANTERN.defaultBlockState();
        if (theme != UndergroundTheme.ICE && roll < 2) return Blocks.LANTERN.defaultBlockState();
        return Blocks.CANDLE.defaultBlockState().setValue(BlockStateProperties.CANDLES,
                theme == UndergroundTheme.ICE ? 1 + roll % 3 : 2 + roll % 3).setValue(BlockStateProperties.LIT, true);
    }

    // --- helpers

    private static boolean near(double x, double z, double otherX, double otherZ, double reach) {
        double dx = x - otherX;
        double dz = z - otherZ;
        return dx * dx + dz * dz < reach * reach;
    }

    private static double between(SplittableRandom random, double low, double high) {
        return low + random.nextDouble() * (high - low);
    }

    private static int block(double value) {
        return (int) Math.floor(value);
    }
}
