package dev.servercore.it;

import static dev.servercore.it.Eventually.eventually;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.MessageCodec;
import dev.servercore.api.messaging.ReceivedMessage;
import dev.servercore.api.messaging.RetryPolicy;
import dev.servercore.api.messaging.SubscribeOptions;
import dev.servercore.common.Futures;
import dev.servercore.messaging.Envelope;
import dev.servercore.messaging.HmacAuthenticator;
import dev.servercore.messaging.MessagingSettings;
import dev.servercore.messaging.RedisConnection;
import dev.servercore.messaging.RedisMessaging;
import dev.servercore.messaging.RedisSettings;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MessagingIT {

    private static final String SECRET = "integration-test-secret-0123456789";
    private static final Duration LIMIT = Duration.ofSeconds(10);
    private static final RetryPolicy FAST = new RetryPolicy(3, Duration.ofMillis(10), Duration.ofMillis(20));

    record Note(int number, String text) {
        Note {
            if (number < 0) {
                throw new IllegalArgumentException("number");
            }
        }
    }

    private static final MessageChannel<Note> FAST_CHANNEL = MessageChannel.of("test.fast", Note.class);
    private static final MessageChannel<Note> SAFE_CHANNEL = MessageChannel.of("test.safe", Note.class).durable();

    private final String network = Backends.uniqueName();
    private final List<AutoCloseable> resources = new ArrayList<>();

    private RedisMessaging server(String id) {
        return server(id, Backends.redisSettings(network), MessagingSettings.DEFAULT);
    }

    private RedisMessaging server(String id, RedisSettings redisSettings, MessagingSettings settings) {
        RedisConnection redis = new RedisConnection(redisSettings);
        RedisMessaging messaging = new RedisMessaging(id, redis, new HmacAuthenticator(SECRET, null), settings);
        resources.addFirst(redis);
        resources.addFirst(messaging);
        return messaging;
    }

    private RedisConnection rawRedis() {
        RedisConnection redis = Backends.redis(network);
        resources.add(redis);
        return redis;
    }

    @AfterEach
    void closeAll() throws Exception {
        for (AutoCloseable resource : resources) {
            resource.close();
        }
    }

    private static <T> T await(CompletableFuture<T> future) {
        return Futures.await(future, LIMIT);
    }

    private static ErrorCode codeOf(CompletableFuture<?> future) {
        return assertThrows(ServerCoreException.class, () -> await(future)).code();
    }

    private static double stat(RedisMessaging messaging, String name) {
        return messaging.stats().snapshot().get("messaging." + name);
    }

    @Test
    void transientMessagesReachOtherServersInOrder() {
        RedisMessaging a = server("a");
        RedisMessaging b = server("b");
        List<ReceivedMessage<Note>> atA = new CopyOnWriteArrayList<>();
        List<ReceivedMessage<Note>> atB = new CopyOnWriteArrayList<>();
        await(a.subscribe(FAST_CHANNEL, atA::add).ready());
        await(b.subscribe(FAST_CHANNEL, atB::add).ready());

        var receipts = IntStream.range(0, 500).mapToObj(i -> a.publish(FAST_CHANNEL, new Note(i, "ü€"))).toList();
        assertEquals(2, await(receipts.getLast()).receivers());
        eventually("all messages arrive", () -> atB.size() == 500);
        assertEquals(IntStream.range(0, 500).boxed().toList(), atB.stream().map(m -> m.payload().number()).toList());
        assertEquals("a", atB.getFirst().source());
        assertEquals("ü€", atB.getFirst().payload().text());
        assertEquals(await(receipts.getFirst()).messageId(), atB.getFirst().id());
        assertTrue(atA.isEmpty(), "own messages are not delivered by default");
    }

    @Test
    void targetedAndNamedPublishing() {
        RedisMessaging a = server("a");
        List<Note> atB = new CopyOnWriteArrayList<>();
        List<Note> atC = new CopyOnWriteArrayList<>();
        await(server("b").subscribe(FAST_CHANNEL, m -> atB.add(m.payload())).ready());
        await(server("c").subscribe(FAST_CHANNEL, m -> atC.add(m.payload())).ready());

        await(a.publishTo("b", FAST_CHANNEL, new Note(1, "only b")));
        assertEquals(ErrorCode.NOT_FOUND, codeOf(a.publish("test.fast", new Note(2, "x"))));
        var registration = a.register(FAST_CHANNEL);
        assertEquals(ErrorCode.CONFLICT, assertThrows(ServerCoreException.class, () -> a.register(FAST_CHANNEL)).code());
        assertEquals(ErrorCode.INVALID, codeOf(a.publish("test.fast", "wrong type")));
        await(a.publish("test.fast", new Note(2, "all")));
        registration.close();
        assertEquals(ErrorCode.NOT_FOUND, codeOf(a.publish("test.fast", new Note(3, "x"))));

        eventually("both messages arrive", () -> atB.size() == 2 && atC.size() == 1);
        assertEquals(2, atC.getFirst().number());
    }

    @Test
    void durableMessagesSurviveARestartOfTheReceiver() {
        RedisMessaging a = server("a");
        RedisMessaging b = server("b");
        await(b.subscribe(SAFE_CHANNEL, m -> { }).ready());
        b.close();
        for (int i = 0; i < 100; i++) {
            await(a.publish(SAFE_CHANNEL, new Note(i, "while b was down")));
        }
        List<Integer> received = new CopyOnWriteArrayList<>();
        server("b").subscribe(SAFE_CHANNEL, m -> received.add(m.payload().number()));
        eventually("the missed messages arrive", () -> received.size() == 100);
        assertEquals(IntStream.range(0, 100).boxed().toList(), received);
    }

    @Test
    void unfinishedMessagesAreDeliveredAgainAfterACrash() throws Exception {
        RedisMessaging a = server("a");
        RedisMessaging crashing = server("b");
        CountDownLatch started = new CountDownLatch(1);
        await(crashing.subscribeAsync(SAFE_CHANNEL, SubscribeOptions.DEFAULT, m -> {
            started.countDown();
            return new CompletableFuture<>(); // never finishes
        }).ready());
        await(a.publish(SAFE_CHANNEL, new Note(1, "important")));
        assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
        crashing.close();

        List<ReceivedMessage<Note>> received = new CopyOnWriteArrayList<>();
        server("b").subscribe(SAFE_CHANNEL, received::add);
        eventually("the message is delivered again", () -> received.size() == 1);
        assertEquals(2, received.getFirst().attempt());
    }

    @Test
    void sharedGroupsSplitTheWork() {
        Set<Integer> numbers = ConcurrentHashMap.newKeySet();
        AtomicInteger total = new AtomicInteger();
        AtomicInteger[] perServer = {new AtomicInteger(), new AtomicInteger()};
        for (int i = 0; i < 2; i++) {
            AtomicInteger counter = perServer[i];
            await(server("worker-" + i).subscribe(SAFE_CHANNEL, SubscribeOptions.sharedGroup("workers"), m -> {
                numbers.add(m.payload().number());
                total.incrementAndGet();
                counter.incrementAndGet();
            }).ready());
        }
        RedisMessaging a = server("a");
        for (int i = 0; i < 200; i++) {
            a.publish(SAFE_CHANNEL, new Note(i, "job"));
        }
        eventually("every job is handled", () -> numbers.size() == 200);
        assertEquals(200, total.get(), "no job is handled twice");
        assertTrue(perServer[0].get() > 0 && perServer[1].get() > 0, "both servers work");
    }

    @Test
    void failingHandlersAreRetriedAndThenDeadLettered() {
        RedisMessaging a = server("a");
        RedisMessaging b = server("b");
        List<String> calls = new CopyOnWriteArrayList<>();
        await(b.subscribe(SAFE_CHANNEL, SubscribeOptions.DEFAULT.withRetry(FAST), m -> {
            calls.add(m.payload().number() + "#" + m.attempt());
            if (m.payload().number() == 1 || m.payload().number() == 2 && m.attempt() < 2) {
                throw new IllegalStateException("broken");
            }
        }).ready());
        for (int i = 1; i <= 3; i++) {
            await(a.publish(SAFE_CHANNEL, new Note(i, "x")));
        }
        eventually("all messages are finished", () -> calls.contains("3#1"));
        assertEquals(List.of("1#1", "1#2", "1#3", "2#1", "2#2", "3#1"), calls);
        eventually("nothing stays pending", () -> rawRedisPending("server:b") == 0);
        assertEquals(1, rawRedis().commands().xlen("servercore:" + network + ":dead:test.safe"));
        assertEquals(1, stat(b, "dead-lettered"));
    }

    private long rawRedisPending(String group) {
        return rawRedis().commands().xpending("servercore:" + network + ":stream:test.safe", group).getTotal();
    }

    @Test
    void forgedReplayedAndMisroutedMessagesAreRejected() {
        RedisMessaging b = server("b");
        List<Note> received = new CopyOnWriteArrayList<>();
        await(b.subscribe(FAST_CHANNEL, m -> received.add(m.payload())).ready());
        RedisConnection attacker = rawRedis();
        byte[] channel = ("servercore:" + network + ":channel:test.fast").getBytes(StandardCharsets.UTF_8);
        byte[] payload = "{\"number\":1,\"text\":\"x\"}".getBytes(StandardCharsets.UTF_8);
        var real = new HmacAuthenticator(SECRET, null);
        var wrong = new HmacAuthenticator("another-secret-another-secret-1234", null);
        long now = System.currentTimeMillis();

        List<byte[]> bad = List.of(
                "not an envelope".getBytes(StandardCharsets.UTF_8),
                Envelope.create("test.fast", 1, "a", "", payload).seal(wrong),
                Envelope.create("test.other", 1, "a", "", payload).seal(real),
                new Envelope(java.util.UUID.randomUUID(), now - 120_000, 1, "test.fast", "a", "", payload).seal(real),
                new Envelope(java.util.UUID.randomUUID(), now + 120_000, 1, "test.fast", "a", "", payload).seal(real),
                Envelope.create("test.fast", 2, "a", "", payload).seal(real),
                Envelope.create("test.fast", 1, "a", "", "{\"number\":-1}".getBytes(StandardCharsets.UTF_8)).seal(real),
                Envelope.create("test.fast", 1, "a", "", "{".getBytes(StandardCharsets.UTF_8)).seal(real));
        bad.forEach(data -> attacker.commands().publish(channel, data));
        byte[] good = Envelope.create("test.fast", 1, "a", "", payload).seal(real);
        attacker.commands().publish(channel, good);
        attacker.commands().publish(channel, good);

        eventually("the replay is recognized", () -> stat(b, "duplicates") == 1);
        assertEquals(List.of(new Note(1, "x")), received);
        assertEquals(bad.size(), stat(b, "rejected"));
    }

    @Test
    void channelsCanBeLimitedToSenders() {
        var limited = new MessagingSettings(1024, 10, 10, Duration.ofSeconds(60), Duration.ofDays(1), 100,
                Duration.ofSeconds(60), Map.of("test.fast", Set.of("admin")));
        RedisMessaging b = server("b", Backends.redisSettings(network), limited);
        List<String> sources = new CopyOnWriteArrayList<>();
        await(b.subscribe(FAST_CHANNEL, m -> sources.add(m.source())).ready());
        await(server("lobby").publish(FAST_CHANNEL, new Note(1, "x")));
        await(server("admin").publish(FAST_CHANNEL, new Note(1, "x")));
        eventually("the allowed sender gets through", () -> sources.equals(List.of("admin")));
        assertEquals(1, stat(b, "rejected"));
        assertEquals(ErrorCode.INVALID, codeOf(b.publish(FAST_CHANNEL, new Note(1, "x".repeat(2000)))));
    }

    @Test
    void codecsCanUpgradeOldVersions() {
        MessageChannel<Integer> v1 = MessageChannel.of("test.versioned", Integer.class);
        MessageChannel<String> v2 = MessageChannel.of("test.versioned", String.class).withVersion(2)
                .withCodec(new MessageCodec<>() {
                    @Override
                    public byte[] encode(String payload) {
                        return payload.getBytes(StandardCharsets.UTF_8);
                    }

                    @Override
                    public String decode(byte[] data, int version) {
                        String text = new String(data, StandardCharsets.UTF_8);
                        return version == 1 ? "upgraded " + text : text;
                    }
                });
        RedisMessaging a = server("a");
        RedisMessaging b = server("b");
        List<String> atB = new CopyOnWriteArrayList<>();
        List<Integer> atA = new CopyOnWriteArrayList<>();
        await(b.subscribe(v2, m -> atB.add(m.payload())).ready());
        await(a.subscribe(v1, m -> atA.add(m.payload())).ready());
        await(a.publish(v1, 7));
        await(b.publish(v2, "new"));
        eventually("the old message is upgraded", () -> atB.equals(List.of("upgraded 7")));
        eventually("the newer message is rejected by the old server", () -> stat(a, "rejected") == 1);
        assertTrue(atA.isEmpty());
    }

    @Test
    void slowTransientHandlersDropInsteadOfBlockingOthers() {
        var small = new MessagingSettings(1024, 10_000, 10, Duration.ofSeconds(60), Duration.ofDays(1), 100,
                Duration.ofSeconds(60), Map.of());
        RedisMessaging b = server("b", Backends.redisSettings(network), small);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger slow = new AtomicInteger();
        List<Integer> other = new CopyOnWriteArrayList<>();
        MessageChannel<Integer> second = MessageChannel.of("test.second", Integer.class);
        await(b.subscribe(FAST_CHANNEL, m -> {
            slow.incrementAndGet();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }).ready());
        await(b.subscribe(second, m -> other.add(m.payload())).ready());
        RedisMessaging a = server("a");
        for (int i = 0; i < 100; i++) {
            a.publish(FAST_CHANNEL, new Note(i, "x"));
        }
        await(a.publish(second, 1));
        eventually("the other channel is not affected", () -> other.equals(List.of(1)));
        assertEquals(89, stat(b, "dropped"), "one message is running, ten are queued");
        release.countDown();
        eventually("the queued messages are handled", () -> slow.get() == 11);
    }

    @Test
    void recoversFromALostConnection() throws Exception {
        RedisSettings direct = Backends.redisSettings(network);
        try (TcpProxy proxy = new TcpProxy(direct.host(), direct.port())) {
            RedisSettings proxied = new RedisSettings("127.0.0.1", proxy.port(), direct.username(), direct.password(), false,
                    direct.database(), network, 4, Duration.ofSeconds(1));
            RedisMessaging a = server("a", proxied, MessagingSettings.DEFAULT);
            RedisMessaging b = server("b", proxied, MessagingSettings.DEFAULT);
            List<Integer> safe = new CopyOnWriteArrayList<>();
            List<Integer> fast = new CopyOnWriteArrayList<>();
            await(b.subscribe(SAFE_CHANNEL, m -> safe.add(m.payload().number())).ready());
            await(b.subscribe(FAST_CHANNEL, m -> fast.add(m.payload().number())).ready());
            await(a.publish(SAFE_CHANNEL, new Note(1, "x")));

            proxy.setDown(true);
            var duringOutage = a.publish(SAFE_CHANNEL, new Note(2, "x"));
            Thread.sleep(300);
            proxy.setDown(false);
            await(duringOutage);
            await(a.publish(SAFE_CHANNEL, new Note(3, "x")));
            eventually("durable messages arrive once and in order", () -> safe.equals(List.of(1, 2, 3)));
            eventually("Pub/Sub works again", () -> {
                a.publish(FAST_CHANNEL, new Note(9, "x")).join();
                return fast.contains(9);
            });

            proxy.setDown(true);
            assertEquals(ErrorCode.UNAVAILABLE, codeOf(a.publish(SAFE_CHANNEL, new Note(4, "x"))),
                    "a long outage is reported to the caller");
        }
    }

    @Test
    void publishingIsBoundedAndFlushedOnClose() {
        var tiny = new MessagingSettings(1024, 5, 10, Duration.ofSeconds(60), Duration.ofDays(1), 1000,
                Duration.ofSeconds(60), Map.of());
        RedisMessaging a = server("a", new RedisSettings("127.0.0.1", 1, null, null, false, 0, network, 2,
                Duration.ofMillis(200)), tiny);
        var results = IntStream.range(0, 50).mapToObj(i -> a.publish(FAST_CHANNEL, new Note(i, "x"))).toList();
        assertEquals(ErrorCode.OVERLOADED, codeOf(results.getLast()));

        RedisMessaging b = server("b");
        var queued = IntStream.range(0, 1000).mapToObj(i -> b.publish(SAFE_CHANNEL, new Note(i, "x"))).toList();
        b.close();
        assertTrue(queued.stream().allMatch(future -> future.isDone() && !future.isCompletedExceptionally()));
        assertEquals(ErrorCode.CLOSED, codeOf(b.publish(SAFE_CHANNEL, new Note(1, "x"))));
    }
}
