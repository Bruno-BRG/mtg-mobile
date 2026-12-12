package com.manaforge.mobile.server;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Online mode: the phone's server passes /api on to the ManaForge server, so the web view keeps one origin
 * (127.0.0.1) and its cookies, CSRF header and event streams work as in a browser. Set-Cookie answers are rewritten
 * for that origin: no Domain, no Secure (the phone's side is plain http on the loopback), Path kept.
 */
public final class RemoteProxy {

    private static final Set<String> HOP_HEADERS = Set.of(
            "connection", "keep-alive", "transfer-encoding", "te", "trailer", "upgrade", "host", "content-length",
            "accept-encoding", "origin", "referer");

    private final String baseUrl;
    private volatile String sessionCookie;

    public RemoteProxy(String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public String baseUrl() {
        return baseUrl;
    }

    /** The cookie the web view last sent the server, for the app's own calls (sync, updates) as the same person. */
    public String sessionCookie() {
        return sessionCookie;
    }

    public void rememberCookie(String cookie) {
        sessionCookie = cookie;
    }

    public Reply forward(Request request, String rawQuery) throws IOException {
        String target = baseUrl + request.path() + (rawQuery == null || rawQuery.isEmpty() ? "" : "?" + rawQuery);
        HttpURLConnection connection = (HttpURLConnection) new URL(target).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(8_000);
        // Event streams included: the server sends a keepalive every 15 s, so a minute without a byte means it
        // vanished, and closing the answer lets the web view's EventSource reconnect instead of holding this thread.
        connection.setReadTimeout(60_000);
        try {
            // Android's HttpURLConnection sends PATCH as it is; the server takes nothing else for a PATCH route.
            connection.setRequestMethod(request.method());
        } catch (ProtocolException e) {
            // The desktop JDK's refuses PATCH. Only the desktop build (DesktopMain) gets here.
            connection.setRequestMethod("POST");
            connection.setRequestProperty("X-HTTP-Method-Override", request.method());
        }
        String cookie = request.headers().get("cookie");
        if (cookie != null && !cookie.isBlank()) {
            sessionCookie = cookie;
        }
        for (Map.Entry<String, String> header : request.headers().entrySet()) {
            if (!HOP_HEADERS.contains(header.getKey())) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
        }
        // The server checks Origin on unsafe requests; present the request as its own.
        connection.setRequestProperty("Origin", baseUrl);
        // A POST, PUT or PATCH always carries a body, an empty one included: without it HttpURLConnection sends no
        // Content-Length, and the proxy in front of the server refuses the request ("Fill with bot" posts none).
        byte[] sent = request.body() == null ? new byte[0] : request.body().getBytes(StandardCharsets.UTF_8);
        if (sent.length > 0 || Set.of("POST", "PUT", "PATCH").contains(request.method())) {
            // With output on and no type, HttpURLConnection labels the body a form, which the server refuses. The web
            // UI sends JSON or nothing, so an untyped body goes as JSON.
            if (connection.getRequestProperty("Content-Type") == null) {
                connection.setRequestProperty("Content-Type", "application/json");
            }
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(sent.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(sent);
            }
        }
        int status = connection.getResponseCode();
        InputStream body = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        String type = connection.getContentType() == null ? "application/octet-stream" : connection.getContentType();
        Reply reply = Reply.stream(status, type, body == null ? new java.io.ByteArrayInputStream(new byte[0]) : body);
        for (Map.Entry<String, List<String>> header : connection.getHeaderFields().entrySet()) {
            if (header.getKey() == null) {
                continue;
            }
            String name = header.getKey().toLowerCase(java.util.Locale.ROOT);
            if (name.equals("set-cookie")) {
                int index = 0;
                for (String setCookie : header.getValue()) {
                    // NanoHTTPD keeps one value per header name; numbered names are folded back in LocalServer.
                    // The first is plain, the next ones #1, #2, matching the order the browser must receive.
                    reply.header(index == 0 ? "Set-Cookie" : "Set-Cookie#" + index, localCookie(setCookie));
                    index++;
                }
            } else if (name.equals("cache-control") || name.equals("content-disposition") || name.equals("location")) {
                reply.header(header.getKey(), String.join(", ", header.getValue()));
            }
        }
        return reply;
    }

    static String localCookie(String cookie) {
        StringBuilder out = new StringBuilder();
        for (String part : cookie.split(";")) {
            String trimmed = part.strip();
            String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith("domain=") || lower.equals("secure") || lower.startsWith("samesite=none")) {
                continue;
            }
            if (out.length() > 0) {
                out.append("; ");
            }
            out.append(trimmed);
        }
        return out.toString();
    }

    /** True when the server answers its health check within a few seconds. */
    public boolean reachable() {
        try {
            HttpURLConnection connection = (HttpURLConnection) new URL(baseUrl + "/api/health").openConnection();
            connection.setConnectTimeout(3_000);
            connection.setReadTimeout(3_000);
            int status = connection.getResponseCode();
            connection.disconnect();
            return status == 200;
        } catch (IOException e) {
            return false;
        }
    }
}
