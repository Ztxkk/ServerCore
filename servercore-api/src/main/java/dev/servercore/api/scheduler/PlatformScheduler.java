package dev.servercore.api.scheduler;

import dev.servercore.api.Registration;
import java.time.Duration;

/**
 * Runs tasks on threads of the platform.
 *
 * <p>"Global" means the thread that owns global server state: the main thread on Paper, the global region on
 * Folia. On Folia the global region owns <em>no</em> players, entities or blocks; use {@link RegionScheduler} for
 * those. Velocity has no such thread, so global tasks run like asynchronous ones.
 *
 * <p>Closing the returned registration cancels a task that is not running yet.
 */
public interface PlatformScheduler {

    /**
     * Runs a task on a worker thread.
     *
     * @param task the task; it may block
     * @return cancels the task when closed
     */
    Registration runAsync(Runnable task);

    /**
     * Runs a task on a worker thread after a delay.
     *
     * @param task  the task
     * @param delay the delay
     * @return cancels the task when closed
     */
    Registration runAsyncLater(Runnable task, Duration delay);

    /**
     * Runs a task on a worker thread again and again.
     *
     * @param task   the task
     * @param delay  delay before the first run
     * @param period time between the starts of two runs
     * @return cancels the task when closed
     */
    Registration runAsyncRepeating(Runnable task, Duration delay, Duration period);

    /**
     * Runs a task on the global thread in the next tick.
     *
     * @param task the task; it must not block
     * @return cancels the task when closed
     */
    Registration runGlobal(Runnable task);

    /**
     * Runs a task on the global thread after a delay. The delay is rounded to ticks of 50 ms, at least one.
     *
     * @param task  the task
     * @param delay the delay
     * @return cancels the task when closed
     */
    Registration runGlobalLater(Runnable task, Duration delay);

    /**
     * Runs a task on the global thread again and again.
     *
     * @param task   the task
     * @param delay  delay before the first run
     * @param period time between two runs
     * @return cancels the task when closed
     */
    Registration runGlobalRepeating(Runnable task, Duration delay, Duration period);
}
