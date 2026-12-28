package wherewaterfalls;

import wherewaterfalls.WatercourseFeature.Column;

/**
 * Shapes the ground beside a watercourse. Water only says how high the ground around it may stand at most and must
 * stand at least, on slopes that are the same for all the ground beside one stretch of it: see
 * {@link WatercourseShape#lie}. Ground between the two keeps the height it has, and what is cut or built up ends on an
 * even slope, so neighbouring columns never differ by more than that slope or the land itself does. Nothing here goes by
 * how high a single column stands, as that would make every column of a bank a little different from the next.
 *
 * <p>None of this holds the water: the columns right beside it are made solid up to its surface before their banks
 * are shaped, and are never cut below it.
 */
final class WatercourseBanks {
    private static final long NICHE_SALT = 0x4E69636865576174L;
    /** Sets the layers of three-dimensional noise apart. */
    private static final long LAYER = 0x9E3779B97F4A7C15L;
    /**
     * How steeply ground rises from water, and comes down from higher water, in blocks up for each one away. Steeper than
     * two blocks neighbouring columns stand three apart, and a slope looks like a row of pillars.
     */
    private static final double SLOPE = 1.95;
    /** How far beside higher water the ground stays level with it. */
    private static final double BRINK = 0.8;
    /** Over how many blocks a slope starts out from level ground. */
    private static final double FOOT = 0.3;
    /** Over the last blocks of a bank its slope closes up to land that is higher still. */
    private static final double CLOSING = 12;
    private static final double CLOSE = 0.06;
    /** How much steeper ground that is built up gets with every block further from the water. */
    private static final double STEEPEN = 0.3;
    /** From which part of the banks' width on they get steeper towards land that stands higher than their slope. */
    private static final double LIFT_FROM = 0.15;
    /** How high above the water ground may stand right at its edge. */
    private static final double LEDGE = 1.5;
    /** The least a face beside the water has to rise for each block away from it to be bare rock. */
    private static final double BARE = 5;

    private WatercourseBanks() {}

    /** The highest block of a bank once it is cut, at most {@code ground}, the highest block there was. */
    static int cut(Column column, int ground) {
        if (column.filled()) return ground;
        if (PunchbowlFalls.wall(column)) return Math.min(ground, (int) Math.floor(column.top()));
        if (CliffRivers.wall(column)) return (int) Math.min(ground, Math.max(column.stand(), column.level()));
        if (ColossalFalls.wall(column)) return ColossalFalls.cut(column, ground);
        if (BasaltFalls.wall(column)) return Math.min(ground, BasaltFalls.height(column));
        if (HorseshoeLakes.island(column)) return Math.min(ground, HorseshoeLakes.top(column));
        if (GreatSources.shore(column)) return LakeShores.cut(column, ground);
        if (SpiralFalls.ground(column)) return Math.min(ground, SpiralFalls.height(column, ground));
        return Math.min(ground, (int) Math.floor(column.top() + 0.5));
    }

    /** The highest block of a bank once low ground is built up to the water, at least {@code ground}. */
    static int raise(Column column, int ground) {
        if (column.filled()) return Math.max(ground, (int) column.stand());
        if (PunchbowlFalls.wall(column)) return Math.max(ground, (int) Math.floor(column.stand()));
        if (CliffRivers.wall(column)) return (int) Math.max(ground, Math.min(column.foot(), column.stand()));
        if (ColossalFalls.wall(column)) return ColossalFalls.raise(column, ground);
        if (BasaltFalls.wall(column)) return Math.max(ground, BasaltFalls.raised(column));
        if (HorseshoeLakes.island(column)) return Math.max(ground, HorseshoeLakes.top(column));
        if (GreatSources.shore(column)) return LakeShores.raise(column, ground);
        if (SpiralFalls.ground(column)) return Math.max(ground, SpiralFalls.height(column, ground));
        return Math.max(ground, (int) Math.floor(column.stand() + 0.5));
    }

    /** How far from the water a cave's mouth is closed to its level. */
    private static final double MOUTH = 12;

    /**
     * How high the ground beside the water is made where a cave opens it, so no hole lies below the water there. The
     * lowest number where nothing has to be closed: the land around is low too, or already high enough here.
     */
    static int closed(java.util.List<WatercourseShape> shapes, WatercourseTerrain terrain, Column column, int x, int z,
                      int ground) {
        int to = (int) Math.floor(Math.min(column.foot(), column.top()));
        if (ground >= to || column.excess() > MOUTH || column.filled() || BasaltFalls.wall(column) || CliffRivers.wall(column) || PunchbowlFalls.wall(column)
                || HorseshoeLakes.island(column) || SpiralFalls.ground(column) || ColossalFalls.wall(column) || GreatSources.owns(column)) return Integer.MIN_VALUE;
        for (WatercourseShape shape : shapes) {
            if (shape.course.cell().key() != column.course() || shape.reworked() || shape.colossal != null) continue;
            return shape.basins(terrain).around(x, z, to) ? to : Integer.MIN_VALUE;
        }
        return Integer.MIN_VALUE;
    }

