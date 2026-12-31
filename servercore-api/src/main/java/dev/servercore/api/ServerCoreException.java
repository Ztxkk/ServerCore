package dev.servercore.api;

import java.util.Objects;

/** The only exception type that ServerCore services report. */
public final class ServerCoreException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ErrorCode code;

    public ServerCoreException(ErrorCode code, String message) {
        this(code, message, null);
    }

    public ServerCoreException(ErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = Objects.requireNonNull(code, "code");
    }

    /**
     * Returns the kind of failure.
     *
     * @return the error code
     */
    public ErrorCode code() {
        return code;
    }

    @Override
    public String toString() {
        return "ServerCoreException[" + code + "]: " + getMessage();
    }
}
