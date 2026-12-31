package dev.servercore.messaging;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

/**
 * Limits of the messaging service.
 *
 * @param maxPayloadBytes  largest payload that is sent or accepted
 * @param publishQueue     number of outgoing messages that may wait
 * @param subscriberQueue  number of transient messages that may wait per subscription
 * @param maxAge           transient messages older or newer than this are rejected; also the tolerated clock
 *                         difference between servers
 * @param durableRetention durable messages older than this are rejected
 * @param streamLength     approximate number of messages that a stream keeps
 * @param claimAfter       a message that a shared group member holds for longer is given to another member
 * @param allowedSenders   server IDs that may send on a channel; a channel without entry is open to all members
 */
public record MessagingSettings(int maxPayloadBytes, int publishQueue, int subscriberQueue, Duration maxAge,
        Duration durableRetention, long streamLength, Duration claimAfter, Map<String, Set<String>> allowedSenders) {

    public static final MessagingSettings DEFAULT = new MessagingSettings(256 * 1024, 10_000, 1_000,
            Duration.ofSeconds(60), Duration.ofDays(7), 100_000, Duration.ofSeconds(60), Map.of());
}
