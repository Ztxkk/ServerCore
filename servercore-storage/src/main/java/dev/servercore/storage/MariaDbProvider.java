package dev.servercore.storage;

import dev.servercore.api.storage.SqlDialect;
import dev.servercore.api.storage.StorageProvider;
import dev.servercore.api.storage.StorageSettings;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.mariadb.jdbc.MariaDbDataSource;

/** MariaDB 10.11 or newer. */
public final class MariaDbProvider implements StorageProvider {

    @Override
    public String id() {
        return "mariadb";
    }

    @Override
    public SqlDialect dialect() {
        return MariaDbDialect.INSTANCE;
    }

    @Override
    public DataSource open(StorageSettings settings) throws SQLException {
        MariaDbDataSource driver = new MariaDbDataSource("jdbc:mariadb://" + settings.host() + ":"
                + (settings.port() == 0 ? 3306 : settings.port()) + "/"
                + URLEncoder.encode(settings.database(), StandardCharsets.UTF_8)
                + "?connectTimeout=" + settings.timeout().toMillis()
                + "&socketTimeout=" + Pools.SOCKET_TIMEOUT_SECONDS * 1000
                + "&sslMode=" + (settings.tls() ? "verify-full" : "disable"));
        driver.setUser(settings.username());
        driver.setPassword(settings.password());
        return Pools.open(driver, settings);
    }

    private enum MariaDbDialect implements SqlDialect {
        INSTANCE;

        @Override
        public String id() {
            return "mariadb";
        }

        @Override
        public String longText() {
            return "LONGTEXT";
        }

        @Override
        public String upsert(String table, List<String> keys, List<String> keep, List<String> replace, List<String> add) {
            return Upserts.insert(table, List.of(keys, keep, replace, add)) + " ON DUPLICATE KEY UPDATE "
                    + Stream.concat(
                            replace.stream().map(column -> column + " = VALUES(" + column + ")"),
                            add.stream().map(column -> column + " = " + column + " + VALUES(" + column + ")"))
                    .collect(Collectors.joining(", "));
        }

        // Named locks belong to the whole server, so the name includes the database. Names have at most 64 characters.
        private static final String LOCK_NAME = "SHA2(CONCAT(DATABASE(), ':', ?), 256)";

        @Override
        public void lock(Connection connection, String name) throws SQLException {
            try (PreparedStatement statement = connection.prepareStatement("SELECT GET_LOCK(" + LOCK_NAME + ", 60)")) {
                statement.setString(1, name);
                // The answer may take longer than the usual socket timeout.
                try (ResultSet result = Locks.executeSlowly(connection, statement)) {
                    if (!result.next() || result.getInt(1) != 1) {
                        throw new SQLException("Another server holds the lock '" + name + "'");
                    }
                }
            }
        }

        @Override
        public void unlock(Connection connection, String name) throws SQLException {
            try (PreparedStatement statement = connection.prepareStatement("SELECT RELEASE_LOCK(" + LOCK_NAME + ")")) {
                statement.setString(1, name);
                statement.execute();
            }
        }
    }
}
