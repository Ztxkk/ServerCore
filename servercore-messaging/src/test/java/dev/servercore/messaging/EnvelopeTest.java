package dev.servercore.messaging;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EnvelopeTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final String OTHER = "fedcba9876543210fedcba9876543210";

    private final HmacAuthenticator hmac = new HmacAuthenticator(SECRET, null);

    private static ErrorCode openFails(byte[] data, MessageAuthenticator authenticator) {
        return assertThrows(ServerCoreException.class, () -> Envelope.open(data, authenticator)).code();
    }

    private static Envelope sample() {
        return Envelope.create("test.channel", 3, "lobby-1", "survival-ä", "payload €".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void roundTrip() {
        Envelope sent = sample();
        Envelope received = Envelope.open(sent.seal(hmac), hmac);
        assertArrayEquals(sent.payload(), received.payload());
        assertEquals(sent.id(), received.id());
        assertEquals("test.channel|3|lobby-1|survival-ä|" + sent.sentAt(), received.channel() + "|" + received.version()
                + "|" + received.source() + "|" + received.target() + "|" + received.sentAt());
    }

    @Test
    void everyChangedByteIsDetected() {
        byte[] sealed = sample().seal(hmac);
        for (int i = 0; i < sealed.length; i++) {
            byte[] changed = sealed.clone();
            changed[i] ^= 1;
            openFails(changed, hmac);
        }
        for (int length = 0; length < sealed.length; length++) {
            openFails(java.util.Arrays.copyOf(sealed, length), hmac);
        }
    }

    @Test
    void garbageNeverCausesAnythingButAServerCoreException() {
        Random random = new Random(1);
        for (int i = 0; i < 20_000; i++) {
            byte[] garbage = new byte[random.nextInt(200)];
            random.nextBytes(garbage);
            if (garbage.length > 4) {
                System.arraycopy(new byte[] {0x53, 0x43, 1, 1}, 0, garbage, 0, 4);
            }
            openFails(garbage, hmac);
        }
    }

    @Test
    void secretsCanBeRotated() {
        byte[] oldMessage = sample().seal(hmac);
        assertEquals("lobby-1", Envelope.open(oldMessage, new HmacAuthenticator(OTHER, SECRET)).source());
        assertEquals(ErrorCode.UNAUTHORIZED, openFails(oldMessage, new HmacAuthenticator(OTHER, null)));
        assertThrows(ServerCoreException.class, () -> new HmacAuthenticator("short", null));
    }

    @Test
    void ed25519StopsServersFromImpersonatingEachOther(@TempDir Path directory) {
        KeyPair lobby = Ed25519Authenticator.loadOrCreate(directory.resolve("keys/lobby.key"));
        KeyPair evil = Ed25519Authenticator.loadOrCreate(directory.resolve("keys/evil.key"));
        assertEquals(lobby.getPublic(), Ed25519Authenticator.loadOrCreate(directory.resolve("keys/lobby.key")).getPublic());
        var receiver = new Ed25519Authenticator("proxy", Ed25519Authenticator.loadOrCreate(directory.resolve("keys/proxy.key")),
                Map.of("lobby-1", Ed25519Authenticator.encodePublicKey(lobby.getPublic()),
                        "evil", Ed25519Authenticator.encodePublicKey(evil.getPublic())));
        assertEquals("lobby-1", Envelope.open(sample().seal(new Ed25519Authenticator("lobby-1", lobby, Map.of())), receiver).source());
        // The evil server is trusted, but only as itself.
        assertEquals(ErrorCode.UNAUTHORIZED, openFails(sample().seal(new Ed25519Authenticator("evil", evil, Map.of())), receiver));
        assertEquals(ErrorCode.UNAUTHORIZED, openFails(sample().seal(hmac), receiver));
    }
}
