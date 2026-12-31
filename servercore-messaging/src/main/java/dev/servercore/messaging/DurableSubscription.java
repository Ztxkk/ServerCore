package dev.servercore.messaging;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.ReceivedMessage;
import dev.servercore.api.messaging.SubscribeOptions;
import dev.servercore.api.messaging.Subscription;
import dev.servercore.common.Futures;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import redis.clients.jedis.StreamEntryID;
import redis.clients.jedis.exceptions.JedisDataException;
import redis.clients.jedis.params.XAddParams;
import redis.clients.jedis.params.XAutoClaimParams;
import redis.clients.jedis.params.XPendingParams;
import redis.clients.jedis.params.XReadGroupParams;
import redis.clients.jedis.resps.StreamPendingEntry;

/**
 * Handles messages of a stream one after another. A message is acknowledged after its handler has succeeded or
 * after it was copied to the dead-letter stream. Until then Redis keeps it, even if this server crashes.
 */
final class DurableSubscription<T> implements Subscription {

    private static final Logger LOGGER = RedisMessaging.LOGGER;
    private static final int BATCH = 32;
    private static final long FIRST_BACKOFF = 100;
    private static final int BLOCK_MILLIS = 1000;
    private static final long DEAD_LETTER_LENGTH = 10_000;
    private static final byte[] FIRST_ID = "0-0".getBytes(StandardCharsets.UTF_8);

    private final RedisMessaging messaging;
    private final MessageChannel<T> channel;
    private final SubscribeOptions options;
    private final Function<ReceivedMessage<T>, ? extends CompletionStage<?>> handler;
    private final Consumer<Subscription> onClose;
    private final byte[] stream;
    private final String streamName;
    private final String group;
    private final byte[] groupBytes;
    private final byte[] consumer;
    /** Shared groups take one message at a time, so that no message waits behind a slow handler of this server. */
    private final int batch;
    private final RecentIds handled = new RecentIds();
    /** Finished messages of the current batch that Redis does not know about yet. */
    private final List<byte[]> finished = new ArrayList<>();
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private final Thread worker;
    private volatile boolean closed;
    /** Milliseconds until the next attempt after a failure. Only used by the worker. */
    private long backoff = FIRST_BACKOFF;

    DurableSubscription(RedisMessaging messaging, MessageChannel<T> channel, SubscribeOptions options,
            Function<ReceivedMessage<T>, ? extends CompletionStage<?>> handler, Consumer<Subscription> onClose) {
        this.messaging = messaging;
        this.channel = channel;
        this.options = options;
        this.handler = handler;
        this.onClose = onClose;
        this.stream = messaging.key(channel);
        this.streamName = new String(stream, StandardCharsets.UTF_8);
        this.group = options.group().map(name -> "group:" + name).orElse("server:" + messaging.selfId);
        this.groupBytes = group.getBytes(StandardCharsets.UTF_8);
        this.consumer = messaging.selfId.getBytes(StandardCharsets.UTF_8);
        this.batch = options.group().isPresent() ? 1 : BATCH;
        this.worker = Thread.ofVirtual().name("servercore-sub-" + channel.name()).start(this::run);
    }

