package dev.servercore.platformtest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.api.servers.ServerInfo;
import dev.servercore.api.servers.ServerStatus;
import dev.servercore.api.servers.ServerStatusChangedEvent;
import dev.servercore.common.Futures;
import dev.servercore.common.Settings;
import dev.servercore.core.ServerCoreConfig;
import dev.servercore.core.ServerCoreRuntime;
import dev.servercore.platform.StandalonePlatform;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Starts each server jar in {@code SERVERCORE_TEST_SERVER_JARS} with ServerCore and the test plugin. The test plugin
 * runs its checks inside the server, writes the results to a file and stops the server.
 */
class PlatformIT {

    private static final Duration LIMIT = Duration.ofSeconds(100);
    private static final String SECRET = "platform-test-secret-0123456789abcdef";

    /** What the announcer example understands. */
    private record Announcement(String author, String text) {
    }

    private static final MessageChannel<Announcement> ANNOUNCEMENT =
            MessageChannel.of("network.announcement", Announcement.class).durable();

    static Stream<String> servers() throws IOException {
        String folder = System.getenv("SERVERCORE_TEST_SERVER_JARS");
        assertNotNull(folder, "SERVERCORE_TEST_SERVER_JARS must name a folder with paper, folia and velocity jars");
        List<String> jars = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(Path.of(folder), "{paper,folia,velocity}-*.jar")) {
            files.forEach(file -> jars.add(file.getFileName().toString()));
        }
        assertFalse(jars.isEmpty(), "No server jars in " + folder);
        return jars.stream().sorted();
    }

    private static Map<String, String> backends(String network, String database) {
        URI redis = URI.create("x://" + System.getenv("SERVERCORE_TEST_REDIS"));
        URI storage = URI.create("x://" + System.getenv("SERVERCORE_TEST_" + database.toUpperCase(Locale.ROOT)));
        Map<String, String> values = new HashMap<>();
        values.put("network.name", network);
        values.put("security.secret", SECRET);
        values.put("redis.host", redis.getHost());
        values.put("redis.port", String.valueOf(redis.getPort()));
        values.put("redis.password", redis.getUserInfo().split(":", 2)[1]);
        values.put("storage.type", database);
        values.put("storage.host", storage.getHost());
        values.put("storage.port", String.valueOf(storage.getPort()));
        values.put("storage.database", storage.getPath().substring(1));
        values.put("storage.username", storage.getUserInfo().split(":", 2)[0]);
        values.put("storage.password", storage.getUserInfo().split(":", 2)[1]);
        values.put("storage.table-prefix", network + "_");
        return values;
    }

    private static void write(Path file, Map<String, String> values) throws IOException {
        Properties properties = new Properties();
        properties.putAll(values);
        Files.createDirectories(file.getParent());
        try (var writer = Files.newBufferedWriter(file)) {
            properties.store(writer, null);
        }
    }

    @ParameterizedTest
    @MethodSource("servers")
    void checksPassInside(String jar) throws Exception {
        PlatformType platform = PlatformType.valueOf(jar.substring(0, jar.indexOf('-')).toUpperCase(Locale.ROOT));
        boolean proxy = platform == PlatformType.VELOCITY;
        // Newer versions run with PostgreSQL, older ones with MariaDB, so that both shaded drivers are covered.
        String database = jar.contains("1.21") || jar.contains("-3.") ? "mariadb" : "postgresql";
        String network = "p" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, String> config = backends(network, database);
        config.put("server.id", "under-test");

        Path directory = Path.of(System.getProperty("servercore.workdir"), jar.replace(".jar", ""));
        Path plugins = Files.createDirectories(directory.resolve("plugins"));
        Path results = directory.resolve("results.txt");
        Path log = directory.resolve("console.log");
        Files.deleteIfExists(results);
        Files.copy(Path.of(System.getProperty("servercore.jar." + (proxy ? "velocity" : "paper"))), plugins.resolve("ServerCore.jar"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.copy(Path.of(System.getProperty("servercore.jar.test")), plugins.resolve("ServerCoreTest.jar"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        // The examples must work as they are described.
        Path data = plugins.resolve(proxy ? "servercore" : "ServerCore");
        Files.copy(Path.of(System.getProperty("servercore.jar.announcer")),
                Files.createDirectories(data.resolve("extensions")).resolve("example-announcer.jar"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        if (!proxy) {
            Files.copy(Path.of(System.getProperty("servercore.jar.coins")), plugins.resolve("example-coins.jar"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        write(data.resolve(ServerCoreConfig.FILE_NAME), config);
        int port;
        try (var socket = new java.net.ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        write(directory.resolve("server.properties"), Map.of("server-port", String.valueOf(port), "server-ip", "127.0.0.1",
                "level-type", "minecraft:flat", "generate-structures", "false", "online-mode", "false",
                "view-distance", "3", "simulation-distance", "3", "spawn-protection", "0", "max-players", "42"));

        // Watches the server under test from outside, and is what a proxy has to discover.
        Map<String, String> observerConfig = new HashMap<>(config);
        observerConfig.put("server.id", "observer");
        observerConfig.put("server.address", "127.0.0.1:25599");
        Properties observerProperties = new Properties();
        observerProperties.putAll(observerConfig);
        try (ServerCoreRuntime observer = ServerCoreRuntime.startIsolated(
                ServerCoreConfig.parse(new Settings(observerProperties, Map.of()), directory),
                new PaperLikePlatform(), Files.createDirectories(directory.resolve("observer")))) {
            observer.events().subscribe(ServerStatusChangedEvent.class, (event, context) -> {
                if (event.server().id().equals("under-test") && event.server().status() == ServerStatus.ONLINE) {
                    observer.messaging().publish(ANNOUNCEMENT, new Announcement("observer", "hello from outside"));
                }
            });
            List<String> command = new ArrayList<>(List.of(ProcessHandle.current().info().command().orElse("java"), "-Xmx1500m",
                    "-Dservercore.test.results=" + results, "-Dservercore.test.platform=" + platform,
                    "-Dservercore.test.discovered=observer", "-Dterminal.jline=false", "-Dterminal.ansi=false"));
            if (!proxy) {
                assertEquals("true", System.getenv("SERVERCORE_ACCEPT_MINECRAFT_EULA"),
                        "Set SERVERCORE_ACCEPT_MINECRAFT_EULA=true if you accept https://aka.ms/MinecraftEULA");
                command.add("-Dcom.mojang.eula.agree=true");
            }
            command.addAll(List.of("-jar", new File(System.getenv("SERVERCORE_TEST_SERVER_JARS"), jar).getAbsolutePath()));
            if (!proxy) {
                command.add("--nogui");
            } else {
                command.addAll(List.of("--port", String.valueOf(port)));
            }
            Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true)
                    .redirectOutput(log.toFile()).start();
            try {
                assertTrue(process.waitFor(LIMIT.toSeconds(), TimeUnit.SECONDS), "The server did not stop, see " + log);
            } finally {
                process.destroyForcibly();
            }
            assertTrue(Files.exists(results), "The checks did not finish, see " + log);
            List<String> lines = Files.readAllLines(results);
            System.out.println(jar + " with " + database + ": " + lines.size() + " checks");
            assertEquals(List.of(), lines.stream().filter(line -> !line.startsWith("PASS ")).toList());
            assertEquals(proxy ? 9 : 19, lines.size(), "Checks are missing: " + lines);

            String console = Files.readString(log);
            assertTrue(console.contains("[observer] observer: hello from outside"), "The announcer example is silent, see " + log);
            assertTrue(proxy || console.contains("Enabling ExampleCoins"), "The coins example is missing, see " + log);
            assertFalse(console.contains("Error occurred while enabling"), "A plugin failed, see " + log);

            ServerInfo last = Futures.await(observer.servers().refresh(), Duration.ofSeconds(5)).stream()
                    .filter(server -> server.id().equals("under-test")).findFirst().orElseThrow();
            assertEquals(ServerStatus.OFFLINE, last.status(), "The server did not say goodbye, see " + log);
            assertEquals(platform, last.platform());
            assertTrue(proxy || last.maxPlayers() == 42, "capacity " + last.maxPlayers());
        }
    }

    /** The observer has to look like a server that players can join. */
    private static final class PaperLikePlatform implements dev.servercore.platform.PlatformAdapter {

        private final StandalonePlatform delegate = new StandalonePlatform();

        @Override
        public PlatformType type() {
            return PlatformType.PAPER;
        }

        @Override
        public dev.servercore.api.scheduler.PlatformScheduler scheduler() {
            return delegate.scheduler();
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
            delegate.close();
        }
    }
}
