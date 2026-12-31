package dev.servercore.core;

import dev.servercore.api.ApiVersion;
import dev.servercore.api.ErrorCode;
import dev.servercore.api.HealthReport;
import dev.servercore.api.ServerCore;
import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.events.Events;
import dev.servercore.api.extensions.Extensions;
import dev.servercore.api.messaging.Messaging;
import dev.servercore.api.scheduler.PlatformScheduler;
import dev.servercore.api.servers.ServerStatus;
import dev.servercore.api.servers.Servers;
import dev.servercore.api.storage.Storage;
import dev.servercore.api.storage.StorageProvider;
import dev.servercore.common.Futures;
import dev.servercore.events.EventBus;
import dev.servercore.messaging.RedisConnection;
import dev.servercore.messaging.RedisMessaging;
import dev.servercore.platform.PlatformAdapter;
import dev.servercore.players.JdbcPlayerRepository;
import dev.servercore.players.PlayerService;
import dev.servercore.servers.ServerIdentity;
import dev.servercore.servers.ServerLoad;
import dev.servercore.servers.ServerRegistry;
import dev.servercore.storage.JdbcStorage;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A running ServerCore instance. The platform plugins create it when they are enabled, report the end of the server
 * start with {@link #ready} and close it when they are disabled.
 */
public final class ServerCoreRuntime implements ServerCoreApi, AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerCoreRuntime.class);
    private static final Duration HEALTH_TIMEOUT = Duration.ofSeconds(5);

    private final ServerCoreConfig config;
    private final PlatformAdapter platform;
    private final ExtensionManager extensions;
    private final JdbcStorage storage;
    private final RedisConnection redis;
    private final RedisMessaging messaging;
    private final EventBus events;
    private final ServerRegistry servers;
    private final PlayerService players;
    private final DashboardLink dashboard;
    /** Everything that has to be closed, last opened first. */
    private final Deque<AutoCloseable> resources = new ArrayDeque<>();
    private boolean closed;

    private ServerCoreRuntime(ServerCoreConfig config, PlatformAdapter platform, Path directory, boolean install) {
        this.config = config;
        this.platform = platform;
        resources.push(platform);
        try {
            extensions = new ExtensionManager(this, directory);
            List<StorageProvider> providers = new ArrayList<>(JdbcStorage.builtInProviders());
            providers.addAll(extensions.loadJars());

            storage = opened(retry("the database", () -> JdbcStorage.open(providers, config.storage())));
            JdbcPlayerRepository repository = new JdbcPlayerRepository(storage, config.storage().tablePrefix());
            Futures.await(repository.migrate(), Duration.ofMinutes(5));

            redis = opened(new RedisConnection(config.redis()));
            retry("Redis", () -> Futures.await(redis.ping(), HEALTH_TIMEOUT));
            messaging = opened(new RedisMessaging(config.serverId(), redis, config.authenticator(), config.messaging()));
            events = opened(new EventBus(config.serverId(), messaging));
            servers = opened(new ServerRegistry(
                    new ServerIdentity(config.serverId(), config.serverName(), platform.type(), config.serverAddress()),
                    config.registry(), redis, config.authenticator(), messaging, events, this::load));
            players = opened(new PlayerService(config.serverId(), platform.type().isProxy(), repository, redis,
                    config.authenticator(), events));
            servers.start();
            if (install) {
                opened(ServerCore.install(this));
            }
            opened(extensions);
            extensions.enableLoaded();
            dashboard = opened(new DashboardLink(this, config.redis().network(), directory));
            dashboard.start();
        } catch (Throwable e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            closeResources();
            throw e instanceof ServerCoreException known ? known
                    : new ServerCoreException(ErrorCode.INTERNAL, "ServerCore failed to start", e);
        }
        LOGGER.info("ServerCore is running as '{}' ({}) in network '{}' with {} known servers", config.serverId(),
                platform.type(), config.redis().network(), servers.getServers().size());
    }

    /**
     * Connects to the backends and starts all services. Blocks until everything works.
     *
     * @param directory folder for the identity key and the extensions
     * @throws ServerCoreException if the configuration is wrong or a backend cannot be reached in time
     */
    public static ServerCoreRuntime start(ServerCoreConfig config, PlatformAdapter platform, Path directory) {
        return new ServerCoreRuntime(config, platform, directory, true);
    }

    /** Like {@link #start}, but not available through {@link ServerCore}. Several instances can share a process. */
    public static ServerCoreRuntime startIsolated(ServerCoreConfig config, PlatformAdapter platform, Path directory) {
        return new ServerCoreRuntime(config, platform, directory, false);
    }

    private <C extends AutoCloseable> C opened(C resource) {
        resources.push(resource);
        return resource;
    }

    /** Repeats an action while the backend cannot be reached, so that all services may start at the same time. */
    private <T> T retry(String backend, Supplier<T> action) throws InterruptedException {
        long deadline = System.nanoTime() + config.startupTimeout().toNanos();
        while (true) {
            try {
                return action.get();
            } catch (ServerCoreException e) {
                boolean retryable = e.code() == ErrorCode.UNAVAILABLE || e.code() == ErrorCode.TIMEOUT;
                if (!retryable || System.nanoTime() - deadline > 0) {
                    throw e;
                }
                LOGGER.warn("Waiting for {}: {}", backend, e.getMessage());
                Thread.sleep(1000);
            }
        }
    }

    private ServerLoad load() {
        Map<String, Double> metrics = new HashMap<>(platform.metrics());
        JvmMetrics.addTo(metrics);
        metrics.putAll(messaging.stats().snapshot());
        return new ServerLoad(platform.playerCount(), platform.maxPlayers(), metrics);
    }

    /** Announces that players can join. */
    public CompletableFuture<Void> ready() {
        return servers.setState(ServerStatus.ONLINE);
    }

    public ServerCoreConfig config() {
        return config;
    }

    @Override
    public ApiVersion version() {
        return ApiVersion.CURRENT;
    }

    /** Returns the service with the methods that platform adapters need. */
    @Override
    public PlayerService players() {
        return players;
    }

    @Override
    public Servers servers() {
        return servers;
    }

    @Override
    public Messaging messaging() {
        return messaging;
    }

    @Override
    public Events events() {
        return events;
    }

    @Override
    public Storage storage() {
        return storage;
    }

    @Override
    public Extensions extensions() {
        return extensions;
    }

    @Override
    public PlatformScheduler scheduler() {
        return platform.scheduler();
    }

    /** Returns the connection to a dashboard that somebody else hosts. */
    public DashboardLink dashboard() {
        return dashboard;
    }

    /** Returns the Redis connection for modules that read internal data, such as the administration service. */
    public RedisConnection redis() {
        return redis;
    }

    @Override
    public CompletableFuture<HealthReport> health() {
        var redisHealth = check(redis.ping());
        var databaseHealth = check(storage.ping());
        return redisHealth.thenCombine(databaseHealth, (redisState, databaseState) -> new HealthReport(Map.of(
                "redis", redisState,
                "database", databaseState,
                "registry", new HealthReport.Component(servers.isConnected(), Duration.ZERO,
                        servers.isConnected() ? "Heartbeats are accepted" : "The last heartbeat failed"))));
    }

    private static CompletableFuture<HealthReport.Component> check(CompletableFuture<Duration> ping) {
        return ping.orTimeout(HEALTH_TIMEOUT.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)
                .handle((latency, failure) -> {
                    if (failure == null) {
                        return new HealthReport.Component(true, latency, "OK");
                    }
                    Throwable cause = Futures.unwrap(failure);
                    return new HealthReport.Component(false, Duration.ZERO,
                            cause instanceof ServerCoreException known ? known.getMessage() : "No answer in time");
                });
    }

    /** Not a monitor: until Java 24 a virtual thread that waits inside of one blocks its carrier thread. */
    private final ReentrantLock closing = new ReentrantLock();

    /** Leaves the network and closes all connections. Blocks for a few seconds at most. */
    @Override
    public void close() {
        closing.lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            try {
                Futures.await(servers.setState(ServerStatus.STOPPING), Duration.ofSeconds(2));
            } catch (ServerCoreException e) {
                LOGGER.warn("The network was not told that this server is stopping: {}", e.getMessage());
            }
            closeResources();
            LOGGER.info("ServerCore has stopped");
        } finally {
            closing.unlock();
        }
    }

    private void closeResources() {
        while (!resources.isEmpty()) {
            try {
                resources.pop().close();
            } catch (Exception e) {
                LOGGER.error("Error during shutdown", e);
            }
        }
    }
}
