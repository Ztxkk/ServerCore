package dev.servercore.api.players;

import dev.servercore.api.events.NetworkEvent;
import java.util.Objects;
import java.util.Optional;

/**
 * Broadcast when a player joins the network, reaches a server or leaves the network. Delivery is transient. The
 * events of a session arrive in the order in which they happened.
 *
 * <p>There is no {@link Change#DISCONNECTED} event if the owner of the session crashes. The session then expires
 * within a minute.
 *
 * @param change         what happened
 * @param session        the session after the change
 * @param previousServer for {@link Change#SWITCHED_SERVER}: the server before, or empty if it is the first one
 */
public record PlayerSessionEvent(Change change, PlayerSession session, Optional<String> previousServer)
        implements NetworkEvent {

    public PlayerSessionEvent {
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(previousServer, "previousServer");
    }

    /** What happened to the session. */
    public enum Change {
        /** The player joined the network. */
        CONNECTED,
        /** The player reached a server through a proxy. */
        SWITCHED_SERVER,
        /** The player left the network. */
        DISCONNECTED
    }
}
