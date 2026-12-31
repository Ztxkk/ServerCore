package dev.servercore.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.servercore.api.servers.PlatformType;
import dev.servercore.examples.coins.CoinService;
import dev.servercore.examples.coins.CoinsReceivedEvent;
import dev.servercore.sdk.testing.TestNetwork;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Shows how to test a plugin without Redis, a database or a Minecraft server. */
class CoinServiceTest {

    private final UUID alex = UUID.randomUUID();
    private final UUID steve = UUID.randomUUID();

    @Test
    void paymentsReachPlayersOnOtherServers() throws Exception {
        try (TestNetwork network = new TestNetwork()) {
            var lobby = network.addServer("lobby", PlatformType.PAPER);
            var survival = network.addServer("survival", PlatformType.FOLIA);
            lobby.events().register(CoinsReceivedEvent.TYPE);
            survival.events().register(CoinsReceivedEvent.TYPE);
            var received = new CompletableFuture<CoinsReceivedEvent>();
            survival.events().subscribe(CoinsReceivedEvent.class, (event, context) -> received.complete(event));

            CoinService coins = new CoinService(lobby);
            coins.add(alex, 100).join();
            coins.pay(alex, "Alex", steve, 30).join();

            assertEquals(new CoinsReceivedEvent(steve, "Alex", 30), received.get(5, TimeUnit.SECONDS));
            assertEquals(70, coins.balance(alex).join());
            assertEquals(30, new CoinService(survival).balance(steve).join());
            assertThrows(CompletionException.class, () -> coins.pay(alex, "Alex", steve, 71).join());
            assertThrows(CompletionException.class, () -> coins.pay(alex, "Alex", steve, -5).join());
            assertEquals(70, coins.balance(alex).join());
        }
    }
}
