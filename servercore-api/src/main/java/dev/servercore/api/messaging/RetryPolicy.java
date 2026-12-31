package dev.servercore.api.messaging;

import java.time.Duration;

/**
 * Bounded exponential backoff.
 *
 * @param maxAttempts    total number of attempts including the first one
 * @param initialBackoff wait time before the second attempt; it doubles after every attempt
 * @param maxBackoff     upper limit of the wait time
 */
public record RetryPolicy(int maxAttempts, Duration initialBackoff, Duration maxBackoff) {

    /** Five attempts, waiting 200 ms, 400 ms, 800 ms and 1.6 s in between. */
    public static final RetryPolicy DEFAULT = new RetryPolicy(5, Duration.ofMillis(200), Duration.ofSeconds(5));

    /** A single attempt. */
    public static final RetryPolicy NONE = new RetryPolicy(1, Duration.ZERO, Duration.ZERO);

    public RetryPolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1");
        }
        if (initialBackoff.isNegative() || maxBackoff.compareTo(initialBackoff) < 0) {
            throw new IllegalArgumentException("Backoff must not be negative and maxBackoff not below initialBackoff");
        }
    }

    /**
     * Returns how long to wait after a failed attempt.
     *
     * @param attempt the attempt that failed, starting at 1
     * @return the wait time
     */
    public Duration backoffAfter(int attempt) {
        long factor = 1L << Math.min(Math.max(attempt - 1, 0), 30);
        long millis = Math.min(initialBackoff.toMillis() * factor, maxBackoff.toMillis());
        return Duration.ofMillis(millis);
    }
}