    private void run() {
        // A new group starts with the messages that arrive from now on.
        String startId = "$";
        while (!closed) {
            try {
                createGroup(startId);
                ready.complete(null);
                readUntilClosed();
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                if (closed) {
                    return;
                }
                if (e instanceof JedisDataException && String.valueOf(e.getMessage()).startsWith("NOGROUP")) {
                    // Redis lost its data. Everything in the new stream is unread.
                    startId = "0";
                    LOGGER.warn("The stream of channel '{}' was reset", channel.name());
                } else {
                    LOGGER.warn("Reading channel '{}' failed, trying again: {}", channel.name(),
                            RedisConnection.translate(e).getMessage());
                }
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException interrupted) {
                    return;
                }
                backoff = Math.min(backoff * 2, 5000);
            }
        }
    }

    private void readUntilClosed() throws InterruptedException {
        // Nobody else uses the group of this server, so what it holds is left over from the last run.
        recover(options.group().isPresent() ? messaging.settings.claimAfter() : Duration.ZERO);
        long nextRecovery = System.nanoTime() + messaging.settings.claimAfter().toNanos();
        while (!closed) {
            readNew();
            backoff = FIRST_BACKOFF;
            if (System.nanoTime() - nextRecovery >= 0) {
                recover(messaging.settings.claimAfter());
                nextRecovery = System.nanoTime() + messaging.settings.claimAfter().toNanos();
            }
        }
    }

    private void createGroup(String startId) {
        try {
            messaging.redis.commands().xgroupCreate(stream, groupBytes, startId.getBytes(StandardCharsets.UTF_8), true);
        } catch (JedisDataException e) {
            if (!String.valueOf(e.getMessage()).startsWith("BUSYGROUP")) {
                throw e;
            }
        }
    }

    private void readNew() throws InterruptedException {
        var result = messaging.redis.blocking().xreadGroupBinary(groupBytes, consumer,
                XReadGroupParams.xReadGroupParams().count(batch).block(BLOCK_MILLIS),
                Map.of(stream, StreamEntryID.XREADGROUP_UNDELIVERED_ENTRY));
        if (result == null) {
            return;
        }
        try {
            for (var streams : result) {
                for (var entry : streams.getValue()) {
                    process(entry.getID().toString(), entry.getFields(), 1);
                }
            }
        } finally {
            acknowledgeFinished();
        }
    }

    /** Takes over messages that were delivered but not acknowledged for a while. */
    private void recover(Duration idle) throws InterruptedException {
        byte[] cursor = FIRST_ID;
        do {
            List<Object> reply = messaging.redis.commands().xautoclaim(stream, groupBytes, consumer, idle.toMillis(), cursor,
                    XAutoClaimParams.xAutoClaimParams().count(batch));
            cursor = (byte[]) reply.get(0);
            try {
                for (Object item : (List<?>) reply.get(1)) {
                    processRecovered((List<?>) item);
                }
            } finally {
                acknowledgeFinished();
            }
        } while (!closed && !java.util.Arrays.equals(cursor, FIRST_ID));
    }

    private void processRecovered(List<?> entry) throws InterruptedException {
        String id = new String((byte[]) entry.get(0), StandardCharsets.UTF_8);
        List<?> flat = (List<?>) entry.get(1);
        Map<byte[], byte[]> fields = new HashMap<>();
        for (int i = 0; i + 1 < flat.size(); i += 2) {
            fields.put((byte[]) flat.get(i), (byte[]) flat.get(i + 1));
        }
        List<StreamPendingEntry> pending = messaging.redis.commands().xpending(streamName, group,
                XPendingParams.xPendingParams(id, id, 1));
        process(id, fields, pending.isEmpty() ? 1 : (int) pending.getFirst().getDeliveredTimes());
    }

    private void process(String id, Map<byte[], byte[]> fields, int delivery) throws InterruptedException {
        if (closed) {
            throw new InterruptedException();
        }
        byte[] data = fields.entrySet().stream().filter(field -> java.util.Arrays.equals(field.getKey(), Publisher.DATA_FIELD))
                .map(Map.Entry::getValue).findFirst().orElse(new byte[0]);
        Envelope envelope;
        try {
            envelope = messaging.verify(channel, data);
        } catch (ServerCoreException e) {
            // Not stored as a dead letter: an attacker must not be able to fill Redis with it.
            messaging.reject(channel, e);
            acknowledge(id);
            return;
        }
        boolean shared = options.group().isPresent();
        if (envelope.source().equals(messaging.selfId) && !options.receiveOwn()
                || !shared && !envelope.target().isEmpty() && !envelope.target().equals(messaging.selfId)) {
            acknowledge(id);
            return;
        }
        if (handled.contains(envelope.id())) {
            messaging.stats.duplicates.increment();
            acknowledge(id);
            return;
        }
        if (delivery > options.retry().maxAttempts()) {
            // Earlier deliveries never came to an end, so the handler may be what takes the server down.
            deadLetter(id, data, "Delivered " + delivery + " times without being acknowledged");
            return;
        }
        T payload;
        try {
            payload = messaging.decode(channel, envelope);
        } catch (ServerCoreException e) {
            messaging.reject(channel, e);
            deadLetter(id, data, e.getMessage());
            return;
        }
        if (!handle(id, data, envelope, payload, delivery)) {
            return;
        }
        messaging.stats.handled.increment();
        // Remembered before the acknowledgement: if that fails, the next delivery is recognized.
        handled.add(envelope.id());
        acknowledge(id);
    }

    /**
     * Calls the handler until it succeeds or all attempts are used up.
     *
     * @return whether it succeeded. Otherwise the message is a dead letter now.
     */
    private boolean handle(String id, byte[] data, Envelope envelope, T payload, int delivery) throws InterruptedException {
        for (int attempt = delivery; ; attempt++) {
            try {
                handler.apply(new ReceivedMessage<>(channel.name(), envelope.id(), envelope.source(),
                        Instant.ofEpochMilli(envelope.sentAt()), payload, attempt)).toCompletableFuture().get();
                return true;
            } catch (InterruptedException e) {
                throw e;
            } catch (Throwable e) {
                Throwable cause = Futures.unwrap(e);
                if (closed) {
                    throw new InterruptedException();
                }
                messaging.stats.handlerFailed.increment();
                if (attempt >= options.retry().maxAttempts()) {
                    LOGGER.error("A handler of channel '{}' failed {} times, moving message {} to the dead-letter stream",
                            channel.name(), attempt, envelope.id(), cause);
                    deadLetter(id, data, String.valueOf(cause));
                    return false;
                }
                LOGGER.warn("A handler of channel '{}' failed, attempt {} of {}: {}", channel.name(), attempt,
                        options.retry().maxAttempts(), String.valueOf(cause));
                messaging.stats.retried.increment();
                acknowledgeFinished();
                Thread.sleep(options.retry().backoffAfter(attempt));
            }
        }
    }

    private void acknowledge(String id) {
        finished.add(id.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Sends the acknowledgements of a batch in one command. A crash before it makes the messages of the batch come
     * again, which at-least-once delivery allows.
     */
    private void acknowledgeFinished() {
        if (finished.isEmpty()) {
            return;
        }
        // An interrupted virtual thread cannot use a socket, so the flag is set aside for the command.
        boolean interrupted = Thread.interrupted();
        try {
            messaging.redis.commands().xack(stream, groupBytes, finished.toArray(byte[][]::new));
        } finally {
            finished.clear();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void deadLetter(String id, byte[] data, String reason) {
        String text = reason.length() > 500 ? reason.substring(0, 500) : reason;
        messaging.redis.commands().xadd(
                messaging.redis.key("dead", channel.name()).getBytes(StandardCharsets.UTF_8),
                XAddParams.xAddParams().maxLen(DEAD_LETTER_LENGTH).approximateTrimming(),
                Map.of(Publisher.DATA_FIELD, data, "group".getBytes(StandardCharsets.UTF_8), groupBytes,
                        "reason".getBytes(StandardCharsets.UTF_8), text.getBytes(StandardCharsets.UTF_8)));
        messaging.stats.deadLettered.increment();
        acknowledge(id);
    }

    @Override
    public CompletableFuture<Void> ready() {
        return ready.copy();
    }

    /** Lets a running handler finish for a moment. A message that is not finished is delivered again later. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        ready.completeExceptionally(new ServerCoreException(ErrorCode.CLOSED, "The subscription was closed"));
        if (Thread.currentThread() != worker) {
            try {
                if (!worker.join(Duration.ofMillis(BLOCK_MILLIS + 500))) {
                    worker.interrupt();
                }
            } catch (InterruptedException e) {
                worker.interrupt();
                Thread.currentThread().interrupt();
            }
        }
        onClose.accept(this);
    }
}
