package com.manaforge.mobile.server;

import com.google.gson.JsonObject;

import java.util.List;
import java.util.Map;

/** One API request as the handlers see it: method, path, query, body and headers (lower-case names). */
public record Request(String method, String path, Map<String, List<String>> query, String body,
        Map<String, String> headers) {

    public JsonObject json() {
        return Json.object(body);
    }

    public String param(String name, String fallback) {
        List<String> values = params(name);
        return values.isEmpty() || values.get(0).isEmpty() ? fallback : values.get(0);
    }

    /** Every value of a parameter the query repeats. */
    public List<String> params(String name) {
        return query.getOrDefault(name, List.of());
    }

    public int intParam(String name, int fallback) {
        try {
            return Integer.parseInt(param(name, String.valueOf(fallback)));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
