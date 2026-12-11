package com.manaforge.mobile.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.manaforge.mobile.DesktopMain;
import com.manaforge.mobile.MobileApp;

import java.io.File;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A match against the bot on the phone's own server, through HTTP as the web app plays it: the boundary checks,
 * hidden hands, and the journal bringing the match back after the app restarts.
 */
class OfflineMatchTest {

    private static final File FORGE = new File(System.getProperty("manaforge.forge.dir"));
    private static final File CATALOG = new File(System.getProperty("manaforge.catalog"));

    private final HttpClient http = HttpClient.newHttpClient();

    @TempDir
    Path data;

    @Test
    void playsChecksAndRecoversAMatch() throws Exception {
        String code;
        long revision;
        long promptId;
        try (MobileApp app = start()) {
            String base = app.url();
            long deckId = casualDeck(base);
            code = call(base, "POST", "/api/tables", "{\"name\":\"Test\",\"format\":\"casual\",\"max_players\":2}", 201)
                    .getAsJsonObject().getAsJsonObject("table").get("code").getAsString();
            call(base, "PUT", "/api/tables/" + code + "/seats/0/deck", "{\"deck_id\":" + deckId + "}", 200);
            call(base, "POST", "/api/tables/" + code + "/seats/1/bot", "{\"level\":\"medium\"}", 200);
            call(base, "POST", "/api/tables/" + code + "/start", "{}", 201);

            JsonObject match = waitForOurPrompt(base, code);
            // Play or draw comes before the hands are dealt, when the person wins the roll.
            while ("play_or_draw".equals(match.getAsJsonObject("prompt").get("kind").getAsString())) {
                JsonObject opening = match.getAsJsonObject("prompt");
                call(base, "POST", "/api/tables/" + code + "/match/choices", choice(opening.get("revision").getAsLong(),
                        opening.get("prompt_id").getAsLong(), pick(opening)), 200);
                match = waitForOurPrompt(base, code);
            }
            assertStreamsUncompressed(base, code);
            JsonObject prompt = match.getAsJsonObject("prompt");
            long rev = prompt.get("revision").getAsLong();
            long id = prompt.get("prompt_id").getAsLong();

            // The person sees their hand; the bot's hand is only a count.
            JsonArray players = match.getAsJsonArray("players");
            assertFalse(players.get(0).getAsJsonObject().getAsJsonArray("hand").isEmpty());
            assertTrue(players.get(1).getAsJsonObject().getAsJsonArray("hand").isEmpty());

            String choices = "/api/tables/" + code + "/match/choices";
            call(base, "POST", choices, choice(rev - 1, id, 0), 409);
            call(base, "POST", choices, choice(rev, id + 1, 0), 409);
            call(base, "POST", choices, choice(rev, id, 999), 422);
            call(base, "POST", choices, "{\"revision\":" + rev + "}", 422);

            // A few real turns' worth of answers, then remember where the match stands.
            for (int i = 0; i < 20; i++) {
                JsonObject next = waitForOurPrompt(base, code).getAsJsonObject("prompt");
                call(base, "POST", choices, choice(next.get("revision").getAsLong(),
                        next.get("prompt_id").getAsLong(), pick(next)), 200);
            }
            JsonObject before = waitForOurPrompt(base, code).getAsJsonObject("prompt");
            revision = before.get("revision").getAsLong();
            promptId = before.get("prompt_id").getAsLong();
        }

        // A new process on the same data: the journal replays the match to the same decision.
        try (MobileApp app = start()) {
            JsonObject after = waitForOurPrompt(app.url(), code).getAsJsonObject("prompt");
            assertEquals(revision, after.get("revision").getAsLong());
            assertEquals(promptId, after.get("prompt_id").getAsLong());
        }
    }

    /**
     * The match stream reaches a web view that accepts gzip at once and as plain text: a gzipped event stream holds
     * its events back, and the table stops following the match.
     */
    private static void assertStreamsUncompressed(String base, String code) throws Exception {
        URI uri = URI.create(base);
        try (Socket socket = new Socket(uri.getHost(), uri.getPort())) {
            socket.setSoTimeout(5_000);
            socket.getOutputStream().write(("GET /api/tables/" + code + "/match/stream HTTP/1.1\r\nHost: "
                    + uri.getAuthority() + "\r\nAccept: text/event-stream\r\nAccept-Encoding: gzip, deflate\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            InputStream in = socket.getInputStream();
            StringBuilder seen = new StringBuilder();
            byte[] buffer = new byte[4096];
            while (!seen.toString().contains("event: match")) {
                int read = in.read(buffer);
                assertTrue(read > 0, "The match stream closed before its first event");
                seen.append(new String(buffer, 0, read, StandardCharsets.ISO_8859_1));
            }
            String head = seen.substring(0, seen.indexOf("\r\n\r\n")).toLowerCase(Locale.ROOT);
            assertTrue(head.contains("content-type: text/event-stream"), head);
            assertFalse(head.contains("content-encoding"), head);
        }
    }

    private MobileApp start() throws Exception {
        MobileApp app = new MobileApp(DesktopMain.platform(data.toFile(), FORGE, CATALOG, data.toFile()), "test");
        // The phone's own server, whatever the network: the default server may well be reachable from here.
        app.setPreferredMode("offline");
        assertTrue(app.engines().awaitLoaded(Duration.ofMinutes(3)), "Forge did not load");
        return app;
    }

    private long casualDeck(String base) throws Exception {
        for (JsonElement deck : call(base, "GET", "/api/decks", null, 200).getAsJsonObject().getAsJsonArray("decks")) {
            JsonObject summary = deck.getAsJsonObject().getAsJsonObject("deck");
            if ("casual".equals(summary.get("format").getAsString())) {
                return summary.get("id").getAsLong();
            }
        }
        throw new AssertionError("No casual starter deck");
    }

    /** Polls until the person owes a decision; the bot plays in between. */
    private JsonObject waitForOurPrompt(String base, String code) throws Exception {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            JsonElement match = call(base, "GET", "/api/tables/" + code + "/match", null, 200)
                    .getAsJsonObject().get("match");
            assertNotNull(match);
            assertFalse(match.isJsonNull(), "The match ended early");
            JsonElement prompt = match.getAsJsonObject().get("prompt");
            if (prompt != null && prompt.isJsonObject() && prompt.getAsJsonObject().get("seat").getAsInt() == 0) {
                return match.getAsJsonObject();
            }
            Thread.sleep(50);
        }
        throw new AssertionError("No decision for the person within a minute");
    }

    /** Keeps the opening hand, then passes or takes the first option: enough to move the game on. */
    private static int pick(JsonObject prompt) {
        for (JsonElement option : prompt.getAsJsonArray("options")) {
            String kind = option.getAsJsonObject().get("kind").getAsString();
            if (kind.equals("keep") || kind.equals("pass")) {
                return option.getAsJsonObject().get("id").getAsInt();
            }
        }
        return prompt.getAsJsonArray("options").get(0).getAsJsonObject().get("id").getAsInt();
    }

    private static String choice(long revision, long promptId, int optionId) {
        return "{\"revision\":" + revision + ",\"prompt_id\":" + promptId + ",\"option_id\":" + optionId + "}";
    }

    private JsonElement call(String base, String method, String path, String body, int expected) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path.substring(1)))
                .header("Content-Type", "application/json").header("Accept", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), method + " " + path + ": " + response.body());
        return response.body().isEmpty() ? null : JsonParser.parseString(response.body());
    }
}
