package dev.servercore.api.servers;

import dev.servercore.api.events.ServerCoreEvent;
import java.util.Optional;

/**
 * Published locally when this server notices that a network member appeared or changed its state. Every server
 * notices it on its own, usually within one heartbeat interval.
 *
 * @param server   the server with its new state
 * @param previous the state before, or empty if the server was not known
 */
public record ServerStatusChangedEvent(ServerInfo server, Optional<ServerStatus> previous) implements ServerCoreEvent {
}
