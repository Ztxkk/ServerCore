package dev.servercore.messaging;

/** Signs and verifies network data. Implementations are thread-safe. */
public interface MessageAuthenticator {

    /** Identifies the algorithm in the envelope. */
    byte scheme();

    /** Fixed length of a signature in bytes. */
    int signatureLength();

    /** Signs the first {@code length} bytes as this server. */
    byte[] sign(byte[] data, int length);

    /** Verifies a signature over the first {@code length} bytes that claims to come from {@code source}. */
    boolean verify(String source, byte[] data, int length, byte[] signature);
}
