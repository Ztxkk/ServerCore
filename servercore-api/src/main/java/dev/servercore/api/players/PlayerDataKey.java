package dev.servercore.api.players;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Typed key for a value that belongs to a player. Values are stored as JSON.
 *
 * @param scope     whether the value is metadata or a preference
 * @param namespace owner of the key, usually the plugin name in lower case
 * @param name      name within the namespace
 * @param type      type of the value; records, strings, numbers, booleans and arrays work without setup
 * @param <T>       type of the value
 */
public record PlayerDataKey<T>(Scope scope, String namespace, String name, Class<T> type) {

    private static final Pattern PART = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");

    public PlayerDataKey {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(type, "type");
        if (!PART.matcher(namespace).matches() || !PART.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid data key '" + namespace + ":" + name
                    + "'. Use up to 64 lower-case letters, digits, dots, dashes and underscores per part.");
        }
    }

    /** Purpose of a value. */
    public enum Scope {
        /** Set by plugins, for example a rank or a punishment state. */
        METADATA,
        /** Chosen by the player, for example a language or a chat setting. */
        PREFERENCE
    }

    /**
     * Creates a key for metadata.
     *
     * @param namespace owner of the key
     * @param name      name within the namespace
     * @param type      type of the value
     * @param <T>       type of the value
     * @return the key
     */
    public static <T> PlayerDataKey<T> metadata(String namespace, String name, Class<T> type) {
        return new PlayerDataKey<>(Scope.METADATA, namespace, name, type);
    }

    /**
     * Creates a key for a preference.
     *
     * @param namespace owner of the key
     * @param name      name within the namespace
     * @param type      type of the value
     * @param <T>       type of the value
     * @return the key
     */
    public static <T> PlayerDataKey<T> preference(String namespace, String name, Class<T> type) {
        return new PlayerDataKey<>(Scope.PREFERENCE, namespace, name, type);
    }
}
