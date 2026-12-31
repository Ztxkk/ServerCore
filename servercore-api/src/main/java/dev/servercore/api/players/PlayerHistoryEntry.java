package dev.servercore.api.players;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * A past or current session.
 *
 * @param sessionId   the session ID
 * @param name        the name used at that time
 * @param proxy       ID of the proxy, if there was one
 * @param lastServer  the last server of the session
 * @param connectedAt start of the session
 * @param endedAt     end of the session, or empty while it is active
 */
public record PlayerHistoryEntry(UUID sessionId, String name, Optional<String> proxy, Optional<String> lastServer,
        Instant connectedAt, Optional<Instant> endedAt) {
}
