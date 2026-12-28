package wherewaterfalls;

import java.util.function.IntPredicate;

/** How far the columns of a drawn lake lie from its shores and lips. */
final class Distances {
    private Distances() {}

    /**
     * How far each column of an area lies from the nearest one that is meant, but no further than {@code far}. Columns are
     * numbered along z first, with {@code deep} of them in each row.
     */
    static float[] to(int wide, int deep, int far, IntPredicate meant) {
        // The squares of the distances along each row of z.
        int[] along = new int[wide * deep];
        for (int x = 0; x < wide; x++) {
            int last = far;
            for (int c = x * deep; c < (x + 1) * deep; c++) along[c] = last = meant.test(c) ? 0 : Math.min(far, last + 1);
            last = far;
            for (int c = (x + 1) * deep - 1; c >= x * deep; c--) {
                last = Math.min(along[c], last + 1);
                along[c] = last * last;
            }
        }
        // And from those the least over all rows, where only the parabolas that are lowest somewhere count.
        float[] distances = new float[along.length];
        int[] row = new int[wide];
        int[] from = new int[wide];
        for (int z = 0; z < deep; z++) {
            int count = 0;
            for (int x = 0; x < wide; x++) {
                int square = along[x * deep + z];
                if (square == far * far) continue;
                int start = 0;
                while (count > 0) {
                    int other = row[count - 1];
                    // The first row from which this one is no further than the other.
                    start = Math.ceilDiv(square + x * x - along[other * deep + z] - other * other, 2 * (x - other));
                    if (start > from[count - 1]) break;
                    count--;
                    start = 0;
                }
                if (start >= wide) continue;
                row[count] = x;
                from[count++] = Math.max(0, start);
            }
            int k = 0;
            for (int x = 0; x < wide; x++) {
                while (k + 1 < count && from[k + 1] <= x) k++;
                int square = far * far;
                if (count > 0) square = Math.min(square, along[row[k] * deep + z] + (x - row[k]) * (x - row[k]));
                distances[x * deep + z] = (float) Math.sqrt(square);
            }
        }
        return distances;
    }
}
