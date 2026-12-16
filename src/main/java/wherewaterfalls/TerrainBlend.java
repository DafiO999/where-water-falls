package wherewaterfalls;

/** Eases shaped relief into existing ground without reading neighbouring chunks. */
final class TerrainBlend {
    private TerrainBlend() {}

    /** Distances are expressed in units of each side's transition width. */
    static double rounded(long seed, int side, int row, double across, double along) {
        if (across <= 0 || along <= 0) return 0;
        double corner = Math.hypot(Math.max(0, 1 - across), Math.max(0, 1 - along));
        return falloff(seed, side, row, 1 - corner);
    }

    static double falloff(long seed, int side, int row, double distance) {
        if (distance <= 0) return 0;
        if (distance >= 1) return 1;
        // Broad scallops break up elevation contours without pixel noise at the join.
        double phase = (seed & 1023) * Math.PI / 512;
        double scallops = 0.42 * Math.sin(side * 0.18 + row * 0.11 + phase)
                + 0.22 * Math.sin(side * 0.35 - row * 0.26 - phase);
        double t = distance + scallops * distance * (1 - distance);
        return t * t * (3 - 2 * t);
    }

    static int height(int natural, int shaped, double weight) {
        return natural + (int) Math.round((shaped - natural) * weight);
    }

    /** Broad talus lobes outside a perched pool, reaching the natural slope at their toes. */
    static int shoreApron(long seed, int side, int row, int natural, int crest, double distance, double width, int room) {
        if (crest <= natural || room <= 0) return natural;
        double run = Math.min(width, Math.max(1, distance - 1 + room));
        double t = Math.clamp((distance - 1) / run, 0, 1);
        double strength = falloff(seed, side, row, 1 - t);
        double steps = 2.4 * Math.sin(distance * 0.65 + side * 0.14 + row * 0.08);
        return Math.max(natural, height(natural, crest, strength) + (int) Math.round(steps * 4 * t * (1 - t)));
    }

    static double bedding(long seed, int side, int row, int y) {
        double phase = (seed & 255) * Math.PI / 128;
        double layer = y + 2.7 * Math.sin(side * 0.13 + row * 0.09 + phase);
        return 0.64 * Math.cos(layer * 0.61) + 0.36 * Math.sin(y * 0.21 + side * 0.29 - row * 0.17 + phase);
    }
}
