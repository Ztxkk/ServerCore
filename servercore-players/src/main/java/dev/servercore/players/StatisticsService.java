package dev.servercore.players;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.players.PlayerStatistics;
import dev.servercore.common.Futures;
import dev.servercore.players.PlayerRepository.StatisticKey;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Collects increments and writes them in batches. */
final class StatisticsService implements PlayerStatistics, AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(StatisticsService.class);
    private static final Duration FLUSH_INTERVAL = Duration.ofSeconds(1);
    private static final int MAX_COUNTERS = 100_000;
    private static final int MAX_WRITE = 1_000;
    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");

    private static final class Batch {
        final Map<StatisticKey, Long> changes = new HashMap<>();
        final CompletableFuture<Void> written = new CompletableFuture<>();
    }

    private final PlayerRepository repository;
    private final Thread thread;
    private Batch current = new Batch();
    private volatile boolean closed;

    StatisticsService(PlayerRepository repository) {
        this.repository = repository;
        this.thread = Thread.ofVirtual().name("servercore-statistics").start(this::run);
    }

    @Override
    public synchronized CompletableFuture<Void> increment(UUID uuid, String statistic, long delta) {
        if (closed) {
            return CompletableFuture.failedFuture(new ServerCoreException(ErrorCode.CLOSED, "Statistics are closed"));
        }
        if (!NAME.matcher(statistic).matches()) {
            return CompletableFuture.failedFuture(new ServerCoreException(ErrorCode.INVALID,
                    "Statistic names have up to 64 lower-case letters, digits, dots, dashes and underscores"));
        }
        StatisticKey key = new StatisticKey(uuid, statistic);
        if (current.changes.size() >= MAX_COUNTERS && !current.changes.containsKey(key)) {
            return CompletableFuture.failedFuture(new ServerCoreException(ErrorCode.OVERLOADED,
                    "Too many statistics wait for the database"));
        }
        current.changes.merge(key, delta, Long::sum);
        return current.written.copy();
    }

    @Override
    public CompletableFuture<Map<String, Long>> get(UUID uuid) {
        return repository.statistics(uuid);
    }

    private void run() {
        while (!closed) {
            try {
                Thread.sleep(FLUSH_INTERVAL);
            } catch (InterruptedException e) {
                return;
            }
            flush();
        }
    }

    /** Writes everything collected so far. Blocks. */
    private void flush() {
        Batch batch;
        synchronized (this) {
            if (current.changes.isEmpty()) {
                return;
            }
            batch = current;
            current = new Batch();
        }
        while (!batch.changes.isEmpty()) {
            Map<StatisticKey, Long> part = new HashMap<>();
            batch.changes.entrySet().stream().limit(MAX_WRITE).forEach(entry -> part.put(entry.getKey(), entry.getValue()));
            try {
                Futures.await(repository.addStatistics(part), Duration.ofSeconds(60));
                batch.changes.keySet().removeAll(part.keySet());
            } catch (ServerCoreException e) {
                retryLater(batch, e);
                return;
            }
        }
        batch.written.complete(null);
    }

    /**
     * Keeps the changes for the next flush. If the connection was lost during the commit, the database may have
     * stored them already and they count twice. That is rarer and less harmful than losing them.
     */
    private void retryLater(Batch batch, ServerCoreException reason) {
        boolean retryable = !closed && (reason.code() == ErrorCode.UNAVAILABLE || reason.code() == ErrorCode.TIMEOUT
                || reason.code() == ErrorCode.OVERLOADED || reason.code() == ErrorCode.CONFLICT);
        if (!retryable) {
            LOGGER.error("Lost {} statistics", batch.changes.size(), reason);
            batch.written.completeExceptionally(reason);
            return;
        }
        LOGGER.warn("Statistics cannot be stored right now, trying again: {}", reason.getMessage());
        synchronized (this) {
            batch.changes.forEach((key, delta) -> current.changes.merge(key, delta, Long::sum));
            current.written.whenComplete((ignored, failure) -> {
                if (failure == null) {
                    batch.written.complete(null);
                } else {
                    batch.written.completeExceptionally(failure);
                }
            });
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
        }
        try {
            // A running flush may finish; interrupting it would lose its batch.
            if (!thread.join(FLUSH_INTERVAL.plusSeconds(10))) {
                thread.interrupt();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        flush();
    }
}
