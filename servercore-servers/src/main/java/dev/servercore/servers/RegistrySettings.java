package dev.servercore.servers;

import java.time.Duration;

/**
 * Timing of the registry. All servers of a network should use the same values.
 *
 * @param heartbeat        interval between heartbeats
 * @param unavailableAfter a server without heartbeat for this long counts as unavailable
 * @param forgetAfter      a server without heartbeat for this long is removed
 */
public record RegistrySettings(Duration heartbeat, Duration unavailableAfter, Duration forgetAfter) {

    public static final RegistrySettings DEFAULT =
            new RegistrySettings(Duration.ofSeconds(5), Duration.ofSeconds(15), Duration.ofDays(7));
}
