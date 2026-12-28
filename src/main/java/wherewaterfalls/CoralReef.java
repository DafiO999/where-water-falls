package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.BaseCoralWallFanBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.TallSeagrassBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

import java.util.SplittableRandom;

/**
 * What lives in a {@link CoralLagoon}: heads, tables, branches and ridges of coral in gardens with sand between them, fans
 * and plants on them, sea pickles and seagrass. Gardens stand thick along rocks and ledges and thin out where the fall
 * stirs the water. Two of the five corals lead in each lagoon, and every patch of it leans to one of them.
 *
 * <p>All of it is drawn with the plan and not while chunks are made, as coral only lives with water beside it: what would
 * have none is dead coral from the start.
 */
final class CoralReef {
    static final String[] NAMES = {"tube", "brain", "bubble", "fire", "horn"};
    private static final int KINDS = 5;
    /** Blocks of the reef: the first of five kinds each, and for fans on walls the first of four sides for each kind. */
    static final byte LIVE = 1;
    static final byte DEAD = 6;
    static final byte PLANT = 11;
    static final byte FAN = 16;
    static final byte WALL = 21;
    static final byte PICKLES = 41;
    static final byte GRASS = 45;
    static final byte TALL = 46;
    static final byte TOP = 47;

    private static final Block[] LIVING = {Blocks.TUBE_CORAL_BLOCK, Blocks.BRAIN_CORAL_BLOCK, Blocks.BUBBLE_CORAL_BLOCK, Blocks.FIRE_CORAL_BLOCK,
            Blocks.HORN_CORAL_BLOCK};
    static final Block[] OLD = {Blocks.DEAD_TUBE_CORAL_BLOCK, Blocks.DEAD_BRAIN_CORAL_BLOCK, Blocks.DEAD_BUBBLE_CORAL_BLOCK,
            Blocks.DEAD_FIRE_CORAL_BLOCK, Blocks.DEAD_HORN_CORAL_BLOCK};
    private static final Block[] PLANTS = {Blocks.TUBE_CORAL, Blocks.BRAIN_CORAL, Blocks.BUBBLE_CORAL, Blocks.FIRE_CORAL, Blocks.HORN_CORAL};
    private static final Block[] FANS = {Blocks.TUBE_CORAL_FAN, Blocks.BRAIN_CORAL_FAN, Blocks.BUBBLE_CORAL_FAN, Blocks.FIRE_CORAL_FAN,
            Blocks.HORN_CORAL_FAN};
    private static final Block[] WALL_FANS = {Blocks.TUBE_CORAL_WALL_FAN, Blocks.BRAIN_CORAL_WALL_FAN, Blocks.BUBBLE_CORAL_WALL_FAN,
            Blocks.FIRE_CORAL_WALL_FAN, Blocks.HORN_CORAL_WALL_FAN};
    /** The way fans on walls look, away from what holds them; their sides in {@link CoralFalls#SIDES}. */
    private static final Direction[] WAYS = {Direction.EAST, Direction.WEST, Direction.SOUTH, Direction.NORTH};

    private static final long GARDEN_SALT = 40;
    private static final long PATCH_SALT = 41;
    private static final long HEAD_SALT = 42;
    private static final long CROWN_SALT = 43;
    private static final long GLOW_SALT = 44;
    private static final long GRASS_SALT = 45;
    /** Spacing of the places heads grow at, and size of the patches of one colour. */
    private static final int HEADS = 4;
    private static final int PATCH = 9;

    private final CoralLagoon lagoon;
    private final long seed;
    private final int sea;

    private CoralReef(CoralLagoon lagoon) {
        this.lagoon = lagoon;
        seed = lagoon.seed;
        sea = lagoon.sea;
    }

