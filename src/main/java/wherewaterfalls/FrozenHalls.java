package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.UndergroundFeature.Column;
import wherewaterfalls.UndergroundRiver.Drop;
import wherewaterfalls.UndergroundRiver.Hall;
import wherewaterfalls.settings.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * Halls below cold land whose falls froze: {@link FrozenCurtain}s from the edge of the river down to a lake under ice, the
 * thin falls from the roof turned to pillars, icicles over it all and crystals along the shore. The river comes to its edge
 * under ice and leaves the lake from under it, and is open water again a little further on.
 *
 * <p>It is the last thing done to a finished river and draws numbers of its own, so all other halls stay as they are. What
 * it makes of a column goes into the river's plan, which holds the water beside it as anywhere else.
 */
final class FrozenHalls {
    private static final long SALT = 0x46726F7A656E4861L;
    /** Share of the halls below cold land with a fall that suits which are frozen. */
    static final double CHANCE = 0.6;
    /** The least height of the fall. */
    private static final int LEAST_HIGH = 6;
    /** How far the ice reaches up the river and out of the hall, before its edge frays. */
    private static final double UPSTREAM = 9;
    private static final double BEYOND = 4;
    /** How far before its edge a river is frozen down to its bed. */
    private static final double LIP = 3;
    private static final int NONE = Integer.MIN_VALUE;

    /**
     * What becomes of a column.
     *
     * @param water  the water under the ice up to and with its lid, or {@link #NONE}
     * @param roof   the least height it is open to
     * @param behind the top of the hollow under the river, and {@code ledge} its ground
     * @param from   the lowest block of {@code kinds}, which are those of {@link FrozenCurtain} and {@link FrozenFalls}
     */
    private record Cell(int floor, int water, int roof, int behind, int ledge, FallRelief.Face face, int from, byte[] kinds) {
        boolean same(Cell other) {
            return floor == other.floor && water == other.water && roof == other.roof && behind == other.behind && ledge == other.ledge
                    && from == other.from && java.util.Arrays.equals(kinds, other.kinds);
        }
    }

    /**
     * One such hall.
     *
     * @param lips the last points above the falls that froze
     */
    record Frozen(int hall, List<Integer> lips, int low, int high, boolean hollow, Long2ObjectOpenHashMap<Cell> cells) {
        Column column(UndergroundRiver river, Column drawn, int x, int z) {
            Cell cell = cells.get(WatercourseTerrain.key(x, z));
            if (cell == null) return drawn;
            int roof = drawn == null || drawn.solid() ? cell.roof : Math.max(cell.roof, drawn.roof());
            return new Column(false, cell.floor, cell.water, NONE, roof, cell.behind, cell.ledge, NONE, NONE, 0, false,
                    drawn == null ? river.look(hall) : drawn.look(), Integer.MAX_VALUE, false, false, cell.face);
        }

        boolean same(Frozen other) {
            if (hall != other.hall || !lips.equals(other.lips) || cells.size() != other.cells.size()) return false;
            for (var entry : cells.long2ObjectEntrySet()) {
                Cell cell = other.cells.get(entry.getLongKey());
                if (cell == null || !entry.getValue().same(cell)) return false;
            }
            return true;
        }

        String describe(UndergroundRiver river) {
            Hall in = river.halls.get(hall);
            return String.format(Locale.ROOT, "frozen hall at %.0f %d %.0f: fall %d high, %d falls, %.0f across, %d over the lake%s", in.x(), in.pool(), in.z(),
                    high - low, lips.size(), 2 * in.rim().radius(), in.top() - in.pool(), hollow ? ", hollow" : "");
        }
    }

