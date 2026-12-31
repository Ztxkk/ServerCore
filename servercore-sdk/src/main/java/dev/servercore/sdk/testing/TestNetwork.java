package dev.servercore.sdk.testing;

import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.api.servers.ServerInfo;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A network of in-memory servers.
 *
 * <pre>{@code
 * try (TestNetwork network = new TestNetwork()) {
 *     ServerCoreApi lobby = network.addServer("lobby", PlatformType.PAPER);
 *     ServerCoreApi survival = network.addServer("survival", PlatformType.FOLIA);
 *     ...
 * }
 * }</pre>
 */
public final class TestNetwork implements AutoCloseable {

    final Map<String, ServerInfo> servers = new ConcurrentSkipListMap<>();
    final List<TestMessaging> messaging = new CopyOnWriteArrayList<>();
    final TestPlayers.Database players = new TestPlayers.Database();
    private final Map<String, TestServer> running = new ConcurrentHashMap<>();

    /**
     * Starts a server that is online at once.
     *
     * @param id       the server ID
     * @param platform the platform it pretends to run on
     * @return its API
     * @throws IllegalArgumentException if the ID is taken
     */
    public ServerCoreApi addServer(String id, PlatformType platform) {
        TestServer server = new TestServer(this, id, platform);
        if (running.putIfAbsent(id, server) != null) {
            throw new IllegalArgumentException("Server '" + id + "' exists already");
        }
        return server;
    }

    @Override
    public void close() {
        running.values().forEach(TestServer::close);
    }
}
