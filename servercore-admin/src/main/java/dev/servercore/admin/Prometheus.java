package dev.servercore.admin;

import dev.servercore.api.HealthReport;
import dev.servercore.api.servers.ServerInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Writes the state of the network in the text format of Prometheus. */
final class Prometheus {

    static final String CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";

    private final Map<String, List<String>> families = new TreeMap<>();

    private Prometheus() {
    }

    static String write(List<ServerInfo> servers, HealthReport health) {
        Prometheus out = new Prometheus();
        for (ServerInfo server : servers) {
            String label = "{server=\"" + escape(server.id()) + "\"}";
            out.add("servercore_server_info", "{server=\"" + escape(server.id()) + "\",name=\"" + escape(server.name())
                    + "\",platform=\"" + server.platform() + "\",status=\"" + server.status() + "\"}", 1);
            out.add("servercore_server_up", label, server.status().isAlive() ? 1 : 0);
            out.add("servercore_server_maintenance", label, server.maintenance() ? 1 : 0);
            out.add("servercore_server_players", label, server.playerCount());
            out.add("servercore_server_max_players", label, server.maxPlayers());
            if (server.status().isAlive()) {
                server.metrics().forEach((name, value) -> out.add("servercore_" + name.replaceAll("[^A-Za-z0-9]", "_"), label, value));
            }
        }
        health.components().forEach((name, component) -> {
            String label = "{component=\"" + escape(name) + "\"}";
            out.add("servercore_component_up", label, component.healthy() ? 1 : 0);
            out.add("servercore_component_latency_seconds", label, component.latency().toNanos() / 1e9);
        });
        StringBuilder text = new StringBuilder();
        out.families.forEach((name, lines) -> {
            // The counters of the messaging service only ever grow until the server restarts.
            text.append("# TYPE ").append(name).append(name.startsWith("servercore_messaging_") ? " counter\n" : " gauge\n");
            lines.forEach(line -> text.append(line).append('\n'));
        });
        return text.toString();
    }

    private void add(String name, String labels, double value) {
        families.computeIfAbsent(name, key -> new ArrayList<>()).add(name + labels + " " + value);
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }
}
