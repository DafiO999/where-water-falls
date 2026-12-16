package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** Plan of plate 08 in local coordinates: the river crosses the rim, then the gorge turns along it. */
record ColossalSavannaDesign(long seed, int x, int z, Direction down, boolean mirror, int pool, int rise) {
    static final int MIN_S = -84;
    static final int MAX_S = 87;
    static final int REAR = -88;
    static final int FRONT = 68;
    static final int FIRST_LANE = -58;
    static final int LAST_LANE = 58;
    static final int MOUTH = MAX_S;
    private static final int[] PRONG_ROOTS = {-38, -7, 26};

    record Reach(int top, int depth) {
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

    BlockPos at(int side, int row, int abovePool) {
        int cross = side * crossSign();
        return new BlockPos(x + cross * down.getStepZ() + row * down.getStepX(),
                pool + abovePool, z - cross * down.getStepX() + row * down.getStepZ());
    }

    int rim(int side) {
        double phase = roll(71, 9, 64) * Math.PI / 32;
        double longCurve = 6 * Math.sin(side * 0.053 + phase) + side * 0.052;
        double ledges = 2.6 * Math.sin(side * 0.22 - phase) + 1.25 * Math.sin(side * 0.51);
        return (int) Math.round(longCurve + ledges);
    }

    int upperLip(int side) {
        return rim(side) - 13 - roll(Math.floorDiv(side, 7), 31, 4);
    }

    int shelf(int side) {
        if (side < -42) return 34;
        if (side > -23 && side < 6) return 26;
        if (side > 31) return 37;
        return 0;
    }

    int lowerLip(int side) {
        return rim(side) + (shelf(side) > 0 ? 8 + roll(Math.floorDiv(side, 5), 68, 4) : 0);
    }

    int basinBack(int side) {
        return 35 + (int) Math.round(4.2 * Math.sin(side * 0.072 + 0.5) + 1.8 * Math.sin(side * 0.24));
    }

    int mouthCenter(int side) {
        return 29 + (int) Math.round(8 * smooth((side - 58) / 29.0));
    }

    int mouthHalfWidth(int side) {
        return (int) Math.round(19 - 11 * smooth((side - 57) / 30.0));
    }

    private boolean basin(int side, int row) {
        if (side < -66 || side > MOUTH) return false;
        if (side < FIRST_LANE) {
            double west = ellipse(side, row, -53, 17, 14.7, 21);
            return row >= 2 && west < 1;
        }
        if (side <= LAST_LANE) return row >= lowerLip(side) && row <= basinBack(side);
        return Math.abs(row - mouthCenter(side)) <= mouthHalfWidth(side);
    }

    private double lakeOutline(int side, int row) {
        double shape = ellipse(side, row, -2, -45, 56, 33);
        return shape + 0.075 * Math.sin(side * 0.22 + row * 0.17)
                + 0.06 * Math.sin(row * 0.33 - side * 0.12);
    }

    private int prong(int side, int row) {
        for (int index = 0; index < PRONG_ROOTS.length; index++) {
            int root = PRONG_ROOTS[index];
            int front = rim(root) + 4 - index * 2;
            int back = upperLip(root) - 12 + index * 3;
            if (row < back || row > front) continue;
            double t = (row - back) / (double) (front - back);
            double center = root + (index == 1 ? -3 : 3) * Math.sin(t * 2.6);
            double half = (6.8 - index * 0.85) * Math.sin(Math.PI * (0.08 + t * 0.92));
            if (Math.abs(side - center) <= half) return rise + 3 + (int) Math.round(3 * Math.sin(t * 5 + index));
        }
        return 0;
    }

    int island(int side, int row) {
        double shape = Math.min(ellipse(side, row, -22, -54, 7, 9), ellipse(side, row, 18, -61, 8.5, 7.5));
        shape = Math.min(shape, ellipse(side, row, 28, -33, 5.9, 6.6));
        if (shape < 1) return rise + 1 + (int) Math.round(4 * (1 - shape));
        return prong(side, row);
    }

    int boulder(int side, int row) {
        if (!basin(side, row) || side >= 70 || row < lowerLip(side) + 9) return 0;
        int index = Math.floorDiv(side + 62, 14);
        int center = index * 14 - 57 + roll(index, 83, 5) - 2;
        int reach = 17 + roll(index, 64, 13);
        double rock = ellipse(side, row, center, reach, 2.6 + roll(index, 27, 4) * 0.6, 3.6);
        return rock < 1 ? 1 + (int) Math.floor((1 - rock) * (2 + roll(index, 3, 5))) : 0;
    }

    Reach water(int side, int row) {
        if (side < MIN_S || side > MAX_S || row < REAR || row > FRONT) return null;
        // The eastern run joins water already at pool level, so its last blocks are level with the river.
        if (basin(side, row)) {
            if (island(side, row) > 0 || boulder(side, row) > 0) return null;
            int depth = side > 69 ? 4 : row <= lowerLip(side) + 5 ? 8 : 5;
            return new Reach(0, depth);
        }
        if (side < FIRST_LANE || side > LAST_LANE || row < -78 || row >= lowerLip(side)
                || island(side, row) > 0) return null;
        int upper = upperLip(side);
        int rim = rim(side);
        if (row >= rim) return shelf(side) > 0 ? new Reach(shelf(side), 2) : null;
        if (row >= upper) return new Reach(rise - 8, 2);

        double lake = lakeOutline(side, row);
        int width = 52 + (int) Math.round(6 * Math.sin(row * 0.11));
        if (lake >= 1 && (row < -43 || Math.abs(side + (row + 30) / 7) > width)) return null;
        int depth = row >= upper - 1 ? 1 : Math.clamp(2 + (int) Math.round(6 * (1 - lake)), 2, 8);
        return new Reach(rise, depth);
    }

    int neighboringWater(int side, int row, int fallback) {
        int top = fallback;
        for (int offset = -1; offset <= 1; offset += 2) {
            Reach across = water(side + offset, row);
            Reach along = water(side, row + offset);
            if (across != null) top = Math.max(top, across.top);
            if (along != null) top = Math.max(top, along.top);
        }
        return top;
    }

    int oppositeWall(int side) {
        return side <= LAST_LANE ? basinBack(side) : mouthCenter(side) + mouthHalfWidth(side);
    }

    int plateau(int side, int row) {
        double wind = 4 * Math.sin(side * 0.072 + row * 0.09) + 2.1 * Math.sin(side * 0.26 - row * 0.11);
        double mesa = 11 * Math.exp(-square((side + 50) / 20.0) - square((row + 58) / 36.0));
        return rise + 3 + (int) Math.round(wind + mesa);
    }

    double blend(int side, int row) {
        int across = Math.min(side - MIN_S, MAX_S - side);
        int along = Math.min(row - REAR, FRONT - row);
        return TerrainBlend.rounded(seed, side, row, across / 29.0, along / 23.0);
    }

    int band(int side, int row, int y) {
        int sag = (int) Math.round(2.4 * Math.sin(side * 0.065) + 0.8 * Math.sin(row * 0.12 + side * 0.19));
        return Math.floorDiv(y + sag, 4);
    }

    int roll(int s, int a, int limit) {
        long hash = seed ^ s * 0x9E3779B97F4A7C15L ^ a * 0xC2B2AE3D27D4EB4FL;
        hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
        return Math.floorMod(hash ^ (hash >>> 27), limit);
    }

    private static double smooth(double t) {
        t = Math.clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static double ellipse(int side, int row, int x, int z, double rx, double rz) {
        return square((side - x) / rx) + square((row - z) / rz);
    }

    private static double square(double x) {
        return x * x;
    }
}
