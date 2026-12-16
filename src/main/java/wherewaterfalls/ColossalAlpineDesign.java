package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** Plate 01 in local coordinates, with positive rows running downhill from the high lake. */
record ColossalAlpineDesign(long seed, int x, int z, Direction down, boolean mirror, int pool, int rise) {
    static final int MIN_SIDE = -87;
    static final int MAX_SIDE = 86;
    static final int REAR = -86;
    static final int FRONT = 89;
    static final int FOOT = -27;
    static final int SUMMIT = 124;

    private static final int[] LIPS = {-40, -27, -12, 3, 17, 32};
    private static final int[] CHANNEL_ROWS = {-71, -52, -38, -30, -24, -16, -9, -1, 6, 13, 20, 29, 34};
    private static final int[] CHANNEL_SIDES = {-10, -7, -7, 3, 9, 4, -8, -2, 12, 17, 7, 3, 10};
    private static final int[] LEVELS = {100, 87, 72, 56, 39, 22, 0};

    record Water(int top, int depth, boolean channel, boolean roofed) {
        int bed() {
            return top - depth;
        }
    }

    private int crossSign() {
        return mirror ? -1 : 1;
    }

    int across(int worldX, int worldZ) {
        return ((worldX - x) * down.getStepZ() - (worldZ - z) * down.getStepX()) * crossSign();
    }

    int along(int worldX, int worldZ) {
        return (worldX - x) * down.getStepX() + (worldZ - z) * down.getStepZ();
    }

    BlockPos at(int side, int row, int height) {
        int cross = side * crossSign();
        return new BlockPos(x + cross * down.getStepZ() + row * down.getStepX(),
                pool + height, z - cross * down.getStepX() + row * down.getStepZ());
    }

    int lip(int stage, int side) {
        double curl = 2.5 * noise(side, stage * 19, 9, 21) + 2 * noise(side, stage * 19, 23, 22);
        return LIPS[stage] + (int) Math.round(curl);
    }

    private int stage(int side, int row) {
        int stage = 0;
        while (stage < LIPS.length && row >= lip(stage, side)) stage++;
        return stage;
    }

    int top(int stage) {
        return Math.round(rise * LEVELS[stage] / 100f);
    }

    double center(int row) {
        for (int k = 1; k < CHANNEL_ROWS.length; k++) {
            if (row < CHANNEL_ROWS[k]) {
                double fraction = smooth((row - CHANNEL_ROWS[k - 1])
                        / (double) (CHANNEL_ROWS[k] - CHANNEL_ROWS[k - 1]));
                return mix(CHANNEL_SIDES[k - 1], CHANNEL_SIDES[k], fraction);
            }
        }
        return CHANNEL_SIDES[CHANNEL_SIDES.length - 1];
    }

    private double upperLake(int side, int row) {
        return Math.hypot((side + 9 + 0.15 * (row + 62)) / 35.0, (row + 61) / 19.0)
                + 0.11 * noise(side, row, 14, 7) + 0.06 * noise(side, row, 5, 8);
    }

    private double lowerLake(int side, int row) {
        return Math.hypot((side - 2 - 0.26 * (row - 51)) / 64.0, (row - 54) / 30.0)
                + 0.09 * noise(side, row, 19, 3) + 0.065 * noise(side, row, 7, 4);
    }

    Water water(int side, int row) {
        double fromChannel = Math.abs(side - center(row));
        int stage = stage(side, row);
        if (row >= -66 && row <= 39) {
            double half = 4.0 + stage * 0.74 + 2.6 * Math.max(0, noise(side, row, 9, 13));
            if (fromChannel <= half) {
                boolean roofed = row >= -47 && row < lip(0, side);
                int depth = stage == LIPS.length ? 5 : 2 + (int) Math.max(0, 3 * noise(side, row, 6, 19));
                if (stage > 0 || upperLake(side, row) >= 1 || roofed) {
                    return new Water(top(stage), depth, true, roofed);
                }
            }
        }
        double upper = upperLake(side, row);
        if (upper < 1 && row < lip(0, side)) {
            return new Water(rise, lakeDepth(upper, 12, side, row), false, false);
        }
        double lower = lowerLake(side, row);
        // The back of the tarn opens around the last fall and curves up into the scree on either side.
        if (lower < 1 && (stage == LIPS.length || fromChannel > 11 + (32 - row) * 0.8)) {
            return new Water(0, lakeDepth(lower, 20, side, row), false, false);
        }
        return null;
    }

    private int lakeDepth(double shape, int maxDepth, int side, int row) {
        double profile = Math.pow(Math.max(0, 1 - shape), 0.78);
        return Math.clamp((int) Math.round(1 + (maxDepth - 1) * profile + 1.8 * noise(side, row, 9, 24)),
                1, maxDepth);
    }

    double blend(int side, int row) {
        int across = Math.min(side - MIN_SIDE, MAX_SIDE - side);
        int along = Math.min(row - REAR, FRONT - row);
        return TerrainBlend.rounded(seed, side, row, across / 32.0, along / 31.0);
    }

