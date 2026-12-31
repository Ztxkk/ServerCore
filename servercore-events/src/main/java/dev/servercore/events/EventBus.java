package dev.servercore.events;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.Registration;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.events.EventContext;
import dev.servercore.api.events.EventListener;
import dev.servercore.api.events.EventPriority;
import dev.servercore.api.events.Events;
import dev.servercore.api.events.NetworkEvent;
import dev.servercore.api.events.NetworkEventType;
import dev.servercore.api.events.ServerCoreEvent;
import dev.servercore.api.messaging.Delivery;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.Messaging;
import dev.servercore.api.messaging.PublishReceipt;
import dev.servercore.api.messaging.Subscription;
import dev.servercore.common.BoundedExecutor;
import dev.servercore.common.KeyedSequencer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Event bus. Events of the same class are handled in the order of publication, different classes in parallel. */
public final class EventBus implements Events, AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(EventBus.class);
    private static final int MAX_PENDING = 10_000;

    private record Listener<E extends ServerCoreEvent>(Class<E> type, EventPriority priority,
            EventListener<? super E> target) {

        void call(ServerCoreEvent event, EventContext context) throws Exception {
            target.onEvent(type.cast(event), context);
        }
    }

    private record NetworkType<E extends NetworkEvent>(MessageChannel<E> channel, Subscription subscription) {

        CompletableFuture<PublishReceipt> send(Messaging messaging, NetworkEvent event) {
            return messaging.publish(channel, channel.type().cast(event));
        }
    }

    private final String selfId;
    private final Messaging messaging;
    private final BoundedExecutor executor = new BoundedExecutor("events", MAX_PENDING, Duration.ofSeconds(5),
            failure -> new ServerCoreException(ErrorCode.INTERNAL, "Event dispatch failed", failure));
    private final KeyedSequencer<Class<?>> sequencer = new KeyedSequencer<>();
    private final AtomicInteger pending = new AtomicInteger();
    private final Map<Class<?>, NetworkType<?>> networkTypes = new ConcurrentHashMap<>();
    /** Sorted by priority. Replaced as a whole under the lock of this object, read without it. */
    private volatile List<Listener<?>> listeners = List.of();

    public EventBus(String selfId, Messaging messaging) {
        this.selfId = selfId;
        this.messaging = messaging;
    }

    @Override
    public CompletableFuture<Void> publish(ServerCoreEvent event) {
        return enqueue(event, new EventContext(selfId, false, UUID.randomUUID()));
    }

    private CompletableFuture<Void> enqueue(ServerCoreEvent event, EventContext context) {
        Objects.requireNonNull(event, "event");
        if (pending.incrementAndGet() > MAX_PENDING) {
            pending.decrementAndGet();
            return CompletableFuture.failedFuture(new ServerCoreException(ErrorCode.OVERLOADED, "Too many pending events"));
        }
        return sequencer.submit(event.getClass(), () -> executor.submit(() -> {
            dispatch(event, context);
            return (Void) null;
        })).whenComplete((ignored, failure) -> pending.decrementAndGet());
    }

    /** Calls every listener, then reports the first failure. */
    private void dispatch(ServerCoreEvent event, EventContext context) {
        Throwable firstFailure = null;
        for (Listener<?> listener : listeners) {
            if (!listener.type.isInstance(event)) {
                continue;
            }
            try {
                listener.call(event, context);
                // codeforge:ignore CF-R0302 -- a broken plugin must not stop the other listeners, the caller gets the failure
            } catch (Throwable e) {
                LOGGER.error("A listener for {} failed", event.getClass().getName(), e);
                firstFailure = firstFailure == null ? e : firstFailure;
            }
        }
        if (firstFailure != null) {
            throw new ServerCoreException(ErrorCode.INTERNAL, "A listener for " + event.getClass().getSimpleName() + " failed",
                    firstFailure);
        }
    }

    @Override
    public CompletableFuture<Void> broadcast(NetworkEvent event) {
        NetworkType<?> type = networkTypes.get(event.getClass());
        if (type == null) {
            return CompletableFuture.failedFuture(new ServerCoreException(ErrorCode.NOT_FOUND,
                    event.getClass().getName() + " is not registered as a network event"));
        }
        CompletableFuture<PublishReceipt> sent = type.send(messaging, event);
        // Local listeners get the event even if Redis is down.
        sent.whenComplete((receipt, failure) ->
                enqueue(event, new EventContext(selfId, false, failure == null ? receipt.messageId() : UUID.randomUUID())));
        return sent.thenApply(receipt -> null);
    }

    @Override
    public Subscription register(NetworkEventType<?> type) {
        return registerTyped(type);
    }

    private <E extends NetworkEvent> Subscription registerTyped(NetworkEventType<E> type) {
        MessageChannel<E> plain = MessageChannel.of("event." + type.name(), type.type()).withVersion(type.version());
        MessageChannel<E> channel = type.delivery() == Delivery.DURABLE ? plain.durable() : plain;
        synchronized (this) {
            if (networkTypes.containsKey(type.type())) {
                throw new ServerCoreException(ErrorCode.CONFLICT, type.type().getName() + " is already registered");
            }
            // Runs on the thread of the subscription. A failure makes a durable message come again.
            Subscription subscription = messaging.subscribe(channel, message -> dispatch(message.payload(),
                    new EventContext(message.source(), true, message.id())));
            networkTypes.put(type.type(), new NetworkType<>(channel, subscription));
            return new Subscription() {
                @Override
                public CompletableFuture<Void> ready() {
                    return subscription.ready();
                }

                @Override
                public void close() {
                    networkTypes.computeIfPresent(type.type(),
                            (key, current) -> current.subscription == subscription ? null : current);
                    subscription.close();
                }
            };
        }
    }

    @Override
    public <E extends ServerCoreEvent> Registration subscribe(Class<E> type, EventPriority priority,
            EventListener<? super E> listener) {
        Listener<E> entry = new Listener<>(type, Objects.requireNonNull(priority), Objects.requireNonNull(listener));
        synchronized (this) {
            List<Listener<?>> changed = new ArrayList<>(listeners);
            changed.add(entry);
            // The sort is stable, so listeners with the same priority keep their order.
            changed.sort(Comparator.comparing(Listener::priority));
            listeners = List.copyOf(changed);
        }
        return () -> {
            synchronized (this) {
                listeners = listeners.stream().filter(other -> other != entry).toList();
            }
        };
    }

    /** Finishes the events that were published so far. */
    @Override
    public void close() {
        networkTypes.values().forEach(type -> type.subscription.close());
        try {
            sequencer.idle().get(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            LOGGER.warn("Some event listeners did not finish in time");
        }
        executor.close();
    }
}
