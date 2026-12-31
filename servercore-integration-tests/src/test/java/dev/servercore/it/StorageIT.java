package dev.servercore.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.storage.Migration;
import dev.servercore.api.storage.StorageSettings;
import dev.servercore.common.Futures;
import dev.servercore.storage.JdbcStorage;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StorageIT {

    private static final Duration LIMIT = Duration.ofSeconds(60);

    private static JdbcStorage open(String type, String prefix) {
        return JdbcStorage.open(JdbcStorage.builtInProviders(), Backends.storageSettings(type, prefix));
    }

    private static <T> T await(CompletableFuture<T> future) {
        return Futures.await(future, LIMIT);
    }

    private static ErrorCode codeOf(CompletableFuture<?> future) {
        return assertThrows(ServerCoreException.class, () -> await(future)).code();
    }

    private static int update(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            return statement.executeUpdate();
        }
    }

    private static long number(JdbcStorage storage, String sql) {
        return await(storage.query(connection -> {
            try (var statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
                result.next();
                return result.getLong(1);
            }
        }));
    }

    private static List<Migration> schema(String table) {
        return List.of(
                Migration.of(1, "create", "CREATE TABLE IF NOT EXISTS " + table
                        + " (id UUID NOT NULL PRIMARY KEY, points BIGINT NOT NULL, name VARCHAR(50) NOT NULL)"),
                new Migration(2, "add text", dialect -> List.of(
                        "ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS body " + dialect.longText())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void migrationsRunOnceEvenWhenServersStartTogether(String type) {
        String prefix = Backends.uniqueName() + "_";
        List<JdbcStorage> servers = IntStream.range(0, 5).mapToObj(i -> open(type, prefix)).toList();
        try {
            var results = servers.stream().map(server -> server.migrate("demo", schema(prefix + "demo"))).toList();
            assertEquals(2, results.stream().mapToInt(StorageIT::await).sum());
            JdbcStorage server = servers.getFirst();
            assertEquals(0, await(server.migrate("demo", schema(prefix + "demo"))));
            assertEquals(ErrorCode.INVALID, codeOf(server.migrate("demo", schema(prefix + "edited"))));
            assertEquals(ErrorCode.INVALID, codeOf(server.migrate("demo", schema(prefix + "demo").subList(0, 1))));
            assertEquals(ErrorCode.INVALID, codeOf(server.migrate("demo", schema(prefix + "demo").subList(1, 2))));
        } finally {
            servers.forEach(JdbcStorage::close);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void valuesUuidsAndUpsertsWork(String type) {
        String prefix = Backends.uniqueName() + "_";
        String table = prefix + "demo";
        try (JdbcStorage storage = open(type, prefix)) {
            await(storage.migrate("demo", schema(table)));
            UUID id = UUID.randomUUID();
            String text = "'; DROP TABLE x; -- ü€😀 " + "x".repeat(100_000);
            String upsert = storage.dialect().upsert(table, List.of("id"), List.of(), List.of("name", "body"), List.of("points"));
            await(storage.query(connection -> update(connection, upsert, id, "first", "a", 5L)));
            await(storage.query(connection -> update(connection, upsert, id, "second", text, 7L)));
            await(storage.query(connection -> {
                // codeforge:ignore CF-S0110 -- the test creates the table name itself
                try (PreparedStatement statement = connection.prepareStatement("SELECT id, name, body, points FROM " + table
                        + " WHERE id = ?")) {
                    statement.setObject(1, id);
                    try (ResultSet result = statement.executeQuery()) {
                        assertTrue(result.next());
                        assertEquals(id, result.getObject(1, UUID.class));
                        assertEquals("second", result.getString(2));
                        assertEquals(text, result.getString(3));
                        assertEquals(12, result.getLong(4));
                        assertFalse(result.next());
                    }
                }
                return null;
            }));
            assertEquals(ErrorCode.CONFLICT, codeOf(storage.query(connection -> update(connection,
                    "INSERT INTO " + table + " (id, points, name) VALUES (?, 1, 'x')", id))));
            assertEquals(ErrorCode.INTERNAL, codeOf(storage.query(connection -> update(connection, "SELEKT 1"))));
            assertTrue(await(storage.ping()).toNanos() > 0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void failedTransactionsLeaveNothingBehind(String type) {
        String prefix = Backends.uniqueName() + "_";
        String table = prefix + "demo";
        try (JdbcStorage storage = open(type, prefix)) {
            await(storage.migrate("demo", schema(table)));
            assertEquals(ErrorCode.INTERNAL, codeOf(storage.transaction(connection -> {
                update(connection, "INSERT INTO " + table + " (id, points, name) VALUES (?, 1, 'x')", UUID.randomUUID());
                throw new IllegalStateException("abort");
            })));
            assertEquals(0, number(storage, "SELECT COUNT(*) FROM " + table));
            // The connection goes back to the pool in auto-commit mode.
            for (int i = 0; i < 8; i++) {
                await(storage.query(connection -> update(connection, "INSERT INTO " + table
                        + " (id, points, name) VALUES (?, 1, 'x')", UUID.randomUUID())));
            }
            assertEquals(8, number(storage, "SELECT COUNT(*) FROM " + table));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void deadlocksAreRepeated(String type) {
        String prefix = Backends.uniqueName() + "_";
        String table = prefix + "demo";
        try (JdbcStorage storage = open(type, prefix)) {
            await(storage.migrate("demo", schema(table)));
            UUID a = UUID.randomUUID();
            UUID b = UUID.randomUUID();
            for (UUID id : List.of(a, b)) {
                await(storage.query(connection -> update(connection, "INSERT INTO " + table
                        + " (id, points, name) VALUES (?, 0, 'x')", id)));
            }
            CyclicBarrier bothHoldOneRow = new CyclicBarrier(2);
            AtomicInteger attempts = new AtomicInteger();
            List<CompletableFuture<Void>> transactions = new ArrayList<>();
            for (List<UUID> order : List.of(List.of(a, b), List.of(b, a))) {
                transactions.add(storage.transaction(connection -> {
                    boolean first = attempts.incrementAndGet() <= 2;
                    String sql = "UPDATE " + table + " SET points = points + 1 WHERE id = ?";
                    update(connection, sql, order.get(0));
                    if (first) {
                        try {
                            bothHoldOneRow.await(5, TimeUnit.SECONDS);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    }
                    update(connection, sql, order.get(1));
                    return null;
                }));
            }
            transactions.forEach(StorageIT::await);
            assertEquals(3, attempts.get(), "the database aborted one transaction");
            assertEquals(4, number(storage, "SELECT SUM(points) FROM " + table));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mariadb", "postgresql"})
    void outagesAndWrongCredentialsAreReportedAndRecovered(String type) throws Exception {
        StorageSettings direct = Backends.storageSettings(type, "x_");
        ServerCoreException denied = assertThrows(ServerCoreException.class, () -> JdbcStorage.open(
                JdbcStorage.builtInProviders(), new StorageSettings(type, direct.host(), direct.port(), direct.database(),
                        direct.username(), "wrong-password", false, 2, Duration.ofSeconds(2), "x_")));
        assertEquals(ErrorCode.UNAUTHORIZED, denied.code());
        assertFalse(denied.getMessage().contains("wrong-password") || direct.toString().contains(direct.password()));

        try (TcpProxy proxy = new TcpProxy(direct.host(), direct.port());
                JdbcStorage storage = JdbcStorage.open(JdbcStorage.builtInProviders(), new StorageSettings(type, "127.0.0.1",
                        proxy.port(), direct.database(), direct.username(), direct.password(), false, 2,
                        Duration.ofSeconds(1), "x_"))) {
            await(storage.ping());
            proxy.setDown(true);
            assertEquals(ErrorCode.UNAVAILABLE, codeOf(storage.ping()));
            proxy.setDown(false);
            Eventually.eventually("the pool recovers", () -> !storage.ping().handle((value, failure) -> failure != null).join());
        }
    }
}
