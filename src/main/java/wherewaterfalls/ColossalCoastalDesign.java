package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** The same coastline, streams and rock shelves can be reconstructed independently in every chunk. */
record ColossalCoastalDesign(long seed, int x, int z, Direction down, int sea, int lake) {
    static final int HALF_WIDTH = 84;
    static final int REAR = -88;
    static final int FRONT = 64;
    static final int MAIN_SIDE = 7;
    static final int WEST_SIDE = -46;
    static final int EAST_SIDE = 49;
    static final int MAIN_HALF = 9;
    static final int WEST_HALF = 4;
    static final int EAST_HALF = 5;
    static final int EAST_SHELF = 29;

    record Reach(int top, int depth) {
        int bed() {
            return top - depth;
        }
    }

    int worldX(int across, int along) {
        return x + across * down.getStepZ() + along * down.getStepX();
    }

    int worldZ(int across, int along) {
        return z - across * down.getStepX() + along * down.getStepZ();
    }

    int across(int worldX, int worldZ) {
        return (worldX - x) * down.getStepZ() - (worldZ - z) * down.getStepX();
    }

    int along(int worldX, int worldZ) {
        return (worldX - x) * down.getStepX() + (worldZ - z) * down.getStepZ();
    }

    BlockPos at(int across, int along, int aboveSea) {
        return new BlockPos(worldX(across, along), sea + aboveSea, worldZ(across, along));
    }

    int rim(int across) {
        double phase = roll(71, 0, 128) * Math.PI / 64;
        double point = 12 * Math.exp(-square((across - 45) / 24.0));
        double cove = 9 * Math.exp(-square((across + 19) / 26.0));
        double scallops = 4 * Math.sin(across * 0.083 + phase) + 2.2 * Math.sin(across * 0.23 - phase);
        return (int) Math.round(point - cove + scallops);
    }

    int eastEdge(int across) {
        return rim(across) + 7 + (int) Math.round(Math.sin(across * 0.42));
    }

    int mainCrest() {
        return lake - 7;
    }

    int terraceCrest() {
        return lake - 9;
    }

    int westCrest() {
        return lake - 13;
    }

    Reach water(int across, int along) {
        if (along > rim(across)) {
            if (eastLane(across) && along <= eastEdge(across)) return new Reach(EAST_SHELF, 2);
            return null;
        }
        if (along < -80 || Math.abs(across) > 60) return null;
        if (islets(across, along)) return null;

        double shore = lakeOutline(across, along);
        if (shore < 1) {
            int depth = Math.clamp((int) Math.round(2 + 7 * (1 - shore)), 2, 9);
            return new Reach(lake, depth);
        }
        if (along < -59) return null;

        int main = MAIN_SIDE + (along < -18 ? (int) Math.round(4 * Math.sin((along + 18) / 12.0)) : 0);
        int mainHalf = along < -12 ? 7 : MAIN_HALF;
        if (Math.abs(across - main) <= mainHalf) {
            int top = along < -34 ? lake : along < -23 ? lake - 3 : mainCrest();
            return new Reach(top, along >= rim(across) - 1 ? 1 : 2);
        }

        int west = bend(-18, WEST_SIDE, along, -49, -22) + meander(along, -52, -11);
        int westHalf = along < -24 && Math.floorMod(along, 8) < 5 ? WEST_HALF + 1 : WEST_HALF;
        if (Math.abs(across - west) <= westHalf) {
            int top = along < -43 ? lake : along < -32 ? lake - 4 : westCrest();
            return new Reach(top, 2);
        }

        int east = bend(20, EAST_SIDE, along, -49, -22) - meander(along, -52, -7);
        int eastHalf = along < -20 && Math.floorMod(along, 10) < 5 ? EAST_HALF + 1 : EAST_HALF;
        if (Math.abs(across - east) <= eastHalf) {
            int top = along < -44 ? lake : along < -27 ? lake - 4 : terraceCrest();
            return new Reach(top, 2);
        }
        return null;
    }

    int wetNeighbor(int across, int along) {
        int top = 0;
        for (int side = -1; side <= 1; side += 2) {
            Reach acrossWater = water(across + side, along);
            Reach alongWater = water(across, along + side);
            if (acrossWater != null) top = Math.max(top, acrossWater.top);
            if (alongWater != null) top = Math.max(top, alongWater.top);
        }
        return top;
    }

    int fallingTop(int across, int along) {
        if (along <= rim(across) || water(across, along) != null) return 0;
        if (along > rim(across) + 11) return 0;
        return wetNeighbor(across, along);
    }

    boolean eastLane(int across) {
        return Math.abs(across - EAST_SIDE) <= EAST_HALF;
    }

    boolean nearOutfall(int across) {
        return nearOutfall(across, 1);
    }

