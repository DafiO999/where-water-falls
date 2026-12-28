package wherewaterfalls;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * The rock that carries an underground river where it crosses open caves. Beds, banks and floors there would otherwise
 * hang in the cave as a shelf two blocks thick. A low gap is filled down to the cave's floor; over a higher one the
 * rock hangs down unevenly, thickens towards the cave's walls, slopes away beyond the edge of the floor and stands on
 * a pillar here and there. Roofs and walls that are thin shells between a cavern and a cave are thickened too. Caves
 * stay passable: what hangs keeps clear of their floor, and pillars only stand where there is a way around them.
 *
 * <p>Every chunk works this out from the river's plan and from the caves as they were before the river, which each
 * chunk notes down before it is carved. Neighbours therefore agree whatever order they generate in.
 */
final class UndergroundBracing {
    /** How far around a chunk its rock depends on the caves. */
    private static final int RING = 7;
    private static final int SIZE = 16 + 2 * RING;
    /** How far below a floor a pillar still reaches the ground. */
    static final int DEEPEST = 26;
    /** Natural rock this thick under a floor needs no help. */
    private static final int ENOUGH = 9;
    /** Open height kept under what hangs from above. */
    private static final int CLEAR = 3;
    /** How far beyond the edge of a floor its rock slopes away. */
    private static final int SHOULDER = 3;
    /** Pillars stand at most one to a square of this many blocks. */
    private static final int SPACING = 9;
    private static final double PILLARS = 0.6;
    private static final int NONE = Integer.MIN_VALUE;
    private static final long SALT = 0x42726163696E67L;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** The caves a chunk had around the river before it was carved, see {@link Caves#runs}. */
    private static final WaterfallPlatform.Attachment<List<Integer>> CAVES =
            WaterfallPlatform.attachment("underground_caves", Codec.INT.listOf());

    private final UndergroundRiver river;
    private final UndergroundFeature.Column[][] field;
    private final UndergroundFeature.Column[][] plan;
    private final Caves[][] caves = new Caves[3][3];
    private final int x0;
    private final int z0;
    private final int chunkX;
    private final int chunkZ;
    private final UndergroundFeature.Neighbours neighbours;
    private final List<Pillar> pillars = new ArrayList<>();
    private final List<BlockPos> rock = new ArrayList<>();
    /** What put each block of rock where it is, kept only for {@link UndergroundLinksCheck}. */
    private Map<BlockPos, String> parts;
    private String part;

    private UndergroundBracing(UndergroundRiver river, UndergroundFeature.Column[][] field, ChunkPos chunk,
                               UndergroundFeature.Neighbours neighbours, UndergroundFeature.Column[][] plan, Caves own) {
        this.river = river;
        this.field = field;
        this.neighbours = neighbours;
        chunkX = chunk.x();
        chunkZ = chunk.z();
        x0 = chunk.getMinBlockX();
        z0 = chunk.getMinBlockZ();
        caves[1][1] = own;
        this.plan = plan;
    }

    /** Makes the class known at start-up: a chunk that is read before its marks are registered loses them. */
    static void register() {}

    /**
     * Notes down the caves of a chunk that is about to be carved and works out what carries the river over them.
     */
    static Rock of(UndergroundRiver river, UndergroundFeature.Column[][] field, ChunkPos chunk,
                                   ChunkAccess access, UndergroundFeature.Neighbours neighbours) {
        UndergroundFeature.Column[][] plan = plan(river, chunk);
        Caves own = note(plan, access);
        if (own == null || own.open.isEmpty()) return new Rock(List.of(), List.of());
        UndergroundBracing bracing = new UndergroundBracing(river, field, chunk, neighbours, plan, own);
        bracing.work(access);
        List<BlockPos> dug = UndergroundPassages.keep(river, field, plan, RING, bracing::cave, access, own.low, own.high,
                bracing.rock);
        return new Rock(bracing.rock, dug);
    }

    /**
     * What a chunk's caves need.
     *
     * @param places the places that have to be rock
     * @param dug    rock that has to go, so that caves stay connected
     */
    record Rock(List<BlockPos> places, List<BlockPos> dug) {}

    /** What a chunk had open before the river, for as long as the chunk keeps its notes; now, where it has none. */
    static Predicate<BlockPos> before(ChunkAccess access) {
        Caves caves = new Caves(access, CAVES.get(access));
        return pos -> caves.open(pos.getX() & 15, pos.getY(), pos.getZ() & 15);
    }

    /** The places a complete chunk's rock was put, each with the name of what put it there. */
    static Map<BlockPos, String> parts(UndergroundRiver river, UndergroundFeature.Column[][] field, ChunkPos chunk,
                                       ChunkAccess access, UndergroundFeature.Neighbours neighbours) {
        List<Integer> runs = CAVES.get(access);
        if (runs == null) return Map.of();
        UndergroundBracing bracing = new UndergroundBracing(river, field, chunk, neighbours, plan(river, chunk),
                new Caves(access, runs));
        bracing.parts = new HashMap<>();
        bracing.work(access);
        return bracing.parts;
    }

    private void work(ChunkAccess access) {
        pillars();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                UndergroundFeature.Column column = field[dx + 1][dz + 1];
                int sky = access.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, dx, dz);
                if (floor(column)) {
                    part = "under";
                    under(column, dx, dz);
                    part = "over";
                    over(column, dx, dz, sky);
                } else if (column == null || column.solid()) {
                    part = "shoulder";
                    shoulder(dx, dz, sky);
                    part = "wall";
                    wall(dx, dz, sky);
                }
                part = "pillar";
                stand(column, dx, dz);
            }
        }
    }

    /**
     * Notes down the caves of a chunk the river passes by without touching it. Read later, they would already hold
     * what the game has grown in them, and the rock next to them would depend on which chunk came first.
     */
    static void note(UndergroundRiver river, ChunkPos chunk, ChunkAccess access) {
        int x = chunk.getMinBlockX();
        int z = chunk.getMinBlockZ();
        if (river.intersects(x - RING, z - RING, x + 15 + RING, z + 15 + RING)) note(plan(river, chunk), access);
    }

    private static UndergroundFeature.Column[][] plan(UndergroundRiver river, ChunkPos chunk) {
        return UndergroundFeature.planned(river, chunk.getMinBlockX() - RING, chunk.getMinBlockZ() - RING, SIZE);
    }

    private static Caves note(UndergroundFeature.Column[][] plan, ChunkAccess access) {
        int low = Integer.MAX_VALUE;
        int high = NONE;
        for (UndergroundFeature.Column[] row : plan) {
            for (UndergroundFeature.Column column : row) {
                if (!floor(column)) continue;
                low = Math.min(low, base(column));
                high = Math.max(high, column.roof());
            }
        }
        if (high == NONE) return null;
        Caves caves = Caves.read(access, Math.max(access.getMinY() + 1, low - DEEPEST - 4), high + 8);
        CAVES.set(access, caves.over(CAVES.get(access)).runs());
        return caves;
    }

    /** Fills the places that are still open with the stone of the land, and opens the ways between caves. */
    static void fill(ChunkAccess access, Rock rock, BiConsumer<BlockPos, BlockState> writer) {
        for (BlockPos pos : rock.dug) {
            writer.accept(pos, Blocks.AIR.defaultBlockState());
            // What grew on the ground or hung from the roof that is gone.
            for (int step : new int[]{1, -1}) {
                for (BlockPos on = pos.above(step); ; on = on.above(step)) {
                    BlockState state = access.getBlockState(on);
                    if (state.isAir() || !state.getFluidState().isEmpty() || WatercourseFeature.holds(state)
                            || state.isCollisionShapeFullBlock(access, on)) {
                        break;
                    }
                    writer.accept(on, Blocks.AIR.defaultBlockState());
                }
            }
        }
        for (BlockPos pos : rock.places) {
            BlockState state = access.getBlockState(pos);
            if (!WatercourseFeature.holds(state) || state.getBlock() instanceof FallingBlock) writer.accept(pos, stone(pos));
        }
    }

    /** The stone of the depths, which gives way to deepslate over the same few blocks as in the land around. */
    private static BlockState stone(BlockPos pos) {
        boolean deep = pos.getY() <= 0 || pos.getY() < 8
                && (WatercoursePlanner.mix(SALT + pos.getY(), pos.getX(), pos.getZ()) >>> 40) % 8 >= pos.getY();
        return (deep ? Blocks.DEEPSLATE : Blocks.STONE).defaultBlockState();
    }

    /** Whether a column has a floor of the river's own, not the open ground of a mouth. */
    private static boolean floor(UndergroundFeature.Column column) {
        return column != null && !column.solid() && !column.outside();
    }

    /** The highest rock under everything a column opens. */
    static int base(UndergroundFeature.Column column) {
        return column.behind() == NONE ? column.floor() : Math.min(column.floor(), column.ledge());
    }

    /** Whether a place was rock before the river and still is, by the plan; {@code i} and {@code j} count from the ring. */
    private boolean rock(int i, int y, int j) {
        UndergroundFeature.Column column = plan[i][j];
        return !(column != null && column.open(y)) && !cave(i - RING, y, j - RING);
    }

    /** Whether a place was open before the river; counted from the chunk's first column, up to a chunk beyond it. */
    private boolean cave(int dx, int y, int dz) {
        int a = (dx >> 4) + 1;
        int b = (dz >> 4) + 1;
        if (caves[a][b] == null) {
            ChunkAccess access = neighbours.at(chunkX + a - 1, chunkZ + b - 1);
            caves[a][b] = new Caves(access, access == null ? null : CAVES.get(access));
        }
        return caves[a][b].open(dx & 15, y, dz & 15);
    }

    private double noise(int of, double x, double y, double z) {
        return UndergroundRiver.noise((river.key ^ SALT) + of, x, y, z);
    }

    /** How far rock hangs below a floor here, before anything near it is looked at. */
    private double hang(int x, int z, int base) {
        double broad = noise(0, x / 11.0, base / 16.0, z / 11.0);
        double fine = noise(1, x / 4.5, base / 16.0, z / 4.5);
        double tip = noise(2, x / 2.3, base / 16.0, z / 2.3);
        return 5.8 + broad * 4 + fine * 2.2 + Math.max(0, tip - 0.3) * (7 + broad * 5);
    }

    /** Thickens the rock under a floor. */
    private void under(UndergroundFeature.Column column, int dx, int dz) {
        if (column.behind() != NONE) {
            // The lip over a hollow behind a fall.
            for (int y = column.behind() + 1; y < column.floor(); y++) if (cave(dx, y, dz)) add(dx, y, dz);
        }
        int base = base(column);
        int top = base;
        while (top > base - ENOUGH && !cave(dx, top, dz)) top--;
        if (top == base - ENOUGH) return;
        int ground = top;
        while (ground > top - DEEPEST && cave(dx, ground, dz)) ground--;
        // The floor's own two blocks are laid in any case.
        int gap = Math.min(top, base - UndergroundFeature.FOOTING) - ground;
        int x = x0 + dx;
        int z = z0 + dz;
        double fine = noise(3, x / 5.0, base / 9.0, z / 5.0);
        // Low crevices close; a little higher they close in broad stretches and stay open in others.
        double shut = noise(9, x / 12.0, base / 16.0, z / 12.0);
        if (gap <= CLEAR + (shut > 0.15 ? 2 : shut > -0.15 ? 1 : 0)) {
            for (int y = top; y > ground; y--) add(dx, y, dz);
            return;
        }
        // Thinner towards an edge that hangs free.
        double hang = hang(x, z, base) * Math.min(1, 0.5 + 0.13 * edge(dx, base, dz));
        double reach = 4.6 + fine * 2.2;
        double depth = Math.min(11 + fine * 3, (base - ground) * 0.8);
        int lowest = ground + CLEAR + (fine > 0.25 ? 1 : 0);
        for (int y = top; y > lowest; y--) {
            int below = base - y;
            if (!cave(dx, y, dz)) break;
            double corbel = below >= depth ? 0 : reach * Math.pow(1 - below / depth, 1.2);
            if (below < hang || corbel > 1 && toWall(dx, y, dz, corbel)) add(dx, y, dz);
        }
    }

    /** Whether the cave's own wall stands within a distance at this height. */
    private boolean toWall(int dx, int y, int dz, double distance) {
        int most = (int) Math.min(RING, distance);
        for (int a = -most; a <= most; a++) {
            for (int b = -most; b <= most; b++) {
                if (a * a + b * b <= distance * distance && rock(dx + a + RING, y, dz + b + RING)) return true;
            }
        }
        return false;
    }

    /** How many blocks away the floor ends over the open cave, up to a few. */
    private double edge(int dx, int y, int dz) {
        double nearest = 5;
        for (int a = -4; a <= 4; a++) {
            for (int b = -4; b <= 4; b++) {
                double away = Math.hypot(a, b);
                if (away < nearest && !floor(plan[dx + a + RING][dz + b + RING]) && cave(dx + a, y, dz + b)) nearest = away;
            }
        }
        return nearest;
    }

    /** Lets the rock under a floor slope away beyond its edge, so the edge doesn't stand in the cave like a wall. */
    private void shoulder(int dx, int dz, int sky) {
        double nearest = SHOULDER + 0.5;
        UndergroundFeature.Column beside = null;
        for (int a = -SHOULDER; a <= SHOULDER; a++) {
            for (int b = -SHOULDER; b <= SHOULDER; b++) {
                double away = Math.hypot(a, b);
                if (away >= nearest || !floor(plan[dx + a + RING][dz + b + RING])) continue;
                nearest = away;
                beside = plan[dx + a + RING][dz + b + RING];
            }
        }
        if (beside == null) return;
        int x = x0 + dx;
        int z = z0 + dz;
        int base = base(beside);
        double fine = noise(4, x / 3.5, base / 9.0, z / 3.5);
        double broad = noise(5, x / 8.0, base / 16.0, z / 8.0);
        int rim = beside.wet() && beside.behind() == NONE ? beside.water() - 1 : base;
        int top = rim - (int) Math.round(nearest * (0.7 + fine * 0.5));
        int bottom = base - (int) Math.round(hang(x, z, base) * 0.6 * (1 - nearest / (SHOULDER + 1.2 + broad)));
        if (top >= sky || top < bottom) return;
        while (top > bottom && !cave(dx, top, dz)) top--;
        int ground = top;
        while (ground > bottom - CLEAR - 1 && cave(dx, ground, dz)) ground--;
        if (ground >= bottom - CLEAR && top - ground > CLEAR + 1) bottom = Math.max(bottom, ground + CLEAR + 1);
        for (int y = top; y >= bottom && cave(dx, y, dz); y--) add(dx, y, dz);
    }

    /** Lays rock on a roof that is only a thin sheet under the floor of a cave above. */
    private void over(UndergroundFeature.Column column, int dx, int dz, int sky) {
        if (column.sunk()) return;
        int y = Math.max(column.roof(), column.spring()) + 1;
        int sheet = 0;
        while (sheet < 3 && !cave(dx, y + sheet, dz)) sheet++;
        if (sheet == 0 || sheet == 3) return;
        y += sheet;
        double fine = noise(6, (x0 + dx) / 4.0, y / 9.0, (z0 + dz) / 4.0);
        int more = 3 - sheet + (fine > 0.2 ? 1 : fine < -0.35 ? -1 : 0);
        for (int k = 0; k < more + CLEAR; k++) if (y + k >= sky || !cave(dx, y + k, dz)) return;
        for (int k = 0; k < more; k++) add(dx, y + k, dz);
    }

    /** Thickens a wall that is only a thin sheet between a cavern and a cave beside it. */
    private void wall(int dx, int dz, int sky) {
        for (int[] side : SIDES) {
            for (int away = 2; away <= 4; away++) {
                UndergroundFeature.Column column = plan[dx + side[0] * away + RING][dz + side[1] * away + RING];
                if (!floor(column)) continue;
                for (int y = base(column) + 1; y <= Math.min(column.roof(), sky - 1); y++) {
                    if (!column.open(y) || !cave(dx, y, dz)) continue;
                    // Between here and the cavern there must be rock; where the cave opens into it, it stays open.
                    boolean sheet = false;
                    for (int k = 1; k < away; k++) sheet |= rock(dx + side[0] * k + RING, y, dz + side[1] * k + RING);
                    double rough = noise(7, (x0 + dx) / 4.0, y / 4.0, (z0 + dz) / 4.0);
                    if (!sheet || rough < away * 0.3 - 1.1) continue;
                    boolean room = true;
                    for (int k = 1; k <= CLEAR; k++) room &= cave(dx - side[0] * k, y, dz - side[1] * k);
                    if (room) add(dx, y, dz);
                }
            }
        }
    }

    /**
     * A pillar from a cave's floor to the rock above.
     *
     * @param lean how far its middle moves on the way up
     */
    private record Pillar(double x, double z, int ground, int top, double radius, double leanX, double leanZ) {}

    /** Finds the pillars that reach into this chunk. Each depends only on the plan and caves around its own middle. */
    private void pillars() {
        for (int gx = Math.floorDiv(x0 - RING, SPACING); gx <= Math.floorDiv(x0 + 15 + RING, SPACING); gx++) {
            for (int gz = Math.floorDiv(z0 - RING, SPACING); gz <= Math.floorDiv(z0 + 15 + RING, SPACING); gz++) {
                long roll = WatercoursePlanner.mix(river.key ^ SALT, gx, gz);
                if ((roll >>> 48) / 65536.0 >= PILLARS) continue;
                int dx = gx * SPACING + (int) Math.floorMod(roll, (long) SPACING) - x0;
                int dz = gz * SPACING + (int) Math.floorMod(roll >> 8, (long) SPACING) - z0;
                if (dx < 1 - RING || dx > 14 + RING || dz < 1 - RING || dz > 14 + RING) continue;
                UndergroundFeature.Column column = plan[dx + RING][dz + RING];
                if (!floor(column)) continue;
                int base = base(column);
                int top = base;
                while (top > base - ENOUGH && !cave(dx, top, dz)) top--;
                int ground = top;
                while (ground > base - DEEPEST && cave(dx, ground, dz)) ground--;
                if (top - ground < CLEAR + 2 || ground == base - DEEPEST) continue;
                // Only where there is a way around it.
                int around = 0;
                for (int k = 0; k < 8; k++) {
                    int ax = dx + (int) Math.round(Math.cos(k * Math.PI / 4) * 5);
                    int az = dz + (int) Math.round(Math.sin(k * Math.PI / 4) * 5);
                    if (cave(ax, ground + 3, az)) around++;
                }
                if (around < 7) continue;
                double way = (roll >>> 16 & 255) / 256.0 * Math.PI * 2;
                double lean = (roll >>> 24 & 255) / 256.0 * Math.min(1.8, (base - ground) * 0.14);
                double radius = 1.1 + (roll >>> 32 & 255) / 256.0 * 1.3 + (base - ground) * 0.03;
                pillars.add(new Pillar(x0 + dx + 0.5, z0 + dz + 0.5, ground, base - 1, radius, Math.cos(way) * lean,
                        Math.sin(way) * lean));
            }
        }
    }

    /** Adds the pillars that pass through a column: wide at both ends, narrow and rough between them. */
    private void stand(UndergroundFeature.Column column, int dx, int dz) {
        for (Pillar pillar : pillars) {
            double ax = x0 + dx + 0.5 - pillar.x;
            double az = z0 + dz + 0.5 - pillar.z;
            if (ax * ax + az * az > (RING - 1) * (RING - 1)) continue;
            int height = pillar.top - pillar.ground;
            // Its foot follows the ground around it a little way down.
            for (int y = pillar.top; y > pillar.ground - 3; y--) {
                if (column != null && column.open(y) || !cave(dx, y, dz)) continue;
                double up = Math.clamp((double) (y - pillar.ground) / height, 0, 1);
                double flare = Math.pow(Math.abs(up * 2 - 1), 2.4);
                double radius = pillar.radius * (0.8 + flare * (up > 0.5 ? 1.1 : 0.8))
                        + noise(8, (x0 + dx) / 3.0, y / 4.0, (z0 + dz) / 3.0) * 0.8;
                double away = Math.hypot(ax - pillar.leanX * (up - 0.5), az - pillar.leanZ * (up - 0.5));
                if (away < Math.min(RING - 2, radius)) add(dx, y, dz);
            }
        }
    }

    private void add(int dx, int y, int dz) {
        UndergroundFeature.Column column = field[dx + 1][dz + 1];
        if (column == null || !column.open(y) && !column.still(y) && !column.falling(y)) {
            BlockPos pos = new BlockPos(x0 + dx, y, z0 + dz);
            rock.add(pos);
            if (parts != null) parts.putIfAbsent(pos, part);
        }
    }

    /** What was open in a chunk before the river, over the heights around it; read from the blocks beyond those. */
    private static final class Caves {
        private final ChunkAccess access;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private final BitSet open = new BitSet();
        private int low = Integer.MAX_VALUE;
        private int high = NONE;

        Caves(ChunkAccess access, List<Integer> runs) {
            this.access = access;
            if (runs == null || runs.size() < 2) return;
            low = runs.get(0);
            high = runs.get(1);
            for (int i = 2; i < runs.size(); i++) {
                int run = runs.get(i);
                for (int k = 0; k < run >>> 20; k++) open.set((run >> 8 & 4095) + k << 8 | run & 255);
            }
        }

        static Caves read(ChunkAccess access, int low, int high) {
            Caves caves = new Caves(access, null);
            caves.low = low;
            caves.high = high;
            for (int y = low; y <= high; y++) {
                int index = access.getSectionIndex(y);
                if (index < 0 || index >= access.getSections().length) continue;
                var section = access.getSection(index);
                if (y == low || (y & 15) == 0) {
                    // Most of the depths is solid; whole sections are passed over.
                    if (!section.maybeHas(state -> !WatercourseFeature.holds(state))) {
                        y |= 15;
                        continue;
                    }
                }
                for (int i = 0; i < 256; i++) {
                    if (!WatercourseFeature.holds(section.getBlockState(i & 15, y & 15, i >> 4))) caves.open.set(y - low << 8 | i);
                }
            }
            return caves;
        }

        /** These caves together with those noted for another river far above or below, which were read first. */
        Caves over(List<Integer> noted) {
            Caves first = new Caves(null, noted);
            if (first.high == NONE || first.low == low && first.high == high) return this;
            Caves all = read(access, Math.min(low, first.low), Math.max(high, first.high));
            for (int y = first.low; y <= first.high; y++) {
                for (int i = 0; i < 256; i++) all.open.set(y - all.low << 8 | i, first.open.get(y - first.low << 8 | i));
            }
            return all;
        }

        /** The two heights, then every open stretch of a column as its place, its height above the lower one and its length. */
        List<Integer> runs() {
            List<Integer> runs = new ArrayList<>(List.of(low, high));
            for (int i = 0; i < 256; i++) {
                for (int y = 0; y <= high - low; y++) {
                    int from = y;
                    while (y <= high - low && open.get(y << 8 | i)) y++;
                    if (y > from) runs.add(y - from << 20 | from << 8 | i);
                }
            }
            return runs;
        }

        boolean open(int x, int y, int z) {
            if (y >= low && y <= high) return open.get(y - low << 8 | z << 4 | x);
            return access != null && !WatercourseFeature.holds(access.getBlockState(
                    pos.set(access.getPos().getMinBlockX() + x, y, access.getPos().getMinBlockZ() + z)));
        }
    }
}
