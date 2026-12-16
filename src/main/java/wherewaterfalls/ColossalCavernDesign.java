package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** Saved site and deterministic profiles in plate coordinates. Positive along points into the cavern. */
record ColossalCavernDesign(long seed, int x, int z, Direction down, int pool, int rise, boolean erodedShaft) {
    static final int HALF_WIDTH = 86;
    static final int BACK = -87;
    static final int FRONT = 69;
    static final int FOOT = 30;
    static final int HEADROOM = 42;
    static final int LIP = -40;
    static final int FIRST_STREAM = -1;
    static final int LAST_STREAM = 17;
    private static final int WEIR = -54;
    private static final int UPPER_STEP = 5;

    BlockPos at(int across, int along, int y) {
        return new BlockPos(worldX(across, along), pool + y, worldZ(across, along));
    }

    int worldX(int across, int along) {
        return x + down.getStepZ() * across + down.getStepX() * along;
    }

    int worldZ(int across, int along) {
        return z - down.getStepX() * across + down.getStepZ() * along;
    }

    int across(int worldX, int worldZ) {
        return (worldX - x) * down.getStepZ() - (worldZ - z) * down.getStepX();
    }

    int along(int worldX, int worldZ) {
        return (worldX - x) * down.getStepX() + (worldZ - z) * down.getStepZ();
    }

    Chamber chamber(int s, int a) {
        // Reserve two columns for the shell even when the eroded outline reaches its widest point.
        if (Math.abs(s) > HALF_WIDTH - 2 || a > FRONT - 2 || a < BACK + 2) return null;
        double phase = phase();
        double edge = Math.sqrt(square((s + 3 * Math.sin(a * 0.068)) / 73)
                + square((a - 4 - 3 * Math.sin(s * 0.071 + phase)) / 54));
        edge += 0.036 * Math.sin(s * 0.12 + a * 0.19 + phase)
                + 0.025 * Math.cos(s * 0.24 - a * 0.11);
        if (edge >= 1.0) {
            if (edge < 1.05 + 0.025 * Math.sin(s * 0.16 + a * 0.2)) {
                return new Chamber(-3, 3 + roll(Math.floorDiv(s, 4), Math.floorDiv(a, 4), 4));
            }
            return null;
        }

        double impact = square((s - 8) / 28.0) + square((a - LIP) / 26.0);
        int depth = 3 + (int) Math.round(19 * Math.exp(-impact) + 4 * (1 - edge));
        // The shelf rises from wading depth in one-block steps, with a broad dry front-left shoulder.
        double ledge = Math.min((-s - 21 + 4 * Math.sin(a * 0.13)) / 3.0,
                (a - 2 + 4 * Math.sin(s * 0.12)) / 4.0);
        int floor = ledge >= 0 ? Math.clamp((int) Math.floor(ledge) - 2, -2, 8) : -depth;

        double dome = 1 - edge * edge;
        int roof = 11 + (int) Math.round((rise - 37) * Math.pow(dome, 0.75)
                + 2.5 * Math.sin(s * 0.19 + a * 0.08) * dome
                + 2 * Math.sin(a * 0.21 - s * 0.10) * dome);
        if (a < LIP && a > LIP - 12 && Math.abs(s - 8) < 20) {
            // Undercut the rock behind the curtain while leaving the feeder bed on a solid sill.
            double inlet = 1 - square(square((s - 8) / 20.0));
            double throat = (a - LIP + 12) / 12.0;
            int recess = rise - 14 - (int) Math.round(8 * (1 - throat));
            roof += (int) Math.round(Math.max(0, recess - roof) * inlet * Math.sin(throat * Math.PI / 2));
        }
        return new Chamber(floor, Math.max(floor + 4, roof));
    }

    boolean skylight(int s, int a) {
        var shaft = shaft(s, a);
        return shaft != null && shaft.open(rise);
    }

    Shaft shaft(int s, int a) {
        if (!erodedShaft) {
            if (a < LIP || a > -5 || Math.abs(s - 8) > 26) return null;
            double oval = square((s - 8 + 1.6 * Math.sin(a * 0.34)) / 24.0) + square((a + 29) / 22.0);
            return oval < 1.0 + 0.07 * Math.sin(s * 0.44 + a * 0.3) || curtain(s, a)
                    ? new Shaft(s, a, 0, 0, false, Integer.MAX_VALUE) : null;
        }

        if (a < LIP - 20 || a > 5 || Math.abs(s - 8) > 35) return null;
        double phase = phase();
        double oval = 23 * (Math.sqrt(square((s - 8 + 2.1 * Math.sin(a * 0.27 + phase)) / 24)
                + square((a + 29) / 22.0)) - 1);
        double rear = LIP + 2.4 * Math.sin(s * 0.23 + phase) + 1.7 * Math.sin(s * 0.49 - 0.8) - a;
        if (oval > 13 || rear > 16) return null;
        boolean falls = curtain(s, a);
        var feeder = reach(s, a);
        int sill = feeder == null ? Integer.MAX_VALUE : feeder.bed() - 5;
        return new Shaft(s, a, oval, rear, falls, sill);
    }

