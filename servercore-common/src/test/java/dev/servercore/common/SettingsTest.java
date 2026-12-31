package dev.servercore.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.servercore.api.ServerCoreException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsTest {

    private static Settings settings(Map<String, String> file, Map<String, String> environment) {
        Properties properties = new Properties();
        properties.putAll(file);
        return new Settings(properties, environment);
    }

    @Test
    void environmentWinsOverSecretFileOverProperties(@TempDir Path directory) throws Exception {
        Path secret = Files.writeString(directory.resolve("secret"), "from-file\n");
        Map<String, String> file = Map.of("redis.password", "from-properties");
        assertEquals("from-properties", settings(file, Map.of()).required("redis.password"));
        assertEquals("from-file", settings(file, Map.of("SERVERCORE_REDIS_PASSWORD_FILE", secret.toString()))
                .required("redis.password"));
        assertEquals("from-env", settings(file, Map.of("SERVERCORE_REDIS_PASSWORD", "from-env",
                "SERVERCORE_REDIS_PASSWORD_FILE", secret.toString())).required("redis.password"));
    }

    @Test
    void parsesDurations() {
        Settings settings = settings(Map.of("a", "250", "b", "5s", "c", "2h", "d", "7d", "e", "soon", "f", "s"), Map.of());
        assertEquals(Duration.ofMillis(250), settings.duration("a", Duration.ZERO, Duration.ZERO));
        assertEquals(Duration.ofSeconds(5), settings.duration("b", Duration.ZERO, Duration.ZERO));
        assertEquals(Duration.ofHours(2), settings.duration("c", Duration.ZERO, Duration.ZERO));
        assertEquals(Duration.ofDays(7), settings.duration("d", Duration.ZERO, Duration.ZERO));
        assertEquals(Duration.ofSeconds(9), settings.duration("missing", Duration.ofSeconds(9), Duration.ZERO));
        assertThrows(ServerCoreException.class, () -> settings.duration("e", Duration.ZERO, Duration.ZERO));
        assertThrows(ServerCoreException.class, () -> settings.duration("f", Duration.ZERO, Duration.ZERO));
        assertThrows(ServerCoreException.class, () -> settings.duration("a", Duration.ZERO, Duration.ofSeconds(1)));
    }

    @Test
    void reportsMistakes() {
        Settings settings = settings(Map.of("port", "99999", "tls", "yes", "typo", "1"), Map.of());
        assertThrows(ServerCoreException.class, () -> settings.integer("port", 1, 1, 65535));
        assertThrows(ServerCoreException.class, () -> settings.bool("tls", false));
        assertTrue(assertThrows(ServerCoreException.class, () -> settings.required("nothing")).getMessage()
                .contains("nothing"));
        assertEquals(Set.of("typo"), settings.unknownKeys());
    }
}