    static void grow(CoralLagoon lagoon, SplittableRandom random) {
        // Which of them lead differs from lagoon to lagoon, and by how much.
        int[] order = {0, 1, 2, 3, 4};
        for (int i = KINDS - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            int kept = order[i];
            order[i] = order[j];
            order[j] = kept;
        }
        double all = 0;
        for (int i = 0; i < KINDS; i++) {
            double much = Math.pow(0.6, i) * (0.7 + 0.6 * random.nextDouble());
            lagoon.colours[order[i]] = much;
            all += much;
        }
        for (int i = 0; i < KINDS; i++) lagoon.colours[i] /= all;
        var reef = new CoralReef(lagoon);
        reef.heads();
        reef.crowns();
        reef.meadows();
        reef.pockets();
        reef.living();
    }

    // --- where things may stand ---

    /** Whether the reef knows the floor of a column under the sea. */
    private boolean known(int c) {
        return lagoon.level[c] == sea || !lagoon.wet(c) && !lagoon.bar[c] && lagoon.sea(c) && lagoon.low[c] > lagoon.natural[c];
    }

    private int depth(int c) {
        return sea - lagoon.ground(c);
    }

    private static boolean solid(byte code) {
        return code >= LIVE && code < PLANT;
    }

    /** Whether water stands at a place, with or without a plant in it. */
    private boolean water(int c, int y) {
        return c >= 0 && y <= sea && known(c) && y > lagoon.ground(c) && !solid(at(c, y));
    }

    private byte at(int c, int y) {
        return lagoon.reef.get(CoralLagoon.key(c, y));
    }

    private boolean free(int c, int y) {
        return water(c, y) && at(c, y) == 0;
    }

    private void put(int c, int y, int code) {
        lagoon.reef.put(CoralLagoon.key(c, y), (byte) code);
    }

    private int x(int c) {
        return lagoon.x0 + c / lagoon.deep;
    }

    private int z(int c) {
        return lagoon.z0 + c % lagoon.deep;
    }

    private double noise(long salt, int c, double scale) {
        return WatercourseBanks.noise(seed + salt, x(c) / scale, z(c) / scale);
    }

    private static double part(long hash, int which) {
        return ((hash >>> 12 * which & 0xFFF) + 0.5) / 0x1000;
    }

    /** How thick coral stands in a column, from 0 to 1. */
    private double thick(int c) {
        double garden = 0.4 + 0.75 * noise(GARDEN_SALT, c, 8.5) + 0.35 * noise(GARDEN_SALT + 10, c, 3.6);
        // It likes something to hold on to: rock beside it, and the edge down into the sea.
        boolean rock = false;
        for (int k = 0; k < 8 && !rock; k++) {
            int n = lagoon.index(x(c) + (int) Math.round(3 * Math.cos(k * Math.PI / 4)), z(c) + (int) Math.round(3 * Math.sin(k * Math.PI / 4)));
            rock = n >= 0 && !lagoon.open(n) && lagoon.ground(n) >= sea + 3;
        }
        if (rock) garden += 0.35;
        if (lagoon.level[c] != sea) garden += 0.15;
        return Math.clamp(garden, 0, 1) * Math.clamp((lagoon.fall[c] - 2.5) / 8, 0, 1);
    }

    /** The coral of the patch a column lies in. */
    private int colour(int c) {
        int x = x(c);
        int z = z(c);
        int px = Math.floorDiv(x, PATCH);
        int pz = Math.floorDiv(z, PATCH);
        double nearest = Double.MAX_VALUE;
        long own = 0;
        for (int i = px - 1; i <= px + 1; i++) {
            for (int j = pz - 1; j <= pz + 1; j++) {
                long hash = WatercoursePlanner.mix(seed + PATCH_SALT, i, j);
                double away = Math.hypot((i + part(hash, 0)) * PATCH - x, (j + part(hash, 1)) * PATCH - z);
                if (away >= nearest) continue;
                nearest = away;
                own = hash;
            }
        }
        return kind(part(own, 2));
    }

    private int kind(double roll) {
        for (int i = 0; i < KINDS - 1; i++) {
            if (roll < lagoon.colours[i]) return i;
            roll -= lagoon.colours[i];
        }
        return KINDS - 1;
    }

    // --- coral ---

