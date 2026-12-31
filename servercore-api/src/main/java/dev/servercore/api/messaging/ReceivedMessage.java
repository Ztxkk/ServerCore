package dev.servercore.api.messaging;

import java.time.Instant;
import java.util.UUID;

/**
 * A verified and decoded message.
 *
 * @param channel the channel name
 * @param id      unique message ID; use it as an idempotency key on durable channels
 * @param source  ID of the server that sent the message
 * @param sentAt  time of sending according to the clock of the source
 * @param payload the payload
 * @param attempt 1 for the first delivery, higher for retries
 * @param <T>     the payload type
 */
public record ReceivedMessage<T>(String channel, UUID id, String source, Instant sentAt, T payload, int attempt) {
}
