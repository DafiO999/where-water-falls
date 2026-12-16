package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** Local plan for plate 05, with the glacier upriver and a descending braid below its shelf. */
record ColossalGlacierDesign(long seed, int x, int z, Direction down, boolean mirror, int pool, int rise) {
    static final int MIN_SIDE = -88;
    static final int MAX_SIDE = 87;
    static final int BACK = -80;
    static final int FRONT = 91;
    static final int OUTLET = -25;
    static final int HALF_CURTAIN = 17;
    static final int FOOT = 43;
    static final int CROWN = 37;
    static final int LAST_RIFFLE = 68;
    private static final int FIRST_RIFFLE = -19;
    private static final int RIFFLE_LENGTH = 4;
    private static final int TARN_END = 82;

    record Reach(int surface, int bed, boolean feeder, boolean tarn) {}

    BlockPos at(int side, int row, int height) {
        int cross = mirror ? -side : side;
        return new BlockPos(x + cross * down.getStepZ() + row * down.getStepX(), pool + height,
                z - cross * down.getStepX() + row * down.getStepZ());
    }

    int side(int worldX, int worldZ) {
        int offset = (worldX - x) * down.getStepZ() - (worldZ - z) * down.getStepX();
        return mirror ? -offset : offset;
    }

    int row(int worldX, int worldZ) {
        return (worldX - x) * down.getStepX() + (worldZ - z) * down.getStepZ();
    }

    private int shelfLine(int side) {
        return -20 - (side - OUTLET) / 5
                + (int) Math.round(3 * Math.sin(side * 0.071) + 1.5 * Math.sin(side * 0.23));
    }

    int lip(int side) {
        return -20 + (int) Math.round(1.35 * Math.sin((side - OUTLET) * 0.18)
                + 0.7 * Math.sin(side * 0.41));
    }

    private double feederOutline(int side, int row) {
        return ellipse(side, row, -24 + 3 * Math.sin(row * 0.11), -48, 26, 24)
                + 0.065 * Math.sin(side * 0.38 - row * 0.26);
    }

    int riverCenter(int row) {
        double progress = Math.clamp((row + 3) / 74.0, 0, 1);
        return OUTLET + (int) Math.round(48 * progress - 3 * Math.sin(Math.PI * 2 * progress));
    }

    private int riverHalfWidth(int row) {
        if (row <= -16) return HALF_CURTAIN + 2;
        if (row <= 5) return 17 + (int) Math.round(4 * Math.sin((row + 16) * 0.15));
        if (row <= 63) return 20 + (int) Math.round(2 * Math.sin((row - 5) * 0.091));
        return 14;
    }

    int riverLevel(int row) {
        return -Math.max(0, (Math.min(row, LAST_RIFFLE) - FIRST_RIFFLE) / RIFFLE_LENGTH);
    }

    private double barShape(int side, int row) {
        double center = riverCenter(row);
        return Math.min(ellipse(side, row, center - 1 + 2 * Math.sin(row * 0.19), 24, 7.9, 20),
                ellipse(side, row, center - 1 + 2 * Math.sin(row * 0.28), 60, 4.4, 7));
    }

    int bar(int side, int row) {
        double outline = barShape(side, row) + 0.07 * Math.sin(side * 0.55 + row * 0.3);
        return outline < 1 ? 1 + (int) Math.round(3 * (1 - outline)) : 0;
    }

    int erratic(int side, int row) {
        if (row < -10 || row > 79) return 0;
        int group = Math.floorDiv(row + 10, 12);
        int along = group * 12 - 6 + roll(group, 7, 6);
        int center = riverCenter(along);
        int outer = riverHalfWidth(along) + 5;
        int inner = roll(group, 81, 2) == 0 ? -outer : outer;
        double footprint = Math.min(ellipse(side, row, center + inner, along, 5.8, 4.2),
                ellipse(side, row, center - inner + Integer.signum(inner) * 2, along - 4, 4.8, 3.7));
        if (group <= 3 || group >= 6) {
            footprint = Math.min(footprint, ellipse(side, row, center + roll(group, 44, 7) - 3,
                    along + 1, 2.5, 2.9));
        }
        footprint += (roll(side, row, 7) - 3) * 0.041;
        return footprint < 1 ? 1 + (int) Math.round((1 - footprint) * (group % 3 == 0 ? 6 : 4)) : 0;
    }

