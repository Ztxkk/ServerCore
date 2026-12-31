package dev.servercore.api.messaging;

import java.util.UUID;

/**
 * Confirmation that Redis accepted a message. It does not say that any server handled it.
 *
 * @param messageId the ID that receivers see
 * @param receivers for {@link Delivery#TRANSIENT}: number of connected subscribers;
 *                  for {@link Delivery#DURABLE}: always -1, because the message is stored
 */
public record PublishReceipt(UUID messageId, long receivers) {
}
