package dev.servercore.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.RetryPolicy;
import dev.servercore.api.messaging.SubscribeOptions;
import dev.servercore.api.players.PlayerDataChangedEvent;
import dev.servercore.api.players.PlayerDataKey;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.api.servers.ServerStatus;
import dev.servercore.sdk.testing.TestNetwork;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SdkTest {

    private final TestNetwork network = new TestNetwork();
    private final ServerCoreApi a = network.addServer("a", PlatformType.PAPER);
    private final ServerCoreApi b = network.addServer("b", PlatformType.FOLIA);

    @AfterEach
    void close() {
        network.close();
    }

    @Test
    void messagesTravelBetweenTestServers() throws Exception {
        var safe = MessageChannel.of("jobs", String.class).durable();
        var received = new LinkedBlockingQueue<String>();
        for (ServerCoreApi server : new ServerCoreApi[] {a, b}) {
            server.messaging().subscribe(safe, SubscribeOptions.sharedGroup("workers").withRetry(
                    new RetryPolicy(2, java.time.Duration.ZERO, java.time.Duration.ZERO)), message -> {
                if (message.attempt() == 1) {
                    throw new IllegalStateException("expected in this test");
                }
                received.add(message.payload());
            });
        }
        a.messaging().publish(safe, "job").join();
        assertEquals("job", received.poll(5, TimeUnit.SECONDS));
        assertEquals(null, received.poll(50, TimeUnit.MILLISECONDS), "only one member of the group gets the job");
    }

    @Test
    void playerDataIsSharedAndVersioned() throws Exception {
        UUID player = UUID.randomUUID();
        var coins = PlayerDataKey.metadata("economy", "coins", Integer.class);
        var changed = new CompletableFuture<PlayerDataChangedEvent>();
        b.events().subscribe(PlayerDataChangedEvent.class, (event, context) -> changed.complete(event));
        a.players().data().update(player, coins, value -> Optional.of(value.orElse(0) + 5)).join();
        assertTrue(changed.get(5, TimeUnit.SECONDS).concerns(coins));
        assertEquals(5, b.players().data().get(player, coins).join().orElseThrow().value());
        var failure = assertThrows(CompletionException.class, () -> b.players().data().compareAndSet(player, coins, 0, 1).join());
        assertEquals(ErrorCode.CONFLICT, ((ServerCoreException) failure.getCause()).code());
    }

    @Test
    void maintenanceAndHandOver() throws Exception {
        a.servers().setMaintenance("b", true).join();
        assertEquals(ServerStatus.MAINTENANCE, b.servers().self().status());
        var result = new CompletableFuture<String>();
        Results.onGlobal(CompletableFuture.completedFuture("x"), a.scheduler(), result::complete).get(5, TimeUnit.SECONDS);
        assertEquals("x", result.join());
        var failed = Results.onGlobal(CompletableFuture.completedFuture("x"), a.scheduler(), value -> {
            throw new IllegalStateException("expected in this test");
        });
        assertThrows(java.util.concurrent.ExecutionException.class, () -> failed.get(5, TimeUnit.SECONDS));
    }
}
