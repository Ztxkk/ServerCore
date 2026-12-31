package dev.servercore.messaging;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HMAC-SHA256 with a secret that all servers share. It proves that a message comes from a member of the network,
 * not from which one: every member can sign as any other. Use {@link Ed25519Authenticator} if that matters.
 */
public final class HmacAuthenticator implements MessageAuthenticator {

    public static final int MIN_SECRET_LENGTH = 32;

    private static final String ALGORITHM = "HmacSHA256";

    /** Initialized prototypes. The first one signs, all of them verify. */
    private final List<Mac> keys = new ArrayList<>();

    /**
     * @param secret   the current secret
     * @param previous the secret before the last rotation, or null
     */
    public HmacAuthenticator(String secret, String previous) {
        keys.add(derive(secret));
        if (previous != null) {
            keys.add(derive(previous));
        }
    }

    private static Mac derive(String secret) {
        if (secret.length() < MIN_SECRET_LENGTH) {
            throw new ServerCoreException(ErrorCode.INVALID,
                    "The network secret must have at least " + MIN_SECRET_LENGTH + " characters");
        }
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
            byte[] key = mac.doFinal("servercore envelope v1".getBytes(StandardCharsets.UTF_8));
            mac.init(new SecretKeySpec(key, ALGORITHM));
            return mac;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(ALGORITHM + " is not available", e);
        }
    }

    @Override
    public byte scheme() {
        return 1;
    }

    @Override
    public int signatureLength() {
        return 32;
    }

    @Override
    public byte[] sign(byte[] data, int length) {
        return compute(keys.getFirst(), data, length);
    }

    @Override
    public boolean verify(String source, byte[] data, int length, byte[] signature) {
        for (Mac key : keys) {
            if (MessageDigest.isEqual(compute(key, data, length), signature)) {
                return true;
            }
        }
        return false;
    }

    private static byte[] compute(Mac prototype, byte[] data, int length) {
        try {
            // Cloning an initialized Mac is cheaper than a lookup plus init, and the prototype stays untouched.
            Mac mac = (Mac) prototype.clone();
            mac.update(data, 0, length);
            return mac.doFinal();
        } catch (CloneNotSupportedException e) {
            throw new IllegalStateException(e);
        }
    }
}
