package dev.servercore.api.players;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;

/**
 * Values that belong to a player and are shared by all servers. The database is the source of truth.
 *
 * <p>Every value has a revision. Writes that depend on the old value must use {@link #update} or
 * {@link #compareAndSet}, which never overwrite a change made by another server. After each change all servers
 * receive a {@link PlayerDataChangedEvent}.
 */
public interface PlayerData {

    /**
     * Reads a value. Values of players on this server are cached until they change.
     *
     * @param uuid the player
     * @param key  the key
     * @param <T>  type of the value
     * @return the value, or empty if none is stored
     */
    <T> CompletableFuture<Optional<PlayerDataEntry<T>>> get(UUID uuid, PlayerDataKey<T> key);

    /**
     * Changes a value based on its current content. The function may run several times if other servers change
     * the value at the same time, so it must have no side effects.
     *
     * @param uuid     the player
     * @param key      the key
     * @param function gets the current value and returns the new one; empty removes the value
     * @param <T>      type of the value
     * @return the stored entry, or empty if the value was removed; fails with {@code CONFLICT} if the value kept
     *         changing
     */
    <T> CompletableFuture<Optional<PlayerDataEntry<T>>> update(UUID uuid, PlayerDataKey<T> key,
            UnaryOperator<Optional<T>> function);

    /**
     * Stores a value if nobody changed it in the meantime.
     *
     * @param uuid             the player
     * @param key              the key
     * @param expectedRevision revision of the value that the caller has read, or 0 if there was none
     * @param value            the new value
     * @param <T>              type of the value
     * @return the stored entry; fails with {@code CONFLICT} if the revision does not match
     */
    <T> CompletableFuture<PlayerDataEntry<T>> compareAndSet(UUID uuid, PlayerDataKey<T> key, long expectedRevision,
            T value);

    /**
     * Stores a value regardless of its current content.
     *
     * @param uuid  the player
     * @param key   the key
     * @param value the new value
     * @param <T>   type of the value
     * @return the stored entry
     */
    default <T> CompletableFuture<PlayerDataEntry<T>> set(UUID uuid, PlayerDataKey<T> key, T value) {
        return update(uuid, key, ignored -> Optional.of(value)).thenApply(Optional::orElseThrow);
    }

    /**
     * Removes a value.
     *
     * @param uuid the player
     * @param key  the key
     * @return completes when the value is gone
     */
    default CompletableFuture<Void> remove(UUID uuid, PlayerDataKey<?> key) {
        return update(uuid, key, ignored -> Optional.empty()).thenApply(ignored -> null);
    }
}