    int brink(int s) {
        if (!erodedShaft || s < FIRST_STREAM || s > LAST_STREAM) return LIP;
        return LIP + (int) Math.round(4 * (1 - square((s - 8) / 9.0))
                + 0.85 * Math.sin((s - 2) * 0.47));
    }

    boolean curtain(int s, int a) {
        return s >= FIRST_STREAM && s <= LAST_STREAM && a == brink(s);
    }

    Reach reach(int s, int a) {
        if (a >= brink(s) || a < BACK || Math.abs(s - 5) > 32) return null;
        int center = 8 - (int) Math.round(5 * Math.sin(Math.max(0, LIP - a - 3) * 0.11));
        int width = 9 + (a < -48 ? 1 : 0);
        boolean stream = a > WEIR - 4 && Math.abs(s - center) <= width;
        double basin = square((s - 5 + 2 * Math.sin(a * 0.35)) / 26.0) + square((a + 64) / 16.0);
        boolean lake = a < WEIR && basin < 1 + 0.08 * Math.sin(s * 0.34 + a * 0.17);
        if (!lake && !stream) return null;
        int surface = rise + (a < WEIR ? UPPER_STEP : 0);
        int depth = lake ? 2 + (int) Math.round(7 * (1 - Math.min(1, basin))) : 3;
        return new Reach(surface - depth, surface);
    }

    int band(int s, int a, int y) {
        return Math.floorMod((int) Math.round(y + fold(s, a)), 17);
    }

    int spire(int s, int a) {
        int cellS = Math.floorDiv(s + 6, 13);
        int cellA = Math.floorDiv(a + 6, 13);
        if (roll(cellS, cellA, 10) >= 5) return 0;
        int ds = s - cellS * 13 - roll(cellS + 93, cellA, 5) + 2;
        int da = a - cellA * 13 - roll(cellS, cellA - 66, 5) + 2;
        double radius = 2.0 + roll(cellS - 42, cellA, 4);
        double taper = Math.max(0, 1 - Math.sqrt(square(ds) + square(da)) / radius);
        int length = 6 + roll(cellS, cellA + 81, 13);
        return Math.max(0, (int) Math.round(length * taper * taper));
    }

    int roll(int s, int a, int limit) {
        long hash = seed ^ s * 0x9E3779B97F4A7C15L ^ a * 0xC2B2AE3D27D4EB4FL;
        hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
        return Math.floorMod(hash ^ (hash >>> 27), limit);
    }

    private double phase() {
        return (seed & 63) * 0.11;
    }

    private static double fold(int s, int a) {
        return 4.2 * Math.sin(s * 0.042 + a * 0.063) + 1.8 * Math.sin(a * 0.16 - s * 0.071);
    }

    final class Shaft {
        private final double ribs;
        private final double bedding;
        private final double oval;
        private final double rear;
        private final int side;
        private final int row;
        private final boolean falls;
        private final int sill;

        Shaft(int s, int a, double oval, double rear, boolean falls, int sill) {
            this.oval = oval;
            this.rear = rear;
            this.side = s;
            this.row = a;
            this.falls = falls;
            this.sill = sill;
            ribs = s * 0.22 + a * 0.26 + phase();
            bedding = fold(s, a) + 2.5 * Math.sin(s * 0.11 + a * 0.18);
        }

        boolean open(int y) {
            if (!erodedShaft || falls) return true;
            if (y < 14 || y > sill) return false;

            double depth = Math.max(0, rise - y);
            double apron = Math.min(1, depth / 14);
            double layer = bedding - depth;
            // Broad undercuts meet narrower shelves and ribs that lean through the beds.
            double shelves = 2.1 * Math.sin(layer * 0.33)
                    + 1.1 * Math.sin(layer * 0.64 + 0.7)
                    + 1.9 * TerrainBlend.bedding(seed, side, row, y);
            double ribs = 2.4 * Math.sin(this.ribs + depth * 0.072)
                    + 2.1 * Math.cos(this.ribs * 0.43 - depth * 0.101);
            double scallops = 3.0 * Math.sin(depth * 0.124 + bedding * 0.19);
            double sides = 0.6 * Math.sin(this.ribs * 1.4)
                    + apron * (0.9 + shelves + ribs + scallops);
            double back = apron * (6.5 + shelves + ribs + scallops);
            return oval <= sides && rear <= back;
        }
    }

    private static double square(double value) {
        return value * value;
    }

    record Chamber(int floor, int roof) {}
    record Reach(int bed, int top) {}
}
