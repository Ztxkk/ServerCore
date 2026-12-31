package dev.servercore.api.events;

import dev.servercore.api.messaging.Delivery;
import java.util.Objects;

/**
 * Describes how an event class travels between servers. Versioning follows the rules of
 * {@link dev.servercore.api.messaging.MessageChannel}.
 *
 * @param name     network-wide name, for example {@code myplugin.auction-sold}
 * @param version  version of the payload
 * @param type     the event class
 * @param delivery the delivery guarantee
 * @param <E>      the event class
 */
public record NetworkEventType<E extends NetworkEvent>(String name, int version, Class<E> type, Delivery delivery) {

    public NetworkEventType {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(delivery, "delivery");
    }
}
