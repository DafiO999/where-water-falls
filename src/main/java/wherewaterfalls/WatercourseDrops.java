package wherewaterfalls;

import java.util.Arrays;

/**
 * Gathers the small drops of a course into fewer, higher steps with calm water between them. Water that follows
 * gently falling ground loses a block every few blocks and would run down it like a staircase. Which drops go together
 * is weighed over the whole course at once: low steps and steps close to each other count against a grouping, and so
 * does every block the channel is cut deeper for it.
 *
 * <p>The water of a group comes down at its first drop, so it is only ever lowered and always stays in the ground.
 */
final class WatercourseDrops {
    private static final long GATHER_SALT = 0x4761746865724472L;
    /** Path points the drops of one group may lie apart, from the first to the last. */
    private static final int SPAN = 48;
    /** What a step of one block and one of two count against a grouping. */
    private static final double LOWEST = 8;
    private static final double LOW = 2.5;
    /** What two steps count that lie right behind each other. */
    private static final double CLOSE = 14;
    /** What each block cut out of the channel's middle counts. */
    private static final double CUT = 0.05;
    /** The most chance adds to a group, so that no two stretches are divided alike. */
    private static final double CHANCE = 2;
    /** Path points over which the wanted length of the calm water changes. */
    private static final double MOOD = 45;

    private WatercourseDrops() {}

    /**
     * Lowers the water between the drops that go together.
     *
     * @param level the water level at each path point, never rising
     * @param seed  the course's own
     */
    static void gather(int[] level, boolean river, long seed) {
        int[] at = new int[level.length];
        int drops = 0;
        for (int i = 1; i < level.length; i++) if (level[i] < level[i - 1]) at[drops++] = i;
        if (drops < 2) return;
        long own = seed ^ GATHER_SALT;
        double taste = 0.5 + 0.5 * WatercourseBanks.noise(own, 0.5, 0.5);
        // How much deeper than the ground a group may cut, and how much calm water is wanted between two low steps.
        int most = river ? 4 + (int) (3.9 * taste) : 3 + (int) (2.9 * taste);
        double calm = river ? 20 + 14 * taste : 14 + 12 * taste;

        // The least a division of the drops up to b counts, with a..b as its last group, and the group before that.
        double[][] least = new double[drops][most + 1];
        int[][] before = new int[drops][most + 1];
        for (double[] row : least) Arrays.fill(row, Double.MAX_VALUE);
        for (int b = 0; b < drops; b++) {
            int foot = level[at[b]];
            double cut = 0;
            for (int a = b; a >= 0 && b - a <= most; a--) {
                if (a < b) {
                    int depth = level[at[a]] - foot;
                    if (depth > most || at[b] - at[a] > SPAN) break;
                    cut += depth * (at[a + 1] - at[a]);
                }
                int height = level[at[a] - 1] - foot;
                double cost = CUT * cut + (height == 1 ? LOWEST : height == 2 ? LOW : 0)
                        + CHANCE * unit(own, at[a], at[b]);
                if (a == 0) {
                    least[b][b - a] = cost;
                    continue;
                }
                double wanted = calm * (1 + 0.4 * WatercourseBanks.noise(own + 1, at[a] / MOOD, 0));
                for (int c = 0; c <= most && c < a; c++) {
                    if (least[a - 1][c] == Double.MAX_VALUE) continue;
                    int first = a - 1 - c;
                    int upper = level[at[first] - 1] - level[at[a - 1]];
                    // Two high falls may follow each other sooner than two low ones.
                    double needed = wanted / (1 + 0.2 * (Math.min(upper, height) - 1));
                    double tight = Math.max(0, 1 - (at[a] - at[first]) / needed);
                    double total = least[a - 1][c] + cost + CLOSE * tight * tight;
                    if (total < least[b][b - a]) {
                        least[b][b - a] = total;
                        before[b][b - a] = c;
                    }
                }
            }
        }

        int last = drops - 1;
        int size = 0;
        for (int c = 1; c <= most; c++) if (least[last][c] < least[last][size]) size = c;
        while (true) {
            int first = last - size;
            Arrays.fill(level, at[first], at[last], level[at[last]]);
            if (first == 0) return;
            size = before[last][size];
            last = first - 1;
        }
    }

    private static double unit(long seed, int a, int b) {
        return (WatercoursePlanner.mix(seed, a, b) >>> 11) * 0x1.0p-53;
    }
}
