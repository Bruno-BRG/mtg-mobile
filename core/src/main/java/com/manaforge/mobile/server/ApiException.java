package com.manaforge.mobile.server;

import java.util.List;
import java.util.Map;

/** An error answer in the server's shape: { message, errors?, unresolved? } with the server's status codes. */
public final class ApiException extends RuntimeException {

    final int status;
    final Map<String, List<String>> errors;
    final List<String> unresolved;

    public ApiException(int status, String message) {
        this(status, message, null, null);
    }

    public ApiException(int status, String message, Map<String, List<String>> errors, List<String> unresolved) {
        super(message);
        this.status = status;
        this.errors = errors;
        this.unresolved = unresolved;
    }

    static ApiException notFound(String message) {
        return new ApiException(404, message);
    }

    static ApiException invalid(String field, String message) {
        return new ApiException(422, message, Map.of(field, List.of(message)), null);
    }

    static ApiException conflict(String message) {
        return new ApiException(409, message);
    }

    /** For server features the phone does not have offline, such as the deck wizard or prices. */
    static ApiException needsServer() {
        return new ApiException(503, "This needs a connection to the server.");
    }
}
