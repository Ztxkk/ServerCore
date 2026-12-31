package dev.servercore.players;

import dev.servercore.api.players.PlayerHistoryEntry;
import dev.servercore.api.players.PlayerProfile;
import dev.servercore.api.players.PlayerSession;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Persistent player records. The services only know this interface, not the database behind it. */
public interface PlayerRepository {

    CompletableFuture<Optional<PlayerProfile>> find(UUID uuid);

    CompletableFuture<Optional<PlayerProfile>> findByName(String name);

    CompletableFuture<List<PlayerHistoryEntry>> history(UUID uuid, int limit);

    /** Creates or updates the profile, closes sessions that a crash left open and stores the new session. */
    CompletableFuture<Void> sessionStarted(PlayerSession session);

    /** Stores the server that a player has reached. */
    CompletableFuture<Void> serverChanged(PlayerSession session, String serverId, Instant at);

    CompletableFuture<Void> sessionEnded(PlayerSession session, Instant at);

    /** Adds to several counters in one transaction. */
    CompletableFuture<Void> addStatistics(Map<StatisticKey, Long> changes);

    CompletableFuture<Map<String, Long>> statistics(UUID uuid);

    /**
     * Identifies a counter. The natural order is the order of writing, which prevents deadlocks.
     *
     * @param uuid      the player
     * @param statistic name of the counter
     */
    record StatisticKey(UUID uuid, String statistic) implements Comparable<StatisticKey> {

        @Override
        public int compareTo(StatisticKey other) {
            int byPlayer = uuid.compareTo(other.uuid);
            return byPlayer != 0 ? byPlayer : statistic.compareTo(other.statistic);
        }
    }
}
