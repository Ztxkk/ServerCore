package dev.servercore.api.players;

import dev.servercore.api.Registration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Players of the whole network, online or not. Players are always identified by UUID. */
public interface Players {

    /**
     * Loads the profile of a player.
     *
     * @param uuid the player
     * @return the profile, or empty if the player has never joined
     */
    CompletableFuture<Optional<PlayerProfile>> getPlayer(UUID uuid);

    /**
     * Finds a profile by its last known name, ignoring case.
     *
     * @param name the name
     * @return the profile that used the name most recently, or empty
     */
    CompletableFuture<Optional<PlayerProfile>> findByName(String name);

    /**
     * Returns the live session of a player.
     *
     * @param uuid the player
     * @return the session, or empty if the player is offline
     */
    CompletableFuture<Optional<PlayerSession>> getSession(UUID uuid);

    /**
     * Returns the latest sessions of a player.
     *
     * @param uuid  the player
     * @param limit maximum number of entries, from 1 to 500
     * @return the sessions, newest first
     */
    CompletableFuture<List<PlayerHistoryEntry>> getHistory(UUID uuid, int limit);

    /**
     * Returns the data service.
     *
     * @return synchronized metadata and preferences
     */
    PlayerData data();

    /**
     * Returns the statistics service.
     *
     * @return counters
     */
    PlayerStatistics statistics();

    /**
     * Uses a custom store for a data namespace.
     *
     * @param namespace the namespace
     * @param provider  the store
     * @return restores the default store when closed
     * @throws dev.servercore.api.ServerCoreException with {@code CONFLICT} if the namespace has a provider
     */
    Registration registerDataProvider(String namespace, PlayerDataProvider provider);
}
