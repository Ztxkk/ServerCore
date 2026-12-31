package dev.servercore.players;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.Registration;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.events.Events;
import dev.servercore.api.players.PlayerData;
import dev.servercore.api.players.PlayerDataChangedEvent;
import dev.servercore.api.players.PlayerDataEntry;
import dev.servercore.api.players.PlayerDataKey;
import dev.servercore.api.players.PlayerDataProvider.Stored;
import dev.servercore.api.players.PlayerDataProvider;
import dev.servercore.common.BoundedExecutor;
import dev.servercore.common.Json;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Player data with optimistic locking. Values of players on this server are cached. */
final class DataService implements PlayerData, AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(DataService.class);
    private static final int MAX_ATTEMPTS = 20;
    private static final int MAX_VALUE_LENGTH = 1024 * 1024;
    /** Upper limit for the age of a cached value if a change notification was lost. */
    private static final Duration CACHE_LIMIT = Duration.ofSeconds(60);
    private static final long LOCK_LIMIT_MILLIS = 2000;

    private record CacheKey(PlayerDataKey.Scope scope, String namespace, String name) {
    }

    /**
     * What is known about a value.
     *
     * @param revision latest revision that this server has heard of
     * @param stored   the value with that revision, or null if it has to be loaded
     * @param loadedAt {@link System#nanoTime} of the load
     */
    private record Cached(long revision, Optional<Stored> stored, long loadedAt) {

        boolean usable() {
            return stored != null && System.nanoTime() - loadedAt < CACHE_LIMIT.toNanos();
        }
    }

    private final PlayerDataProvider defaultProvider;
    private final Events events;
    private final Map<String, PlayerDataProvider> providers = new ConcurrentHashMap<>();
    private final Map<UUID, Map<CacheKey, Cached>> cache = new ConcurrentHashMap<>();
    private final BoundedExecutor executor = new BoundedExecutor("player-data", 4096, Duration.ofSeconds(10),
            failure -> new ServerCoreException(ErrorCode.INTERNAL, "The player data operation failed", failure));

    /**
     * Updates of the same value on this server wait for each other here instead of competing in the database. This only
     * saves work. The data is protected by its revision, so an update goes on without the lock after a while.
     */
    private final ReentrantLock[] updateLocks = Stream.generate(() -> new ReentrantLock(true)).limit(256).toArray(ReentrantLock[]::new);

    DataService(PlayerDataProvider defaultProvider, Events events) {
        this.defaultProvider = defaultProvider;
        this.events = events;
        events.subscribe(PlayerDataChangedEvent.class, (event, context) -> {
            if (context.remote()) {
                remember(event.uuid(), new CacheKey(event.scope(), event.namespace(), event.name()), event.revision(), null);
            }
        });
    }

    Registration register(String namespace, PlayerDataProvider provider) {
        if (providers.putIfAbsent(namespace, provider) != null) {
            throw new ServerCoreException(ErrorCode.CONFLICT, "Namespace '" + namespace + "' already has a data provider");
        }
        return () -> providers.remove(namespace, provider);
    }

    private PlayerDataProvider provider(PlayerDataKey<?> key) {
        return providers.getOrDefault(key.namespace(), defaultProvider);
    }

    private static CacheKey cacheKey(PlayerDataKey<?> key) {
        return new CacheKey(key.scope(), key.namespace(), key.name());
    }

    /** Starts caching values of a player that is on this server now. */
    void playerJoined(UUID uuid) {
        cache.putIfAbsent(uuid, new ConcurrentHashMap<>());
    }

    void playerLeft(UUID uuid) {
        cache.remove(uuid);
    }

    /** Never replaces newer knowledge, because loads and notifications can overtake each other. */
    private void remember(UUID uuid, CacheKey key, long revision, Optional<Stored> stored) {
        Map<CacheKey, Cached> values = cache.get(uuid);
        if (values != null) {
            Cached update = new Cached(revision, stored, System.nanoTime());
            values.merge(key, update, (old, added) -> added.revision > old.revision
                    || added.revision == old.revision && added.stored != null ? added : old);
        }
    }

    @Override
    public <T> CompletableFuture<Optional<PlayerDataEntry<T>>> get(UUID uuid, PlayerDataKey<T> key) {
        Map<CacheKey, Cached> values = cache.get(uuid);
        Cached cached = values == null ? null : values.get(cacheKey(key));
        if (cached != null && cached.usable()) {
            try {
                return CompletableFuture.completedFuture(cached.stored.flatMap(stored -> decode(key, stored)));
            } catch (ServerCoreException e) {
                return CompletableFuture.failedFuture(e);
            }
        }
        return executor.submit(() -> {
            Optional<Stored> stored = provider(key).load(uuid, key);
            remember(uuid, cacheKey(key), stored.map(Stored::revision).orElse(0L), stored);
            return stored.flatMap(value -> decode(key, value));
        });
    }

    private static <T> Optional<PlayerDataEntry<T>> decode(PlayerDataKey<T> key, Stored stored) {
        return stored.json().map(json -> new PlayerDataEntry<>(Json.read(json, key.type()), stored.revision()));
    }

    @Override
    public <T> CompletableFuture<Optional<PlayerDataEntry<T>>> update(UUID uuid, PlayerDataKey<T> key,
            UnaryOperator<Optional<T>> function) {
        return executor.submit(() -> {
            ReentrantLock lock = updateLocks[Math.floorMod(Objects.hash(uuid, key.scope(), key.namespace(), key.name()),
                    updateLocks.length)];
            boolean locked = lock.tryLock(LOCK_LIMIT_MILLIS, TimeUnit.MILLISECONDS);
            try {
                return updateNow(uuid, key, function);
            } finally {
                if (locked) {
                    lock.unlock();
                }
            }
        });
    }

    private <T> Optional<PlayerDataEntry<T>> updateNow(UUID uuid, PlayerDataKey<T> key, UnaryOperator<Optional<T>> function)
            throws Exception {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            Optional<Stored> stored = provider(key).load(uuid, key);
            Optional<T> before = stored.flatMap(value -> decode(key, value)).map(PlayerDataEntry::value);
            Optional<T> after = function.apply(before);
            if (after.isEmpty() && before.isEmpty()) {
                return Optional.empty();
            }
            long revision = stored.map(Stored::revision).orElse(0L);
            if (save(uuid, key, revision, after)) {
                return after.map(value -> new PlayerDataEntry<>(value, revision + 1));
            }
            Thread.sleep(ThreadLocalRandom.current().nextInt(1, 5 * attempt + 1));
        }
        throw conflict(key);
    }

    @Override
    public <T> CompletableFuture<PlayerDataEntry<T>> compareAndSet(UUID uuid, PlayerDataKey<T> key, long expectedRevision,
            T value) {
        return executor.submit(() -> {
            long revision = expectedRevision;
            if (expectedRevision == 0) {
                Optional<Stored> stored = provider(key).load(uuid, key);
                if (stored.isPresent() && stored.get().json().isPresent()) {
                    throw conflict(key);
                }
                // The value may have existed before. Its revisions go on.
                revision = stored.map(Stored::revision).orElse(0L);
            }
            if (!save(uuid, key, revision, Optional.of(value))) {
                throw conflict(key);
            }
            return new PlayerDataEntry<>(value, revision + 1);
        });
    }

    private static ServerCoreException conflict(PlayerDataKey<?> key) {
        return new ServerCoreException(ErrorCode.CONFLICT, "Another server changed " + key.namespace() + ":" + key.name());
    }

    private <T> boolean save(UUID uuid, PlayerDataKey<T> key, long revision, Optional<T> value) throws Exception {
        Optional<String> json = value.map(Json::write);
        if (json.isPresent() && json.get().length() > MAX_VALUE_LENGTH) {
            throw new ServerCoreException(ErrorCode.INVALID, "A player data value has at most " + MAX_VALUE_LENGTH + " characters");
        }
        if (!provider(key).save(uuid, key, revision, json)) {
            return false;
        }
        long next = revision + 1;
        remember(uuid, cacheKey(key), next, Optional.of(new Stored(json, next)));
        events.broadcast(new PlayerDataChangedEvent(uuid, key.scope(), key.namespace(), key.name(), next))
                .exceptionally(failure -> {
                    LOGGER.warn("Other servers were not told about a change of player data. They notice it within {} s.",
                            CACHE_LIMIT.toSeconds());
                    return null;
                });
        return true;
    }

    @Override
    public void close() {
        executor.close();
    }
}
