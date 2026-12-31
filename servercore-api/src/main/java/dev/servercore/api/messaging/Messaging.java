package dev.servercore.api.messaging;

import dev.servercore.api.Registration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Typed messaging between servers.
 *
 * <p>Messages are signed on sending. Unsigned, forged, expired and malformed messages are dropped before any
 * handler sees them.
 *
 * <p>Each subscription handles its messages one after another on a virtual thread, so a handler may block. A
 * transient subscription drops new messages while its queue is full. A durable subscription stops reading
 * instead, and Redis keeps the messages.
 */
public interface Messaging {

    /**
     * Registers a channel, so that it can be used by name.
     *
     * @param channel the channel
     * @return removes the channel when closed
     * @throws dev.servercore.api.ServerCoreException with {@code CONFLICT} if the name is taken
     */
    Registration register(MessageChannel<?> channel);

    /**
     * Sends a message to all subscribers of a channel.
     *
     * @param channel the channel
     * @param payload the payload
     * @param <T>     the payload type
     * @return completes when Redis has accepted the message; fails with {@code OVERLOADED} if the outgoing
     *         queue is full and with {@code UNAVAILABLE} if Redis cannot be reached
     */
    <T> CompletableFuture<PublishReceipt> publish(MessageChannel<T> channel, T payload);

    /**
     * Sends a message on a registered channel.
     *
     * @param channel name of a channel passed to {@link #register}
     * @param payload the payload; it must be an instance of the type of the channel
     * @return see {@link #publish(MessageChannel, Object)}
     */
    CompletableFuture<PublishReceipt> publish(String channel, Object payload);

    /**
     * Sends a message to a single server. Subscriptions with a shared group see it regardless of the target.
     *
     * @param serverId the receiving server
     * @param channel  the channel
     * @param payload  the payload
     * @param <T>      the payload type
     * @return see {@link #publish(MessageChannel, Object)}
     */
    <T> CompletableFuture<PublishReceipt> publishTo(String serverId, MessageChannel<T> channel, T payload);

    /**
     * Subscribes with {@link SubscribeOptions#DEFAULT}.
     *
     * @param channel the channel
     * @param handler called for every message
     * @param <T>     the payload type
     * @return the subscription
     */
    default <T> Subscription subscribe(MessageChannel<T> channel, Consumer<ReceivedMessage<T>> handler) {
        return subscribe(channel, SubscribeOptions.DEFAULT, handler);
    }

    /**
     * Subscribes to a channel. On a durable channel a message counts as handled when the handler returns. If
     * the handler throws, the message is retried.
     *
     * @param channel the channel
     * @param options the options
     * @param handler called for every message
     * @param <T>     the payload type
     * @return the subscription
     */
    default <T> Subscription subscribe(MessageChannel<T> channel, SubscribeOptions options,
            Consumer<ReceivedMessage<T>> handler) {
        return subscribeAsync(channel, options, message -> {
            handler.accept(message);
            return CompletableFuture.completedFuture(null);
        });
    }

    /**
     * Subscribes with a handler that finishes later. The next message is delivered when the returned stage has
     * completed.
     *
     * @param channel the channel
     * @param options the options
     * @param handler called for every message
     * @param <T>     the payload type
     * @return the subscription
     */
    <T> Subscription subscribeAsync(MessageChannel<T> channel, SubscribeOptions options,
            Function<ReceivedMessage<T>, ? extends CompletionStage<?>> handler);
}
