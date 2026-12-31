package dev.servercore.sdk.testing;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.Registration;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.messaging.Delivery;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.Messaging;
import dev.servercore.api.messaging.PublishReceipt;
import dev.servercore.api.messaging.ReceivedMessage;
import dev.servercore.api.messaging.SubscribeOptions;
import dev.servercore.api.messaging.Subscription;
import dev.servercore.common.Json;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/** Messaging between the servers of a {@link TestNetwork}. */
final class TestMessaging implements Messaging, AutoCloseable {

    private final TestNetwork network;
    private final String selfId;
    private final Map<String, MessageChannel<?>> channels = new ConcurrentHashMap<>();
    private final List<TestSubscription<?>> subscriptions = new CopyOnWriteArrayList<>();

    TestMessaging(TestNetwork network, String selfId) {
        this.network = network;
        this.selfId = selfId;
    }

    @Override
    public Registration register(MessageChannel<?> channel) {
        if (channels.putIfAbsent(channel.name(), channel) != null) {
            throw new ServerCoreException(ErrorCode.CONFLICT, "Channel '" + channel.name() + "' is already registered");
        }
        return () -> channels.remove(channel.name(), channel);
    }

    @Override
    public <T> CompletableFuture<PublishReceipt> publish(MessageChannel<T> channel, T payload) {
        return send(channel, payload, null);
    }

    @Override
    @SuppressWarnings("unchecked")
    public CompletableFuture<PublishReceipt> publish(String name, Object payload) {
        MessageChannel<?> channel = channels.get(name);
        if (channel == null || !channel.type().isInstance(payload)) {
            return CompletableFuture.failedFuture(new ServerCoreException(channel == null ? ErrorCode.NOT_FOUND : ErrorCode.INVALID,
                    "Channel '" + name + "' is not registered for this payload"));
        }
        return send((MessageChannel<Object>) channel, payload, null);
    }

    @Override
    public <T> CompletableFuture<PublishReceipt> publishTo(String serverId, MessageChannel<T> channel, T payload) {
        return send(channel, payload, serverId);
    }

    private <T> CompletableFuture<PublishReceipt> send(MessageChannel<T> channel, T payload, String target) {
        byte[] data;
        try {
            data = channel.codec().isPresent() ? channel.codec().get().encode(payload)
                    : Json.write(payload).getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return CompletableFuture.failedFuture(new ServerCoreException(ErrorCode.INVALID, "Cannot encode the payload", e));
        }
        UUID id = UUID.randomUUID();
        Set<String> servedGroups = new HashSet<>();
        long receivers = 0;
        for (TestMessaging server : network.messaging) {
            for (TestSubscription<?> subscription : server.subscriptions) {
                if (subscription.accepts(channel, selfId, target)
                        && subscription.options.group().map(servedGroups::add).orElse(true)) {
                    subscription.deliver(id, selfId, data, channel.version());
                    receivers++;
                }
            }
        }
        return CompletableFuture.completedFuture(new PublishReceipt(id, channel.delivery() == Delivery.DURABLE ? -1 : receivers));
    }

    @Override
    public <T> Subscription subscribeAsync(MessageChannel<T> channel, SubscribeOptions options,
            Function<ReceivedMessage<T>, ? extends CompletionStage<?>> handler) {
        TestSubscription<T> subscription = new TestSubscription<>(channel, options, handler);
        subscriptions.add(subscription);
        return subscription;
    }

    @Override
    public void close() {
        subscriptions.forEach(TestSubscription::close);
    }

    private final class TestSubscription<T> implements Subscription {

        private final MessageChannel<T> channel;
        private final SubscribeOptions options;
        private final Function<ReceivedMessage<T>, ? extends CompletionStage<?>> handler;
        private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());

        TestSubscription(MessageChannel<T> channel, SubscribeOptions options,
                Function<ReceivedMessage<T>, ? extends CompletionStage<?>> handler) {
            this.channel = channel;
            this.options = options;
            this.handler = handler;
        }

        boolean accepts(MessageChannel<?> sent, String source, String target) {
            return sent.name().equals(channel.name()) && sent.delivery() == channel.delivery()
                    && sent.version() <= channel.version()
                    && (options.receiveOwn() || !source.equals(selfId))
                    && (target == null || options.group().isPresent() || target.equals(selfId));
        }

        void deliver(UUID id, String source, byte[] data, int version) {
            Instant sentAt = Instant.now();
            worker.execute(() -> {
                int attempts = channel.delivery() == Delivery.DURABLE ? options.retry().maxAttempts() : 1;
                for (int attempt = 1; attempt <= attempts; attempt++) {
                    try {
                        T payload = channel.codec().isPresent() ? channel.codec().get().decode(data, version)
                                : Json.read(new String(data, StandardCharsets.UTF_8), channel.type());
                        handler.apply(new ReceivedMessage<>(channel.name(), id, source, sentAt, payload, attempt))
                                .toCompletableFuture().get();
                        return;
                    } catch (InterruptedException e) {
                        return;
                    } catch (Exception e) {
                        System.getLogger(TestMessaging.class.getName()).log(System.Logger.Level.WARNING,
                                "A handler of channel '" + channel.name() + "' failed", e);
                    }
                }
            });
        }

        @Override
        public CompletableFuture<Void> ready() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void close() {
            subscriptions.remove(this);
            worker.shutdown();
        }
    }
}
