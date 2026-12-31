package dev.servercore.platform;

import dev.servercore.api.scheduler.PlatformScheduler;
import dev.servercore.api.servers.PlatformType;
import java.util.Map;

/** Platform of a process without a Minecraft server. */
public final class StandalonePlatform implements PlatformAdapter {

    private final WorkerScheduler scheduler = new WorkerScheduler();

    @Override
    public PlatformType type() {
        return PlatformType.STANDALONE;
    }

    @Override
    public PlatformScheduler scheduler() {
        return scheduler;
    }

    @Override
    public int playerCount() {
        return 0;
    }

    @Override
    public int maxPlayers() {
        return 0;
    }

    @Override
    public Map<String, Double> metrics() {
        return Map.of();
    }

    @Override
    public void close() {
        scheduler.close();
    }
}
