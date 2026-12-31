package dev.servercore.testplugin;

import static dev.servercore.testplugin.Checks.await;
import static dev.servercore.testplugin.Checks.expect;

import dev.servercore.api.ServerCore;
import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.SubscribeOptions;
import dev.servercore.api.players.PlayerDataKey;
import dev.servercore.api.servers.ServerStatus;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/** Checks that are the same on every platform. They cover the shaded libraries inside the real class loaders. */
final class CommonChecks {

    record Announcement(String text, List<Integer> numbers) {
    }

    private CommonChecks() {
    }

    static void run(Checks checks, BooleanSupplier onServerThread) {
        ServerCoreApi api = ServerCore.api();
        checks.check("platform is " + System.getProperty("servercore.test.platform"), () -> expect(
                api.servers().self().platform().name().equals(System.getProperty("servercore.test.platform")),
                "it is " + api.servers().self().platform()));
        checks.check("server becomes online", () -> {
            for (int i = 0; i < 100 && api.servers().self().status() != ServerStatus.ONLINE; i++) {
                Thread.sleep(50);
            }
            expect(!await(api.servers().refresh()).isEmpty(), "the registry is empty");
            expect(api.servers().getServer(api.servers().self().id()).orElseThrow().status() == ServerStatus.ONLINE,
                    "status is " + api.servers().self().status());
        });
        checks.check("health", () -> {
            var health = await(api.health());
            expect(health.healthy(), health.toString());
        });
        checks.check("messaging", () -> {
            for (var channel : List.of(MessageChannel.of("platform.fast", Announcement.class),
                    MessageChannel.of("platform.safe", Announcement.class).durable())) {
                Announcement sent = new Announcement("hello ü", List.of(1, 2, 3));
                CompletableFuture<Announcement> received = new CompletableFuture<>();
                try (var subscription = api.messaging().subscribe(channel, SubscribeOptions.DEFAULT.withReceiveOwn(true),
                        message -> received.complete(message.payload()))) {
                    await(subscription.ready());
                    await(api.messaging().publish(channel, sent));
                    expect(await(received).equals(sent), "received " + received.join());
                }
            }
        });
        checks.check("player data and statistics", () -> {
            UUID player = UUID.randomUUID();
            var key = PlayerDataKey.metadata("platform-test", "announcement", Announcement.class);
            var value = new Announcement("stored", List.of(7));
            await(api.players().data().update(player, key, old -> Optional.of(value)));
            expect(await(api.players().data().get(player, key)).orElseThrow().value().equals(value), "wrong value");
            await(api.players().statistics().increment(player, "tests", 3));
            expect(await(api.players().statistics().get(player)).get("tests") == 3, "wrong statistic");
        });
        checks.check("results arrive away from the server threads", () -> {
            CompletableFuture<Boolean> continuation = api.players().getPlayer(UUID.randomUUID())
                    .thenApplyAsync(profile -> onServerThread.getAsBoolean(), task -> task.run());
            expect(!await(continuation), "the continuation ran on a server thread");
        });
        checks.check("async scheduler", () -> {
            CompletableFuture<Boolean> ran = new CompletableFuture<>();
            api.scheduler().runAsync(() -> ran.complete(onServerThread.getAsBoolean()));
            expect(!await(ran), "the task ran on a server thread");
        });
    }
}
