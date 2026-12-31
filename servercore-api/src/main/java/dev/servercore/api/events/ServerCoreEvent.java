package dev.servercore.api.events;

/**
 * Marker for events of the ServerCore event bus. An event that implements only this interface stays on the
 * server where it was published. See {@link NetworkEvent} for events that travel.
 *
 * <p>ServerCore events are independent of Bukkit and Velocity events. Events must be immutable; records work
 * best.
 */
public interface ServerCoreEvent {
}