    int rockSurface(int side, int row) {
        double distance = Math.abs(side - center(row));
        int stage = stage(side, row);
        double shoulder = smooth((distance - 9) / 35);
        double ribs = (8 * noise(side, row, 18, 31) + 4 * noise(side, row, 7, 32)) * mix(0.55, 1, shoulder);
        double fracture = 2.5 * noise(side, row, 3, 33);
        double sideRise = (side < 0 ? 30 : 36) * smooth((distance - 8) / 46);
        double grade = rise * (1 - Math.clamp((row + 43) / 77.0, 0, 1));
        double terrace = mix(top(stage), grade, shoulder * 0.7);
        double crown = 12 * smooth((distance - 25) / 29) * Math.max(0, noise(side, row, 26, 34));
        double brow = (Math.max(0, -61 - row) * 1.05 + crown) * smooth((-row - 31) / 30.0);
        double ledge = terrace + 2 + sideRise + brow + ribs + fracture;
        if (row < -42) {
            double shore = rise + 1 + Math.max(0, (upperLake(side, row) - 1) * 28);
            ledge = mix(shore + (ribs + fracture) * 0.6, ledge, smooth((upperLake(side, row) - 1) / 0.75));
        }
        if (row > 9) {
            double basin = lowerLake(side, row);
            double shore = 2 + Math.max(0, (basin - 1) * 29) + (ribs + fracture) * 0.55;
            // The valley shoulders descend into the shore over several ledges.
            double rim = smooth((basin - 1) / 0.68) * smooth((62 - row) / 30.0);
            ledge = mix(ledge, mix(shore, ledge, rim), smooth((row - 9) / 23.0));
        }
        return (int) Math.round(ledge);
    }

    int bankHeight(int side, int row, int ground, int shaped, double margin) {
        int grade = TerrainBlend.height(ground, shaped, margin);
        int room = Math.min(Math.min(side - MIN_SIDE, MAX_SIDE - side), Math.min(row - REAR, FRONT - row));
        if (row <= -48 && ground < rise - 3) {
            double distance = Math.max(0, (upperLake(side, row) - 1) * 23);
            int apron = TerrainBlend.shoreApron(seed, side, row, ground, rise + 3, distance, 23, room);
            // Exposed fill steps down from the bowl. High natural shoulders keep their own profiles.
            int scree = Math.min(shaped, ground + 5 + (int) Math.round(2 * noise(side, row, 12, 48)));
            return Math.max(apron, TerrainBlend.height(ground, scree, margin));
        }
        if (row > 32 && ground < 0) {
            double distance = Math.max(0, (lowerLake(side, row) - 1) * 35);
            int apron = TerrainBlend.shoreApron(seed, side, row, ground, 2, distance, 19, room);
            grade = Math.max(grade, apron);
        }
        return grade;
    }

    double rocky(int side, int row) {
        return noise(side, row, 16, 54) + 0.44 * noise(side, row, 6, 55)
                + (side > 0 ? 0.17 : -0.24);
    }

    boolean snow(int side, int row, int height) {
        double line = rise * 0.78 + 10 * noise(side, row, 16, 60) + 6 * noise(side, row, 6, 61);
        return height > line || (row < 15 && height > rise * 0.47 && noise(side, row, 9, 62) > 0.58);
    }

    int boulder(int side, int row) {
        int cellSide = Math.floorDiv(side, 11);
        int cellRow = Math.floorDiv(row, 11);
        double ds = side - (cellSide * 11 + 3 + roll(cellSide, cellRow, 71, 5));
        double dr = row - (cellRow * 11 + 3 + roll(cellSide, cellRow, 72, 5));
        double radius = 1.6 + roll(cellSide, cellRow, 73, 4) * 0.65;
        double size = 1 - (ds * ds + dr * dr * 1.3) / (radius * radius);
        return size > 0 ? (int) Math.ceil(size * (2 + roll(cellSide, cellRow, 74, 4))) : 0;
    }

    double noise(int side, int row, int size, int salt) {
        int i = Math.floorDiv(side, size);
        int j = Math.floorDiv(row, size);
        double s = smooth((side - i * size) / (double) size);
        double r = smooth((row - j * size) / (double) size);
        double back = mix(sample(i, j, salt), sample(i + 1, j, salt), s);
        double front = mix(sample(i, j + 1, salt), sample(i + 1, j + 1, salt), s);
        return mix(back, front, r);
    }

    int roll(int side, int row, int salt, int bound) {
        return (int) (unit(side, row, salt) * bound);
    }

    private double sample(int side, int row, int salt) {
        return 2 * unit(side, row, salt) - 1;
    }

    private double unit(int side, int row, int salt) {
        long bits = seed ^ (side * 0x9E3779B97F4A7C15L) ^ (row * 0xD1B54A32D192ED03L)
                ^ (salt * 0xBF58476D1CE4E5B9L);
        bits = (bits ^ (bits >>> 30)) * 0xBF58476D1CE4E5B9L;
        bits = (bits ^ (bits >>> 27)) * 0x94D049BB133111EBL;
        return ((bits ^ (bits >>> 31)) >>> 11) * 0x1.0p-53;
    }

    private static double smooth(double value) {
        double t = Math.clamp(value, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static double mix(double a, double b, double t) {
        return a + (b - a) * t;
    }
}
