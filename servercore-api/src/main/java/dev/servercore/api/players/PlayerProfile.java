package dev.servercore.api.players;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistent identity of a player.
 *
 * @param uuid       the player
 * @param name       last known name
 * @param firstSeen  first connection
 * @param lastSeen   last connection or disconnection
 * @param lastServer ID of the server the player was on last
 */
public record PlayerProfile(UUID uuid, String name, Instant firstSeen, Instant lastSeen, Optional<String> lastServer) {
}
