package dev.servercore.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.servercore.api.storage.StorageSettings;
import javax.sql.DataSource;

/** Creates connection pools with the settings that both databases share. */
final class Pools {

    /** Limit for a single answer of the database. */
    static final int SOCKET_TIMEOUT_SECONDS = 30;

    private Pools() {
    }

    static HikariDataSource open(DataSource driver, StorageSettings settings) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("servercore-" + settings.type());
        config.setDataSource(driver);
        config.setMaximumPoolSize(settings.poolSize());
        config.setMinimumIdle(Math.min(2, settings.poolSize()));
        config.setConnectionTimeout(settings.timeout().toMillis());
        // Same behavior on both databases. It also avoids snapshot conflicts, which MariaDB reports since 11.6.
        config.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        // Fails at once if the database cannot be reached.
        config.setInitializationFailTimeout(1);
        return new HikariDataSource(config);
    }
}