    boolean nearOutfall(int across, int margin) {
        return Math.abs(across - MAIN_SIDE) <= MAIN_HALF + margin || Math.abs(across - WEST_SIDE) <= WEST_HALF + margin
                || Math.abs(across - EAST_SIDE) <= EAST_HALF + margin;
    }

    int rockFace(int across, int y) {
        int shore = rim(across);
        int layer = band(across, y);
        double strata = (roll(Math.floorDiv(across + layer * 3, 9), layer, 7) - 3) * 0.7;
        double buttress = 2.3 * Math.sin(across * 0.31 + y * 0.018) + 1.4 * Math.sin(across * 0.61 - y * 0.075);
        double shelf = Math.clamp((17 - y) * 0.57, 0, 16);
        double beds = 3.4 * TerrainBlend.bedding(seed, across, shore, y);
        int face = (int) Math.round(shore + strata + buttress + shelf + beds);
        if (!nearOutfall(across)) return face;

        // Leave a cavernous recess under the caprock. The lowest water columns still meet the sea.
        double recess = 4.6 * Math.exp(-square((across - MAIN_SIDE) / 13.0))
                * Math.exp(-square((y - 29) / 21.0));
        int lip = shore - (y > 0 && y < mainCrest() - 4 ? (int) Math.round(recess) : 0);
        return Math.min(face, lip);
    }

    int upperGround(int across, int along) {
        double ridge = 14 * Math.exp(-square((across - 58) / 16.0) - square((along + 28) / 37.0));
        double swell = 5 * Math.sin(across * 0.054 + along * 0.046) + 3 * Math.sin(across * 0.11 - along * 0.12);
        double pond = Math.clamp((lakeOutline(across, along) - 1) * 3.2, 0, 5);
        int terrace = nearOutfall(across) && along >= -24 ? 6 : 0;
        return lake + 2 + (int) Math.round(ridge + swell + pond) - terrace;
    }

    int seaRock(int across, int along) {
        int shore = rim(across);
        if (along < shore + 2) return 0;
        double stacks = Math.max(stack(across, along, 43, 40, 7.2, 7.8, 27),
                Math.max(stack(across, along, 62, 49, 6.7, 7.4, 20), stack(across, along, 25, 46, 4.6, 4.2, 11)));
        double talus = Math.max(stack(across, along, -63, 11, 8, 8, 9),
                Math.max(stack(across, along, -22, 15, 8, 8, 9), stack(across, along, 31, 24, 12, 12, 12)));
        return (int) Math.floor(Math.max(stacks, talus));
    }

    int band(int across, int y) {
        int sag = (int) Math.round(Math.sin(across * 0.065) * 3 + Math.sin(across * 0.19) * 1.2);
        return Math.floorDiv(y + sag, 5);
    }

    double strength(int across, int along) {
        return TerrainBlend.rounded(seed, across, along, (HALF_WIDTH - Math.abs(across)) / 26.0,
                (along - REAR) / 22.0);
    }

    boolean islets(int across, int along) {
        return ellipse(across, along, 14, -61, 5.2, 5.8) < 1
                || ellipse(across, along, -13, -51, 4.3, 3.2) < 1;
    }

    int roll(int a, int b, int limit) {
        long hash = seed ^ a * 0x9E3779B97F4A7C15L ^ b * 0xC2B2AE3D27D4EB4FL;
        hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
        return Math.floorMod(hash ^ (hash >>> 27), limit);
    }

    private double lakeOutline(int across, int along) {
        double edge = 0.09 * Math.sin(across * 0.31 + along * 0.17)
                + 0.075 * Math.sin(along * 0.40 - across * 0.15);
        return ellipse(across, along, 1, -50, 33.5, 26.5) + edge;
    }

    private double stack(int across, int along, int x, int z, double rx, double rz, double height) {
        double profile = 1 - ellipse(across, along, x, z, rx, rz);
        double cuts = 0.09 * Math.sin(across * 1.35 + along * 0.62) + 0.08 * Math.sin(along * 1.17);
        return Math.max(0, height * (profile + cuts));
    }

    private static int bend(int from, int to, int along, int start, int end) {
        return (int) Math.round(from + (to - from) * smooth((along - start) / (double) (end - start)));
    }

    private static int meander(int along, int start, int end) {
        double t = Math.clamp((along - start) / (double) (end - start), 0, 1);
        return (int) Math.round(2.7 * Math.sin(t * 4 * Math.PI) * Math.sin(t * Math.PI));
    }

    private static double smooth(double fraction) {
        double t = Math.clamp(fraction, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static double ellipse(int across, int along, int x, int z, double rx, double rz) {
        return square((across - x) / rx) + square((along - z) / rz);
    }

    private static double square(double x) {
        return x * x;
    }
}
