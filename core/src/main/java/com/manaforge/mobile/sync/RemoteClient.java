package com.manaforge.mobile.sync;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.manaforge.mobile.util.Io;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.function.Supplier;

/**
 * The phone's own calls to the ManaForge server, for sync and updates. They use the session the person signed in
 * with in the web UI: the local server sees that cookie pass by on every proxied request and hands it here.
 */
public final class RemoteClient {

    /** The server answered with an error status. */
    public static final class Status extends IOException {
        public final int code;

        Status(int code, String url) {
            super("O servidor respondeu " + code + " em " + url);
            this.code = code;
        }
    }

    private final Supplier<String> baseUrl;
    private final Supplier<String> cookie;

    public RemoteClient(Supplier<String> baseUrl, Supplier<String> cookie) {
        this.baseUrl = baseUrl;
        this.cookie = cookie;
    }

    public JsonElement getJson(String pathOrUrl) throws IOException {
        HttpURLConnection connection = open(pathOrUrl);
        int status = connection.getResponseCode();
        if (status != 200) {
            connection.disconnect();
            throw new Status(status, pathOrUrl);
        }
        try (InputStream in = connection.getInputStream()) {
            return JsonParser.parseString(Io.readText(in));
        }
    }

    /** Opens a GET to a path on the server or a full URL elsewhere (an update file on a release host). */
    public HttpURLConnection open(String pathOrUrl) throws IOException {
        String url = pathOrUrl.startsWith("http") ? pathOrUrl : baseUrl.get() + pathOrUrl;
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(8_000);
        connection.setReadTimeout(60_000);
        connection.setRequestProperty("Accept", "application/json");
        String session = cookie.get();
        if (session != null && !pathOrUrl.startsWith("http")) {
            connection.setRequestProperty("Cookie", session);
        }
        return connection;
    }
}
