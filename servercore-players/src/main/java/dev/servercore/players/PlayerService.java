package dev.servercore.players;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.Registration;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.events.Events;
import dev.servercore.api.events.NetworkEvent;
import dev.servercore.api.events.NetworkEventType;
import dev.servercore.api.messaging.Delivery;
import dev.servercore.api.players.PlayerData;
import dev.servercore.api.players.PlayerDataChangedEvent;
import dev.servercore.api.players.PlayerDataProvider;
import dev.servercore.api.players.PlayerHistoryEntry;
import dev.servercore.api.players.PlayerProfile;
import dev.servercore.api.players.PlayerSession;
import dev.servercore.api.players.PlayerSessionEvent;
import dev.servercore.api.players.PlayerSessionEvent.Change;
import dev.servercore.api.players.PlayerStatistics;
import dev.servercore.api.players.Players;
import dev.servercore.common.Futures;
import dev.servercore.common.KeyedSequencer;
import dev.servercore.messaging.MessageAuthenticator;
import dev.servercore.messaging.RedisConnection;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Player service. The platform adapters report joins and quits through the methods that are not part of the API.
 *
 * <p>Ownership: the server that a player connects to directly owns the session. That is the proxy if there is one,
 * otherwise the Paper or Folia server. Only the owner writes the session.
 */
