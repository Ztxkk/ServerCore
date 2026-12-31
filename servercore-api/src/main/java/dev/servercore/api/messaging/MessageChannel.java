package dev.servercore.api.messaging;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Definition of a typed channel. All servers that use a channel must agree on its name, payload format and
 * delivery.
 *
 * <p><b>Versioning.</b> Adding an optional field to a JSON payload needs no new version, because unknown
 * fields are ignored and missing ones are null. Raise the version for any other change. A server rejects
 * messages with a higher version than its own, so update consumers before producers.
 *
 * @param <T> the payload type
 */
public final class MessageChannel<T> {

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]{0,99}");

    private final String name;
    private final int version;
    private final Class<T> type;
    private final Delivery delivery;
    private final MessageCodec<T> codec;

    private MessageChannel(String name, int version, Class<T> type, Delivery delivery, MessageCodec<T> codec) {
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid channel name '" + name
                    + "'. Use up to 100 lower-case letters, digits, dots, dashes and underscores.");
        }
        if (version < 1 || version > 65535) {
            throw new IllegalArgumentException("Channel version must be between 1 and 65535");
        }
        this.name = name;
        this.version = version;
        this.type = Objects.requireNonNull(type, "type");
        this.delivery = Objects.requireNonNull(delivery, "delivery");
        this.codec = codec;
    }

    /**
     * Creates a {@link Delivery#TRANSIENT} JSON channel with version 1. Records are the recommended payload
     * type: their canonical constructor runs on decoding and can validate the content.
     *
     * @param name the channel name, for example {@code myplugin.announcement}
     * @param type the payload type
     * @param <T>  the payload type
     * @return the channel
     */
    public static <T> MessageChannel<T> of(String name, Class<T> type) {
        return new MessageChannel<>(name, 1, type, Delivery.TRANSIENT, null);
    }

    /**
     * Returns a copy with at-least-once delivery.
     *
     * @return the new channel
     */
    public MessageChannel<T> durable() {
        return new MessageChannel<>(name, version, type, Delivery.DURABLE, codec);
    }

    /**
     * Returns a copy with another payload version.
     *
     * @param newVersion the version, from 1 to 65535
     * @return the new channel
     */
    public MessageChannel<T> withVersion(int newVersion) {
        return new MessageChannel<>(name, newVersion, type, delivery, codec);
    }

    /**
     * Returns a copy that uses a custom codec instead of JSON.
     *
     * @param newCodec the codec
     * @return the new channel
     */
    public MessageChannel<T> withCodec(MessageCodec<T> newCodec) {
        return new MessageChannel<>(name, version, type, delivery, Objects.requireNonNull(newCodec, "codec"));
    }

    public String name() {
        return name;
    }

    public int version() {
        return version;
    }

    public Class<T> type() {
        return type;
    }

    public Delivery delivery() {
        return delivery;
    }

    /**
     * Returns the custom codec.
     *
     * @return the codec, or empty if the built-in JSON codec is used
     */
    public Optional<MessageCodec<T>> codec() {
        return Optional.ofNullable(codec);
    }

    @Override
    public String toString() {
        return name + " v" + version + " (" + delivery + ", " + type.getSimpleName() + ")";
    }
}
