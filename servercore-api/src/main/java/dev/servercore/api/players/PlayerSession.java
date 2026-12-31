package dev.servercore.api.players;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * A live connection to the network.
 *
 * @param id          unique session ID
 * @param uuid        the player
 * @param name        the name used for this connection
 * @param proxy       ID of the proxy, or empty if the player joined a server directly
 * @param server      ID of the current server, or empty while the player is still connecting
 * @param connectedAt start of the session
 */
public record PlayerSession(UUID id, UUID uuid, String name, Optional<String> proxy, Optional<String> server,
        Instant connectedAt) {
}
