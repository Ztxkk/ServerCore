package dev.servercore.admin;

import java.time.Instant;
import java.util.UUID;

/**
 * An entry of the event history. Values that do not apply to a kind are null.
 *
 * @param from status or server before the change
 * @param to   status or server after the change
 * @param user user of the dashboard who caused the event
 */
record AdminEvent(UUID id, Instant at, Kind kind, String server, UUID player, String playerName, String user, String from,
        String to) {

    enum Kind {
        SERVER_STATUS,
        PLAYER_CONNECTED,
        PLAYER_SWITCHED,
        PLAYER_DISCONNECTED,
        MAINTENANCE_ON,
        MAINTENANCE_OFF,
        LOGIN
    }

    static AdminEvent serverStatus(String server, String from, String to) {
        return new AdminEvent(UUID.randomUUID(), Instant.now(), Kind.SERVER_STATUS, server, null, null, null, from, to);
    }

    static AdminEvent player(Kind kind, String server, UUID player, String playerName, String from, String to) {
        return new AdminEvent(UUID.randomUUID(), Instant.now(), kind, server, player, playerName, null, from, to);
    }

    static AdminEvent user(Kind kind, String user, String server) {
        return new AdminEvent(UUID.randomUUID(), Instant.now(), kind, server, null, null, user, null, null);
    }
}
