package dev.acp;

import java.util.Optional;

/// A request that is answered with a JSON-RPC error.
final class Refused extends Exception {

    private static final long serialVersionUID = 1L;

    static final int PARSE_ERROR = -32700;
    static final int INVALID_REQUEST = -32600;
    static final int METHOD_NOT_FOUND = -32601;
    static final int INVALID_PARAMS = -32602;
    static final int INTERNAL_ERROR = -32603;
    static final int NOT_FOUND = -32002;

    private final int code;
    private final Optional<String> sessionId;

    private Refused(int code, String message, Optional<String> sessionId) {
        super(message);
        this.code = code;
        this.sessionId = sessionId;
    }

    Refused(int code, String message) { this(code, message, Optional.empty()); }

    static Refused params(String why) { return new Refused(INVALID_PARAMS, why); }

    /// The session does not exist, or, for a request that needs it active, was not created, loaded
    /// or resumed on this connection.
    static Refused noSuchSession(String id) { return new Refused(NOT_FOUND, "there is no such session", Optional.of(id)); }

    int code() { return code; }

    String why() { return String.valueOf(getMessage()); }

    /// The session the error is about, which ACP wants in the error's `data`.
    Optional<String> sessionId() { return sessionId; }
}
