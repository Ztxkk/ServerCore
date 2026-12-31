package dev.servercore.common;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Helpers for futures. */
public final class Futures {

    private Futures() {
    }

    /** Returns the real cause of a failed future. */
    public static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    /** Waits for a future. Only for startup, shutdown and worker threads. */
    public static <T> T await(CompletableFuture<T> future, Duration timeout) {
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new ServerCoreException(ErrorCode.TIMEOUT, "No result within " + timeout.toMillis() + " ms", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServerCoreException(ErrorCode.CLOSED, "Interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = unwrap(e);
            if (cause instanceof ServerCoreException known) {
                // New instance, so that the stack trace shows the waiting caller too.
                throw new ServerCoreException(known.code(), known.getMessage(), known);
            }
            throw new ServerCoreException(ErrorCode.INTERNAL, "Unexpected failure", cause);
        }
    }
}
