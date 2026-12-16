package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** The high feeder, undercut narrows, and three pools of plate 02. */
record ColossalSandstoneDesign(long seed, int x, int z, Direction down, int base, int drop) {
    static final int HALF_WIDTH = 79;
    static final int BACK = -83;
    static final int END = 80;
    static final int MAIN_POOL = 6;
    static final int MAIN_HALF = 7;
    private static final int LAKE_ROW = -52;
    private static final int HEAD = -80;
    private static final int FIRST_CASCADE = 43;
    private static final int LAST_CASCADE = 56;
    private static final int OUTLET = 73;

    record Reach(int top, int bed) {}

    record Column(int side, int row, Reach water, int incoming, int boulder, boolean island) {}

    BlockPos at(int side, int row, int aboveBase) {
        return new BlockPos(x + side * down.getStepZ() + row * down.getStepX(), base + aboveBase,
                z - side * down.getStepX() + row * down.getStepZ());
    }

    int side(int worldX, int worldZ) {
        return (worldX - x) * down.getStepZ() - (worldZ - z) * down.getStepX();
    }

    int row(int worldX, int worldZ) {
        return (worldX - x) * down.getStepX() + (worldZ - z) * down.getStepZ();
    }

    int crest() {
        return MAIN_POOL + drop;
    }

    int lake() {
        return crest() + 8;
    }

    int pool(int row) {
        return row < FIRST_CASCADE ? MAIN_POOL : row < LAST_CASCADE ? 3 : 0;
    }

    double bend(int row) {
        if (row < 0) return 5 * Math.sin((row + 1) * 0.101) * smooth((-row - 1) / 12.0);
        return 9 * Math.sin(row * 0.077) + 3.3 * Math.sin(row * 0.162);
    }

    private double lakeOutline(int side, int row) {
        return ellipse(side, row, -4, LAKE_ROW, 34, 26)
                + 0.083 * Math.sin(side * 0.22 + row * 0.31) + 0.067 * Math.sin(row * 0.29);
    }

    private boolean island(int side, int row) {
        return ellipse(side, row, -16, -60, 5.4, 5.9) < 1
                || ellipse(side, row, 11, -46, 5.1, 4.8) < 1;
    }

    int boulder(int side, int row) {
        double rock = Math.max(rock(side, row, 14, 21, 7.1, 6.3, 9),
                Math.max(rock(side, row, -12, 34, 5.4, 5.5, 8),
                        Math.max(rock(side, row, 4, 47, 3.6, 3.4, 6), rock(side, row, -5, 63, 5.5, 4.7, 5))));
        return (int) Math.floor(rock);
    }

    private static double rock(int side, int row, int x, int z, double rx, double rz, double height) {
        double cuts = 0.09 * Math.sin(side * 0.98 - row * 0.66) + 0.08 * Math.sin(row * 1.12);
        return Math.max(0, height * (1 - ellipse(side, row, x, z, rx, rz) + cuts));
    }

    Reach water(int side, int row) {
        if (row < HEAD || row > OUTLET || Math.abs(side) > HALF_WIDTH) return null;
        if (row < 0) {
            if (island(side, row)) return null;
            double outline = lakeOutline(side, row);
            if (outline < 1) return new Reach(lake(), lake() - Math.clamp((int) Math.round(2 + 8 * (1 - outline)), 2, 10));
            int width = MAIN_HALF + (row < -14 ? roll(Math.floorDiv(row, 5), 46, 3) - 1 : 0);
            if (row < -45 || Math.abs(side - bend(row)) > width) return null;
            int top = row < -29 ? lake() : row < -15 ? crest() + 4 : crest();
            return new Reach(top, top - (row >= -3 ? 1 : 2));
        }

        int level = pool(row);
        double width = waterWidth(row);
        if (!(row < 2 && Math.abs(side) <= MAIN_HALF) && Math.abs(side - bend(row)) > width) return null;
        if (boulder(side, row) > 0) return null;
        int depth = row < 13 ? 11 - row / 4 : row < 42 ? 5 : 4;
        depth = Math.clamp(depth - Math.max(0, (int) (Math.abs(side - bend(row)) - width + 5)), 2, 11);
        return new Reach(level, level - depth);
    }

