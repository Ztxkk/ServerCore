package dev.servercore.core;

import dev.servercore.api.servers.ServerInfo;
import java.util.List;

/**
 * What a network tells a dashboard that somebody else hosts. It contains no players, addresses or metadata.
 *
 * @param servers    all servers of the network
 * @param components state of the backends
 */
public record NetworkReport(List<ServerInfo> servers, List<Component> components) {

    /** Address of the API that takes reports. */
    public static final String PATH = "/api/v1/report";

    /** @param detail text without host names or credentials */
    public record Component(String name, boolean healthy, double latencyMs, String detail) {
    }

    /**
     * Answer to a report.
     *
     * @param linked            whether the network belongs to an account
     * @param nextReportSeconds when the dashboard expects the next report
     */
    public record Answer(boolean linked, int nextReportSeconds) {
    }

    /** Asks for a connection. */
    public record LinkRequest(String network) {
    }

    /**
     * A connection that nobody has accepted yet.
     *
     * @param code  what the owner enters on the dashboard, once
     * @param token what the network identifies itself with from now on
     */
    public record LinkOffer(String code, String token, int expiresInSeconds) {
    }
}
