package dev.servercore.api.servers;

/** Lifecycle state of a server. */
public enum ServerStatus {
    /** Registered, but not ready for players. */
    STARTING,
    /** Ready for players. */
    ONLINE,
    /** Running, but closed for players by an administrator. */
    MAINTENANCE,
    /** Shutting down. */
    STOPPING,
    /** Shut down cleanly. */
    OFFLINE,
    /** Stopped sending heartbeats without saying goodbye: crashed, frozen or cut off from Redis. */
    UNAVAILABLE;

    /**
     * Tells whether the server process is running and connected.
     *
     * @return true for STARTING, ONLINE, MAINTENANCE and STOPPING
     */
    public boolean isAlive() {
        return this != OFFLINE && this != UNAVAILABLE;
    }
}
