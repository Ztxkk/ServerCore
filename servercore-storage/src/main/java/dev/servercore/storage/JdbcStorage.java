package dev.servercore.storage;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.storage.Migration;
import dev.servercore.api.storage.SqlDialect;
import dev.servercore.api.storage.SqlFunction;
import dev.servercore.api.storage.Storage;
import dev.servercore.api.storage.StorageProvider;
import dev.servercore.api.storage.StorageSettings;
import dev.servercore.common.BoundedExecutor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Storage on any JDBC data source. */
public final class JdbcStorage implements Storage, AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(JdbcStorage.class);
    private static final int MAX_PENDING = 4096;
    private static final int MAX_TRANSACTION_ATTEMPTS = 3;

    private final SqlDialect dialect;
    private final DataSource dataSource;
    private final String migrationTable;
    private final BoundedExecutor executor;

    private JdbcStorage(StorageProvider provider, DataSource dataSource, String tablePrefix) {
        this.dialect = provider.dialect();
        this.dataSource = dataSource;
        this.migrationTable = tablePrefix + "migrations";
        this.executor = new BoundedExecutor("database", MAX_PENDING, Duration.ofSeconds(10), JdbcStorage::translate);
    }

    /** Connects to the database. Blocks. */
    public static JdbcStorage open(List<StorageProvider> providers, StorageSettings settings) {
        if (!settings.tablePrefix().matches("[a-z][a-z0-9_]{0,31}")) {
            throw new ServerCoreException(ErrorCode.INVALID,
                    "The table prefix must consist of up to 32 lower-case letters, digits and underscores");
        }
        StorageProvider provider = providers.stream().filter(candidate -> candidate.id().equals(settings.type())).findFirst()
                .orElseThrow(() -> new ServerCoreException(ErrorCode.INVALID, "Unknown storage type '" + settings.type()
                        + "'. Available: " + providers.stream().map(StorageProvider::id).sorted().toList()));
        try {
            return new JdbcStorage(provider, provider.open(settings), settings.tablePrefix());
        } catch (Exception e) {
            // The pool wraps the exception of the driver.
            Throwable cause = e instanceof RuntimeException && e.getCause() instanceof SQLException sql ? sql : e;
            throw translate(cause);
        }
    }

    public static List<StorageProvider> builtInProviders() {
        return List.of(new MariaDbProvider(), new PostgresProvider());
    }

    @Override
    public SqlDialect dialect() {
        return dialect;
    }

    @Override
    public <R> CompletableFuture<R> query(SqlFunction<R> work) {
        return executor.submit(() -> {
            try (Connection connection = dataSource.getConnection()) {
                return work.apply(connection);
            }
        });
    }

    @Override
    public <R> CompletableFuture<R> transaction(SqlFunction<R> work) {
        return executor.submit(() -> {
            for (int attempt = 1; ; attempt++) {
                try (Connection connection = dataSource.getConnection()) {
                    return runTransaction(connection, work);
                } catch (SQLException e) {
                    if (!isTransactionConflict(e) || attempt >= MAX_TRANSACTION_ATTEMPTS) {
                        throw e;
                    }
                    LOGGER.debug("Repeating a transaction after a conflict", e);
                    Thread.sleep(ThreadLocalRandom.current().nextInt(5, 25) * attempt);
                }
            }
        });
    }

    private static <R> R runTransaction(Connection connection, SqlFunction<R> work) throws SQLException {
        connection.setAutoCommit(false);
        try {
            R result = work.apply(connection);
            connection.commit();
            return result;
        } catch (Throwable failure) {
            try {
                connection.rollback();
            } catch (SQLException e) {
                failure.addSuppressed(e);
            }
            throw failure;
        } finally {
            if (!connection.isClosed()) {
                connection.setAutoCommit(true);
            }
        }
    }

    @Override
    public CompletableFuture<Integer> migrate(String namespace, List<Migration> migrations) {
        for (int i = 0; i < migrations.size(); i++) {
            if (migrations.get(i).version() != i + 1) {
                return CompletableFuture.failedFuture(new ServerCoreException(ErrorCode.INVALID,
                        "The migrations of '" + namespace + "' must be numbered 1, 2, 3 and so on"));
            }
        }
        return query(connection -> {
            dialect.lock(connection, migrationTable);
            try {
                return migrate(connection, namespace, migrations);
            } finally {
                dialect.unlock(connection, migrationTable);
            }
        });
    }

    private int migrate(Connection connection, String namespace, List<Migration> migrations) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            // codeforge:ignore CF-S0110 -- only the table name is inserted, and its prefix is checked in open()
            statement.execute("CREATE TABLE IF NOT EXISTS " + migrationTable + " (namespace VARCHAR(64) NOT NULL, "
                    + "version INT NOT NULL, description VARCHAR(255) NOT NULL, checksum CHAR(64) NOT NULL, "
                    + "applied_at BIGINT NOT NULL, PRIMARY KEY (namespace, version))");
        }
        Map<Integer, String> applied = new HashMap<>();
        // codeforge:ignore CF-S0110 -- only the table name is inserted, and its prefix is checked in open()
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT version, checksum FROM " + migrationTable + " WHERE namespace = ?")) {
            statement.setString(1, namespace);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    applied.put(result.getInt(1), result.getString(2));
                }
            }
        }
        if (applied.size() > migrations.size()) {
            throw new ServerCoreException(ErrorCode.INVALID, "The schema of '" + namespace
                    + "' was created by a newer version. Update this server.");
        }
        int count = 0;
        for (Migration migration : migrations) {
            List<String> statements = migration.statements().apply(dialect);
            String checksum = checksum(statements);
            String known = applied.get(migration.version());
            if (known != null) {
                if (!known.equals(checksum)) {
                    throw new ServerCoreException(ErrorCode.INVALID, "Migration " + migration.version() + " of '" + namespace
                            + "' was edited after it had been applied");
                }
                continue;
            }
            runTransaction(connection, transaction -> {
                try (Statement statement = transaction.createStatement()) {
                    for (String sql : statements) {
                        statement.execute(sql);
                    }
                }
                // codeforge:ignore CF-S0110 -- only the table name is inserted, and its prefix is checked in open()
                try (PreparedStatement insert = transaction.prepareStatement("INSERT INTO " + migrationTable
                        + " (namespace, version, description, checksum, applied_at) VALUES (?, ?, ?, ?, ?)")) {
                    insert.setString(1, namespace);
                    insert.setInt(2, migration.version());
                    insert.setString(3, migration.description());
                    insert.setString(4, checksum);
                    insert.setLong(5, System.currentTimeMillis());
                    insert.executeUpdate();
                }
                return null;
            });
            LOGGER.info("Applied migration {}/{}: {}", namespace, migration.version(), migration.description());
            count++;
        }
        return count;
    }

    private static String checksum(List<String> statements) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(String.join(";\n", statements).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Checks the connection and returns the latency. */
    public CompletableFuture<Duration> ping() {
        long start = System.nanoTime();
        return query(connection -> {
            if (!connection.isValid(2)) {
                throw new ServerCoreException(ErrorCode.UNAVAILABLE, "The database did not answer");
            }
            return Duration.ofNanos(System.nanoTime() - start);
        });
    }

    private static boolean isTransactionConflict(SQLException e) {
        String state = e.getSQLState();
        return state != null && state.startsWith("40");
    }

    /** Converts a database failure. The message contains no SQL, host name or credential. */
    static ServerCoreException translate(Throwable failure) {
        if (failure instanceof ServerCoreException known) {
            return known;
        }
        if (failure instanceof InterruptedException) {
            return new ServerCoreException(ErrorCode.CLOSED, "The database operation was interrupted", failure);
        }
        if (!(failure instanceof SQLException sql)) {
            return new ServerCoreException(ErrorCode.INTERNAL, "The database operation failed", failure);
        }
        String state = sql.getSQLState() == null ? "" : sql.getSQLState();
        if (state.startsWith("28")) {
            return new ServerCoreException(ErrorCode.UNAUTHORIZED, "The database rejected the credentials", sql);
        }
        if (sql instanceof SQLTransientConnectionException || state.startsWith("08") || state.startsWith("57P")) {
            return new ServerCoreException(ErrorCode.UNAVAILABLE,
                    "The database cannot be reached or all connections are busy", sql);
        }
        if (sql instanceof SQLTimeoutException) {
            return new ServerCoreException(ErrorCode.TIMEOUT, "The database did not answer in time", sql);
        }
        if (state.startsWith("23") || state.startsWith("40")) {
            return new ServerCoreException(ErrorCode.CONFLICT, "The change conflicts with existing data", sql);
        }
        return new ServerCoreException(ErrorCode.INTERNAL, "The database operation failed", sql);
    }

    @Override
    public void close() {
        executor.close();
        if (dataSource instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                LOGGER.warn("Cannot close the connection pool", e);
            }
        }
    }
}
