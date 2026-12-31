package dev.servercore.api;

import java.time.Duration;
import java.util.Map;

/**
 * Result of a health check.
 *
 * @param components state of each component by name, for example {@code redis} and {@code database}
 */
public record HealthReport(Map<String, Component> components) {

    public HealthReport {
        components = Map.copyOf(components);
    }

    /**
     * Tells whether every component is healthy.
     *
     * @return true if nothing is down
     */
    public boolean healthy() {
        return components.values().stream().allMatch(Component::healthy);
    }

    /**
     * State of one component.
     *
     * @param healthy whether the component answered
     * @param latency how long the check took
     * @param detail  a short description that never contains credentials or host names
     */
    public record Component(boolean healthy, Duration latency, String detail) {
    }
}
