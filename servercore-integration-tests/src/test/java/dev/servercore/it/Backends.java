package dev.servercore.it;

import dev.servercore.api.storage.StorageSettings;
import dev.servercore.messaging.RedisConnection;
import dev.servercore.messaging.RedisSettings;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Real servers for the tests. Uses the servers named by {@code SERVERCORE_TEST_REDIS}, {@code _MARIADB} and
 * {@code _POSTGRESQL} (each {@code user:password@host:port/database}), or starts containers.
 */
final class Backends {

    record Address(String user, String password, String host, int port, String database) {

        static Address parse(String text) {
            var uri = java.net.URI.create("x://" + text);
            String[] login = uri.getUserInfo().split(":", 2);
            return new Address(login[0], login[1], uri.getHost(), uri.getPort(), uri.getPath().substring(1));
        }
    }

    /** Unlike the names of user and database, so that tests can search for it in messages. */
    private static final String PASSWORD = "only-for-containers";
    private static final Map<String, Address> STARTED = new java.util.concurrent.ConcurrentHashMap<>();

    private Backends() {
    }

    private static Address address(String kind) {
        return STARTED.computeIfAbsent(kind, ignored -> {
            String configured = System.getenv("SERVERCORE_TEST_" + kind);
            return configured != null ? Address.parse(configured) : startContainer(kind);
        });
    }

    @SuppressWarnings("resource") // Testcontainers removes the containers when the JVM ends.
    private static Address startContainer(String kind) {
        return switch (kind) {
            case "REDIS" -> {
                var redis = new GenericContainer<>("redis:8-alpine").withExposedPorts(6379)
                        .withCommand("redis-server", "--requirepass", PASSWORD);
                redis.start();
                yield new Address("default", PASSWORD, redis.getHost(), redis.getMappedPort(6379), "0");
            }
            case "MARIADB" -> {
                var mariadb = new MariaDBContainer("mariadb:11.8").withPassword(PASSWORD);
                mariadb.start();
                yield new Address(mariadb.getUsername(), mariadb.getPassword(), mariadb.getHost(),
                        mariadb.getMappedPort(3306), mariadb.getDatabaseName());
            }
            default -> {
                var postgres = new PostgreSQLContainer("postgres:17-alpine").withPassword(PASSWORD);
                postgres.start();
                yield new Address(postgres.getUsername(), postgres.getPassword(), postgres.getHost(),
                        postgres.getMappedPort(5432), postgres.getDatabaseName());
            }
        };
    }

    static String uniqueName() {
        return "t" + UUID.randomUUID().toString().substring(0, 8);
    }

    static RedisSettings redisSettings(String network) {
        Address address = address("REDIS");
        return new RedisSettings(address.host, address.port, address.user, address.password, false,
                Integer.parseInt(address.database), network, 8, Duration.ofSeconds(2));
    }

    static RedisConnection redis(String network) {
        return new RedisConnection(redisSettings(network));
    }

    /** @param type {@code mariadb} or {@code postgresql} */
    static StorageSettings storageSettings(String type, String tablePrefix) {
        Address address = address(type.toUpperCase(java.util.Locale.ROOT));
        return new StorageSettings(type, address.host, address.port, address.database, address.user, address.password,
                false, 4, Duration.ofSeconds(5), tablePrefix);
    }
}
