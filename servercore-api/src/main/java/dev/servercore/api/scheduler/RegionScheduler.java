package dev.servercore.api.scheduler;

import dev.servercore.api.Registration;
import java.time.Duration;

/**
 * Scheduler for platforms with worlds. Get it with {@code ServerCorePaper.scheduler()} on Paper and Folia.
 *
 * <p>Code written against this interface is correct on both: on Folia the task runs on the thread that owns the
 * region, on Paper on the main thread.
 *
 * @param <L> location class of the platform
 * @param <E> entity class of the platform
 */
public interface RegionScheduler<L, E> extends PlatformScheduler {

    /**
     * Runs a task on the thread that owns a location. Use it for blocks and chunks, not for entities, because
     * they can move to another region before the task runs.
     *
     * @param location the location
     * @param task     the task
     * @return cancels the task when closed
     */
    Registration runAtLocation(L location, Runnable task);

    /**
     * Runs a task on the thread that owns a location after a delay.
     *
     * @param location the location
     * @param task     the task
     * @param delay    the delay
     * @return cancels the task when closed
     */
    Registration runAtLocationLater(L location, Runnable task, Duration delay);

    /**
     * Runs a task on the thread that owns an entity. The task follows the entity across regions and worlds.
     *
     * @param entity  the entity
     * @param task    the task
     * @param retired called instead of the task if the entity is removed first, for example because the player
     *                left. It may run on any thread and must not touch the entity.
     * @return cancels the task when closed
     */
    Registration runAtEntity(E entity, Runnable task, Runnable retired);

    /**
     * Runs a task on the thread that owns an entity after a delay.
     *
     * @param entity  the entity
     * @param task    the task
     * @param retired see {@link #runAtEntity}
     * @param delay   the delay
     * @return cancels the task when closed
     */
    Registration runAtEntityLater(E entity, Runnable task, Runnable retired, Duration delay);

    /**
     * Tells whether the current thread may touch the blocks at a location.
     *
     * @param location the location
     * @return true if it may
     */
    boolean ownsLocation(L location);

    /**
     * Tells whether the current thread may touch an entity.
     *
     * @param entity the entity
     * @return true if it may
     */
    boolean ownsEntity(E entity);
}
