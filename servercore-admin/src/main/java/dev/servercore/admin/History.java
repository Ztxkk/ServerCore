package dev.servercore.admin;

import dev.servercore.api.storage.Migration;
import dev.servercore.api.storage.SqlDialect;
import dev.servercore.api.storage.Storage;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Samples and events in the ServerCore database. Times are stored as epoch milliseconds. */
final class History {

    /** Load of a server at one moment. Unknown values are null. */
    record Sample(String server, Double players, Double tps, Double cpu, Double memory, Double sent, Double handled) {
    }

    /**
     * Answer to a query. Points are arrays because there are many of them.
     *
     * @param servers points per server: time, players, TPS, CPU load (0 to 1), used memory in bytes, messages sent per
     *                second, messages handled per second
     * @param health  points: time, latency of Redis in ms, latency of the database in ms
     */
    record Chart(long from, long to, long step, Map<String, List<Double[]>> servers, List<Double[]> health) {
    }

    /** The network of this installation. Hosted networks have random IDs. */
    static final UUID OWN = new UUID(0, 0);

    record EventQuery(AdminEvent.Kind kind, String server, UUID player, Instant beforeTime, UUID beforeId, int limit) {
    }

    private static final int MAX_POINTS = 180;
    private static final List<String> SAMPLE_VALUES = List.of("players", "tps", "cpu", "memory", "sent", "handled");

    private final Storage storage;
    private final String samples;
    private final String health;
    private final String events;

    History(Storage storage, String tablePrefix) {
        this.storage = storage;
        this.samples = tablePrefix + "admin_samples";
        this.health = tablePrefix + "admin_health";
        this.events = tablePrefix + "admin_events";
    }

    CompletableFuture<Integer> migrate() {
        return storage.migrate("servercore-admin", List.of(Migration.of(1, "create history tables",
                "CREATE TABLE IF NOT EXISTS " + samples + " (sampled_at BIGINT NOT NULL, server VARCHAR(64) NOT NULL, "
                        + "players DOUBLE PRECISION, tps DOUBLE PRECISION, cpu DOUBLE PRECISION, memory DOUBLE PRECISION, "
                        + "sent DOUBLE PRECISION, handled DOUBLE PRECISION, PRIMARY KEY (sampled_at, server))",
                "CREATE TABLE IF NOT EXISTS " + health + " (sampled_at BIGINT NOT NULL PRIMARY KEY, "
                        + "redis_ms DOUBLE PRECISION, database_ms DOUBLE PRECISION)",
                "CREATE TABLE IF NOT EXISTS " + events + " (id UUID NOT NULL PRIMARY KEY, happened_at BIGINT NOT NULL, "
                        + "kind VARCHAR(32) NOT NULL, server VARCHAR(64), player UUID, player_name VARCHAR(32), "
                        + "user_name VARCHAR(32), old_value VARCHAR(64), new_value VARCHAR(64))",
                "CREATE INDEX IF NOT EXISTS " + events + "_time ON " + events + " (happened_at, id)",
                "CREATE INDEX IF NOT EXISTS " + events + "_player ON " + events + " (player, happened_at)"),
                new Migration(2, "separate networks", dialect -> List.of(
                        addNetwork(dialect, samples, "sampled_at, server"), addNetwork(dialect, health, "sampled_at"),
                        addNetwork(dialect, events, "id"),
                        "CREATE INDEX IF NOT EXISTS " + samples + "_time ON " + samples + " (sampled_at)",
                        "CREATE INDEX IF NOT EXISTS " + health + "_time ON " + health + " (sampled_at)",
                        "CREATE INDEX IF NOT EXISTS " + events + "_network ON " + events + " (network, happened_at, id)"))));
    }

    /** One statement, so that the table never lacks its key. */
    private static String addNetwork(SqlDialect dialect, String table, String key) {
        return "ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS network UUID NOT NULL DEFAULT '" + OWN + "', "
                + (dialect.id().equals("postgresql") ? "DROP CONSTRAINT IF EXISTS " + table + "_pkey" : "DROP PRIMARY KEY")
                + ", ADD PRIMARY KEY (network, " + key + ")";
    }

    static void bind(PreparedStatement statement, Object... parameters) throws SQLException {
        for (int i = 0; i < parameters.length; i++) {
            Object value = parameters[i];
            switch (value) {
                case null -> statement.setNull(i + 1, java.sql.Types.NULL);
                case Instant instant -> statement.setLong(i + 1, instant.toEpochMilli());
                case String text -> statement.setString(i + 1, text);
                default -> statement.setObject(i + 1, value);
            }
        }
    }

    // ---- writing

