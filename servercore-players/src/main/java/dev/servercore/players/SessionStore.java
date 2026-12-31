package dev.servercore.players;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.players.PlayerSession;
import dev.servercore.common.Json;
import dev.servercore.messaging.Envelope;
import dev.servercore.messaging.MessageAuthenticator;
import dev.servercore.messaging.RedisConnection;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Live sessions in Redis. A session belongs to the server that created it. It expires if the owner stops renewing
 * it, so a crash leaves no ghosts. A newer session of the same player replaces the old one, and the old owner can
 * no longer change it.
 */
final class SessionStore {

    /** Time after which the session of a crashed owner is gone. */
    static final Duration LIFETIME = Duration.ofSeconds(60);

    private static final String ENVELOPE_CHANNEL = "servercore.session";

    private static final byte[] WRITE = bytes("""
            local current = redis.call('HGET', KEYS[1], 'id')
            if ARGV[4] == '0' and current and current ~= ARGV[1] then
              return 0
            end
            redis.call('HSET', KEYS[1], 'id', ARGV[1], 'data', ARGV[2])
            redis.call('PEXPIRE', KEYS[1], ARGV[3])
            return 1
            """);

    private static final byte[] REMOVE = bytes("""
            if redis.call('HGET', KEYS[1], 'id') ~= ARGV[1] then
              return 0
            end
            return redis.call('DEL', KEYS[1])
            """);

    private final RedisConnection redis;
    private final MessageAuthenticator authenticator;
    private final String selfId;

    SessionStore(RedisConnection redis, MessageAuthenticator authenticator, String selfId) {
        this.redis = redis;
        this.authenticator = authenticator;
        this.selfId = selfId;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private byte[] key(UUID uuid) {
        return bytes(redis.key("session", uuid.toString()));
    }

    /** Stores a new session and replaces any other session of the player. */
    CompletableFuture<Boolean> create(PlayerSession session) {
        return write(session, true);
    }

    /** Stores a changed session and renews it. Returns false if another session has replaced it. */
    CompletableFuture<Boolean> renew(PlayerSession session) {
        return write(session, false);
    }

    private CompletableFuture<Boolean> write(PlayerSession session, boolean replace) {
        byte[] data = Envelope.create(ENVELOPE_CHANNEL, 1, selfId, "", bytes(Json.write(session))).seal(authenticator);
        return redis.async(client -> (Long) client.eval(WRITE, List.of(key(session.uuid())), List.of(
                bytes(session.id().toString()), data, bytes(String.valueOf(LIFETIME.toMillis())), bytes(replace ? "1" : "0"))) == 1);
    }

    /** Removes a session. Returns false if another session has replaced it. */
    CompletableFuture<Boolean> remove(PlayerSession session) {
        return redis.async(client -> (Long) client.eval(REMOVE, List.of(key(session.uuid())),
                List.of(bytes(session.id().toString()))) == 1);
    }

    CompletableFuture<Optional<PlayerSession>> find(UUID uuid) {
        return redis.async(client -> {
            byte[] data = client.hget(key(uuid), bytes("data"));
            if (data == null) {
                return Optional.empty();
            }
            Envelope envelope = Envelope.open(data, authenticator);
            PlayerSession session = Json.read(new String(envelope.payload(), StandardCharsets.UTF_8), PlayerSession.class);
            if (!envelope.channel().equals(ENVELOPE_CHANNEL) || !uuid.equals(session.uuid())) {
                throw new ServerCoreException(ErrorCode.UNAUTHORIZED, "The stored session belongs to another player");
            }
            return Optional.of(session);
        });
    }
}
