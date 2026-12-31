package dev.servercore.admin;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Password hashes in the form {@code pbkdf2-sha256:iterations:salt:hash}. */
public final class Passwords {

    static final int MIN_LENGTH = 12;

    private static final String SCHEME = "pbkdf2-sha256";
    /** Recommendation of OWASP for PBKDF2 with HMAC-SHA256. */
    private static final int ITERATIONS = 600_000;
    /** A longer password costs more to hash, and nobody needs one. */
    private static final int MAX_LENGTH = 1024;
    private static final int HASH_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Compared with if the user does not exist, so that the response time does not reveal which names exist. */
    private static final String UNKNOWN_USER = hash(token());

    private Passwords() {
    }

    public static String hash(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return SCHEME + ":" + ITERATIONS + ":" + encode(salt) + ":" + encode(derive(password, salt, ITERATIONS));
    }

    static boolean isValidHash(String stored) {
        String[] parts = stored.split(":");
        try {
            return parts.length == 4 && parts[0].equals(SCHEME) && Integer.parseInt(parts[1]) >= 100_000
                    && Base64.getUrlDecoder().decode(parts[2]).length >= 16
                    && Base64.getUrlDecoder().decode(parts[3]).length == HASH_BITS / 8;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** @param stored the hash of the user, or null if the user does not exist */
    static boolean matches(String password, String stored) {
        String[] parts = (stored == null ? UNKNOWN_USER : stored).split(":");
        byte[] actual = derive(password.length() > MAX_LENGTH ? "" : password, Base64.getUrlDecoder().decode(parts[2]),
                Integer.parseInt(parts[1]));
        return MessageDigest.isEqual(actual, Base64.getUrlDecoder().decode(parts[3])) && stored != null;
    }

    private static byte[] derive(String password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, HASH_BITS);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Every Java runtime supports PBKDF2 with HMAC-SHA256", e);
        } finally {
            spec.clearPassword();
        }
    }

    /** Creates an unguessable token. */
    static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return encode(bytes);
    }

    static boolean sameSecret(String a, String b) {
        return MessageDigest.isEqual(sha256(a), sha256(b));
    }

    static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
