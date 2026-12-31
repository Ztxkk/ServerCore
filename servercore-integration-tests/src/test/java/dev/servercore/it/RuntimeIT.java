package dev.servercore.it;

import static dev.servercore.it.Eventually.eventually;
import static dev.servercore.it.Network.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.servercore.api.ApiVersion;
import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCore;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.events.NetworkEvent;
import dev.servercore.api.events.NetworkEventType;
import dev.servercore.api.extensions.ExtensionContext;
import dev.servercore.api.extensions.ExtensionDescriptor;
import dev.servercore.api.extensions.ServerCoreExtension;
import dev.servercore.api.messaging.Delivery;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.api.storage.StorageProvider;
import dev.servercore.api.storage.StorageSettings;
import dev.servercore.common.Settings;
import dev.servercore.core.ServerCoreConfig;
import dev.servercore.core.ServerCoreRuntime;
import dev.servercore.messaging.Ed25519Authenticator;
import dev.servercore.messaging.RedisSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RuntimeIT {

    record Sold(String item) implements NetworkEvent {
    }

    private static final NetworkEventType<Sold> SOLD = new NetworkEventType<>("test.sold", 1, Sold.class, Delivery.DURABLE);
    private static final MessageChannel<String> CHANNEL = MessageChannel.of("test.extension", String.class);

    private final Network network = new Network("postgresql");

    @AfterEach
    void close() {
        network.close();
    }

    /** Records its lifecycle. */
    static class TestExtension implements ServerCoreExtension {

        private final String id;
        private final List<String> dependencies;
        private final List<String> log;

        TestExtension(String id, List<String> log, String... dependencies) {
            this.id = id;
            this.log = log;
            this.dependencies = List.of(dependencies);
        }

        @Override
        public ExtensionDescriptor descriptor() {
            return new ExtensionDescriptor(id, "1.0", ApiVersion.CURRENT, dependencies);
        }

        @Override
        public void onEnable(ExtensionContext context) throws Exception {
            log.add("enable " + id);
            context.own(() -> log.add("cleanup " + id));
        }

        @Override
        public void onDisable() {
            log.add("disable " + id);
        }
    }

    /** Is packed into a jar by a test, and loaded from it by its public constructor. */
    public static final class JarExtension implements ServerCoreExtension {

        @Override
        public ExtensionDescriptor descriptor() {
            return new ExtensionDescriptor("from-jar", "1.0", ApiVersion.CURRENT, List.of());
        }

        @Override
        public List<StorageProvider> onLoad() {
            return List.of();
        }

        @Override
        public void onEnable(ExtensionContext context) throws IOException {
            Files.writeString(context.dataDirectory().resolve("enabled"), context.api().servers().self().id());
            context.logger().log(System.Logger.Level.INFO, "Hello from {0}", "a jar");
        }
    }

    @Test
    void eventsReachAllServersEvenThoseThatWereDown() {
        ServerCoreRuntime a = network.startReady("a", PlatformType.PAPER);
        ServerCoreRuntime b = network.startReady("b", PlatformType.PAPER);
        List<String> received = new CopyOnWriteArrayList<>();
        for (ServerCoreRuntime server : List.of(a, b)) {
            await(server.events().register(SOLD).ready());
            server.events().subscribe(Sold.class, (event, context) -> received.add(server.config().serverId() + ":"
                    + event.item() + ":" + context.source() + ":" + context.remote() + ":" + context.eventId()));
        }
        await(a.events().broadcast(new Sold("warm-up")));
        eventually("both servers get the event", () -> received.stream().anyMatch(entry -> entry.startsWith("a:warm-up:a:false"))
                && received.stream().anyMatch(entry -> entry.startsWith("b:warm-up:a:true")));
        assertEquals(1, received.stream().map(entry -> entry.substring(entry.lastIndexOf(':'))).distinct().count());

        b.close();
        await(a.events().broadcast(new Sold("sword")));
        ServerCoreRuntime restarted = network.startReady("b", PlatformType.PAPER);
        AtomicInteger attempts = new AtomicInteger();
        restarted.events().subscribe(Sold.class, (event, context) -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("expected in this test");
            }
            received.add("restarted:" + event.item());
        });
        restarted.events().register(SOLD);
        eventually("the missed event arrives after a retry", () -> received.contains("restarted:sword"));
        assertEquals(2, attempts.get());
    }

    @Test
    void extensionsStartAndStopInTheOrderOfTheirDependencies() {
        ServerCoreRuntime a = network.startReady("a", PlatformType.PAPER);
        List<String> log = new CopyOnWriteArrayList<>();
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(ServerCoreException.class,
                () -> a.extensions().register(new TestExtension("child", log, "base"))).code());
        var base = a.extensions().register(new TestExtension("base", log));
        a.extensions().register(new TestExtension("child", log, "base"));
        assertEquals(ErrorCode.CONFLICT, assertThrows(ServerCoreException.class,
                () -> a.extensions().register(new TestExtension("base", log))).code());
        base.close();
        assertEquals(List.of("enable base", "enable child", "disable child", "cleanup child", "disable base", "cleanup base"), log);
        assertEquals(List.of(), a.extensions().enabled());
    }

    @Test
    void everythingAnExtensionRegistersEndsWithIt() {
        ServerCoreRuntime a = network.startReady("a", PlatformType.PAPER);
        List<String> received = new CopyOnWriteArrayList<>();
        ServerCoreExtension extension = new TestExtension("listener", received) {
            @Override
            public void onEnable(ExtensionContext context) {
                context.messaging().register(CHANNEL);
                await(context.messaging().subscribe(CHANNEL, dev.servercore.api.messaging.SubscribeOptions.DEFAULT
                        .withReceiveOwn(true), message -> received.add(message.payload())).ready());
                context.events().register(SOLD);
            }
        };
        var registration = a.extensions().register(extension);
        await(a.messaging().publish("test.extension", "one"));
        eventually("the extension gets the message", () -> received.equals(List.of("one")));
        registration.close();
        // Redis learns about it a moment later, but the handler is not called again.
        eventually("Redis has no subscriber left", () -> await(a.messaging().publish(CHANNEL, "two")).receivers() == 0);
        assertFalse(received.contains("two"));
        assertThrows(ServerCoreException.class, () -> await(a.messaging().publish("test.extension", "three")));
        assertThrows(ServerCoreException.class, () -> await(a.events().broadcast(new Sold("x"))));

        received.clear();
        ServerCoreExtension broken = new TestExtension("broken", received) {
            @Override
            public void onEnable(ExtensionContext context) throws Exception {
                super.onEnable(context);
                throw new IOException("expected in this test");
            }
        };
        assertEquals(ErrorCode.INTERNAL, assertThrows(ServerCoreException.class, () -> a.extensions().register(broken)).code());
        assertEquals(List.of("enable broken", "cleanup broken"), received);
    }

    private ServerCoreRuntime startWithKeys(String id, Map<String, String> trustedKeys) {
        Properties properties = new Properties();
        properties.setProperty("server.id", id);
        properties.setProperty("security.mode", "ed25519");
        trustedKeys.forEach((server, key) -> properties.setProperty("security.trusted-keys." + server, key));
        var authenticator = ServerCoreConfig.parse(new Settings(properties, Map.of()), network.directory(id)).authenticator();
        return network.start(id, PlatformType.PAPER, authenticator);
    }

    @Test
    void serversWithTheirOwnKeysOnlyListenToTrustedServers() {
        Map<String, String> keys = new HashMap<>();
        for (String id : List.of("a", "b", "stranger")) {
            keys.put(id, Ed25519Authenticator.encodePublicKey(
                    Ed25519Authenticator.loadOrCreate(network.directory(id).resolve("identity.key")).getPublic()));
        }
        ServerCoreRuntime a = startWithKeys("a", Map.of("b", keys.get("b")));
        ServerCoreRuntime b = startWithKeys("b", Map.of("a", keys.get("a")));
        // Trusts the others, but they do not trust it.
        ServerCoreRuntime stranger = startWithKeys("stranger", keys);
        List<String> received = new CopyOnWriteArrayList<>();
        await(a.messaging().subscribe(CHANNEL, message -> received.add(message.source() + " " + message.payload())).ready());
        await(stranger.messaging().publish(CHANNEL, "one"));
        await(b.messaging().publish(CHANNEL, "two"));
        eventually("the message of the trusted server arrives", () -> received.contains("b two"));
        assertEquals(List.of("b two"), received);
        eventually("a sees b", () -> a.servers().getServer("b").isPresent());
        assertTrue(a.servers().getServer("stranger").isEmpty());
        eventually("the stranger sees everybody", () -> stranger.servers().getServers().size() == 3);
    }

    @Test
    void extensionsAreLoadedFromJars() throws IOException {
        Path folder = Files.createDirectories(network.directory("a").resolve("extensions"));
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(folder.resolve("test.jar")))) {
            jar.putNextEntry(new JarEntry("META-INF/services/" + ServerCoreExtension.class.getName()));
            jar.write((JarExtension.class.getName() + "\nno.such.Extension\n").getBytes());
        }
        Files.writeString(folder.resolve("broken.jar"), "not a jar");
        ServerCoreRuntime a = network.startReady("a", PlatformType.PAPER);
        assertEquals(List.of("from-jar"), a.extensions().enabled().stream().map(ExtensionDescriptor::id).toList());
        assertEquals("a", Files.readString(folder.resolve("from-jar/enabled")));
    }

    @Test
    void failedStartsReportTheReasonAndLeaveNothingBehind() {
        RedisSettings redis = Backends.redisSettings(network.name);
        StorageSettings storage = Backends.storageSettings("postgresql", network.name + "_");
        ServerCoreException noRedis = assertThrows(ServerCoreException.class, () -> network.start("a", PlatformType.PAPER,
                new RedisSettings("127.0.0.1", 1, null, null, false, 0, network.name, 2, Duration.ofMillis(200)), storage));
        assertEquals(ErrorCode.UNAVAILABLE, noRedis.code());
        ServerCoreException wrongPassword = assertThrows(ServerCoreException.class, () -> network.start("a", PlatformType.PAPER,
                new RedisSettings(redis.host(), redis.port(), redis.username(), "wrong", false, 0, network.name, 2,
                        Duration.ofSeconds(1)), storage));
        assertEquals(ErrorCode.UNAUTHORIZED, wrongPassword.code());
        ServerCoreException wrongType = assertThrows(ServerCoreException.class, () -> network.start("a", PlatformType.PAPER, redis,
                new StorageSettings("oracle", "x", 0, "x", "x", "x", false, 1, Duration.ofSeconds(1), "x_")));
        assertEquals(ErrorCode.INVALID, wrongType.code());
        assertTrue(wrongType.getMessage().contains("mariadb"));
        assertThrows(ServerCoreException.class, ServerCore::api);

        ServerCoreRuntime works = network.startReady("a", PlatformType.PAPER);
        works.close();
        works.close();
        assertFalse(await(works.health()).healthy());
    }
}
