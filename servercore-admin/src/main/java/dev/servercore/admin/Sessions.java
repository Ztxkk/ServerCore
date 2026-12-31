package dev.servercore.admin;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** Logged-in users. */
final class Sessions {

    /** @param csrfToken value that a page of another site cannot know; required for every change */
    record Session(String user, Role role, String csrfToken, long expiresAt) {
    }

    // shortcut: kept in memory, so a restart logs everybody out. Move to Redis when more than one instance is needed.
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Duration timeout;
    private final LongSupplier clock;

    /** @param clock nanoseconds of a clock that never goes back */
    Sessions(Duration timeout, LongSupplier clock) {
        this.timeout = timeout;
        this.clock = clock;
    }

    /** Creates a session and returns its secret token. Only a hash of the token is kept. */
    String create(String user, Role role) {
        long now = clock.getAsLong();
        sessions.values().removeIf(session -> now - session.expiresAt() >= 0);
        String token = Passwords.token();
        sessions.put(key(token), new Session(user, role, Passwords.token(), now + timeout.toNanos()));
        return token;
    }

    Optional<Session> find(String token) {
        return Optional.ofNullable(sessions.get(key(token))).filter(session -> clock.getAsLong() - session.expiresAt() < 0);
    }

    void end(String token) {
        sessions.remove(key(token));
    }

    /** Ends all sessions of an account except one. */
    void endOthers(String account, String token) {
        String kept = key(token);
        sessions.entrySet().removeIf(entry -> entry.getValue().role() == Role.OWNER && entry.getValue().user().equals(account)
                && !entry.getKey().equals(kept));
    }

    private static String key(String token) {
        return Passwords.encode(Passwords.sha256(token));
    }
}
