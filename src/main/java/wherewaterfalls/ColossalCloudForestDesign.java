package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.List;

/** Local coordinates are across the ridge and downstream, with heights relative to the receiving pool. */
record ColossalCloudForestDesign(long seed, int x, int z, Direction down, boolean mirror, int pool, int rise) {
    static final int HALF_WIDTH = 87;
    static final int REAR = -86;
    static final int FRONT = 82;
    static final int FOUNDATION = 14;
    static final int CANOPY = 27;

    private static final double[] CURTAIN_LEDGES = {1.00, 0.91, 0.83, 0.56, 0.50, 0.38, 0.27, 0.15, 0.06};
    private static final double[] CASCADE_LEDGES = {1.00, 0.88, 0.79, 0.68, 0.56, 0.41, 0.33, 0.19, 0.07};
    private static final double[] RIBBON_LEDGES = {1.00, 0.92, 0.74, 0.61, 0.46, 0.39, 0.24, 0.13, 0.04};

    private static final Lane MAIN = new Lane(45, 11, -26, 28, 0.99, 3);
    private static final List<Lane> LANES = List.of(
            new Lane(-59, 3, -34, 22, 0.55, 1),
            new Lane(-46, 4, -28, 25, 0.60, 2),
            new Lane(-32, 2, -27, 29, 0.64, 4),
            new Lane(-20, 4, -24, 27, 0.69, 2),
            new Lane(-7, 2, -27, 30, 0.76, 1),
            new Lane(9, 4, -24, 31, 0.84, 3),
            new Lane(24, 2, -26, 28, 0.89, 2),
            MAIN);

    private record Lane(int center, int halfWidth, int lip, int foot, double crest, int phase) {
        int centerAt(int row) {
            return center + (int) Math.round(2.1 * Math.sin((row + 38) / 18.0 + phase)
                    + 1.4 * Math.sin((row + 24) / 9.0 - phase));
        }

        int halfWidthAt(int row) {
            int variation = (int) Math.round(1.2 * Math.sin(row / 8.0 + phase)
                    + 0.8 * Math.cos(row / 5.5 - phase));
            return Math.max(1, halfWidth + variation);
        }

        int surfaceAt(int side, int row, int rise) {
            int ledge = row + (int) Math.round(1.6 * Math.sin(side / 5.4 + phase)
                    + 0.9 * Math.sin(side / 2.8 - phase));
            if (ledge <= -44) return rise;
            if (ledge < lip) {
                int feeder = (ledge + 44) / 4 * 4;
                return rise - (int) Math.round(rise * (1 - crest) * feeder / (lip + 44));
            }
            if (ledge >= foot) return 0;
            double fraction = (ledge - lip) / (double) (foot - lip);
            double[] ledges = this == MAIN ? CURTAIN_LEDGES : phase % 2 == 0 ? CASCADE_LEDGES : RIBBON_LEDGES;
            double retained = ledges[Math.min(ledges.length - 1, (int) (fraction * ledges.length))];
            return (int) Math.round(rise * crest * retained);
        }
    }

    enum Reach { LAKE, TERRACE, POOL, RAPIDS }

    record Wet(int top, int bed, Reach reach) {}

    record Cell(Wet water, int incoming, int cap, double strength, boolean moss, boolean grove) {}

    BlockPos at(int side, int row, int height) {
        Direction right = down.getCounterClockWise();
        int across = mirror ? -side : side;
        return new BlockPos(x + right.getStepX() * across + down.getStepX() * row, pool + height,
                z + right.getStepZ() * across + down.getStepZ() * row);
    }

    int side(int worldX, int worldZ) {
        Direction right = down.getCounterClockWise();
        int across = (worldX - x) * right.getStepX() + (worldZ - z) * right.getStepZ();
        return mirror ? -across : across;
    }

    int row(int worldX, int worldZ) {
        return (worldX - x) * down.getStepX() + (worldZ - z) * down.getStepZ();
    }

    int outletCenter(int row) {
        return -10 + (int) Math.round(10 * Math.sin((row - 41) / 13.0)
                - 5 * smooth((row - 64) / 13.0));
    }

