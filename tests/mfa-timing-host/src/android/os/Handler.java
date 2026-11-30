package android.os;

import java.util.Comparator;
import java.util.PriorityQueue;

public final class Handler {
    private static final PriorityQueue<Scheduled> QUEUE = new PriorityQueue<>(
            Comparator.comparingLong(Scheduled::elapsedRealtime));

    public Handler(Looper looper) {}

    public boolean postDelayed(Runnable task, long milliseconds) {
        QUEUE.add(new Scheduled(SystemClock.elapsedRealtime() + milliseconds, task));
        return true;
    }

    public void removeCallbacks(Runnable task) {
        QUEUE.removeIf(entry -> entry.task() == task);
    }

    public static void runDue() {
        while (!QUEUE.isEmpty() && QUEUE.peek().elapsedRealtime() <= SystemClock.elapsedRealtime()) {
            QUEUE.remove().task().run();
        }
    }

    private record Scheduled(long elapsedRealtime, Runnable task) {}
}
