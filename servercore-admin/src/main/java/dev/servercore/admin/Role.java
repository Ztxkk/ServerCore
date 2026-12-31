package dev.servercore.admin;

/** What a user of the dashboard may do. */
public enum Role {
    /** Reads everything. */
    VIEWER,
    /** Also changes the network. */
    OPERATOR
}
