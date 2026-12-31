package dev.servercore.examples.coins;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.players.PlayerDataEntry;
import dev.servercore.api.players.PlayerDataKey;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Coins that are the same on all servers. Knows nothing about Bukkit, so it can be tested without a server. */
public final class CoinService {

    private static final PlayerDataKey<Long> COINS = PlayerDataKey.metadata("example-coins", "balance", Long.class);

    private final ServerCoreApi api;

    public CoinService(ServerCoreApi api) {
        this.api = api;
    }

    public CompletableFuture<Long> balance(UUID player) {
        return api.players().data().get(player, COINS).thenApply(entry -> entry.map(PlayerDataEntry::value).orElse(0L));
    }

    /** Adds coins. Safe when several servers do it at once. */
    public CompletableFuture<Long> add(UUID player, long amount) {
        return api.players().data().update(player, COINS, coins -> {
            long result = Math.addExact(coins.orElse(0L), amount);
            if (result < 0) {
                throw new ServerCoreException(ErrorCode.INVALID, "Not enough coins");
            }
            return Optional.of(result);
        }).thenApply(entry -> entry.orElseThrow().value());
    }

    /**
     * Moves coins from one player to another. The coins leave the sender first: if the server crashes in between,
     * they are lost but never doubled. A real economy would use one database transaction, see
     * {@link dev.servercore.api.storage.Storage#transaction}.
     */
    public CompletableFuture<Void> pay(UUID sender, String senderName, UUID receiver, long amount) {
        if (amount <= 0 || sender.equals(receiver)) {
            return CompletableFuture.failedFuture(new ServerCoreException(ErrorCode.INVALID, "Invalid payment"));
        }
        return add(sender, -amount)
                .thenCompose(ignored -> add(receiver, amount))
                .thenCompose(ignored -> api.events().broadcast(new CoinsReceivedEvent(receiver, senderName, amount)));
    }
}
