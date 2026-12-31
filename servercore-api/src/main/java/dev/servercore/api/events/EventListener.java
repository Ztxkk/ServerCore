package dev.servercore.api.events;

/**
 * Handles events. Called on a ServerCore worker thread.
 *
 * @param <E> the event class
 */
@FunctionalInterface
public interface EventListener<E extends ServerCoreEvent> {

    /**
     * Handles one event.
     *
     * @param event   the event
     * @param context where it came from
     * @throws Exception to report a failure. Other listeners still run. A durable network event is delivered
     *                   to all listeners again.
     */
    void onEvent(E event, EventContext context) throws Exception;
}
