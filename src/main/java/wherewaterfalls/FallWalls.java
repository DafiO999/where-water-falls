package wherewaterfalls;

/**
 * The ground on both sides of falls and along the gorges below them. Water only says how high that ground may stand and has to
 * stand, on slopes that are the same all along it, which alone would leave an even wall around every fall. Here those slopes
 * are broken by spurs, gullies and ledges and pass over into the land: the further from the water, the more of a hill stays,
 * and what is built up under higher water runs out into the ground around it.
 *
 * <p>It goes by the land and the place alone, so that courses that meet agree on it. What holds water is never lowered.
 */
final class FallWalls {
    private static final long SALT = 0x57616C6C46616C6CL;
    /** From how high over the water on land stands in a wall, and how much higher it has to be for one broken all over. */
    private static final double LOW = 3;
    private static final double TALL = 8;
    /** Ground further above the land than this can't reach it, whatever is made of it here. */
    private static final double CLEAR = 16;
    /** Over how many blocks a slope passes over into the land at its foot and at its top. */
    private static final double EASE = 6;

    private FallWalls() {}

    /**
     * @param lie    the even slopes
     * @param water  the water beside the ground
     * @param excess how far from it the ground lies
     * @param reach  how far out the banks end
     */
    static WatercourseShape.Lie broken(WatercourseTerrain terrain, WatercourseShape.Lie lie, int water, int x, int z, double excess, double reach) {
        if (excess <= 1) return lie;
        double land = LakeShores.land(terrain, x, z);
        long seed = terrain.seed() ^ SALT;
        double out = Math.clamp(excess / reach, 0.0, 1.0);
        double near = Math.min(1, (excess - 1) / 4);
        double low = lie.low();
        double high = lie.high();
        double tall = WatercourseBanks.fade(Math.clamp((land - water - LOW) / TALL, 0.0, 1.0));
        if (tall > 0 && high < land + CLEAR) {
            double small = noise(seed, x, z, 11);
            double broad = noise(seed + 1, x, z, 23);
            double gully = Math.max(0, 1 - 3.2 * Math.abs(noise(seed + 2, x, z, 24)));
            // The higher a wall, the further its spurs and gullies reach.
            double much = Math.min(1.5, 0.5 + (land - water) / 24);
            double shift = 0.45 * excess * broad + much * (4 * small + 1.4 * noise(seed + 3, x, z, 6) + 8 * (0.3 - gully) * Math.min(1, excess / 8)) * near;
            double over = high - water;
            double cut = water + ledges(seed, x, z, Math.max(0.45 * over, over + 1.6 * shift), laid(seed, x, z) * near, water);
            // Spurs of the hill are left further in than the hollows between them.
            double keep = WatercourseBanks.fade(Math.clamp(1.35 * out - 0.35 + (0.55 * small + 0.55 * broad) * (1 - out), 0.0, 1.0));
            cut += Math.max(0, land + 4 - cut) * keep;
            cut -= eased(cut - land) * near * (1 - keep);
            high += (cut - high) * tall;
        }
        double above = low - land;
        if (above > -EASE) {
            double much = near * (1 - out);
            // Buttresses stand out from ground that is built up, and rubble lies at its foot.
            double spur = Math.min(1, Math.max(0, above) / 5) * 5 * Math.max(0, noise(seed + 4, x, z, 9) + 0.5 * noise(seed + 5, x, z, 21) + 0.1);
            double most = Math.max(low, Math.min(lie.high(), WatercourseBanks.shore(water, excess)));
            low = Math.min(most, low + (spur + eased(above) * (1 + noise(seed + 6, x, z, 13))) * much);
        }
        return new WatercourseShape.Lie(low, Math.max(low, high));
    }

    /**
     * How much further from the water, or nearer to it, the ground of a tall cliff counts, so that the cliff stands out in
     * buttresses and is cut back by ravines.
     *
     * @param away how far it lies from the water at its foot
     * @param tall how high the cliff is
     */
    static double worn(long seed, int x, int z, double away, double tall) {
        double much = Math.clamp(tall / 40, 0.4, 1.4) * Math.clamp((away - 1) / 5, 0.0, 1.0);
        double ravine = Math.max(0, 1 - 3 * Math.abs(noise(seed, x, z, 27)));
        double shift = 5 * noise(seed + 1, x, z, 19) + 2.4 * noise(seed + 2, x, z, 8) + 2 - 10 * ravine * ravine;
        return Math.max(-0.8 * Math.max(0, away - 1), shift * much);
    }

    /** How much a corner between two slopes is filled where one lies so far above the other. */
    private static double eased(double above) {
        double left = Math.max(0, EASE - Math.abs(above));
        return left * left / (4 * EASE);
    }

    /** How much of a wall lies in ledges at a place. */
    private static double laid(long seed, int x, int z) {
        return Math.clamp(0.62 + 0.6 * noise(seed + 1, x, z, 23), 0.0, 0.9);
    }

    /** How many layers of rock lie below a height. They go on past a fall at the height they have, as those of a hill do. */
    private static double layers(long seed, int x, int z, double height) {
        return height / thick(seed, x, z) + 0.9 * noise(seed + 8, x, z, 29);
    }

    private static double thick(long seed, int x, int z) {
        return 6 + 1.8 * noise(seed + 7, x, z, 61);
    }

    /** Lays a slope into ledges: it runs almost level up to the next layer and then rises to its top at once. */
    private static double ledges(long seed, int x, int z, double over, double share, int water) {
        if (share <= 0) return over;
        double up = layers(seed, x, z, water + over);
        double whole = Math.floor(up);
        double step = whole + WatercourseBanks.fade(Math.clamp((up - whole - 0.5) / 0.4, 0.0, 1.0));
        return over + (step - up + START) * thick(seed, x, z) * share;
    }

    /** The height of a slope beside falls once it lies in ledges. */
    static double ledged(long from, int x, int z, double height) {
        long seed = from ^ SALT;
        return ledges(seed, x, z, height, laid(seed, x, z), 0);
    }

    /** How much higher ledges lie than the middle of their layers. */
    private static final double START = 0.3;

    /** Whether bare rock shows where a bank was cut down to a height, as it does on the steep side of a ledge. */
    static boolean bare(long world, WatercourseFeature.Column column, int x, int height, int z) {
        if (column.excess() <= 1 || height - column.level() < 3 || column.sheer() != 0 || GreatSources.owns(column)) return false;
        long seed = world ^ SALT;
        if (laid(seed, x, z) < 0.35) return false;
        double up = layers(seed, x, z, height + 0.5) - START;
        double part = up - Math.floor(up);
        return part > 0.2 && part < 0.85;
    }

    private static double noise(long seed, double x, double z, double wide) {
        return WatercourseBanks.noise(seed, x / wide, z / wide);
    }
}
