package dev.servercore.api.players;

import java.util.Optional;
import java.util.UUID;

/**
 * Backing store for one data namespace. Register one to keep the data of a namespace somewhere other than in
 * the ServerCore database. All servers must register the same provider.
 *
 * <p>Methods are called on worker threads and may block. They must be thread-safe.
 */
public interface PlayerDataProvider {

    /**
     * Loads a value.
     *
     * @param uuid the player
     * @param key  scope and name of the value
     * @return the stored value. A removed value keeps its revision and has no JSON. Empty means that the value
     *         was never stored.
     * @throws Exception if the store cannot be read
     */
    Optional<Stored> load(UUID uuid, PlayerDataKey<?> key) throws Exception;

    /**
     * Stores a value atomically if the revision still matches.
     *
     * @param uuid             the player
     * @param key              scope and name of the value
     * @param expectedRevision the current revision, or 0 if the value was never stored
     * @param json             the new value, or empty to remove it
     * @return true if it was stored with the revision {@code expectedRevision + 1}, false if another write won
     * @throws Exception if the store cannot be written
     */
    boolean save(UUID uuid, PlayerDataKey<?> key, long expectedRevision, Optional<String> json) throws Exception;

    /**
     * A stored value.
     *
     * @param json     the value, or empty if it was removed
     * @param revision the current revision, at least 1
     */
    record Stored(Optional<String> json, long revision) {
    }
}