    private double waterWidth(int row) {
        if (row < FIRST_CASCADE) return basinWidth(row);
        if (row < LAST_CASCADE) return narrowsWidth(row);
        return outletWidth(row);
    }

    private static double basinWidth(int row) {
        return 10.4 + 12.5 * Math.exp(-square((row - 24) / 16.0));
    }

    private static double narrowsWidth(int row) {
        return 7.3 + 1.4 * Math.sin((row - FIRST_CASCADE) * 0.28);
    }

    private static double outletWidth(int row) {
        return (10 + 3.6 * Math.exp(-square((row - 66) / 5.0))) * smooth((OUTLET + 3 - row) / 9.0);
    }

    Column column(int side, int row) {
        Reach water = water(side, row);
        int highest = water == null ? Integer.MIN_VALUE : water.top;
        for (int sign : new int[]{-1, 1}) {
            Reach across = water(side + sign, row);
            Reach along = water(side, row + sign);
            if (across != null) highest = Math.max(highest, across.top);
            if (along != null) highest = Math.max(highest, along.top);
        }
        return new Column(side, row, water, highest, row < 0 ? 0 : boulder(side, row), row < 0 && island(side, row));
    }

    boolean recessZone(int side, int row) {
        return row >= -9 && row < 0 && Math.abs(side) <= 15;
    }

    boolean open(Column c, int y) {
        int side = c.side;
        int row = c.row;
        Reach water = c.water;
        if (water != null && y > water.bed && y <= c.incoming) return true;
        if (recessZone(side, row) && y > MAIN_POOL && y < 34
                && square((side - 0.5) / 13.5) + square((y - 17.0) / 15) + square(row / 11.0) < 1) {
            return true;
        }
        if (water != null && y <= water.bed || water == null && y <= c.incoming) return false;
        if (c.boulder > 0 && y <= c.boulder + pool(row)) return false;

        if (row < 0) {
            if (headwallBay(side, row, y)) return true;
            if (row < HEAD - 2 || y <= crest() || c.island) return false;
            double outline = lakeOutline(side, row);
            if (y > lake() && outline < 1 + Math.min(0.66, (y - lake()) * 0.035)) return true;
            if (row < -45) return false;
            return Math.abs(side - bend(row)) <= 7.4 + (y - crest()) * 0.59 + Math.sin(row * 0.33);
        }

        if (y <= pool(row) || row > END - 2) return false;
        return insideGorge(side, row, y);
    }

    private boolean headwallBay(int side, int row, int y) {
        if (row < -22 || y <= MAIN_POOL || Math.abs(side) <= MAIN_HALF || !insideGorge(side, 0, y)) return false;
        // Erode either shoulder of the fall into bays separated by thicker fins and bedding ledges.
        double distance = Math.abs(side);
        double height = y / (double) crest();
        double lip = smooth((distance - MAIN_HALF) / 7.0);
        double phase = roll(side < 0 ? -13 : 13, 0, 64) * Math.PI / 32;
        int layer = band(side, 0, y);
        double ribs = 4.0 * Math.sin(distance * 0.31 + y * 0.065 + phase)
                + 2.7 * Math.cos(distance * 0.58 - y * 0.11);
        double ledge = 2.1 * Math.sin(layer * 1.43 + phase) + 1.3 * Math.cos(layer * 0.68);
        double arch = 4.5 * Math.sin(Math.PI * Math.clamp(height, 0, 1));
        return -row <= lip * (10 + arch + ribs + ledge);
    }

