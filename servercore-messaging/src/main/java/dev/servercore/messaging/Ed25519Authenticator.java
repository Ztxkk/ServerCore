package dev.servercore.messaging;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Ed25519 signatures with one key pair per server. Each server knows the public keys of the servers it trusts, so
 * a compromised server cannot speak for another one.
 */
public final class Ed25519Authenticator implements MessageAuthenticator {

    private static final String ALGORITHM = "Ed25519";

    private final PrivateKey privateKey;
    private final Map<String, PublicKey> trusted = new HashMap<>();

    /**
     * @param selfId      ID of this server
     * @param self        key pair of this server
     * @param trustedKeys Base64 encoded public keys by server ID
     */
    public Ed25519Authenticator(String selfId, KeyPair self, Map<String, String> trustedKeys) {
        this.privateKey = self.getPrivate();
        trustedKeys.forEach((id, key) -> trusted.put(id, decodePublicKey(id, key)));
        trusted.put(selfId, self.getPublic());
    }

    /** Reads the key pair of this server, or creates it on the first start. */
    public static KeyPair loadOrCreate(Path file) {
        try {
            if (Files.notExists(file)) {
                KeyPair pair = KeyPairGenerator.getInstance(ALGORITHM).generateKeyPair();
                Files.createDirectories(file.toAbsolutePath().getParent());
                try {
                    if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                        Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                    } else {
                        Files.createFile(file);
                    }
                    Files.write(file, List.of(encode(pair.getPrivate().getEncoded()), encodePublicKey(pair.getPublic())));
                    return pair;
                } catch (FileAlreadyExistsException e) {
                    // Another process was faster. Use its key.
                }
            }
            List<String> lines = Files.readAllLines(file);
            KeyFactory factory = KeyFactory.getInstance(ALGORITHM);
            return new KeyPair(
                    factory.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(lines.get(1)))),
                    factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(lines.get(0)))));
        } catch (IOException | GeneralSecurityException | IllegalArgumentException | IndexOutOfBoundsException e) {
            throw new ServerCoreException(ErrorCode.INVALID, "Cannot read or create the identity key " + file, e);
        }
    }

    public static String encodePublicKey(PublicKey key) {
        return encode(key.getEncoded());
    }

    private static String encode(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static PublicKey decodePublicKey(String id, String text) {
        try {
            return KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(text)));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new ServerCoreException(ErrorCode.INVALID, "The trusted key of server '" + id + "' is not a valid Ed25519 key", e);
        }
    }

    @Override
    public byte scheme() {
        return 2;
    }

    @Override
    public int signatureLength() {
        return 64;
    }

    @Override
    public byte[] sign(byte[] data, int length) {
        try {
            Signature signature = Signature.getInstance(ALGORITHM);
            signature.initSign(privateKey);
            signature.update(data, 0, length);
            return signature.sign();
        } catch (GeneralSecurityException e) {
            throw new ServerCoreException(ErrorCode.INTERNAL, "Cannot sign", e);
        }
    }

    @Override
    public boolean verify(String source, byte[] data, int length, byte[] signature) {
        PublicKey key = trusted.get(source);
        if (key == null) {
            return false;
        }
        try {
            Signature verifier = Signature.getInstance(ALGORITHM);
            verifier.initVerify(key);
            verifier.update(data, 0, length);
            return verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }
}
