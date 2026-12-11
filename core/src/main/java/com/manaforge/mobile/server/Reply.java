package com.manaforge.mobile.server;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** One answer: a status, a content type and either bytes or a stream (an event stream, a proxied body). */
public record Reply(int status, String contentType, byte[] body, InputStream stream, Map<String, String> headers) {

    public static Reply json(int status, Object value) {
        return new Reply(status, "application/json", Json.write(value).getBytes(StandardCharsets.UTF_8), null,
                new LinkedHashMap<>());
    }

    public static Reply ok(Object value) {
        return json(200, value);
    }

    public static Reply created(Object value) {
        return json(201, value);
    }

    public static Reply noContent() {
        return new Reply(204, "text/plain", new byte[0], null, new LinkedHashMap<>());
    }

    public static Reply bytes(String contentType, byte[] body) {
        return new Reply(200, contentType, body, null, new LinkedHashMap<>());
    }

    public static Reply stream(int status, String contentType, InputStream stream) {
        return new Reply(status, contentType, null, stream, new LinkedHashMap<>());
    }

    public Reply header(String name, String value) {
        headers.put(name, value);
        return this;
    }
}
