package com.manaforge.mobile.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.manaforge.mobile.DesktopMain;
import com.manaforge.mobile.MobileApp;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The phone losing its connection while the app runs: the next request is answered by the phone, with the decks
 * sync copied from the account and the community decks the bots play, and a table made offline stays on the phone.
 */
class ConnectionLossTest {

    private static final File FORGE = new File(System.getProperty("manaforge.forge.dir"));
    private static final File CATALOG = new File(System.getProperty("manaforge.catalog"));

    private final HttpClient http = HttpClient.newHttpClient();
    private HttpServer server;

    @TempDir
    Path data;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void answersFromThePhoneOnceTheServerIsGone() throws Exception {
        server = fakeServer();
        try (MobileApp app = new MobileApp(DesktopMain.platform(data.toFile(), FORGE, CATALOG, data.toFile()), "test")) {
            String base = app.url();
            app.setServerUrl("http://127.0.0.1:" + server.getAddress().getPort());
            assertTrue(app.online().isPresent(), "the fake server answers its health check");
            while (app.sync().running()) {
                Thread.sleep(50); // the sync the app began on its own, against its default server
            }
            assertTrue(app.sync().run().ok(), "sync: " + app.sync().last());

            // Online, the server answers: only its one deck.
            assertEquals(List.of("Account Deck"), names(call(base, "/api/decks", 200)));

            // The connection goes. The very next request is answered by the phone, and the mode follows.
            server.stop(0);
            server = null;
            List<String> mine = names(call(base, "/api/decks", 200));
            assertTrue(mine.contains("Account Deck"), "the account's deck was copied to the phone: " + mine);
            assertFalse(mine.contains("Mono Red Burn"), "the starters give way to the account's decks: " + mine);
            assertTrue(app.store().starterDecks().stream().anyMatch(deck -> deck.name().equals("Mono Red Burn")),
                    "the bots keep the starters");
            assertFalse(mine.contains("Alice's Elves"), "another player's deck is not listed as the player's own");
            assertFalse(app.online().isPresent());
            JsonObject status = call(base, "/api/mobile/status", 200).getAsJsonObject();
            assertEquals("offline", status.get("mode").getAsString());
            JsonObject offline = status.getAsJsonObject("offline");
            assertTrue(offline.get("signed_in").getAsBoolean(), "sync linked the account");
            assertTrue(offline.get("missing").getAsInt() > 0, "the decks' and tokens' images are not on the phone yet");
            assertEquals(1, status.get("community_decks").getAsInt());

            JsonArray community = call(base, "/api/decks?scope=public", 200).getAsJsonObject().getAsJsonArray("decks");
            assertEquals(1, community.size(), "the player's own public deck stays theirs, not a community copy");
            JsonObject elves = community.get(0).getAsJsonObject();
            assertEquals("Alice's Elves", elves.getAsJsonObject("deck").get("name").getAsString());
            assertEquals("Alice", elves.get("owner_name").getAsString());

            // Card search runs on the phone's catalog.
            JsonArray found = call(base, "/api/cards/search?q=Llanowar", 200).getAsJsonObject().getAsJsonArray("data");
            assertFalse(found.isEmpty(), "the catalog on the phone finds the card");

            // A bot at a casual table takes a community deck or a starter, never the player's own.
            String code = post(base, "/api/tables", "{\"name\":\"Offline\",\"format\":\"casual\",\"max_players\":2}")
                    .getAsJsonObject("table").get("code").getAsString();
            JsonObject seats = post(base, "/api/tables/" + code + "/seats/1/bot", "{\"level\":\"easy\"}");
            long botDeck = seats.getAsJsonArray("seats").get(1).getAsJsonObject().get("deck_id").getAsLong();
            String origin = app.store().deck(botDeck).orElseThrow().origin();
            assertTrue(origin.equals("community") || origin.equals("starter"), "bot deck origin: " + origin);

            app.store().createDraft("offlinepod23", "draft", "DOM", "Dominaria", 8);

            // The server comes back: the pod begun offline is listed with the account's, and the table made offline is still answered by the phone.
            server = fakeServer();
            app.setServerUrl("http://127.0.0.1:" + server.getAddress().getPort());
            assertTrue(app.online().isPresent());
            JsonArray pods = call(base, "/api/drafts", 200).getAsJsonObject().getAsJsonArray("drafts");
            assertEquals(2, pods.size(), "the phone's and the server's: " + pods);
            assertEquals("waiting", call(base, "/api/drafts/offlinepod23", 200).getAsJsonObject()
                    .getAsJsonObject("draft").get("status").getAsString());
            assertEquals(code, call(base, "/api/tables/" + code, 200).getAsJsonObject()
                    .getAsJsonObject("table").get("code").getAsString());
        }
    }

