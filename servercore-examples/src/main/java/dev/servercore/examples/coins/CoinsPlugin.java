package dev.servercore.examples.coins;

import dev.servercore.api.ServerCore;
import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.ServerCoreException;
import dev.servercore.paper.ServerCorePaper;
import dev.servercore.sdk.Results;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Example plugin for Paper and Folia. */
public final class CoinsPlugin extends JavaPlugin {

    private ServerCoreApi api;
    private CoinService coins;

    @Override
    public void onEnable() {
        api = ServerCore.api();
        coins = new CoinService(api);
        api.events().register(CoinsReceivedEvent.TYPE);
        api.events().subscribe(CoinsReceivedEvent.class, (event, context) -> {
            // This runs on a worker thread. The player may only be used on the thread that owns it.
            Player receiver = Bukkit.getPlayer(event.receiver());
            if (receiver != null) {
                ServerCorePaper.scheduler().runAtEntity(receiver,
                        () -> receiver.sendMessage("You got " + event.amount() + " coins from " + event.sender()), () -> { });
            }
        });
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] arguments) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players have coins");
            return true;
        }
        if (command.getName().equals("coins")) {
            reply(player, coins.balance(player.getUniqueId()).thenApply(balance -> "You have " + balance + " coins"));
            return true;
        }
        long amount;
        try {
            amount = Long.parseLong(arguments[1]);
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
            return false;
        }
        String name = player.getName();
        reply(player, api.players().findByName(arguments[0]).thenCompose(receiver -> receiver.isEmpty()
                ? CompletableFuture.completedFuture("Unknown player")
                : coins.pay(player.getUniqueId(), name, receiver.get().uuid(), amount).thenApply(ignored -> "Paid " + amount)));
        return true;
    }

    /** Sends the result, or the reason of the failure, on the thread of the player. */
    private void reply(Player player, CompletableFuture<String> text) {
        Results.onEntity(text.exceptionally(failure -> {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            if (cause instanceof ServerCoreException known) {
                return known.getMessage();
            }
            getSLF4JLogger().error("Command failed", cause);
            return "Something went wrong";
        }), ServerCorePaper.scheduler(), player, player::sendMessage);
    }
}
