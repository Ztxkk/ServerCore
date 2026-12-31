package dev.servercore.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.servercore.api.messaging.MessageChannel;
import dev.servercore.api.messaging.RetryPolicy;
import dev.servercore.api.messaging.SubscribeOptions;
import dev.servercore.api.players.PlayerDataKey;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class ApiModelTest {

    @Test
    void versionsFollowSemanticVersioning() {
        assertTrue(new ApiVersion(1, 4).supports(new ApiVersion(1, 2)));
        assertFalse(new ApiVersion(1, 1).supports(new ApiVersion(1, 2)));
        assertFalse(new ApiVersion(2, 0).supports(new ApiVersion(1, 2)));
        assertTrue(new ApiVersion(0, 1).supports(new ApiVersion(0, 1)));
        assertFalse(new ApiVersion(0, 2).supports(new ApiVersion(0, 1)));
    }

    @Test
    void namesAreValidated() {
        for (String bad : new String[] {"", "Upper", "with space", "a:b", "../x", "x".repeat(101)}) {
            assertThrows(IllegalArgumentException.class, () -> MessageChannel.of(bad, String.class), bad);
            assertThrows(IllegalArgumentException.class, () -> PlayerDataKey.metadata("plugin", bad, String.class), bad);
            assertThrows(IllegalArgumentException.class, () -> SubscribeOptions.sharedGroup(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> MessageChannel.of("x", String.class).withVersion(0));
    }

    @Test
    void backoffDoublesUpToTheLimit() {
        RetryPolicy policy = new RetryPolicy(100, Duration.ofMillis(100), Duration.ofSeconds(1));
        assertEquals(Duration.ofMillis(100), policy.backoffAfter(1));
        assertEquals(Duration.ofMillis(400), policy.backoffAfter(3));
        assertEquals(Duration.ofSeconds(1), policy.backoffAfter(5));
        assertEquals(Duration.ofSeconds(1), policy.backoffAfter(99));
    }

    @Test
    void staticAccessNeedsARunningInstance() {
        ServerCoreException failure = assertThrows(ServerCoreException.class, ServerCore::api);
        assertEquals(ErrorCode.UNAVAILABLE, failure.code());
    }
}
