package dev.servercore.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class WorkerSchedulerTest {

    private final WorkerScheduler scheduler = new WorkerScheduler();

    @AfterEach
    void close() {
        scheduler.close();
    }

    @Test
    void delaysAndCancels() throws InterruptedException {
        AtomicBoolean cancelledRan = new AtomicBoolean();
        CountDownLatch ran = new CountDownLatch(1);
        long start = System.nanoTime();
        scheduler.runAsyncLater(() -> cancelledRan.set(true), Duration.ofMillis(50)).close();
        scheduler.runGlobalLater(ran::countDown, Duration.ofMillis(80));
        assertTrue(ran.await(5, TimeUnit.SECONDS));
        assertTrue(System.nanoTime() - start >= 80_000_000);
        assertFalse(cancelledRan.get());
    }

    @Test
    void repeatsAfterFailuresWithoutOverlap() throws InterruptedException {
        AtomicInteger parallel = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        CountDownLatch runs = new CountDownLatch(5);
        var registration = scheduler.runAsyncRepeating(() -> {
            maximum.accumulateAndGet(parallel.incrementAndGet(), Math::max);
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            parallel.decrementAndGet();
            runs.countDown();
            throw new IllegalStateException("expected in this test");
        }, Duration.ZERO, Duration.ofMillis(5));
        assertTrue(runs.await(5, TimeUnit.SECONDS));
        registration.close();
        assertEquals(1, maximum.get());
    }
}
