package dev.servercore.it;

import dev.servercore.api.scheduler.PlatformScheduler;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.api.storage.StorageSettings;
import dev.servercore.common.Futures;
import dev.servercore.core.ServerCoreConfig;
import dev.servercore.core.ServerCoreRuntime;
import dev.servercore.messaging.HmacAuthenticator;
import dev.servercore.messaging.MessageAuthenticator;
import dev.servercore.messaging.MessagingSettings;
import dev.servercore.messaging.RedisSettings;
import dev.servercore.platform.PlatformAdapter;
import dev.servercore.platform.WorkerScheduler;
import dev.servercore.servers.RegistrySettings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Several complete ServerCore instances in one process, isolated from the other tests. */
final class Network implements AutoCloseable {

    static final String SECRET = "integration-test-secret-0123456789";
    static final RegistrySettings FAST =
            new RegistrySettings(Duration.ofMillis(200), Duration.ofMillis(1000), Duration.ofDays(1));

    final String name = Backends.uniqueName();
    private final String storageType;
    private final Path directory;
    private final List<ServerCoreRuntime> running = new ArrayList<>();
    RegistrySettings registry = FAST;

    Network(String storageType) {
        this.storageType = storageType;
        try {
            this.directory = Files.createTempDirectory("servercore-it");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    Path directory(String serverId) {
        return directory.resolve(serverId);
    }

    ServerCoreRuntime start(String id, PlatformType type) {
        return start(id, type, Backends.redisSettings(name), Backends.storageSettings(storageType, name + "_"));
    }

    ServerCoreRuntime start(String id, PlatformType type, MessageAuthenticator authenticator) {
        return start(id, type, Backends.redisSettings(name), Backends.storageSettings(storageType, name + "_"), authenticator);
    }

    ServerCoreRuntime start(String id, PlatformType type, RedisSettings redis, StorageSettings storage) {
        return start(id, type, redis, storage, new HmacAuthenticator(SECRET, null));
    }

    private ServerCoreRuntime start(String id, PlatformType type, RedisSettings redis, StorageSettings storage,
            MessageAuthenticator authenticator) {
        ServerCoreConfig config = new ServerCoreConfig(id, "Name of " + id, Optional.of("127.0.0.1:25565"), redis, storage,
                authenticator, registry, MessagingSettings.DEFAULT, Duration.ofSeconds(2));
        ServerCoreRuntime runtime = ServerCoreRuntime.startIsolated(config, new TestPlatform(type), directory(id));
        running.add(runtime);
        return runtime;
    }

    ServerCoreRuntime startReady(String id, PlatformType type) {
        ServerCoreRuntime runtime = start(id, type);
        await(runtime.ready());
        return runtime;
    }

    static <T> T await(CompletableFuture<T> future) {
        return Futures.await(future, Duration.ofSeconds(15));
    }

    @Override
    public void close() {
        try (var closers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            running.forEach(runtime -> closers.execute(runtime::close));
        }
    }

    private static final class TestPlatform implements PlatformAdapter {

        private final PlatformType type;
        private final WorkerScheduler scheduler = new WorkerScheduler();

        TestPlatform(PlatformType type) {
            this.type = type;
        }

        @Override
        public PlatformType type() {
            return type;
        }

        @Override
        public PlatformScheduler scheduler() {
            return scheduler;
        }

        @Override
        public int playerCount() {
            return 3;
        }

        @Override
        public int maxPlayers() {
            return 100;
        }

        @Override
        public Map<String, Double> metrics() {
            return Map.of("tps", 19.5);
        }

        @Override
        public void close() {
            scheduler.close();
        }
    }
}
