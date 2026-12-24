package com.manaforge.mobile.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.manaforge.engine.api.EngineCatalog;
import com.manaforge.engine.api.EngineTypes.MatchRecord;
import com.manaforge.engine.api.EngineTypes.MatchSpec;
import com.manaforge.engine.api.EngineTypes.MatchView;
import com.manaforge.engine.api.EngineTypes.OptionView;
import com.manaforge.engine.api.MatchEngine;
import com.manaforge.mobile.images.ImageCache;
import com.manaforge.mobile.store.AppStore;
import com.manaforge.mobile.store.Catalog;
import com.manaforge.mobile.store.Db;
import com.manaforge.mobile.store.JdbcDriver;
import com.manaforge.mobile.store.MemoryJournal;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The offline API's answers where they must match the server's contract exactly. */
class OfflineContractTest {

    private static final String SCHEMA = "CREATE TABLE cards (id integer primary key autoincrement not null, "
            + "scryfall_id varchar not null, name varchar not null, mana_cost varchar not null default '', "
            + "cmc double not null default 0, type_line varchar not null default '', "
            + "oracle_text text not null default '', flavor_text text null, colors varchar not null default '', "
            + "color_identity varchar not null default '', power varchar null, toughness varchar null, "
            + "loyalty varchar null, rarity varchar not null default 'common', set_code varchar not null default '', "
            + "set_name varchar not null default '', collector_number varchar not null default '', "
            + "artist varchar not null default '', keywords varchar not null default '', created_at datetime null, "
            + "updated_at datetime null, image_art_crop varchar not null default '', "
            + "image_normal varchar not null default '');\n"
            + "CREATE UNIQUE INDEX cards_scryfall_id_unique ON cards (scryfall_id);\n"
            + "INSERT INTO cards (scryfall_id, name, type_line, set_code, collector_number) "
            + "VALUES ('shock-1', 'Shock', 'Instant', 'm21', '159');\n"
            + "INSERT INTO cards (scryfall_id, name, type_line, set_code, collector_number) "
            + "VALUES ('shock-2', 'Shock', 'Instant', '2xm', '130');\n"
            + "INSERT INTO cards (scryfall_id, name, type_line, set_code, collector_number) "
            + "VALUES ('fire-ice-1', 'Fire // Ice', 'Instant // Instant', 'apc', '128');\n";

    @TempDir
    Path dir;

    private Db appDb;
    private Db catalogDb;
    private AppStore store;
    private Catalog catalog;
    private ImageCache images;
    private MemoryJournal journal;
    private OfflineApi api;
    private FakeEngine engine;

    @BeforeEach
    void setUp() {
        appDb = new Db(new JdbcDriver(dir.resolve("app.db").toFile()));
        catalogDb = new Db(new JdbcDriver(dir.resolve("catalog.db").toFile()));
        catalogDb.script(SCHEMA);
        store = new AppStore(appDb);
        catalog = new Catalog(catalogDb);
        images = new ImageCache(new File(dir.toFile(), "images"), catalog);
        journal = new MemoryJournal();
        engine = new FakeEngine();
        OfflineApi.Engines engines = new OfflineApi.Engines() {
            @Override
            public boolean ready() {
                return true;
            }

            @Override
            public MatchEngine engine() {
                return engine;
            }

            @Override
            public EngineCatalog catalog() {
                return null;
            }

            @Override
            public String forgeRevision() {
                return "test";
            }
        };
        api = new OfflineApi(store, catalog, images, engines, journal);
    }

    @AfterEach
    void tearDown() {
        appDb.close();
        catalogDb.close();
    }

