package com.manaforge.mobile.server;

import com.google.gson.JsonObject;

import java.util.Map;

/** One API request as the handlers see it: method, path, query, body and headers (lower-case names). */
public record Request(String method, String path, Map<String, String> query, String body, Map<String, String> headers) {

    public JsonObject json() {
        return Json.object(body);
    }

    public String param(String name, String fallback) {
        String value = query.get(name);
        return value == null || value.isEmpty() ? fallback : value;
    }

    public int intParam(String name, int fallback) {
        try {
            return Integer.parseInt(param(name, String.valueOf(fallback)));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