    Reach water(int side, int row) {
        if (row < BACK || row > TARN_END || side < MIN_SIDE || side > MAX_SIDE) return null;
        double lake = feederOutline(side, row);
        boolean notch = Math.abs(side - OUTLET) <= HALF_CURTAIN && row >= -46 && row < lip(side);
        if ((row < -26 && lake < 1) || notch) {
            int depth = row >= -28 ? 2 : Math.clamp(3 + (int) (6 * (1 - lake)), 2, 9);
            return new Reach(rise, rise - depth, true, false);
        }
        if (row < -22 || (Math.abs(side - OUTLET) <= HALF_CURTAIN && row < lip(side))) return null;
        if (row < -16 && Math.abs(side - OUTLET) > HALF_CURTAIN + Math.max(0, row + 19)) return null;
        if (bar(side, row) > 0 || erratic(side, row) > 0) return null;

        int top = riverLevel(row);
        if (row > LAST_RIFFLE) {
            double tarn = ellipse(side, row, riverCenter(LAST_RIFFLE) + 1, 72, 17.5, 10.5)
                    + 0.07 * Math.sin(side * 0.36 + row * 0.63);
            if (tarn >= 1) return null;
            return new Reach(top, top - 2 - (int) (4 * (1 - tarn)), false, true);
        }
        if (row >= -16 && Math.abs(side - riverCenter(row)) > riverHalfWidth(row)) return null;
        int depth = row < -15 ? 3 + Math.max(0, 4 - Math.abs(row + 19)) : 1;
        return new Reach(top, top - depth, false, false);
    }

    double edgeBlend(int side, int row) {
        int cross = Math.min(side - MIN_SIDE, MAX_SIDE - side);
        return TerrainBlend.rounded(seed, side, row, cross / 29.0, (row - BACK) / 23.0);
    }

    int glacierTop(int side, int row, int ground) {
        double wave = 3.1 * Math.sin(side * 0.12 + row * 0.07) + 1.7 * Math.sin(side * 0.32 - row * 0.19);
        double slope = 17 - 0.47 * (side - OUTLET);
        double backRidge = 22 * Math.exp(-ellipse(side, row, -51, -55, 38, 14))
                + 16 * Math.exp(-ellipse(side, row, 29, -57, 25, 12));
        int height = Math.min(rise + CROWN - 2, rise + (int) Math.round(slope + wave + backRidge));
        return TerrainBlend.height(ground, height, edgeBlend(side, row));
    }

    boolean shelf(int side, int row) {
        int end = shelfLine(side) + 8 - Math.max(0, Math.abs(side + 3) - 56) / 2;
        return edgeBlend(side, row) > 0 && row <= end;
    }

    int iceFace(int side, int y, int top) {
        double height = Math.clamp(y / (double) Math.max(top, 1), 0, 1);
        double scallops = 4 + 3.6 * Math.sin(side * 0.22 + y * 0.041)
                + 1.8 * Math.sin(side * 0.49 - y * 0.092);
        double undercut = -Math.max(0, scallops) * Math.sin(Math.PI * Math.min(1, height / 0.81));
        double lip = 6.8 * Math.exp(-Math.pow((height - 0.79) / 0.24, 2));
        double toe = (4.5 + 2 * Math.sin(side * 0.093)) * (1 - smooth(height / 0.31));
        double beds = 2.4 * TerrainBlend.bedding(seed, side, shelfLine(side), y) * Math.sin(Math.PI * height);
        return shelfLine(side) + (int) Math.round(undercut + lip + toe + beds);
    }

    int tongue(int side, int row) {
        // Two overlapping ice lobes grade down into the hollow on the long side of the shelf.
        double main = ellipse(side, row, 20 + 0.22 * row, -17, 42, 32);
        double outer = ellipse(side, row, 49 + 0.15 * row, -23, 28, 29);
        double shape = Math.min(main, outer) + 0.055 * Math.sin(side * 0.31 - row * 0.24);
        if (shape >= 1 || side <= OUTLET + HALF_CURTAIN || row > 12) return Integer.MIN_VALUE;
        double relief = Math.sqrt(1 - shape) * (rise * 0.57) - (row + 19) * 0.45;
        int step = 4 + roll(Math.floorDiv(side, 16), 4, 3);
        return riverLevel(row) + 2 + Math.max(0, (int) relief / step * step);
    }

    int band(int side, int row, int y) {
        int curve = (int) Math.round(3 * Math.sin(side * 0.083 + row * 0.048)
                + 1.6 * Math.sin(side * 0.19 - row * 0.1) + side * 0.10);
        return Math.floorDiv(y + curve, 6);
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

    private static double ellipse(int side, int row, double x, double z, double rx, double rz) {
        double s = (side - x) / rx;
        double a = (row - z) / rz;
        return s * s + a * a;
    }
}