    /** Back from the browser the phone may think it is offline: sign-in still finishes, or says why on its page. */
    @Test
    void finishesGoogleSignInWhateverTheModeSays() throws Exception {
        server = fakeServer();
        int port = server.getAddress().getPort();
        try (MobileApp app = new MobileApp(DesktopMain.platform(data.toFile(), FORGE, CATALOG, data.toFile()), "test")) {
            app.setServerUrl("http://127.0.0.1:" + port);
            app.connectionLost();
            HttpResponse<String> done = page(app.url(), "/api/auth/mobile/finish?code=good&verifier=v");
            assertEquals(302, done.statusCode());
            assertEquals("/", done.headers().firstValue("location").orElseThrow());
            assertTrue(done.headers().allValues("set-cookie").toString().contains("JSESSIONID=signed-in"));
            assertTrue(app.online().isPresent(), "the server answered, so the phone is online");

            // The server is not there at first and comes back while the phone is still trying.
            server.stop(0);
            var back = new Thread(() -> {
                try {
                    Thread.sleep(2_500);
                    server = fakeServer(port);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            back.start();
            done = page(app.url(), "/api/auth/mobile/finish?code=good&verifier=v");
            back.join();
            assertEquals("/", done.headers().firstValue("location").orElseThrow());

            // It never comes back: the sign-in page, with its message.
            server.stop(0);
            server = null;
            done = page(app.url(), "/api/auth/mobile/finish?code=good&verifier=v");
            assertEquals(302, done.statusCode());
            assertEquals("/login?error=google_failed", done.headers().firstValue("location").orElseThrow());
        }
    }

    private HttpResponse<String> page(String base, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path.substring(1))).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    // The ManaForge server, as far as sync and the proxy need it.

    private static HttpServer fakeServer() throws IOException {
        return fakeServer(0);
    }

    private static HttpServer fakeServer(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getQuery();
            switch (path) {
                case "/api/health" -> send(exchange, 200, "{\"status\":\"ok\"}");
                case "/api/auth/mobile/finish" -> {
                    exchange.getResponseHeaders().set("Location", "/");
                    exchange.getResponseHeaders().add("Set-Cookie", "JSESSIONID=signed-in; Path=/; Secure; HttpOnly");
                    exchange.sendResponseHeaders(302, -1);
                    exchange.close();
                }
                case "/api/auth/me" -> send(exchange, 200, "{\"user\":{\"id\":5,\"name\":\"Bruno\"}}");
                case "/api/decks" -> send(exchange, 200, "public".equals(query == null ? "" : query.replace("scope=", ""))
                        ? "{\"decks\":[" + summary(10, "Account Deck", "Bruno") + "," + summary(20, "Alice's Elves", "Alice") + "]}"
                        : "{\"decks\":[" + summary(10, "Account Deck", "Bruno") + "]}");
                case "/api/decks/10" -> send(exchange, 200, detail(10, "Account Deck", "Shock"));
                case "/api/decks/20" -> send(exchange, 200, detail(20, "Alice's Elves", "Llanowar Elves"));
                case "/api/drafts" -> send(exchange, 200, "{\"drafts\":[{\"code\":\"serverpod234\"}]}");
                case "/api/mobile/catalog" -> send(exchange, 200, "{\"cards\":[],\"next_after\":null,\"latest_id\":0}");
                default -> send(exchange, 404, "{\"message\":\"Not found\"}");
            }
        });
        server.start();
        return server;
    }

    private static String summary(long id, String name, String owner) {
        return "{\"deck\":{\"id\":" + id + ",\"name\":\"" + name + "\",\"format\":\"casual\",\"updated_at\":\"2026-12-01T10:00:00Z\"},"
                + "\"owner_name\":\"" + owner + "\"}";
    }

    private static String detail(long id, String name, String card) {
        return "{\"deck\":{\"id\":" + id + ",\"name\":\"" + name + "\",\"format\":\"casual\",\"description\":\"\","
                + "\"commander_name\":null,\"color_identity\":\"\"},\"cards\":[{\"quantity\":60,\"zone\":\"mainboard\","
                + "\"card\":{\"scryfall_id\":\"x-" + id + "\",\"name\":\"" + card + "\"}}]}";
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    // The phone's server, as the web view calls it.

    private JsonElement call(String base, String path, int expected) throws Exception {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(base + path.substring(1))).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), path + ": " + response.body());
        return JsonParser.parseString(response.body());
    }

    private JsonObject post(String base, String path, String body) throws Exception {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(base + path.substring(1)))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertTrue(response.statusCode() < 300, path + ": " + response.statusCode() + " " + response.body());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static List<String> names(JsonElement decks) {
        var out = new ArrayList<String>();
        for (JsonElement deck : decks.getAsJsonObject().getAsJsonArray("decks")) {
            out.add(deck.getAsJsonObject().getAsJsonObject("deck").get("name").getAsString());
        }
        return out;
    }
}
