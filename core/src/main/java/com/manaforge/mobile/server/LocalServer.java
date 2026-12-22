package com.manaforge.mobile.server;

import com.google.gson.JsonArray;
import com.manaforge.mobile.util.Io;
import fi.iki.elonen.NanoHTTPD;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The HTTP server inside the app, on 127.0.0.1 only. The web view loads the ManaForge web UI from here, and the UI's
 * /api requests come back here: to the phone's own API offline, or on to the ManaForge server online. /api/mobile is
 * the phone's own (images, sync, updates) and is always answered here.
 */
public final class LocalServer extends NanoHTTPD {

    /** Where the web UI's files come from: the APK's assets on Android, a folder on a desktop. */
    public interface WebRoot {
        Optional<InputStream> open(String path) throws IOException;
    }

    /** Decides per request who answers /api. */
    public interface Mode {
        /** The proxy to the server when the phone plays online, else empty. */
        Optional<RemoteProxy> online();

        /** A request to the server could not connect; the phone answers from now on. */
        void lost();

        /** The proxy to the server whatever the mode says, for a request only the server can answer. */
        RemoteProxy server();

        /** The server answered a request made while the phone thought it was offline. */
        void reached();

        /** The ManaForge server's address, which links meant for other people (table invites) point at. */
        default String serverUrl() {
            return null;
        }
    }

    /** The end of Google sign-in, opened as a page when the browser hands the app its one-time code. */
    private static final String SIGN_IN_FINISH = "/api/auth/mobile/finish";
    /** Coming back from the browser, the phone's connection may take a moment; the code itself lasts two minutes. */
    private static final int SIGN_IN_TRIES = 8;
    private static final long SIGN_IN_RETRY_MS = 1_000;