    /** Writes the samples of one moment. Writing the same moment again replaces them. */
    CompletableFuture<Void> addSamples(UUID network, Instant at, List<Sample> values, Double redisMillis, Double databaseMillis) {
        String sampleSql = storage.dialect().upsert(samples, List.of("network", "sampled_at", "server"), List.of(), SAMPLE_VALUES, List.of());
        String healthSql = storage.dialect().upsert(health, List.of("network", "sampled_at"), List.of(),
                List.of("redis_ms", "database_ms"), List.of());
        return storage.transaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sampleSql)) {
                for (Sample sample : values) {
                    bind(statement, network, at, sample.server(), sample.players(), sample.tps(), sample.cpu(), sample.memory(),
                            sample.sent(), sample.handled());
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            try (PreparedStatement statement = connection.prepareStatement(healthSql)) {
                bind(statement, network, at, redisMillis, databaseMillis);
                statement.executeUpdate();
            }
            return null;
        });
    }

    /** Writes events. Writing the same event again has no effect. */
    CompletableFuture<Void> addEvents(UUID network, List<AdminEvent> values) {
        String sql = storage.dialect().upsert(events, List.of("network", "id"), List.of("happened_at", "server", "player", "player_name",
                "user_name", "old_value", "new_value"), List.of("kind"), List.of());
        return storage.transaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (AdminEvent event : values) {
                    bind(statement, network, event.id(), event.at(), event.server(), event.player(), event.playerName(), event.user(),
                            event.from(), event.to(), event.kind().name());
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            return null;
        });
    }

    /** Deletes everything that is older than the given time. */
    CompletableFuture<Integer> deleteBefore(Instant time) {
        return storage.query(connection -> {
            int deleted = 0;
            for (String sql : List.of("DELETE FROM " + samples + " WHERE sampled_at < ?",
                    "DELETE FROM " + health + " WHERE sampled_at < ?", "DELETE FROM " + events + " WHERE happened_at < ?")) {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    bind(statement, time);
                    deleted += statement.executeUpdate();
                }
            }
            return deleted;
        });
    }

    /** Deletes everything about a network. */
    CompletableFuture<Void> delete(UUID network) {
        return storage.query(connection -> {
            for (String table : List.of(samples, health, events)) {
                // codeforge:ignore CF-S0110 -- only the names of the three tables are inserted, and their prefix is checked in JdbcStorage
                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM " + table + " WHERE network = ?")) {
                    bind(statement, network);
                    statement.executeUpdate();
                }
            }
            return null;
        });
    }

    // ---- reading

    /**
     * Averages the samples of a period.
     *
     * @param minStep time between two samples; a finer resolution would only contain gaps
     */
    // shortcut: averages the raw samples on every request, about a million rows for 10 servers and 30 days.
    // Store hourly averages when larger networks or longer periods are needed.
    CompletableFuture<Chart> chart(UUID network, Duration period, Duration minStep) {
        long now = System.currentTimeMillis();
        // Whole multiples of the sample interval, so that every step contains the same number of samples.
        long multiple = Math.max(1, Math.ceilDiv(period.toMillis(), MAX_POINTS * minStep.toMillis()));
        long step = multiple * minStep.toMillis();
        long from = Math.floorDiv(now - period.toMillis(), step) * step;
        return storage.query(connection -> {
            Map<String, List<Double[]>> servers = new TreeMap<>();
            read(connection, "SELECT sampled_at - MOD(sampled_at, ?), " + averages(SAMPLE_VALUES) + ", server FROM " + samples
                    + " WHERE network = ? AND sampled_at >= ? GROUP BY 1, server ORDER BY 1", step, network, from, row ->
                    servers.computeIfAbsent(row.getString(SAMPLE_VALUES.size() + 2), id -> new ArrayList<>())
                            .add(numbers(row, SAMPLE_VALUES.size() + 1)));
            List<Double[]> healthPoints = new ArrayList<>();
            read(connection, "SELECT sampled_at - MOD(sampled_at, ?), " + averages(List.of("redis_ms", "database_ms")) + " FROM "
                    + health + " WHERE network = ? AND sampled_at >= ? GROUP BY 1 ORDER BY 1", step, network, from, row -> healthPoints.add(numbers(row, 3)));
            return new Chart(from, now, step, servers, healthPoints);
        });
    }

    private static String averages(List<String> columns) {
        return String.join(", ", columns.stream().map(column -> "AVG(" + column + ")").toList());
    }

    private interface RowReader {
        void read(ResultSet row) throws SQLException;
    }

    private static void read(Connection connection, String sql, long step, UUID network, long from, RowReader reader)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, step, network, from);
            try (ResultSet row = statement.executeQuery()) {
                while (row.next()) {
                    reader.read(row);
                }
            }
        }
    }

    private static Double[] numbers(ResultSet row, int count) throws SQLException {
        Double[] values = new Double[count];
        for (int i = 0; i < count; i++) {
            double value = row.getDouble(i + 1);
            values[i] = row.wasNull() ? null : Math.round(value * 1000) / 1000.0;
        }
        return values;
    }

    /** Returns the newest events first. */
    CompletableFuture<List<AdminEvent>> events(UUID network, EventQuery query) {
        List<String> conditions = new ArrayList<>(List.of("network = ?"));
        List<Object> parameters = new ArrayList<>(List.of(network));
        if (query.kind() != null) {
            conditions.add("kind = ?");
            parameters.add(query.kind().name());
        }
        if (query.server() != null) {
            conditions.add("(server = ? OR old_value = ?)");
            parameters.addAll(List.of(query.server(), query.server()));
        }
        if (query.player() != null) {
            conditions.add("player = ?");
            parameters.add(query.player());
        }
        if (query.beforeTime() != null) {
            conditions.add("(happened_at < ? OR happened_at = ? AND id < ?)");
            parameters.addAll(Arrays.asList(query.beforeTime(), query.beforeTime(), query.beforeId()));
        }
        parameters.add(query.limit());
        String sql = String.format(Locale.ROOT, "SELECT id, happened_at, kind, server, player, player_name, user_name, "
                + "old_value, new_value FROM %s WHERE %s ORDER BY happened_at DESC, id DESC LIMIT ?", events,
                String.join(" AND ", conditions));
        return storage.query(connection -> {
            List<AdminEvent> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement, parameters.toArray());
                try (ResultSet row = statement.executeQuery()) {
                    while (row.next()) {
                        result.add(new AdminEvent(row.getObject(1, UUID.class), Instant.ofEpochMilli(row.getLong(2)),
                                AdminEvent.Kind.valueOf(row.getString(3)), row.getString(4), row.getObject(5, UUID.class),
                                row.getString(6), row.getString(7), row.getString(8), row.getString(9)));
                    }
                }
            }
            return result;
        });
    }
}
