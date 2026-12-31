package dev.servercore.common;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Runs asynchronous operations with the same key one after another. A failed operation does not stop the next.
 *
 * @param <K> the key type
 */
public final class KeyedSequencer<K> {

    private final ConcurrentHashMap<K, CompletableFuture<?>> tails = new ConcurrentHashMap<>();

    public <T> CompletableFuture<T> submit(K key, Supplier<CompletableFuture<T>> operation) {
        CompletableFuture<T> result = new CompletableFuture<>();
        CompletableFuture<?> previous = tails.put(key, result);
        Runnable start = () -> {
            CompletableFuture<T> running;
            try {
                running = operation.get();
                // codeforge:ignore CF-R0302 -- passed to the caller, who would wait forever otherwise
            } catch (Throwable t) {
                running = CompletableFuture.failedFuture(t);
            }
            running.whenComplete((value, failure) -> {
                tails.remove(key, result);
                if (failure == null) {
                    result.complete(value);
                } else {
                    result.completeExceptionally(Futures.unwrap(failure));
                }
            });
        };
        if (previous == null) {
            start.run();
        } else {
            previous.whenComplete((ignored, failure) -> start.run());
        }
        return result;
    }

    /** Completes when all operations submitted so far are done, regardless of their outcome. */
    public CompletableFuture<Void> idle() {
        return CompletableFuture.allOf(tails.values().stream()
                .map(tail -> tail.handle((value, failure) -> null)).toArray(CompletableFuture[]::new));
    }
}
