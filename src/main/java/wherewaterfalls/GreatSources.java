package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import wherewaterfalls.Watercourse.Cell;
import wherewaterfalls.Watercourse.Node;
import wherewaterfalls.WatercourseFeature.Column;
import wherewaterfalls.WatercourseFeature.Kind;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;

/**
 * The great waters that feed the big falls: lakes a few hundred blocks wide, and small seas behind the colossal ones. A
 * lake grows from the water its fall already has out over the land that lies about as high, so it runs up the valleys in
 * long bays and leaves the hills as headlands and islands. It is planned once its fall is settled, which therefore never
 * fails for want of room: where the land has little of it, the lake just stays small.
 *
 * <p>For the courses around it, a lake is a course of its own with a cell no brook has, whose water is everywhere the same.
 */
final class GreatSources {
    private static final long SALT = 0x4772656174536561L;
    /** The lattice a lake grows on, whose heights all searches share. */
    private static final int STEP = 8;
    /** How far from its fall the water of a lake and of a small sea may come. */
    private static final int LAKE_REACH = 273;
    private static final int SEA_REACH = 498;
    /** How far out the ground around the water is shaped. */
    static final int SHORE = 60;
    /** The furthest any lake comes from its fall, with its shores. */
    static final int FURTHEST = SEA_REACH + SHORE + STEP;
    static final int FURTHEST_LAKE = LAKE_REACH + SHORE + STEP;
    /** The widest any lake and any small sea would like to be. */
    static final int WIDEST_LAKE = 250;
    static final int WIDEST = 500;
    /** How far from another fall, in shares of what width that asked for, land is still nearer to it than to a lake's own. */
    static final double RIVAL = 1.32;
    /** The land right by the falls is left to them, up to this far from the water below. */
    private static final int KEEP = 26;
    /** How far from the water below the falls their cliffs reach, and over how many blocks more they pass over into the shores. */
    private static final int CLIFF = 6;
    private static final int ASIDE = 20;
    /** How wide land between two waters of a lake is at least. */
    private static final int STRIP = 6;
    /** Ground this far below or above the water ends a lake. */
    private static final int LOWEST = 19;
    /** How many lattice steps around the lake no lower water of the land may lie. */
    private static final int COAST = 7;
    private static final int HIGHEST = 26;
    /** The least lattice points a lake is worth making for, in shares of what was asked for. */
    private static final int LEAST = 60;
    /** Cells of lakes lie this far out on the grid of brooks, beyond the end of any world. */
    private static final int BEYOND = 1 << 24;
    private static final int[] DX = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] DZ = {0, 1, 1, 1, 0, -1, -1, -1};

    /** What stands for land that a lake never comes to. */
    private static final float DRY = -1.5F * STEP;

    /** How many of the big falls get a great lake, which are a rare find. The others have little more than their own water. */
    private static final double CHANCE = 0.2;
    /** How wide the land around such small lakes is looked over, and how many lattice points they add at least. */
    private static final int SMALL = 115;
    private static final int LITTLE = 14;
    private static final long CHOSEN = 0x43686F73656E4C6BL;

    /** How surely a column of the lake is its own, whatever other courses would make of it. */
    private static final double FIRST = -100;
    private static final int FOOTING = 4;
    /** The most water there is anywhere in a lake. */
    static final int DEEPEST = 26;

    private static final byte LAND = 0;
    private static final byte WATER = 1;
    private static final byte OWN = 2;
    private static final byte ISLE = 3;
    private static final byte ROCK = 4;

    private GreatSources() {}

    /** The cell a lake is known by, from that of its fall. */
    static Cell cell(Cell fall) {
        return new Cell(fall.x() + BEYOND, fall.z());
    }

    /** Whether a cell is that of a lake. */
    static boolean lies(Cell cell) {
        return !cell.region() && cell.x() > BEYOND / 2 && cell.x() < 2 * BEYOND;
    }

    /** The least width of a lake that rivers of its own run out of, and how many at the most. */
    static final int SEA = 280;
    static final int RIVERS = 3;

    /** The cell of one of the rivers that run out of a lake, besides its falls. They are as wide as other rivers. */
    static Cell river(Cell lake, int index) {
        return new Cell(lake.x() + (1 + index) * BEYOND, lake.z(), true);
    }

    /** Whether a cell is that of a river out of a lake, and the lake it leaves. */
    static boolean river(Cell cell) {
        return cell.region() && cell.x() > BEYOND + BEYOND / 2 && Math.abs(cell.z()) < BEYOND;
    }

    static Cell lake(Cell river) {
        return new Cell(river.x() - Math.floorDiv(river.x() + BEYOND / 2, BEYOND) * BEYOND + BEYOND, river.z());
    }

    /** The cell of the fall a lake feeds. */
    static Cell fall(Cell lake) {
        return new Cell(lake.x() - BEYOND, lake.z());
    }

    /** Whether a column belongs to one of these lakes, which the key of its course tells. */
    static boolean owns(Column column) {
        long x = column.course() >> 32;
        return x > BEYOND / 2 && x < 2L * BEYOND && column.kind() != Kind.NONE;
    }

    /** The water a fall has by itself at a column, or the least number. */
    interface Own {
        int at(int x, int z);
    }

    /**
     * A fall that a lake is made for.
     *
     * @param kind  its name in the debug commands
     * @param level the water above the falls
     * @param wide  how far across its lake would like to be
     * @param great whether that is a great lake, or little more than the water the fall has by itself
     */
    record Fall(String kind, Cell cell, int x, int z, int level, int minX, int minZ, int maxX, int maxZ, double wide, boolean great,
                WatercourseTheme theme, Own own, List<Node> nodes) {
        /** How far from the fall its lake may come, without the shores. */
        int reach() {
            return (int) (0.9 * wide) + 48;
        }

        /** What a lake needs to know of a big fall, or null for one that has no use for a lake. */
        static Fall of(Object fall, long seed, Settings settings) {
            Fall whole = of(fall, seed);
            int size = settings.get(Setting.GREAT_LAKES_SIZE);
            return whole == null || size == 100 ? whole : new Fall(whole.kind, whole.cell, whole.x, whole.z, whole.level, whole.minX, whole.minZ,
                    whole.maxX, whole.maxZ, whole.wide * size / 100, whole.great, whole.theme, whole.own, whole.nodes);
        }

        private static Fall of(Object fall, long seed) {
            if (fall instanceof ColossalFalls.Fall colossal) {
                boolean great = great(seed, colossal.cell);
                return new Fall("colossal", colossal.cell, colossal.site.x(), colossal.site.z(), colossal.above,
                        colossal.minX, colossal.minZ, colossal.maxX, colossal.maxZ, (great ? 300 : SMALL + 30) + (great ? WIDEST - 300 : 40) * share(seed, colossal.cell),
                        great, colossal.theme, colossal::water, colossal.nodes);
            }
            if (fall instanceof HorseshoeLakes.Lake lake) {
                boolean great = great(seed, lake.cell);
                int least = lake.form == null ? WIDEST_LAKE - 90 : 140;
                return new Fall(lake.form == null ? "horseshoe" : "ring", lake.cell, lake.site.x(), lake.site.z(), lake.above, lake.minX,
                        lake.minZ, lake.maxX, lake.maxZ, (great ? least : SMALL) + (great ? 90 : 40) * share(seed, lake.cell), great, null, lake::water, lake.nodes());
            }
            // These have pools of their own all the way up, so only a great lake adds to them.
            if (fall instanceof TieredFalls.Falls tiered && great(seed, tiered.cell)) return new Fall("tiered", tiered.cell, tiered.site.x(), tiered.site.z(), top(tiered), tiered.minX,
                    tiered.minZ, tiered.maxX, tiered.maxZ, 150 + 90 * share(seed, tiered.cell), true, tiered.theme,
                    tiered::water, tiered.nodes());
            return null;
        }

        private static boolean great(long seed, Cell cell) {
            return share(seed ^ CHOSEN, cell) < CHANCE;
        }

        /** The same fall with a small lake, for one that has no room for a great one. */
        private Fall small() {
            return "tiered".equals(kind) ? null : new Fall(kind, cell, x, z, level, minX, minZ, maxX, maxZ, Math.min(wide, SMALL + 30), false, theme, own, nodes);
        }

        private static int top(TieredFalls.Falls tiered) {
            int top = Integer.MIN_VALUE;
            for (short level : tiered.levelsByColumn()) top = Math.max(top, level);
            return top;
        }

        private static double share(long seed, Cell cell) {
            return (WatercoursePlanner.mix(seed ^ SALT, cell.x(), cell.z()) >>> 11) * 0x1.0p-53;
        }
    }

    /** Where a lake may not go: other water, what is built and the land of other falls. */
    interface Taken {
        boolean at(int x, int z);
    }

    /** Grows the lake of a fall over the land behind it, or returns null where there is no room for one worth it. */
    static Lake find(WatercourseTerrain terrain, Fall fall, Taken taken) {
        Growth growth = new Growth(terrain, fall, taken);
        Lake lake = growth.run() ? new Lake(terrain, fall, growth) : null;
        if (!fall.great) return lake;
        // Its shores may leave so little of it that the fall is better off with a small one.
        if (lake != null && lake.added >= LEAST * STEP * STEP / 4) return lake;
        Fall small = fall.small();
        return small == null ? null : find(terrain, small, taken);
    }

    // --- its outline ---

    /** Works out which part of the land a lake covers, on the lattice. */
    private static final class Growth {
        private final WatercourseTerrain terrain;
        private final Fall fall;
        private final Taken taken;
        private final long seed;
        final int x0;
        final int z0;
        final int side;
        /** How much of its strength a lake still has at a lattice point: above 0 in the water and below it on land. */
        final float[] deep;
        /** Where on the lattice the fall has water of its own, up to its very edge. */
        final boolean[] held;
        private final int[] heights;
        private final float[] cost;
        private final byte[] free;
        private final byte[] coast;
        private final IntList below = new IntList();
        int keep;
        int points;

        Growth(WatercourseTerrain terrain, Fall fall, Taken taken) {
            this.terrain = terrain;
            this.fall = fall;
            this.taken = taken;
            seed = WatercoursePlanner.mix(terrain.seed() ^ SALT, fall.cell.x(), fall.cell.z());
            x0 = Math.floorDiv(fall.x - fall.reach(), STEP) * STEP;
            z0 = Math.floorDiv(fall.z - fall.reach(), STEP) * STEP;
            side = 2 * fall.reach() / STEP + 2;
            deep = new float[side * side];
            held = new boolean[side * side];
            heights = new int[side * side];
            cost = new float[side * side];
            free = new byte[side * side];
            coast = new byte[side * side];
        }

        /** The ground at a lattice point over the water, which is 0 where the land lies just as high as that. */
        int height(int c) {
            if (heights[c] == 0) heights[c] = terrain.floor(x0 + c / side * STEP, z0 + c % side * STEP) - fall.level + 4096;
            return heights[c] - 4096;
        }

        /** Whether water may lie at a lattice point at all. */
        private boolean free(int c) {
            if (free[c] == 0) free[c] = (byte) (may(c) ? 1 : 2);
            return free[c] == 1;
        }

        private boolean may(int c) {
            int i = c / side;
            int j = c % side;
            if (i < 1 || j < 1 || i >= side - 1 || j >= side - 1) return false;
            int x = x0 + i * STEP;
            int z = z0 + j * STEP;
            if (Math.hypot(x - fall.x, z - fall.z) > fall.reach() - STEP) return false;
            int height = height(c);
            if (height < -LOWEST || height > HIGHEST || terrain.water(x, z) || lower(x, z) < keep || taken.at(x, z)) return false;
            // A small lake doesn't squeeze in between places that others hold.
            for (int d = 0; !fall.great && d < 8; d += 2) if (taken.at(x + 2 * STEP * DX[d], z + 2 * STEP * DZ[d])) return false;
            // The land beside the water must not drop away either: it would take a wall to hold the lake there. That goes for
            // all the breadth of its shore, up to where ground as high as the lake holds it anyway.
            for (int d = 0; d < 8; d++) {
                // As far aslant as straight, or the lake would end in a square.
                for (int ring = 1; ring <= (d % 2 == 0 ? COAST : COAST - 2); ring++) {
                    int nx = i + ring * DX[d];
                    int nz = j + ring * DZ[d];
                    if (nx < 0 || nz < 0 || nx >= side || nz >= side) {
                        if (ring <= 2) return false;
                        break;
                    }
                    int there = height(nx * side + nz);
                    if (ring > 2 && there > 0) break;
                    if (there < -LOWEST - 5 - 2 * Math.max(0, ring - 2) && lower(x0 + nx * STEP, z0 + nz * STEP) > 40) return false;
                }
            }
            // Shores raised out of a sea or a river below would stay bare, so the lake keeps to the land before those.
            for (int ring = 3; ring <= COAST; ring += 2) {
                // The lower that water lies, the longer the slope down to it has to be.
                int drop = (ring * STEP - 8) * 2 / 5;
                for (int d = 0; d < 8; d++) {
                    int far = d % 2 == 0 ? ring : (int) Math.round(ring / 1.4142);
                    if (coast(i + far * DX[d], j + far * DZ[d]) > drop) return false;
                }
            }
            return !WaterfallBiomes.floating(terrain.biome(x, fall.level + height, z));
        }

        /** How far below the lake water of the land's own lies at a lattice point away from its falls, or 0 where none does. */
        private int coast(int i, int j) {
            int x = x0 + i * STEP;
            int z = z0 + j * STEP;
            boolean inside = i >= 0 && j >= 0 && i < side && j < side;
            byte known = inside ? coast[i * side + j] : 0;
            if (known == 0) {
                known = (byte) (1 + (terrain.water(x, z) ? Math.clamp(fall.level - terrain.surface(x, z), 0, 100) : 0));
                if (inside) coast[i * side + j] = known;
            }
            return known > 1 && lower(x, z) > SHORE ? known - 1 : 0;
        }

        /** How far a place lies from the water below the falls. */
        private double lower(int x, int z) {
            long least = Long.MAX_VALUE;
            for (int i = 0; i < below.size; i += 2) {
                long dx = below.values[i] - x;
                long dz = below.values[i + 1] - z;
                least = Math.min(least, dx * dx + dz * dz);
            }
            return Math.sqrt(least);
        }

        boolean run() {
            List<int[]> upper = new ArrayList<>();
            for (int x = fall.minX; x <= fall.maxX; x += 3) {
                for (int z = fall.minZ; z <= fall.maxZ; z += 3) {
                    int water = fall.own.at(x, z);
                    if (water == fall.level) upper.add(new int[]{x, z});
                    else if (water != Integer.MIN_VALUE) below.add(x, z);
                }
            }
            for (Node node : fall.nodes) if (node.level() < fall.level) below.add(node.x(), node.z());
            if (upper.isEmpty()) return false;
            double most = 0;
            int[] far = null;
            for (int[] place : upper) {
                double away = Math.min(400, lower(place[0], place[1]));
                if (away <= most) continue;
                most = away;
                far = place;
            }
            keep = (int) Math.clamp(most - 5, 7, KEEP);
            java.util.Arrays.fill(cost, Float.MAX_VALUE);
            int own = 0;
            PriorityQueue<Visit> open = new PriorityQueue<>();
            for (int[] place : upper) {
                int c = Math.floorDiv(place[0] - x0 + STEP / 2, STEP) * side + Math.floorDiv(place[1] - z0 + STEP / 2, STEP);
                held[c] = true;
                if (lower(place[0], place[1]) < keep && place != far) continue;
                if (cost[c] == 0) continue;
                cost[c] = 0;
                own++;
                // Its own water lies where it lies, whatever the land there says.
                free[c] = 1;
                open.add(new Visit(c, 0));
            }
            int wanted = fall.great ? (int) (0.7 * fall.wide * fall.wide / (STEP * STEP)) : own + LITTLE + (int) (fall.wide - SMALL) / 2;
            float end = -1;
            while (!open.isEmpty()) {
                Visit at = open.poll();
                if (at.cost > cost[at.c]) continue;
                if (end >= 0 && at.cost > end + 4 * STEP) break;
                if (++points >= wanted && end < 0) end = at.cost;
                for (int d = 0; d < 8; d++) {
                    int c = at.c + DX[d] * side + DZ[d];
                    if (!free(c)) continue;
                    float next = at.cost + (float) ((d % 2 == 0 ? STEP : STEP * 1.4142) * drag(c));
                    if (next >= cost[c]) continue;
                    cost[c] = next;
                    open.add(new Visit(c, next));
                }
            }
            // Where land ends the lake before it has all it wants, that land is its shore.
            if (end < 0) {
                end = 0;
                for (float one : cost) if (one != Float.MAX_VALUE) end = Math.max(end, one + STEP);
            }
            float[] whole = new float[cost.length];
            for (int c = 0; c < cost.length; c++) {
                whole[c] = cost[c] == Float.MAX_VALUE ? DRY : Math.clamp(end - cost[c], DRY, (small() ? 5 : 12) * STEP);
            }
            ease(whole);
            points = 0;
            for (int c = 0; c < cost.length; c++) if (deep[c] > 0) points++;
            return points >= (fall.great ? LEAST : 1);
        }

        /** Lets the water come to its end gently where the land stops it at once, so no shore follows the lattice. */
        private void ease(float[] whole) {
            for (int pass = 0; pass < 2; pass++) {
                for (int k = 0; k < whole.length; k++) {
                    int c = pass == 0 ? k : whole.length - 1 - k;
                    int i = c / side;
                    int j = c % side;
                    for (int d = 0; d < 8; d++) {
                        int nx = i + DX[d];
                        int nz = j + DZ[d];
                        if (nx < 0 || nz < 0 || nx >= side || nz >= side) continue;
                        whole[c] = Math.min(whole[c], whole[nx * side + nz] + (d % 2 == 0 ? STEP : STEP * 1.4142F) * 2);
                    }
                }
            }
            for (int c = 0; c < whole.length; c++) {
                int i = c / side;
                int j = c % side;
                deep[c] = DRY;
                if (i < 1 || j < 1 || i >= side - 1 || j >= side - 1) continue;
                float sum = 4 * whole[c];
                for (int d = 0; d < 8; d++) sum += (d % 2 == 0 ? 2 : 1) * whole[c + DX[d] * side + DZ[d]];
                deep[c] = sum / 16;
            }
            float[] open = deep.clone();
            float[] heads = new float[deep.length];
            for (int c = 0; c < heads.length; c++) if (open[c] > DRY) heads[c] = heads(whole, c);
            int all = joined(0);
            for (float share = 1; share > 0.2F; share -= 0.25F) {
                for (int c = 0; c < heads.length; c++) deep[c] = open[c] - share * heads[c];
                // The ragged edge drawn later takes a little more, which may close a strait.
                if (joined(STEP) >= 0.7 * all) return;
            }
            System.arraycopy(open, 0, deep, 0, open.length);
        }

        /** How many lattice points of the lake its falls have water from, where that has at least some strength. */
        private int joined(int least) {
            boolean[] seen = new boolean[deep.length];
            int[] queue = new int[deep.length];
            int size = 0;
            for (int c = 0; c < deep.length; c++) {
                if (cost[c] != 0) continue;
                seen[c] = true;
                queue[size++] = c;
            }
            for (int at = 0; at < size; at++) {
                for (int d = 0; d < 8; d += 2) {
                    int c = queue[at] + DX[d] * side + DZ[d];
                    if (c < 0 || c >= deep.length || seen[c] || deep[c] <= least) continue;
                    seen[c] = true;
                    queue[size++] = c;
                }
            }
            return size;
        }

        /** Whether this is a lake rather than a small sea. */
        private boolean small() {
            return fall.wide < 300;
        }

        /**
         * How far headlands come out into the water at a lattice point, for land that ends it at once would leave it long
         * straight shores. They do not reach far over narrow water and stay away from the falls.
         */
        private float heads(float[] whole, int c) {
            float room = 0;
            for (int i = Math.max(0, c / side - 4); i <= Math.min(side - 1, c / side + 4); i++) {
                for (int j = Math.max(0, c % side - 4); j <= Math.min(side - 1, c % side + 4); j++) room = Math.max(room, whole[i * side + j]);
            }
            double x = x0 + c / side * STEP;
            double z = z0 + c % side * STEP;
            double head = (small() ? 0.75 : 1) * WatercourseBanks.noise(seed + 3, x / 88, z / 88) + 0.55 * WatercourseBanks.noise(seed + 4, x / 37, z / 37);
            double open = cost[c] == Float.MAX_VALUE ? 1 : Math.clamp((cost[c] - 3 * STEP) / (4 * STEP), 0.0, 1.0);
            return (float) (Math.min(10 * STEP, (small() ? 0.42 : 0.6) * room) * open * Math.clamp(1.7 * Math.max(0, head) + 0.7 * Math.max(0, 0.15 + WatercourseBanks.noise(seed + 6, x / 52, z / 52)), 0.0, 1.0));
        }

        /** How hard it is for the lake to come to a lattice point: easy over level land and hard into hills and hollows. */
        private double drag(int c) {
            int height = height(c);
            double up = Math.max(0, height - 1) / 6.0;
            double down = Math.max(0, -height - 1) / 4.0;
            double x = x0 + c / side * STEP;
            double z = z0 + c % side * STEP;
            double wayward = WatercourseBanks.noise(seed + 1, x / 130, z / 130) + 0.6 * WatercourseBanks.noise(seed + 2, x / 47, z / 47);
            return Math.max(0.35, 1 + 0.75 * wayward) + up * Math.sqrt(up) + down * down;
        }
    }

    private record Visit(int c, float cost) implements Comparable<Visit> {
        @Override
        public int compareTo(Visit other) {
            int order = Float.compare(cost, other.cost);
            return order != 0 ? order : Integer.compare(c, other.c);
        }
    }

    private static final class IntList {
        private int[] values = new int[256];
        private int size;

        void add(int x, int z) {
            if (size + 2 > values.length) values = java.util.Arrays.copyOf(values, 2 * values.length);
            values[size++] = x;
            values[size++] = z;
        }
    }

    // --- the lake ---

    /** A lake as every chunk it reaches sees it. */
    static final class Lake {
        final Fall fall;
        final Cell cell;
        final int level;
        final int minX;
        final int minZ;
        final int maxX;
        final int maxZ;
        /** How many blocks its water covers with that of its fall, and how far across that is. */
        final int area;
        final int across;
        final int islands;
        private final long seed;
        private final int keep;
        private final int most;
        private final int x0;
        private final int z0;
        private final int side;
        private final float[] deep;
        /** The lattice of the land goes this many points further than that of the water, on every side. */
        private static final int ROUND = SHORE / STEP + 1;
        private final int wide;
        private final byte[] ground;
        /** How hilly the land is around the points of the lattice, from 0 to 1. */
        private final float[] rugged;
        /** Whether its shore bends no more than narrow water allows. */
        private boolean calm;
        /** Columns of water it has beside those of its fall. */
        final int added;
        private final int width;
        private final int length;
        /** Squares of the land around the lake that hold any of it or of its shores. */
        private final java.util.BitSet squares = new java.util.BitSet();
        private final int across16;
        private volatile java.lang.ref.SoftReference<Map> map = new java.lang.ref.SoftReference<>(null);

        private Lake(WatercourseTerrain terrain, Fall fall, Growth growth) {
            this.fall = fall;
            cell = cell(fall.cell);
            level = fall.level;
            seed = growth.seed;
            keep = growth.keep;
            x0 = growth.x0;
            z0 = growth.z0;
            side = growth.side;
            deep = growth.deep;
            wide = side + 2 * ROUND;
            ground = new byte[wide * wide];
            int lowI = side, lowJ = side, highI = 0, highJ = 0;
            for (int c = 0; c < deep.length; c++) {
                if (deep[c] <= DRY && !growth.held[c]) continue;
                lowI = Math.min(lowI, c / side);
                highI = Math.max(highI, c / side);
                lowJ = Math.min(lowJ, c % side);
                highJ = Math.max(highJ, c % side);
            }
            minX = x0 + (lowI - 1) * STEP - SHORE;
            minZ = z0 + (lowJ - 1) * STEP - SHORE;
            maxX = x0 + (highI + 1) * STEP + SHORE;
            maxZ = z0 + (highJ + 1) * STEP + SHORE;
            width = maxX - minX + 1;
            length = maxZ - minZ + 1;
            // The land is known as far out as the shores go, which it shapes.
            java.util.BitSet asked = new java.util.BitSet(ground.length);
            for (int c = 0; c < deep.length; c++) {
                if (deep[c] <= DRY && !growth.held[c]) continue;
                for (int i = c / side; i <= c / side + 2 * ROUND; i++) asked.set(i * wide + c % side, i * wide + c % side + 2 * ROUND + 1);
            }
            for (int c = asked.nextSetBit(0); c >= 0; c = asked.nextSetBit(c + 1)) {
                ground[c] = (byte) Math.clamp(terrain.floor(x0 + (c / wide - ROUND) * STEP, z0 + (c % wide - ROUND) * STEP) - level, -100, 100);
            }
            rugged = rugged();
            most = (int) Math.clamp(5 + Math.sqrt(growth.points) * STEP / 32, 8, 19);
            Map drawn = new Map(this);
            if ((fall.great ? drawn.added : drawn.area) < 0.65 * growth.points * STEP * STEP) {
                // The bends of its shore cut it off at a narrow place.
                calm = true;
                Map whole = new Map(this);
                if (whole.added > 1.2 * drawn.added) drawn = whole;
                else calm = false;
            }
            added = drawn.added;
            map = new java.lang.ref.SoftReference<>(drawn);
            area = drawn.area;
            across = drawn.across;
            islands = drawn.islets.size();
            across16 = (length >> 4) + 1;
            for (int c = 0; c < drawn.kind.length; c++) {
                if (drawn.kind[c] != LAND || drawn.away[c] <= 2 * SHORE) squares.set((c / length >> 4) * across16 + (c % length >> 4));
            }
        }

        private float[] rugged() {
            float[] steep = new float[ground.length];
            for (int c = wide; c < ground.length - wide; c++) {
                if (c % wide == 0 || c % wide == wide - 1) continue;
                steep[c] = (float) Math.hypot(ground[c + wide] - ground[c - wide], ground[c + 1] - ground[c - 1]) / (2 * STEP);
            }
            float[] rugged = new float[ground.length];
            int about = 3;
            for (int i = about; i < wide - about; i++) {
                for (int j = about; j < wide - about; j++) {
                    float sum = 0;
                    for (int a = -about; a <= about; a++) for (int b = -about; b <= about; b++) sum += steep[(i + a) * wide + j + b];
                    rugged[i * wide + j] = Math.clamp(2.2F * sum / ((2 * about + 1) * (2 * about + 1)) - 0.1F, 0, 1);
                }
            }
            return rugged;
        }

        private Map map() {
            Map found = map.get();
            if (found != null) return found;
            synchronized (this) {
                found = map.get();
                if (found == null) map = new java.lang.ref.SoftReference<>(found = new Map(this));
                return found;
            }
        }

        private boolean inside(int x, int z) {
            return x >= minX && z >= minZ && x <= maxX && z <= maxZ;
        }

        /** A value of the lattice between its points. */
        private double between(float[] of, int x, int z) {
            double px = (x + 0.5 - x0) / STEP;
            double pz = (z + 0.5 - z0) / STEP;
            int i = (int) Math.floor(px);
            int j = (int) Math.floor(pz);
            if (i < 0 || j < 0 || i >= side - 1 || j >= side - 1) return DRY;
            double tx = WatercourseBanks.fade(px - i);
            double tz = WatercourseBanks.fade(pz - j);
            int c = i * side + j;
            double north = of[c] + (of[c + side] - of[c]) * tx;
            double south = of[c + 1] + (of[c + side + 1] - of[c + 1]) * tx;
            return north + (south - north) * tz;
        }

        /** About how high the land lies over the water, or below it. */
        private double ground(int x, int z) {
            double px = (x + 0.5 - x0) / STEP + ROUND;
            double pz = (z + 0.5 - z0) / STEP + ROUND;
            int i = Math.clamp((int) Math.floor(px), 0, wide - 2);
            int j = Math.clamp((int) Math.floor(pz), 0, wide - 2);
            double tx = px - i;
            double tz = pz - j;
            int c = i * wide + j;
            return (ground[c] * (1 - tx) + ground[c + wide] * tx) * (1 - tz) + (ground[c + 1] * (1 - tx) + ground[c + wide + 1] * tx) * tz;
        }

        /** How hilly the land around a column is, from 0 to 1. */
        private double rugged(int x, int z) {
            double px = (x + 0.5 - x0) / STEP + ROUND;
            double pz = (z + 0.5 - z0) / STEP + ROUND;
            int i = Math.clamp((int) Math.floor(px), 0, wide - 2);
            int j = Math.clamp((int) Math.floor(pz), 0, wide - 2);
            double tx = px - i;
            double tz = pz - j;
            int c = i * wide + j;
            return (rugged[c] * (1 - tx) + rugged[c + wide] * tx) * (1 - tz) + (rugged[c + 1] * (1 - tx) + rugged[c + wide + 1] * tx) * tz;
        }

        /** Whether water lies in a column by the shape of the lake alone, before islands are put into it. */
        private boolean wet(int x, int z) {
            double here = between(deep, x, z);
            if (here > 38) return true;
            if (here < -11) return false;
            if (calm) {
                double little = 5.5 * WatercourseBanks.noise(seed + 3, x / 31.0, z / 31.0) + 3 * WatercourseBanks.noise(seed + 4, x / 12.0, z / 12.0)
                        + WatercourseBanks.noise(seed + 5, x / 5.0, z / 5.0);
                return here + little - 1.3 * Math.clamp(ground(x, z) - 0.5, -5, 5) > 0;
            }
            // The first two waves bend whole stretches of it, or land that ends the lake at once would leave long straight shores.
            double ragged = 11 * WatercourseBanks.noise(seed + 3, x / 34.0, z / 34.0) + 5 * WatercourseBanks.noise(seed + 4, x / 15.0, z / 15.0)
                    + WatercourseBanks.noise(seed + 5, x / 5.0, z / 5.0) - 1;
            return here + ragged + drawn(ground(x, z)) > 0;
        }

        /** How the shore follows the land: water runs into its hollows and stops at its rises, and before it falls away. */
        private static double drawn(double ground) {
            if (ground > 0.5) return -1.3 * Math.min(ground - 0.5, 14);
            return 1.3 * Math.min(0.5 - ground, 5) - 1.7 * Math.clamp(-5 - ground, 0, 12);
        }

        /** Whether any of the lake or its shores lies in a block area. */
        boolean covers(int x0, int z0, int x1, int z1) {
            if (x0 > maxX || z0 > maxZ || x1 < minX || z1 < minZ) return false;
            for (int i = Math.max(0, x0 - minX) >> 4; i <= Math.min(width - 1, x1 - minX) >> 4; i++) {
                int from = i * across16 + (Math.max(0, z0 - minZ) >> 4);
                int next = squares.nextSetBit(from);
                if (next >= 0 && next <= i * across16 + (Math.min(length - 1, z1 - minZ) >> 4)) return true;
            }
            return false;
        }

        // --- its columns ---

        /**
         * How a column lies to the lake, or null where that has no part in it. Beside the falls their own water, banks and
         * rocks come first, and beyond them the lake does.
         */
        WatercourseShape.Probe nearest(int x, int z) {
            if (!inside(x, z)) return null;
            Map drawn = map();
            int c = (x - minX) * length + z - minZ;
            boolean close = drawn.below[c] <= 2 * keep;
            if (drawn.kind[c] != LAND) return close && drawn.kind[c] == OWN ? null : new WatercourseShape.Probe(0, FIRST, true);
            double away = drawn.away[c] / 2.0;
            if (away > SHORE) return null;
            if (drawn.inner.get(c)) return null;
            // The water of the falls has the same shores, but for where it runs out over them.
            if (drawn.own[c] <= drawn.away[c]) return aside(drawn, c) <= 0 ? null : new WatercourseShape.Probe(0, away - 1.5, true);
            // The rim of the falls stays theirs, up to halfway from the lake.
            return new WatercourseShape.Probe(0, close && drawn.below[c] <= drawn.away[c] ? away + SHORE : away - 0.5, true);
        }

        /**
         * What the lake makes of a column.
         *
         * @param theirs what its fall would make of it, which passes over into the lake's own water and shores
         */
        Column column(WatercourseTerrain terrain, Column theirs, int x, int z) {
            Map drawn = map();
            int c = (x - minX) * length + z - minZ;
            double away = drawn.away[c] / 2.0;
            double ground = ground(x, z);
            WatercourseTheme theme = theme(terrain, drawn.below[c], x, z);
            long course = cell.key();
            switch (drawn.kind[c]) {
                case WATER, OWN -> {
                    int depth = (int) drawn.asked[c];
                    if (depth == 0) drawn.asked[c] = depth = depth(away, ground, x, z);
                    if (theirs.kind() == Kind.WATER && theirs.level() == level) {
                        double far = WatercourseBanks.fade(Math.clamp((drawn.below[c] / 2.0 - keep) / 24, 0.0, 1.0));
                        depth = (int) Math.round(level - theirs.bed() + (depth - (level - theirs.bed())) * far);
                    }
                    return Column.water(level, level - Math.max(1, depth), theme, true, course);
                }
                case ISLE, ROCK -> {
                    Islet islet = drawn.islet(x, z);
                    double in = Math.clamp((away - 0.5) / Math.max(1.6, 0.75 * islet.radius), 0.0, 1.0);
                    double up = islet.high * WatercourseBanks.fade(in) + (islet.rock ? 1.1 : 0.45) * WatercourseBanks.noise(seed + 11, x / 3.1, z / 3.1);
                    return Column.bank(level, Math.max(0.5, away - 0.5), HorseshoeLakes.ISLAND, level, level + Math.max(0, up), islet.rock ? 1 : 0, theme, course);
                }
                default -> {
                    double excess = Math.max(0.5, away - 0.5);
                    // Beside its fall the shore goes by what the caller knows of that, so it is not kept there.
                    boolean apart = drawn.below[c] == Map.FAR || drawn.below[c] - Math.max(drawn.away[c], 2 * CLIFF) >= 2 * ASIDE + 8;
                    long shore = apart ? drawn.asked[c] : 0;
                    if (shore == 0) shore = shore(drawn, theirs, c, x, z);
                    if (apart) drawn.asked[c] = shore;
                    return new Column(Kind.BANK, level, 0, excess, WatercourseBanks.ease(excess, SHORE), level, level, 0, Integer.MIN_VALUE, 0,
                            LakeShores.kept(shore), theme, false, course).between(level + LakeShores.low(shore), level + LakeShores.high(shore));
                }
            }
        }

        /** All that the shore of a column on land is made by, in one number. */
        private long shore(Map drawn, Column theirs, int c, int x, int z) {
            LakeShores.Lie lie = lie(drawn, theirs, c, x, z);
            // Soil stays but on the steep sides of ledges and on bluffs, as it does on hills, and where the land was that steep already.
            double up = lie.of(ground(x, z));
            double along = Math.abs(up - made(drawn, theirs, x + 2, z));
            double across = Math.abs(up - made(drawn, theirs, x, z + 2));
            double patch = 0.8 * WatercourseBanks.noise(seed + 18, x / 7.0, z / 7.0) + 0.4 * WatercourseBanks.noise(seed + 19, x / 2.6, z / 2.6)
                    + 1.4 * WatercourseBanks.noise(seed + 29, x / 17.0, z / 17.0);
            double steep = Math.max(Math.abs(ground(x + 2, z) - ground(x - 2, z)), Math.abs(ground(x, z + 2) - ground(x, z - 2))) / 2;
            return LakeShores.packed(lie, Math.max(along, across) > Math.max(3.8, 1.3 * steep) + 0.9 * patch);
        }

        /** How far the shore of a column goes by the lake rather than by the falls: not at all close to those, where rock holds the water. */
        private static double aside(Map drawn, int c) {
            if (drawn.below[c] == Map.FAR) return 1;
            return WatercourseBanks.fade(Math.clamp((drawn.below[c] - Math.max(drawn.away[c], 2 * CLIFF)) / (2.0 * ASIDE), 0.0, 1.0));
        }

        /** What the lake asks of the ground of a column on land. */
        private LakeShores.Lie lie(Map drawn, Column theirs, int c, int x, int z) {
            double excess = Math.max(0.5, drawn.away[c] / 2.0 - 0.5);
            double ground = ground(x, z);
            return LakeShores.ledged(seed + 30, x, z, excess, ground, even(drawn, theirs, c, x, z, excess, ground));
        }

        private LakeShores.Lie even(Map drawn, Column theirs, int c, int x, int z, double excess, double ground) {
            LakeShores.Lie lie = LakeShores.lie(seed + 30, x, z, excess, SHORE, ground, rugged(x, z));
            double aside = aside(drawn, c);
            if (aside >= 1) return lie;
            // Beside the shores its fall made, these begin as those are, or as the land where the fall made none.
            if (theirs.kind() == Kind.BANK) return lie.from(theirs.stand() - level, theirs.top() - level, aside);
            // Land the fall left alone still comes down to the lake at a slope, not in a wall.
            return lie.from(Math.max(lie.high(), Math.min(ground + 1, 1 + 0.8 * excess)), aside);
        }

        /** About how high the ground of a column stands over the water once it is shaped. */
        private double made(Map drawn, Column theirs, int x, int z) {
            if (!inside(x, z)) return ground(x, z);
            int c = (x - minX) * length + z - minZ;
            if (drawn.kind[c] != LAND) return 0;
            return drawn.away[c] > 2 * SHORE ? ground(x, z) : lie(drawn, theirs, c, x, z).of(ground(x, z));
        }

        /** How deep the water is: shallow for some way off flat shores and soon deep below steep ones, and never far over the land. */
        private int depth(double away, double ground, int x, int z) {
            return (int) Math.floor(Math.clamp(LakeShores.depth(seed + 30, x, z, away, ground, most), 1, DEEPEST));
        }

        private WatercourseTheme theme(WatercourseTerrain terrain, int below, int x, int z) {
            if (fall.theme != null && below < 2 * 55) return fall.theme;
            return WatercourseTheme.of(terrain.biome(x & ~7, level, z & ~7));
        }

        /** The rock that has to stand under the bed: enough to close caves, and down to the land where that lies lower. */
        int[] footing(int x, int z, Column column) {
            int from = (int) Math.floor(level + Math.min(0, ground(x, z))) - 3;
            return new int[]{Math.min(column.bed() - FOOTING, from), column.bed() - 1};
        }

        /** The place in the lake, a little off its shore, where a brook from outside flows into it, or null. */
        int[] mouth(int x, int z) {
            Map drawn = map();
            int[] best = null;
            double least = 34;
            for (int dx = -32; dx <= 32; dx++) {
                for (int dz = -32; dz <= 32; dz++) {
                    double far = Math.hypot(dx, dz);
                    if (far >= least || !inside(x + dx, z + dz)) continue;
                    int c = (x + dx - minX) * length + z + dz - minZ;
                    if (drawn.kind[c] != WATER || drawn.away[c] < 6 || drawn.below[c] < 2 * keep + 12) continue;
                    least = far;
                    best = new int[]{x + dx, z + dz};
                }
            }
            return best;
        }

        /**
         * Places at the shore where a river may leave, each in the water with its direction from the middle, those before the
         * lowest land first. None lies towards the falls.
         */
        List<double[]> ways() {
            Map drawn = map();
            double sumX = 0, sumZ = 0;
            int count = 0;
            for (int c = 0; c < drawn.kind.length; c += 7) {
                if (drawn.kind[c] != WATER) continue;
                sumX += minX + c / length;
                sumZ += minZ + c % length;
                count++;
            }
            if (count == 0) return List.of();
            double middleX = sumX / count;
            double middleZ = sumZ / count;
            double falls = Math.atan2(fall.z - middleZ, fall.x - middleX);
            double[][] best = new double[24][];
            for (int c = 0; c < drawn.kind.length; c++) {
                if (drawn.kind[c] != WATER || drawn.away[c] < 7 || drawn.away[c] > 9 || drawn.below[c] < 2 * keep + 60) continue;
                int x = minX + c / length;
                int z = minZ + c % length;
                double turn = Math.atan2(z - middleZ, x - middleX);
                if (Math.abs(Math.IEEEremainder(turn - falls, 2 * Math.PI)) < 0.8) continue;
                double low = ground(x + (int) (28 * Math.cos(turn)), z + (int) (28 * Math.sin(turn)))
                        + ground(x + (int) (56 * Math.cos(turn)), z + (int) (56 * Math.sin(turn)));
                int part = Math.clamp((int) ((turn + Math.PI) / (2 * Math.PI) * best.length), 0, best.length - 1);
                if (best[part] == null || low < best[part][3]) best[part] = new double[]{x, z, turn, low};
            }
            return java.util.Arrays.stream(best).filter(java.util.Objects::nonNull)
                    .sorted(java.util.Comparator.comparingDouble(way -> way[3])).toList();
        }

        // --- what others ask ---

        /** How far a place lies from the water of the lake, or a large number where that is further than its shores. */
        double from(int x, int z) {
            if (!inside(x, z)) return 1000;
            Map drawn = map();
            int c = (x - minX) * length + z - minZ;
            return drawn.kind[c] == WATER || drawn.kind[c] == OWN ? 0 : drawn.away[c] / 2.0;
        }

        /** The water of the lake at a column, or the least number. */
        int water(int x, int z) {
            if (!inside(x, z)) return Integer.MIN_VALUE;
            byte kind = map().kind[(x - minX) * length + z - minZ];
            return kind == WATER || kind == OWN ? level : Integer.MIN_VALUE;
        }

        static boolean same(Lake a, Lake b) {
            if (a == null || b == null) return a == b;
            return a.level == b.level && a.minX == b.minX && a.minZ == b.minZ && a.maxX == b.maxX && a.maxZ == b.maxZ
                    && java.util.Arrays.equals(a.deep, b.deep) && java.util.Arrays.equals(a.ground, b.ground)
                    && java.util.Arrays.equals(a.map().kind, b.map().kind) && java.util.Arrays.equals(a.map().away, b.map().away);
        }

        /** Places to see the lake from: high over it, its shore far from the falls, and its largest island. */
        List<String> views() {
            Map drawn = map();
            double sumX = 0, sumZ = 0;
            int shore = -1;
            double most = -1;
            for (int c = 0; c < drawn.kind.length; c++) {
                int x = minX + c / length;
                int z = minZ + c % length;
                if (drawn.kind[c] == WATER || drawn.kind[c] == OWN) {
                    sumX += x;
                    sumZ += z;
                }
                double away = Math.hypot(x - fall.x, z - fall.z);
                if (drawn.kind[c] != LAND || drawn.away[c] < 6 || drawn.away[c] > 8 || away <= most) continue;
                most = away;
                shore = c;
            }
            int middleX = (int) (sumX / area);
            int middleZ = (int) (sumZ / area);
            List<String> found = new ArrayList<>();
            int back = across / 2 + 20;
            found.add("high /tp @s " + view(middleX - back, level + (int) (0.75 * across), middleZ, middleX, middleZ, 50));
            if (shore >= 0) found.add("shore /tp @s " + view(minX + shore / length, level + 5, minZ + shore % length, middleX, middleZ, 8));
            drawn.islets.stream().max(java.util.Comparator.comparingDouble(Islet::radius)).ifPresent(islet ->
                    found.add("island /tp @s " + view(islet.x, level + (int) islet.high + 3, islet.z, fall.x, fall.z, 8)));
            return found;
        }

        private static String view(int x, int y, int z, int toX, int toZ, int down) {
            return String.format(java.util.Locale.ROOT, "%d %d %d %.0f %d", x, y, z, Math.toDegrees(Math.atan2(x - toX, toZ - z)), down);
        }

        String describe() {
            // What the fall had for a lake by itself.
            int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (int x = fall.minX; x <= fall.maxX; x++) {
                for (int z = fall.minZ; z <= fall.maxZ; z++) {
                    if (fall.own.at(x, z) != level) continue;
                    x0 = Math.min(x0, x);
                    x1 = Math.max(x1, x);
                    z0 = Math.min(z0, z);
                    z1 = Math.max(z1, z);
                }
            }
            return String.format(java.util.Locale.ROOT, "%s %d %d %d: %d blocks across, %d blocks of water, %d islands, %d across by itself", fall.kind,
                    fall.x, level, fall.z, across, area, islands, x1 < x0 ? 0 : Math.max(x1 - x0, z1 - z0) + 1);
        }
    }

    /** What lies in each column around a lake, and how far that is from the shore. Drawn anew when memory ran short. */
    private static final class Map {
        final byte[] kind;
        /** Half blocks to the nearest shore, from the water as from the land. */
        final byte[] away;
        /** Half blocks to the water below the falls and to that above them. */
        final byte[] below;
        final byte[] own;
        /** What stands for any distance from there on. */
        static final byte FAR = 127;
        /** The depths and shores worked out so far, for every layer of a chunk asks for them anew. 0 where nobody asked. */
        final long[] asked;
        int area;
        int added;
        int across;
        /** Land with water all around it that is no island of the lake, such as those in the falls. */
        final java.util.BitSet inner = new java.util.BitSet();
        final List<Islet> islets = new ArrayList<>();
        final List<Islet> rocks = new ArrayList<>();

        Map(Lake lake) {
            int width = lake.width;
            int length = lake.length;
            kind = new byte[width * length];
            asked = new long[kind.length];
            boolean[] lower = new boolean[kind.length];
            boolean[] upper = new boolean[kind.length];
            Fall fall = lake.fall;
            for (int x = Math.max(lake.minX, fall.minX); x <= Math.min(lake.maxX, fall.maxX); x++) {
                for (int z = Math.max(lake.minZ, fall.minZ); z <= Math.min(lake.maxZ, fall.maxZ); z++) {
                    int water = fall.own.at(x, z);
                    if (water == Integer.MIN_VALUE) continue;
                    int c = (x - lake.minX) * length + z - lake.minZ;
                    if (water == lake.level) upper[c] = true;
                    else lower[c] = true;
                }
            }
            below = distances(lower, width, length, true);
            own = distances(upper, width, length, true);
            for (int c = 0; c < kind.length; c++) if (upper[c]) kind[c] = OWN;
            // The islands of the falls stay, whatever the lake makes of the land around.
            enclosed(lower, width, length);
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] == LAND && !inner.get(c) && below[c] > 2 * lake.keep && lake.wet(lake.minX + c / length, lake.minZ + c % length)) kind[c] = WATER;
            }
            // No thin strip of land is left between the water there was and what comes to it.
            boolean[] more = new boolean[kind.length];
            for (int c = 0; c < kind.length; c++) more[c] = kind[c] == WATER;
            byte[] beside = distances(more, width, length, true);
            for (int c = 0; c < kind.length; c++) {
                if (kind[c] == LAND && !inner.get(c) && beside[c] + own[c] <= 2 * STRIP && below[c] > 2 * CLIFF) kind[c] = WATER;
            }
            tidy(lake, width, length);
            strew(lake, width, length);
            boolean[] wet = new boolean[kind.length];
            int x0 = width, z0 = length, x1 = 0, z1 = 0;
            for (int c = 0; c < kind.length; c++) {
                wet[c] = kind[c] == WATER || kind[c] == OWN;
                if (!wet[c]) continue;
                area++;
                if (kind[c] == WATER) added++;
                x0 = Math.min(x0, c / length);
                x1 = Math.max(x1, c / length);
                z0 = Math.min(z0, c % length);
                z1 = Math.max(z1, c % length);
            }
            across = Math.max(x1 - x0, z1 - z0) + 1;
            enclosed(lower, width, length);
            byte[] toWater = distances(wet, width, length, true);
            away = distances(wet, width, length, false);
            for (int c = 0; c < kind.length; c++) if (!wet[c]) away[c] = toWater[c];
        }

        /** Half blocks from every column to the nearest that is {@code as} wanted, at most 127. */
        private static byte[] distances(boolean[] of, int width, int length, boolean as) {
            int far = 64;
            byte[] rows = new byte[of.length];
            for (int i = 0; i < width; i++) {
                int last = far;
                for (int j = 0; j < length; j++) {
                    int c = i * length + j;
                    last = of[c] == as ? 0 : Math.min(far, last + 1);
                    rows[c] = (byte) last;
                }
                last = far;
                for (int j = length - 1; j >= 0; j--) {
                    int c = i * length + j;
                    last = of[c] == as ? 0 : Math.min(far, last + 1);
                    if (last < rows[c]) rows[c] = (byte) last;
                }
            }
            byte[] found = new byte[of.length];
            int[] at = new int[width];
            double[] from = new double[width + 1];
            for (int j = 0; j < length; j++) {
                int k = -1;
                for (int i = 0; i < width; i++) {
                    int row = rows[i * length + j];
                    if (row >= far) continue;
                    double start = Double.NEGATIVE_INFINITY;
                    while (k >= 0) {
                        int other = rows[at[k] * length + j];
                        start = (row * row + i * i - other * other - at[k] * at[k]) / (2.0 * (i - at[k]));
                        if (start > from[k]) break;
                        k--;
                        start = Double.NEGATIVE_INFINITY;
                    }
                    at[++k] = i;
                    from[k] = start;
                }
                if (k < 0) {
                    for (int i = 0; i < width; i++) found[i * length + j] = 127;
                    continue;
                }
                int now = 0;
                for (int i = 0; i < width; i++) {
                    while (now < k && from[now + 1] < i) now++;
                    int row = rows[at[now] * length + j];
                    double away = Math.sqrt((i - at[now]) * (i - at[now]) + row * row);
                    found[i * length + j] = (byte) Math.min(127, (int) Math.round(2 * away));
                }
            }
            return found;
        }

        /** Leaves only the water that hangs together with that of the fall, and no specks of land in it. */
        private void enclosed(boolean[] lower, int width, int length) {
            inner.clear();
            int size = 0;
            int[] queue = new int[kind.length];
            for (int c = 0; c < kind.length; c++) if (kind[c] == LAND && !lower[c]) inner.set(c);
            for (int c = 0; c < kind.length; c++) {
                boolean edge = c < length || c >= kind.length - length || c % length == 0 || c % length == length - 1;
                if (!edge || !inner.get(c)) continue;
                inner.clear(c);
                queue[size++] = c;
            }
            for (int q = 0; q < size; q++) {
                int c = queue[q];
                for (int d = 0; d < 8; d += 2) {
                    int x = c / length + DX[d];
                    int z = c % length + DZ[d];
                    int n = x * length + z;
                    if (x < 0 || z < 0 || x >= width || z >= length || !inner.get(n)) continue;
                    inner.clear(n);
                    queue[size++] = n;
                }
            }
        }

        private void tidy(Lake lake, int width, int length) {
            boolean[] seen = new boolean[kind.length];
            IntList queue = new IntList();
            for (int pass = 0; pass < 2; pass++) {
                for (int start = 0; start < kind.length; start++) {
                    boolean wanted = pass == 0 ? kind[start] == OWN : kind[start] == LAND;
                    if (seen[start] || !wanted) continue;
                    if (pass == 1) queue.size = 0;
                    seen[start] = true;
                    int first = queue.size;
                    queue.add(start, 0);
                    boolean edge = false;
                    for (int q = first; q < queue.size; q += 2) {
                        int c = queue.values[q];
                        int x = c / length;
                        int z = c % length;
                        if (x == 0 || z == 0 || x == width - 1 || z == length - 1) {
                            edge = true;
                            continue;
                        }
                        for (int n : new int[]{c + 1, c - 1, c + length, c - length}) {
                            if (seen[n] || (kind[n] == LAND) != (pass == 1)) continue;
                            seen[n] = true;
                            queue.add(n, 0);
                        }
                    }
                    if (pass == 1 && !edge && queue.size < 2 * 24) {
                        for (int q = 0; q < queue.size; q += 2) kind[queue.values[q]] = below[queue.values[q]] > 2 * lake.keep ? WATER : LAND;
                    }
                }
                if (pass == 0) for (int c = 0; c < kind.length; c++) if (kind[c] == WATER && !seen[c]) kind[c] = LAND;
            }
        }

        /** Puts islands into the wide water and rocks into the shallows. */
        private void strew(Lake lake, int width, int length) {
            boolean[] wet = new boolean[kind.length];
            int many = 0;
            for (int c = 0; c < kind.length; c++) if (wet[c] = kind[c] == WATER || kind[c] == OWN) many++;
            byte[] off = distances(wet, width, length, false);
            var random = new java.util.SplittableRandom(lake.seed ^ ISLETS);
            int wanted = (int) (many / 9000.0 * (0.5 + random.nextDouble()) + random.nextDouble());
            for (int i = 0; i < 40 * (wanted + 1) && islets.size() < wanted; i++) {
                int x = random.nextInt(width);
                int z = random.nextInt(length);
                double share = random.nextDouble();
                double roll = random.nextDouble();
                long own = random.nextLong();
                int c = x * length + z;
                double room = off[c] / 2.0;
                if (kind[c] != WATER || room < 15 || below[c] < 2 * (lake.keep + 26)) continue;
                double radius = 4.5 + (Math.min(27, 0.55 * room) - 4.5) * Math.pow(share, 1.4);
                Islet islet = new Islet(lake.minX + x, lake.minZ + z, radius, 1.6 + (0.1 + 0.12 * roll) * radius, own, false);
                if (islets.stream().anyMatch(other -> other.from(islet.x, islet.z) < other.radius + radius + 12)) continue;
                islets.add(islet);
            }
            int groups = (int) (many / 3500.0 * (0.4 + random.nextDouble()));
            for (int i = 0; i < 30 * (groups + 1) && groups > 0; i++) {
                int x = random.nextInt(width);
                int z = random.nextInt(length);
                int stones = 1 + random.nextInt(4);
                long own = random.nextLong();
                int c = x * length + z;
                if (kind[c] != WATER || off[c] < 7 || off[c] > 26 || below[c] < 2 * (lake.keep + 14)) continue;
                groups--;
                var each = new java.util.SplittableRandom(own);
                for (int k = 0; k < stones; k++) {
                    rocks.add(new Islet(lake.minX + x + (k == 0 ? 0 : each.nextInt(13) - 6), lake.minZ + z + (k == 0 ? 0 : each.nextInt(13) - 6),
                            0.9 + 1.7 * each.nextDouble() * each.nextDouble(), 0.4 + 2.2 * each.nextDouble(), each.nextLong(), true));
                }
            }
            for (List<Islet> some : List.of(islets, rocks)) {
                for (Islet islet : some) {
                    int reach = (int) Math.ceil(1.5 * islet.radius) + 1;
                    for (int x = Math.max(lake.minX, islet.x - reach); x <= Math.min(lake.maxX, islet.x + reach); x++) {
                        for (int z = Math.max(lake.minZ, islet.z - reach); z <= Math.min(lake.maxZ, islet.z + reach); z++) {
                            int c = (x - lake.minX) * length + z - lake.minZ;
                            if (kind[c] == WATER && islet.holds(x, z)) kind[c] = islet.rock ? ROCK : ISLE;
                        }
                    }
                }
            }
        }

        /** The island or rock a column of one belongs to. */
        Islet islet(int x, int z) {
            Islet best = null;
            double least = Double.MAX_VALUE;
            for (List<Islet> some : List.of(islets, rocks)) {
                for (Islet islet : some) {
                    double away = islet.from(x, z) / islet.radius;
                    if (away >= least) continue;
                    least = away;
                    best = islet;
                }
            }
            return best;
        }
    }

    private static final long ISLETS = 0x49736C657473536FL;

    /** An island in a lake or a rock that stands in its shallows. */
    private record Islet(int x, int z, double radius, double high, long seed, boolean rock) {
        double from(int px, int pz) {
            return Math.hypot(px - x, pz - z);
        }

        boolean holds(int px, int pz) {
            double dx = px - x;
            double dz = pz - z;
            double turn = (seed >>> 8 & 0xFFFF) / 65536.0 * Math.PI;
            double along = Math.cos(turn) * dx + Math.sin(turn) * dz;
            double across = Math.cos(turn) * dz - Math.sin(turn) * dx;
            double drawn = 1 + 0.55 * ((seed >>> 32 & 0xFFFF) / 65536.0);
            double scale = Math.max(2, 0.7 * radius);
            double ragged = 0.34 * WatercourseBanks.noise(seed, px / scale, pz / scale) + 0.12 * WatercourseBanks.noise(seed + 1, px / 3.0, pz / 3.0);
            return Math.hypot(along / drawn, across * Math.sqrt(drawn)) < radius * (1 + ragged);
        }
    }

    // --- its ground ---

    /** The lake whose water or shore a column is, or null. */
    static Lake of(List<WatercourseShape> shapes, Column column) {
        if (!owns(column)) return null;
        for (WatercourseShape shape : shapes) if (shape.sea != null && shape.sea.cell.key() == column.course()) return shape.sea;
        return null;
    }

    /** What a lake makes of a column that it is nearest to. */
    static Column column(List<WatercourseShape> shapes, Lake lake, WatercourseTerrain terrain, int x, int z) {
        Column theirs = Column.NONE;
        long fall = lake.fall.cell.key();
        for (WatercourseShape shape : shapes) {
            if (shape.course.cell().key() == fall && shape.sea == null) theirs = WatercourseFeature.shaped(List.of(shape), terrain, x, z);
        }
        return lake.column(terrain, theirs, x, z);
    }

    /** Whether the great lake of a fall lies over a column. */
    static boolean over(net.minecraft.world.level.BlockGetter level, Cell fall, int x, int z) {
        if (!(level instanceof net.minecraft.world.level.ServerLevelAccessor world)) return false;
        return WatercoursePlanner.of(world.getLevel()).shape(cell(fall)).map(shape -> shape.sea.water(x, z) != Integer.MIN_VALUE).orElse(false);
    }

    /** Whether a column is the shore of a lake or an island that the land already was. */
    static boolean shore(Column column) {
        return column.kind() == Kind.BANK && owns(column) && !HorseshoeLakes.island(column);
    }

    /** Whether a shore is built up over water of the land that stands up to a height, so it lies on that water's bed. */
    static boolean over(net.minecraft.world.level.BlockGetter level, Column column, int x, int z, int top) {
        if (!shore(column) || column.stand() <= top) return false;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, top, z);
        while (pos.getY() > column.level() - 64 && !WatercourseFeature.holds(level.getBlockState(pos))) pos.setY(pos.getY() - 1);
        return LakeShores.raise(column, pos.getY()) > top;
    }

    // --- what grows in it ---

    private static final long PLANTS = 0x5765656473536561L;

    /** Dresses a column of a lake with what grows in and beside such water where it lies. */
    static void grow(WorldGenLevel level, Column column, int x, int z, BlockPos.MutableBlockPos pos) {
        long seed = level.getSeed() ^ PLANTS;
        int roll = (int) (WatercoursePlanner.mix(seed, x, z) >>> 33) % 1000;
        Biome biome = level.getBiome(pos.set(x, column.level(), z)).value();
        boolean cold = biome.coldEnoughToSnow(pos, level.getSeaLevel());
        if (column.kind() == Kind.WATER) {
            if (cold || !level.getBlockState(pos.set(x, column.bed() + 1, z)).is(Blocks.WATER)
                    || !Waterscape.isHolder(level.getBlockState(pos.setY(column.bed())))) return;
            int depth = column.level() - column.bed();
            double meadow = WatercourseBanks.noise(seed, x / 19.0, z / 19.0) + 0.4 * WatercourseBanks.noise(seed + 1, x / 6.0, z / 6.0);
            double forest = WatercourseBanks.noise(seed + 2, x / 27.0, z / 27.0) + 0.3 * WatercourseBanks.noise(seed + 3, x / 5.0, z / 5.0);
            // Kelp stands in groves in the deep water of cooler country.
            if (depth >= 6 && biome.getBaseTemperature() < 0.9F && forest > 0.42 && roll < 190) {
                int high = Math.min(depth - 2, 2 + (int) ((forest - 0.3) * depth * 0.9) + roll % 3);
                for (int k = 1; k < high; k++) level.setBlock(pos.set(x, column.bed() + k, z), Blocks.KELP_PLANT.defaultBlockState(), Block.UPDATE_CLIENTS);
                level.setBlock(pos.set(x, column.bed() + high, z), Blocks.KELP.defaultBlockState().setValue(KelpBlock.AGE, 25), Block.UPDATE_CLIENTS);
            } else if (depth >= 2 && meadow > 0.12 && roll < 330 * Math.min(1, 4 * (meadow - 0.12)) * (depth > 9 ? 0.4 : 1)) {
                if (depth >= 4 && roll % 7 == 0) {
                    level.setBlock(pos.setY(column.bed() + 1), Blocks.TALL_SEAGRASS.defaultBlockState(), Block.UPDATE_CLIENTS);
                    level.setBlock(pos.setY(column.bed() + 2), Blocks.TALL_SEAGRASS.defaultBlockState().setValue(BlockStateProperties.DOUBLE_BLOCK_HALF,
                            DoubleBlockHalf.UPPER), Block.UPDATE_CLIENTS);
                } else {
                    level.setBlock(pos.setY(column.bed() + 1), Blocks.SEAGRASS.defaultBlockState(), Block.UPDATE_CLIENTS);
                }
            }
            return;
        }
        // Reeds stand in beds along some stretches of the shore.
        if (cold || column.excess() > 1 || column.sheer() > 0 || biome.getBaseTemperature() < 0.4F) return;
        double reeds = WatercourseBanks.noise(seed + 4, x / 23.0, z / 23.0);
        if (reeds < 0.3 || roll > 420) return;
        BlockState ground = level.getBlockState(pos.set(x, column.level(), z));
        if (!Waterscape.isSoil(ground) && !ground.is(BlockTags.SAND) || !level.getBlockState(pos.setY(column.level() + 1)).isAir()) return;
        int high = 1 + roll % 3;
        for (int k = 1; k <= high && level.getBlockState(pos.setY(column.level() + k)).isAir(); k++) {
            level.setBlock(pos, Blocks.SUGAR_CANE.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }
}
