package android.os;

public final class SystemClock {
    private static volatile long milliseconds = 1;

    private SystemClock() {}

    public static long elapsedRealtime() {
        return milliseconds;
    }

    public static void advance(long duration) {
        milliseconds += duration;
    }

    public static void moveTo(long elapsedRealtime) {
        if (elapsedRealtime < milliseconds) throw new IllegalArgumentException("Test clock cannot go back");
        milliseconds = elapsedRealtime;
    }
}
