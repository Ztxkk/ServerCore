package dev.servercore.api.players;

/**
 * A stored value.
 *
 * @param value    the value
 * @param revision increases with every change; pass it to {@link PlayerData#compareAndSet}
 * @param <T>      type of the value
 */
public record PlayerDataEntry<T>(T value, long revision) {
}
