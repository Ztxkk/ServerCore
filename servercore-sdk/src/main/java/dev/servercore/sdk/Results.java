package dev.servercore.sdk;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.scheduler.PlatformScheduler;
import dev.servercore.api.scheduler.RegionScheduler;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Brings results of asynchronous operations back to a thread that may use the platform API.
 *
 * <pre>{@code
 * Results.onEntity(api.players().data().get(uuid, COINS), ServerCorePaper.scheduler(), player,
 *         coins -> player.sendMessage("Coins: " + coins.map(PlayerDataEntry::value).orElse(0)));
 * }</pre>
 *
 * <p>The returned futures complete after the consumer has run. They fail if the operation or the consumer fails, so
 * handle errors there.
 */
public final class Results {

    private Results() {
    }

    /**
     * Continues on the global thread. On Folia that thread may not touch players, entities or blocks.
     *
     * @param operation the operation
     * @param scheduler the scheduler
     * @param consumer  gets the result
     * @param <T>       type of the result
     * @return completes after the consumer
     */
    public static <T> CompletableFuture<Void> onGlobal(CompletableFuture<T> operation, PlatformScheduler scheduler,
            Consumer<? super T> consumer) {
        return operation.thenCompose(result -> {
            CompletableFuture<Void> done = new CompletableFuture<>();
            scheduler.runGlobal(() -> run(consumer, result, done));
            return done;
        });
    }

    /**
     * Continues on the thread that owns an entity, usually a player.
     *
     * @param operation the operation
     * @param scheduler the scheduler
     * @param entity    the entity
     * @param consumer  gets the result; may use the entity
     * @param <T>       type of the result
     * @param <E>       entity class of the platform
     * @return completes after the consumer; fails with {@code NOT_FOUND} if the entity was removed meanwhile
     */
    public static <T, E> CompletableFuture<Void> onEntity(CompletableFuture<T> operation, RegionScheduler<?, E> scheduler,
            E entity, Consumer<? super T> consumer) {
        return operation.thenCompose(result -> {
            CompletableFuture<Void> done = new CompletableFuture<>();
            scheduler.runAtEntity(entity, () -> run(consumer, result, done), () -> done.completeExceptionally(
                    new ServerCoreException(ErrorCode.NOT_FOUND, "The entity was removed before the result arrived")));
            return done;
        });
    }

    /**
     * Continues on the thread that owns a location.
     *
     * @param operation the operation
     * @param scheduler the scheduler
     * @param location  the location
     * @param consumer  gets the result; may use the blocks around the location
     * @param <T>       type of the result
     * @param <L>       location class of the platform
     * @return completes after the consumer
     */
    public static <T, L> CompletableFuture<Void> onLocation(CompletableFuture<T> operation, RegionScheduler<L, ?> scheduler,
            L location, Consumer<? super T> consumer) {
        return operation.thenCompose(result -> {
            CompletableFuture<Void> done = new CompletableFuture<>();
            scheduler.runAtLocation(location, () -> run(consumer, result, done));
            return done;
        });
    }

    private static <T> void run(Consumer<? super T> consumer, T result, CompletableFuture<Void> done) {
        try {
            consumer.accept(result);
            done.complete(null);
            // codeforge:ignore CF-R0302 -- passed to the caller, who would wait forever otherwise
        } catch (Throwable e) {
            done.completeExceptionally(e);
        }
    }
}
