package dev.servercore.it;

import static dev.servercore.it.Eventually.eventually;
import static dev.servercore.it.Network.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.api.servers.ServerInfo;
import dev.servercore.api.servers.ServerStatus;
import dev.servercore.api.servers.ServerStatusChangedEvent;
import dev.servercore.core.ServerCoreRuntime;
import dev.servercore.messaging.Envelope;
import dev.servercore.messaging.HmacAuthenticator;
import dev.servercore.messaging.RedisSettings;
import dev.servercore.servers.RegistrySettings;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RegistryIT {

    private final Network network = new Network("mariadb");

    @AfterEach
    void close() {
        network.close();
    }

    private static ServerStatus status(ServerCoreRuntime observer, String id) {
        return observer.servers().getServer(id).map(ServerInfo::status).orElse(null);
    }

    /** Records the changes of one server as "before>after". */
    private static List<String> recordChanges(ServerCoreRuntime observer, String id) {
        List<String> changes = new CopyOnWriteArrayList<>();
        observer.events().subscribe(ServerStatusChangedEvent.class, (event, context) -> {
            if (event.server().id().equals(id)) {
                changes.add(event.previous().map(Enum::name).orElse("-") + ">" + event.server().status());
            }
        });
        return changes;
    }

    @Test
    void serversDiscoverEachOtherAndSayGoodbye() {
        ServerCoreRuntime a = network.startReady("a", PlatformType.PAPER);
        List<String> changes = recordChanges(a, "b");
        ServerCoreRuntime b = network.start("b", PlatformType.FOLIA);
        eventually("b is starting", () -> status(a, "b") == ServerStatus.STARTING);
        b.servers().setMetadata("region", "eu");
        await(b.ready());
        eventually("b is online", () -> status(a, "b") == ServerStatus.ONLINE);

        ServerInfo info = a.servers().getServer("b").orElseThrow();
        assertEquals("Name of b", info.name());
        assertEquals(PlatformType.FOLIA, info.platform());
        assertEquals("eu", info.metadata().get("region"));
        assertEquals(3, info.playerCount());
        assertEquals(100, info.maxPlayers());
        assertEquals(19.5, info.metrics().get("tps"));
        assertTrue(info.metrics().get("memory.used") > 0);
        assertEquals("127.0.0.1:25565", info.address().orElseThrow());
        assertEquals(List.of("a", "b"), a.servers().getOnlineServers().stream().map(ServerInfo::id).toList());
        assertEquals("b", a.servers().findLeastLoaded(server -> !server.id().equals("a")).orElseThrow().id());

        b.close();
        assertEquals(ServerStatus.OFFLINE, await(a.servers().refresh()).stream().filter(s -> s.id().equals("b"))
                .findFirst().orElseThrow().status());
        network.startReady("b", PlatformType.FOLIA);
        eventually("b is back", () -> status(a, "b") == ServerStatus.ONLINE);
        // Short states can fall between two refreshes, but the reported changes always connect.
        eventually("the last change is reported", () -> changes.getLast().endsWith(">ONLINE") && changes.size() >= 4);
        assertEquals("->STARTING", changes.getFirst());
        for (int i = 1; i < changes.size(); i++) {
            assertEquals(changes.get(i - 1).split(">")[1], changes.get(i).split(">")[0], () -> changes.toString());
        }
        assertTrue(changes.stream().anyMatch(change -> change.endsWith(">OFFLINE")));
        assertFalse(changes.stream().anyMatch(change -> change.contains("UNAVAILABLE")));
    }

    @Test
    void anIdBelongsToOneRunningServer() {
        ServerCoreRuntime first = network.startReady("a", PlatformType.PAPER);
        ServerCoreException refused = assertThrows(ServerCoreException.class, () -> network.start("a", PlatformType.PAPER));
        assertEquals(ErrorCode.CONFLICT, refused.code());
        assertEquals(ServerStatus.ONLINE, status(first, "a"));
        first.close();
        network.startReady("a", PlatformType.PAPER);
    }

    @Test
    void silentServersBecomeUnavailableAndRecover() throws Exception {
        ServerCoreRuntime a = network.startReady("a", PlatformType.PAPER);
        RedisSettings direct = Backends.redisSettings(network.name);
        try (TcpProxy proxy = new TcpProxy(direct.host(), direct.port())) {
            RedisSettings proxied = new RedisSettings("127.0.0.1", proxy.port(), direct.username(), direct.password(), false,
                    direct.database(), direct.network(), 4, Duration.ofSeconds(1));
            ServerCoreRuntime b = network.start("b", PlatformType.PAPER, proxied,
                    Backends.storageSettings("mariadb", network.name + "_"));
            await(b.ready());
            eventually("b is online", () -> status(a, "b") == ServerStatus.ONLINE);
            proxy.setDown(true);
            eventually("b is unavailable", () -> status(a, "b") == ServerStatus.UNAVAILABLE);
            assertEquals(0, a.servers().getServer("b").orElseThrow().playerCount());
            // The view of the isolated server stays usable.
            assertEquals(ServerStatus.ONLINE, status(b, "a"));
            assertFalse(await(b.health()).healthy());
            assertTrue(await(b.health()).components().get("database").healthy());
            proxy.setDown(false);
            eventually("b recovers", () -> status(a, "b") == ServerStatus.ONLINE);
            eventually("b is healthy", () -> await(b.health()).healthy());
            b.close();
        }
    }

    @Test
    void anOutageOfRedisDoesNotMakeEverybodyUnavailable() throws Exception {
        RedisSettings direct = Backends.redisSettings(network.name);
        try (TcpProxy proxy = new TcpProxy(direct.host(), direct.port())) {
            RedisSettings proxied = new RedisSettings("127.0.0.1", proxy.port(), direct.username(), direct.password(), false,
                    direct.database(), direct.network(), 4, Duration.ofSeconds(1));
            var storage = Backends.storageSettings("mariadb", network.name + "_");
            ServerCoreRuntime a = network.start("a", PlatformType.PAPER, proxied, storage);
            ServerCoreRuntime b = network.start("b", PlatformType.PAPER, proxied, storage);
            await(a.ready());
            await(b.ready());
            eventually("both are online", () -> status(a, "b") == ServerStatus.ONLINE && status(b, "a") == ServerStatus.ONLINE);
            List<String> atA = recordChanges(a, "b");
            List<String> atB = recordChanges(b, "a");
            proxy.setDown(true);
            Thread.sleep(1500); // Longer than unavailable-after.
            proxy.setDown(false);
            eventually("both are connected again", () -> await(a.health()).healthy() && await(b.health()).healthy());
            Thread.sleep(1200);
            // The listeners may still have been told about the start.
            atA.remove("STARTING>ONLINE");
            atB.remove("STARTING>ONLINE");
            assertEquals(List.of(), atA);
            assertEquals(List.of(), atB);
            network.close();
        }
    }

    @Test
    void maintenanceIsNetworkWideAndSurvivesRestarts() {
        ServerCoreRuntime a = network.startReady("a", PlatformType.VELOCITY);
        ServerCoreRuntime b = network.startReady("b", PlatformType.PAPER);
        await(a.servers().setMaintenance("b", true));
        eventually("b knows", () -> b.servers().self().status() == ServerStatus.MAINTENANCE);
        assertEquals(ServerStatus.MAINTENANCE, status(a, "b"));
        assertTrue(a.servers().findLeastLoaded(server -> true).isEmpty());
        b.close();
        ServerCoreRuntime restarted = network.startReady("b", PlatformType.PAPER);
        assertEquals(ServerStatus.MAINTENANCE, restarted.servers().self().status());
        await(restarted.servers().setMaintenance("b", false));
        eventually("b is open again", () -> status(a, "b") == ServerStatus.ONLINE);
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(ServerCoreException.class,
                () -> await(a.servers().setMaintenance("nobody", true))).code());
    }

    @Test
    void forgedEntriesAreIgnoredAndOldOnesForgotten() {
        network.registry = new RegistrySettings(Duration.ofMillis(200), Duration.ofMillis(400), Duration.ofSeconds(4));
        ServerCoreRuntime a = network.startReady("a", PlatformType.PAPER);
        var redis = a.redis();
        byte[] servers = redis.key("registry", "servers").getBytes();
        byte[] beats = redis.key("registry", "heartbeats").getBytes();
        byte[] payload = "{}".getBytes();
        var secret = new HmacAuthenticator(Network.SECRET, null);
        var wrong = new HmacAuthenticator("wrong-secret-wrong-secret-wrong-secret", null);
        redis.commands().hset(servers, "forged".getBytes(), Envelope.create("servercore.registry", 1, "forged", "", payload).seal(wrong));
        redis.commands().hset(servers, "renamed".getBytes(), Envelope.create("servercore.registry", 1, "a", "", payload).seal(secret));
        redis.commands().hset(servers, "garbage".getBytes(), "x".getBytes());
        long now = System.currentTimeMillis();
        for (String id : List.of("forged", "renamed", "garbage")) {
            redis.commands().hset(beats, id.getBytes(), String.valueOf(now).getBytes());
        }
        assertEquals(List.of("a"), await(a.servers().refresh()).stream().map(ServerInfo::id).toList());

        ServerCoreRuntime b = network.startReady("b", PlatformType.PAPER);
        b.close();
        assertEquals(ServerStatus.OFFLINE, await(a.servers().refresh()).stream().filter(s -> s.id().equals("b")).findFirst()
                .orElseThrow().status());
        eventually("b is forgotten", () -> a.servers().getServer("b").isEmpty());
        assertEquals(1, redis.commands().hlen(servers));
    }
}
