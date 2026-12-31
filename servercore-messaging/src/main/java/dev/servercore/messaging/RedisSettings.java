package dev.servercore.messaging;

import java.time.Duration;

/**
 * Connection settings of Redis.
 *
 * @param host     host name
 * @param port     port
 * @param username ACL user, or null for the default user
 * @param password password, or null
 * @param tls      whether to encrypt the connection and verify the certificate
 * @param database database number
 * @param network  name of the network; part of every key and channel name
 * @param poolSize maximum number of connections for short commands
 * @param timeout  limit for connecting and for a single command
 */
public record RedisSettings(String host, int port, String username, String password, boolean tls, int database,
        String network, int poolSize, Duration timeout) {

    /** Hides the password. */
    @Override
    public String toString() {
        return "RedisSettings[tls=" + tls + ", database=" + database + ", network=" + network + "]";
    }
}
