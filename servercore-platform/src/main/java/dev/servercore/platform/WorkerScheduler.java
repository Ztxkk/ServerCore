package dev.servercore.platform;

import dev.servercore.api.Registration;
import dev.servercore.api.scheduler.PlatformScheduler;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Asynchronous tasks on virtual threads. Global tasks run the same way, which is right for platforms without a
 * main thread. Platforms with one override the global methods.
 */
public class WorkerScheduler implements PlatformScheduler, AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(WorkerScheduler.class);

    /** Only starts tasks, so one thread is enough. */
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("servercore-timer").factory());
    private final ExecutorService workers = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("servercore-async-", 0).factory());

    @Override
    public Registration runAsync(Runnable task) {
        AtomicBoolean cancelled = new AtomicBoolean();
        workers.execute(() -> runUnlessCancelled(task, cancelled));
        return () -> cancelled.set(true);
    }

    @Override
    public Registration runAsyncLater(Runnable task, Duration delay) {
        AtomicBoolean cancelled = new AtomicBoolean();
        Future<?> start = timer.schedule(() -> startWorker(() -> runUnlessCancelled(task, cancelled)), delay.toMillis(),
                TimeUnit.MILLISECONDS);
        return () -> {
            cancelled.set(true);
            start.cancel(false);
        };
    }

    /** A run that takes longer than the period makes the next one start late or not at all, but never twice at once. */
    @Override
    public Registration runAsyncRepeating(Runnable task, Duration delay, Duration period) {
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicBoolean running = new AtomicBoolean();
        Future<?> starts = timer.scheduleAtFixedRate(() -> {
            if (running.compareAndSet(false, true)) {
                startWorker(() -> {
                    try {
                        runUnlessCancelled(task, cancelled);
                    } finally {
                        running.set(false);
                    }
                });
            }
        }, delay.toMillis(), Math.max(1, period.toMillis()), TimeUnit.MILLISECONDS);
        return () -> {
            cancelled.set(true);
            starts.cancel(false);
        };
    }

    private void startWorker(Runnable work) {
        try {
            workers.execute(work);
        } catch (RejectedExecutionException e) {
            LOGGER.debug("Skipped a task, the scheduler is closed");
        }
    }

    private static void runUnlessCancelled(Runnable task, AtomicBoolean cancelled) {
        if (!cancelled.get()) {
            guarded(task).run();
        }
    }

    /** Wraps a task so that a failure is logged instead of ending a repetition or a platform thread. */
    protected static Runnable guarded(Runnable task) {
        return () -> {
            try {
                task.run();
                // codeforge:ignore CF-R0302 -- a broken plugin must not end its repetition or a platform thread, the failure is logged
            } catch (Throwable e) {
                LOGGER.error("A scheduled task failed", e);
            }
        };
    }

    @Override
    public Registration runGlobal(Runnable task) {
        return runAsync(task);
    }

    @Override
    public Registration runGlobalLater(Runnable task, Duration delay) {
        return runAsyncLater(task, delay);
    }

    @Override
    public Registration runGlobalRepeating(Runnable task, Duration delay, Duration period) {
        return runAsyncRepeating(task, delay, period);
    }

    /** Cancels waiting tasks and gives running ones a moment to finish. */
    @Override
    public void close() {
        timer.shutdownNow();
        workers.shutdown();
        try {
            if (!workers.awaitTermination(5, TimeUnit.SECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException e) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
