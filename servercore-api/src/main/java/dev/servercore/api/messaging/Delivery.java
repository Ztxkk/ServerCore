package dev.servercore.api.messaging;

/** Delivery guarantee of a channel. ServerCore never promises exactly-once delivery. */
public enum Delivery {
    /**
     * Redis Pub/Sub, at most once. Fast and ordered per publisher. A server that is offline, reconnecting
     * or overloaded misses the message.
     */
    TRANSIENT,
    /**
     * Redis Streams, at least once. A message is kept until each subscribed group has handled it or it falls
     * out of the retention window. Handlers must tolerate duplicates.
     */
    DURABLE
}
