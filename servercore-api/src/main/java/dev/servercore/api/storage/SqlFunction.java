package dev.servercore.api.storage;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Work on a database connection. Runs on a worker thread and may block. The connection must not be used after
 * the function has returned. Always bind values as parameters of a prepared statement.
 *
 * @param <R> type of the result
 */
@FunctionalInterface
public interface SqlFunction<R> {

    R apply(Connection connection) throws SQLException;
}
