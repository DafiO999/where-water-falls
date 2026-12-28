package wherewaterfalls;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import wherewaterfalls.UndergroundFeature.Column;
import wherewaterfalls.UndergroundRiver.Drop;
import wherewaterfalls.UndergroundRiver.Fall;
import wherewaterfalls.UndergroundRiver.Hall;
import wherewaterfalls.UndergroundRiver.Outline;
import wherewaterfalls.UndergroundRiver.Points;
import wherewaterfalls.UndergroundRiver.Strand;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * The rarer falls of underground rivers: slides, stairs of pools, bowls, shafts that a lake pours into, twin rivers, holes
 * high in a wall and weeping walls.
 *
 * <p>A river is drawn with the four common falls first. Then each hall is looked at once more, with random numbers of its
 * own, and where the drop, the room and the rock suit one of these shapes, it may take the place of what was there. A river
 * without any stays exactly as it was drawn. Most shapes only say how high water and rock stand in the columns they
 * cover, and {@link UndergroundFeature} makes them hold water as it does everywhere else in a river.
 */
final class CaveFalls {
    private static final long SALT = 0x4361766546616C6CL;
    private static final int NONE = Integer.MIN_VALUE;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final double FULL = 2 * Math.PI;
    /** Rock left between what a shape opens and the land. */
    private static final int COVER = UndergroundPlanner.COVER;

    static final LongAdder NANOS = new LongAdder();

    /**
     * What a shape makes of a column.
     *
     * @param floor the bed under water, or the ground
     * @param water how high water stands, or {@link #NONE}
     * @param spill how high water that falls or runs through it reaches, for a column with a face
     * @param roof  the least height it is open to, or {@link #NONE} for that of the hall
     * @param shut  whether it is open no higher than that
     * @param face  the water and rock of a slope, or null where the water beside it settles the rest
     */
    private record Cell(int floor, int water, int spill, int roof, boolean shut, FallRelief.Face face) {
        static Cell ground(int floor, int roof) {
            return new Cell(floor, NONE, NONE, roof, false, null);
        }

        static Cell water(int level, int bed) {
            return new Cell(bed, level, NONE, NONE, false, null);
        }

        boolean same(Cell other) {
            return floor == other.floor && water == other.water && spill == other.spill && roof == other.roof && shut == other.shut
                    && (face == null ? other.face == null : other.face != null && face.from() == other.face.from() && face.hold() == other.face.hold()
                    && Arrays.equals(face.cells(), other.face.cells()));
        }
    }

    /**
     * One of these falls.
     *
     * @param hall the hall it is in or falls into, or -1 in a passage
     * @param x    a place in the middle of it, and {@code low} and {@code high} how far down and up it reaches
     * @param size how wide it is or how long, whichever tells more
     */
    record Form(Fall kind, int hall, double x, double z, int low, int high, int size, Long2ObjectOpenHashMap<Cell> cells,
                int minX, int minZ, int maxX, int maxZ) {
        static Form of(Fall kind, int hall, double x, double z, int low, int high, double size, Long2ObjectOpenHashMap<Cell> cells) {
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = NONE, maxZ = NONE;
            for (long key : cells.keySet()) {
                minX = Math.min(minX, xOf(key));
                minZ = Math.min(minZ, zOf(key));
                maxX = Math.max(maxX, xOf(key));
                maxZ = Math.max(maxZ, zOf(key));
            }
            return new Form(kind, hall, x, z, low, high, (int) Math.round(size), cells, minX, minZ, maxX, maxZ);
        }

        Column column(UndergroundRiver river, Column drawn, int x, int z) {
            if (x < minX || x > maxX || z < minZ || z > maxZ) return drawn;
            Cell cell = cells.get(key(x, z));
            if (cell == null) return drawn;
            int least = Math.max(cell.roof, (cell.water == NONE ? cell.floor : cell.water) + 3);
            int roof = cell.shut ? cell.roof : drawn == null || drawn.solid() ? least : Math.max(least, drawn.roof());
            return new Column(false, cell.floor, cell.water, cell.spill, roof, NONE, 0, NONE, NONE, 0, false,
                    drawn == null ? river.look(Math.max(0, hall)) : drawn.look(), Integer.MAX_VALUE, false, false, cell.face);
        }

        /** Whether any of its columns lies so close to a place. */
        boolean near(double px, double pz, double reach) {
            if (px < minX - reach || px > maxX + 1 + reach || pz < minZ - reach || pz > maxZ + 1 + reach) return false;
            for (int x = block(px - reach); x <= px + reach; x++) {
                for (int z = block(pz - reach); z <= pz + reach; z++) {
                    if (Math.hypot(x + 0.5 - px, z + 0.5 - pz) <= reach && cells.containsKey(key(x, z))) return true;
                }
            }
            return false;
        }

        boolean same(Form other) {
            if (kind != other.kind || hall != other.hall || x != other.x || z != other.z || low != other.low || high != other.high
                    || cells.size() != other.cells.size()) return false;
            for (var entry : cells.long2ObjectEntrySet()) {
                Cell cell = other.cells.get(entry.getLongKey());
                if (cell == null || !entry.getValue().same(cell)) return false;
            }
            return true;
        }

        String describe() {
            return String.format(Locale.ROOT, "%s, %d high, %d across", kind.name().toLowerCase(Locale.ROOT), high - low, size);
        }
    }

