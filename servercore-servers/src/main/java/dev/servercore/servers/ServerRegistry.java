package dev.servercore.servers;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.events.Events;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.Messaging;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.api.servers.ServerInfo;
import dev.servercore.api.servers.ServerStatus;
import dev.servercore.api.servers.ServerStatusChangedEvent;
import dev.servercore.api.servers.Servers;
import dev.servercore.common.Futures;
import dev.servercore.common.Json;
import dev.servercore.common.RateLimitedLogger;
import dev.servercore.messaging.Envelope;
import dev.servercore.messaging.MessageAuthenticator;
import dev.servercore.messaging.RedisConnection;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Registry in Redis. Each server writes only its own entry. One atomic script stores the heartbeat and returns the
 * whole registry, so a heartbeat costs one round trip. All ages are measured with the clock of Redis.
 */
public final class ServerRegistry implements Servers, AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerRegistry.class);
    private static final String ENVELOPE_CHANNEL = "servercore.registry";
    /** Asks all servers to refresh, so that they do not have to wait for their next heartbeat. */
    private static final MessageChannel<String> REFRESH = MessageChannel.of("servercore.refresh", String.class);

    /**
     * An entry belongs to the running process (instance) that wrote it. A second process with the same server ID is
     * refused until the first one has said goodbye or its last heartbeat is too old.
     */
    private static final byte[] HEARTBEAT = bytes("""
            local time = redis.call('TIME')
            local now = time[1] * 1000 + math.floor(time[2] / 1000)
            local owner = redis.call('HGET', KEYS[3], ARGV[1])
            local last = tonumber(redis.call('HGET', KEYS[2], ARGV[1]) or '0')
            local accepted = 1
            if owner and owner ~= ARGV[2] and now - last < tonumber(ARGV[4]) then
              accepted = 0
            else
              redis.call('HSET', KEYS[1], ARGV[1], ARGV[3])
              redis.call('HSET', KEYS[2], ARGV[1], string.format('%.0f', now))
              if ARGV[6] == '1' then
                redis.call('HDEL', KEYS[3], ARGV[1])
              else
                redis.call('HSET', KEYS[3], ARGV[1], ARGV[2])
              end
            end
            local beats = redis.call('HGETALL', KEYS[2])
            for i = 1, #beats, 2 do
              if now - tonumber(beats[i + 1]) > tonumber(ARGV[5]) then
                redis.call('HDEL', KEYS[1], beats[i])
                redis.call('HDEL', KEYS[2], beats[i])
                redis.call('HDEL', KEYS[3], beats[i])
                redis.call('SREM', KEYS[4], beats[i])
              end
            end
            return {now, accepted, redis.call('HGETALL', KEYS[1]), beats, redis.call('SMEMBERS', KEYS[4])}
            """);

    private static final byte[] SET_MAINTENANCE = bytes("""
            if redis.call('HEXISTS', KEYS[1], ARGV[1]) == 0 then
              return 0
            end
            redis.call(ARGV[2], KEYS[2], ARGV[1])
            return 1
            """);

    /** Content of a registry entry. */
    private record Entry(String name, PlatformType platform, ServerStatus state, int playerCount, int maxPlayers,
            Optional<String> address, Instant startedAt, Map<String, String> metadata, Map<String, Double> metrics) {
    }

    private final ServerIdentity identity;
    private final RegistrySettings settings;
    private final RedisConnection redis;
    private final MessageAuthenticator authenticator;
    private final Messaging messaging;
    private final Events events;
    private final Supplier<ServerLoad> load;

    private final String instance = UUID.randomUUID().toString();
    private final Instant startedAt = Instant.now();
    private final Map<String, String> metadata = new ConcurrentHashMap<>();
    private final List<byte[]> heartbeatKeys;
    private final BlockingQueue<CompletableFuture<Collection<ServerInfo>>> requests = new LinkedBlockingQueue<>();
    private final RateLimitedLogger conflicts = new RateLimitedLogger(LOGGER);
    private final Thread thread;

    private volatile ServerStatus state = ServerStatus.STARTING;
    /** Taken once per heartbeat, so that callers of {@link #self()} never wait for a measurement. */
    private volatile ServerLoad lastLoad = new ServerLoad(0, 0, Map.of());
    /** Sorted by ID. */
    private volatile Map<String, ServerInfo> view = Map.of();
    private volatile boolean connected;
    private volatile boolean closed;
    /** Redis time until which old heartbeats are tolerated, because everybody is reconnecting. */
    private long graceUntil;

    public ServerRegistry(ServerIdentity identity, RegistrySettings settings, RedisConnection redis,
            MessageAuthenticator authenticator, Messaging messaging, Events events, Supplier<ServerLoad> load) {
        this.identity = identity;
        this.settings = settings;
        this.redis = redis;
        this.authenticator = authenticator;
        this.messaging = messaging;
        this.events = events;
        this.load = load;
        this.heartbeatKeys = List.of(key("servers"), key("heartbeats"), key("instances"), key("maintenance"));
        this.thread = Thread.ofVirtual().name("servercore-heartbeat").unstarted(this::run);
    }

    private byte[] key(String name) {
        return bytes(redis.key("registry", name));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String text(Object bytes) {
        return new String((byte[]) bytes, StandardCharsets.UTF_8);
    }

    /**
     * Joins the network. Waits until the entry of a crashed predecessor with the same ID has expired.
     *
     * @throws ServerCoreException with {@code CONFLICT} if another running server uses the ID
     */
    public void start() throws InterruptedException {
        long deadline = System.nanoTime() + settings.unavailableAfter().plus(settings.heartbeat()).toNanos();
        while (!beat(false)) {
            if (System.nanoTime() - deadline > 0) {
                throw new ServerCoreException(ErrorCode.CONFLICT, "The server ID '" + identity.id()
                        + "' is used by another running server. Give every server its own server.id.");
            }
            LOGGER.info("Waiting for the previous instance of '{}' to expire", identity.id());
            Thread.sleep(Math.min(1000, settings.heartbeat().toMillis()));
        }
        messaging.subscribe(REFRESH, message -> refresh());
        thread.start();
    }

    /** Changes the lifecycle state of this server and tells the network at once. */
    public CompletableFuture<Void> setState(ServerStatus newState) {
        state = newState;
        return refresh().thenRun(this::notifyNetwork);
    }

    private void notifyNetwork() {
        messaging.publish(REFRESH, identity.id()).exceptionally(failure -> {
            LOGGER.debug("Other servers were not notified", failure);
            return null;
        });
    }

    private void run() {
        while (!closed) {
            List<CompletableFuture<Collection<ServerInfo>>> waiting = new ArrayList<>();
            try {
                var first = requests.poll(settings.heartbeat().toMillis(), TimeUnit.MILLISECONDS);
                if (first != null) {
                    waiting.add(first);
                    requests.drainTo(waiting);
                }
                if (!beat(false)) {
                    conflicts.warn("Another running server uses the ID '" + identity.id()
                            + "'. This server is not visible in the network until the other one stops.");
                }
                waiting.forEach(future -> future.complete(view.values()));
            } catch (InterruptedException e) {
                break;
            } catch (RuntimeException e) {
                ServerCoreException reason = RedisConnection.translate(e);
                if (connected) {
                    LOGGER.warn("Lost contact to the server registry: {}", reason.getMessage());
                }
                connected = false;
                waiting.forEach(future -> future.completeExceptionally(reason));
            }
        }
        var closedReason = new ServerCoreException(ErrorCode.CLOSED, "The server registry is closed");
        for (var request = requests.poll(); request != null; request = requests.poll()) {
            request.completeExceptionally(closedReason);
        }
    }

    /** Sends one heartbeat. Returns false if the ID belongs to another process. */
    private boolean beat(boolean last) {
        ServerLoad current = load.get();
        lastLoad = current;
        Entry entry = new Entry(identity.name(), identity.platform(), last ? ServerStatus.OFFLINE : state,
                last ? 0 : current.playerCount(), current.maxPlayers(), identity.address(), startedAt, Map.copyOf(metadata),
                last ? Map.of() : current.metrics());
        byte[] sealed = Envelope.create(ENVELOPE_CHANNEL, 1, identity.id(), "", bytes(Json.write(entry))).seal(authenticator);
        List<?> reply = (List<?>) redis.commands().eval(HEARTBEAT, heartbeatKeys, List.of(
                bytes(identity.id()), bytes(instance), sealed,
                bytes(String.valueOf(settings.unavailableAfter().toMillis())),
                bytes(String.valueOf(settings.forgetAfter().toMillis())),
                bytes(last ? "1" : "0")));
        long now = (Long) reply.get(0);
        if (!connected) {
            // After an outage all heartbeats look old. Give the others time to send a new one.
            graceUntil = view.isEmpty() ? 0 : now + settings.unavailableAfter().toMillis();
            connected = true;
        }
        updateView(now, (List<?>) reply.get(2), (List<?>) reply.get(3), (List<?>) reply.get(4));
        return (Long) reply.get(1) == 1;
    }

    private void updateView(long now, List<?> entries, List<?> beats, List<?> maintenance) {
        Map<String, Long> lastBeats = new HashMap<>();
        for (int i = 0; i + 1 < beats.size(); i += 2) {
            lastBeats.put(text(beats.get(i)), Long.parseLong(text(beats.get(i + 1))));
        }
        Set<String> inMaintenance = new HashSet<>();
        maintenance.forEach(id -> inMaintenance.add(text(id)));

        Map<String, ServerInfo> previous = view;
        Map<String, ServerInfo> next = new TreeMap<>();
        for (int i = 0; i + 1 < entries.size(); i += 2) {
            String id = text(entries.get(i));
            Long lastBeat = lastBeats.get(id);
            if (lastBeat == null) {
                continue;
            }
            try {
                next.put(id, read(id, (byte[]) entries.get(i + 1), lastBeat, now, inMaintenance.contains(id), previous.get(id)));
            } catch (ServerCoreException e) {
                conflicts.warn("Ignoring the registry entry of '" + id + "': " + e.getMessage());
            }
        }
        view = java.util.Collections.unmodifiableMap(next);
        next.values().forEach(server -> {
            ServerInfo before = previous.get(server.id());
            if (before == null || before.status() != server.status()) {
                events.publish(new ServerStatusChangedEvent(server, Optional.ofNullable(before).map(ServerInfo::status)));
            }
        });
    }

    private ServerInfo read(String id, byte[] sealed, long lastBeat, long now, boolean maintenance, ServerInfo previous) {
        Envelope envelope = Envelope.open(sealed, authenticator);
        if (!envelope.source().equals(id) || !envelope.channel().equals(ENVELOPE_CHANNEL)) {
            throw new ServerCoreException(ErrorCode.UNAUTHORIZED, "It was written by another server");
        }
        Entry entry = Json.read(new String(envelope.payload(), StandardCharsets.UTF_8), Entry.class);
        ServerStatus status;
        if (entry.state() == ServerStatus.OFFLINE) {
            status = ServerStatus.OFFLINE;
        } else if (now - lastBeat > settings.unavailableAfter().toMillis()) {
            status = now < graceUntil && previous != null ? previous.status() : ServerStatus.UNAVAILABLE;
        } else {
            status = maintenance && entry.state() == ServerStatus.ONLINE ? ServerStatus.MAINTENANCE : entry.state();
        }
        return new ServerInfo(id, entry.name(), entry.platform(), status, maintenance,
                status.isAlive() ? entry.playerCount() : 0, entry.maxPlayers(), entry.address(), entry.startedAt(),
                Instant.ofEpochMilli(lastBeat), entry.metadata(), entry.metrics());
    }

    /** Tells whether the last heartbeat succeeded. */
    public boolean isConnected() {
        return connected;
    }

    @Override
    public ServerInfo self() {
        ServerInfo known = view.get(identity.id());
        ServerLoad current = lastLoad;
        boolean maintenance = known != null && known.maintenance();
        return new ServerInfo(identity.id(), identity.name(), identity.platform(),
                maintenance && state == ServerStatus.ONLINE ? ServerStatus.MAINTENANCE : state, maintenance,
                current.playerCount(), current.maxPlayers(), identity.address(), startedAt,
                known == null ? startedAt : known.lastHeartbeat(), metadata, current.metrics());
    }

    @Override
    public List<ServerInfo> getServers() {
        return List.copyOf(view.values());
    }

    @Override
    public Optional<ServerInfo> getServer(String id) {
        return Optional.ofNullable(view.get(id));
    }

    @Override
    public CompletableFuture<Void> setMaintenance(String serverId, boolean enabled) {
        return redis.async(client -> {
            Object found = client.eval(SET_MAINTENANCE, List.of(heartbeatKeys.get(0), heartbeatKeys.get(3)),
                    List.of(bytes(serverId), bytes(enabled ? "SADD" : "SREM")));
            if ((Long) found == 0) {
                throw new ServerCoreException(ErrorCode.NOT_FOUND, "Server '" + serverId + "' is not known");
            }
            return null;
        }).thenCompose(ignored -> refresh()).thenRun(this::notifyNetwork);
    }

    @Override
    public void setMetadata(String key, String value) {
        if (key.isBlank() || key.length() > 64 || value != null && value.length() > 1024) {
            throw new ServerCoreException(ErrorCode.INVALID, "Metadata keys have 1 to 64 characters, values up to 1024");
        }
        if (value == null) {
            metadata.remove(key);
        } else if (metadata.size() >= 64 && !metadata.containsKey(key)) {
            throw new ServerCoreException(ErrorCode.INVALID, "A server can have at most 64 metadata values");
        } else {
            metadata.put(key, value);
        }
    }

    @Override
    public CompletableFuture<Collection<ServerInfo>> refresh() {
        CompletableFuture<Collection<ServerInfo>> request = new CompletableFuture<>();
        requests.add(request);
        if (closed && requests.remove(request)) {
            request.completeExceptionally(new ServerCoreException(ErrorCode.CLOSED, "The server registry is closed"));
        }
        return request;
    }

    /** Stops the heartbeat and marks this server as offline. */
    @Override
    public void close() {
        closed = true;
        thread.interrupt();
        try {
            thread.join(Duration.ofSeconds(3));
            beat(true);
            Futures.await(messaging.publish(REFRESH, identity.id()), Duration.ofSeconds(1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            LOGGER.warn("The network was not told about the shutdown: {}", RedisConnection.translate(e).getMessage());
        }
    }
}
