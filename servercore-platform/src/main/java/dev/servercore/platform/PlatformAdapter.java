package dev.servercore.platform;

import dev.servercore.api.scheduler.PlatformScheduler;
import dev.servercore.api.servers.PlatformType;
import java.util.Map;

/**
 * What the core needs to know from a platform. Measurements are read by the heartbeat thread, so they must come
 * from thread-safe sources or from values that the platform thread has stored before.
 */
public interface PlatformAdapter extends AutoCloseable {

    PlatformType type();

    PlatformScheduler scheduler();

    int playerCount();

    /** Returns the capacity, 0 for unlimited. */
    int maxPlayers();

    /** Returns platform measurements such as {@code tps}. */
    Map<String, Double> metrics();

    /** Stops the scheduler. */
    @Override
    void close();
}