    static boolean same(List<Frozen> a, List<Frozen> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!a.get(i).same(b.get(i))) return false;
        return true;
    }

    // --- choosing halls

    /** The finished river with some of its halls frozen. */
    static UndergroundRiver freeze(UndergroundRiver river, WatercourseTerrain terrain) {
        if (river.lava() || !terrain.settings().on(Setting.ICE)) return river;
        double common = terrain.settings().common(Setting.CAVE_FROZEN, Setting.CAVE_FROZEN_COMMON);
        List<Frozen> found = new ArrayList<>();
        UndergroundRiver made = river;
        for (int index = 0; index < river.halls.size(); index++) {
            Hall hall = river.halls.get(index);
            var random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ SALT, block(hall.x()), block(hall.z())));
            if (random.nextDouble() >= CHANCE * common || !suits(river, terrain, index)) continue;
            made = bare(made, index);
            for (Frozen other : found) made.chill(other.hall);
            made.chill(index);
            Frozen frozen = new FrozenHalls(made, index, river, random).build();
            found.add(frozen);
        }
        if (found.isEmpty()) return river;
        made.rings = river.rings;
        made.frozen = List.copyOf(found);
        return made;
    }

    static boolean suits(UndergroundRiver river, WatercourseTerrain terrain, int index) {
        Hall hall = river.halls.get(index);
        // Warm springs, lava and gardens don't freeze.
        boolean plain = switch (hall.theme()) {
            case ICE, CRYSTAL, LIMESTONE, DEEP -> true;
            default -> false;
        };
        if (!plain) return false;
        if (hall.drop() < 0 || index == 0 && river.inflow != null || river.treasure != null && river.treasure.hall() == index) return false;
        Drop drop = river.drops.get(hall.drop());
        if (drop.height() < LEAST_HIGH || drop.kind().ordinal() >= UndergroundRiver.Fall.DRAWN) return false;
        return river.forms.stream().noneMatch(form -> form.hall() == index) && river.rooms.stream().noneMatch(room -> room.hall() == index)
                && (river.rings == null || !river.rings.stand(index)) && (hall.theme() == UndergroundTheme.ICE || cold(terrain, hall));
    }

    /** Whether snow falls over a hall, or it lies in a cave of ice. */
    private static boolean cold(WatercourseTerrain terrain, Hall hall) {
        int x = block(hall.x());
        int z = block(hall.z());
        BlockPos ground = new BlockPos(x, terrain.floor(x, z), z);
        return terrain.biome(x, ground.getY(), z).value().coldEnoughToSnow(ground, terrain.seaLevel())
                || terrain.biome(x, hall.pool() + 4, z).unwrapKey().map(FrozenHalls::icy).orElse(false);
    }

    /** The ice caves of Minecraft 26.4, known by name as other versions lack them. */
    private static boolean icy(net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome> biome) {
        return biome.identifier().getPath().equals("ice_caves");
    }

    /** The river without what falls into a hall from its roof or crosses it, the hall made of ice. */
    private static UndergroundRiver bare(UndergroundRiver river, int index) {
        Hall hall = river.halls.get(index);
        double reach = hall.rim().reach() + 3;
        var springs = new ArrayList<>(river.springs);
        springs.removeIf(spring -> spring.pool() == hall.pool() && Math.hypot(spring.x() - hall.x(), spring.z() - hall.z()) < reach);
        var beams = new ArrayList<>(river.beams);
        beams.removeIf(beam -> Math.hypot((beam.x0() + beam.x1()) / 2 - hall.x(), (beam.z0() + beam.z1()) / 2 - hall.z()) < reach);
        var impacts = new ArrayList<>(river.impacts);
        int highest = river.drops.get(hall.drop()).upper();
        impacts.removeIf(impact -> impact.base().getY() > hall.pool() && impact.base().getY() <= highest
                && Math.hypot(impact.base().getX() - hall.x(), impact.base().getZ() - hall.z()) < reach + 8);
        var halls = new ArrayList<>(river.halls);
        halls.set(index, hall.themed(UndergroundTheme.ICE));
        return river.with(river.points, river.strands, river.drops, halls, springs, river.rocks, beams, impacts, river.forms);
    }

    private static int block(double value) {
        return (int) Math.floor(value);
    }

    // --- one hall

    /** A fall that froze. */
    private record Edge(int lip, int top, int base, Drop drop, FrozenCurtain curtain, double half) {}

    private final UndergroundRiver river;
    private final UndergroundRiver before;
    private final int index;
    private final Hall hall;
    private final SplittableRandom random;
    private final long seed;
    private final List<Edge> edges = new ArrayList<>();
    private List<Integer> steps = List.of();
    private final Long2ObjectOpenHashMap<Cell> cells = new Long2ObjectOpenHashMap<>();

    private FrozenHalls(UndergroundRiver river, int index, UndergroundRiver before, SplittableRandom random) {
        this.river = river;
        this.before = before;
        this.index = index;
        this.random = random;
        hall = river.halls.get(index);
        seed = random.nextLong();
    }

    private Frozen build() {
        boolean hollow = false;
        for (Drop drop : river.drops) {
            if (drop.hall() != index) continue;
            // The steps of a tiered fall freeze one by one.
            for (int i = drop.firstLip(); i <= drop.lip(); i++) {
                int top = river.points.level[i];
                int base = i < drop.lip() ? river.points.level[i + 1] : drop.pool();
                if (top - base < 1) continue;
                double half = river.points.half[i];
                double side = half + 1.4 + random.nextDouble() * 2.2;
                var curtain = new FrozenCurtain(random.nextLong(), side + 2, base, top, 0, i == drop.lip(), new FrozenCurtain.Rock() {
                    @Override
                    public double reach(double u, double y) {
                        return 0;
                    }

                    @Override
                    public double top(double u) {
                        double beside = Math.abs(u) - half - 0.6;
                        return beside <= 0 ? top : top - 0.9 * Math.pow(beside, 1.4);
                    }
                });
                hollow |= curtain.hollow > 0;
                edges.add(new Edge(i, top, base, drop, curtain, half));
            }
        }
        steps = steps();
        double reach = hall.rim().reach() + 6;
        double lowX = hall.x() - reach;
        double lowZ = hall.z() - reach;
        double highX = hall.x() + reach;
        double highZ = hall.z() + reach;
        for (Edge edge : edges) {
            double room = edge.half + UPSTREAM + 8;
            lowX = Math.min(lowX, river.points.x[edge.lip] - room);
            lowZ = Math.min(lowZ, river.points.z[edge.lip] - room);
            highX = Math.max(highX, river.points.x[edge.lip] + room);
            highZ = Math.max(highZ, river.points.z[edge.lip] + room);
        }
        int x0 = block(lowX);
        int z0 = block(lowZ);
        int x1 = block(highX);
        int z1 = block(highZ);
        int[][] near = river.pointsNear(x0, z0, x1, z1);
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) column(UndergroundFeature.planned(river, near, List.of(), x, z), x, z);
        Drop main = river.drops.get(hall.drop());
        return new Frozen(index, edges.stream().map(Edge::lip).toList(), hall.pool(), main.upper(), hollow, cells);
    }

    /** Compares a loaded hall with its plan: how much ice there is, how much is missing, and the first of that. */
    static String compare(BlockGetter level, java.util.function.LongPredicate loaded, UndergroundRiver river, Frozen frozen) {
        int right = 0;
        int away = 0;
        java.util.Map<String, Integer> wrong = new java.util.TreeMap<>();
        String first = "";
        for (var entry : frozen.cells.long2ObjectEntrySet()) {
            int x = (int) (entry.getLongKey() >> 32);
            int z = (int) entry.getLongKey();
            if (!loaded.test(net.minecraft.world.level.ChunkPos.pack(x >> 4, z >> 4))) {
                away++;
                continue;
            }
            Cell cell = entry.getValue();
            Column column = UndergroundFeature.planned(river, river.pointsNear(x, z, x, z), river.tunnels(), x, z);
            for (int k = 0; k < cell.kinds.length; k++) {
                if (cell.kinds[k] <= FrozenCurtain.OPEN) continue;
                int y = cell.from + k;
                BlockState now = level.getBlockState(new BlockPos(x, y, z));
                if (now == FrozenCarver.state(cell.kinds[k])) {
                    right++;
                    continue;
                }
                String name = now.getBlock().getDescriptionId().replaceAll(".*\\.", "") + (column == null ? " nothing planned" : column.solid() ? " in rock"
                        : y > column.roof() ? " over the roof" : column.open(y) ? " open" : "");
                wrong.merge(name, 1, Integer::sum);
                if (first.isEmpty()) first = ", first at " + x + " " + y + " " + z;
            }
        }
        return right + " ice as planned, else " + wrong + first + ", " + away + " columns not loaded";
    }

    /** For looking at the plan: a cut along the river through a fall, {@code u} beside its middle. */
    static List<String> cut(UndergroundRiver river, Frozen frozen, int u) {
        int lip = river.drops.get(river.halls.get(frozen.hall).drop()).lip();
        List<String> lines = new ArrayList<>();
        int[][] near = river.pointsNear(block(river.points.x[lip]) - 30, block(river.points.z[lip]) - 30, block(river.points.x[lip]) + 30, block(river.points.z[lip]) + 30);
        for (int y = frozen.high + 4; y >= frozen.low - 4; y--) {
            StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%4d ", y));
            for (int v = -12; v <= 18; v++) {
                int x = block(river.points.x[lip] + river.points.dx[lip] * v - river.points.dz[lip] * u);
                int z = block(river.points.z[lip] + river.points.dz[lip] * v + river.points.dx[lip] * u);
                Column column = UndergroundFeature.planned(river, near, List.of(), x, z);
                Cell cell = frozen.cells.get(WatercourseTerrain.key(x, z));
                byte kind = cell == null || y < cell.from || y >= cell.from + cell.kinds.length ? 0 : cell.kinds[y - cell.from];
                line.append(kind > 1 ? (char) ('0' + kind) : column == null || column.solid() ? '#' : column.still(y) ? '~' : column.falling(y) ? '|' : column.open(y) ? '.' : '%');
            }
            lines.add(line.toString());
        }
        return lines;
    }

    static List<String> flat(UndergroundRiver river, Frozen frozen, int y) {
        int lip = river.drops.get(river.halls.get(frozen.hall).drop()).lip();
        List<String> lines = new ArrayList<>();
        int[][] near = river.pointsNear(block(river.points.x[lip]) - 30, block(river.points.z[lip]) - 30, block(river.points.x[lip]) + 30, block(river.points.z[lip]) + 30);
        for (int u = -14; u <= 14; u++) {
            StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%4d ", u));
            for (int v = -8; v <= 14; v++) {
                int x = block(river.points.x[lip] + river.points.dx[lip] * v - river.points.dz[lip] * u);
                int z = block(river.points.z[lip] + river.points.dz[lip] * v + river.points.dx[lip] * u);
                Column column = UndergroundFeature.planned(river, near, List.of(), x, z);
                Cell cell = frozen.cells.get(WatercourseTerrain.key(x, z));
                byte kind = cell == null || y < cell.from || y >= cell.from + cell.kinds.length ? 0 : cell.kinds[y - cell.from];
                line.append(kind > 1 ? (char) ('0' + kind) : column == null ? ' ' : column.solid() ? '#' : column.still(y) ? '~' : column.falling(y) ? '|' : column.open(y) ? '.' : '%');
            }
            lines.add(line.toString());
        }
        return lines;
    }

    /** What the ice makes of one column of the cave. */
    private void column(Column drawn, int x, int z) {
        double cx = x + 0.5;
        double cz = z + 0.5;
        boolean closed = drawn == null || drawn.solid();
        int lowest = hall.pool() - 8;
        int highest = Math.max(hall.top(), river.drops.get(hall.drop()).upper()) + 24;
        byte[] kinds = new byte[highest - lowest + 1];
        double away = Math.hypot(cx - hall.x(), cz - hall.z());
        double rim = hall.rim().at(Math.atan2(cz - hall.z(), cx - hall.x()));
        double ragged = FrozenIce.noise(seed + 1, x / 4.0, 0, z / 4.0);
        boolean covered = !closed && drawn.wet() && away < rim + BEYOND + 3 * ragged && drawn.water() < river.drops.get(hall.drop()).upper();
        boolean upper = false;
        boolean lip = false;
        int roof = NONE;
        int hollowed = NONE;
        int ground = 0;
        for (Edge edge : edges) {
            double dx = cx - river.points.x[edge.lip];
            double dz = cz - river.points.z[edge.lip];
            double u = dz * river.points.dx[edge.lip] - dx * river.points.dz[edge.lip];
            double fine = UndergroundFeature.fine(river, x, z);
            double v = dx * river.points.dx[edge.lip] + dz * river.points.dz[edge.lip] - 0.5
                    + edge.drop.shift(u, river.points.half[edge.drop.lip()], fine);
            boolean over = !closed && drawn.wet() && drawn.water() == edge.top;
            if (over && Math.abs(u) < edge.half + 7 && -v < UPSTREAM + 4 * ragged) {
                covered = true;
                upper = true;
                // Frozen through at its edge, or the water would have to be held back from the hollow under it.
                lip |= v > -LIP || edge.lip != edge.drop.firstLip();
            }
            if (Math.abs(u) > edge.half + 6 || v < -7 || v > 16) continue;
            if (over) v = Math.min(v, 0);
            for (int y = edge.base + 1; y <= edge.top; y++) {
                byte kind = edge.curtain.at(u, v, y);
                if (kind == FrozenCurtain.NONE) continue;
                if (kind == FrozenCurtain.OPEN) {
                    if (y != edge.base + 1 && hollowed != y - 1 || y > edge.top - 4) continue;
                    hollowed = y;
                    ground = edge.base;
                } else if (!over && kinds[y - lowest] == 0 && !kept(cx, y, cz)) {
                    kinds[y - lowest] = kind;
                    if (!closed) roof = Math.max(roof, edge.top + UndergroundFeature.HEADROOM);
                }
            }
        }
        if (closed) {
            // Rock stays rock but for the hollow behind the ice.
            if (hollowed == NONE || hollowed < ground + 2) return;
            byte[] floor = {FrozenCurtain.PACKED};
            cells.put(WatercourseTerrain.key(x, z), new Cell(ground, NONE, hollowed, NONE, 0, null, ground, floor));
            return;
        }
        if (drawn.outside() || drawn.sunk() || drawn.low() != NONE || drawn.face() != null) return;
        pillars(kinds, lowest, drawn, cx, cz);
        if (covered && foreign(cx, cz, drawn.water())) covered = false;
        int floor = drawn.floor();
        int water = drawn.water();
        int top = NONE;
        for (int k = kinds.length - 1; k >= 0 && top == NONE; k--) if (kinds[k] > FrozenCurtain.OPEN) top = lowest + k;
        if (!covered && top == NONE && hollowed == NONE) return;
        if (drawn.wet() && !covered) return;
        int behind = drawn.behind();
        int ledge = drawn.ledge();
        if (upper) {
            if (hollowed != NONE && hollowed >= ground + 2) {
                behind = hollowed;
                ledge = ground;
            } else {
                behind = NONE;
            }
        } else if (hollowed != NONE && !drawn.wet() && floor > ground) {
            floor = ground;
        }
        int from = floor + 1;
        if (drawn.wet()) {
            // Basins on the shore and steps of a fall have rims too thin to hold water under ice.
            if (water - floor >= 2 && !lip && (upper || water == hall.pool())) {
                boolean thin = !upper && top == NONE && FrozenIce.noise(seed + 2, x / 3.2, 0, z / 3.2) > 0.27 && !walked(cx, cz);
                kinds[water - lowest] = thin ? FrozenFalls.BRITTLE : lid(x, z);
                from = water;
            } else {
                // Too shallow for water under the ice, or too close to the edge.
                kinds[water - lowest] = lid(x, z);
                floor = water;
                from = water;
                water = NONE;
            }
            top = Math.max(top, from);
        }
        FallRelief.Face face = null;
        if (top >= from) {
            boolean[] ice = new boolean[top + 1 - from];
            for (int y = from; y <= top; y++) ice[y - from] = kinds[y - lowest] > FrozenCurtain.OPEN;
            face = FallRelief.Face.ice(from, ice, hall.pool());
        }
        int least = Math.max(roof, Math.max(floor, water) + UndergroundFeature.HEADROOM);
        int start = Math.min(from, floor);
        byte[] shown = java.util.Arrays.copyOfRange(kinds, start - lowest, Math.max(top, start) + 1 - lowest);
        cells.put(WatercourseTerrain.key(x, z), new Cell(floor, water, least, behind, ledge, face, start, shown));
    }

    /** The ice a lake is covered with, snow blown over some of it. */
    private byte lid(int x, int z) {
        double patch = FrozenIce.noise(seed + 3, x / 6.0, 0, z / 6.0);
        return patch > 0.3 ? FrozenCurtain.BLUE : patch < -0.52 ? FrozenCurtain.SNOW : FrozenCurtain.PACKED;
    }

    /** Whether a chest in plain sight needs a place free. */
    private boolean kept(double cx, int y, double cz) {
        for (UndergroundFinds.Find find : river.finds) {
            if (find.hall() == index && y <= find.ground() + 4 && find.away(cx, cz) < 2.2) return true;
        }
        return false;
    }

    /** Whether the ice of a place carries whoever goes along the river or to a chest. */
    private boolean walked(double cx, double cz) {
        for (UndergroundFinds.Find find : river.finds) if (find.hall() == index && find.away(cx, cz) < 3) return true;
        for (var way : river.tunnels()) {
            if (Math.hypot(way.x()[0] - cx, way.z()[0] - cz) < 5) return true;
        }
        return false;
    }

    /** Whether water has to stay open there, as some of it runs in or on: at every fall and step of the river that didn't freeze. */
    private boolean foreign(double cx, double cz, int water) {
        for (int i : steps) {
            if (river.points.level[i] < water) continue;
            if (Math.hypot(river.points.x[i] - cx, river.points.z[i] - cz) < river.points.half[i] + 5) return true;
        }
        return false;
    }

    /** The last points above all falls and steps of the river other than those that freeze here. */
    private List<Integer> steps() {
        List<Integer> found = new ArrayList<>();
        for (var strand : river.strands) {
            for (int i = strand.from(); i <= strand.to(); i++) {
                int point = i;
                if (edges.stream().anyMatch(edge -> edge.lip == point)) continue;
                if (i == strand.to() || river.points.level[i] != river.points.level[i + 1]) found.add(i);
            }
        }
        return found;
    }

    /** Thin falls from the roof stand as pillars of ice, thickest where they hang and where they stand. */
    private void pillars(byte[] kinds, int lowest, Column drawn, double cx, double cz) {
        for (UndergroundRiver.Spring spring : before.springs) {
            if (river.springs.contains(spring)) continue;
            double beside = Math.hypot(spring.x() + 0.5 - cx, spring.z() + 0.5 - cz);
            if (beside > 4) continue;
            int bottom = Math.max(drawn.floor(), drawn.water());
            for (int y = bottom + 1; y <= drawn.roof(); y++) {
                double end = Math.min(y - bottom, drawn.roof() + 1 - y);
                double radius = 0.75 + 0.35 * FrozenIce.noise(seed + 5, spring.x(), y / 3.0, spring.z()) + 1.7 * Math.exp(-(end - 1) / 1.9);
                if (beside < radius) {
                    kinds[y - lowest] = FrozenIce.noise(seed + 6, cx / 2, y / 7.0, cz / 2) > 0.1 ? FrozenCurtain.BLUE : FrozenCurtain.PACKED;
                }
            }
        }
    }

    // --- in the world

    /** The frozen hall that a column wears the look of, or null. */
    static Frozen of(UndergroundRiver river, Column column) {
        for (Frozen frozen : river.frozen) if (column.look() == river.look(frozen.hall)) return frozen;
        return null;
    }

    /** Whether a block of a column becomes ice, which seals off the ground water that may still be in its place. */
    static boolean iced(UndergroundRiver river, Column column, int y) {
        return column.face() != null && column.face().rock(y) && of(river, column) != null;
    }

    /** Whether no lichen grows beside a place in a frozen hall: none does on the ice of its falls, and little elsewhere. */
    static boolean bare(Column beside, int x, int y, int z) {
        return beside != null && beside.face() != null || FrozenIce.roll(SALT, x, y, z) > 0.3;
    }

    /** Whether the fall below a point of the river froze. */
    static boolean froze(UndergroundRiver river, int lip) {
        for (Frozen frozen : river.frozen) if (frozen.lips.contains(lip)) return true;
        return false;
    }

    /** Gives the ice of the columns of a chunk its blocks. */
    static void paint(SulfurFalls.Site site, UndergroundRiver river, Column[][] field, int x0, int z0) {
        for (Frozen frozen : river.frozen) {
            for (int i = 0; i < 256; i++) {
                int x = x0 + (i >> 4);
                int z = z0 + (i & 15);
                Cell cell = frozen.cells.get(WatercourseTerrain.key(x, z));
                Column column = field[(i >> 4) + 1][(i & 15) + 1];
                if (cell == null || column == null || column.solid()) continue;
                for (int k = 0; k < cell.kinds.length; k++) {
                    int y = cell.from + k;
                    byte kind = cell.kinds[k];
                    if (kind <= FrozenCurtain.OPEN || column.open(y) || y > column.roof()) continue;
                    BlockState now = site.get(x, y, z);
                    BlockState wanted = FrozenCarver.state(kind);
                    if (now != wanted && (FrozenIce.replaceable(now) || !now.getFluidState().isEmpty())) site.set(x, y, z, wanted);
                }
            }
        }
    }

    /** Hangs icicles from the roof and the ice of a complete chunk and lets crystals grow along the shore. */
    static void deck(SulfurFalls.Site site, BlockGetter level, UndergroundRiver river, Column[][] field, int x0, int z0) {
        if (river.frozen.isEmpty()) return;
        if (level instanceof ServerLevel server) for (Frozen frozen : river.frozen) stop(site, server, river, frozen, field, x0, z0);
        if (!FrozenIce.icicles()) return;
        long seed = river.key ^ SALT;
        for (int i = 0; i < 256; i++) {
            int x = x0 + (i >> 4);
            int z = z0 + (i & 15);
            Column column = field[(i >> 4) + 1][(i & 15) + 1];
            if (column == null || column.solid() || column.outside()) continue;
            Frozen frozen = of(river, column);
            if (frozen == null) continue;
            double group = FrozenIce.noise(seed + 11, x / 4.5, 0, z / 4.5);
            // From the roof, in groups, the longest in the middle of each.
            int bottom = Math.max(column.floor(), column.water());
            int room = column.roof() - bottom;
            double roll = FrozenIce.roll(seed + 12, x, 0, z);
            if (room >= 6 && !(column.face() != null && column.face().rock(column.roof())) && roll < 0.1 + 0.75 * Math.max(0, group)
                    && FrozenIce.replaceable(site.get(x, column.roof() + 1, z))) {
                int length = 1 + (int) (FrozenIce.roll(seed + 13, x, 0, z) * 2.4 + Math.max(0, group) * Math.min(9, room * 0.35));
                site.set(x, column.roof() + 1, z, FrozenIce.PACKED);
                FrozenCarver.hang(level, (pos, state) -> site.set(pos.getX(), pos.getY(), pos.getZ(), state), x, column.roof(), z, Math.min(length, room - 4));
            }
            // From every edge of the ice.
            if (column.face() != null) {
                for (int y = column.face().top(); y > column.face().from(); y--) {
                    if (!column.face().rock(y) || column.face().rock(y - 1)) continue;
                    double row = FrozenIce.noise(seed + 14, x / 3.0, y / 8.0, z / 3.0);
                    if (FrozenIce.roll(seed + 15, x, y, z) > 0.8 + 0.5 * row) continue;
                    int length = 1 + (int) (FrozenIce.roll(seed + 16, x, y, z) * 3 + Math.max(0, row) * 6);
                    FrozenCarver.hang(level, (pos, state) -> site.set(pos.getX(), pos.getY(), pos.getZ(), state), x, y - 1, z, length);
                }
            }
            if (!column.wet() && column.face() == null) crystals(site, river, column, x, z, seed);
        }
    }

    /** Freezes the springs the game opened in the walls of a hall, and takes away what ran out of them. */
    private static void stop(SulfurFalls.Site site, ServerLevel level, UndergroundRiver river, Frozen frozen, Column[][] field, int x0, int z0) {
        Hall hall = river.halls.get(frozen.hall);
        double reach = hall.rim().reach() + 3;
        for (int i = 0; i < 256; i++) {
            int x = x0 + (i >> 4);
            int z = z0 + (i & 15);
            if (Math.hypot(x + 0.5 - hall.x(), z + 0.5 - hall.z()) > reach) continue;
            Column column = field[(i >> 4) + 1][(i & 15) + 1];
            if (column != null && !column.solid() && column.look() != river.look(frozen.hall)) continue;
            for (int y = hall.pool() + 1; y <= hall.top() + 1; y++) {
                var fluid = site.get(x, y, z).getFluidState();
                if (fluid.isEmpty() || column != null && (column.still(y) || column.falling(y))) continue;
                if (column != null && column.open(y)) site.set(x, y, z, Blocks.AIR.defaultBlockState());
                else if (fluid.isSource() && WeepingWallCarver.spring(level, new BlockPos(x, y, z))) site.set(x, y, z, FrozenIce.PACKED);
            }
        }
    }

    private static void crystals(SulfurFalls.Site site, UndergroundRiver river, Column column, int x, int z, long seed) {
        double patch = FrozenIce.noise(seed + 21, x / 4.2, 0, z / 4.2);
        if (patch < 0.12 || FrozenIce.roll(seed + 22, x, 0, z) > 0.25 + 0.5 * patch) return;
        int y = column.floor() + 1;
        BlockState now = site.get(x, y, z);
        if (!now.isAir() && !now.is(Blocks.SNOW)) return;
        for (var way : river.tunnels()) {
            for (int i = 0; i < way.size(); i += 2) if (Math.hypot(way.x()[i] - x - 0.5, way.z()[i] - z - 0.5) < 2) return;
        }
        for (UndergroundFinds.Find find : river.finds) if (find.away(x + 0.5, z + 0.5) < 2.5) return;
        if (!FrozenIce.replaceable(site.get(x, y - 1, z))) return;
        site.set(x, y - 1, z, FrozenIce.PACKED);
        site.set(x, y, z, FrozenIce.crystal(Direction.UP));
    }


    /** Where to stand in front of the fall: a position, yaw and pitch. */
    static String view(UndergroundRiver river, Frozen frozen, int turn) {
        Drop drop = river.drops.get(river.halls.get(frozen.hall).drop());
        int lip = drop.lip();
        double height = frozen.high - frozen.low;
        double tx = river.points.x[lip] + river.points.dx[lip] * 2;
        double tz = river.points.z[lip] + river.points.dz[lip] * 2;
        double ty = frozen.low + height * 0.5;
        double way = Math.atan2(river.points.dz[lip], river.points.dx[lip]) + turn * 0.55;
        double[] best = null;
        int reach = 40;
        int[][] near = river.pointsNear(block(tx) - reach, block(tz) - reach, block(tx) + reach, block(tz) + reach);
        for (double away = 5; away <= 9 + height * 0.9 && away < 32; away += 1) {
            double x = tx + Math.cos(way) * away;
            double z = tz + Math.sin(way) * away;
            int y = (int) Math.round(frozen.low + 3 + height * 0.18);
            Column column = UndergroundFeature.planned(river, near, river.tunnels(), block(x), block(z));
            if (column == null || !column.open(y) || !column.open(y + 2)) {
                if (best != null) break;
                continue;
            }
            best = new double[]{x, y, z};
        }
        if (best == null) best = new double[]{tx + Math.cos(way) * 6, frozen.low + 3, tz + Math.sin(way) * 6};
        double dx = tx - best[0];
        double dz = tz - best[2];
        return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", best[0], best[1], best[2], Math.toDegrees(Math.atan2(-dx, dz)),
                Math.toDegrees(Math.atan2(best[1] + 1.6 - ty, Math.hypot(dx, dz))));
    }
}