    private Wet water(int side, int row) {
        if (row < -33) {
            double lakeSide = (side + 3.0 + 4 * Math.sin(row / 8.0)) / 72.0;
            double center = -55 + 3 * Math.sin(side / 15.0) + 2 * Math.sin(side / 7.5);
            double lakeRow = (row - center) / (row < center ? 22.0 : 19.0);
            double shore = lakeSide * lakeSide + lakeRow * lakeRow + grain(side, row) * 0.09;
            boolean island = ellipse(side, row, -31, -57, 8, 5) < 1
                    || ellipse(side, row, 34, -65, 6, 5) < 1;
            if (shore < 1 && !island) {
                return new Wet(rise, rise - 2 - (int) ((1 - shore) * 7), Reach.LAKE);
            }
        }

        if (row >= -59 && row <= 34) {
            for (Lane lane : LANES) {
                if (Math.abs(side - lane.centerAt(row)) > lane.halfWidthAt(row)) continue;
                int top = lane.surfaceAt(side, row, rise);
                // All the top feeders start inside the lake, and the terrace toes continue into the basin.
                return new Wet(top, top - (top == 0 ? 3 : 1), Reach.TERRACE);
            }
        }

        if (row >= 20) {
            if (poolRock(side, row) > 0) return null;
            double poolSide = (side + 4.0 + 3 * Math.sin(row / 8.0)) / 69;
            double center = 33 + 3.0 * Math.sin(side / 15.0) - 2.4 * Math.cos(side / 8.0);
            double poolRow = (row - center) / (row < center ? 13.0 : 18.0);
            double shore = poolSide * poolSide + poolRow * poolRow + grain(side, row) * 0.08;
            // Where the two pools meet, the broader main fall has scoured a deeper pocket.
            double scour = ellipse(side, row, 40, 34, 27, 15);
            if (shore < 1 || scour < 1) {
                int depth = 2 + (int) (Math.max(1 - Math.min(shore, scour), 0) * 5);
                return new Wet(0, -depth, Reach.POOL);
            }
            int width = 6 + (int) Math.round(2 * Math.cos(row / 7.0));
            double tail = ellipse(side, row, outletCenter(69), 70, 11, 8);
            if ((row >= 39 && row <= 72 && Math.abs(side - outletCenter(row)) <= width) || tail < 1) {
                int top = row < 55 ? 0 : row < 64 ? -2 : -4;
                return new Wet(top, top - 2, Reach.RAPIDS);
            }
        }
        return null;
    }

    private int poolRock(int side, int row) {
        if (row < 35 || row > 53) return 0;
        double shape = Math.min(ellipse(side, row, -37, 41, 6, 4), ellipse(side, row, -26, 44, 4, 3));
        shape = Math.min(shape, ellipse(side, row, 12, 46, 7, 4));
        shape = Math.min(shape, ellipse(side, row, 55, 38, 5, 3));
        shape += grain(side, row) * 0.24;
        return shape < 1 ? 1 + (int) (4 * (1 - shape)) : 0;
    }

    private int ridge(int side, int row) {
        Lane left = LANES.getFirst();
        for (Lane right : LANES) {
            int distance = right.centerAt(row) - side;
            if (distance >= 0) {
                if (left == right) return right.surfaceAt(side, row, rise);
                double t = 1 - distance / (double) (right.centerAt(row) - left.centerAt(row));
                return interpolate(left.surfaceAt(left.centerAt(row), row, rise),
                        right.surfaceAt(right.centerAt(row), row, rise), t);
            }
            left = right;
        }
        return MAIN.surfaceAt(side, row, rise);
    }

    private double grain(int side, int row) {
        double phase = Math.floorMod(seed, 512) * Math.PI / 256.0;
        return 0.50 * Math.sin(side / 7.2 + row / 11.0 + phase)
                + 0.32 * Math.cos(side / 3.8 - row / 5.4)
                + 0.18 * Math.sin(side / 2.3 + row / 3.7 - phase);
    }

    private double strength(int side, int row) {
        double width = 87 - 3 * Math.cos(row / 16.0) - 2 * Math.sin(row / 6.5);
        double along = Math.min((row - REAR) / 17.0, (FRONT - row) / 23.0);
        return TerrainBlend.rounded(seed, side, row, (width - Math.abs(side)) / 24.0, along);
    }

    int roll(int side, int row, int salt, int bound) {
        long hash = seed + side * 0x9E3779B97F4A7C15L + row * 0xC2B2AE3D27D4EB4FL + salt * 0x165667B19E3779F9L;
        hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
        hash = (hash ^ (hash >>> 27)) * 0x94D049BB133111EBL;
        return Math.floorMod(hash ^ (hash >>> 31), bound);
    }

