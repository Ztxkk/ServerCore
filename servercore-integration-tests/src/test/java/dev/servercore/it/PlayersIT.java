package dev.servercore.it;

import static dev.servercore.it.Eventually.eventually;
import static dev.servercore.it.Network.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.players.PlayerDataEntry;
import dev.servercore.api.players.PlayerDataKey;
import dev.servercore.api.players.PlayerDataProvider;
import dev.servercore.api.players.PlayerHistoryEntry;
import dev.servercore.api.players.PlayerSessionEvent;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.core.ServerCoreRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlayersIT {

    record Settings(String language, List<String> muted) {
    }

    private static final PlayerDataKey<Integer> COINS = PlayerDataKey.metadata("economy", "coins", Integer.class);
    private static final PlayerDataKey<Settings> SETTINGS = PlayerDataKey.preference("chat", "settings", Settings.class);

    private final UUID player = UUID.randomUUID();
    private Network network;

    @AfterEach
    void close() {
        network.close();
    }

    private static ErrorCode codeOf(CompletableFuture<?> future) {
        return assertThrows(ServerCoreException.class, () -> await(future)).code();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void sessionsProfilesAndHistory(String type) {
        network = new Network(type);
        ServerCoreRuntime proxy = network.startReady("proxy", PlatformType.VELOCITY);
        ServerCoreRuntime lobby = network.startReady("lobby", PlatformType.PAPER);
        List<String> seen = new CopyOnWriteArrayList<>();
        lobby.events().subscribe(PlayerSessionEvent.class, (event, context) -> {
            if (event.session().uuid().equals(player)) {
                seen.add(event.change() + " " + event.previousServer().orElse("-") + ">" + event.session().server().orElse("-"));
            }
        });

        assertTrue(await(lobby.players().getPlayer(player)).isEmpty());
        proxy.players().connected(player, "Steve");
        proxy.players().switchedServer(player, "lobby");
        await(proxy.players().switchedServer(player, "survival"));
        var session = await(lobby.players().getSession(player)).orElseThrow();
        assertEquals("proxy", session.proxy().orElseThrow());
        assertEquals("survival", session.server().orElseThrow());
        assertEquals("survival", await(lobby.players().getPlayer(player)).orElseThrow().lastServer().orElseThrow());
        assertTrue(lobby.redis().commands().pttl(lobby.redis().key("session", player.toString())) > 0,
                "a crash of the proxy leaves no ghost");

        await(proxy.players().disconnected(player));
        assertTrue(await(lobby.players().getSession(player)).isEmpty());
        eventually("the events arrive in order", () -> seen.equals(List.of("CONNECTED ->-",
                "SWITCHED_SERVER ->lobby", "SWITCHED_SERVER lobby>survival", "DISCONNECTED ->survival")));

        await(proxy.players().connected(player, "Steve_2"));
        assertEquals(player, await(lobby.players().findByName("STEVE_2")).orElseThrow().uuid());
        assertTrue(await(lobby.players().findByName("Steve")).isEmpty());
        List<PlayerHistoryEntry> history = await(lobby.players().getHistory(player, 10));
        assertEquals(List.of("Steve_2", "Steve"), history.stream().map(PlayerHistoryEntry::name).toList());
        assertTrue(history.get(0).endedAt().isEmpty());
        assertTrue(history.get(1).endedAt().isPresent());
        assertEquals("survival", history.get(1).lastServer().orElseThrow());
        assertEquals(ErrorCode.INVALID, codeOf(lobby.players().getHistory(player, 0)));

        proxy.close();
        assertTrue(await(lobby.players().getSession(player)).isEmpty(), "a clean shutdown ends all sessions");
        assertTrue(await(lobby.players().getHistory(player, 1)).getFirst().endedAt().isPresent());
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void aNewerSessionWinsAndTheOldOwnerCannotTouchIt(String type) {
        network = new Network(type);
        ServerCoreRuntime first = network.startReady("proxy-1", PlatformType.VELOCITY);
        ServerCoreRuntime second = network.startReady("proxy-2", PlatformType.VELOCITY);
        await(first.players().connected(player, "Steve"));
        await(second.players().connected(player, "Steve"));
        await(first.players().switchedServer(player, "lobby"));
        await(first.players().disconnected(player));
        assertEquals("proxy-2", await(first.players().getSession(player)).orElseThrow().proxy().orElseThrow());
        assertEquals(2, await(first.players().getHistory(player, 10)).size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void concurrentUpdatesNeverLoseAChange(String type) {
        network = new Network(type);
        List<ServerCoreRuntime> servers = List.of(network.startReady("a", PlatformType.PAPER),
                network.startReady("b", PlatformType.PAPER), network.startReady("c", PlatformType.FOLIA));
        // The value does not exist yet, so the first writes compete for its creation.
        List<CompletableFuture<?>> updates = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            for (ServerCoreRuntime server : servers) {
                updates.add(server.players().data().update(player, COINS, coins -> Optional.of(coins.orElse(0) + 1)));
                updates.add(server.players().statistics().increment(player, "games.won", 2));
            }
        }
        updates.forEach(Network::await);
        PlayerDataEntry<Integer> entry = await(servers.getFirst().players().data().get(player, COINS)).orElseThrow();
        assertEquals(30, entry.value());
        assertEquals(30, entry.revision());
        assertEquals(Map.of("games.won", 60L), await(servers.getLast().players().statistics().get(player)));
        assertEquals(ErrorCode.INVALID, codeOf(servers.getFirst().players().statistics().increment(player, "Bad Name", 1)));
    }

    @Test
    void updatesOnOneServerDoNotCompete() {
        network = new Network("mariadb");
        ServerCoreRuntime server = network.startReady("a", PlatformType.PAPER);
        AtomicInteger calls = new AtomicInteger();
        List<CompletableFuture<?>> updates = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            updates.add(server.players().data().update(player, COINS, coins -> {
                calls.incrementAndGet();
                return Optional.of(coins.orElse(0) + 1);
            }));
        }
        updates.forEach(Network::await);
        assertEquals(50, await(server.players().data().get(player, COINS)).orElseThrow().value());
        assertEquals(50, calls.get(), "An update was repeated");
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void dataIsVersionedCachedAndInvalidated(String type) {
        network = new Network(type);
        ServerCoreRuntime a = network.startReady("a", PlatformType.PAPER);
        ServerCoreRuntime b = network.startReady("b", PlatformType.PAPER);
        var dataA = a.players().data();
        var dataB = b.players().data();
        a.players().joinedLocally(player);

        Settings german = new Settings("de", List.of("x", "ü"));
        assertTrue(await(dataA.get(player, SETTINGS)).isEmpty());
        PlayerDataEntry<Settings> first = await(dataA.compareAndSet(player, SETTINGS, 0, german));
        assertEquals(new PlayerDataEntry<>(german, 1), first);
        assertEquals(german, await(dataB.get(player, SETTINGS)).orElseThrow().value());
        assertEquals(ErrorCode.CONFLICT, codeOf(dataB.compareAndSet(player, SETTINGS, 0, german)));
        assertEquals(ErrorCode.CONFLICT, codeOf(dataB.compareAndSet(player, SETTINGS, 7, german)));

        // Reads on the server of the player do not touch the database until another server changes the value.
        await(dataA.get(player, SETTINGS));
        assertTrue(dataA.get(player, SETTINGS).isDone());
        Settings english = new Settings("en", List.of());
        await(dataB.set(player, SETTINGS, english));
        eventually("the cached value is replaced", () -> await(dataA.get(player, SETTINGS)).orElseThrow().value().equals(english));

        await(dataB.remove(player, SETTINGS));
        eventually("the removal arrives", () -> await(dataA.get(player, SETTINGS)).isEmpty());
        assertEquals(ErrorCode.CONFLICT, codeOf(dataA.compareAndSet(player, SETTINGS, 2, german)));
        assertEquals(4, await(dataA.compareAndSet(player, SETTINGS, 0, german)).revision(), "revisions never start over");
        a.players().leftLocally(player);
        assertEquals(german, await(dataA.get(player, SETTINGS)).orElseThrow().value());
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb"})
    void namespacesCanUseTheirOwnStore(String type) {
        network = new Network(type);
        ServerCoreRuntime a = network.startReady("a", PlatformType.PAPER);
        Map<String, PlayerDataProvider.Stored> values = new ConcurrentHashMap<>();
        PlayerDataProvider provider = new PlayerDataProvider() {
            @Override
            public Optional<Stored> load(UUID uuid, PlayerDataKey<?> key) {
                return Optional.ofNullable(values.get(uuid + key.name()));
            }

            @Override
            public synchronized boolean save(UUID uuid, PlayerDataKey<?> key, long expectedRevision, Optional<String> json) {
                Stored old = values.get(uuid + key.name());
                if ((old == null ? 0 : old.revision()) != expectedRevision) {
                    return false;
                }
                values.put(uuid + key.name(), new Stored(json, expectedRevision + 1));
                return true;
            }
        };
        var registration = a.players().registerDataProvider("economy", provider);
        assertEquals(ErrorCode.CONFLICT, assertThrows(ServerCoreException.class,
                () -> a.players().registerDataProvider("economy", provider)).code());
        await(a.players().data().set(player, COINS, 5));
        assertEquals("5", values.get(player + "coins").json().orElseThrow());
        assertEquals(5, await(a.players().data().get(player, COINS)).orElseThrow().value());
        registration.close();
        assertTrue(await(a.players().data().get(player, COINS)).isEmpty(), "the default store does not have the value");
    }
}
