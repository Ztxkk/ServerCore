package dev.servercore.admin;

/** What a user of the dashboard may do. */
public enum Role {
    /** Reads the networks that are linked to the own account, and nothing about this installation. */
    OWNER,
    /** Reads everything. */
    VIEWER,
    /** Also changes the network. */
    OPERATOR
}
