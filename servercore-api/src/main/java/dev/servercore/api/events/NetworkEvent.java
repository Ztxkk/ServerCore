package dev.servercore.api.events;

/**
 * Marker for events that can be broadcast to all servers. Register a {@link NetworkEventType} for each such
 * class on every server that sends or receives it.
 */
public interface NetworkEvent extends ServerCoreEvent {
}
