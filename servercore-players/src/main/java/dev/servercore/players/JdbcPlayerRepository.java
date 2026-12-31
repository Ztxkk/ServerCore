package dev.servercore.players;

import dev.servercore.api.players.PlayerDataKey;
import dev.servercore.api.players.PlayerDataProvider;
import dev.servercore.api.players.PlayerHistoryEntry;
import dev.servercore.api.players.PlayerProfile;
import dev.servercore.api.players.PlayerSession;
import dev.servercore.api.storage.Migration;
import dev.servercore.api.storage.Storage;
import dev.servercore.common.Futures;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Player records and player data in the ServerCore database. Times are stored as epoch milliseconds. */
public final class JdbcPlayerRepository implements PlayerRepository, PlayerDataProvider {

    private static final Duration DATA_TIMEOUT = Duration.ofSeconds(40);
    private static final String PROFILE_COLUMNS = "uuid, name, first_seen, last_seen, last_server";

    private final Storage storage;
    private final String players;
    private final String sessions;
    private final String data;
    private final String statistics;

    public JdbcPlayerRepository(Storage storage, String tablePrefix) {
        this.storage = storage;
        this.players = tablePrefix + "players";
        this.sessions = tablePrefix + "player_sessions";
        this.data = tablePrefix + "player_data";
        this.statistics = tablePrefix + "player_statistics";
    }

    /** Creates the tables. */
    public CompletableFuture<Integer> migrate() {
        return storage.migrate("servercore-players", List.of(new Migration(1, "create player tables", dialect -> List.of(
                "CREATE TABLE IF NOT EXISTS " + players + " (uuid UUID NOT NULL PRIMARY KEY, name VARCHAR(32) NOT NULL, "
                        + "name_lower VARCHAR(32) NOT NULL, first_seen BIGINT NOT NULL, last_seen BIGINT NOT NULL, "
                        + "last_server VARCHAR(64))",
                "CREATE INDEX IF NOT EXISTS " + players + "_name ON " + players + " (name_lower, last_seen)",
                "CREATE TABLE IF NOT EXISTS " + sessions + " (id UUID NOT NULL PRIMARY KEY, uuid UUID NOT NULL, "
                        + "name VARCHAR(32) NOT NULL, proxy VARCHAR(64), last_server VARCHAR(64), "
                        + "connected_at BIGINT NOT NULL, ended_at BIGINT)",
                "CREATE INDEX IF NOT EXISTS " + sessions + "_player ON " + sessions + " (uuid, connected_at)",
                "CREATE TABLE IF NOT EXISTS " + data + " (uuid UUID NOT NULL, scope VARCHAR(16) NOT NULL, "
                        + "namespace VARCHAR(64) NOT NULL, name VARCHAR(64) NOT NULL, content " + dialect.longText() + ", "
                        + "revision BIGINT NOT NULL, PRIMARY KEY (uuid, scope, namespace, name))",
                "CREATE TABLE IF NOT EXISTS " + statistics + " (uuid UUID NOT NULL, statistic VARCHAR(64) NOT NULL, "
                        + "amount BIGINT NOT NULL, PRIMARY KEY (uuid, statistic))"))));
    }

