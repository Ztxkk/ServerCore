package dev.servercore.api.storage;

import javax.sql.DataSource;

/**
 * Connects ServerCore to a database. MariaDB and PostgreSQL are built in. Extensions can add others while they
 * are loaded, see {@link dev.servercore.api.extensions.ServerCoreExtension#onLoad}.
 */
public interface StorageProvider {

    /**
     * Returns the value of {@code storage.type} that selects this provider.
     *
     * @return the ID in lower case
     */
    String id();

    /**
     * Returns the dialect of the database.
     *
     * @return the dialect
     */
    SqlDialect dialect();

    /**
     * Opens a pooled data source. If the result is {@link AutoCloseable}, ServerCore closes it on shutdown.
     *
     * @param settings the connection settings
     * @return the data source
     * @throws Exception if the database cannot be reached
     */
    DataSource open(StorageSettings settings) throws Exception;
}