    private static final Pattern TABLE_PATH = Pattern.compile("^/api/tables/([A-Z0-9]+)(/.*)?$");
    private static final Pattern MATCH_PATH = Pattern.compile("^/api/matches/([^/]+)(/.*)?$");
    private static final Pattern DRAFT_PATH = Pattern.compile("^/api/drafts/([^/]+)(/.*)?$");

    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("html", "text/html; charset=utf-8"), Map.entry("js", "text/javascript; charset=utf-8"),
            Map.entry("mjs", "text/javascript; charset=utf-8"), Map.entry("css", "text/css; charset=utf-8"),
            Map.entry("json", "application/json"), Map.entry("webmanifest", "application/manifest+json"),
            Map.entry("svg", "image/svg+xml"), Map.entry("png", "image/png"), Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"), Map.entry("webp", "image/webp"), Map.entry("ico", "image/x-icon"),
            Map.entry("woff2", "font/woff2"), Map.entry("woff", "font/woff"), Map.entry("mp3", "audio/mpeg"),
            Map.entry("ogg", "audio/ogg"), Map.entry("wav", "audio/wav"), Map.entry("txt", "text/plain"),
            Map.entry("wgsl", "text/plain"), Map.entry("glb", "model/gltf-binary"));

    /** The built web UI is about 2 MB and does not change while the app runs; files up to 1 MB stay in memory. */
    private static final long STATIC_FILE_LIMIT = 1024 * 1024;
    private static final long STATIC_CACHE_LIMIT = 8L * 1024 * 1024;

    private final OfflineApi offline;
    private final MobileApi mobile;
    private final WebRoot web;
    private final Mode mode;
    private final Map<String, byte[]> staticCache = new ConcurrentHashMap<>();
    private final AtomicLong staticBytes = new AtomicLong();
    private final Object indexLock = new Object();
    private volatile String indexServerUrl;
    private volatile byte[] indexHtml;

    public LocalServer(int port, OfflineApi offline, MobileApi mobile, WebRoot web, Mode mode) {
        super("127.0.0.1", port);
        this.offline = offline;
        this.mobile = mobile;
        this.web = web;
        this.mode = mode;
    }

    public void startServer() throws IOException {
        start(SOCKET_READ_TIMEOUT, true);
    }

    /**
     * NanoHTTPD gzips every text answer the client accepts gzip for, and its gzip stream holds bytes back until it has
     * enough to compress. An event stream then never reaches the web view's EventSource, and the table stops
     * following the match. Event streams go out uncompressed.
     */
    @Override
    protected boolean useGzipWhenAccepted(Response response) {
        String type = response.getMimeType();
        return type != null && !type.toLowerCase(Locale.ROOT).startsWith("text/event-stream")
                && super.useGzipWhenAccepted(response);
    }

    @Override
    public Response serve(IHTTPSession session) {
        String path = session.getUri();
        try {
            if (path.startsWith("/api/")) {
                return send(api(session, path));
            }
            return send(staticFile(path));
        } catch (ApiException e) {
            return send(error(e));
        } catch (RuntimeException e) {
            ApiException mapped = OfflineApi.fromEngine(e);
            if (mapped != null) {
                return send(error(mapped));
            }
            e.printStackTrace();
            return send(error(new ApiException(500, "Unexpected error: " + e)));
        } catch (IOException e) {
            return send(error(new ApiException(502, "No connection: " + e.getMessage())));
        }
    }

    private Reply api(IHTTPSession session, String path) throws IOException {
        Request request = request(session, path);
        if (path.startsWith("/api/mobile/")) {
            return mobile.handle(request).orElseThrow(() -> ApiException.notFound("Unknown route."));
        }
        if (path.equals(SIGN_IN_FINISH) && "GET".equals(request.method())) {
            return finishSignIn(request, session.getQueryParameterString());
        }
        Optional<RemoteProxy> online = mode.online();
        // Card images are served from the phone's cache in both modes; online the cache fills from Scryfall. The
        // by-name image route is the server's own (it resolves the name in its catalog), so online it is proxied.
        boolean image = path.startsWith("/api/cards/") && path.endsWith("/image")
                && !path.equals("/api/cards/image");
        if (online.isPresent() && !image && !localTable(path) && !localMatch(path)
                && !localDraft(path)) {
            try {
                Reply reply = online.get().forward(request, session.getQueryParameterString());
                return path.equals("/api/drafts") && "GET".equals(request.method()) ? withLocalDrafts(reply) : reply;
            } catch (ConnectException | UnknownHostException | NoRouteToHostException e) {
                // The connection went since the last check: answer from the phone instead of failing the page.
                mode.lost();
            } catch (SocketTimeoutException e) {
                // A change may have reached the server before the answer timed out; only a read is safe to answer here.
                if (!"GET".equals(request.method())) {
                    throw e;
                }
                mode.lost();
            }
        }
        return offline.handle(request).orElseThrow(ApiException::needsServer);
    }

    /**
     * Only the server can finish a sign-in, and the web view shows the answer as a page. So this always asks the
     * server, even while the phone thinks it is offline (it often does right after the browser gives the screen
     * back), and a failure lands on the sign-in page with its message, never on a bare JSON error.
     */
    private Reply finishSignIn(Request request, String query) {
        for (int attempt = 1; attempt <= SIGN_IN_TRIES; attempt++) {
            try {
                Reply reply = mode.server().forward(request, query);
                mode.reached();
                return reply.status() < 400 ? reply : signInFailed();
            } catch (ConnectException | UnknownHostException | NoRouteToHostException e) {
                // The request never left the phone, so the one-time code is still good.
                try {
                    Thread.sleep(SIGN_IN_RETRY_MS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return signInFailed();
                }
            } catch (IOException e) {
                // The server may have used the code already; asking again could not succeed.
                return signInFailed();
            }
        }
        return signInFailed();
    }

    private static Reply signInFailed() {
        return new Reply(302, "text/plain", new byte[0], null, new LinkedHashMap<>())
                .header("Location", "/login?error=google_failed");
    }

    /** A table made on the phone is always played on the phone, online or not. */
    private boolean localTable(String path) {
        Matcher matcher = TABLE_PATH.matcher(path);
        return matcher.matches() && offline.hasTable(matcher.group(1));
    }

    /** The log and the replay of a match played on the phone are the phone's too. */
    private boolean localMatch(String path) {
        Matcher matcher = MATCH_PATH.matcher(path);
        return matcher.matches() && offline.hasMatch(matcher.group(1));
    }

    /** A pod drafted on the phone stays on the phone, online or not. */
    private boolean localDraft(String path) {
        Matcher matcher = DRAFT_PATH.matcher(path);
        return matcher.matches() && offline.hasDraft(matcher.group(1));
    }

    /** The account's pods with the phone's own first, so that one begun offline is not lost when the server is back. */
    private Reply withLocalDrafts(Reply reply) throws IOException {
        JsonArray drafts = Json.GSON.toJsonTree(offline.localDrafts()).getAsJsonArray();
        if (reply.status() != 200 || drafts.isEmpty()) {
            return reply;
        }
        try (InputStream in = reply.stream()) {
            drafts.addAll(Json.object(Io.readText(in)).getAsJsonArray("drafts"));
        }
        return Reply.ok(Map.of("drafts", drafts));
    }

    private static Request request(IHTTPSession session, String path) throws IOException {
        String body = "";
        String length = session.getHeaders().get("content-length");
        if (length != null && Integer.parseInt(length) > 0) {
            byte[] bytes = new byte[Integer.parseInt(length)];
            InputStream in = session.getInputStream();
            int read = 0;
            while (read < bytes.length) {
                int n = in.read(bytes, read, bytes.length - read);
                if (n < 0) {
                    break;
                }
                read += n;
            }
            body = new String(bytes, 0, read, StandardCharsets.UTF_8);
        }
        return new Request(session.getMethod().name(), path, session.getParameters(), body,
                new LinkedHashMap<>(session.getHeaders()));
    }

    /** The web UI's files. Unknown paths are client routes of the single-page app, so they get index.html. */
    private Reply staticFile(String path) throws IOException {
        String clean = path.equals("/") ? "/index.html" : path;
        if (clean.contains("..")) {
            throw ApiException.notFound("Not found");
        }
        // The UI's service worker would cache this origin's files across app updates; the app serves them itself,
        // so the worker it gets removes itself.
        if (clean.equals("/sw.js")) {
            return Reply.bytes("text/javascript", "self.registration.unregister();".getBytes(StandardCharsets.UTF_8))
                    .header("Cache-Control", "no-store");
        }
        if (!clean.equals("/index.html")) {
            byte[] cached = staticCache.get(clean);
            if (cached != null) {
                return staticReply(clean, cached);
            }
        }
        Optional<InputStream> file = web.open(clean.substring(1));
        String name = clean;
        if (file.isEmpty()) {
            if (clean.lastIndexOf('.') > clean.lastIndexOf('/')) {
                throw ApiException.notFound("Not found");
            }
            file = web.open("index.html");
            name = "/index.html";
        }
        try (InputStream in = file.orElseThrow(() -> ApiException.notFound("Not found"))) {
            byte[] bytes = Io.readAll(in);
            if (name.equals("/index.html")) {
                return Reply.bytes(TYPES.get("html"), index(bytes)).header("Cache-Control", "no-store");
            }
            remember(clean, bytes);
            return staticReply(name, bytes);
        }
    }

    /** index.html with the phone's shell injected once per server address; the built file never changes in a run. */
    private byte[] index(byte[] raw) {
        String url = mode.serverUrl();
        if (indexHtml == null || !Objects.equals(indexServerUrl, url)) {
            synchronized (indexLock) {
                if (indexHtml == null || !Objects.equals(indexServerUrl, url)) {
                    indexHtml = MobileShell.inject(new String(raw, StandardCharsets.UTF_8), url)
                            .getBytes(StandardCharsets.UTF_8);
                    indexServerUrl = url;
                }
            }
        }
        return indexHtml;
    }

    private Reply staticReply(String name, byte[] bytes) {
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        Reply reply = Reply.bytes(TYPES.getOrDefault(extension, "application/octet-stream"), bytes);
        return name.startsWith("/assets/") ? reply.header("Cache-Control", "public, max-age=31536000, immutable") : reply;
    }

    /** Keeps a small web file in memory, up to the cache's total limit. */
    private void remember(String path, byte[] bytes) {
        if (bytes.length >= STATIC_FILE_LIMIT || staticCache.containsKey(path)) {
            return;
        }
        if (staticBytes.get() + bytes.length > STATIC_CACHE_LIMIT) {
            return;
        }
        if (staticCache.putIfAbsent(path, bytes) == null) {
            staticBytes.addAndGet(bytes.length);
        }
    }

    private static Reply error(ApiException e) {
        var body = new LinkedHashMap<String, Object>();
        body.put("message", e.getMessage());
        if (e.errors != null) {
            body.put("errors", e.errors);
        }
        if (e.unresolved != null) {
            body.put("unresolved", e.unresolved);
        }
        return Reply.json(e.status, body);
    }

    private static Response send(Reply reply) {
        Response.IStatus status = status(reply.status());
        Response response;
        if (reply.stream() != null) {
            response = new MultiCookieResponse(status, reply.contentType(), reply.stream(), -1);
            response.setChunkedTransfer(true);
        } else {
            response = new MultiCookieResponse(status, reply.contentType(), new ByteArrayInputStream(reply.body()),
                    reply.body().length);
        }
        reply.headers().forEach(response::addHeader);
        return response;
    }

    private static Response.IStatus status(int code) {
        for (Response.Status known : Response.Status.values()) {
            if (known.getRequestStatus() == code) {
                return known;
            }
        }
        return new Response.IStatus() {
            @Override
            public String getDescription() {
                return code + " Status";
            }

            @Override
            public int getRequestStatus() {
                return code;
            }
        };
    }

    /** NanoHTTPD keeps one value per header; a login sets several cookies, sent as "Set-Cookie#n" and folded here. */
    private static final class MultiCookieResponse extends Response {
        MultiCookieResponse(IStatus status, String mimeType, InputStream data, long totalBytes) {
            super(status, mimeType, data, totalBytes);
        }

        @Override
        protected void printHeader(PrintWriter writer, String key, String value) {
            super.printHeader(writer, key.startsWith("Set-Cookie#") ? "Set-Cookie" : key, value);
        }
    }
}
