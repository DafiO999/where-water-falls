package wherewaterfalls;

/** What the shared sources use of Java 21, for the Java 17 runtime of Minecraft 1.20.1. */
public final class LegacyJava {
    private LegacyJava() {}

    public static int clamp(long value, int min, int max) {
        if (min > max) throw new IllegalArgumentException(min + " > " + max);
        return (int) Math.min(max, Math.max(value, min));
    }

    public static long clamp(long value, long min, long max) {
        if (min > max) throw new IllegalArgumentException(min + " > " + max);
        return Math.min(max, Math.max(value, min));
    }

    public static double clamp(double value, double min, double max) {
        if (!(min <= max)) throw new IllegalArgumentException(min + " > " + max);
        return Math.min(max, Math.max(value, min));
    }

    public static float clamp(float value, float min, float max) {
        if (!(min <= max)) throw new IllegalArgumentException(min + " > " + max);
        return Math.min(max, Math.max(value, min));
    }

    public static int ceilDiv(int value, int by) {
        return -Math.floorDiv(-value, by);
    }

    public static <T> java.util.List<T> reversed(java.util.List<T> list) {
        java.util.List<T> turned = new java.util.ArrayList<>(list);
        java.util.Collections.reverse(turned);
        return turned;
    }

    public static void startDaemon(String name, Runnable work) {
        Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        thread.start();
    }
}
