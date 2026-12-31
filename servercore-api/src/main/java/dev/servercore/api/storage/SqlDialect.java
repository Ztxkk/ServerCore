package dev.servercore.api.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** Differences between databases. Implementations must be stateless. */
public interface SqlDialect {

    /**
     * Returns the name of the database.
     *
     * @return for example {@code mariadb} or {@code postgresql}
     */
    String id();

    /**
     * Returns the column type for long text.
     *
     * @return a type that holds at least 16 MiB
     */
    String longText();

    /**
     * Creates a statement that inserts a row or changes the existing one. Its parameters are the values of all
     * columns in the order {@code keys}, {@code keep}, {@code replace}, {@code add}.
     * Names consist of ASCII letters, digits and underscores, others are refused. The table can have a schema in front.
     *
     * @param table   the table
     * @param keys    columns of the primary key
     * @param keep    columns that are only written when the row is new
     * @param replace columns that are overwritten
     * @param add     numeric columns whose value is added to the existing one
     * @return the SQL text
     */
    String upsert(String table, List<String> keys, List<String> keep, List<String> replace, List<String> add);

    /**
     * Takes a lock that only one server can hold, so that schema changes run once. Waits up to 60 seconds.
     *
     * @param connection the connection that holds the lock
     * @param name       name of the lock
     * @throws SQLException if the lock cannot be taken
     */
    void lock(Connection connection, String name) throws SQLException;

    /**
     * Releases a lock taken with {@link #lock}.
     *
     * @param connection the connection that holds the lock
     * @param name       name of the lock
     * @throws SQLException if the lock cannot be released
     */
    void unlock(Connection connection, String name) throws SQLException;
}
