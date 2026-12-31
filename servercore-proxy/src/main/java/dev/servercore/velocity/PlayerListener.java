package dev.servercore.velocity;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent.ServerResult;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import dev.servercore.api.servers.ServerInfo;
import dev.servercore.core.ServerCoreRuntime;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

/** Owns the player sessions and keeps players away from servers that are closed or full. */
public final class PlayerListener {

    private static final String BYPASS_MAINTENANCE = "servercore.bypass.maintenance";
    private static final String BYPASS_FULL = "servercore.bypass.full";

    private final ProxyServer proxy;
    private final ServerCoreRuntime runtime;

    PlayerListener(ProxyServer proxy, ServerCoreRuntime runtime) {
        this.proxy = proxy;
        this.runtime = runtime;
    }

    @Subscribe
    public void onLogin(PostLoginEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        runtime.players().joinedLocally(uuid);
        runtime.players().connected(uuid, event.getPlayer().getUsername());
    }

    @Subscribe
    public void onServerReached(ServerPostConnectEvent event) {
        event.getPlayer().getCurrentServer().ifPresent(connection -> runtime.players()
                .switchedServer(event.getPlayer().getUniqueId(), connection.getServerInfo().getName()));
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        // Also fires for a refused second login of the same player, whose first connection is still active.
        if (event.getLoginStatus() == DisconnectEvent.LoginStatus.CONFLICTING_LOGIN) {
            return;
        }
        runtime.players().leftLocally(event.getPlayer().getUniqueId());
        runtime.players().disconnected(event.getPlayer().getUniqueId());
    }

    @Subscribe
    public void onConnect(ServerPreConnectEvent event) {
        Optional<RegisteredServer> target = event.getResult().getServer();
        if (target.isEmpty()) {
            return;
        }
        Player player = event.getPlayer();
        Optional<Component> refusal = refusal(player, target.get());
        if (refusal.isEmpty()) {
            return;
        }
        if (event.getPreviousServer() != null) {
            event.setResult(ServerResult.denied());
            player.sendMessage(refusal.get());
            return;
        }
        // First server after the login: try the others from velocity.toml before giving up.
        Optional<RegisteredServer> alternative = proxy.getConfiguration().getAttemptConnectionOrder().stream()
                .flatMap(name -> proxy.getServer(name).stream())
                .filter(server -> refusal(player, server).isEmpty()).findFirst();
        if (alternative.isPresent()) {
            event.setResult(ServerResult.allowed(alternative.get()));
        } else {
            event.setResult(ServerResult.denied());
            player.disconnect(refusal.get());
        }
    }

    /**
     * Returns why a player may not join. Unavailable servers are not refused: the registry could be outdated, and
     * Velocity notices by itself if a server does not answer.
     */
    private Optional<Component> refusal(Player player, RegisteredServer target) {
        ServerInfo server = runtime.servers().getServer(target.getServerInfo().getName()).orElse(null);
        if (server == null) {
            return Optional.empty();
        }
        if (server.maintenance() && !player.hasPermission(BYPASS_MAINTENANCE)) {
            return Optional.of(Component.text(server.name() + " is closed for maintenance.", NamedTextColor.RED));
        }
        if (server.maxPlayers() > 0 && server.playerCount() >= server.maxPlayers() && !player.hasPermission(BYPASS_FULL)) {
            return Optional.of(Component.text(server.name() + " is full.", NamedTextColor.RED));
        }
        return Optional.empty();
    }
}
