package dev.servercore.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.servercore.api.HealthReport;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.api.servers.ServerInfo;
import dev.servercore.api.servers.ServerStatus;
import dev.servercore.common.Settings;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AdminUnitTest {

    private final AtomicLong clock = new AtomicLong(Long.MAX_VALUE - 5); // Overflows soon, like nanoTime may.

    @Test
    void passwordsAreHashedWithASaltAndCompared() {
        String hash = Passwords.hash("correct horse battery");
        assertNotEquals(hash, Passwords.hash("correct horse battery"));
        assertTrue(Passwords.isValidHash(hash));
        assertTrue(Passwords.matches("correct horse battery", hash));
        assertFalse(Passwords.matches("correct horse batterx", hash));
        assertFalse(Passwords.matches("correct horse battery", null));
        assertFalse(Passwords.matches("x".repeat(2000), hash));
        for (String broken : List.of("", "plain", "md5:600000:a:b", "pbkdf2-sha256:1:" + hash.split(":", 3)[2],
                "pbkdf2-sha256:x:y:z", "pbkdf2-sha256:600000:%%%:%%%")) {
            assertFalse(Passwords.isValidHash(broken), broken);
        }
    }

    @Test
    void sessionsExpire() {
        Sessions sessions = new Sessions(Duration.ofMinutes(5), clock::get);
        String token = sessions.create("alice", Role.OPERATOR);
        clock.addAndGet(Duration.ofMinutes(4).toNanos());
        assertEquals("alice", sessions.find(token).orElseThrow().user());
        assertTrue(sessions.find("something").isEmpty());
        clock.addAndGet(Duration.ofMinutes(1).toNanos());
        assertTrue(sessions.find(token).isEmpty());
        String second = sessions.create("bob", Role.VIEWER);
        sessions.end(second);
        assertTrue(sessions.find(second).isEmpty());
    }

    @Test
    void loginAttemptsAreLimitedPerAddress() throws UnknownHostException {
        LoginLimiter limiter = new LoginLimiter(clock::get);
        InetAddress a = InetAddress.getByName("2001:db8:1:2::1");
        InetAddress neighbour = InetAddress.getByName("2001:db8:1:2:ffff::9");
        InetAddress other = InetAddress.getByName("192.0.2.7");
        for (int i = 0; i < LoginLimiter.MAX_ATTEMPTS; i++) {
            assertTrue(limiter.tryAttempt(i % 2 == 0 ? a : neighbour).isZero());
        }
        assertFalse(limiter.tryAttempt(a).isZero());
        assertTrue(limiter.tryAttempt(other).isZero());
        clock.addAndGet(LoginLimiter.WINDOW.toNanos());
        assertTrue(limiter.tryAttempt(a).isZero());
        for (int i = 0; i < 3 * LoginLimiter.MAX_ATTEMPTS; i++) {
            assertTrue(limiter.tryAttempt(other).isZero());
            limiter.succeeded(other);
        }
    }

    private static AdminConfig config(String... pairs) {
        Properties properties = new Properties();
        for (int i = 0; i < pairs.length; i += 2) {
            properties.setProperty(pairs[i], pairs[i + 1]);
        }
        return AdminConfig.parse(new Settings(properties, Map.of()));
    }

    @Test
    void configurationIsValidated() {
        String hash = Passwords.hash("a long password");
        AdminConfig config = config("admin.users.alice", "operator:" + hash, "admin.metrics-token", "t".repeat(32));
        assertEquals(new AdminConfig.User(Role.OPERATOR, hash), config.users().get("alice"));
        assertTrue(config.secureCookies());
        assertFalse(config.toString().contains("ttt"));
        assertFalse(config.users().toString().contains(hash));
        assertThrows(ServerCoreException.class, () -> config("admin.users.alice", "admin:" + hash));
        assertThrows(ServerCoreException.class, () -> config("admin.users.alice", "operator:password"));
        assertThrows(ServerCoreException.class, () -> config("admin.users.al ice", "operator:" + hash));
        assertThrows(ServerCoreException.class, () -> config("admin.metrics-token", "short"));
        // Nobody can store data of other people without saying who does it.
        assertThrows(ServerCoreException.class, () -> config("admin.hosted-networks", "1"));
        assertThrows(ServerCoreException.class, () -> config("admin.hosted-networks", "1", "admin.operator", "Jane Doe", "admin.contact", "none"));
        assertEquals(1, config("admin.hosted-networks", "1", "admin.operator", "Jane Doe", "admin.contact", "jane@example.com").hostedNetworks());
    }

    @Test
    void metricsAreWrittenForPrometheus() {
        Instant now = Instant.now();
        ServerInfo online = new ServerInfo("lobby-1", "The \"best\"\nlobby", PlatformType.PAPER, ServerStatus.ONLINE, false, 3, 100,
                Optional.empty(), now, now, Map.of(), Map.of("tps", 19.5, "messaging.published", 7.0));
        ServerInfo offline = new ServerInfo("game-1", "game-1", PlatformType.FOLIA, ServerStatus.OFFLINE, true, 0, 50,
                Optional.empty(), now, now, Map.of(), Map.of("tps", 12.0));
        String text = Prometheus.write(List.of(online, offline), new HealthReport(Map.of(
                "redis", new HealthReport.Component(true, Duration.ofMillis(2), "OK"))));
        assertTrue(text.contains("# TYPE servercore_server_players gauge\nservercore_server_players{server=\"lobby-1\"} 3.0\n"), text);
        assertTrue(text.contains("name=\"The \\\"best\\\"\\nlobby\",platform=\"PAPER\""), text);
        assertTrue(text.contains("# TYPE servercore_messaging_published counter\n"), text);
        assertTrue(text.contains("servercore_server_up{server=\"game-1\"} 0.0\n"), text);
        assertFalse(text.contains("12.0"), text);
        assertTrue(text.contains("servercore_component_latency_seconds{component=\"redis\"} 0.002\n"), text);
    }
}
