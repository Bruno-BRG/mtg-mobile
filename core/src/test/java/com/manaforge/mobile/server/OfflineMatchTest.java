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
import java.util.HashSet;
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

            // A few real turns' worth of answers, then remember where the match stands. Short of turn 6 the bot, whose
            // deck is drawn at random, has not won yet.
            for (int i = 0; i < 20; i++) {
                JsonObject now = waitForOurPrompt(base, code);
                if (now.get("turn").getAsInt() > 5) {
                    break;
                }
                JsonObject next = now.getAsJsonObject("prompt");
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

            assertReplays(app.url(), code);
        }
    }

    @Test
    void playNowStartsAMatchWithAReadyDeckThenWithTheLastOneUsed() throws Exception {
        try (MobileApp app = start()) {
            String base = app.url();
            // A new phone has only the bundled decks: a ready one is named, and the button takes that one.
            assertEquals("Mono Red Burn", quickDeck(base));
            String code = call(base, "POST", "/api/play", "{}", 201).getAsJsonObject().getAsJsonObject("table")
                    .get("code").getAsString();
            JsonObject detail = call(base, "GET", "/api/tables/" + code, null, 200).getAsJsonObject();
            assertEquals("Mono Red Burn",
                    detail.getAsJsonArray("seats").get(0).getAsJsonObject().get("deck_name").getAsString());
            assertTrue(detail.getAsJsonArray("seats").get(1).getAsJsonObject().get("is_bot").getAsBoolean());
            assertNotNull(waitForOurPrompt(base, code).get("prompt"), "the match is already running");

            // The deck used last wins, and a deck of the player's own that cannot start a match is passed over.
            JsonArray decks = call(base, "GET", "/api/decks", null, 200).getAsJsonObject().getAsJsonArray("decks");
            long atraxa = 0;
            for (JsonElement entry : decks) {
                JsonObject deck = entry.getAsJsonObject().getAsJsonObject("deck");
                if ("Atraxa Superfriends".equals(deck.get("name").getAsString())) {
                    atraxa = deck.get("id").getAsLong();
                }
            }
            String second = call(base, "POST", "/api/play", "{\"deck_id\":" + atraxa + "}", 201).getAsJsonObject()
                    .getAsJsonObject("table").get("code").getAsString();
            assertEquals(40, call(base, "GET", "/api/tables/" + second, null, 200).getAsJsonObject()
                    .getAsJsonObject("table").get("starting_life").getAsInt());
            assertEquals("Atraxa Superfriends", quickDeck(base));

            call(base, "POST", "/api/decks", "{\"name\":\"Empty\",\"format\":\"casual\"}", 201);
            assertEquals("Atraxa Superfriends", quickDeck(base));

            // A start the engine refuses leaves no table behind.
            long empty = call(base, "GET", "/api/decks", null, 200).getAsJsonObject().getAsJsonArray("decks").get(0)
                    .getAsJsonObject().getAsJsonObject("deck").get("id").getAsLong();
            int open = call(base, "GET", "/api/tables", null, 200).getAsJsonObject().getAsJsonArray("tables").size();
            call(base, "POST", "/api/play", "{\"deck_id\":" + empty + "}", 422);
            assertEquals(open,
                    call(base, "GET", "/api/tables", null, 200).getAsJsonObject().getAsJsonArray("tables").size());
        }
    }

    private String quickDeck(String base) throws Exception {
        return call(base, "GET", "/api/play", null, 200).getAsJsonObject().getAsJsonObject("deck")
                .getAsJsonObject("deck").get("name").getAsString();
    }

    @Test
    void theTutorialStartsItsOwnMatchAndStaysOutOfTheLobby() throws Exception {
        try (MobileApp app = start()) {
            String base = app.url();
            JsonObject table = call(base, "POST", "/api/tutorial", null, 201).getAsJsonObject().getAsJsonObject("table");
            String code = table.get("code").getAsString();
            assertEquals("tutorial", table.get("format").getAsString());

            JsonObject match = waitForOurPrompt(base, code);
            JsonArray hand = match.getAsJsonArray("players").get(0).getAsJsonObject().getAsJsonArray("hand");
            assertEquals(7, hand.size());
            assertTrue(hand.toString().contains("Kalonian Tusker"), "the deal the lessons were written for");
            assertTrue(call(base, "GET", "/api/tables", null, 200).getAsJsonObject().getAsJsonArray("tables").isEmpty());

            String again = call(base, "POST", "/api/tutorial", null, 201).getAsJsonObject().getAsJsonObject("table")
                    .get("code").getAsString();
            assertFalse(again.equals(code));
            call(base, "GET", "/api/tables/" + code, null, 404);
        }
    }

    /** Cards are read from disk as they are named here, so a pack must first bring in the whole set it draws from. */
    @Test
    void packsDrawFromTheWholeSet() throws Exception {
        try (MobileApp app = start()) {
            call(app.url(), "GET", "/api/drafts/sets", null, 200);
            var names = new HashSet<String>();
            for (int pack = 0; pack < 60; pack++) {
                app.engines().catalog().openPack("DOM").forEach(card -> names.add(card.name()));
            }
            // 60 packs hold about 210 of its 269 cards; the ones named so far without that would be a handful.
            assertTrue(names.size() > 170, "only " + names.size() + " different cards");
        }
    }

    /** A whole pod with bots: the packs, the deck, the bots' decks and a match with them, kept over a restart. */
    @Test
    void draftsWithBotsBuildsADeckAndPlaysThem() throws Exception {
        String pod;
        String code;
        try (MobileApp app = start()) {
            String base = app.url();
            assertFalse(call(base, "GET", "/api/drafts/sets", null, 200).getAsJsonObject().getAsJsonArray("sets")
                    .isEmpty());
            call(base, "POST", "/api/drafts", "{\"kind\":\"draft\",\"set\":\"nope\",\"seats\":4}", 422);
            JsonObject draft = draft(call(base, "POST", "/api/drafts",
                    "{\"kind\":\"draft\",\"set\":\"DOM\",\"seats\":4}", 201));
            pod = "/api/drafts/" + draft.get("code").getAsString();
            assertEquals("waiting", draft.get("status").getAsString());
            call(base, "POST", pod + "/picks", "{\"card\":0,\"taken\":0}", 409);

            draft = draft(call(base, "POST", pod + "/start", null, 200));
            assertEquals("drafting", draft.get("status").getAsString());
            assertFalse(draft.toString().contains("\"packs\":["), "of the other seats, only counts");
            call(base, "POST", pod + "/picks", "{\"card\":99,\"taken\":0}", 422);
            call(base, "POST", pod + "/picks", "{\"card\":\"x\",\"taken\":0}", 422);
            draft = draft(call(base, "POST", pod + "/picks", "{\"card\":0,\"taken\":0}", 200));
            call(base, "POST", pod + "/picks", "{\"card\":0,\"taken\":0}", 409);
            assertEquals(1, draft.getAsJsonArray("pool").size());
        }

        try (MobileApp app = start()) {
            String base = app.url();
            JsonObject draft = draft(call(base, "GET", pod, null, 200));
            assertEquals(1, draft.getAsJsonArray("pool").size(), "the pod is where it was before the app closed");
            while ("drafting".equals(draft.get("status").getAsString())) {
                int taken = draft.getAsJsonArray("pool").size();
                draft = draft(call(base, "POST", pod + "/picks", "{\"card\":0,\"taken\":" + taken + "}", 200));
                assertEquals(taken + 1, draft.getAsJsonArray("pool").size());
            }
            assertEquals("building", draft.get("status").getAsString());

            call(base, "POST", pod + "/tables", "{\"seats\":[1]}", 409);
            call(base, "PUT", pod + "/deck", "{\"main\":[0,1],\"lands\":{\"Island\":10}}", 422);
            JsonObject build = call(base, "GET", pod + "/build", null, 200).getAsJsonObject().getAsJsonObject("build");
            draft = draft(call(base, "PUT", pod + "/deck", build.toString(), 200));
            long deck = draft.getAsJsonObject("deck").get("id").getAsLong();
            build.addProperty("name", "Mine");
            draft = draft(call(base, "PUT", pod + "/deck", build.toString(), 200));
            assertEquals(deck, draft.getAsJsonObject("deck").get("id").getAsLong(), "one deck for the pod");
            assertEquals("Mine", draft.getAsJsonObject("deck").get("name").getAsString());

            JsonObject saved = call(base, "GET", "/api/decks/" + deck, null, 200).getAsJsonObject();
            assertEquals("limited", saved.getAsJsonObject("deck").get("format").getAsString());
            int decks = app.store().decks().size();

            call(base, "POST", pod + "/tables", "{\"seats\":[0]}", 422);
            code = call(base, "POST", pod + "/tables", "{\"seats\":[1,3],\"level\":\"easy\"}", 201)
                    .getAsJsonObject().get("code").getAsString();
            assertEquals(decks, app.store().decks().size(), "the bots' decks are not listed as the player's");
            JsonArray seats = call(base, "GET", "/api/tables/" + code, null, 200).getAsJsonObject().getAsJsonArray("seats");
            assertEquals(3, seats.size());
            assertEquals(draft.getAsJsonArray("players").get(3).getAsJsonObject().get("name"),
                    seats.get(2).getAsJsonObject().get("owner_name"));
            call(base, "POST", "/api/tables/" + code + "/start", "{}", 201);
            waitForOurPrompt(base, code);
            assertEquals(1, draft(call(base, "GET", pod, null, 200)).getAsJsonArray("tables").size());

            call(base, "POST", pod + "/leave", null, 204);
            call(base, "GET", pod, null, 404);
            call(base, "GET", "/api/decks/" + deck, null, 200);
            waitForOurPrompt(base, code);
        }
    }

    private static JsonObject draft(JsonElement answer) {
        return answer.getAsJsonObject().getAsJsonObject("draft");
    }

    /** Over, the match is in the phone's own history, with its log and every step to watch on the table. */
    private void assertReplays(String base, String code) throws Exception {
        String id = waitForOurPrompt(base, code).get("match_id").getAsString();
        call(base, "GET", "/api/matches/" + id + "/replay/steps", null, 409);
        call(base, "GET", "/api/matches/" + id + "/progress", null, 409);
        call(base, "POST", "/api/tables/" + code + "/match/concede", "{}", 200);

        JsonObject listed = call(base, "GET", "/api/matches", null, 200).getAsJsonObject().getAsJsonArray("matches")
                .get(0).getAsJsonObject();
        assertEquals(id, listed.get("match_id").getAsString());
        assertEquals("lost", listed.get("result").getAsString());

        // A defeat gives experience too, and it counts for the phone, not for the account.
        JsonObject progress = call(base, "GET", "/api/matches/" + id + "/progress", null, 200).getAsJsonObject();
        assertEquals(50, progress.get("gained").getAsInt());
        assertFalse(progress.get("leveled_up").getAsBoolean());
        assertEquals("device", progress.getAsJsonObject("progress").get("scope").getAsString());
        assertEquals(progress.getAsJsonObject("progress"), call(base, "GET", "/api/progress", null, 200));

        assertFalse(call(base, "GET", "/api/matches/" + id, null, 200).getAsJsonObject().getAsJsonArray("log").isEmpty());
        call(base, "GET", "/api/matches/" + id + "/export?format=json", null, 200);
        call(base, "GET", "/api/matches/" + id + "/export?format=pdf", null, 422);
        JsonObject info = call(base, "GET", "/api/matches/" + id + "/replay", null, 200).getAsJsonObject();
        assertEquals(2, info.getAsJsonObject("match").getAsJsonArray("seats").size());
        assertFalse(info.has("share_token"), "a match on the phone has no link to share");

        JsonObject replay = replaySteps(base, id);
        JsonArray nodes = replay.getAsJsonArray("nodes");
        JsonArray steps = replay.getAsJsonArray("steps");
        assertTrue(steps.size() > 5, "the steps of a few turns");
        boolean sawOurHand = false;
        for (JsonElement step : steps) {
            JsonObject view = nodes.get(step.getAsInt()).getAsJsonObject();
            assertEquals(0, view.get("seat").getAsInt());
            JsonArray players = child(nodes, view, "players").getAsJsonArray();
            JsonObject us = nodes.get(players.get(0).getAsJsonArray().get(0).getAsInt()).getAsJsonObject();
            JsonObject bot = nodes.get(players.get(1).getAsJsonArray().get(0).getAsInt()).getAsJsonObject();
            sawOurHand |= !child(nodes, us, "hand").getAsJsonArray().isEmpty();
            assertTrue(child(nodes, bot, "hand").getAsJsonArray().isEmpty(), "the bot's hand is only a count");
        }
        assertTrue(sawOurHand);
    }

    private JsonObject replaySteps(String base, String id) throws Exception {
        for (int i = 0; i < 600; i++) {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                    URI.create(base + "api/matches/" + id + "/replay/steps")).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                return JsonParser.parseString(response.body()).getAsJsonObject();
            }
            assertEquals(202, response.statusCode(), response.body());
            Thread.sleep(100);
        }
        throw new AssertionError("The replay was not ready within a minute");
    }

    private static JsonElement child(JsonArray nodes, JsonObject node, String key) {
        return nodes.get(node.getAsJsonArray(key).get(0).getAsInt());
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
