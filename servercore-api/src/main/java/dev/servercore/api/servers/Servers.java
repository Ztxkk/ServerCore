package dev.servercore.api.servers;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * Registry of all servers in the network.
 *
 * <p>Read methods return the local view at once. The view is refreshed with every heartbeat, so it can be one
 * heartbeat interval old. It keeps its last content while Redis is down.
 */
public interface Servers {

    /**
     * Returns this server.
     *
     * @return the current snapshot
     */
    ServerInfo self();

    /**
     * Returns all known servers, including offline and unavailable ones.
     *
     * @return the servers sorted by ID
     */
    List<ServerInfo> getServers();

    /**
     * Returns the servers with the state {@link ServerStatus#ONLINE}.
     *
     * @return the servers sorted by ID
     */
    default List<ServerInfo> getOnlineServers() {
        return getServers().stream().filter(server -> server.status() == ServerStatus.ONLINE).toList();
    }

    /**
     * Finds a server.
     *
     * @param id the server ID
     * @return the server, or empty if it is not known
     */
    default Optional<ServerInfo> getServer(String id) {
        return getServers().stream().filter(server -> server.id().equals(id)).findFirst();
    }

    /**
     * Picks the joinable Paper or Folia server with the lowest load, then with the fewest players.
     *
     * @param filter limits the candidates
     * @return the server, or empty if no candidate has room
     */
    default Optional<ServerInfo> findLeastLoaded(Predicate<ServerInfo> filter) {
        return getServers().stream()
                .filter(server -> server.platform().isBackend() && server.isJoinable())
                .filter(filter)
                .min(java.util.Comparator.comparingDouble(ServerInfo::load).thenComparingInt(ServerInfo::playerCount));
    }

    /**
     * Switches maintenance mode of any server on or off. The setting survives restarts of the server.
     *
     * @param serverId the server ID
     * @param enabled  the new setting
     * @return completes when the setting is stored; fails with {@code NOT_FOUND} if the server is not known
     */
    CompletableFuture<Void> setMaintenance(String serverId, boolean enabled);

    /**
     * Sets or removes a metadata value of this server. Other servers see it after the next heartbeat.
     *
     * @param key   the key, at most 64 characters
     * @param value the value, at most 1024 characters, or null to remove the key
     */
    void setMetadata(String key, String value);

    /**
     * Sends a heartbeat now and refreshes the local view.
     *
     * @return the new view
     */
    CompletableFuture<Collection<ServerInfo>> refresh();
}
