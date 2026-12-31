package dev.servercore.api.events;

import dev.servercore.api.Registration;
import dev.servercore.api.messaging.Subscription;
import java.util.concurrent.CompletableFuture;

/**
 * Event bus with a clear border: {@link #publish} stays on this server, {@link #broadcast} reaches the whole
 * network.
 */
public interface Events {

    /**
     * Calls the listeners of this server.
     *
     * @param event the event
     * @return completes when all listeners have run; fails with {@code INTERNAL} if at least one of them threw
     */
    CompletableFuture<Void> publish(ServerCoreEvent event);

    /**
     * Calls the listeners of this server and of every other server. The event class must be registered.
     *
     * @param event the event
     * @return completes when Redis has accepted the event. Local listener failures are logged, not reported
     *         here.
     */
    CompletableFuture<Void> broadcast(NetworkEvent event);

    /**
     * Makes an event class known, so that it can be sent and received.
     *
     * @param type the description
     * @return stops receiving the event when closed. Events that are sent before {@link Subscription#ready} has
     *         completed for the first time may be missed, even durable ones.
     */
    Subscription register(NetworkEventType<?> type);

    /**
     * Listens with {@link EventPriority#NORMAL}.
     *
     * @param type     the event class or a common supertype
     * @param listener the listener
     * @param <E>      the event class
     * @return removes the listener when closed
     */
    default <E extends ServerCoreEvent> Registration subscribe(Class<E> type, EventListener<? super E> listener) {
        return subscribe(type, EventPriority.NORMAL, listener);
    }

    /**
     * Listens for events of a class and its subclasses.
     *
     * @param type     the event class or a common supertype
     * @param priority the priority
     * @param listener the listener
     * @param <E>      the event class
     * @return removes the listener when closed
     */
    <E extends ServerCoreEvent> Registration subscribe(Class<E> type, EventPriority priority,
            EventListener<? super E> listener);
}
