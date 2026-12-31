package dev.servercore.paper;

import dev.servercore.api.servers.ServerInfo;
import dev.servercore.core.ServerCoreRuntime;
import java.util.UUID;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Reports joins and quits. The events run on the thread that owns the player. Only the UUID and the name leave it.
 */
public final class PlayerListener implements Listener {

    private final ServerCoreRuntime runtime;

    public PlayerListener(ServerCoreRuntime runtime) {
        this.runtime = runtime;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        runtime.players().joinedLocally(uuid);
        // With a ServerCore proxy in the network, the proxy owns the sessions.
        boolean proxied = runtime.servers().getServers().stream()
                .anyMatch((ServerInfo server) -> server.platform().isProxy() && server.status().isAlive());
        if (!proxied) {
            runtime.players().connected(uuid, event.getPlayer().getName());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        runtime.players().leftLocally(uuid);
        runtime.players().disconnected(uuid); // Does nothing if a proxy owns the session.
    }
}
