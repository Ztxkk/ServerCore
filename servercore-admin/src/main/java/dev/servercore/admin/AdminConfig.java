package dev.servercore.admin;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.common.Settings;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Validated configuration of the administration service.
 *
 * @param behindProxy  whether the last address of X-Forwarded-For can be trusted
 * @param metricsToken bearer token for {@code /metrics}, or null if metrics are off
 * @param hostedNetworks how many networks of other people can be linked, 0 turns accounts off
 * @param reportInterval time between two reports of a hosted network
 * @param operator     name and address of who runs a dashboard for other people, or null
 * @param contact      email address of the operator, or null
 * @param hosting      company and country of the server, or null
 * @param users        users by name
 */
public record AdminConfig(String listen, int port, boolean behindProxy, boolean secureCookies, Duration sessionTimeout,
        Duration sampleInterval, Duration retention, String metricsToken, int hostedNetworks, Duration reportInterval,
        String operator, String contact, String hosting, Map<String, User> users) {

    static final String FILE_NAME = "admin.properties";
    static final String USER_PREFIX = "admin.users.";
    static final String USER_PATTERN = "[A-Za-z0-9_-]{1,32}";

    private static final Logger LOGGER = LoggerFactory.getLogger(AdminConfig.class);

    public record User(Role role, String passwordHash) {

        @Override
        public String toString() {
            return "User[" + role + "]";
        }
    }

    /** Reads the configuration from a folder. Creates the file with explanations on the first start. */
    static AdminConfig load(Path directory) {
        Path file = directory.resolve(FILE_NAME);
        if (Files.notExists(file)) {
            try (InputStream template = AdminConfig.class.getResourceAsStream("/" + FILE_NAME)) {
                Files.createDirectories(directory);
                Files.copy(template, file);
                LOGGER.info("Created {}", file);
            } catch (IOException e) {
                throw new ServerCoreException(ErrorCode.INVALID, "Cannot create " + file, e);
            }
        }
        Settings settings = Settings.load(file);
        AdminConfig config = parse(settings);
        settings.unknownKeys().forEach(key -> LOGGER.warn("Unknown key '{}' in {}", key, file));
        return config;
    }

    public static AdminConfig parse(Settings settings) {
        Map<String, User> users = new HashMap<>();
        settings.section(USER_PREFIX).forEach((name, value) -> users.put(name, user(name, value)));
        String token = settings.string("admin.metrics-token", null);
        if (token != null && token.length() < 32) {
            throw Settings.invalid("admin.metrics-token", "must have at least 32 characters");
        }
        int hostedNetworks = settings.integer("admin.hosted-networks", 0, 0, 10_000);
        String operator = settings.string("admin.operator", null);
        String contact = settings.string("admin.contact", null);
        if (hostedNetworks > 0 && operator == null) {
            throw Settings.invalid("admin.operator", "is required when admin.hosted-networks is on, because the privacy policy names who "
                    + "stores the data. Enter your name and address");
        }
        if (hostedNetworks > 0 && (contact == null || !contact.matches("[^\\s@<>\"]+@[^\\s@<>\"]+"))) {
            throw Settings.invalid("admin.contact", "must be an email address when admin.hosted-networks is on");
        }
        Duration second = Duration.ofSeconds(1);
        return new AdminConfig(settings.string("admin.listen", "127.0.0.1"),
                settings.integer("admin.port", 8080, 0, 65535), settings.bool("admin.behind-proxy", false),
                settings.bool("admin.secure-cookies", true),
                settings.duration("admin.session-timeout", Duration.ofHours(12), Duration.ofMinutes(1)),
                settings.duration("admin.sample-interval", Duration.ofSeconds(30), second),
                settings.duration("admin.history-retention", Duration.ofDays(30), Duration.ofHours(1)), token,
                hostedNetworks, settings.duration("admin.report-interval", Duration.ofSeconds(15), second),
                operator, contact, settings.string("admin.hosting", null),
                Map.copyOf(users));
    }

    private static User user(String name, String value) {
        String[] parts = value.split(":", 2);
        if (!name.matches(USER_PATTERN)) {
            throw Settings.invalid(USER_PREFIX + name, "has a name that is not made of letters, digits, dashes and underscores");
        }
        if (parts.length != 2 || !Passwords.isValidHash(parts[1])) {
            throw Settings.invalid(USER_PREFIX + name, "must have the form role:hash, as printed by the command 'user'");
        }
        return new User(role(parts[0]), parts[1]);
    }

    static Role role(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "viewer" -> Role.VIEWER;
            case "operator" -> Role.OPERATOR;
            default -> throw Settings.invalid("admin.users", "knows the roles viewer and operator, not '" + name + "'");
        };
    }

    /** Hides the token. */
    @Override
    public String toString() {
        return "AdminConfig[listen=" + listen + ", port=" + port + ", users=" + users.size() + "]";
    }
}
