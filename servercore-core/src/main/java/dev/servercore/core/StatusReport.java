package dev.servercore.core;

import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.servers.ServerInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;

/** Text of the {@code /servercore} command. */
public final class StatusReport {

    private StatusReport() {
    }

    public static CompletableFuture<List<String>> create(ServerCoreApi api) {
        return api.health().thenApply(health -> {
            List<String> lines = new ArrayList<>();
            lines.add("ServerCore API " + api.version() + " on " + api.servers().self().id() + " - "
                    + (health.healthy() ? "healthy" : "PROBLEMS"));
            new TreeMap<>(health.components()).forEach((name, component) -> lines.add(String.format(Locale.ROOT,
                    "  %s: %s (%.1f ms)", name, component.detail(), component.latency().toNanos() / 1e6)));
            lines.add("Servers:");
            for (ServerInfo server : api.servers().getServers()) {
                lines.add("  " + server.id() + " [" + server.platform() + "] " + server.status() + ", " + server.playerCount()
                        + (server.maxPlayers() > 0 ? "/" + server.maxPlayers() : "") + " players");
            }
            return lines;
        });
    }
}
