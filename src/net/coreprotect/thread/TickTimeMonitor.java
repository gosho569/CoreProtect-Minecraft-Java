package net.coreprotect.thread;

import net.coreprotect.CoreProtect;
import net.coreprotect.config.ConfigHandler;
import net.coreprotect.paper.PaperAdapter;

public final class TickTimeMonitor {
    private static final int MONITOR_INTERVAL_TICKS = 40;
    private static final double HEALTHY_TICK_MILLIS = 50.0;
    private static final double LAGGING_SAMPLE_MILLIS = 51.0;
    private static final double ESTIMATE_FLOOR_MILLIS = 38.0;
    private static final double ESTIMATE_DECAY_MILLIS = 3.0;
    private static final Object MONITOR_LOCK = new Object();
    private static volatile double estimatedTickTime = -1.0;
    private static volatile long lastSampleTime = -1L;
    private static volatile Object monitorTask;

    private TickTimeMonitor() {
        throw new IllegalStateException("TickTimeMonitor class");
    }

    public static void initialize(CoreProtect plugin) {
        synchronized (MONITOR_LOCK) {
            shutdown();
            if (plugin != null
                && !ConfigHandler.isFolia
                && (PaperAdapter.ADAPTER == null || !(PaperAdapter.ADAPTER.getAverageTickTime(plugin.getServer()) >= 0.0))) {
                monitorTask = Scheduler.scheduleSyncRepeatingTask(plugin, TickTimeMonitor::recordSample, null, 40, 40);
            }
        }
    }

    public static void shutdown() {
        synchronized (MONITOR_LOCK) {
            Object task = monitorTask;
            monitorTask = null;
            if (task != null) {
                Scheduler.cancelTask(task);
            }

            estimatedTickTime = -1.0;
            lastSampleTime = -1L;
        }
    }

    public static double getEstimatedTickTime() {
        return estimatedTickTime;
    }

    private static void recordSample() {
        long now = System.nanoTime();
        if (lastSampleTime > 0L) {
            double sampleMillis = (now - lastSampleTime) / 4.0E7;
            estimatedTickTime = nextEstimate(estimatedTickTime, sampleMillis);
        }

        lastSampleTime = now;
    }

    public static double nextEstimate(double currentEstimate, double sampleMillis) {
        if (sampleMillis > 51.0) {
            return sampleMillis;
        }

        double provenEstimate = currentEstimate > 0.0 ? Math.min(currentEstimate, 50.0) : 50.0;
        return Math.max(38.0, provenEstimate - 3.0);
    }
}
