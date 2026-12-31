package dev.servercore.admin;

import java.util.Map;

/** Ends the handling of a request with an error answer. The message is shown to the client. */
final class HttpFailure extends RuntimeException {

    private static final long serialVersionUID = 1L;

    final int status;
    final String code;
    final transient Map<String, String> headers;

    HttpFailure(int status, String code, String message) {
        this(status, code, message, Map.of());
    }

    HttpFailure(int status, String code, String message, Map<String, String> headers) {
        super(message, null, false, false);
        this.status = status;
        this.code = code;
        this.headers = headers;
    }
}
