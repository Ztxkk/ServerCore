package dev.servercore.api.servers;

/** Software that a network member runs on. */
public enum PlatformType {
    VELOCITY, PAPER, FOLIA,
    /** A process without a Minecraft server, for example the administration service. */
    STANDALONE;

    /**
     * Tells whether this platform is a proxy.
     *
     * @return true for proxies
     */
    public boolean isProxy() {
        return this == VELOCITY;
    }

    /**
     * Tells whether players can be sent to this platform.
     *
     * @return true for Paper and Folia
     */
    public boolean isBackend() {
        return this == PAPER || this == FOLIA;
    }
}