    private void heads() {
        for (int i = Math.floorDiv(lagoon.x0, HEADS); i <= Math.floorDiv(lagoon.x0 + lagoon.wide, HEADS); i++) {
            for (int j = Math.floorDiv(lagoon.z0, HEADS); j <= Math.floorDiv(lagoon.z0 + lagoon.deep, HEADS); j++) {
                var random = new SplittableRandom(WatercoursePlanner.mix(seed + HEAD_SALT, i, j));
                int c = lagoon.index(i * HEADS + random.nextInt(HEADS), j * HEADS + random.nextInt(HEADS));
                if (c < 0 || !known(c)) continue;
                int depth = depth(c);
                double thick = thick(c);
                if (depth < 2 || depth > 8 || random.nextDouble() > 0.05 + 0.95 * thick) continue;
                int kind = random.nextDouble() < 0.72 ? colour(c) : kind(random.nextDouble());
                boolean dead = random.nextDouble() < 0.06;
                int code = (dead ? DEAD : LIVE) + kind;
                // Never up to the surface, so that all of it stays under water.
                int most = Math.min(depth - 1, 5);
                double big = Math.pow(random.nextDouble(), 1.3) * (0.4 + 0.6 * thick);
                double form = random.nextDouble();
                if (form < 0.45 || most < 2) dome(c, code, 0.8 + 1.9 * big, Math.max(1, Math.min(most, 1 + (int) (random.nextDouble() * (1 + 2.6 * big)))));
                else if (form < 0.62 && most >= 2) table(c, code, 1.1 + 1.5 * big, 2 + random.nextInt(most - 1), random);
                else if (form < 0.86) branches(c, code, most, 2 + (int) (3.4 * big), random);
                else ridge(c, code, 1.6 + 3.4 * big, 0.7 + 0.5 * random.nextDouble(), 1 + random.nextInt(Math.min(2, most)), Math.PI * random.nextDouble());
            }
        }
        // Low coral grows right on the floor of the gardens.
        for (int c = 0; c < lagoon.level.length; c++) {
            if (!known(c) || depth(c) < 2 || depth(c) > 7) continue;
            double thick = thick(c);
            long hash = WatercoursePlanner.mix(seed + HEAD_SALT + 1, x(c), z(c));
            if (part(hash, 0) < 0.4 * (thick - 0.4)) put(c, lagoon.ground(c), LIVE + colour(c));
        }
    }

    private void block(int c, int y, int code) {
        if (c >= 0 && y < sea && water(c, y)) put(c, y, code);
    }

