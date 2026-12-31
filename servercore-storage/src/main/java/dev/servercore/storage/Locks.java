package dev.servercore.storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** Helper for statements that wait for a lock. */
final class Locks {

    private static final int LIMIT_MILLIS = 70_000;

    private Locks() {
    }

    /** Runs a query whose answer may take longer than the socket timeout of the pool allows. */
    static ResultSet executeSlowly(Connection connection, PreparedStatement statement) throws SQLException {
        int previous = connection.getNetworkTimeout();
        connection.setNetworkTimeout(Runnable::run, LIMIT_MILLIS);
        try {
            return statement.executeQuery();
        } finally {
            if (!connection.isClosed()) {
                connection.setNetworkTimeout(Runnable::run, previous);
            }
        }
    }
}
