package dev.servercore.storage;

import dev.servercore.api.storage.SqlDialect;
import dev.servercore.api.storage.StorageProvider;
import dev.servercore.api.storage.StorageSettings;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.ssl.DefaultJavaSSLFactory;

/** PostgreSQL 14 or newer. */
public final class PostgresProvider implements StorageProvider {

    @Override
    public String id() {
        return "postgresql";
    }

    @Override
    public SqlDialect dialect() {
        return PostgresDialect.INSTANCE;
    }

    @Override
    public DataSource open(StorageSettings settings) {
        PGSimpleDataSource driver = new PGSimpleDataSource();
        driver.setServerNames(new String[] {settings.host()});
        driver.setPortNumbers(new int[] {settings.port() == 0 ? 5432 : settings.port()});
        driver.setDatabaseName(settings.database());
        driver.setUser(settings.username());
        driver.setPassword(settings.password());
        driver.setConnectTimeout((int) Math.max(1, settings.timeout().toSeconds()));
        driver.setSocketTimeout(Pools.SOCKET_TIMEOUT_SECONDS);
        driver.setApplicationName("ServerCore");
        if (settings.tls()) {
            driver.setSslMode("verify-full");
            // Uses the trust store of the JVM instead of a certificate file in the home directory.
            driver.setSslfactory(DefaultJavaSSLFactory.class.getName());
        }
        return Pools.open(driver, settings);
    }

    private enum PostgresDialect implements SqlDialect {
        INSTANCE;

        @Override
        public String id() {
            return "postgresql";
        }

        @Override
        public String longText() {
            return "TEXT";
        }

        @Override
        public String upsert(String table, List<String> keys, List<String> keep, List<String> replace, List<String> add) {
            return Upserts.insert(table, List.of(keys, keep, replace, add)) + " ON CONFLICT (" + String.join(", ", keys) + ") DO UPDATE SET "
                    + Stream.concat(
                            replace.stream().map(column -> column + " = EXCLUDED." + column),
                            add.stream().map(column -> column + " = " + table + "." + column + " + EXCLUDED." + column))
                    .collect(Collectors.joining(", "));
        }

        @Override
        public void lock(Connection connection, String name) throws SQLException {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET lock_timeout = '60s'");
            }
            try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_lock(hashtextextended(?, 0))")) {
                statement.setString(1, name);
                Locks.executeSlowly(connection, statement).close();
            } finally {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("RESET lock_timeout");
                }
            }
        }

        @Override
        public void unlock(Connection connection, String name) throws SQLException {
            try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_unlock(hashtextextended(?, 0))")) {
                statement.setString(1, name);
                statement.execute();
            }
        }
    }
}
