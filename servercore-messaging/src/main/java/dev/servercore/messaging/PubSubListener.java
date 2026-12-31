package dev.servercore.messaging;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import redis.clients.jedis.BinaryJedisPubSub;

/** Holds the single Pub/Sub connection of a server and reconnects it for as long as the server runs. */
final class PubSubListener implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(PubSubListener.class);
    private static final Duration PING_INTERVAL = Duration.ofSeconds(10);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(5);

    /** One Redis channel with everybody who listens to it. */
    private static final class Topic {
        final List<Consumer<byte[]>> receivers = new CopyOnWriteArrayList<>();
        final CompletableFuture<Void> ready = new CompletableFuture<>();
    }

    private final RedisConnection redis;
    private final byte[] controlKey;
    private final Map<ByteBuffer, Topic> topics = new ConcurrentHashMap<>();
    /** Guards {@link #current}, {@link #requested} and all writes to the subscribed connection. */
    /** Not a monitor: until Java 24 a virtual thread that waits inside of one blocks its carrier thread. */
    private final ReentrantLock lock = new ReentrantLock();
    private final Set<ByteBuffer> requested = new java.util.HashSet<>();
    private BinaryJedisPubSub current;
    private volatile boolean closed;
    private final Thread reader;
    private final Thread pinger;

    PubSubListener(RedisConnection redis) {
        this.redis = redis;
        // Keeps the connection in subscriber mode while there are no other subscriptions.
        this.controlKey = redis.key("control", "keepalive").getBytes(StandardCharsets.UTF_8);
        this.reader = Thread.ofVirtual().name("servercore-pubsub").start(this::run);
        this.pinger = Thread.ofVirtual().name("servercore-pubsub-ping").start(this::ping);
    }

    /** Adds a receiver. The result completes when Redis has confirmed the subscription. */
    CompletableFuture<Void> add(byte[] key, Consumer<byte[]> receiver) {
        Topic topic;
        lock.lock();
        try {
            topic = topics.computeIfAbsent(ByteBuffer.wrap(key), ignored -> new Topic());
            topic.receivers.add(receiver);
            reconcile();
        } finally {
            lock.unlock();
        }
        return topic.ready.copy();
    }

    void remove(byte[] key, Consumer<byte[]> receiver) {
        lock.lock();
        try {
            ByteBuffer name = ByteBuffer.wrap(key);
            Topic topic = topics.get(name);
            if (topic == null || !topic.receivers.remove(receiver) || !topic.receivers.isEmpty()) {
                return;
            }
            topics.remove(name);
            topic.ready.completeExceptionally(new ServerCoreException(ErrorCode.CLOSED, "The subscription was closed"));
            if (requested.remove(name) && current != null) {
                write(() -> current.unsubscribe(key));
            }
        } finally {
            lock.unlock();
        }
    }

    /** Asks for all channels that the current connection does not have yet. */
    private void reconcile() {
        if (current == null) {
            return;
        }
        for (ByteBuffer name : topics.keySet()) {
            if (requested.add(name)) {
                write(() -> current.subscribe(name.array()));
            }
        }
    }

    private void write(Runnable command) {
        try {
            command.run();
        } catch (RuntimeException e) {
            // The reader notices the broken connection and subscribes to everything again.
            LOGGER.debug("Pub/Sub command failed", e);
        }
    }

    private void run() {
        long backoff = 100;
        while (!closed) {
            long start = System.nanoTime();
            try {
                redis.blocking().subscribe(new Receiver(), controlKey);
            } catch (RuntimeException e) {
                if (!closed) {
                    LOGGER.warn("Lost the Pub/Sub connection, reconnecting: {}", RedisConnection.translate(e).getMessage());
                }
            } finally {
                lock.lock();
                try {
                    current = null;
                    requested.clear();
                } finally {
                    lock.unlock();
                }
            }
            if (System.nanoTime() - start > MAX_BACKOFF.toNanos()) {
                backoff = 100;
            }
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException e) {
                return;
            }
            backoff = Math.min(backoff * 2, MAX_BACKOFF.toMillis());
        }
    }

    /** Creates traffic, so that a silently dropped connection runs into the read timeout. */
    private void ping() {
        try {
            while (!closed) {
                Thread.sleep(PING_INTERVAL);
                lock.lock();
                try {
                    if (current != null) {
                        write(() -> current.ping());
                    }
                } finally {
                    lock.unlock();
                }
            }
        } catch (InterruptedException e) {
            LOGGER.debug("Pub/Sub ping stopped");
        }
    }

    @Override
    public void close() {
        closed = true;
        pinger.interrupt();
        lock.lock();
        try {
            if (current != null) {
                write(() -> current.unsubscribe());
            }
        } finally {
            lock.unlock();
        }
        try {
            if (!reader.join(Duration.ofSeconds(2))) {
                reader.interrupt();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private final class Receiver extends BinaryJedisPubSub {

        @Override
        public void onSubscribe(byte[] channel, int subscribed) {
            if (java.util.Arrays.equals(channel, controlKey)) {
                lock.lock();
                try {
                    current = this;
                    reconcile();
                } finally {
                    lock.unlock();
                }
                if (closed) {
                    write(this::unsubscribe);
                }
                return;
            }
            Topic topic = topics.get(ByteBuffer.wrap(channel));
            if (topic != null) {
                topic.ready.complete(null);
            }
        }

        @Override
        public void onMessage(byte[] channel, byte[] message) {
            Topic topic = topics.get(ByteBuffer.wrap(channel));
            if (topic != null) {
                topic.receivers.forEach(receiver -> receiver.accept(message));
            }
        }
    }
}
