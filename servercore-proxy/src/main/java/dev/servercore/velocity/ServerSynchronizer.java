package dev.servercore.velocity;

import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import dev.servercore.api.servers.ServerInfo;
import dev.servercore.api.servers.Servers;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;

/**
 * Adds discovered servers to Velocity. Only servers with {@code server.address} are added. Servers from
 * {@code velocity.toml} are never changed.
 */
final class ServerSynchronizer {

    private final ProxyServer proxy;
    private final Servers servers;
    private final Logger logger;
    /** Servers that this class has added. */
    private final Map<String, RegisteredServer> added = new HashMap<>();

    ServerSynchronizer(ProxyServer proxy, Servers servers, Logger logger) {
        this.proxy = proxy;
        this.servers = servers;
        this.logger = logger;
    }

    synchronized void synchronize() {
        Map<String, InetSocketAddress> wanted = new HashMap<>();
        for (ServerInfo server : servers.getServers()) {
            if (server.platform().isBackend()) {
                server.address().map(ServerSynchronizer::parse).ifPresent(address -> wanted.put(server.id(), address));
            }
        }
        // Offline servers stay, because they usually come back. They leave when the registry forgets them.
        added.entrySet().removeIf(entry -> {
            if (entry.getValue().getServerInfo().getAddress().equals(wanted.get(entry.getKey()))) {
                return false;
            }
            proxy.unregisterServer(entry.getValue().getServerInfo());
            logger.info("Removed server {}", entry.getKey());
            return true;
        });
        wanted.forEach((id, address) -> {
            if (!added.containsKey(id) && proxy.getServer(id).isEmpty()) {
                added.put(id, proxy.registerServer(new com.velocitypowered.api.proxy.server.ServerInfo(id, address)));
                logger.info("Added server {}", id);
            }
        });
    }

    /** The registry has already checked the format. Velocity resolves host names when it connects. */
    private static InetSocketAddress parse(String address) {
        int colon = address.lastIndexOf(':');
        return InetSocketAddress.createUnresolved(address.substring(0, colon), Integer.parseInt(address.substring(colon + 1)));
    }
}
