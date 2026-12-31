package dev.servercore.api;

/** Reasons for a {@link ServerCoreException}. New constants may be added in minor versions. */
public enum ErrorCode {
    /** An argument, configuration value or message is invalid. Retrying does not help. */
    INVALID,
    /** The requested object does not exist. */
    NOT_FOUND,
    /** A concurrent change won. Read the current state and try again. */
    CONFLICT,
    /** A signature, credential or permission check failed. */
    UNAUTHORIZED,
    /** A bounded queue is full. Slow down and try again later. */
    OVERLOADED,
    /** Redis, the database or ServerCore itself cannot be reached. */
    UNAVAILABLE,
    /** The operation took too long. Its outcome is unknown. */
    TIMEOUT,
    /** The service has been shut down. */
    CLOSED,
    /** An unexpected failure. The cause has the details. */
    INTERNAL
}