    /** A place that looks at one of these falls, as coordinates and the two angles of the view. */
    static String view(UndergroundRiver river, Form form) {
        boolean down = form.kind == Fall.RING || form.kind == Fall.SPIRAL;
        int height = form.high - form.low;
        double tx = form.x;
        double tz = form.z;
        double ty = down ? form.high - 0.4 * height : form.low + 0.55 * height;
        if (form.kind == Fall.SLIDE) {
            // The lower half of its slope, as from its middle little of a long one is seen.
            double sumX = 0;
            double sumZ = 0;
            int count = 0;
            for (var entry : form.cells.long2ObjectEntrySet()) {
                Cell cell = entry.getValue();
                if (cell.face == null || cell.floor < form.low + 0.2 * height || cell.floor > form.low + 0.4 * height) continue;
                sumX += xOf(entry.getLongKey()) + 0.5;
                sumZ += zOf(entry.getLongKey()) + 0.5;
                count++;
            }
            if (count > 0) {
                tx = sumX / count;
                tz = sumZ / count;
                ty = form.low + 0.3 * height + 2.5;
            }
        }
        int reach = 30;
        int[][] near = river.pointsNear(block(tx) - reach, block(tz) - reach, block(tx) + reach, block(tz) + reach);
        var seen = new Long2ObjectOpenHashMap<Optional<Column>>();
        double[] best = {tx, form.high + 3, tz};
        double most = -1;
        for (int turn = 0; turn < 32; turn++) {
            for (double away = 6; away <= 26; away += 2) {
                for (int up : down ? new int[]{form.high + 5, form.high + 8} : new int[]{form.low + 2, form.low + 5, form.low + 9}) {
                    double x = tx + Math.cos(turn * FULL / 32) * away;
                    double z = tz + Math.sin(turn * FULL / 32) * away;
                    double clear = 0;
                    for (double t = 1; t >= 0.1; t -= 0.03) {
                        int py = block(ty + (up + 1.6 - ty) * t);
                        Column column = seen.computeIfAbsent(key(block(tx + (x - tx) * t), block(tz + (z - tz) * t)), key -> Optional.ofNullable(
                                UndergroundFeature.planned(river, near, river.tunnels(), xOf(key), zOf(key)))).orElse(null);
                        if (column == null || !column.open(py) || column.still(py) || column.falling(py) && t > 0.5) break;
                        clear = 1 - t;
                    }
                    double worth = clear * (6 + Math.min(away, 18));
                    for (int[] side : SIDES) {
                        // Not with the nose against a wall.
                        Column beside = UndergroundFeature.planned(river, near, river.tunnels(), block(x) + side[0], block(z) + side[1]);
                        if (clear == 0 || beside == null || !beside.open(up + 1)) worth *= 0.6;
                    }
                    // From below a slide shows its whole length.
                    if (form.kind == Fall.SLIDE && up > ty + 3) worth *= 0.7;
                    if (worth <= most) continue;
                    most = worth;
                    best = new double[]{x, up, z};
                }
            }
        }
        double dx = tx - best[0];
        double dz = tz - best[2];
        return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", best[0], best[1], best[2], Math.toDegrees(Math.atan2(-dx, dz)),
                Math.toDegrees(Math.atan2(best[1] + 1.6 - ty, Math.hypot(dx, dz))));
    }

    static boolean same(List<Form> a, List<Form> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!a.get(i).same(b.get(i))) return false;
        return true;
    }

    private static long key(int x, int z) {
        return WatercourseTerrain.key(x, z);
    }

    private static int xOf(long key) {
        return (int) (key >> 32);
    }

    private static int zOf(long key) {
        return (int) key;
    }

    private static int block(double value) {
        return (int) Math.floor(value);
    }

    // --- which falls are made anew

    private final WatercourseTerrain terrain;
    private final UndergroundPlanner planner;
    /** The river as it is so far, and what the next shape is made of. */
    private UndergroundRiver river;
    private SplittableRandom random;
    private Long2ObjectOpenHashMap<Cell> cells;

    private CaveFalls(UndergroundRiver river, WatercourseTerrain terrain, UndergroundPlanner planner) {
        this.river = river;
        this.terrain = terrain;
        this.planner = planner;
    }

    /** Makes some of the falls of a finished river anew. */
    static UndergroundRiver shape(UndergroundRiver river, WatercourseTerrain terrain, UndergroundPlanner planner) {
        // Lava is too thick for any of this, and has falls of its own.
        if (river.lava()) return river;
        long start = System.nanoTime();
        var falls = new CaveFalls(river, terrain, planner);
        for (int hall = 0; hall < river.halls.size(); hall++) falls.hall(hall);
        falls.passages();
        NANOS.add(System.nanoTime() - start);
        return falls.river;
    }

    private double between(double low, double high) {
        return low + random.nextDouble() * (high - low);
    }

    /** Whether a hall has a shape that is made. The more of them suit it, the likelier it gets one. */
    private void hall(int index) {
        Hall hall = river.halls.get(index);
        if (river.treasure != null && river.treasure.hall() == index) return;
        // What falls in from the surface needs the first hall as it is.
        if (index == 0 && river.inflow != null) return;
        var own = new SplittableRandom(WatercoursePlanner.mix(river.key ^ SALT, block(hall.x()), block(hall.z())));
        List<Fall> kinds = new ArrayList<>(List.of(Fall.SLIDE, Fall.POOLS, Fall.BOWL, Fall.RING, Fall.SPIRAL, Fall.PAIR, Fall.KEYHOLE, Fall.WEEPING));
        while (!kinds.isEmpty()) {
            Fall kind = kinds.remove(own.nextInt(kinds.size()));
            double luck = own.nextDouble();
            random = own.split();
            if (luck >= chance(kind, hall) * common(kind)) continue;
            for (int tries = 0; tries < 3; tries++) if (make(kind, index)) return;
        }
    }

    /** How common the settings make a shape. */
    private double common(Fall kind) {
        Settings settings = terrain.settings();
        return switch (kind) {
            case SLIDE -> settings.common(Setting.CAVE_SLIDE, Setting.CAVE_SLIDE_COMMON);
            case POOLS -> settings.common(Setting.CAVE_POOLS, Setting.CAVE_POOLS_COMMON);
            case BOWL -> settings.common(Setting.CAVE_BOWL, Setting.CAVE_BOWL_COMMON);
            case RING -> settings.common(Setting.CAVE_RING, Setting.CAVE_RING_COMMON);
            case SPIRAL -> settings.common(Setting.CAVE_SPIRAL, Setting.CAVE_SPIRAL_COMMON);
            case PAIR -> settings.common(Setting.CAVE_RIVERS, Setting.CAVE_RIVERS_COMMON);
            case KEYHOLE -> settings.common(Setting.CAVE_KEYHOLE, Setting.CAVE_KEYHOLE_COMMON);
            case WEEPING -> settings.common(Setting.CAVE_WEEPING, Setting.CAVE_WEEPING_COMMON);
            default -> 1;
        };
    }

    /** How likely a hall that suits a shape gets it. */
    private double chance(Fall kind, Hall hall) {
        UndergroundTheme theme = hall.theme();
        Drop fall = hall.drop() < 0 ? null : river.drops.get(hall.drop());
        // The bigger, the rarer.
        double rare = fall == null ? 0 : Math.pow(Math.min(1, 15.0 / fall.height()), 1.3);
        return switch (kind) {
            // Smooth, worn rock slides; what breaks into columns and crystals doesn't.
            case SLIDE -> fall == null || fall.height() < 6 ? 0 : rare * (0.42 + 0.3 * (0.5 - hardness(theme)));
            case POOLS -> fall == null || fall.height() < 6 || fall.height() > 24 ? 0
                    : theme == UndergroundTheme.LIMESTONE || theme == UndergroundTheme.HOT_SPRING ? 0.28 : 0.16;
            // Past a low fall there may be a way up the bank, which a bowl would take away.
            case BOWL -> fall == null || fall.height() < 9 || hall.rim().radius() > 24 ? 0 : 0.34 * rare;
            case RING -> hall.lake().radius() < 7 ? 0 : 0.25;
            case SPIRAL -> hall.rim().radius() < 13 ? 0 : 0.5;
            case PAIR -> fall == null || fall.height() < 6 || hall.wraps() ? 0 : 0.36 * rare;
            case KEYHOLE -> 0.27;
            // Water seeps out of soft, layered rock.
            case WEEPING -> hall.rim().radius() < 9 ? 0 : theme == UndergroundTheme.LUSH || theme == UndergroundTheme.LIMESTONE ? 0.2 : 0.1;
            default -> 0;
        };
    }

    /** How hard the rock of a theme is, from 0 to 1. */
    private static double hardness(UndergroundTheme theme) {
        return switch (theme) {
            case CRYSTAL -> 0.85;
            case DEEP -> 0.75;
            case LAVA -> 0.8;
            case SULFUR -> 0.5;
            case LUSH -> 0.45;
            case LIMESTONE, HOT_SPRING -> 0.3;
            case ICE -> 0.15;
        };
    }

    private boolean make(Fall kind, int hall) {
        cells = new Long2ObjectOpenHashMap<>();
        return switch (kind) {
            case SLIDE -> slide(river.halls.get(hall).drop());
            case POOLS -> pools(hall);
            case BOWL -> bowl(hall);
            case RING -> ring(hall);
            case SPIRAL -> spiral(hall);
            case PAIR -> pair(hall);
            case KEYHOLE -> keyhole(hall);
            case WEEPING -> weeping(hall);
            default -> false;
        };
    }

    /** How likely the steps in a passage become a slide. */
    private static final double PASSAGE_SLIDE = 0.06;

    /** Looks at the steps that lie in passages and in the caves of lost brooks, which have no halls to fall into. */
    private void passages() {
        List<Integer> lips = river.drops.stream().filter(drop -> drop.hall() < 0 && drop.lip() < river.length()).map(Drop::lip).toList();
        for (int lip : lips) {
            random = new SplittableRandom(WatercoursePlanner.mix(river.key ^ SALT, block(river.points.x[lip]), block(river.points.z[lip]) + 1));
            if (random.nextDouble() >= PASSAGE_SLIDE * (lost() ? 6 : 1) * common(Fall.SLIDE)) continue;
            for (int d = 0; d < river.drops.size(); d++) {
                // An earlier slide may have taken it in.
                if (river.drops.get(d).lip() != lip || river.drops.get(d).kind() != Fall.CURTAIN) continue;
                cells = new Long2ObjectOpenHashMap<>();
                slide(d);
                break;
            }
        }
    }

    // --- what is in the way

    /**
     * Whether something else needs a place: a gallery, another stream or where that lands, water from above or another shape.
     *
     * @param own the strand the shape belongs to
     */
    private boolean taken(double x, double z, double reach, int own) {
        if (river.inflow != null && river.inflow.away(x, z) < reach + 5) return true;
        for (var way : river.tunnels()) {
            for (int i = 0; i < way.size(); i++) if (near(way.x()[i], way.z()[i], x, z, way.half()[i] + 1.5 + reach)) return true;
        }
        Points points = river.points;
        for (int s = 0; s < river.strands.size(); s++) {
            Strand strand = river.strands.get(s);
            if (s == own) continue;
            // The river itself may be as close as its water allows.
            for (int i = strand.from(); i <= strand.to(); i++) {
                if (near(points.x[i], points.z[i], x, z, points.half[i] + 1 + reach)) return true;
            }
            if (!strand.open()) continue;
            int lip = strand.to();
            for (int ahead = 1; ahead <= 7; ahead++) {
                if (near(points.x[lip] + points.dx[lip] * ahead, points.z[lip] + points.dz[lip] * ahead, x, z, points.half[lip] + 1 + reach)) return true;
            }
        }
        for (Form form : river.forms) if (form.near(x, z, reach + 2)) return true;
        return false;
    }

    private static boolean near(double ax, double az, double bx, double bz, double reach) {
        double dx = ax - bx;
        double dz = az - bz;
        return dx * dx + dz * dz < reach * reach;
    }

    /** Whether the land over the cells leaves too little rock, or water on the surface needs it. */
    private boolean breaks() {
        List<int[]> spots = new ArrayList<>();
        for (var entry : cells.long2ObjectEntrySet()) {
            Cell cell = entry.getValue();
            int x = xOf(entry.getLongKey());
            int z = zOf(entry.getLongKey());
            int top = Math.max(cell.roof, (cell.water == NONE ? cell.floor : cell.water) + 4);
            if (UndergroundPlanner.ground(terrain, x, z) - COVER / 2 < top) return true;
            spots.add(new int[]{x, z, top});
        }
        return !spots.isEmpty() && crosses(spots);
    }

    private boolean crosses(List<int[]> spots) {
        // The cave of a lost brook is held against all other water as a whole.
        return !lost() && planner.surface().crosses(spots, river.inflow);
    }

    private boolean lost() {
        return river.inflow != null && river.inflow.lost() != null;
    }

    /** Whether the river may run at its points as they are now: under enough rock and clear of what else is built there. */
    private boolean fits(Points points, int from, int to) {
        List<int[]> spots = new ArrayList<>();
        for (int i = from; i <= to; i += 3) {
            for (int side = -1; side <= 1; side++) {
                double x = points.x[i] - points.dz[i] * 0.7 * side * points.wall[i];
                double z = points.z[i] + points.dx[i] * 0.7 * side * points.wall[i];
                int top = points.level[i] + points.roof[i];
                if (UndergroundPlanner.ground(terrain, x, z) - COVER < top) return false;
                spots.add(new int[]{block(x), block(z), top});
            }
            if (planner.blocked(terrain, block(points.x[i]), block(points.z[i]), points.level[i])) return false;
        }
        return points.level[to] >= planner.bottom() && !crosses(spots);
    }

    /** Takes a shape into the river, with nothing standing or hanging where it is. */
    private void take(Form form, Points points, List<Strand> strands, List<Drop> drops, List<Hall> halls,
                      List<WaterfallEffects.Impact> impacts) {
        points.mark(strands, drops);
        var rocks = new ArrayList<>(river.rocks);
        rocks.removeIf(rock -> form.near(rock.x(), rock.z(), rock.radius() + 1.5));
        var springs = new ArrayList<>(river.springs);
        List<UndergroundRiver.Spring> gone = springs.stream().filter(spring -> form.near(spring.x() + 0.5, spring.z() + 0.5, 3)).toList();
        springs.removeAll(gone);
        var beams = new ArrayList<>(river.beams);
        beams.removeIf(beam -> {
            for (double t = 0; t <= 1; t += 0.05) {
                if (form.near(beam.x0() + (beam.x1() - beam.x0()) * t, beam.z0() + (beam.z1() - beam.z0()) * t, beam.radius() + 1)) return true;
            }
            return false;
        });
        var sounds = new ArrayList<>(impacts);
        sounds.removeIf(impact -> gone.stream().anyMatch(spring -> impact.width() == 1 && spring.x() == impact.base().getX()
                && spring.z() == impact.base().getZ()));
        List<Form> forms = new ArrayList<>(river.forms);
        forms.add(form);
        river = river.with(points, strands, drops, halls, springs, rocks, beams, sounds, forms);
    }

    /** The impacts of the river without those of a fall. */
    private List<WaterfallEffects.Impact> without(Drop fall) {
        int lip = fall.lip();
        double reach = river.points.half[lip] + 7;
        List<WaterfallEffects.Impact> kept = new ArrayList<>(river.impacts);
        kept.removeIf(impact -> impact.base().getY() == fall.pool() + 1
                && near(river.points.x[lip], river.points.z[lip], impact.base().getX(), impact.base().getZ(), reach)
                && river.springs.stream().noneMatch(spring -> spring.x() == impact.base().getX() && spring.z() == impact.base().getZ()));
        return kept;
    }

    private static Direction towards(double dx, double dz) {
        return Direction.getApproximateNearest(dx, 0, dz);
    }

    // --- slides

    /** How high a slide is, and how far it comes down for each block it runs. */
    private static final int LEAST_SLIDE = 6;
    private static final int MOST_SLIDE = 38;
    private static final double GENTLEST = 0.34;
    private static final double STEEPEST = 0.72;
    /** Path points of calm water above a slide, and below it before the next fall. */
    private static final int CALM = 9;
    /** How steeply the rock beside a slide falls away where it runs out into a hall. */
    private static final double FLANK = 1.15;

    /** The path of the river as a slide sees it. */
    private record Path(Points points, int from, int to) implements SlideFalls.Track {
        int nearest(double x, double z) {
            int index = -1;
            double nearest = Double.MAX_VALUE;
            for (int i = from; i <= to; i++) {
                double dx = points.x[i] - x;
                double dz = points.z[i] - z;
                double away = dx * dx + dz * dz;
                if (away < nearest) {
                    nearest = away;
                    index = i;
                }
            }
            return index;
        }

        double beyond(int i, double x, double z) {
            return Math.hypot(points.x[i] - x, points.z[i] - z) - points.half[i];
        }

        @Override
        public double x(int i) {
            return points.x[Math.clamp(i, from, to)];
        }

        @Override
        public double z(int i) {
            return points.z[Math.clamp(i, from, to)];
        }

        @Override
        public double half(int i) {
            return points.half[Math.clamp(i, from, to)];
        }

        @Override
        public int point(int x, int z) {
            int i = nearest(x + 0.5, z + 0.5);
            return beyond(i, x + 0.5, z + 0.5) > 0 ? -1 : i;
        }

        @Override
        public double edge(int x, int z) {
            return -beyond(nearest(x + 0.5, z + 0.5), x + 0.5, z + 0.5);
        }
    }

    /** Lets the river run down a slope in place of a fall and of the small steps before it. */
    private boolean slide(int which) {
        Drop fall = river.drops.get(which);
        Points old = river.points;
        int lip = fall.lip();
        Hall hall = fall.hall() < 0 ? null : river.halls.get(fall.hall());
        UndergroundTheme theme = river.halls.get(old.hall[lip]).theme();
        var drawn = SlideFalls.Nature.of(random, hardness(theme), true);
        // It swings with its bed here, so the cave does too.
        var nature = new SlideFalls.Nature(drawn.pitch(), 0.4 + 0.6 * drawn.broad(), drawn.temper(), drawn.beat(), drawn.follow(), drawn.flare(), drawn.swell(),
                drawn.waves(), 0, drawn.turns(), drawn.pool());
        // A lost brook runs level again before it comes out of its cliff.
        int end = river.length() - (lost() ? 16 : 1);
        int first = lip;
        while (first > CALM + 6 && old.roof[first - 1] > 0 && !inside(first - 1, fall.hall())) first--;
        int[] place = null;
        double best = Double.MAX_VALUE;
        double far = hall == null ? 12 : 0.45 * hall.rim().radius();
        for (int to = lip + 1; to <= Math.min(end - 7, lip + far); to++) {
            if (old.roof[to] == 0 || old.level[to] != fall.pool() || old.level[Math.min(end, to + CALM)] != fall.pool()) break;
            for (int from = Math.min(lip - 1, to - 8); from >= first + CALM; from--) {
                int above = old.level[from - 1];
                if (old.level[from - CALM] != above) continue;
                int down = above - fall.pool();
                double pitch = (double) down / (to - from);
                if (down < LEAST_SLIDE || down > MOST_SLIDE || pitch > STEEPEST || pitch < GENTLEST) continue;
                double worse = 6 * Math.abs(pitch - nature.pitch()) - 0.03 * down + 0.02 * (to - lip);
                if (worse < best) {
                    best = worse;
                    place = new int[]{from, to, above};
                }
            }
        }
        if (place == null) return false;
        int from = place[0];
        int to = place[1];
        int above = place[2];
        int below = fall.pool();
        int run = to - from;
        // Broad ones are rare.
        double room = 4.6 + 4.6 * Math.pow(random.nextDouble(), 1.7);
        long seed = random.nextLong();
        var slide = SlideFalls.Slide.cave(from, to, above, below, nature, room, seed);

        Points points = old.copy(old.size());
        double sway = Math.min(4.5, 0.13 * run) * (0.3 + 0.7 * random.nextDouble());
        for (int i = from; i < to; i++) {
            double aside = sway * 1.4 * UndergroundRiver.noise(seed ^ SALT, i / nature.turns(), 0, 0) * WatercourseBanks.fade(Math.min(1, Math.min(i - from, to - i) / 9.0));
            points.x[i] = old.x[i] - old.dz[i] * aside;
            points.z[i] = old.z[i] + old.dx[i] * aside;
        }
        for (int i = from - 1; i <= to + 1; i++) {
            double dx = points.x[i + 1] - points.x[i - 1];
            double dz = points.z[i + 1] - points.z[i - 1];
            double length = Math.max(1.0E-3, Math.hypot(dx, dz));
            points.dx[i] = dx / length;
            points.dz[i] = dz / length;
        }
        float[] half = Arrays.copyOf(points.half, end + 1);
        int[] depth = Arrays.copyOf(points.depth, end + 1);
        slide.widen(half, depth, new boolean[end + 1]);
        System.arraycopy(half, 0, points.half, 0, half.length);
        System.arraycopy(depth, 0, points.depth, 0, depth.length);
        double shore = between(2, 4.2);
        int height = 6 + random.nextInt(4);
        for (int i = from - CALM; i < Math.min(end, to + CALM); i++) {
            points.isle[i] = 0;
            points.rough[i] = 0;
            double share = WatercourseBanks.fade(Math.clamp((i - from + CALM) / (double) CALM, 0, 1));
            double wide = points.half[i] + shore + 0.8 * UndergroundRiver.noise(seed + 9, i / 8.0, 0, 0);
            points.wall[i] = (float) Math.max(points.half[i] + 1.2, points.wall[i] + (wide - points.wall[i]) * share);
            if (i >= to && hall != null) continue;
            int open = height + (int) Math.round(0.3 * points.half[i] + 1.6 * UndergroundRiver.noise(seed + 10, i / 9.0, 0, 0));
            points.roof[i] = (int) Math.round(points.roof[i] + (open - points.roof[i]) * share);
            if (i >= from && i < to) points.level[i] = slide.level(i);
        }
        if (!fits(points, from - CALM, to)) return false;

        Path path = new Path(points, Math.max(0, from - 14), Math.min(end, to + 14));
        slide.on(path);
        if (slide.covered() < 0.6) return false;
        List<Drop> drops = new ArrayList<>();
        List<Hall> halls = new ArrayList<>(river.halls);
        List<WaterfallEffects.Impact> impacts = new ArrayList<>(river.impacts);
        for (int d = 0; d < river.drops.size(); d++) {
            Drop drop = river.drops.get(d);
            boolean own = d == which;
            if (!own && drop.lip() >= from - 1 && drop.lip() < to) {
                impacts.retainAll(without(drop));
                continue;
            }
            if (own) impacts.retainAll(without(drop));
            if (drop.hall() >= 0 && river.halls.get(drop.hall()).drop() == d) halls.set(drop.hall(), fed(halls.get(drop.hall()), drops.size()));
            drops.add(own ? new Drop(from - 1, to - 1, above, below, Fall.SLIDE, 0, 0, 0, drop.hall()) : drop);
        }
        // The cave as the points alone make it now, for the rock beside the slope.
        Points marked = points.copy(points.size());
        marked.mark(river.strands, drops);
        UndergroundRiver bare = river.with(marked, river.strands, drops, halls, river.springs, river.rocks, river.beams, impacts, river.forms);
        if (!slope(slide, path, bare, hall, from, to, seed) || breaks()) return false;

        int foot = NONE;
        long at = 0;
        double nearest = Double.MAX_VALUE;
        for (var entry : cells.long2ObjectEntrySet()) {
            Cell cell = entry.getValue();
            if (cell.face == null || !cell.face.flows(below + 1)) continue;
            double away = Math.hypot(xOf(entry.getLongKey()) + 0.5 - points.x[to], zOf(entry.getLongKey()) + 0.5 - points.z[to]);
            if (away >= nearest) continue;
            nearest = away;
            at = entry.getLongKey();
            foot = below + 1;
        }
        if (foot != NONE) {
            impacts.add(new WaterfallEffects.Impact(new BlockPos(xOf(at), foot, zOf(at)), Math.clamp(Math.round(2 * points.half[to - 1]), 1, 13), 3,
                    towards(points.dx[to - 1], points.dz[to - 1]), hall == null ? points.roof[to - 1] : hall.top() - hall.pool()));
        }
        int middle = (from + to) / 2;
        take(Form.of(Fall.SLIDE, old.hall[lip], points.x[middle], points.z[middle], below, above, run, cells), points, river.strands, drops, halls, impacts);
        return true;
    }

    private static Hall fed(Hall hall, int drop) {
        return new Hall(hall.x(), hall.z(), hall.rim(), hall.lake(), hall.pool(), hall.top(), hall.tilt(), hall.tiltAngle(), hall.sharp(),
                hall.terraces(), hall.terraceAngle(), hall.wraps(), drop, hall.theme());
    }

    /** Whether a point of the river lies in or close to another hall than one. */
    private boolean inside(int i, int own) {
        for (int h = 0; h < river.halls.size(); h++) {
            if (h == own) continue;
            Hall hall = river.halls.get(h);
            double dx = river.points.x[i] - hall.x();
            double dz = river.points.z[i] - hall.z();
            if (Math.hypot(dx, dz) < hall.rim().at(Math.atan2(dz, dx)) + 5) return true;
        }
        return false;
    }

    /** Lays the slope of a slide, with banks that hold its water and rock that falls away beside it. */
    private boolean slope(SlideFalls.Slide slide, Path path, UndergroundRiver bare, Hall hall, int from, int to, long seed) {
        Points points = path.points;
        double widest = 0;
        for (int i = path.from; i <= path.to; i++) widest = Math.max(widest, points.wall[i]);
        int reach = (int) Math.ceil(widest + (hall == null ? 2 : Math.min(16, slide.drop() / FLANK + 3)));
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = NONE, maxZ = NONE;
        for (int i = from - 7; i <= to + 7; i++) {
            minX = Math.min(minX, block(points.x[i]) - reach);
            minZ = Math.min(minZ, block(points.z[i]) - reach);
            maxX = Math.max(maxX, block(points.x[i]) + reach);
            maxZ = Math.max(maxZ, block(points.z[i]) + reach);
        }
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                int i = path.nearest(x + 0.5, z + 0.5);
                if (path.beyond(i, x + 0.5, z + 0.5) > 0 || i < from - 7 || i > to + 7) continue;
                var column = slide.column(x, z, 3);
                if (column == null) continue;
                if (taken(x + 0.5, z + 0.5, 1, 0)) return false;
                int level = column.level();
                var face = column.face();
                double t = Math.min(1, Math.hypot(points.x[i] - x - 0.5, points.z[i] - z - 0.5) / points.wall[i]);
                int roof = level + (int) Math.round(points.roof[i] * Math.sqrt(1 - t * t));
                if (face == null) {
                    // Nothing about the lip is left to be settled.
                    cells.put(key(x, z), new Cell(column.bed(), level, NONE, roof, false, new FallRelief.Face(level + 1, new byte[1], level, FallRelief.DRY, false)));
                    continue;
                }
                boolean slope = column.bed() == level;
                int crest = face.crest();
                roof = Math.max(roof, face.top() + 2);
                cells.put(key(x, z), slope && face.dry() ? new Cell(crest, NONE, NONE, roof, false, face)
                        : new Cell(Math.min(column.bed(), crest == FallRelief.DRY ? column.bed() : crest), level, face.top(), roof, false, face));
            }
        }
        if (cells.isEmpty()) return false;
        var core = new Long2ObjectOpenHashMap<>(cells);
        int[][] near = bare.pointsNear(minX, minZ, maxX, maxZ);
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (core.containsKey(key(x, z))) continue;
                int hold = NONE;
                boolean beside = false;
                for (int[] side : SIDES) {
                    Cell cell = core.get(key(x + side[0], z + side[1]));
                    if (cell == null) continue;
                    boolean still = cell.water != NONE && cell.floor < cell.water;
                    beside |= !still;
                    hold = Math.max(hold, Math.max(cell.water == NONE ? cell.floor : cell.water, cell.face.hold()));
                }
                int i = path.nearest(x + 0.5, z + 0.5);
                double beyond = path.beyond(i, x + 0.5, z + 0.5);
                boolean along = i >= from && i < to;
                if (!along && !beside) continue;
                double fine = UndergroundRiver.noise(seed + 11, x / 3.5, 0, z / 3.5);
                double broad = UndergroundRiver.noise(seed + 12, x / 8.0, 0, z / 8.0);
                Column drawn = UndergroundFeature.drawn(bare, near, x, z);
                if (drawn == null || drawn.solid()) continue;
                double wide = points.wall[i] - points.half[i];
                double past = Math.max(0, beyond - Math.max(1, wide - 1 + broad));
                int floor = (int) Math.floor(points.level[i] + (past > 0 ? 0.5 - past * FLANK : 0.3 + 0.16 * beyond) + 0.6 * fine);
                if (beside) floor = Math.max(floor, hold);
                boolean wet = drawn.wet();
                // Dry ground that already stands higher is a wall of the cave.
                if (!beside && (wet ? drawn.water() == points.level[to + 1] && floor <= drawn.water() : floor <= drawn.floor())) continue;
                if (!wet) floor = Math.max(floor, drawn.floor());
                if (taken(x + 0.5, z + 0.5, 0, 0)) {
                    if (beside) return false;
                    continue;
                }
                cells.put(key(x, z), Cell.ground(floor, floor + 3));
            }
        }
        return true;
    }

    // --- pools one below the other

    /** Turns a fall into a stair of wide pools that comes down the hall. */
    private boolean pools(int index) {
        Hall hall = river.halls.get(index);
        Drop fall = river.drops.get(hall.drop());
        Points old = river.points;
        int lip = fall.lip();
        int first = fall.firstLip();
        int end = river.length() - 1;
        int height = fall.height();
        int steps = Math.clamp(2 + random.nextInt(2 + height / 5), 2, Math.min(6, height / 2 - 1));
        // Steps of any height, each at least two blocks.
        int[] downs = new int[steps + 1];
        Arrays.fill(downs, 2);
        for (int left = height - 2 * (steps + 1); left > 0; left--) downs[random.nextInt(steps + 1)]++;
        double size = 2.6 + Math.min(4.2, 0.13 * hall.rim().radius()) * random.nextDouble();
        Points points = old.copy(old.size());
        // The pools take the place of the tiers of a tiered fall, too, and reach back into the passage where the hall is small.
        double[] radii = new double[steps];
        int[] lengths = new int[steps];
        int whole = 0;
        for (int s = 0; s < steps; s++) {
            radii[s] = size * between(0.75, 1.3) * (1 + 0.12 * s);
            whole += lengths[s] = (int) Math.round(radii[s] * between(1.15, 1.7));
        }
        first = Math.min(first, lip + (int) (0.6 * hall.rim().radius()) - whole);
        if (first < 12 || first + whole > end - 8 || first + whole <= lip) return false;
        for (int i = first - 6; i <= fall.firstLip(); i++) if (old.level[i] != fall.upper() || old.roof[i] == 0 || inside(i, index)) return false;
        int at = first + 1;
        int level = fall.upper();
        int water = fall.pool();
        record Pool(double x, double z, Outline rim, int level, double reach) {}
        List<Pool> laid = new ArrayList<>();
        for (int s = 0; s < steps; s++) {
            level -= downs[s];
            double radius = radii[s];
            int length = lengths[s];
            int middle = at + length / 2;
            double aside = between(-0.4, 0.4) * radius;
            Outline rim = UndergroundPools.outline(random, radius);
            laid.add(new Pool(old.x[middle] - old.dz[middle] * aside, old.z[middle] + old.dx[middle] * aside, rim, level, radius));
            for (int i = at; i < at + length; i++) {
                points.level[i] = level;
                points.half[i] = (float) Math.max(2, radius * 0.72);
                points.wall[i] = (float) (radius + 2.4);
                points.roof[i] = Math.max(points.roof[i], 6);
                points.depth[i] = 3;
                points.isle[i] = 0;
                points.rough[i] = 0;
            }
            at += length;
        }
        for (int i = at; i <= Math.min(end, at + 3); i++) if (old.level[i] != water) return false;
        if (!fits(points, first, at)) return false;
        List<Drop> drops = new ArrayList<>(river.drops);
        drops.set(hall.drop(), new Drop(first, at - 1, fall.upper(), water, Fall.POOLS, 0, between(-0.6, 0.6), between(0.2, 0.8), index));
        List<WaterfallEffects.Impact> impacts = without(fall);
        Points marked = points.copy(points.size());
        marked.mark(river.strands, drops);
        UndergroundRiver bare = river.with(marked, river.strands, drops, river.halls, river.springs, river.rocks, river.beams, impacts, river.forms);

        int reach = (int) Math.ceil(size * 2.2 + 12);
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = NONE, maxZ = NONE;
        for (Pool pool : laid) {
            minX = Math.min(minX, block(pool.x) - reach);
            minZ = Math.min(minZ, block(pool.z) - reach);
            maxX = Math.max(maxX, block(pool.x) + reach);
            maxZ = Math.max(maxZ, block(pool.z) + reach);
        }
        Path path = new Path(points, Math.max(0, first - 10), Math.min(end, at + 10));
        int[][] near = bare.pointsNear(minX, minZ, maxX, maxZ);
        long seed = random.nextLong();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                int i = path.nearest(x + 0.5, z + 0.5);
                if (i <= first) continue;
                double fine = UndergroundRiver.noise(seed, x / 3.5, 0, z / 3.5);
                double broad = UndergroundRiver.noise(seed + 1, x / 5.0, 0, z / 5.0);
                Cell cell = null;
                double flank = Double.NEGATIVE_INFINITY;
                for (Pool pool : laid) {
                    double dx = x + 0.5 - pool.x;
                    double dz = z + 0.5 - pool.z;
                    double beyond = Math.hypot(dx, dz) - pool.rim.at(Math.atan2(dz, dx)) + 0.4 * fine;
                    if (cell == null && beyond <= 0) {
                        // A rim of rock holds most of its edge, open towards the way down and here and there beside it.
                        boolean ahead = dx * old.dx[lip] + dz * old.dz[lip] > 0.45 * pool.reach;
                        boolean rim = beyond > -1.1 && (ahead ? broad > 0.42 : broad > -0.45);
                        cell = rim ? Cell.ground(pool.level + (fine > 0.35 ? 1 : 0), NONE) : Cell.water(pool.level, pool.level - (beyond < -2 ? 3 : beyond < -1 ? 2 : 1));
                    }
                    if (beyond > 0) flank = Math.max(flank, pool.level - 0.2 - beyond * 1.3 + fine);
                }
                Column drawn = UndergroundFeature.drawn(bare, near, x, z);
                boolean closed = drawn == null || drawn.solid();
                if (cell == null) {
                    if (closed || flank < water + 1 || i >= at || path.beyond(i, x + 0.5, z + 0.5) <= 0.7) continue;
                    if (drawn.wet() ? drawn.water() > water : drawn.floor() >= flank) continue;
                    if (taken(x + 0.5, z + 0.5, 0, 0)) continue;
                    cell = Cell.ground((int) Math.floor(flank), NONE);
                } else if (closed || taken(x + 0.5, z + 0.5, 1, 0)) {
                    // Pools end at the wall.
                    if (closed) continue;
                    return false;
                }
                cells.put(key(x, z), cell);
            }
        }
        if (breaks()) return false;
        int last = at - 1;
        for (int i = first; i <= last; i++) {
            if (points.level[i + 1] > points.level[i] - 3) continue;
            impacts.add(new WaterfallEffects.Impact(BlockPos.containing(points.x[i] + 1.3 * points.dx[i], points.level[i + 1] + 1, points.z[i] + 1.3 * points.dz[i]),
                    Math.clamp((int) points.half[i], 1, 13), points.level[i] - points.level[i + 1], towards(points.dx[i], points.dz[i]), hall.top() - water));
        }
        int middle = (first + at) / 2;
        take(Form.of(Fall.POOLS, index, points.x[middle], points.z[middle], water, fall.upper(), at - first, cells), points, river.strands, drops, river.halls, impacts);
        return true;
    }

    // --- a bowl worn into the rock

    /** Wears a hall round and lets the river fall into it through a narrow notch. */
    private boolean bowl(int index) {
        Hall hall = river.halls.get(index);
        Drop fall = river.drops.get(hall.drop());
        // Galleries were led to the shore the hall had.
        if (river.tunnels().stream().anyMatch(way -> way.hall() == index) || river.halls.size() == 1) return false;
        Points points = river.points.copy(river.points.size());
        int lip = fall.lip();
        Outline was = hall.rim();
        double radius = Math.min(was.radius(), 8 + 0.35 * fall.height() + between(0, 4));
        Outline rim = new Outline(radius, between(1, 1.1), was.axis(), between(0, 0.05), was.phaseTwo(), between(0, 0.05), was.phaseThree(), 0, 0);
        // The lip has to stand at the wall, or the bowl would lie beside the fall.
        double back = Math.atan2(-points.dz[lip], -points.dx[lip]);
        double x = points.x[lip] - Math.cos(back) * rim.at(back) * 0.86;
        double z = points.z[lip] - Math.sin(back) * rim.at(back) * 0.86;
        double moved = Math.hypot(x - hall.x(), z - hall.z());
        if (moved + rim.reach() > was.reach() + 4) return false;
        // A shelf of rock is left around most of the water.
        Outline lake = new Outline(radius - between(1.6, 3), rim.stretch(), rim.axis() + between(-0.3, 0.3), between(0.02, 0.07), between(0, FULL), between(0.02, 0.07), between(0, FULL), 0, 0);
        Hall worn = new Hall(x, z, rim, lake, hall.pool(), hall.top(), hall.tilt() * 0.4, hall.tiltAngle(), between(0.16, 0.26), 0, 0, false, hall.drop(), hall.theme());
        for (int side = 0; side < 16; side++) {
            double angle = side * FULL / 16;
            if (UndergroundPlanner.ground(terrain, x + Math.cos(angle) * rim.at(angle) * 0.9, z + Math.sin(angle) * rim.at(angle) * 0.9) - COVER
                    < worn.roof(angle, 0.9)) return false;
        }
        for (var spring : river.springs) if (near(spring.x(), spring.z(), hall.x(), hall.z(), was.reach()) && !near(spring.x(), spring.z(), x, z, lake.radius() * 0.85)) return false;
        for (Strand strand : river.strands) {
            // Side streams come out of the wall the hall had, and find their way to the lake from a little behind it.
            if (!strand.open() || river.drops.get(points.drop[strand.to()]).hall() != index) continue;
            double sx = points.x[strand.to()] - x;
            double sz = points.z[strand.to()] - z;
            if (Math.hypot(sx, sz) > 1.2 * rim.at(Math.atan2(sz, sx)) + 1) return false;
        }
        double narrow = between(1.3, 2.3);
        int first = fall.firstLip();
        for (int i = Math.max(1, first - 9); i <= lip; i++) {
            double share = WatercourseBanks.fade(Math.clamp((i - first + 9) / 7.0, 0, 1));
            points.half[i] = (float) (points.half[i] + (narrow - points.half[i]) * share);
            points.wall[i] = (float) Math.max(points.half[i] + 1.2, points.wall[i] + (narrow + 2.2 - points.wall[i]) * share);
            // The tiers of a tiered fall are worn away.
            if (i > first) points.level[i] = fall.upper();
        }
        List<Drop> drops = new ArrayList<>(river.drops);
        drops.set(hall.drop(), new Drop(lip, lip, fall.upper(), fall.pool(), Fall.BOWL, between(-0.3, 0.3), between(0, 1), 0.3, index));
        List<Hall> halls = new ArrayList<>(river.halls);
        halls.set(index, worn);
        // The deep of the bowl lies where the water has fallen in for ages.
        double deepX = points.x[lip] + points.dx[lip] * (2.5 + radius * 0.35);
        double deepZ = points.z[lip] + points.dz[lip] * (2.5 + radius * 0.35);
        int deep = 4 + Math.min(5, fall.height() / 5);
        int reach = (int) Math.ceil(radius);
        for (int bx = block(deepX) - reach; bx <= deepX + reach; bx++) {
            for (int bz = block(deepZ) - reach; bz <= deepZ + reach; bz++) {
                double hx = bx + 0.5 - x;
                double hz = bz + 0.5 - z;
                if (Math.hypot(hx, hz) > worn.lakeAt(Math.atan2(hz, hx)) - 1.5) continue;
                double along = (bx + 0.5 - points.x[lip]) * points.dx[lip] + (bz + 0.5 - points.z[lip]) * points.dz[lip];
                if (along < 1.5) continue;
                double away = Math.hypot(bx + 0.5 - deepX, bz + 0.5 - deepZ) / (0.75 * radius);
                if (away >= 1) continue;
                if (taken(bx + 0.5, bz + 0.5, 0.5, 0)) return false;
                cells.put(key(bx, bz), Cell.water(hall.pool(), hall.pool() - 2 - (int) Math.round((deep - 2) * (1 - away * away))));
            }
        }
        if (cells.size() < 20 || hall.pool() - deep < planner.bottom() - 8 || !fits(points, first - 4, lip) || breaks()) return false;
        List<WaterfallEffects.Impact> impacts = without(fall);
        impacts.add(new WaterfallEffects.Impact(BlockPos.containing(points.x[lip] + 1.3 * points.dx[lip], hall.pool() + 1, points.z[lip] + 1.3 * points.dz[lip]),
                Math.clamp((int) narrow, 1, 13), Math.clamp(fall.height(), 3, 192), towards(points.dx[lip], points.dz[lip]), hall.top() - hall.pool()));
        take(Form.of(Fall.BOWL, index, points.x[lip], points.z[lip], hall.pool(), fall.upper(), 2 * radius, cells), points, river.strands, drops, halls, impacts);
        return true;
    }

    // --- shafts in the floor of a hall

    /** The river and the hall columns were last looked at in, the points around it and the columns themselves. */
    private UndergroundRiver looked;
    private int seen;
    private int[][] close;
    private final Long2ObjectOpenHashMap<Optional<Column>> known = new Long2ObjectOpenHashMap<>();

    /** A column of the river as it is so far. */
    private Column column(int hall, int x, int z) {
        if (looked != river || seen != hall) {
            looked = river;
            seen = hall;
            known.clear();
            Hall of = river.halls.get(hall);
            int reach = (int) of.rim().reach() + 8;
            close = river.pointsNear(block(of.x()) - reach, block(of.z()) - reach, block(of.x()) + reach, block(of.z()) + reach);
        }
        return known.computeIfAbsent(key(x, z), key -> Optional.ofNullable(UndergroundFeature.drawn(river, close, x, z))).orElse(null);
    }

    private boolean lake(int hall, double x, double z) {
        Column column = column(hall, block(x), block(z));
        return column != null && column.wet() && column.water() == river.halls.get(hall).pool();
    }

    /** Whether a round place in a hall lies clear of the falls into it, and of the river's way on where that has one. */
    private boolean free(int hall, double x, double z, double reach) {
        Points points = river.points;
        for (Drop drop : river.drops) {
            int lip = drop.lip();
            for (int ahead = 0; ahead <= 6 && drop.hall() == hall; ahead += 2) {
                if (near(points.x[lip] + points.dx[lip] * ahead, points.z[lip] + points.dz[lip] * ahead, x, z, reach + points.half[lip] + 3)) return false;
            }
        }
        int pool = river.halls.get(hall).pool();
        boolean last = hall == river.halls.size() - 1;
        for (int i = 0; i < river.length(); i++) {
            // The last lake has no way out but this one.
            if (last && points.level[i] == pool) continue;
            if (near(points.x[i], points.z[i], x, z, reach + 0.6 * points.half[i] + 0.5)) return false;
        }
        return !taken(x, z, reach, 0);
    }

    /** Lets a lake fall into a shaft in its middle from all sides. */
    private boolean ring(int index) {
        Hall hall = river.halls.get(index);
        double most = Math.min(10, 0.46 * hall.lake().radius());
        Outline rim = UndergroundPools.outline(random, 3 + (most - 3) * Math.pow(random.nextDouble(), 1.2));
        int deep = Math.min(hall.pool() - planner.bottom() - 1, 5 + (int) (between(0, 9) + 1.8 * rim.radius() * random.nextDouble()));
        if (deep < 5) return false;
        for (int tries = 0; tries < 60; tries++) {
            double angle = between(0, FULL);
            double away = hall.lakeAt(angle) * Math.sqrt(random.nextDouble());
            double x = hall.x() + Math.cos(angle) * away;
            double z = hall.z() + Math.sin(angle) * away;
            if (!free(index, x, z, rim.reach() + 1)) continue;
            boolean water = true;
            int dry = 0;
            for (int k = 0; k < 32 && water; k++) {
                double way = k * FULL / 32;
                for (double beyond = 0; beyond <= 2; beyond++) {
                    double r = rim.at(way) + beyond;
                    if (!lake(index, x + Math.cos(way) * r, z + Math.sin(way) * r)) dry++;
                }
                // A gap here and there in the ring of falling water is no harm.
                water = dry <= 9;
            }
            int level = hall.pool() - deep;
            if (!water || planner.blocked(terrain, block(x), block(z), level)) continue;
            // Some have a rock at the bottom to climb out on.
            double isle = rim.radius() > 4 && random.nextDouble() < 0.5 ? rim.radius() * between(0.25, 0.4) : 0;
            int reach = (int) Math.ceil(rim.reach()) + 1;
            for (int bx = block(x) - reach; bx <= x + reach; bx++) {
                for (int bz = block(z) - reach; bz <= z + reach; bz++) {
                    double dx = bx + 0.5 - x;
                    double dz = bz + 0.5 - z;
                    double middle = Math.hypot(dx, dz);
                    double beyond = middle - rim.at(Math.atan2(dz, dx));
                    if (beyond > 0) continue;
                    cells.put(key(bx, bz), middle < isle ? Cell.ground(level + (middle < isle * 0.5 ? 1 : 0), NONE)
                            : Cell.water(level, level - (beyond < -1.5 ? 4 : 3)));
                }
            }
            if (breaks()) return false;
            List<WaterfallEffects.Impact> impacts = new ArrayList<>(river.impacts);
            for (int k = 0; k < 4; k++) {
                double way = (k + 0.5) * FULL / 4;
                double r = rim.at(way) - 0.7;
                impacts.add(new WaterfallEffects.Impact(BlockPos.containing(x + Math.cos(way) * r, level + 1, z + Math.sin(way) * r),
                        Math.clamp((int) (rim.radius() * 0.7), 1, 13), deep, towards(-Math.cos(way), -Math.sin(way)), hall.top() - level));
            }
            take(Form.of(Fall.RING, index, x, z, level, hall.pool(), 2 * rim.radius(), cells), river.points.copy(river.points.size()), river.strands, river.drops, river.halls, impacts);
            return true;
        }
        return false;
    }

    /** Lets a lake run down along the wall of a shaft, round and round, before it falls to the bottom. */
    private boolean spiral(int index) {
        Hall hall = river.halls.get(index);
        double radius = Math.min(between(7, 14), 0.64 * hall.rim().radius());
        // How wide the water with its rim is, and how far the spiral draws in with each turn.
        double wide = between(3.4, 4.6);
        double turns = random.nextDouble() < 0.45 ? Math.min(2.3, (radius - 2.2) / wide - 1) : 0;
        if (turns < 1.1) turns = between(0.75, 0.97);
        double narrows = turns > 1 ? wide : between(0.1, 0.7) * wide;
        if (radius - narrows * turns - wide < 1.6) return false;
        int spin = random.nextBoolean() ? 1 : -1;
        // Short stretches of level water with steps of two or three blocks between them.
        List<double[]> steps = new ArrayList<>();
        int down = 0;
        for (double at = between(2.5, 5); ; ) {
            double around = FULL * (radius - narrows * at / (FULL * radius) - wide / 2);
            if (at / around >= turns - 0.05) break;
            down += random.nextInt(4) == 0 ? 3 : 2;
            steps.add(new double[]{at / around, down});
            at += between(3.5, 7.5);
        }
        int deep = down + 3 + random.nextInt(4);
        if (steps.size() < 3 || hall.pool() - deep < planner.bottom()) return false;
        double wall = radius + 1.4;
        for (int tries = 0; tries < 40; tries++) {
            double angle = between(0, FULL);
            double away = Math.max(0, hall.rim().at(angle) - wall) * Math.sqrt(random.nextDouble());
            double x = hall.x() + Math.cos(angle) * away;
            double z = hall.z() + Math.sin(angle) * away;
            if (!free(index, x, z, wall)) continue;
            boolean open = true;
            int closed = 0;
            for (int k = 0; k < 32 && open; k++) {
                double way = k * FULL / 32;
                Column column = column(index, block(x + Math.cos(way) * wall), block(z + Math.sin(way) * wall));
                // It may be cut into the wall of the hall on one side.
                if (column == null || column.solid()) open = ++closed <= 11;
                else open = (column.wet() ? column.water() == hall.pool() : column.floor() <= hall.pool() + 6);
            }
            // The water comes in where the lake lies against the wall.
            double entry = between(0, FULL);
            boolean fed = false;
            for (int k = 0; k < 16 && open && !fed; k++) {
                entry += FULL / 16;
                fed = true;
                for (double arc = 0.8; arc < 3.4 && fed; arc += 0.6) {
                    double way = entry + spin * arc / radius;
                    fed = lake(index, x + Math.cos(way) * (wall + 0.8), z + Math.sin(way) * (wall + 0.8))
                            && lake(index, x + Math.cos(way) * (wall + 2), z + Math.sin(way) * (wall + 2));
                }
            }
            open &= fed;
            int bottom = hall.pool() - deep;
            if (!open || planner.blocked(terrain, block(x), block(z), bottom)) continue;
            long seed = random.nextLong();
            int reach = (int) Math.ceil(wall);
            for (int bx = block(x) - reach; bx <= x + reach; bx++) {
                for (int bz = block(z) - reach; bz <= z + reach; bz++) {
                    double dx = bx + 0.5 - x;
                    double dz = bz + 0.5 - z;
                    double middle = Math.hypot(dx, dz);
                    if (middle > wall) continue;
                    double part = spin * (Math.atan2(dz, dx) - entry) / FULL;
                    part -= Math.floor(part);
                    double fine = UndergroundRiver.noise(seed, bx / 3.0, 0, bz / 3.0);
                    Cell cell = null;
                    for (int k = 0; part + k <= turns && cell == null; k++) {
                        double u = part + k;
                        double outer = radius - narrows * u;
                        if (middle > outer || middle <= outer - wide) continue;
                        int level = hall.pool();
                        for (double[] step : steps) if (u >= step[0]) level = hall.pool() - (int) step[1];
                        boolean start = k == 0 && part * FULL * middle < 1.2;
                        boolean rim = middle < outer - wide + 1.25;
                        cell = start ? Cell.ground(hall.pool() + 1, NONE) : rim && fine < 0.5 ? Cell.ground(level + (fine < -0.4 ? 1 : 0), NONE)
                                : Cell.water(level, level - 1);
                    }
                    if (cell == null) {
                        boolean outside = middle > radius - narrows * part;
                        double arc = part * FULL * radius;
                        if (outside && middle > radius - 0.2 && arc >= 1.2 && arc < 3.3) cell = Cell.water(hall.pool(), hall.pool() - 1);
                        else if (outside) cell = Cell.ground(hall.pool() + 1 + (fine > 0.3 ? 1 : 0), NONE);
                        else cell = Cell.water(bottom, bottom - 3);
                    }
                    cells.put(key(bx, bz), new Cell(cell.floor, cell.water, NONE, hall.pool() + 5, false, null));
                }
            }
            if (breaks()) return false;
            double last = entry + spin * turns * FULL;
            double r = Math.max(0, radius - narrows * turns - wide - 0.6);
            List<WaterfallEffects.Impact> impacts = new ArrayList<>(river.impacts);
            impacts.add(new WaterfallEffects.Impact(BlockPos.containing(x + Math.cos(last) * r, bottom + 1, z + Math.sin(last) * r), 2, Math.max(3, deep - down),
                    towards(-Math.cos(last), -Math.sin(last)), hall.top() - bottom));
            take(Form.of(Fall.SPIRAL, index, x, z, bottom, hall.pool(), 2 * radius, cells), river.points.copy(river.points.size()), river.strands, river.drops, river.halls, impacts);
            return true;
        }
        return false;
    }

    // --- two rivers into one lake

    /** Parts the river before its fall, so that it comes down twice, side by side. */
    private boolean pair(int index) {
        Hall hall = river.halls.get(index);
        Drop fall = river.drops.get(hall.drop());
        Points old = river.points;
        int lip = fall.lip();
        if (fall.firstLip() != lip) return false;
        int length = 14 + random.nextInt(11);
        int start = lip - length;
        if (start < 8) return false;
        for (int i = start - 2; i <= lip; i++) if (old.level[i] != fall.upper() || old.roof[i] == 0 || inside(i, index)) return false;
        double main = old.half[lip];
        double half = Math.clamp(main * between(0.7, 1.15), 1.9, 6);
        double off = (random.nextBoolean() ? 1 : -1) * (main + half + between(2.2, 6));
        // They seldom fall from the same line.
        int longer = random.nextInt(5) - 2;
        int count = length + longer + 1;
        int from = old.size();
        Points points = old.copy(from + count);
        for (int k = 0; k < count; k++) {
            int i = Math.min(lip, start + k);
            double past = start + k - i;
            double aside = off * WatercourseBanks.fade(Math.min(1, k / (length * 0.72)));
            points.x[from + k] = old.x[i] + old.dx[i] * past - old.dz[i] * aside;
            points.z[from + k] = old.z[i] + old.dz[i] * past + old.dx[i] * aside;
            points.level[from + k] = fall.upper();
            double share = Math.min(1, k / 6.0);
            points.half[from + k] = (float) (old.half[start] + (half - old.half[start]) * share);
            points.wall[from + k] = points.half[from + k] + 2.2F;
            points.roof[from + k] = Math.max(6, old.roof[i]);
            points.depth[from + k] = 2;
            points.hall[from + k] = old.hall[i];
            points.drop[from + k] = -1;
        }
        int last = from + count - 1;
        for (int i = from; i <= last; i++) {
            int a = Math.max(from, i - 1);
            int b = Math.min(last, i + 1);
            double dx = points.x[b] - points.x[a];
            double dz = points.z[b] - points.z[a];
            double span = Math.max(1.0E-3, Math.hypot(dx, dz));
            points.dx[i] = dx / span;
            points.dz[i] = dz / span;
        }
        for (int i = from; i <= last; i += 2) if (taken(points.x[i], points.z[i], points.wall[i], 0)) return false;
        for (int ahead = 0; ahead < 6; ahead += 2) {
            if (taken(points.x[last] + points.dx[last] * ahead, points.z[last] + points.dz[last] * ahead, half + 1, 0)) return false;
        }
        // It has to come out of the wall over the hall, not beside it.
        double hx = points.x[last] + 3 * points.dx[last] - hall.x();
        double hz = points.z[last] + 3 * points.dz[last] - hall.z();
        if (Math.hypot(hx, hz) > hall.rim().at(Math.atan2(hz, hx)) * 0.9 || !fits(points, from, last)) return false;
        List<Strand> strands = new ArrayList<>(river.strands);
        strands.add(new Strand(from, last, true));
        List<Drop> drops = new ArrayList<>(river.drops);
        drops.set(hall.drop(), new Drop(lip, lip, fall.upper(), fall.pool(), Fall.PAIR, fall.skew(), fall.bow() * 0.5, fall.jag(), index));
        drops.add(new Drop(last, last, fall.upper(), hall.pool(), Fall.PAIR, between(-0.3, 0.3), between(-0.5, 1.5), between(0, 1), index));
        List<WaterfallEffects.Impact> impacts = new ArrayList<>(river.impacts);
        impacts.add(new WaterfallEffects.Impact(BlockPos.containing(points.x[last] + 1.3 * points.dx[last], hall.pool() + 1, points.z[last] + 1.3 * points.dz[last]),
                Math.clamp((int) half, 1, 13), Math.clamp(fall.height(), 3, 192), towards(points.dx[last], points.dz[last]), hall.top() - hall.pool()));
        take(Form.of(Fall.PAIR, index, (points.x[last] + points.x[lip]) / 2, (points.z[last] + points.z[lip]) / 2, hall.pool(), fall.upper(),
                Math.abs(off) + main + half, cells), points, strands, drops, river.halls, impacts);
        return true;
    }

    // --- a hole high in a wall

    /** Lets a side stream come out of a hole that is worn into the wall higher up. */
    private boolean keyhole(int index) {
        Hall hall = river.halls.get(index);
        List<Integer> streams = new ArrayList<>();
        for (int s = 1; s < river.strands.size(); s++) {
            Strand strand = river.strands.get(s);
            if (strand.open() && river.drops.get(river.points.drop[strand.to()]).hall() == index) streams.add(s);
        }
        if (streams.isEmpty()) return false;
        int s = streams.get(random.nextInt(streams.size()));
        Strand strand = river.strands.get(s);
        Points points = river.points.copy(river.points.size());
        int lip = strand.to();
        int which = points.drop[lip];
        Drop fall = river.drops.get(which);
        // The roof comes down towards the wall. Rock has to stay between it and the hole, or no hole is to be seen.
        int roof = hall.top();
        for (double ahead = 1.5; ahead <= 3.5; ahead++) {
            Column before = column(index, block(points.x[lip] + ahead * points.dx[lip]), block(points.z[lip] + ahead * points.dz[lip]));
            if (before != null && !before.solid()) roof = Math.min(roof, before.roof());
        }
        int slot = 4 + random.nextInt(4);
        int most = roof - hall.pool() - slot - 3;
        int height = (int) (most * between(0.6, 1));
        if (height < 7) return false;
        double half = between(1.2, 2);
        // A round hole, a slot, or a slot with a round foot like a keyhole.
        int form = random.nextInt(3);
        for (int i = strand.from(); i <= lip; i++) {
            points.level[i] = hall.pool() + height;
            points.half[i] = (float) half;
            points.wall[i] = (float) (half + (lip - i < 5 ? 1.2 : 2));
            points.roof[i] = 6;
            points.isle[i] = 0;
        }
        if (!fits(points, strand.from(), lip)) return false;
        List<Drop> drops = new ArrayList<>(river.drops);
        int upper = hall.pool() + height;
        drops.set(which, new Drop(lip, lip, upper, hall.pool(), Fall.KEYHOLE, 0, 0, 0.2, index));
        for (int x = block(points.x[lip]) - 8; x <= points.x[lip] + 8; x++) {
            for (int z = block(points.z[lip]) - 8; z <= points.z[lip] + 8; z++) {
                double dx = x + 0.5 - points.x[lip];
                double dz = z + 0.5 - points.z[lip];
                double along = dx * points.dx[lip] + dz * points.dz[lip];
                double side = Math.abs(dz * points.dx[lip] - dx * points.dz[lip]);
                if (along > 0.5 || along < -4.5 || side > half + 0.9) continue;
                double round = Math.sqrt(Math.max(0, 1 - side * side / ((half + 1) * (half + 1))));
                int open = switch (form) {
                    case 0 -> 2 + (int) Math.round((half + 1) * round);
                    case 1 -> side < 1.2 ? slot : 2;
                    default -> Math.max(2 + (int) Math.round(half * round), side < 0.8 ? slot + 1 : 0);
                };
                boolean water = side <= half;
                cells.put(key(x, z), new Cell(water ? upper - 1 : upper, water ? upper : NONE, NONE, upper + open, true, null));
            }
        }
        for (long key : cells.keySet()) if (taken(xOf(key) + 0.5, zOf(key) + 0.5, 0.5, s)) return false;
        if (breaks()) return false;
        List<WaterfallEffects.Impact> impacts = without(fall);
        impacts.add(new WaterfallEffects.Impact(BlockPos.containing(points.x[lip] + 1.3 * points.dx[lip], hall.pool() + 1, points.z[lip] + 1.3 * points.dz[lip]),
                Math.clamp((int) half, 1, 13), Math.clamp(height, 3, 192), towards(points.dx[lip], points.dz[lip]), hall.top() - hall.pool()));
        take(Form.of(Fall.KEYHOLE, index, points.x[lip], points.z[lip], hall.pool(), upper, 2 * half, cells), points, river.strands, drops, river.halls, impacts);
        return true;
    }

    // --- water out of a wall

    /** Lets water seep out of the wall of a hall in many thin threads, into a strip of water along its foot. */
    private boolean weeping(int index) {
        Hall hall = river.halls.get(index);
        int room = hall.top() - hall.pool();
        if (room < 8) return false;
        double middle = between(0, FULL);
        double wide = between(0.5, 1) * Math.min(1, 16 / hall.rim().radius()) * 1.6;
        int pool = hall.pool();
        long seed = random.nextLong();
        int reach = (int) hall.rim().reach() + 4;
        // The open columns right at the wall, and the rock behind them.
        List<long[]> niches = new ArrayList<>();
        var strip = new Long2ObjectOpenHashMap<Cell>();
        for (int x = block(hall.x()) - reach; x <= hall.x() + reach; x++) {
            for (int z = block(hall.z()) - reach; z <= hall.z() + reach; z++) {
                double hx = x + 0.5 - hall.x();
                double hz = z + 0.5 - hall.z();
                double angle = Math.atan2(hz, hx);
                if (Math.abs(Math.IEEEremainder(angle - middle, FULL)) > wide || Math.hypot(hx, hz) < 0.45 * hall.rim().at(angle)) continue;
                Column column = column(index, x, z);
                if (column == null || column.solid()) continue;
                if (column.wet() ? column.water() != pool : column.floor() > pool + 5) continue;
                double wall = Double.MAX_VALUE;
                for (int dx = -3; dx <= 3; dx++) {
                    for (int dz = -3; dz <= 3; dz++) {
                        double away = Math.hypot(dx, dz);
                        if (away >= wall || away > 3.2) continue;
                        Column beside = column(index, x + dx, z + dz);
                        if (beside == null || beside.solid()) wall = away;
                    }
                }
                double width = 2 + 0.9 * UndergroundRiver.noise(seed, x / 5.0, 0, z / 5.0);
                if (wall > width + 0.3) continue;
                if (taken(x + 0.5, z + 0.5, 1, -1)) continue;
                strip.put(key(x, z), Cell.water(pool, pool - 2));
            }
        }
        if (strip.size() < 12) return false;
        var holes = new Long2ObjectOpenHashMap<Cell>();
        int lowest = Math.max(4, room / 4);
        int highest = Math.min(26, (int) (room * between(0.6, 0.95)));
        if (highest <= lowest) return false;
        // The seam the water comes out of rises and falls along the wall.
        double seam = between(0.3, 1);
        List<Long> order = new ArrayList<>(strip.keySet());
        order.sort(null);
        for (long key : order) {
            for (int[] side : SIDES) {
                int x = xOf(key) + side[0];
                int z = zOf(key) + side[1];
                Column rock = column(index, x, z);
                if (strip.containsKey(key(x, z)) || holes.containsKey(key(x, z)) || rock != null && !rock.solid()) continue;
                long hash = WatercoursePlanner.mix(seed, x, z);
                if ((hash & 7) > 4) continue;
                double wave = 0.5 + 0.5 * UndergroundRiver.noise(seed + 1, x / 6.0, 0, z / 6.0);
                int level = pool + lowest + (int) ((highest - lowest) * Math.clamp(seam * wave + 0.25 * ((hash >> 8 & 255) / 255.0), 0, 1));
                boolean apart = true;
                for (int[] next : SIDES) {
                    Cell other = holes.get(key(x + next[0], z + next[1]));
                    if (other != null) apart &= other.water == level;
                    Column open = column(index, x + next[0], z + next[1]);
                    // It opens to nothing but the strip.
                    apart &= open == null || open.solid() || strip.containsKey(key(x + next[0], z + next[1]));
                }
                // Behind the wall lies nothing else.
                for (int i = 0; i < river.points.size() && apart; i++) {
                    apart = !near(river.points.x[i], river.points.z[i], x + 0.5, z + 0.5, river.points.wall[i] + 2);
                }
                if (!apart || taken(x + 0.5, z + 0.5, 1.5, -1)) continue;
                holes.put(key(x, z), new Cell(level - 1, level, NONE, level + 2, true, null));
                niches.add(new long[]{key, level});
                break;
            }
        }
        if (niches.size() < 6) return false;
        cells.putAll(strip);
        cells.putAll(holes);
        if (breaks()) return false;
        int top = pool;
        List<WaterfallEffects.Impact> impacts = new ArrayList<>(river.impacts);
        for (int i = 0; i < niches.size(); i++) {
            int x = xOf(niches.get(i)[0]);
            int z = zOf(niches.get(i)[0]);
            top = Math.max(top, (int) niches.get(i)[1]);
            if (i % 5 == 2) {
                impacts.add(new WaterfallEffects.Impact(new BlockPos(x, pool + 1, z), 1, Math.clamp(niches.get(i)[1] - pool, 3, 192),
                        towards(hall.x() - x, hall.z() - z), room));
            }
        }
        double r = hall.rim().at(middle) * 0.9;
        take(Form.of(Fall.WEEPING, index, hall.x() + Math.cos(middle) * r, hall.z() + Math.sin(middle) * r, pool, top, niches.size(), cells),
                river.points.copy(river.points.size()), river.strands, river.drops, river.halls, impacts);
        return true;
    }
}
