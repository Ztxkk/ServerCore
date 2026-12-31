package dev.servercore.admin;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** Limits the login attempts of a client address. */
final class LoginLimiter {

    static final int MAX_ATTEMPTS = 10;
    static final Duration WINDOW = Duration.ofMinutes(10);
    private static final int MAX_CLIENTS = 10_000;

    private record Attempts(int count, long endsAt) {
    }

    private final Map<String, Attempts> clients = new LinkedHashMap<>();
    private final LongSupplier clock;

    LoginLimiter(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * Counts an attempt before the password is checked, so that parallel attempts cannot exceed the limit.
     *
     * @return zero if the attempt is allowed, otherwise the time to wait
     */
    synchronized Duration tryAttempt(InetAddress client) {
        long now = clock.getAsLong();
        clients.values().removeIf(attempts -> now - attempts.endsAt() >= 0);
        String key = key(client);
        Attempts attempts = clients.getOrDefault(key, new Attempts(0, now + WINDOW.toNanos()));
        if (attempts.count() >= MAX_ATTEMPTS) {
            return Duration.ofNanos(attempts.endsAt() - now);
        }
        clients.put(key, new Attempts(attempts.count() + 1, attempts.endsAt()));
        if (clients.size() > MAX_CLIENTS) {
            clients.remove(clients.keySet().iterator().next());
        }
        return Duration.ZERO;
    }

    /**
     * Takes back the attempt that was successful. Failed attempts still count, otherwise somebody with an account of
     * their own could log in now and then to get any number of guesses for the other accounts.
     */
    synchronized void succeeded(InetAddress client) {
        clients.computeIfPresent(key(client), (key, attempts) ->
                attempts.count() <= 1 ? null : new Attempts(attempts.count() - 1, attempts.endsAt()));
    }

    /** A client usually owns a whole /64 network of IPv6 addresses. */
    private static String key(InetAddress client) {
        byte[] address = client.getAddress();
        return HexFormat.of().formatHex(client instanceof Inet6Address ? Arrays.copyOf(address, 8) : address);
    }
}