    private static int execute(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, parameters);
            return statement.executeUpdate();
        }
    }

    private static void bind(PreparedStatement statement, Object... parameters) throws SQLException {
        for (int i = 0; i < parameters.length; i++) {
            Object value = parameters[i];
            if (value instanceof String || value == null) {
                statement.setString(i + 1, (String) value);
            } else {
                statement.setObject(i + 1, value instanceof Instant instant ? instant.toEpochMilli() : value);
            }
        }
    }

    // ---- profiles

    @Override
    public CompletableFuture<Optional<PlayerProfile>> find(UUID uuid) {
        return findOne("SELECT " + PROFILE_COLUMNS + " FROM " + players + " WHERE uuid = ?", uuid);
    }

    @Override
    public CompletableFuture<Optional<PlayerProfile>> findByName(String name) {
        return findOne("SELECT " + PROFILE_COLUMNS + " FROM " + players + " WHERE name_lower = ? ORDER BY last_seen DESC LIMIT 1",
                name.toLowerCase(Locale.ROOT));
    }

    private CompletableFuture<Optional<PlayerProfile>> findOne(String sql, Object parameter) {
        return storage.query(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement, parameter);
                try (ResultSet row = statement.executeQuery()) {
                    return row.next() ? Optional.of(new PlayerProfile(row.getObject(1, UUID.class), row.getString(2),
                            Instant.ofEpochMilli(row.getLong(3)), Instant.ofEpochMilli(row.getLong(4)),
                            Optional.ofNullable(row.getString(5)))) : Optional.empty();
                }
            }
        });
    }

    // ---- sessions

    @Override
    public CompletableFuture<List<PlayerHistoryEntry>> history(UUID uuid, int limit) {
        return storage.query(connection -> {
            // codeforge:ignore CF-S0110 -- only the table name is inserted, and its prefix is checked in JdbcStorage
            try (PreparedStatement statement = connection.prepareStatement("SELECT id, name, proxy, last_server, connected_at, "
                    + "ended_at FROM " + sessions + " WHERE uuid = ? ORDER BY connected_at DESC LIMIT ?")) {
                bind(statement, uuid, limit);
                List<PlayerHistoryEntry> entries = new ArrayList<>();
                try (ResultSet row = statement.executeQuery()) {
                    while (row.next()) {
                        long ended = row.getLong(6);
                        entries.add(new PlayerHistoryEntry(row.getObject(1, UUID.class), row.getString(2),
                                Optional.ofNullable(row.getString(3)), Optional.ofNullable(row.getString(4)),
                                Instant.ofEpochMilli(row.getLong(5)),
                                ended == 0 ? Optional.empty() : Optional.of(Instant.ofEpochMilli(ended))));
                    }
                }
                return entries;
            }
        });
    }

    @Override
    public CompletableFuture<Void> sessionStarted(PlayerSession session) {
        return storage.transaction(connection -> {
            // The end of a session that a crash left open is not known. The last sign of life is the best guess.
            execute(connection, "UPDATE " + sessions + " SET ended_at = COALESCE((SELECT last_seen FROM " + players
                    + " WHERE uuid = ?), connected_at) WHERE uuid = ? AND ended_at IS NULL", session.uuid(), session.uuid());
            execute(connection, storage.dialect().upsert(players, List.of("uuid"), List.of("first_seen"),
                            List.of("name", "name_lower", "last_seen"), List.of()),
                    session.uuid(), session.connectedAt(), session.name(), session.name().toLowerCase(Locale.ROOT),
                    session.connectedAt());
            execute(connection, "INSERT INTO " + sessions + " (id, uuid, name, proxy, last_server, connected_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?)", session.id(), session.uuid(), session.name(),
                    session.proxy().orElse(null), session.server().orElse(null), session.connectedAt());
            if (session.server().isPresent()) {
                execute(connection, "UPDATE " + players + " SET last_server = ? WHERE uuid = ?", session.server().get(),
                        session.uuid());
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> serverChanged(PlayerSession session, String serverId, Instant at) {
        return storage.transaction(connection -> {
            execute(connection, "UPDATE " + sessions + " SET last_server = ? WHERE id = ?", serverId, session.id());
            execute(connection, "UPDATE " + players + " SET last_server = ?, last_seen = ? WHERE uuid = ?", serverId, at,
                    session.uuid());
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> sessionEnded(PlayerSession session, Instant at) {
        return storage.transaction(connection -> {
            execute(connection, "UPDATE " + sessions + " SET ended_at = ? WHERE id = ? AND ended_at IS NULL", at, session.id());
            execute(connection, "UPDATE " + players + " SET last_seen = ? WHERE uuid = ?", at, session.uuid());
            return null;
        });
    }

    // ---- statistics

    @Override
    public CompletableFuture<Void> addStatistics(Map<StatisticKey, Long> changes) {
        String sql = storage.dialect().upsert(statistics, List.of("uuid", "statistic"), List.of(), List.of(), List.of("amount"));
        return storage.transaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (var change : new TreeMap<>(changes).entrySet()) {
                    bind(statement, change.getKey().uuid(), change.getKey().statistic(), change.getValue());
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Map<String, Long>> statistics(UUID uuid) {
        return storage.query(connection -> {
            // codeforge:ignore CF-S0110 -- only the table name is inserted, and its prefix is checked in JdbcStorage
            try (PreparedStatement statement = connection.prepareStatement("SELECT statistic, amount FROM " + statistics
                    + " WHERE uuid = ?")) {
                bind(statement, uuid);
                Map<String, Long> values = new TreeMap<>();
                try (ResultSet row = statement.executeQuery()) {
                    while (row.next()) {
                        values.put(row.getString(1), row.getLong(2));
                    }
                }
                return values;
            }
        });
    }

    // ---- data

    @Override
    public Optional<Stored> load(UUID uuid, PlayerDataKey<?> key) {
        return Futures.await(storage.query(connection -> {
            // codeforge:ignore CF-S0110 -- only the table name is inserted, and its prefix is checked in JdbcStorage
            try (PreparedStatement statement = connection.prepareStatement("SELECT content, revision FROM " + data
                    + " WHERE uuid = ? AND scope = ? AND namespace = ? AND name = ?")) {
                bind(statement, uuid, key.scope().name(), key.namespace(), key.name());
                try (ResultSet row = statement.executeQuery()) {
                    return row.next() ? Optional.of(new Stored(Optional.ofNullable(row.getString(1)), row.getLong(2)))
                            : Optional.<Stored>empty();
                }
            }
        }), DATA_TIMEOUT);
    }

    /** A removed value keeps its row, so that revisions never repeat. */
    @Override
    public boolean save(UUID uuid, PlayerDataKey<?> key, long expectedRevision, Optional<String> json) {
        return Futures.await(storage.query(connection -> {
            if (expectedRevision > 0) {
                return execute(connection, "UPDATE " + data + " SET content = ?, revision = revision + 1 WHERE uuid = ? "
                                + "AND scope = ? AND namespace = ? AND name = ? AND revision = ?", json.orElse(null), uuid,
                        key.scope().name(), key.namespace(), key.name(), expectedRevision) == 1;
            }
            try {
                return execute(connection, "INSERT INTO " + data + " (uuid, scope, namespace, name, content, revision) "
                                + "VALUES (?, ?, ?, ?, ?, 1)", uuid, key.scope().name(), key.namespace(), key.name(),
                        json.orElse(null)) == 1;
            } catch (SQLException e) {
                if (e.getSQLState() != null && e.getSQLState().startsWith("23")) {
                    return false; // Another server created the value first.
                }
                throw e;
            }
        }), DATA_TIMEOUT);
    }
}
