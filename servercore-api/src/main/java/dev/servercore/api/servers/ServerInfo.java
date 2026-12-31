package dev.servercore.api.servers;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * Immutable snapshot of a server. The accessors are stable API. The constructor is not: later versions may add
 * components.
 *
 * @param id            unique ID in the network
 * @param name          display name
 * @param platform      the platform
 * @param status        current state as seen by this server
 * @param maintenance   whether maintenance mode is switched on, regardless of the state
 * @param playerCount   number of connected players
 * @param maxPlayers    maximum capacity; 0 means unlimited
 * @param address       {@code host:port} under which proxies reach the server, if configured
 * @param startedAt     when the server process joined the network
 * @param lastHeartbeat time of the last heartbeat according to the clock of Redis
 * @param metadata      free-form values set by the server
 * @param metrics       numeric measurements, for example {@code tps} and {@code memory.used}
 */
public record ServerInfo(
        String id,
        String name,
        PlatformType platform,
        ServerStatus status,
        boolean maintenance,
        int playerCount,
        int maxPlayers,
        Optional<String> address,
        Instant startedAt,
        Instant lastHeartbeat,
        Map<String, String> metadata,
        Map<String, Double> metrics) {

    public ServerInfo {
        metadata = Map.copyOf(metadata);
        metrics = Map.copyOf(metrics);
    }

    /**
     * Tells whether the server is online and has room for another player.
     *
     * @return true if a player can join
     */
    public boolean isJoinable() {
        return status == ServerStatus.ONLINE && (maxPlayers <= 0 || playerCount < maxPlayers);
    }

    /**
     * Returns how full the server is.
     *
     * @return a value from 0 (empty) to 1 (full); 0 if the capacity is unlimited
     */
    public double load() {
        return maxPlayers <= 0 ? 0 : (double) playerCount / maxPlayers;
    }
}