    /** The web UI shows its presentation for people without an account when there is no user; offline there always is. */
    @Test
    void aPhoneThatNeverSignedInStillHasItsOwnProfileOffline() throws Exception {
        JsonObject user = json(api.handle(request("GET", "/api/auth/me", Map.of())).orElseThrow())
                .getAsJsonObject("user");
        assertEquals("Player", user.get("name").getAsString());

        for (String path : List.of("/api/tables", "/api/decks", "/api/drafts")) {
            assertEquals(200, api.handle(request("GET", path, Map.of())).orElseThrow().status(), path);
        }
        api.handle(request("POST", "/api/auth/logout", Map.of()));
        assertFalse(json(api.handle(request("GET", "/api/auth/me", Map.of())).orElseThrow()).get("user").isJsonNull(),
                "signing out offline keeps the phone's profile");
    }

    @Test
    void printingsAnswerTheServerShapeWithData() throws Exception {
        Reply reply = api.handle(request("GET", "/api/cards/shock-1/printings", Map.of())).orElseThrow();

        assertEquals(200, reply.status());
        JsonObject body = JsonParser.parseString(new String(reply.body(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertTrue(body.has("data"), "docs/API.md answers { data: Card[] }");
        assertFalse(body.has("printings"), "the old shape made the card inspector crash");
        JsonArray data = body.getAsJsonArray("data");
        assertEquals(2, data.size(), "every printing of the card, as the server answers");
        assertEquals("Shock", data.get(0).getAsJsonObject().get("name").getAsString());
    }

    @Test
    void printingsOfAnUnknownCardAre404() {
        ApiException failure = assertThrows(ApiException.class,
                () -> api.handle(request("GET", "/api/cards/nope/printings", Map.of())));
        assertEquals(404, failure.status);
    }

    @Test
    void anImageResolvesByNameIgnoringCaseOrByItsFrontFace() throws Exception {
        byte[] normal = "normal-image".getBytes(StandardCharsets.UTF_8);
        writeImage("shock-1", "normal", normal);
        byte[] front = "fire-image".getBytes(StandardCharsets.UTF_8);
        writeImage("fire-ice-1", "normal", front);

        Reply byName = api.handle(request("GET", "/api/cards/image",
                Map.of("name", "shock", "size", "normal"))).orElseThrow();
        assertEquals(200, byName.status());
        assertEquals("image/jpeg", byName.contentType());
        assertArrayEquals(normal, byName.body());

        Reply byFront = api.handle(request("GET", "/api/cards/image",
                Map.of("name", "Fire", "size", "normal"))).orElseThrow();
        assertArrayEquals(front, byFront.body(), "a split card answers for its front face");

        ApiException unknown = assertThrows(ApiException.class,
                () -> api.handle(request("GET", "/api/cards/image", Map.of("name", "Nothing"))));
        assertEquals(404, unknown.status);
    }

    @Test
    void cardsAreFoundAndReadInPortuguese() throws Exception {
        catalog.saveTranslations("pt", List.of(
                new Catalog.Translation("Shock", "Choque Elétrico", "Mágica Instantânea", "Causa 2 pontos de dano."),
                new Catalog.Translation("Opt", "Optar", "Mágica Instantânea", null)));

        Reply names = api.handle(request("GET", "/api/cards/translations/names", Map.of("lang", "pt"))).orElseThrow();
        assertEquals("[\"Choque Elétrico\",\"Mágica Instantânea\"]",
                json(names).getAsJsonObject("names").get("Shock").toString());

        Reply texts = api.handle(new Request("GET", "/api/cards/translations",
                Map.of("lang", List.of("pt"), "name", List.of("shock", "Opt", "Fire")), "", Map.of())).orElseThrow();
        JsonArray data = json(texts).getAsJsonArray("data");
        assertEquals(2, data.size(), "every name asked for that was printed in the language");
        assertTrue(data.toString().contains("\"printed_name\":\"Choque Elétrico\""));

        Reply found = api.handle(request("GET", "/api/cards/search", Map.of("q", "eletrico", "lang", "pt")))
                .orElseThrow();
        assertEquals(1, json(found).getAsJsonObject("meta").get("total").getAsInt());
        assertEquals("Shock", json(found).getAsJsonArray("data").get(0).getAsJsonObject().get("name").getAsString());
        Reply english = api.handle(request("GET", "/api/cards/search", Map.of("q", "eletrico"))).orElseThrow();
        assertEquals(0, json(english).getAsJsonArray("data").size());

        ApiException unknown = assertThrows(ApiException.class,
                () -> api.handle(request("GET", "/api/cards/translations/names", Map.of("lang", "xx"))));
        assertEquals(422, unknown.status);
    }

    @Test
    void aCardShowsItsPortuguesePrintingOrElseTheEnglishOne() throws Exception {
        catalog.saveTranslatedPrintings("pt", Map.of("shock-1", "choque-1"));
        writeImage("choque-1", "normal", "choque".getBytes(StandardCharsets.UTF_8));
        writeImage("shock-1", "normal", "shock".getBytes(StandardCharsets.UTF_8));
        writeImage("fire-ice-1", "normal", "fire".getBytes(StandardCharsets.UTF_8));

        assertEquals("choque", image("shock-1", Map.of("size", "normal", "lang", "pt")));
        assertEquals("pt", store.setting(OfflineApi.CARD_LANGUAGE).orElseThrow(), "the image downloads follow it");
        assertEquals("fire", image("fire-ice-1", Map.of("size", "normal", "lang", "pt")), "never printed in it");
        assertEquals("shock", image("shock-1", Map.of("size", "normal")));

        Reply large = api.handle(request("GET", "/api/cards/shock-1/image", Map.of("size", "large", "lang", "pt")))
                .orElseThrow();
        assertEquals(302, large.status());
        assertEquals("https://cards.scryfall.io/large/front/c/h/choque-1.jpg", large.headers().get("Location"));
    }

    private String image(String id, Map<String, String> query) throws Exception {
        Reply reply = api.handle(request("GET", "/api/cards/" + id + "/image", query)).orElseThrow();
        return new String(reply.body(), StandardCharsets.UTF_8);
    }

    private static JsonObject json(Reply reply) {
        return JsonParser.parseString(new String(reply.body(), StandardCharsets.UTF_8)).getAsJsonObject();
    }

    @Test
    void aConcedeThatEndsTheMatchAnswers200() throws Exception {
        AppStore.Table table = store.createTable("Test", "casual", 2, 20, null, "Me");
        journal.create(new MatchRecord("m_1", table.code(), 1L, List.of(), "running", Instant.now(), "test", null));

        Reply reply = api.handle(request("POST", "/api/tables/" + table.code() + "/match/concede", Map.of()))
                .orElseThrow();

        assertEquals(200, reply.status(), "the API answers 200 { match } when the concession ends the match");
        JsonObject body = JsonParser.parseString(new String(reply.body(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("finished", body.getAsJsonObject("match").get("status").getAsString());
        assertFalse(journal.findOpenByTable(table.code()).isPresent(), "the finished match is no longer open");
    }

    @Test
    void theLevelCountsEveryMatchFinishedOnThePhone() throws Exception {
        for (int i = 0; i < 60; i++) {
            match("lost" + i, "finished", 1);
        }
        match("won", "finished", 0);
        match("drawn", "finished", null);
        match("open", "running", null);
        match("broken", "error", null);

        JsonObject progress = json(api.handle(request("GET", "/api/progress", Map.of())).orElseThrow());

        assertEquals(60 * 50 + 120 + 70, progress.get("xp").getAsInt());
        assertEquals(7, progress.get("level").getAsInt());
        assertEquals(190, progress.get("xp_in_level").getAsInt());
        assertEquals(500, progress.get("xp_for_next").getAsInt());
        assertEquals(60, progress.get("lost").getAsInt());
        assertEquals(1, progress.get("won").getAsInt());
        assertEquals(1, progress.get("drawn").getAsInt());
    }

    private void match(String id, String status, Integer winner) {
        store.db().update("INSERT INTO matches (match_id, table_code, seed, seats_json, status, forge_revision, "
                + "winner_seat, created_at, updated_at) VALUES (?, 'T', 1, '[]', ?, 'test', ?, ?, ?)", id, status,
                winner, Instant.now().toString(), Instant.now().toString());
    }

    @Test
    void copyingADeckCreatesAPrivateLocalCopyWithItsCards() throws Exception {
        store.saveCommunityDeck(new AppStore.RemoteDeck(77, "Borg", "commander", "Shared", "Borg Queen", "U",
                "2026-12-10T00:00:00Z", List.of(
                        new AppStore.RemoteLine("shock-1", "Shock", 2, "mainboard"),
                        new AppStore.RemoteLine("fire-ice-1", "Fire // Ice", 1, "sideboard"))), "Alice");
        long sourceId = store.communityDecks().get(0).id();

        Reply reply = api.handle(request("POST", "/api/decks/" + sourceId + "/copy", Map.of())).orElseThrow();

        assertEquals(201, reply.status());
        JsonObject deck = JsonParser.parseString(new String(reply.body(), StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonObject("deck");
        long copyId = deck.get("id").getAsLong();
        assertEquals("Borg (copy)", deck.get("name").getAsString());
        assertFalse(deck.get("is_public").getAsBoolean());
        assertEquals("Shared", deck.get("description").getAsString());
        assertTrue(store.decks().stream().anyMatch(item -> item.id() == copyId), "the copy is in the player's decks");
        assertTrue(store.communityDecks().stream().anyMatch(item -> item.id() == sourceId),
                "the source stays in the community");
        assertEquals(2, store.deckCards(copyId).size());
        assertTrue(store.deckCards(copyId).stream()
                .anyMatch(line -> line.cardName().equals("Shock") && line.quantity() == 2));
        assertEquals(2, store.deckCards(sourceId).size(), "the source deck is unchanged");

        ApiException missing = assertThrows(ApiException.class,
                () -> api.handle(request("POST", "/api/decks/999999/copy", Map.of())));
        assertEquals(404, missing.status);
    }

    private void writeImage(String scryfallId, String size, byte[] bytes) throws Exception {
        File file = images.file(scryfallId, size);
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), bytes);
    }

    private static Request request(String method, String path, Map<String, String> query) {
        var values = new java.util.HashMap<String, List<String>>();
        query.forEach((name, value) -> values.put(name, List.of(value)));
        return new Request(method, path, values, "", Map.of());
    }

    /** Enough of the engine for the concede route: it answers a finished view, as a two-seat concession does. */
    private static final class FakeEngine implements MatchEngine {
        @Override
        public MatchView start(MatchSpec spec) {
            throw new UnsupportedOperationException();
        }

        @Override
        public MatchView view(String matchId, int seat) {
            return finished(matchId);
        }

        @Override
        public MatchView submit(String matchId, int seat, long revision, long promptId, int optionId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public MatchView submitStep(String matchId, int seat, long revision, long promptId, int optionId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<OptionView> searchOptions(String matchId, int seat, long promptId, String query, int limit) {
            return List.of();
        }

        @Override
        public MatchView concede(String matchId, int seat) {
            return finished(matchId);
        }

        @Override
        public List<com.manaforge.engine.api.EngineTypes.LogLine> transcript(String matchId, int seat) {
            return List.of();
        }

        @Override
        public void replay(String matchId, com.manaforge.engine.api.ReplayListener listener) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<MatchView> awaitChange(String matchId, int seat, long sinceFrame, Duration timeout) {
            return Optional.empty();
        }

        @Override
        public void release(String matchId) {
        }

        private static MatchView finished(String matchId) {
            return new MatchView(matchId, 0, 2, 1, "main", 0, true, 1, "finished", List.of(), List.of(), null,
                    "test", null, List.of(), List.of(), null, null, List.of(), List.of(), 3);
        }
    }
}