    private static double ellipse(int side, int row, int x, int z, int width, int depth) {
        double s = (side - x) / (double) width;
        double a = (row - z) / (double) depth;
        return s * s + a * a;
    }

    private static int interpolate(int from, int to, double fraction) {
        return from + (int) Math.round((to - from) * fraction);
    }

    private static double smooth(double fraction) {
        double t = Math.clamp(fraction, 0, 1);
        return t * t * (3 - 2 * t);
    }

    final class Layout {
        private static final int WIDTH = 2 * HALF_WIDTH + 1;
        private static final int LENGTH = FRONT - REAR + 1;
        private final Cell[][] cells = new Cell[WIDTH][LENGTH];

        Layout() {
            Wet[][] water = new Wet[WIDTH][LENGTH];
            for (int side = -HALF_WIDTH; side <= HALF_WIDTH; side++) {
                for (int row = REAR; row <= FRONT; row++) {
                    water[side + HALF_WIDTH][row - REAR] = water(side, row);
                }
            }
            for (int side = -HALF_WIDTH; side <= HALF_WIDTH; side++) {
                for (int row = REAR; row <= FRONT; row++) {
                    cells[side + HALF_WIDTH][row - REAR] = cell(water, side, row);
                }
            }
        }

        Cell at(int side, int row) {
            return inside(side, row) ? cells[side + HALF_WIDTH][row - REAR] : null;
        }

        private Cell cell(Wet[][] water, int side, int row) {
            Wet wet = at(water, side, row);
            int adjacent = adjacentWater(water, side, row);
            double strength = strength(side, row);
            if (wet != null) return new Cell(wet, Math.max(wet.top(), adjacent), wet.bed(), 1, false, false);

            double texture = grain(side, row);
            int slope = ridge(side, row);
            int ribs = (int) Math.round(5 * texture + 3.5 * Math.cos(side / 4.8 + row / 14.0));
            ribs += (int) Math.round(3 * TerrainBlend.bedding(seed, side, row, slope)
                    * smooth((Math.abs(side) - 42) / 24.0));
            int wall = (int) Math.round(16 * smooth((Math.abs(side) - 58) / 20.0));
            int cap = slope + 4 + ribs + wall;
            if (row > 22) cap = Math.max(cap, 2 + wall + (int) Math.round(5 * texture));
            if (adjacent != Integer.MIN_VALUE) {
                int maximum = adjacent + (row > 24 ? 5 : 11);
                cap = Math.clamp(cap, adjacent + 1, maximum);
                strength = 1;
            } else if (row > 19) {
                // Keep the basin visible while retaining taller jungle shoulders around its sides.
                for (int radius = 2; radius <= 6; radius++) {
                    int near = nearbyWater(water, side, row, radius);
                    if (near == Integer.MIN_VALUE) continue;
                    cap = Math.min(cap, near + 4 + 2 * radius);
                    break;
                }
            }
            int rock = poolRock(side, row);
            if (rock > 0) {
                cap = rock;
                strength = 1;
            }
            cap = Math.min(cap, rise + 15);
            boolean terrace = row > -37 && row <= 27 && Math.abs(side) < 65;
            boolean moss = terrace || texture > -0.4 || adjacent != Integer.MIN_VALUE;
            boolean grove = !terrace && adjacent == Integer.MIN_VALUE && strength == 1.0;
            return new Cell(null, adjacent, cap, strength, moss, grove);
        }

        private int adjacentWater(Wet[][] water, int side, int row) {
            return nearbyWater(water, side, row, 1);
        }

        private int nearbyWater(Wet[][] water, int side, int row, int distance) {
            int result = Integer.MIN_VALUE;
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                Wet wet = at(water, side + direction.getStepX() * distance, row + direction.getStepZ() * distance);
                if (wet != null) result = Math.max(result, wet.top());
            }
            return result;
        }

        private Wet at(Wet[][] water, int side, int row) {
            return inside(side, row) ? water[side + HALF_WIDTH][row - REAR] : null;
        }

        private boolean inside(int side, int row) {
            return Math.abs(side) <= HALF_WIDTH && row >= REAR && row <= FRONT;
        }
    }
}
