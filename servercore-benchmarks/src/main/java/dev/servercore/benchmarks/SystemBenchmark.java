package dev.servercore.benchmarks;

import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.SubscribeOptions;
import dev.servercore.api.players.PlayerDataKey;
import dev.servercore.common.Settings;
import dev.servercore.core.ServerCoreConfig;
import dev.servercore.core.ServerCoreRuntime;
import dev.servercore.platform.StandalonePlatform;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Two complete ServerCore instances that talk through real servers. Every value includes signing, JSON, network and the
 * handler call.
 */
public final class SystemBenchmark {

    private static final int WARM_UP = 5_000;
    private static final int LATENCY_SAMPLES = 10_000;
    private static final int THROUGHPUT_MESSAGES = 100_000;

    private SystemBenchmark() {
    }

    interface Operation {
        void run() throws Exception;
    }

    public static void main(String[] arguments) throws Exception {
        for (String database : List.of("mariadb", "postgresql")) {
            String network = "bench" + UUID.randomUUID().toString().substring(0, 6);
            try (ServerCoreRuntime a = start("a", network, database); ServerCoreRuntime b = start("b", network, database)) {
                if (database.equals("mariadb")) {
                    messaging(a, b);
                    latency("Registry heartbeat and refresh", 500, () -> a.servers().refresh().get());
                }
                UUID player = UUID.randomUUID();
                var key = PlayerDataKey.metadata("benchmark", "value", Integer.class);
                latency("Player data update, " + database, 2_000,
                        () -> a.players().data().update(player, key, value -> Optional.of(value.orElse(0) + 1)).get());
                latency("Player data read, " + database, 5_000, () -> a.players().data().get(player, key).get());
                a.players().joinedLocally(player);
                a.players().data().get(player, key).get();
                latency("Player data read from cache", 5_000, () -> a.players().data().get(player, key).get());
                long start = System.nanoTime();
                List<CompletableFuture<Void>> increments = new ArrayList<>();
                for (int i = 0; i < 1_000_000; i++) {
                    if (i % 100_000 == 0) {
                        increments.add(a.players().statistics().increment(player, "bench", 1));
                    } else {
                        a.players().statistics().increment(player, "bench", 1);
                    }
                }
                for (CompletableFuture<Void> increment : increments) {
                    increment.get();
                }
                System.out.printf(Locale.ROOT, "%-42s %,12.0f per second%n", "Statistic increments, " + database,
                        1e6 / ((System.nanoTime() - start) / 1e9));
            }
        }
    }

    private static void messaging(ServerCoreRuntime a, ServerCoreRuntime b) throws Exception {
        for (boolean durable : new boolean[] {false, true}) {
            String name = durable ? "Durable (Streams)" : "Transient (Pub/Sub)";
            MessageChannel<Long> plain = MessageChannel.of(durable ? "bench.safe" : "bench.fast", Long.class);
            MessageChannel<Long> channel = durable ? plain.durable() : plain;
            var waiting = new java.util.concurrent.SynchronousQueue<Long>();
            var subscription = b.messaging().subscribe(channel, SubscribeOptions.DEFAULT, message -> {
                try {
                    waiting.put(message.payload());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            subscription.ready().get();
            latency(name + " latency", LATENCY_SAMPLES, () -> {
                a.messaging().publish(channel, 1L);
                waiting.take();
            });
            subscription.close();

            CountDownLatch received = new CountDownLatch(THROUGHPUT_MESSAGES);
            // Messages that were sent but not handled yet. Fewer than the receiving queue can hold, so that none is dropped.
            var window = new java.util.concurrent.Semaphore(500);
            var counting = b.messaging().subscribe(channel, SubscribeOptions.DEFAULT, message -> {
                received.countDown();
                window.release();
            });
            counting.ready().get();
            long start = System.nanoTime();
            for (int i = 0; i < THROUGHPUT_MESSAGES && window.tryAcquire(10, TimeUnit.SECONDS); i++) {
                a.messaging().publish(channel, (long) i);
            }
            boolean complete = received.await(60, TimeUnit.SECONDS);
            System.out.printf(Locale.ROOT, "%-42s %,12.0f per second%s%n", name + " throughput",
                    (THROUGHPUT_MESSAGES - received.getCount()) / ((System.nanoTime() - start) / 1e9),
                    complete ? "" : "  (" + received.getCount() + " messages were dropped)");
            counting.close();
        }
    }

    private static void latency(String name, int samples, Operation operation) throws Exception {
        for (int i = 0; i < Math.min(WARM_UP, samples); i++) {
            operation.run();
        }
        long[] micros = new long[samples];
        for (int i = 0; i < samples; i++) {
            long start = System.nanoTime();
            operation.run();
            micros[i] = (System.nanoTime() - start) / 1000;
        }
        Arrays.sort(micros);
        System.out.printf(Locale.ROOT, "%-42s p50 %,6d us   p99 %,6d us   max %,7d us%n", name, micros[samples / 2],
                micros[samples * 99 / 100], micros[samples - 1]);
    }

    private static ServerCoreRuntime start(String id, String network, String database) throws Exception {
        URI redis = URI.create("x://" + System.getenv("SERVERCORE_TEST_REDIS"));
        URI storage = URI.create("x://" + System.getenv("SERVERCORE_TEST_" + database.toUpperCase(Locale.ROOT)));
        Properties properties = new Properties();
        properties.putAll(Map.of("server.id", id, "network.name", network, "security.secret", "benchmark-secret-0123456789abcdef",
                "redis.host", redis.getHost(), "redis.port", String.valueOf(redis.getPort()),
                "redis.password", redis.getUserInfo().split(":", 2)[1], "storage.type", database,
                "storage.table-prefix", network + "_"));
        properties.putAll(Map.of("storage.host", storage.getHost(), "storage.port", String.valueOf(storage.getPort()),
                "storage.database", storage.getPath().substring(1), "storage.username", storage.getUserInfo().split(":", 2)[0],
                "storage.password", storage.getUserInfo().split(":", 2)[1]));
        Path directory = Files.createTempDirectory("servercore-benchmark");
        return ServerCoreRuntime.startIsolated(ServerCoreConfig.parse(new Settings(properties, Map.of()), directory),
                new StandalonePlatform(), directory);
    }
}
