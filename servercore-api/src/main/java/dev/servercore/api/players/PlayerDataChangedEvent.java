package dev.servercore.api.players;

import dev.servercore.api.events.NetworkEvent;
import java.util.UUID;

/**
 * Broadcast after a value of a player was changed or removed. Delivery is transient. The event carries no value;
 * read it with {@link PlayerData#get}.
 *
 * @param uuid      the player
 * @param scope     scope of the key
 * @param namespace namespace of the key
 * @param name      name of the key
 * @param revision  the new revision
 */
public record PlayerDataChangedEvent(UUID uuid, PlayerDataKey.Scope scope, String namespace, String name,
        long revision) implements NetworkEvent {

    /**
     * Tells whether the event is about a key.
     *
     * @param key the key
     * @return true if it matches
     */
    public boolean concerns(PlayerDataKey<?> key) {
        return key.scope() == scope && key.namespace().equals(namespace) && key.name().equals(name);
    }
}
