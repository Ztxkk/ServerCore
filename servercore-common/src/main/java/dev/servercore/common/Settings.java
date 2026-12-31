package dev.servercore.common;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Configuration from a properties file. For the key {@code redis.password} the first match wins:
 * <ol>
 *   <li>environment variable {@code SERVERCORE_REDIS_PASSWORD}
 *   <li>content of the file named by {@code SERVERCORE_REDIS_PASSWORD_FILE}
 *   <li>the key {@code redis.password} in the file
 *   <li>the default
 * </ol>
 */
public final class Settings {

    private final Map<String, String> environment;
    private final Properties properties;
    private final Set<String> known = new HashSet<>();

    public Settings(Properties properties, Map<String, String> environment) {
        this.properties = properties;
        this.environment = environment;
    }

    public static Settings load(Path file) {
        Properties properties = new Properties();
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            } catch (IOException | IllegalArgumentException e) {
                throw new ServerCoreException(ErrorCode.INVALID, "Cannot read " + file, e);
            }
        }
        return new Settings(properties, System.getenv());
    }

    public String string(String key, String defaultValue) {
        known.add(key);
        String variable = "SERVERCORE_" + key.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
        String value = environment.get(variable);
        if (value == null && environment.get(variable + "_FILE") != null) {
            try {
                value = Files.readString(Path.of(environment.get(variable + "_FILE")));
            } catch (IOException e) {
                throw new ServerCoreException(ErrorCode.INVALID, "Cannot read the file named by " + variable + "_FILE", e);
            }
        }
        if (value == null) {
            value = properties.getProperty(key);
        }
        return value == null || value.isBlank() ? defaultValue : value.strip();
    }

    public String required(String key) {
        String value = string(key, null);
        if (value == null) {
            throw invalid(key, "is required");
        }
        return value;
    }

    public int integer(String key, int defaultValue, int min, int max) {
        int value = parse(key, String.valueOf(defaultValue), "a whole number", Integer::parseInt);
        if (value < min || value > max) {
            throw invalid(key, "must be between " + min + " and " + max);
        }
        return value;
    }

    public boolean bool(String key, boolean defaultValue) {
        return parse(key, String.valueOf(defaultValue), "true or false", text -> switch (text.toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException();
        });
    }

    /** Reads a duration in milliseconds, or with one of the suffixes ms, s, m, h and d. */
    public Duration duration(String key, Duration defaultValue, Duration min) {
        Duration value = parse(key, defaultValue.toMillis() + "ms", "a duration such as 500ms, 5s, 10m, 2h or 7d", text -> {
            int digits = 0;
            while (digits < text.length() && Character.isDigit(text.charAt(digits))) {
                digits++;
            }
            long amount = Long.parseLong(text.substring(0, digits));
            return switch (text.substring(digits).strip()) {
                case "", "ms" -> Duration.ofMillis(amount);
                case "s" -> Duration.ofSeconds(amount);
                case "m" -> Duration.ofMinutes(amount);
                case "h" -> Duration.ofHours(amount);
                case "d" -> Duration.ofDays(amount);
                default -> throw new IllegalArgumentException();
            };
        });
        if (value.compareTo(min) < 0) {
            throw invalid(key, "must be at least " + min.toMillis() + "ms");
        }
        return value;
    }

    /** Returns all file entries that start with a prefix, without the prefix. */
    public Map<String, String> section(String prefix) {
        Map<String, String> result = new java.util.TreeMap<>();
        for (String key : properties.stringPropertyNames()) {
            if (key.startsWith(prefix) && !properties.getProperty(key).isBlank()) {
                known.add(key);
                result.put(key.substring(prefix.length()), properties.getProperty(key).strip());
            }
        }
        return result;
    }

    /** Returns keys in the file that nobody has asked for. They are usually typing mistakes. */
    public Set<String> unknownKeys() {
        Set<String> unknown = new TreeSet<>(properties.stringPropertyNames());
        unknown.removeAll(known);
        return unknown;
    }

    public static ServerCoreException invalid(String key, String problem) {
        return new ServerCoreException(ErrorCode.INVALID, "Configuration: '" + key + "' " + problem);
    }

    private <T> T parse(String key, String defaultValue, String expected, Function<String, T> parser) {
        String text = string(key, defaultValue);
        try {
            return parser.apply(text);
        } catch (RuntimeException e) {
            throw invalid(key, "must be " + expected);
        }
    }
}
