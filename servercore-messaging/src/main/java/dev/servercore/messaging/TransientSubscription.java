package dev.servercore.messaging;

import dev.servercore.api.ServerCoreException;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.ReceivedMessage;
import dev.servercore.api.messaging.SubscribeOptions;
import dev.servercore.api.messaging.Subscription;
import dev.servercore.common.Futures;
import dev.servercore.common.RateLimitedLogger;
import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

/** Handles messages of a Pub/Sub channel from a bounded queue. */
final class TransientSubscription<T> implements Subscription {

    private final RedisMessaging messaging;
    private final MessageChannel<T> channel;
    private final SubscribeOptions options;
    private final Function<ReceivedMessage<T>, ? extends CompletionStage<?>> handler;
    private final Consumer<Subscription> onClose;
    private final BlockingQueue<byte[]> queue;
    private final RateLimitedLogger overflow = new RateLimitedLogger(RedisMessaging.LOGGER);
    private final Consumer<byte[]> receiver = this::enqueue;
    private final CompletableFuture<Void> ready;
    private final Thread worker;

    TransientSubscription(RedisMessaging messaging, MessageChannel<T> channel, SubscribeOptions options,
            Function<ReceivedMessage<T>, ? extends CompletionStage<?>> handler, Consumer<Subscription> onClose) {
        this.messaging = messaging;
        this.channel = channel;
        this.options = options;
        this.handler = handler;
        this.onClose = onClose;
        this.queue = new ArrayBlockingQueue<>(messaging.settings.subscriberQueue());
        this.worker = Thread.ofVirtual().name("servercore-sub-" + channel.name()).start(this::run);
        this.ready = messaging.pubSub.add(messaging.key(channel), receiver);
    }

    /** Runs on the Pub/Sub thread and must never block it. */
    private void enqueue(byte[] data) {
        if (!queue.offer(data)) {
            messaging.stats.dropped.increment();
            overflow.warn("Dropped a message on channel '" + channel.name() + "': the handler is too slow");
        }
    }

    private void run() {
        RecentIds recent = new RecentIds();
        try {
            while (true) {
                byte[] data = queue.take();
                try {
                    handle(data, recent);
                } catch (ServerCoreException e) {
                    messaging.reject(channel, e);
                }
            }
        } catch (InterruptedException e) {
            RedisMessaging.LOGGER.debug("Subscription to {} ended", channel.name());
        }
    }

    private void handle(byte[] data, RecentIds recent) throws InterruptedException {
        Envelope envelope = messaging.verify(channel, data);
        // shortcut: every server receives and verifies targeted messages, switch to one Redis channel per target
        // when targeted traffic dominates.
        if (envelope.source().equals(messaging.selfId) && !options.receiveOwn()
                || !envelope.target().isEmpty() && !envelope.target().equals(messaging.selfId)) {
            return;
        }
        if (recent.contains(envelope.id())) {
            messaging.stats.duplicates.increment();
            return;
        }
        recent.add(envelope.id());
        T payload = messaging.decode(channel, envelope);
        try {
            handler.apply(new ReceivedMessage<>(channel.name(), envelope.id(), envelope.source(),
                    Instant.ofEpochMilli(envelope.sentAt()), payload, 1)).toCompletableFuture().get();
            messaging.stats.handled.increment();
        } catch (InterruptedException e) {
            throw e;
            // codeforge:ignore CF-R0302 -- a broken plugin must not end the subscription, the failure is logged
        } catch (Throwable e) {
            messaging.stats.handlerFailed.increment();
            RedisMessaging.LOGGER.error("A handler of channel '{}' failed", channel.name(), Futures.unwrap(e));
        }
    }

    @Override
    public CompletableFuture<Void> ready() {
        return ready.copy();
    }

    @Override
    public void close() {
        messaging.pubSub.remove(messaging.key(channel), receiver);
        worker.interrupt();
        onClose.accept(this);
    }
}