    /** How much rock at least stays over the arch of a spring's cave. */
    static final int CAVE_COVER = 5;

    /** The highest block over the cave a spring runs out of, once the hill above it is cut like the banks beside it. */
    static int cover(Column column, int ground) {
        return Math.min(ground, (int) Math.floor(Math.max(column.top(), column.foot() + CAVE_COVER) + 0.5));
    }

    /**
     * How far above water the ground may stand.
     *
     * @param away  how far it lies from the water
     * @param reach how far out the banks end; up to there the slope closes up to land that is higher still
     * @param lift  how much higher that land stands
     */
    static double rise(double away, double reach, double lift) {
        return LEDGE + SLOPE * climb(away) + close(away, reach, lift);
    }

    /** How far below water ground that is there already is cut down at most for lower water, so far away. */
    static double fall(double away, double reach) {
        return SLOPE * climb(away - BRINK) + close(away, reach, 0);
    }

    /**
     * How far below water the ground beside it may lie so far away before it is built up. Near the water that is a slope
     * like the others, but it soon gets steep: a brook that comes down a cliff is held in the cliff, not in a hill of earth.
     */
    static double dyke(double away) {
        double off = Math.max(0, away - BRINK);
        return SLOPE * climb(off) + STEEPEN * off * off;
    }

    /** How much further than an even slope the ground has come to the land around it, the more the further out. */
    static double close(double away, double reach, double lift) {
        double last = Math.max(0, away - Math.max(reach - CLOSING, 0.3 * reach));
        double share = Math.clamp((away / reach - LIFT_FROM) / (1 - LIFT_FROM), 0.0, 1.0);
        return CLOSE * last * last + lift * share * share;
    }

    /** How high ground may stand right by the water, whatever other water around allows. */
    static double shore(int water, double excess) {
        return water + LEDGE + SLOPE * excess;
    }

    /** How far a slope of one has come up this far from its foot, which starts out level. */
    private static double climb(double away) {
        return away <= 0 ? 0 : away * away / (away + FOOT);
    }

    /**
     * Whether soil lies on a cut bank here, rather than bare rock: everywhere but in the faces right beside falls.
     *
     * @param height how high the bank stands once it is cut
     */
    static boolean keepsSoil(Column column, int height) {
        if (PunchbowlFalls.wall(column)) return PunchbowlFalls.keepsSoil(column);
        if (BasaltFalls.wall(column)) return BasaltFalls.keepsSoil(column);
        if (HorseshoeLakes.island(column)) return column.sheer() == 0;
        if (ColossalFalls.wall(column)) return !ColossalFalls.bare(column);
        if (GreatSources.shore(column)) return !LakeShores.rock(column);
        return height - column.level() <= Math.max(2, BARE * column.excess());
    }

    /** What {@link Column#ease} is for a bank so far from the water, where the banks reach that far. */
    static double ease(double excess, double reach) {
        return Math.clamp(1 - excess / reach, 0.0, 1.0);
    }

    /** Whether a rock face is hollowed out here. */
    static boolean niche(int x, int y, int z, double excess, long seed) {
        return noise(seed ^ NICHE_SALT, x / 3.4, y / 2.4, z / 3.4) > 0.45 + 0.14 * excess;
    }

    /** Smooth noise from -1 to 1 whose hills and hollows lie about one unit apart. */
    static double noise(long seed, double x, double z) {
        int x0 = (int) Math.floor(x);
        int z0 = (int) Math.floor(z);
        double tx = fade(x - x0);
        double tz = fade(z - z0);
        double northWest = corner(seed, x0, z0);
        double southWest = corner(seed, x0, z0 + 1);
        double north = northWest + (corner(seed, x0 + 1, z0) - northWest) * tx;
        double south = southWest + (corner(seed, x0 + 1, z0 + 1) - southWest) * tx;
        return north + (south - north) * tz;
    }

    /** The same in three dimensions. */
    static double noise(long seed, double x, double y, double z) {
        int y0 = (int) Math.floor(y);
        double low = noise(seed + y0 * LAYER, x, z);
        return low + (noise(seed + (y0 + 1) * LAYER, x, z) - low) * fade(y - y0);
    }

    /** Eases a share from 0 to 1 in and out. */
    static double fade(double t) {
        return t * t * (3 - 2 * t);
    }

    private static double corner(long seed, int x, int z) {
        return (WatercoursePlanner.mix(seed, x, z) >> 11) * 0x1.0p-52;
    }
}