    private boolean insideGorge(int side, int row, int y) {
        // The rock walls follow the valley through the cascades, whose water levels step abruptly.
        double intoNarrows = narrowsBlend(row);
        double intoOutlet = outletBlend(row);
        double floor = MAIN_POOL - 3 * (intoNarrows + intoOutlet);
        double bank = lerp(lerp(basinWidth(row), narrowsWidth(row), intoNarrows), outletWidth(row), intoOutlet);
        double center = bend(row);
        double undercut = 5.3 * Math.exp(-square((y - floor - 7) / 8.5));
        double overhang = (side < center ? 6.5 : 4.4) * Math.exp(-square((y - 30) / 12.0));
        double flare = Math.clamp((y - 38) * 0.54, 0, 28);
        double along = 1.65 * Math.sin(row * 0.29 + y * 0.046) + 0.8 * Math.sin(row * 0.64 - y * 0.25);
        double ledge = 1.7 * Math.sin(band(side, row, y) * 1.35 + row * 0.14)
                * smooth((row - 28) / 10.0) * smooth((END - row) / 14.0);
        double width = (Math.max(9, bank + 2) + undercut - overhang + flare + along + ledge)
                * smooth((END - row) / 21.0);
        return Math.abs(side - center - 2.6 * Math.sin(y * 0.055 + row * 0.04)) < width;
    }

    int washCeiling(Column c) {
        if (c.row < 34 || c.water != null || c.incoming > MAIN_POOL || c.boulder > 0) return Integer.MAX_VALUE;
        double distance = Math.abs(c.side - bend(c.row));
        double shoulder = distance + 2.8 * Math.sin(c.row * 0.19 + c.side * 0.12)
                + 1.45 * Math.sin(c.side * 0.43 - c.row * 0.21);
        double weight = smooth((c.row - 34) / 25.0) * (1 - smooth((shoulder - 14) / 30.0));
        double floor = MAIN_POOL - 3 * (narrowsBlend(c.row) + outletBlend(c.row));
        double bench = 1.7 * TerrainBlend.bedding(seed, c.side, c.row, (int) shoulder);
        double grade = floor + Math.max(2, (shoulder - 8) * 0.78 + bench);
        return Math.max(c.incoming, (int) Math.round(lerp(lake() + 29, grade, weight)));
    }

    int plateau(int side, int row) {
        double phase = roll(67, 13, 128) * Math.PI / 64;
        double swell = 6 * Math.sin(side * 0.077 + row * 0.054 + phase)
                + 4 * Math.sin(side * 0.21 - row * 0.087);
        double riff = 10 * Math.exp(-square((side + 43) / 25.0) - square((row - 1) / 43.0));
        return lake() + 9 + (int) Math.round(swell + riff) - Math.max(0, row - 21) / 5;
    }

    int islandCap(int side, int row) {
        return island(side, row) ? lake() + 2 + roll(Math.floorDiv(side, 3), Math.floorDiv(row, 3), 4) : 0;
    }

    double blend(int side, int row) {
        double across = (HALF_WIDTH - Math.abs(side)) / 28.0;
        double along = Math.min(row - BACK, END - row) / 24.0;
        return TerrainBlend.rounded(seed, side, row, across, along);
    }

    int band(int side, int row, int y) {
        int bow = (int) Math.round(2.7 * Math.sin(side * 0.083 + row * 0.036)
                + 1.65 * Math.sin(row * 0.17 - side * 0.072));
        return Math.floorDiv(y + bow, 4);
    }

    int roll(int side, int row, int limit) {
        long hash = seed ^ side * 0x9E3779B97F4A7C15L ^ row * 0xC2B2AE3D27D4EB4FL;
        hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
        return Math.floorMod(hash ^ (hash >>> 27), limit);
    }

    private static double smooth(double value) {
        double t = Math.clamp(value, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static double narrowsBlend(int row) {
        return smooth((row - FIRST_CASCADE + 9) / 18.0);
    }

    private static double outletBlend(int row) {
        return smooth((row - LAST_CASCADE + 5) / 14.0);
    }

    private static double lerp(double from, double to, double weight) {
        return from + (to - from) * weight;
    }

    private static double ellipse(int side, int row, int x, int z, double rx, double rz) {
        return square((side - x) / rx) + square((row - z) / rz);
    }

    private static double square(double x) {
        return x * x;
    }
}
