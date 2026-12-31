package dev.servercore.common;

import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;

/** Logs a repeated problem at most once per interval and says how often it happened in between. */
public final class RateLimitedLogger {

    private static final long INTERVAL_NANOS = 10_000_000_000L;

    private final Logger logger;
    private final AtomicLong nextLog = new AtomicLong(System.nanoTime());
    private final AtomicLong suppressed = new AtomicLong();

    public RateLimitedLogger(Logger logger) {
        this.logger = logger;
    }

    public void warn(String message) {
        long now = System.nanoTime();
        long next = nextLog.get();
        if (now - next >= 0 && nextLog.compareAndSet(next, now + INTERVAL_NANOS)) {
            long skipped = suppressed.getAndSet(0);
            logger.warn(skipped == 0 ? message : message + " (" + skipped + " similar warnings suppressed)");
        } else {
            suppressed.incrementAndGet();
        }
    }
}
