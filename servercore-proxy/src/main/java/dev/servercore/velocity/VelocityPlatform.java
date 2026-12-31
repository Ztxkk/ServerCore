package dev.servercore.velocity;

import com.velocitypowered.api.proxy.ProxyServer;
import dev.servercore.api.scheduler.PlatformScheduler;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.platform.PlatformAdapter;
import dev.servercore.platform.WorkerScheduler;
import java.util.Map;

/** Velocity adapter. Velocity has no main thread, and its player count is safe to read from any thread. */
final class VelocityPlatform implements PlatformAdapter {

    private final ProxyServer proxy;
    private final WorkerScheduler scheduler = new WorkerScheduler();

    VelocityPlatform(ProxyServer proxy) {
        this.proxy = proxy;
    }

    @Override
    public PlatformType type() {
        return PlatformType.VELOCITY;
    }

    @Override
    public PlatformScheduler scheduler() {
        return scheduler;
    }

    @Override
    public int playerCount() {
        return proxy.getPlayerCount();
    }

    @Override
    public int maxPlayers() {
        return proxy.getConfiguration().getShowMaxPlayers();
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
