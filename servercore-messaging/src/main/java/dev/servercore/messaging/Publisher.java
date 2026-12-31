package dev.servercore.messaging;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.messaging.PublishReceipt;
import dev.servercore.api.messaging.RetryPolicy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import redis.clients.jedis.Response;
import redis.clients.jedis.exceptions.JedisConnectionException;
import redis.clients.jedis.exceptions.JedisException;
import redis.clients.jedis.params.XAddParams;

/**
 * Sends messages from a bounded queue on a single thread. Everything that waits is sent in one pipeline, so the
 * throughput does not depend on the round trip time and the order is kept.
 */
final class Publisher implements AutoCloseable {

    static final byte[] DATA_FIELD = "d".getBytes(StandardCharsets.UTF_8);

    private static final Logger LOGGER = LoggerFactory.getLogger(Publisher.class);
    private static final int MAX_BATCH = 256;
    private static final Duration DRAIN_LIMIT = Duration.ofSeconds(5);

    record Outgoing(UUID id, byte[] key, boolean durable, byte[] data, CompletableFuture<PublishReceipt> result) {
    }

    private final RedisConnection redis;
    private final MessagingStats stats;
    private final long streamLength;
    private final BlockingQueue<Outgoing> queue;
    private final Thread thread;
    private volatile boolean closed;

    Publisher(RedisConnection redis, MessagingSettings settings, MessagingStats stats) {
        this.redis = redis;
        this.stats = stats;
        this.streamLength = settings.streamLength();
        this.queue = new ArrayBlockingQueue<>(settings.publishQueue());
        this.thread = Thread.ofVirtual().name("servercore-publisher").start(this::run);
    }

    CompletableFuture<PublishReceipt> send(Outgoing message) {
        if (closed) {
            return fail(message, ErrorCode.CLOSED, "Messaging is closed", null);
        }
        if (!queue.offer(message)) {
            return fail(message, ErrorCode.OVERLOADED, "The outgoing message queue is full", null);
        }
        if (closed && !thread.isAlive() && queue.remove(message)) {
            return fail(message, ErrorCode.CLOSED, "Messaging is closed", null);
        }
        return message.result;
    }

    private CompletableFuture<PublishReceipt> fail(Outgoing message, ErrorCode code, String text, Throwable cause) {
        stats.publishFailed.increment();
        message.result.completeExceptionally(new ServerCoreException(code, text, cause));
        return message.result;
    }

    private void run() {
        List<Outgoing> batch = new ArrayList<>(MAX_BATCH);
        try {
            while (!closed || !queue.isEmpty()) {
                Outgoing first = queue.poll(100, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                batch.add(first);
                queue.drainTo(batch, MAX_BATCH - 1);
                sendBatch(batch);
                batch.clear();
            }
        } catch (InterruptedException e) {
            LOGGER.debug("Publisher interrupted");
        } finally {
            batch.forEach(message -> fail(message, ErrorCode.CLOSED, "Messaging was closed before the message was sent", null));
            for (Outgoing message = queue.poll(); message != null; message = queue.poll()) {
                fail(message, ErrorCode.CLOSED, "Messaging was closed before the message was sent", null);
            }
        }
    }

    private void sendBatch(List<Outgoing> batch) throws InterruptedException {
        RetryPolicy retry = RetryPolicy.DEFAULT;
        for (int attempt = 1; ; attempt++) {
            try {
                sendOnce(batch);
                return;
            } catch (JedisException e) {
                // After a lost connection nobody knows which messages arrived. They are sent again; receivers
                // recognize the message ID.
                boolean retryable = e instanceof JedisConnectionException && attempt < retry.maxAttempts() && !closed;
                if (!retryable) {
                    ServerCoreException reason = RedisConnection.translate(e);
                    batch.stream().filter(message -> !message.result.isDone())
                            .forEach(message -> fail(message, reason.code(), reason.getMessage(), e));
                    return;
                }
                Thread.sleep(retry.backoffAfter(attempt));
            }
        }
    }

    private void sendOnce(List<Outgoing> batch) {
        List<Response<?>> responses = new ArrayList<>(batch.size());
        try (var pipeline = redis.commands().pipelined()) {
            for (Outgoing message : batch) {
                responses.add(message.durable
                        ? pipeline.xadd(message.key, XAddParams.xAddParams().maxLen(streamLength).approximateTrimming(),
                                Map.of(DATA_FIELD, message.data))
                        : pipeline.publish(message.key, message.data));
            }
            pipeline.sync();
        }
        for (int i = 0; i < batch.size(); i++) {
            Outgoing message = batch.get(i);
            try {
                Object reply = responses.get(i).get();
                stats.published.increment();
                message.result.complete(new PublishReceipt(message.id, reply instanceof Long receivers ? receivers : -1));
            } catch (JedisException e) {
                ServerCoreException reason = RedisConnection.translate(e);
                fail(message, reason.code(), reason.getMessage(), e);
            }
        }
    }

    /** Sends what is queued and then stops. */
    @Override
    public void close() {
        closed = true;
        try {
            if (!thread.join(DRAIN_LIMIT)) {
                thread.interrupt();
                thread.join(Duration.ofSeconds(1));
            }
        } catch (InterruptedException e) {
            thread.interrupt();
            Thread.currentThread().interrupt();
        }
    }
}
