package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** The local plan of plate 04. Row zero is the lip and positive rows open toward the valley. */
record ColossalBasaltDesign(long seed, int x, int z, Direction down, int pool, int rise, boolean bankedLake) {
    static final int SIDE = 87;
    static final int REAR = -74;
    static final int FRONT = 102;
    static final int FOOT = 25;
    static final int CROWN = 28;
    static final int HALF_CURTAIN = 10;

    ColossalBasaltDesign(long seed, int x, int z, Direction down, int pool, int rise) {
        this(seed, x, z, down, pool, rise, true);
    }

    BlockPos at(int side, int row, int y) {
        return new BlockPos(x + side * down.getStepZ() + row * down.getStepX(),
                pool + y, z - side * down.getStepX() + row * down.getStepZ());
    }

    int across(int worldX, int worldZ) {
        return (worldX - x) * down.getStepZ() - (worldZ - z) * down.getStepX();
    }

    int along(int worldX, int worldZ) {
        return (worldX - x) * down.getStepX() + (worldZ - z) * down.getStepZ();
    }

    double wallDistance(int side, int row) {
        double center = 3.5 * Math.sin(row * 0.045);
        double flank = Math.max(0, row - 45);
        double across = side - center;
        double back = Math.max(0, 45 - row) * 1.29;
        return Math.hypot(across, back) - (58 + flank * 0.17)
                + 2.7 * Math.sin(side * 0.087 + row * 0.074)
                + 1.8 * Math.sin(side * 0.165 - row * 0.096);
    }

    Column column(int side, int row) {
        double arc = 58 * Math.atan2(side, Math.max(0, 45 - row) * 1.29)
                + Math.copySign(Math.max(0, row - 45), side);
        int nearest = (int) Math.floor(arc / 5.4);
        int index = nearest;
        double edge = Double.POSITIVE_INFINITY;
        for (int candidate = nearest - 1; candidate <= nearest + 1; candidate++) {
            double center = (candidate + 0.5) * 5.4 + (roll(candidate, 0, 20) - 9) * 0.19;
            double distance = Math.abs(arc - center);
            if (distance < edge) {
                index = candidate;
                edge = distance;
            }
        }

        int end = 27 + roll(index, 1, 16);
        double face = roll(index, 2, 8) - 5 + Math.max(0, edge - 1.35) * 1.15;
        int shelf = 63 + roll(index, 3, 17) + (rise - 88);
        return new Column(index, face, end, shelf, roll(index, 4, 9) - 4);
    }

    record Column(int index, double face, int end, int shelf, int crown) {
        double front(int y) {
            double step = (4.5 + Math.floorMod(index, 5)) * smooth((end + 7 - y) / 13.0);
            double joint = 2.8 * Math.exp(-square((y - shelf) / 2.7));
            double weathering = 2.1 * Math.sin(y * 0.075 + index * 0.68) + 0.9 * Math.sin(y * 0.25 - index * 0.46);
            return face + step + joint + weathering;
        }
    }

    int rim(int side, int row, Column column) {
        double phase = roll(710, 8, 100) * Math.PI / 50;
        double brow = 7.6 * Math.sin(side * 0.047 + row * 0.047 + phase)
                + 3.8 * Math.sin(side * 0.12 - row * 0.082);
        double descent = smooth((row - 10 - side * 0.085) / 77.0) * (rise - 3.0);
        return rise + 11 + (int) Math.round(brow - descent) + column.crown;
    }

    int lakeDepth(int side, int row) {
        if (row >= 0 || row <= REAR) return 0;
        double outline = lakeOutline(side, row);
        double axis = row > -10 ? 0 : 4.2 * Math.sin((row + 10) * 0.10);
        int half = HALF_CURTAIN + (int) (5 * smooth((-row - 3) / 21.0));
        boolean channel = row >= -35 && Math.abs(side - axis) <= half;
        if (outline >= 1 && !channel) return 0;
        return row >= -3 ? 1 : Math.clamp((int) Math.round(3 + 6 * (1 - outline)), 2, 9);
    }

    double lakeShoreDistance(int side, int row) {
        return Math.max(0, (Math.sqrt(Math.max(0, lakeOutline(side, row))) - 1) * 29);
    }

    private double lakeOutline(int side, int row) {
        // Leave room behind the new lake for stepped banks inside the structure's footprint.
        double across = (side + 4.0) / (bankedLake ? 33 : 37);
        double along = bankedLake ? (row + 39.0) / (row < -39 ? 18 : 23) : (row + 45.0) / 24;
        return square(across) + square(along)
                + 0.12 * Math.sin(side * 0.17 + row * 0.20)
                + 0.087 * Math.sin(row * 0.32 - side * 0.21);
    }

    int poolDepth(int side, int row, double wall) {
        if (row < -2 || row > 79) return 0;
        double shore = square((side + 2.8 * Math.sin(row * 0.09)) / 59) + square((row - 29.0) / 49)
                + 0.066 * Math.sin(row * 0.23 - side * 0.19)
                + 0.048 * Math.sin(side * 0.41 + row * 0.16);
        if (Math.abs(side) <= HALF_CURTAIN + 1 && row <= 2) return 18;
        if (shore >= 1 || wall > -2.5) return 0;
        double plunge = Math.exp(-square(side / 22.0) - square((row - 6.0) / 24));
        double depth = 2 + 7 * (1 - shore) + 10 * plunge;
        return Math.clamp((int) Math.round(depth), 2, 18);
    }

    int recessFloor(int side, int row) {
        if (row > -1 || row < -15 || Math.abs(side) > 20) return rise;
        return row >= -2 ? 1 : 5;
    }

    boolean behindCurtain(int side, int row, int y, int floor) {
        if (y < floor || y > rise - 5) return false;
        double arch = square((side + row * 0.15) / 17.0) + square((row + 1.0) / 15);
        double height = (rise - 13) * Math.sqrt(Math.max(0, 1 - arch));
        int chip = roll(Math.floorDiv(side, 3), Math.floorDiv(row, 3), 4);
        return y <= 5 + height + chip && arch < 1;
    }

    int talus(int side, int row, double wall) {
        double foot = smooth((wall + 20) / 20);
        double taper = 1 - 0.52 * smooth((row - 59) / 30.0);
        double tongues = 0.62 + 0.24 * Math.sin(side * 0.19 + row * 0.23)
                + 0.14 * Math.sin(row * 0.38 - side * 0.32);
        int cx = Math.floorDiv(side + 4, 11);
        int cz = Math.floorDiv(row + 3, 10);
        int centerX = cx * 11 + roll(cx, cz, 5) - 1;
        int centerZ = cz * 10 + roll(cz, cx + 29, 5);
        double stone = 1 - square((side - centerX) / 3.8) - square((row - centerZ) / 3.2);
        int block = (int) Math.round(Math.max(0, stone) * (2 + roll(cx + 70, cz, 5)));
        return 1 + (int) Math.round(20 * foot * taper * tongues) + block;
    }

    double margin(int side, int row) {
        double horizontal = (SIDE - Math.abs(side)) / 25.0;
        double ends = Math.min(row - REAR, FRONT - row) / 26.0;
        return TerrainBlend.rounded(seed, side, row, horizontal, ends);
    }

    int roll(int side, int row, int limit) {
        long hash = seed ^ side * 0x9E3779B97F4A7C15L ^ row * 0xC2B2AE3D27D4EB4FL;
        hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
        return Math.floorMod(hash ^ (hash >>> 27), limit);
    }

    static double smooth(double t) {
        t = Math.clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static double square(double value) {
        return value * value;
    }
}
