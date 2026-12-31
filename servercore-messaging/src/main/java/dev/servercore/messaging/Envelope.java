package dev.servercore.messaging;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Signed container of everything that ServerCore sends through Redis.
 *
 * <pre>
 * "SC" | format (1) | scheme (1) | id (16) | sentAt (8) | version (2)
 *      | channel, source, target (each: length (2), UTF-8) | payload length (4) | payload | signature
 * </pre>
 *
 * The signature covers all bytes before it, so a message cannot be moved to another channel, target or version.
 *
 * @param id      unique message ID
 * @param sentAt  epoch milliseconds of the sender
 * @param version payload version
 * @param channel purpose of the data
 * @param source  ID of the sending server
 * @param target  ID of the receiving server, or empty for all
 * @param payload the content
 */
public record Envelope(UUID id, long sentAt, int version, String channel, String source, String target, byte[] payload) {

    private static final short MAGIC = 0x5343;
    private static final byte FORMAT = 1;
    private static final int FIXED_LENGTH = 2 + 1 + 1 + 16 + 8 + 2 + 3 * 2 + 4;

    public static Envelope create(String channel, int version, String source, String target, byte[] payload) {
        return new Envelope(UUID.randomUUID(), System.currentTimeMillis(), version, channel, source, target, payload);
    }

    public byte[] seal(MessageAuthenticator authenticator) {
        byte[] channelBytes = channel.getBytes(StandardCharsets.UTF_8);
        byte[] sourceBytes = source.getBytes(StandardCharsets.UTF_8);
        byte[] targetBytes = target.getBytes(StandardCharsets.UTF_8);
        int signed = FIXED_LENGTH + channelBytes.length + sourceBytes.length + targetBytes.length + payload.length;
        ByteBuffer out = ByteBuffer.allocate(signed + authenticator.signatureLength());
        out.putShort(MAGIC).put(FORMAT).put(authenticator.scheme());
        out.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        out.putLong(sentAt).putShort((short) version);
        for (byte[] text : new byte[][] {channelBytes, sourceBytes, targetBytes}) {
            out.putShort((short) text.length).put(text);
        }
        out.putInt(payload.length).put(payload);
        out.put(authenticator.sign(out.array(), signed));
        return out.array();
    }

    /**
     * Parses and verifies an envelope.
     *
     * @throws ServerCoreException with {@code INVALID} for malformed data and {@code UNAUTHORIZED} for a wrong signature
     */
    public static Envelope open(byte[] data, MessageAuthenticator authenticator) {
        Envelope envelope;
        int signed = data.length - authenticator.signatureLength();
        try {
            ByteBuffer in = ByteBuffer.wrap(data, 0, Math.max(signed, 0));
            if (in.getShort() != MAGIC || in.get() != FORMAT) {
                throw new ServerCoreException(ErrorCode.INVALID, "Not a ServerCore message or an unsupported format");
            }
            if (in.get() != authenticator.scheme()) {
                throw new ServerCoreException(ErrorCode.UNAUTHORIZED, "The sender uses another security mode");
            }
            UUID id = new UUID(in.getLong(), in.getLong());
            long sentAt = in.getLong();
            int version = Short.toUnsignedInt(in.getShort());
            String channel = readText(in);
            String source = readText(in);
            String target = readText(in);
            int length = in.getInt();
            if (length != in.remaining()) {
                throw new ServerCoreException(ErrorCode.INVALID, "Wrong payload length");
            }
            byte[] payload = new byte[length];
            in.get(payload);
            envelope = new Envelope(id, sentAt, version, channel, source, target, payload);
        } catch (BufferUnderflowException e) {
            throw new ServerCoreException(ErrorCode.INVALID, "Truncated message", e);
        }
        byte[] signature = java.util.Arrays.copyOfRange(data, signed, data.length);
        if (!authenticator.verify(envelope.source, data, signed, signature)) {
            throw new ServerCoreException(ErrorCode.UNAUTHORIZED, "Wrong signature");
        }
        return envelope;
    }

    private static String readText(ByteBuffer in) {
        int length = Short.toUnsignedInt(in.getShort());
        if (length > in.remaining()) {
            throw new ServerCoreException(ErrorCode.INVALID, "Truncated message");
        }
        String text = new String(in.array(), in.position(), length, StandardCharsets.UTF_8);
        in.position(in.position() + length);
        return text;
    }
}
