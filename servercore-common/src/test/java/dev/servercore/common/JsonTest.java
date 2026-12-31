package dev.servercore.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JsonTest {

    record Sample(UUID id, Instant at, Optional<String> note, Map<String, Double> values, List<Integer> list) {
        Sample {
            if (list != null && list.size() > 3) {
                throw new IllegalArgumentException("too long: secret");
            }
        }
    }

    @Test
    void keepsRecordsOptionalsAndTimestamps() {
        for (Optional<String> note : List.of(Optional.of("x"), Optional.<String>empty())) {
            Sample sample = new Sample(UUID.randomUUID(), Instant.now(), note, Map.of("tps", 20.0), List.of(1, 2));
            assertEquals(sample, Json.read(Json.write(sample), Sample.class));
        }
    }

    @Test
    void ignoresUnknownFields() {
        assertEquals(List.of(1), Json.read("{\"list\":[1],\"addedLater\":true}", Sample.class).list());
    }

    @Test
    void rejectsBadInputWithoutRepeatingIt() {
        for (String bad : List.of("", "null", "{", "{\"id\":\"secret\"}", "{\"at\":\"secret\"}", "{'list':[1]}",
                "{\"list\":[1,2,3,4]}", "[".repeat(100_000))) {
            ServerCoreException e = assertThrows(ServerCoreException.class, () -> Json.read(bad, Sample.class));
            assertEquals(ErrorCode.INVALID, e.code());
            assertFalse(e.getMessage().contains("secret"));
        }
    }
}
