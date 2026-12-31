package dev.servercore.api.messaging;

/**
 * Converts a payload to bytes and back. Implementations must be thread-safe.
 *
 * <p>Never use Java serialization here: the bytes come from the network.
 *
 * @param <T> the payload type
 */
public interface MessageCodec<T> {

    /**
     * Encodes a payload.
     *
     * @param payload the payload
     * @return its bytes
     * @throws Exception if the payload cannot be encoded
     */
    byte[] encode(T payload) throws Exception;

    /**
     * Decodes a payload.
     *
     * @param data    the bytes
     * @param version the channel version of the sender, lower than or equal to the version of the local
     *                channel. Use it to upgrade old payloads.
     * @return the payload, never null
     * @throws Exception if the bytes are not valid
     */
    T decode(byte[] data, int version) throws Exception;
}
