package dev.servercore.core;

import dev.servercore.api.Registration;
import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.events.EventListener;
import dev.servercore.api.events.EventPriority;
import dev.servercore.api.events.Events;
import dev.servercore.api.events.NetworkEvent;
import dev.servercore.api.events.NetworkEventType;
import dev.servercore.api.events.ServerCoreEvent;
import dev.servercore.api.extensions.ExtensionContext;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.Messaging;
import dev.servercore.api.messaging.PublishReceipt;
import dev.servercore.api.messaging.ReceivedMessage;
import dev.servercore.api.messaging.SubscribeOptions;
import dev.servercore.api.messaging.Subscription;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.Function;
import org.slf4j.LoggerFactory;

/** Context of one extension. Closes everything that the extension has registered through it. */
final class ExtensionScope implements ExtensionContext, AutoCloseable {

    private final ServerCoreApi api;
    private final String id;
    private final Path dataDirectory;
    private final ConcurrentLinkedDeque<AutoCloseable> resources = new ConcurrentLinkedDeque<>();
    private final Messaging messaging = new ScopedMessaging();
    private final Events events = new ScopedEvents();

    ExtensionScope(ServerCoreApi api, String id, Path dataDirectory) {
        this.api = api;
        this.id = id;
        this.dataDirectory = dataDirectory;
    }

    @Override
    public ServerCoreApi api() {
        return api;
    }

    @Override
    public Messaging messaging() {
        return messaging;
    }

    @Override
    public Events events() {
        return events;
    }

    @Override
    public System.Logger logger() {
        return new ExtensionLogger("servercore.extension." + id);
    }

    @Override
    public Path dataDirectory() {
        return dataDirectory;
    }

    @Override
    public <C extends AutoCloseable> C own(C resource) {
        resources.push(resource);
        return resource;
    }

    @Override
    public void close() {
        for (AutoCloseable resource = resources.poll(); resource != null; resource = resources.poll()) {
            try {
                resource.close();
            } catch (Exception e) {
                LoggerFactory.getLogger(ExtensionScope.class).error("Extension '{}' failed to close a resource", id, e);
            }
        }
    }

    private final class ScopedMessaging implements Messaging {

        @Override
        public Registration register(MessageChannel<?> channel) {
            return own(api.messaging().register(channel));
        }

        @Override
        public <T> CompletableFuture<PublishReceipt> publish(MessageChannel<T> channel, T payload) {
            return api.messaging().publish(channel, payload);
        }

        @Override
        public CompletableFuture<PublishReceipt> publish(String channel, Object payload) {
            return api.messaging().publish(channel, payload);
        }

        @Override
        public <T> CompletableFuture<PublishReceipt> publishTo(String serverId, MessageChannel<T> channel, T payload) {
            return api.messaging().publishTo(serverId, channel, payload);
        }

        @Override
        public <T> Subscription subscribeAsync(MessageChannel<T> channel, SubscribeOptions options,
                Function<ReceivedMessage<T>, ? extends CompletionStage<?>> handler) {
            return own(api.messaging().subscribeAsync(channel, options, handler));
        }
    }

    private final class ScopedEvents implements Events {

        @Override
        public CompletableFuture<Void> publish(ServerCoreEvent event) {
            return api.events().publish(event);
        }

        @Override
        public CompletableFuture<Void> broadcast(NetworkEvent event) {
            return api.events().broadcast(event);
        }

        @Override
        public Subscription register(NetworkEventType<?> type) {
            return own(api.events().register(type));
        }

        @Override
        public <E extends ServerCoreEvent> Registration subscribe(Class<E> type, EventPriority priority,
                EventListener<? super E> listener) {
            return own(api.events().subscribe(type, priority, listener));
        }
    }
}
