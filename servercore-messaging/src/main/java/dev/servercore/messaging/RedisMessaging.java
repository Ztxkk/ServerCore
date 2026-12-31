package dev.servercore.messaging;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.Registration;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.messaging.Delivery;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.MessageCodec;
import dev.servercore.api.messaging.Messaging;
import dev.servercore.api.messaging.PublishReceipt;
import dev.servercore.api.messaging.ReceivedMessage;
import dev.servercore.api.messaging.SubscribeOptions;
import dev.servercore.api.messaging.Subscription;
import dev.servercore.common.Json;
import dev.servercore.common.RateLimitedLogger;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Messaging on Redis Pub/Sub and Redis Streams. */
public final class RedisMessaging implements Messaging, AutoCloseable {

    static final Logger LOGGER = LoggerFactory.getLogger(RedisMessaging.class);

    final String selfId;
    final RedisConnection redis;
    final MessageAuthenticator authenticator;
    final MessagingSettings settings;
    final MessagingStats stats = new MessagingStats();
    final PubSubListener pubSub;
    final RateLimitedLogger rejections = new RateLimitedLogger(LOGGER);

    private final Publisher publisher;
    private final Map<String, MessageChannel<?>> channels = new ConcurrentHashMap<>();
    private final Set<Subscription> subscriptions = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    public RedisMessaging(String selfId, RedisConnection redis, MessageAuthenticator authenticator,
            MessagingSettings settings) {
        this.selfId = selfId;
        this.redis = redis;
        this.authenticator = authenticator;
        this.settings = settings;
        this.publisher = new Publisher(redis, settings, stats);
        this.pubSub = new PubSubListener(redis);
    }

    public MessagingStats stats() {
        return stats;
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
        return send(channel, payload, "");
    }

    @Override
    @SuppressWarnings("unchecked")
    public CompletableFuture<PublishReceipt> publish(String name, Object payload) {
        MessageChannel<?> channel = channels.get(name);
        if (channel == null) {
            return failed(ErrorCode.NOT_FOUND, "Channel '" + name + "' is not registered on this server");
        }
        if (!channel.type().isInstance(payload)) {
            return failed(ErrorCode.INVALID, "Channel '" + name + "' carries " + channel.type().getName());
        }
        return send((MessageChannel<Object>) channel, payload, "");
    }

    @Override
    public <T> CompletableFuture<PublishReceipt> publishTo(String serverId, MessageChannel<T> channel, T payload) {
        if (serverId.isEmpty()) {
            return failed(ErrorCode.INVALID, "The target server ID is empty");
        }
        return send(channel, payload, serverId);
    }

    private <T> CompletableFuture<PublishReceipt> send(MessageChannel<T> channel, T payload, String target) {
        Objects.requireNonNull(payload, "payload");
        byte[] data;
        try {
            data = codec(channel).encode(payload);
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e instanceof ServerCoreException known ? known
                    : new ServerCoreException(ErrorCode.INVALID, "Cannot encode the payload for " + channel, e));
        }
        if (data.length > settings.maxPayloadBytes()) {
            return failed(ErrorCode.INVALID, "The payload has " + data.length + " bytes, the limit is "
                    + settings.maxPayloadBytes());
        }
        Envelope envelope = Envelope.create(channel.name(), channel.version(), selfId, target, data);
        return publisher.send(new Publisher.Outgoing(envelope.id(), key(channel), channel.delivery() == Delivery.DURABLE,
                envelope.seal(authenticator), new CompletableFuture<>()));
    }

    private static CompletableFuture<PublishReceipt> failed(ErrorCode code, String message) {
        return CompletableFuture.failedFuture(new ServerCoreException(code, message));
    }

    byte[] key(MessageChannel<?> channel) {
        return redis.key(channel.delivery() == Delivery.DURABLE ? "stream" : "channel", channel.name())
                .getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public <T> Subscription subscribeAsync(MessageChannel<T> channel, SubscribeOptions options,
            Function<ReceivedMessage<T>, ? extends CompletionStage<?>> handler) {
        if (closed) {
            throw new ServerCoreException(ErrorCode.CLOSED, "Messaging is closed");
        }
        if (options.group().isPresent() && channel.delivery() == Delivery.TRANSIENT) {
            throw new ServerCoreException(ErrorCode.INVALID, "Only durable channels support shared groups");
        }
        Subscription subscription = channel.delivery() == Delivery.DURABLE
                ? new DurableSubscription<>(this, channel, options, handler, subscriptions::remove)
                : new TransientSubscription<>(this, channel, options, handler, subscriptions::remove);
        subscriptions.add(subscription);
        return subscription;
    }

    /** Opens an envelope and applies every rule that does not depend on the subscription. */
    Envelope verify(MessageChannel<?> channel, byte[] data) {
        if (data.length > settings.maxPayloadBytes() + 1024) {
            throw new ServerCoreException(ErrorCode.INVALID, "The message is too large");
        }
        Envelope envelope = Envelope.open(data, authenticator);
        if (!envelope.channel().equals(channel.name())) {
            throw new ServerCoreException(ErrorCode.UNAUTHORIZED, "The message was signed for another channel");
        }
        Set<String> senders = settings.allowedSenders().get(channel.name());
        if (senders != null && !senders.contains(envelope.source())) {
            throw new ServerCoreException(ErrorCode.UNAUTHORIZED, "The sender may not use this channel");
        }
        long age = System.currentTimeMillis() - envelope.sentAt();
        long maxAge = (channel.delivery() == Delivery.DURABLE ? settings.durableRetention() : settings.maxAge()).toMillis();
        if (age > maxAge || age < -settings.maxAge().toMillis()) {
            throw new ServerCoreException(ErrorCode.UNAUTHORIZED,
                    "The message is outside the accepted time window; check the clocks of the servers");
        }
        return envelope;
    }

    <T> T decode(MessageChannel<T> channel, Envelope envelope) {
        if (envelope.version() > channel.version()) {
            throw new ServerCoreException(ErrorCode.INVALID, "The message has version " + envelope.version()
                    + ", this server supports up to " + channel.version());
        }
        try {
            return Objects.requireNonNull(codec(channel).decode(envelope.payload(), envelope.version()), "decoded payload");
        } catch (ServerCoreException e) {
            throw e;
        } catch (Exception e) {
            throw new ServerCoreException(ErrorCode.INVALID, "The payload cannot be decoded", e);
        }
    }

    void reject(MessageChannel<?> channel, ServerCoreException reason) {
        stats.rejected.increment();
        rejections.warn("Rejected a message on channel '" + channel.name() + "': " + reason.getMessage());
    }

    private static <T> MessageCodec<T> codec(MessageChannel<T> channel) {
        return channel.codec().orElseGet(() -> new MessageCodec<>() {
            @Override
            public byte[] encode(T payload) {
                return Json.write(payload).getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public T decode(byte[] data, int version) {
                return Json.read(new String(data, StandardCharsets.UTF_8), channel.type());
            }
        });
    }

    /** Ends all subscriptions, then sends what is still queued. */
    @Override
    public void close() {
        closed = true;
        // Each one waits for its running handler, so they are closed side by side.
        try (var closers = Executors.newVirtualThreadPerTaskExecutor()) {
            subscriptions.forEach(subscription -> closers.execute(subscription::close));
        }
        pubSub.close();
        publisher.close();
    }
}
