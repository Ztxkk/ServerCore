package dev.servercore.admin;

import dev.servercore.admin.Http.Response;
import dev.servercore.common.Futures;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Queries for the history of one network. */
final class HistoryApi {

    private static final Map<String, Duration> PERIODS = Map.of("1h", Duration.ofHours(1), "8h", Duration.ofHours(8),
            "24h", Duration.ofHours(24), "7d", Duration.ofDays(7), "30d", Duration.ofDays(30));

    private record EventsView(List<AdminEvent> events, String next) {
    }

    private final History history;

    HistoryApi(History history) {
        this.history = history;
    }

    Response chart(UUID network, Map<String, String> query, Duration sampleInterval) {
        Duration period = PERIODS.get(query.getOrDefault("period", "8h"));
        if (period == null) {
            throw new HttpFailure(400, "INVALID", "The period must be one of 1h, 8h, 24h, 7d and 30d");
        }
        return Response.json(Futures.await(history.chart(network, period, sampleInterval), AdminServer.ANSWER_LIMIT));
    }

    Response events(UUID network, Map<String, String> query) {
        try {
            String[] before = query.getOrDefault("before", "").split("_", 2);
            String player = query.get("player");
            int limit = Math.clamp(Integer.parseInt(query.getOrDefault("limit", "50")), 1, 200);
            List<AdminEvent> events = Futures.await(history.events(network, new History.EventQuery(
                    query.containsKey("kind") ? AdminEvent.Kind.valueOf(query.get("kind")) : null, query.get("server"),
                    player == null ? null : UUID.fromString(player),
                    before.length == 2 ? Instant.ofEpochMilli(Long.parseLong(before[0])) : null,
                    before.length == 2 ? UUID.fromString(before[1]) : null, limit)), AdminServer.ANSWER_LIMIT);
            String next = events.size() < limit ? null
                    : events.getLast().at().toEpochMilli() + "_" + events.getLast().id();
            return Response.json(new EventsView(events, next));
        } catch (IllegalArgumentException e) {
            throw new HttpFailure(400, "INVALID", "A filter has an unknown value");
        }
    }
}
