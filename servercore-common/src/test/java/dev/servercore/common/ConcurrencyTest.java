package dev.servercore.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ConcurrencyTest {

    private static final Duration LIMIT = Duration.ofSeconds(5);

    private static BoundedExecutor executor(int pending) {
        return new BoundedExecutor("test", pending, LIMIT,
                failure -> new ServerCoreException(ErrorCode.INTERNAL, "translated", failure));
    }

    private static ErrorCode codeOf(CompletableFuture<?> future) {
        return assertThrows(ServerCoreException.class, () -> Futures.await(future, LIMIT)).code();
    }

    @Test
    void rejectsWorkBeyondTheLimitAndRecovers() {
        try (BoundedExecutor executor = executor(2)) {
            CountDownLatch release = new CountDownLatch(1);
            var first = executor.submit(() -> release.await(5, java.util.concurrent.TimeUnit.SECONDS));
            var second = executor.submit(() -> release.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(ErrorCode.OVERLOADED, codeOf(executor.submit(() -> 1)));
            release.countDown();
            assertTrue(Futures.await(first, LIMIT) && Futures.await(second, LIMIT));
            assertEquals(3, Futures.await(executor.submit(() -> 3), LIMIT));
        }
    }

    @Test
    void translatesFailuresAndFinishesWorkOnClose() {
        BoundedExecutor executor = executor(10);
        assertEquals(ErrorCode.INTERNAL, codeOf(executor.submit(() -> {
            throw new java.io.IOException("x");
        })));
        assertEquals(ErrorCode.CONFLICT, codeOf(executor.submit(() -> {
            throw new ServerCoreException(ErrorCode.CONFLICT, "x");
        })));
        CompletableFuture<Integer> slow = executor.submit(() -> {
            Thread.sleep(100);
            return 1;
        });
        executor.close();
        assertTrue(slow.isDone() && !slow.isCompletedExceptionally());
        assertEquals(ErrorCode.CLOSED, codeOf(executor.submit(() -> 1)));
    }

    @Test
    void sequencerKeepsOrderPerKeyAndSurvivesFailures() {
        KeyedSequencer<String> sequencer = new KeyedSequencer<>();
        List<Integer> order = Collections.synchronizedList(new ArrayList<>());
        try (BoundedExecutor executor = executor(1000)) {
            List<CompletableFuture<Integer>> futures = IntStream.range(0, 200)
                    .mapToObj(i -> sequencer.submit("key", () -> executor.submit(() -> {
                        order.add(i);
                        if (i % 10 == 0) {
                            throw new IllegalStateException();
                        }
                        return i;
                    }))).toList();
            Futures.await(sequencer.idle(), LIMIT);
            assertEquals(IntStream.range(0, 200).boxed().toList(), order);
            assertTrue(futures.get(10).isCompletedExceptionally());
            assertEquals(11, futures.get(11).join());
        }
    }
}
