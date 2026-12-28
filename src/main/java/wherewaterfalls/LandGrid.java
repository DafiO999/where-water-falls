package wherewaterfalls;

/** The land read every few blocks, with smooth ground between the readings. */
record LandGrid(WatercourseTerrain terrain, int step) implements TieredFalls.Ground {
    @Override
    public double height(double x, double z) {
        return height(terrain, step, x, z);
    }

    /** The surface of the water at the reading nearest a place, or the lowest number where it is dry. */
    @Override
    public int water(double x, double z) {
        int x0 = (int) Math.round(x / step) * step;
        int z0 = (int) Math.round(z / step) * step;
        return terrain.water(x0, z0) ? terrain.surface(x0, z0) : Integer.MIN_VALUE;
    }

    /** Whether the reading nearest a place is in water. */
    boolean wet(double x, double z) {
        return terrain.water((int) Math.round(x / step) * step, (int) Math.round(z / step) * step);
    }

    static double height(WatercourseTerrain terrain, int step, double x, double z) {
        int x0 = Math.floorDiv((int) Math.floor(x), step) * step;
        int z0 = Math.floorDiv((int) Math.floor(z), step) * step;
        double tx = (x - x0) / step;
        double tz = (z - z0) / step;
        double north = terrain.floor(x0, z0) * (1 - tx) + terrain.floor(x0 + step, z0) * tx;
        double south = terrain.floor(x0, z0 + step) * (1 - tx) + terrain.floor(x0 + step, z0 + step) * tx;
        return north + (south - north) * tz;
    }
}
