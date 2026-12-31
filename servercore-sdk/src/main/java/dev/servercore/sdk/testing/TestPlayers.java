package dev.servercore.sdk.testing;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.Registration;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.events.Events;
import dev.servercore.api.events.NetworkEventType;
import dev.servercore.api.messaging.Delivery;
import dev.servercore.api.players.PlayerData;
import dev.servercore.api.players.PlayerDataChangedEvent;
import dev.servercore.api.players.PlayerDataEntry;
import dev.servercore.api.players.PlayerDataKey;
import dev.servercore.api.players.PlayerDataProvider;
import dev.servercore.api.players.PlayerHistoryEntry;
import dev.servercore.api.players.PlayerProfile;
import dev.servercore.api.players.PlayerSession;
import dev.servercore.api.players.PlayerSessionEvent;
import dev.servercore.api.players.PlayerStatistics;
import dev.servercore.api.players.Players;
import dev.servercore.common.Json;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/** Player service with a shared in-memory store. Profiles and sessions stay empty, because no player ever joins. */
final class TestPlayers implements Players, PlayerData, PlayerStatistics {

    /** Shared by all servers of a network. Guarded by its own lock. */
    static final class Database {

        private record Key(UUID uuid, PlayerDataKey.Scope scope, String namespace, String name) {
        }

        private final Map<Key, PlayerDataProvider.Stored> values = new HashMap<>();
        private final Map<UUID, Map<String, Long>> statistics = new HashMap<>();
    }

    private final Database database;
    private final Events events;

    TestPlayers(Database database, Events events) {
        this.database = database;
        this.events = events;
        events.register(new NetworkEventType<>("servercore.player-data", 1, PlayerDataChangedEvent.class, Delivery.TRANSIENT));
        events.register(new NetworkEventType<>("servercore.player-session", 1, PlayerSessionEvent.class, Delivery.TRANSIENT));
    }

    private static <T> CompletableFuture<T> async(Supplier<T> work) {
        return CompletableFuture.supplyAsync(work);
    }

    private static Database.Key key(UUID uuid, PlayerDataKey<?> key) {
        return new Database.Key(uuid, key.scope(), key.namespace(), key.name());
    }

    private static <T> Optional<PlayerDataEntry<T>> decode(PlayerDataKey<T> key, PlayerDataProvider.Stored stored) {
        return stored == null ? Optional.empty()
                : stored.json().map(json -> new PlayerDataEntry<>(Json.read(json, key.type()), stored.revision()));
    }

    @Override
    public <T> CompletableFuture<Optional<PlayerDataEntry<T>>> get(UUID uuid, PlayerDataKey<T> key) {
        return async(() -> {
            synchronized (database) {
                return decode(key, database.values.get(key(uuid, key)));
            }
        });
    }

    @Override
    public <T> CompletableFuture<Optional<PlayerDataEntry<T>>> update(UUID uuid, PlayerDataKey<T> key,
            UnaryOperator<Optional<T>> function) {
        return async(() -> {
            synchronized (database) {
                Optional<PlayerDataEntry<T>> before = decode(key, database.values.get(key(uuid, key)));
                Optional<T> after = function.apply(before.map(PlayerDataEntry::value));
                return before.isEmpty() && after.isEmpty() ? Optional.<PlayerDataEntry<T>>empty() : store(uuid, key, after);
            }
        });
    }

    @Override
    public <T> CompletableFuture<PlayerDataEntry<T>> compareAndSet(UUID uuid, PlayerDataKey<T> key, long expectedRevision,
            T value) {
        return async(() -> {
            synchronized (database) {
                long revision = decode(key, database.values.get(key(uuid, key))).map(PlayerDataEntry::revision).orElse(0L);
                if (revision != expectedRevision) {
                    throw new ServerCoreException(ErrorCode.CONFLICT, "The value has revision " + revision);
                }
                return store(uuid, key, Optional.of(value)).orElseThrow();
            }
        });
    }

    private <T> Optional<PlayerDataEntry<T>> store(UUID uuid, PlayerDataKey<T> key, Optional<T> value) {
        PlayerDataProvider.Stored old = database.values.get(key(uuid, key));
        long revision = old == null ? 1 : old.revision() + 1;
        var stored = new PlayerDataProvider.Stored(value.map(Json::write), revision);
        database.values.put(key(uuid, key), stored);
        events.broadcast(new PlayerDataChangedEvent(uuid, key.scope(), key.namespace(), key.name(), revision));
        return decode(key, stored);
    }

    @Override
    public CompletableFuture<Void> increment(UUID uuid, String statistic, long delta) {
        return async(() -> {
            synchronized (database) {
                database.statistics.computeIfAbsent(uuid, ignored -> new HashMap<>()).merge(statistic, delta, Long::sum);
                return null;
            }
        });
    }

    @Override
    public CompletableFuture<Map<String, Long>> get(UUID uuid) {
        return async(() -> {
            synchronized (database) {
                return Map.copyOf(database.statistics.getOrDefault(uuid, Map.of()));
            }
        });
    }

    @Override
    public CompletableFuture<Optional<PlayerProfile>> getPlayer(UUID uuid) {
        return CompletableFuture.completedFuture(Optional.empty());
    }

    @Override
    public CompletableFuture<Optional<PlayerProfile>> findByName(String name) {
        return CompletableFuture.completedFuture(Optional.empty());
    }

    @Override
    public CompletableFuture<Optional<PlayerSession>> getSession(UUID uuid) {
        return CompletableFuture.completedFuture(Optional.empty());
    }

    @Override
    public CompletableFuture<List<PlayerHistoryEntry>> getHistory(UUID uuid, int limit) {
        return CompletableFuture.completedFuture(List.of());
    }

    @Override
    public PlayerData data() {
        return this;
    }

    @Override
    public PlayerStatistics statistics() {
        return this;
    }

    @Override
    public Registration registerDataProvider(String namespace, PlayerDataProvider provider) {
        throw new UnsupportedOperationException("The in-memory ServerCore keeps all data itself");
    }
}
