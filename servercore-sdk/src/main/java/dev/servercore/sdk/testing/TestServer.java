package dev.servercore.sdk.testing;

import dev.servercore.api.ApiVersion;
import dev.servercore.api.ErrorCode;
import dev.servercore.api.HealthReport;
import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.events.Events;
import dev.servercore.api.extensions.Extensions;
import dev.servercore.api.messaging.Messaging;
import dev.servercore.api.players.Players;
import dev.servercore.api.scheduler.PlatformScheduler;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.api.servers.ServerInfo;
import dev.servercore.api.servers.ServerStatus;
import dev.servercore.api.servers.Servers;
import dev.servercore.api.storage.Storage;
import dev.servercore.events.EventBus;
import dev.servercore.platform.WorkerScheduler;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** One in-memory server. */
final class TestServer implements ServerCoreApi, Servers, AutoCloseable {

    private final TestNetwork network;
    private final String id;
    private final TestMessaging messaging;
    private final EventBus events;
    private final TestPlayers players;
    private final WorkerScheduler scheduler = new WorkerScheduler();

    TestServer(TestNetwork network, String id, PlatformType platform) {
        this.network = network;
        this.id = id;
        this.messaging = new TestMessaging(network, id);
        this.events = new EventBus(id, messaging);
        this.players = new TestPlayers(network.players, events);
        network.messaging.add(messaging);
        Instant now = Instant.now();
        network.servers.put(id, new ServerInfo(id, id, platform, ServerStatus.ONLINE, false, 0, 100, Optional.empty(), now, now,
                Map.of(), Map.of()));
    }

    private static UnsupportedOperationException unsupported(String service) {
        return new UnsupportedOperationException("The in-memory ServerCore has no " + service + ". Use an integration test.");
    }

    @Override
    public ApiVersion version() {
        return ApiVersion.CURRENT;
    }

    @Override
    public Players players() {
        return players;
    }

    @Override
    public Servers servers() {
        return this;
    }

    @Override
    public Messaging messaging() {
        return messaging;
    }

    @Override
    public Events events() {
        return events;
    }

    /** Not available, because an emulated database would hide the differences between real ones. */
    @Override
    public Storage storage() {
        throw unsupported("storage");
    }

    @Override
    public Extensions extensions() {
        throw unsupported("extensions");
    }

    @Override
    public PlatformScheduler scheduler() {
        return scheduler;
    }

    @Override
    public CompletableFuture<HealthReport> health() {
        return CompletableFuture.completedFuture(new HealthReport(Map.of()));
    }

    // ---- servers

    @Override
    public ServerInfo self() {
        return network.servers.get(id);
    }

    @Override
    public List<ServerInfo> getServers() {
        return List.copyOf(network.servers.values());
    }

    private static ServerInfo change(ServerInfo old, boolean maintenance, Map<String, String> metadata) {
        return new ServerInfo(old.id(), old.name(), old.platform(), maintenance ? ServerStatus.MAINTENANCE : ServerStatus.ONLINE,
                maintenance, old.playerCount(), old.maxPlayers(), old.address(), old.startedAt(), Instant.now(), metadata,
                old.metrics());
    }

    @Override
    public CompletableFuture<Void> setMaintenance(String serverId, boolean enabled) {
        ServerInfo changed = network.servers.computeIfPresent(serverId, (key, old) -> change(old, enabled, old.metadata()));
        return changed != null ? CompletableFuture.completedFuture(null) : CompletableFuture.failedFuture(
                new ServerCoreException(ErrorCode.NOT_FOUND, "Server '" + serverId + "' is not known"));
    }

    @Override
    public void setMetadata(String key, String value) {
        network.servers.computeIfPresent(id, (ignored, old) -> {
            Map<String, String> metadata = new HashMap<>(old.metadata());
            if (value == null) {
                metadata.remove(key);
            } else {
                metadata.put(key, value);
            }
            return change(old, old.maintenance(), metadata);
        });
    }

    @Override
    public CompletableFuture<Collection<ServerInfo>> refresh() {
        return CompletableFuture.completedFuture(getServers());
    }

    @Override
    public void close() {
        network.servers.remove(id);
        network.messaging.remove(messaging);
        events.close();
        messaging.close();
        scheduler.close();
    }
}
