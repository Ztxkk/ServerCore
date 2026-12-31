package dev.servercore.admin;

import dev.servercore.admin.Accounts.HostedNetwork;
import dev.servercore.api.servers.ServerInfo;
import dev.servercore.api.servers.ServerStatus;
import dev.servercore.core.NetworkReport;
import dev.servercore.core.NetworkReport.Component;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Checks reports of networks that belong to strangers, and turns them into history. */
final class Reports {

    static final int MAX_SERVERS = 50;
    private static final int MAX_EVENTS = 20;
    private static final String ID = "[A-Za-z0-9][A-Za-z0-9_.-]{0,63}";
    private static final Set<String> COMPONENTS = Set.of("redis", "database", "registry");
    private static final Set<String> METRICS = Set.of("tps", "cpu.load", "memory.used", "memory.max", "messaging.published",
            "messaging.publish-failed", "messaging.handled", "messaging.handler-failed", "messaging.retried",
            "messaging.dead-lettered", "messaging.dropped", "messaging.rejected");

    private Reports() {
    }

    private static HttpFailure invalid(String what) {
        return new HttpFailure(400, "INVALID", "The report contains " + what);
    }

    private static boolean isText(String text, int length) {
        return text != null && text.length() <= length && text.chars().noneMatch(Character::isISOControl);
    }

    /** Refuses values that cannot be true and drops everything the dashboard does not need. */
    static NetworkReport check(NetworkReport report, Instant now) {
        if (report.servers() == null || report.servers().size() > MAX_SERVERS || report.components() == null
                || report.components().size() > COMPONENTS.size()) {
            throw invalid("more than " + MAX_SERVERS + " servers, or no list of them");
        }
        Set<String> ids = new HashSet<>();
        List<ServerInfo> servers = report.servers().stream().map(server -> {
            if (server == null || server.id() == null || !server.id().matches(ID) || !ids.add(server.id())) {
                throw invalid("a server without a valid ID of its own");
            }
            if (!isText(server.name(), 100) || server.platform() == null || server.status() == null || server.startedAt() == null
                    || server.lastHeartbeat() == null || server.playerCount() < 0 || server.playerCount() > 1_000_000) {
                throw invalid("wrong values of a server");
            }
            Map<String, Double> metrics = new HashMap<>(server.metrics());
            metrics.entrySet().removeIf(entry -> !METRICS.contains(entry.getKey()) || !(entry.getValue() >= 0 && entry.getValue() < 1e18));
            return new ServerInfo(server.id(), server.name(), server.platform(), server.status(), server.maintenance(),
                    server.playerCount(), Math.clamp(server.maxPlayers(), 0, 1_000_000), Optional.empty(),
                    past(server.startedAt(), now), past(server.lastHeartbeat(), now), Map.of(), metrics);
        }).toList();
        Set<String> names = new HashSet<>();
        for (Component component : report.components()) {
            if (component == null || component.name() == null || !COMPONENTS.contains(component.name())
                    || !names.add(component.name()) || !isText(component.detail(), 200)
                    || !(component.latencyMs() >= 0 && component.latencyMs() < 1e9)) {
                throw invalid("wrong values of a backend");
            }
        }
        return new NetworkReport(servers, List.copyOf(report.components()));
    }

    private static Instant past(Instant time, Instant now) {
        return time.isAfter(now) ? now : time.isBefore(Instant.EPOCH) ? Instant.EPOCH : time;
    }

    /** Compares two reports. The first report of a network is no event. */
    static List<AdminEvent> events(HostedNetwork before, NetworkReport report) {
        if (before.report() == null) {
            return List.of();
        }
        Map<String, ServerInfo> known = byId(before.report());
        return report.servers().stream()
                .filter(server -> !known.containsKey(server.id()) || known.get(server.id()).status() != server.status())
                .limit(MAX_EVENTS)
                .map(server -> AdminEvent.serverStatus(server.id(),
                        known.containsKey(server.id()) ? known.get(server.id()).status().name() : null, server.status().name()))
                .toList();
    }

    static List<History.Sample> samples(HostedNetwork before, NetworkReport report, Instant now) {
        Map<String, ServerInfo> known = before.report() == null ? Map.of() : byId(before.report());
        double seconds = before.report() == null ? 0 : Duration.between(before.reportedAt(), now).toMillis() / 1000.0;
        return report.servers().stream().filter(server -> server.status().isAlive()).map(server -> {
            Map<String, Double> metrics = server.metrics();
            ServerInfo last = known.get(server.id());
            boolean comparable = last != null && seconds > 0 && last.startedAt().equals(server.startedAt());
            return new History.Sample(server.id(), server.platform().isBackend() || server.platform().isProxy()
                    ? (double) server.playerCount() : null, metrics.get("tps"), metrics.get("cpu.load"), metrics.get("memory.used"),
                    comparable ? rate(last, server, "messaging.published", seconds) : null,
                    comparable ? rate(last, server, "messaging.handled", seconds) : null);
        }).toList();
    }

    private static double rate(ServerInfo last, ServerInfo server, String metric, double seconds) {
        return Math.max(0, server.metrics().getOrDefault(metric, 0.0) - last.metrics().getOrDefault(metric, 0.0)) / seconds;
    }

    static Double latency(NetworkReport report, String name) {
        return report.components().stream().filter(component -> component.name().equals(name) && component.healthy())
                .map(Component::latencyMs).findFirst().orElse(null);
    }

    /** Without reports nobody knows the state of the servers. */
    static List<ServerInfo> servers(HostedNetwork network, boolean outdated) {
        if (network.report() == null) {
            return List.of();
        }
        return network.report().servers().stream().map(server -> !outdated || !server.status().isAlive() ? server
                : new ServerInfo(server.id(), server.name(), server.platform(), ServerStatus.UNAVAILABLE, server.maintenance(),
                        server.playerCount(), server.maxPlayers(), server.address(), server.startedAt(), server.lastHeartbeat(),
                        server.metadata(), server.metrics())).toList();
    }

    private static Map<String, ServerInfo> byId(NetworkReport report) {
        return report.servers().stream().collect(Collectors.toMap(ServerInfo::id, Function.identity()));
    }
}
