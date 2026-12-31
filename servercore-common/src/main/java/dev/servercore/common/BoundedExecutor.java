package dev.servercore.common;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Runs blocking work on virtual threads and rejects work beyond a fixed number of unfinished tasks. The real
 * parallelism is limited by the connection pool that the work uses.
 */
public final class BoundedExecutor implements AutoCloseable {

    private final String name;
    private final Semaphore permits;
    private final Duration closeTimeout;
    private final Function<Throwable, ServerCoreException> translator;
    private final ExecutorService threads;

    /**
     * @param name         used for thread names and error messages
     * @param maxPending   maximum number of unfinished tasks
     * @param closeTimeout how long {@link #close} waits for unfinished tasks
     * @param translator   converts exceptions of the work
     */
    public BoundedExecutor(String name, int maxPending, Duration closeTimeout,
            Function<Throwable, ServerCoreException> translator) {
        this.name = name;
        this.permits = new Semaphore(maxPending);
        this.closeTimeout = closeTimeout;
        this.translator = translator;
        this.threads = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("servercore-" + name + "-", 0).factory());
    }

    public <T> CompletableFuture<T> submit(Callable<T> work) {
        if (!permits.tryAcquire()) {
            return CompletableFuture.failedFuture(new ServerCoreException(ErrorCode.OVERLOADED,
                    "Too many pending " + name + " operations"));
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            threads.execute(() -> {
                T result = null;
                Throwable failure = null;
                try {
                    result = work.call();
                    // codeforge:ignore CF-R0302 -- passed to the caller, who would wait forever otherwise
                } catch (Throwable t) {
                    failure = t;
                }
                // Released first, so that a continuation can submit the next operation.
                permits.release();
                if (failure == null) {
                    future.complete(result);
                } else {
                    future.completeExceptionally(
                            failure instanceof ServerCoreException known ? known : translator.apply(failure));
                }
            });
        } catch (RejectedExecutionException e) {
            permits.release();
            future.completeExceptionally(new ServerCoreException(ErrorCode.CLOSED, "The " + name + " service is closed"));
        }
        return future;
    }

    /** Stops accepting work, waits for running work and then interrupts what is left. */
    @Override
    public void close() {
        threads.shutdown();
        try {
            if (!threads.awaitTermination(closeTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                threads.shutdownNow();
            }
        } catch (InterruptedException e) {
            threads.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
