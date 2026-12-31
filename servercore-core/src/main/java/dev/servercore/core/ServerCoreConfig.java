package dev.servercore.core;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.storage.StorageSettings;
import dev.servercore.common.Settings;
import dev.servercore.messaging.Ed25519Authenticator;
import dev.servercore.messaging.HmacAuthenticator;
import dev.servercore.messaging.MessageAuthenticator;
import dev.servercore.messaging.MessagingSettings;
import dev.servercore.messaging.RedisSettings;
import dev.servercore.servers.RegistrySettings;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Validated configuration of a server.
 *
 * @param serverId       unique ID
 * @param serverName     display name
 * @param serverAddress  {@code host:port} for proxies
 * @param redis          Redis connection
 * @param storage        database connection
 * @param authenticator  signs and verifies messages
 * @param registry       timing of the registry
 * @param messaging      limits of the messaging service
 * @param startupTimeout how long to wait for the backends
 */
public record ServerCoreConfig(String serverId, String serverName, Optional<String> serverAddress, RedisSettings redis,
        StorageSettings storage, MessageAuthenticator authenticator, RegistrySettings registry, MessagingSettings messaging,
        Duration startupTimeout) {

    public static final String FILE_NAME = "servercore.properties";

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerCoreConfig.class);
    private static final String ID_PATTERN = "[A-Za-z0-9][A-Za-z0-9_.-]{0,63}";
    private static final Duration SECOND = Duration.ofSeconds(1);

    /** Reads the configuration from a folder. Creates the file with explanations on the first start. */
    public static ServerCoreConfig load(Path directory) {
        Path file = directory.resolve(FILE_NAME);
        if (Files.notExists(file)) {
            try (InputStream template = ServerCoreConfig.class.getResourceAsStream("/" + FILE_NAME)) {
                Files.createDirectories(directory);
                Files.copy(template, file);
                LOGGER.info("Created {}", file);
            } catch (IOException e) {
                throw new ServerCoreException(ErrorCode.INVALID, "Cannot create " + file, e);
            }
        }
        Settings settings = Settings.load(file);
        ServerCoreConfig config = parse(settings, directory);
        settings.unknownKeys().forEach(key -> LOGGER.warn("Unknown key '{}' in {}", key, file));
        return config;
    }

    public static ServerCoreConfig parse(Settings settings, Path directory) {
        String id = settings.required("server.id");
        if (!id.matches(ID_PATTERN)) {
            throw Settings.invalid("server.id", "may have up to 64 letters, digits, dots, dashes and underscores");
        }
        String name = settings.string("server.name", id);
        if (name.length() > 100) {
            throw Settings.invalid("server.name", "may have at most 100 characters");
        }
        Optional<String> address = Optional.ofNullable(settings.string("server.address", null));
        if (address.isPresent() && !address.get().matches("[^\\s/]+:\\d{1,5}")) {
            throw Settings.invalid("server.address", "must look like host:port");
        }
        String network = settings.string("network.name", "main");
        if (!network.matches("[a-z0-9_-]{1,32}")) {
            throw Settings.invalid("network.name", "may have up to 32 lower-case letters, digits, dashes and underscores");
        }

        RedisSettings redis = new RedisSettings(settings.string("redis.host", "127.0.0.1"),
                settings.integer("redis.port", 6379, 1, 65535), settings.string("redis.username", null),
                settings.string("redis.password", null), settings.bool("redis.tls", false),
                settings.integer("redis.database", 0, 0, 1_000_000), network, settings.integer("redis.pool-size", 8, 2, 256),
                settings.duration("redis.timeout", Duration.ofSeconds(2), Duration.ofMillis(100)));

        StorageSettings storage = new StorageSettings(settings.string("storage.type", "mariadb"),
                settings.string("storage.host", "127.0.0.1"), settings.integer("storage.port", 0, 0, 65535),
                settings.string("storage.database", "servercore"), settings.string("storage.username", "servercore"),
                settings.string("storage.password", ""), settings.bool("storage.tls", false),
                settings.integer("storage.pool-size", 8, 1, 256),
                settings.duration("storage.timeout", Duration.ofSeconds(5), SECOND),
                settings.string("storage.table-prefix", "sc_"));

        RegistrySettings registry = new RegistrySettings(
                settings.duration("registry.heartbeat", RegistrySettings.DEFAULT.heartbeat(), Duration.ofMillis(100)),
                settings.duration("registry.unavailable-after", RegistrySettings.DEFAULT.unavailableAfter(), Duration.ofMillis(200)),
                settings.duration("registry.forget-after", RegistrySettings.DEFAULT.forgetAfter(), Duration.ofMinutes(1)));
        if (registry.unavailableAfter().compareTo(registry.heartbeat().multipliedBy(2)) < 0) {
            throw Settings.invalid("registry.unavailable-after", "must be at least twice registry.heartbeat");
        }

        Map<String, Set<String>> allowedSenders = new HashMap<>();
        settings.section("security.allowed-senders.").forEach((channel, ids) -> allowedSenders.put(channel,
                Arrays.stream(ids.split(",")).map(String::strip).collect(Collectors.toUnmodifiableSet())));
        MessagingSettings defaults = MessagingSettings.DEFAULT;
        MessagingSettings messaging = new MessagingSettings(
                settings.integer("messaging.max-payload", defaults.maxPayloadBytes(), 1024, 16 * 1024 * 1024),
                settings.integer("messaging.publish-queue", defaults.publishQueue(), 1, 1_000_000),
                settings.integer("messaging.subscriber-queue", defaults.subscriberQueue(), 1, 1_000_000),
                settings.duration("messaging.max-age", defaults.maxAge(), SECOND),
                settings.duration("messaging.durable-retention", defaults.durableRetention(), Duration.ofMinutes(1)),
                settings.integer("messaging.stream-length", (int) defaults.streamLength(), 100, Integer.MAX_VALUE),
                settings.duration("messaging.claim-after", defaults.claimAfter(), SECOND), Map.copyOf(allowedSenders));

        return new ServerCoreConfig(id, name, address, redis, storage, authenticator(settings, id, directory), registry,
                messaging, settings.duration("startup.timeout", Duration.ofSeconds(30), Duration.ZERO));
    }

    private static MessageAuthenticator authenticator(Settings settings, String id, Path directory) {
        String secret = settings.string("security.secret", null);
        String previous = settings.string("security.previous-secret", null);
        Map<String, String> trustedKeys = settings.section("security.trusted-keys.");
        String mode = settings.string("security.mode", "shared-secret");
        switch (mode) {
            case "shared-secret" -> {
                return new HmacAuthenticator(settings.required("security.secret"), previous);
            }
            case "ed25519" -> {
                if (secret != null) {
                    LOGGER.warn("security.secret is not used with security.mode=ed25519");
                }
                var keys = Ed25519Authenticator.loadOrCreate(directory.resolve("identity.key"));
                LOGGER.info("Public key of this server, add it to the other servers: security.trusted-keys.{}={}", id,
                        Ed25519Authenticator.encodePublicKey(keys.getPublic()));
                return new Ed25519Authenticator(id, keys, trustedKeys);
            }
            default -> throw Settings.invalid("security.mode", "must be shared-secret or ed25519");
        }
    }
}