    private void dome(int c, int code, double radius, int tall) {
        int reach = (int) Math.ceil(radius);
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                int n = lagoon.index(x(c) + dx, z(c) + dz);
                double away = Math.hypot(dx, dz) + 0.3 * WatercourseBanks.noise(seed + HEAD_SALT + 2, (x(c) + dx) / 1.7, (z(c) + dz) / 1.7);
                if (n < 0 || away > radius || !known(n)) continue;
                int up = Math.max(1, (int) Math.round(tall * Math.sqrt(Math.max(0, 1 - away * away / (radius * radius + 0.5)))));
                for (int y = lagoon.ground(n) + 1; y <= lagoon.ground(c) + up; y++) block(n, y, code);
            }
        }
    }

    /** A plate on a stem. */
    private void table(int c, int code, double radius, int tall, SplittableRandom random) {
        int at = lagoon.ground(c) + tall;
        for (int y = lagoon.ground(c) + 1; y <= at; y++) block(c, y, code);
        int reach = (int) Math.ceil(radius);
        double lean = random.nextDouble() - 0.5;
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                if (Math.hypot(dx * (1 + 0.4 * lean), dz * (1 - 0.4 * lean)) <= radius) block(lagoon.index(x(c) + dx, z(c) + dz), at, code);
            }
        }
    }

    /** Arms that climb out from one foot. */
    private void branches(int c, int code, int most, int arms, SplittableRandom random) {
        int foot = lagoon.ground(c) + 1;
        block(c, foot, code);
        int first = random.nextInt(4);
        for (int arm = 0; arm < arms; arm++) {
            int at = c;
            int y = foot;
            int steps = 2 + random.nextInt(3 + most);
            for (int step = 0; step < steps; step++) {
                int next = at;
                int to = y;
                // Always side by side or one on the other, so that no part of it floats.
                if (random.nextDouble() < 0.52 && y < foot + most - 1) to++;
                else next = lagoon.beside(at, CoralFalls.SIDES[(first + arm + (random.nextInt(4) == 0 ? 1 : 0)) & 3]);
                if (next < 0 || to >= sea || !water(next, to) && !solid(at(next, to))) break;
                at = next;
                y = to;
                block(at, y, code);
            }
        }
    }

    private void ridge(int c, int code, double length, double half, int tall, double turn) {
        int reach = (int) Math.ceil(length);
        double cos = Math.cos(turn);
        double sin = Math.sin(turn);
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                double along = dx * cos + dz * sin;
                double aside = dz * cos - dx * sin + 0.7 * WatercourseBanks.noise(seed + HEAD_SALT + 3, (x(c) + dx) / 3.0, (z(c) + dz) / 3.0);
                double in = Math.hypot(along / length, aside / half);
                int n = lagoon.index(x(c) + dx, z(c) + dz);
                if (in > 1 || n < 0 || !known(n)) continue;
                for (int y = 1; y <= (in < 0.6 ? tall : 1); y++) block(n, lagoon.ground(n) + y, code);
            }
        }
    }

    /** What grows on coral. */
    private void crowns() {
        for (int c = 0; c < lagoon.level.length; c++) {
            if (!known(c)) continue;
            for (int y = lagoon.ground(c); y < sea; y++) {
                byte code = at(c, y);
                if (!solid(code) || code >= DEAD) continue;
                long hash = WatercoursePlanner.mix(seed + CROWN_SALT + 31L * y, x(c), z(c));
                int kind = part(hash, 0) < 0.6 ? code - LIVE : kind(part(hash, 1));
                boolean glows = noise(GLOW_SALT, c, 7) > 0.2;
                if (free(c, y + 1)) {
                    double roll = part(hash, 2);
                    double pickles = glows ? 0.34 : 0.03;
                    if (roll < pickles) put(c, y + 1, PICKLES + (int) (4 * part(hash, 3)));
                    else if (roll < pickles + 0.3) put(c, y + 1, PLANT + kind);
                    else if (roll < pickles + 0.5) put(c, y + 1, FAN + kind);
                }
                for (int side = 0; side < 4; side++) {
                    int n = lagoon.beside(c, CoralFalls.SIDES[side]);
                    // Something at the foot stands on the floor, and doesn't hang on the side of coral.
                    if (n < 0 || !free(n, y) || part(WatercoursePlanner.mix(hash, side, y), 0) > 0.26) continue;
                    put(n, y, WALL + 4 * kind + side);
                }
            }
        }
    }

    /** Seagrass and single plants on the sand between. */
    private void meadows() {
        for (int c = 0; c < lagoon.level.length; c++) {
            if (!known(c)) continue;
            int y = lagoon.ground(c) + 1;
            if (!free(c, y) || solid(at(c, y - 1))) continue;
            long hash = WatercoursePlanner.mix(seed + GRASS_SALT, x(c), z(c));
            double roll = part(hash, 0);
            double thick = thick(c);
            if (lagoon.fall[c] < 3.5) continue;
            double meadow = noise(GRASS_SALT + 1, c, 7) - 0.45 * thick;
            if (roll < 0.09 * thick) put(c, y, (part(hash, 1) < 0.5 ? PLANT : FAN) + colour(c));
            else if (roll < 0.09 * thick + (noise(GLOW_SALT, c, 7) > 0.35 ? 0.09 : 0.006)) put(c, y, PICKLES + (int) (3 * part(hash, 1)));
            else if (part(hash, 2) < Math.clamp(1.6 * meadow - 0.14, 0.008, 0.65)) {
                if (y < sea && free(c, y + 1) && part(hash, 3) < 0.2) {
                    put(c, y, TALL);
                    put(c, y + 1, TOP);
                } else put(c, y, GRASS);
            }
        }
    }

    /** Fills single blocks of water that the reef shut in, which would keep coral alive only as long as nothing else fills them. */
    private void pockets() {
        for (int c = 0; c < lagoon.level.length; c++) {
            if (!known(c)) continue;
            for (int y = lagoon.ground(c) + 1; y < sea; y++) {
                if (water(c, y) && !water(c, y + 1) && !water(c, y - 1) && !beside(c, y)) put(c, y, DEAD + colour(c));
            }
        }
    }

    /** Whether water stands beside a place, that of the sea around the reef included. */
    private boolean beside(int c, int y) {
        for (int[] side : CoralFalls.SIDES) {
            int n = lagoon.beside(c, side);
            if (n < 0 || water(n, y) || !known(n) && lagoon.open(n) && y > lagoon.ground(n)) return true;
        }
        return false;
    }

    /** Turns coral into dead coral wherever it would have no water beside it. */
    private void living() {
        for (var entry : lagoon.reef.int2ByteEntrySet()) {
            byte code = entry.getByteValue();
            if (code < LIVE || code >= DEAD) continue;
            int c = entry.getIntKey() >>> 9;
            int y = (entry.getIntKey() & 511) - 128;
            boolean wet = water(c, y + 1) || water(c, y - 1);
            for (int[] side : CoralFalls.SIDES) wet |= water(lagoon.beside(c, side), y);
            if (!wet) entry.setValue((byte) (code - LIVE + DEAD));
        }
    }

    // --- telling about it ---

    /** How many blocks of living coral there are, plants and fans among them. */
    static int living(CoralLagoon lagoon) {
        int count = 0;
        for (byte code : lagoon.reef.values()) if (code < DEAD || code >= PLANT && code < PICKLES) count++;
        return count;
    }

    static int most(double[] colours) {
        int most = 0;
        for (int i = 1; i < KINDS; i++) if (colours[i] > colours[most]) most = i;
        return most;
    }

    // --- its blocks ---

    static BlockState state(byte code) {
        if (code < DEAD) return LIVING[code - LIVE].defaultBlockState();
        if (code < PLANT) return OLD[code - DEAD].defaultBlockState();
        // Plants and fans of coral stand in water by themselves, and so do sea pickles.
        if (code < FAN) return PLANTS[code - PLANT].defaultBlockState();
        if (code < WALL) return FANS[code - FAN].defaultBlockState();
        if (code < PICKLES) {
            return WALL_FANS[(code - WALL) / 4].defaultBlockState().setValue(BaseCoralWallFanBlock.FACING, WAYS[(code - WALL) % 4]);
        }
        if (code < GRASS) return Blocks.SEA_PICKLE.defaultBlockState().setValue(SeaPickleBlock.PICKLES, code - PICKLES + 1);
        if (code == GRASS) return Blocks.SEAGRASS.defaultBlockState();
        return Blocks.TALL_SEAGRASS.defaultBlockState().setValue(TallSeagrassBlock.HALF, code == TALL ? DoubleBlockHalf.LOWER : DoubleBlockHalf.UPPER);
    }

    static boolean rock(byte code) {
        return solid(code);
    }

    /** Whether living coral grows under the water around a place at its surface. */
    static boolean near(ServerLevel level, BlockPos surface) {
        int found = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = -12; x <= 12; x += 3) {
            for (int z = -12; z <= 12; z += 3) {
                if (level.getChunkSource().getChunkNow(surface.getX() + x >> 4, surface.getZ() + z >> 4) == null) continue;
                for (int down = 1; down <= 5; down++) {
                    var state = level.getBlockState(pos.setWithOffset(surface, x, -down, z));
                    if (!state.is(BlockTags.CORAL_BLOCKS) && !state.is(BlockTags.CORALS)) continue;
                    if (++found == 4) return true;
                    break;
                }
            }
        }
        return false;
    }
}
