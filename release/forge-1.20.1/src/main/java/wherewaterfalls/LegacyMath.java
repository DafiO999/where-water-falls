package wherewaterfalls;

/** The Math.clamp overloads of Java 21, for the Java 17 runtime of Minecraft 1.20.1. */
final class LegacyMath {
    private LegacyMath() {}

    static int clamp(long value, int min, int max) {
        if (min > max) throw new IllegalArgumentException(min + " > " + max);
        return (int) Math.min(max, Math.max(value, min));
    }

    static long clamp(long value, long min, long max) {
        if (min > max) throw new IllegalArgumentException(min + " > " + max);
        return Math.min(max, Math.max(value, min));
    }

    static double clamp(double value, double min, double max) {
        if (!(min <= max)) throw new IllegalArgumentException(min + " > " + max);
        return Math.min(max, Math.max(value, min));
    }

    static float clamp(float value, float min, float max) {
        if (!(min <= max)) throw new IllegalArgumentException(min + " > " + max);
        return Math.min(max, Math.max(value, min));
    }
}