public final class PlayerService implements Players, AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(PlayerService.class);
    private static final Duration RENEW_INTERVAL = SessionStore.LIFETIME.dividedBy(3);
    private static final Duration CLOSE_LIMIT = Duration.ofSeconds(10);

    private final String selfId;
    private final boolean proxy;
    private final PlayerRepository repository;
    private final SessionStore store;
    private final Events events;
    private final DataService data;
    private final StatisticsService statistics;
    /** Sessions owned by this server. */
    private final Map<UUID, PlayerSession> owned = new ConcurrentHashMap<>();
    private final KeyedSequencer<UUID> sequencer = new KeyedSequencer<>();
    private final Thread renewer;

    public PlayerService(String selfId, boolean proxy, JdbcPlayerRepository repository, RedisConnection redis,
            MessageAuthenticator authenticator, Events events) {
        this.selfId = selfId;
        this.proxy = proxy;
        this.repository = repository;
        this.store = new SessionStore(redis, authenticator, selfId);
        this.events = events;
        events.register(new NetworkEventType<>("servercore.player-session", 1, PlayerSessionEvent.class, Delivery.TRANSIENT));
        events.register(new NetworkEventType<>("servercore.player-data", 1, PlayerDataChangedEvent.class, Delivery.TRANSIENT));
        this.data = new DataService(repository, events);
        this.statistics = new StatisticsService(repository);
        this.renewer = Thread.ofVirtual().name("servercore-sessions").start(this::renewSessions);
    }

    // ---- called by the platform adapters

    /** A player is on this server now, no matter who owns the session. */
    public void joinedLocally(UUID uuid) {
        data.playerJoined(uuid);
    }

    /** A player is no longer on this server. */
    public void leftLocally(UUID uuid) {
        data.playerLeft(uuid);
    }

    /** A player has connected to this server and gets a session that this server owns. */
    public CompletableFuture<Void> connected(UUID uuid, String name) {
        PlayerSession session = new PlayerSession(UUID.randomUUID(), uuid, name,
                proxy ? Optional.of(selfId) : Optional.empty(), proxy ? Optional.empty() : Optional.of(selfId),
                Instant.ofEpochMilli(System.currentTimeMillis()));
        owned.put(uuid, session);
        return sequencer.submit(uuid, () -> logged("store the profile", repository.sessionStarted(session))
                .thenCompose(ignored -> logged("store the session", store.create(session)))
                .thenRun(() -> broadcast(new PlayerSessionEvent(Change.CONNECTED, session, Optional.empty()))));
    }

    /** A player with a session of this proxy has reached a server. */
    public CompletableFuture<Void> switchedServer(UUID uuid, String serverId) {
        PlayerSession before = owned.get(uuid);
        if (before == null) {
            return CompletableFuture.completedFuture(null);
        }
        PlayerSession after = new PlayerSession(before.id(), uuid, before.name(), before.proxy(), Optional.of(serverId),
                before.connectedAt());
        if (!owned.replace(uuid, before, after)) {
            return CompletableFuture.completedFuture(null); // The player disconnected meanwhile.
        }
        return sequencer.submit(uuid, () -> logged("store the server", repository.serverChanged(after, serverId, Instant.now()))
                .thenCompose(ignored -> logged("store the session", store.renew(after)))
                .thenRun(() -> broadcast(new PlayerSessionEvent(Change.SWITCHED_SERVER, after, before.server()))));
    }

    /** A player with a session of this server has disconnected. */
    public CompletableFuture<Void> disconnected(UUID uuid) {
        PlayerSession session = owned.remove(uuid);
        if (session == null) {
            return CompletableFuture.completedFuture(null);
        }
        return sequencer.submit(uuid, () -> logged("store the end of the session", repository.sessionEnded(session, Instant.now()))
                .thenCompose(ignored -> logged("remove the session", store.remove(session)))
                .thenAccept(removed -> {
                    // If the player already has a new session elsewhere, the network still sees the player online.
                    if (!Boolean.FALSE.equals(removed)) {
                        broadcast(new PlayerSessionEvent(Change.DISCONNECTED, session, Optional.empty()));
                    }
                }));
    }

    /** Logs a failure and goes on with null, so that one broken backend does not stop the other steps. */
    private static <T> CompletableFuture<T> logged(String action, CompletableFuture<T> operation) {
        return operation.exceptionally(failure -> {
            LOGGER.warn("Could not {}: {}", action, Futures.unwrap(failure).toString());
            return null;
        });
    }

    private void broadcast(NetworkEvent event) {
        logged("broadcast " + event.getClass().getSimpleName(), events.broadcast(event));
    }

    private void renewSessions() {
        try {
            while (true) {
                Thread.sleep(RENEW_INTERVAL);
                for (UUID uuid : owned.keySet()) {
                    // Reads the session inside the sequence, so that it never writes an outdated one.
                    sequencer.submit(uuid, () -> {
                        PlayerSession session = owned.get(uuid);
                        return session == null ? CompletableFuture.completedFuture(null)
                                : logged("renew a session", store.renew(session));
                    });
                }
            }
        } catch (InterruptedException e) {
            LOGGER.debug("Session renewal stopped");
        }
    }

    // ---- API

    @Override
    public CompletableFuture<Optional<PlayerProfile>> getPlayer(UUID uuid) {
        return repository.find(uuid);
    }

    @Override
    public CompletableFuture<Optional<PlayerProfile>> findByName(String name) {
        return repository.findByName(name);
    }

    @Override
    public CompletableFuture<Optional<PlayerSession>> getSession(UUID uuid) {
        PlayerSession session = owned.get(uuid);
        return session != null ? CompletableFuture.completedFuture(Optional.of(session)) : store.find(uuid);
    }

    @Override
    public CompletableFuture<List<PlayerHistoryEntry>> getHistory(UUID uuid, int limit) {
        if (limit < 1 || limit > 500) {
            return CompletableFuture.failedFuture(new ServerCoreException(ErrorCode.INVALID, "The limit must be from 1 to 500"));
        }
        return repository.history(uuid, limit);
    }

    @Override
    public PlayerData data() {
        return data;
    }

    @Override
    public PlayerStatistics statistics() {
        return statistics;
    }

    @Override
    public Registration registerDataProvider(String namespace, PlayerDataProvider provider) {
        return data.register(namespace, provider);
    }

    /** Ends the sessions of this server and writes everything that is still in memory. */
    @Override
    public void close() {
        renewer.interrupt();
        List.copyOf(owned.keySet()).forEach(this::disconnected);
        try {
            Futures.await(sequencer.idle(), CLOSE_LIMIT);
        } catch (ServerCoreException e) {
            LOGGER.warn("Some sessions could not be closed in time. They expire within {} s.", SessionStore.LIFETIME.toSeconds());
        }
        statistics.close();
        data.close();
    }
}
