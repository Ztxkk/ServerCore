package dev.servercore.core;

import com.sun.management.OperatingSystemMXBean;
import java.lang.management.ManagementFactory;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Measurements of the Java process. */
final class JvmMetrics {

    private static final OperatingSystemMXBean SYSTEM = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);

    private static final long SAMPLE_NANOS = TimeUnit.SECONDS.toNanos(1);

    private static long sampledAt = System.nanoTime();
    private static long sampledCpuTime = SYSTEM.getProcessCpuTime();
    /** Negative until the first sample is complete. */
    private static double cpuLoad = -1;

    private JvmMetrics() {
    }

    static void addTo(Map<String, Double> metrics) {
        Runtime runtime = Runtime.getRuntime();
        metrics.put("memory.used", (double) (runtime.totalMemory() - runtime.freeMemory()));
        metrics.put("memory.max", (double) runtime.maxMemory());
        double cpu = cpuLoad();
        if (cpu >= 0) {
            metrics.put("cpu.load", cpu);
        }
    }

    /**
     * Share of all processors that this process has used since the last sample. The ready-made
     * {@code getProcessCpuLoad()} blocks for about 20 ms on Windows, which would delay every heartbeat.
     */
    private static synchronized double cpuLoad() {
        long now = System.nanoTime();
        long elapsed = now - sampledAt;
        long used = SYSTEM.getProcessCpuTime();
        if (elapsed >= SAMPLE_NANOS && used >= 0) {
            cpuLoad = Math.clamp((double) (used - sampledCpuTime) / elapsed / SYSTEM.getAvailableProcessors(), 0, 1);
            sampledAt = now;
            sampledCpuTime = used;
        }
        return cpuLoad;
    }
}
