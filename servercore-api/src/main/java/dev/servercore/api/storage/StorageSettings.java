package dev.servercore.api.storage;

import java.time.Duration;

/**
 * Connection settings of the database.
 *
 * @param type        ID of the provider
 * @param host        host name
 * @param port        port, or 0 for the default port of the database
 * @param database    name of the database
 * @param username    user name
 * @param password    password
 * @param tls         whether to encrypt the connection and verify the certificate
 * @param poolSize    maximum number of connections
 * @param timeout     how long to wait for a connection
 * @param tablePrefix prefix of all ServerCore tables
 */
public record StorageSettings(String type, String host, int port, String database, String username, String password,
        boolean tls, int poolSize, Duration timeout, String tablePrefix) {

    /** Hides the password. */
    @Override
    public String toString() {
        return "StorageSettings[type=" + type + ", database=" + database + ", tls=" + tls + ", poolSize=" + poolSize
                + "]";
    }
}
