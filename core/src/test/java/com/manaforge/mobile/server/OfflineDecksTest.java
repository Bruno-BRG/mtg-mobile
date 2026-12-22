package com.manaforge.mobile.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.manaforge.engine.api.EngineCatalog;
import com.manaforge.engine.api.EngineTypes.BoosterSet;
import com.manaforge.engine.api.EngineTypes.DeckLines;
import com.manaforge.engine.api.EngineTypes.DeckSpec;
import com.manaforge.engine.api.EngineTypes.FormatReport;
import com.manaforge.engine.api.EngineTypes.LogLine;
import com.manaforge.engine.api.EngineTypes.MatchSpec;
import com.manaforge.engine.api.EngineTypes.MatchView;
import com.manaforge.engine.api.EngineTypes.OptionView;
import com.manaforge.engine.api.EngineTypes.PackCard;
import com.manaforge.engine.api.EngineTypes.ScriptedCard;
import com.manaforge.engine.api.MatchEngine;
import com.manaforge.mobile.images.ImageCache;
import com.manaforge.mobile.store.AppStore;
import com.manaforge.mobile.store.Catalog;
import com.manaforge.mobile.store.Db;
import com.manaforge.mobile.store.JdbcDriver;
import com.manaforge.mobile.store.MemoryJournal;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The deck, profile, power and Wizard routes answered by the phone offline. */
class OfflineDecksTest {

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
            + "CREATE UNIQUE INDEX cards_scryfall_id_unique ON cards (scryfall_id);\n";

    @TempDir
    Path dir;

    private Db appDb;
    private Db catalogDb;
    private AppStore store;
    private Catalog catalog;
    private OfflineApi api;
    private FakeEngineCatalog engineCatalog;

    @BeforeEach
    void setUp() {
        appDb = new Db(new JdbcDriver(dir.resolve("app.db").toFile()));
        catalogDb = new Db(new JdbcDriver(dir.resolve("catalog.db").toFile()));
        catalogDb.script(SCHEMA);
        insertCards();
        store = new AppStore(appDb);
        catalog = new Catalog(catalogDb);
        ImageCache images = new ImageCache(new File(dir.toFile(), "images"), catalog);
        MemoryJournal journal = new MemoryJournal();
        engineCatalog = new FakeEngineCatalog();
        OfflineApi.Engines engines = new OfflineApi.Engines() {
            @Override
            public boolean ready() {
                return true;
            }

            @Override
            public MatchEngine engine() {
                return new FakeEngine();
            }

            @Override
            public EngineCatalog catalog() {
                return engineCatalog;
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

    private void insertCards() {
        card("Atraxa, Praetors' Voice", "Legendary Creature — Phyrexian Angel Horror",
                "Flying, vigilance, deathtouch, lifelink\nAt the beginning of your end step, proliferate.",
                "{3}{G}{W}{U}{B}", 4, "B,G,U,W", "mythic", "2xm", "1");
        card("Sol Ring", "Artifact", "{T}: Add {C}{C}.", "{1}", 1, "", "uncommon", "ltd", "2");
        card("Llanowar Elves", "Creature — Elf Druid", "{T}: Add {G}.", "{G}", 1, "G", "common", "m10", "3");
        card("Phyrexian Arena", "Enchantment",
                "At the beginning of your upkeep, you draw a card and you lose 1 life.", "{1}{B}{B}", 3, "B",
                "rare", "8ed", "4");
        card("Rhystic Study", "Enchantment",
                "Whenever an opponent casts a spell, you may draw a card unless that player pays {1}.", "{2}{U}", 3,
                "U", "rare", "wot", "5");
        card("Swords to Plowshares", "Instant",
                "Exile target creature. Its controller gains life equal to its power.", "{W}", 1, "W", "uncommon",
                "ima", "6");
        card("Wrath of God", "Sorcery", "Destroy all creatures. They can't be regenerated.", "{2}{W}{W}", 4, "W",
                "rare", "10e", "7");
        card("Cyclonic Rift", "Instant",
                "Return target nonland permanent you don't control to its owner's hand. Overload {6}{U}.", "{1}{U}",
                2, "U", "rare", "rtr", "8");
        card("Arcane Signet", "Artifact", "{T}: Add one mana of any color in your commander's color identity.",
                "{2}", 2, "", "common", "eld", "9");
        card("Harmonize", "Sorcery", "Draw three cards.", "{2}{G}{G}", 4, "G", "uncommon", "m10", "10");
        card("Cultivate", "Sorcery",
                "Search your library for up to two basic land cards, reveal those cards, and put one onto the battlefield tapped and the other into your hand.",
                "{2}{G}", 3, "G", "common", "m11", "11");
        card("Beast Within", "Instant", "Destroy target permanent. Its controller creates a 3/3 green Beast creature token.",
                "{2}{G}", 3, "G", "uncommon", "nph", "12");
        card("Day of Judgment", "Sorcery", "Destroy all creatures.", "{2}{W}{W}", 4, "W", "rare", "m11", "13");
        card("Plains", "Basic Land — Plains", "{T}: Add {W}.", "", 0, "", "common", "lea", "14");
        card("Island", "Basic Land — Island", "{T}: Add {U}.", "", 0, "", "common", "lea", "15");
        card("Swamp", "Basic Land — Swamp", "{T}: Add {B}.", "", 0, "", "common", "lea", "16");
        card("Forest", "Basic Land — Forest", "{T}: Add {G}.", "", 0, "", "common", "lea", "17");
        card("Mountain", "Basic Land — Mountain", "{T}: Add {R}.", "", 0, "", "common", "lea", "18");
        card("Lightning Bolt", "Instant", "Lightning Bolt deals 3 damage to any target.", "{R}", 1, "R", "common",
                "lea", "19");
        card("Goblin Guide", "Creature — Goblin Scout",
                "Haste\nWhenever Goblin Guide attacks, defending player reveals the top card of their library.",
                "{R}", 1, "R", "rare", "zen", "20");
        card("Monastery Swiftspear", "Creature — Human Monk", "Haste\nProwess", "{R}", 1, "R", "uncommon", "ktk",
                "21");
        card("Shock", "Instant", "Shock deals 2 damage to any target.", "{R}", 1, "R", "common", "m19", "22");
        card("Counterspell", "Instant", "Counter target spell.", "{U}{U}", 2, "U", "common", "lea", "23");
        card("Divination", "Sorcery", "Draw two cards.", "{2}{U}", 3, "U", "common", "m19", "24");
        card("Thassa's Oracle", "Creature — Merfolk Wizard",
                "When Thassa's Oracle enters the battlefield, look at the top X cards of your library, where X is your devotion to blue.",
                "{U}{U}", 2, "U", "rare", "thb", "25");
        card("Demonic Consultation", "Instant",
                "Name a card. Exile the top six cards of your library. Exile cards from the top of your library until you exile a card with that name.",
                "{B}", 1, "B", "uncommon", "ice", "26");
        card("Banned Card", "Instant", "Draw a card.", "{R}", 1, "R", "common", "tst", "27");
        card("Raging Goblin", "Creature — Goblin Berserker", "Haste", "{R}", 1, "R", "common", "exo", "28");
        card("Goblin Piker", "Creature — Goblin Warrior", "", "{1}{R}", 2, "R", "common", "m10", "29");
        card("Gray Ogre", "Creature — Ogre", "", "{2}{R}", 3, "R", "common", "lea", "30");
        card("Rampant Growth", "Sorcery",
                "Search your library for a basic land card, put that card onto the battlefield tapped, then shuffle.",
                "{1}{G}", 2, "G", "common", "m10", "31");
        card("Mind Stone", "Artifact",
                "{T}: Add {C}.\n{1}, {T}, Sacrifice Mind Stone: Draw a card.", "{2}", 2, "", "uncommon", "wth", "32");
        card("Dark Ritual", "Instant", "Add {B}{B}{B}.", "{B}", 1, "B", "common", "lea", "33");
        card("Inspiration", "Instant", "Target player draws two cards.", "{3}{U}", 4, "U", "common", "8ed", "34");
        card("Concentrate", "Sorcery", "Draw three cards.", "{2}{U}", 3, "U", "uncommon", "od", "35");
        card("Naturalize", "Instant", "Destroy target artifact or enchantment.", "{1}{G}", 2, "G", "common", "8ed", "36");
        card("Disenchant", "Instant", "Destroy target artifact or enchantment.", "{1}{W}", 2, "W", "common", "lea", "37");
        card("Murder", "Instant", "Destroy target creature.", "{1}{B}{B}", 3, "B", "common", "m13", "38");
        card("Tranquility", "Sorcery", "Destroy all enchantments.", "{2}{G}", 3, "G", "common", "5ed", "39");
        card("Planar Cleansing", "Sorcery", "Destroy all nonland permanents.", "{3}{W}{W}{W}", 6, "W", "rare", "m10",
                "40");
        card("Mind Rot", "Sorcery", "Target player discards two cards.", "{2}{B}", 3, "B", "common", "m10", "41");
        card("Air Elemental", "Creature — Elemental", "Flying", "{3}{U}{U}", 5, "U", "uncommon", "m10", "42");
        card("Grizzly Bears", "Creature — Bear", "", "{1}{G}", 2, "G", "common", "m10", "43");
        card("Forbidden Insight", "Instant", "Draw two cards.", "{1}{U}", 2, "U", "mythic", "tst", "44");
        card("Oracle-less Gem", "Instant", "Draw three cards.", "{2}{U}", 3, "U", "mythic", "tst", "45");
    }

    private void card(String name, String typeLine, String oracle, String manaCost, double cmc, String identity,
            String rarity, String set, String number) {
        String scryfallId = "sf-" + number;
        catalogDb.update("INSERT INTO cards (scryfall_id, name, mana_cost, cmc, type_line, oracle_text, colors, "
                        + "color_identity, rarity, set_code, collector_number, image_normal) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                scryfallId, name, manaCost, cmc, typeLine, oracle, identity, identity, rarity, set, number,
                "https://example.test/" + number + ".jpg");
    }

    @Test
    void ownDeckIsEditableAndRatesWithTheBracketCalculator() throws Exception {
        JsonObject created = send("POST", "/api/decks", Map.of("name", "Atraxa", "format", "commander"));
        long deckId = created.getAsJsonObject("deck").get("id").getAsLong();
        addCard(deckId, "sf-1", 1, "commander");
        addCard(deckId, "sf-8", 1, "mainboard");
        addCard(deckId, "sf-5", 1, "mainboard");
        addCard(deckId, "sf-2", 1, "mainboard");
        addCard(deckId, "sf-3", 1, "mainboard");
        addCard(deckId, "sf-6", 1, "mainboard");
        addCard(deckId, "sf-14", 20, "mainboard");
        addCard(deckId, "sf-15", 20, "mainboard");
        addCard(deckId, "sf-16", 20, "mainboard");
        addCard(deckId, "sf-17", 34, "mainboard");

        JsonObject detail = get("/api/decks/" + deckId);
        assertTrue(detail.get("can_edit").getAsBoolean(), "a local deck is editable offline");
        assertEquals(true, detail.getAsJsonObject("power").get("bracket").getAsInt() >= 3,
                "two Game Changers (Cyclonic Rift and Rhystic Study) put the deck at least at bracket 3");
        assertEquals(2, detail.getAsJsonObject("power").get("game_changers").getAsInt());
        assertEquals("W,U,B,G", detail.getAsJsonObject("deck").get("color_identity").getAsString(),
                "the deck's colours follow its cards and commander");

        JsonObject list = JsonParser.parseString(getRaw("/api/decks")).getAsJsonObject();
        JsonObject summary = list.getAsJsonArray("decks").get(0).getAsJsonObject();
        assertEquals(detail.getAsJsonObject("power"), summary.getAsJsonObject("power"),
                "the deck list rates the deck the same way as its page");

        JsonObject profile = get("/api/decks/" + deckId + "/profile");
        assertTrue(profile.has("archetype_blurb"));
        assertTrue(profile.getAsJsonArray("themes").size() > 0, "the commander's counters theme is found");
        assertEquals(94, profile.getAsJsonObject("mana").get("lands").getAsInt());
        assertTrue(profile.getAsJsonObject("mana").has("average_cmc"));
        JsonArray roles = profile.getAsJsonArray("roles");
        int ramp = 0;
        for (var role : roles) {
            if ("ramp".equals(role.getAsJsonObject().get("id").getAsString())) {
                ramp = role.getAsJsonObject().get("count").getAsInt();
            }
        }
        assertEquals(2, ramp, "Sol Ring and Llanowar Elves count as ramp");
    }

    @Test
    void wizardAnswersCommanderInfoAndTuneBaselineOffline() throws Exception {
        Card ids = ids();
        JsonObject created = send("POST", "/api/decks", Map.of("name", "Atraxa", "format", "commander"));
        long deckId = created.getAsJsonObject("deck").get("id").getAsLong();
        addCard(deckId, "sf-1", 1, "commander");
        addCard(deckId, "sf-2", 1, "mainboard");
        addCard(deckId, "sf-3", 1, "mainboard");
        addCard(deckId, "sf-4", 1, "mainboard");
        addCard(deckId, "sf-6", 1, "mainboard");
        addCard(deckId, "sf-7", 1, "mainboard");
        addCard(deckId, "sf-14", 30, "mainboard");
        addCard(deckId, "sf-15", 30, "mainboard");
        addCard(deckId, "sf-16", 30, "mainboard");

        JsonObject info = get("/api/decks/wizard/commander?id=" + ids.atraxa);
        assertFalse(info.get("available").getAsBoolean());
        assertTrue(info.getAsJsonArray("themes").size() >= 3, "the commander keeps strategy tags offline");

        JsonArray cards = new JsonArray();
        for (JsonObject card : cardsOf(deckId)) {
            JsonObject tc = new JsonObject();
            tc.addProperty("card_id", card.get("card_id").getAsLong());
            tc.addProperty("quantity", card.get("quantity").getAsInt());
            cards.add(tc);
        }
        JsonObject body = new JsonObject();
        body.addProperty("commander_id", ids.atraxa);
        body.add("cards", cards);
        JsonArray themes = new JsonArray();
        themes.add("counters");
        body.add("themes", themes);
        body.addProperty("bracket", 5);
        JsonObject baseline = post("/api/decks/wizard/tune", body);
        assertEquals("catalog", baseline.get("source").getAsString());
        JsonObject current = baseline.getAsJsonObject("current");
        assertEquals(2, current.get("Ramp").getAsInt(), "Sol Ring and Llanowar Elves are ramp");
        assertEquals(1, current.get("Card Draw").getAsInt(), "Phyrexian Arena draws");
        assertEquals(1, current.get("Removal").getAsInt(), "Swords to Plowshares removes");
        assertEquals(1, current.get("Board Wipes").getAsInt(), "Wrath of God wipes");
        assertEquals(90, current.get("Lands").getAsInt());
        assertTrue(baseline.getAsJsonObject("scores").get("synergy").getAsDouble() >= 0.0);
    }

    @Test
    void wizardProposalKeepsDeckSizeAndAppliesThroughDeckCardEndpoints() throws Exception {
        Card ids = ids();
        JsonObject created = send("POST", "/api/decks", Map.of("name", "Atraxa", "format", "commander"));
        long deckId = created.getAsJsonObject("deck").get("id").getAsLong();
        addCard(deckId, "sf-1", 1, "commander");
        addCard(deckId, "sf-14", 9, "mainboard");
        addCard(deckId, "sf-15", 9, "mainboard");
        addCard(deckId, "sf-16", 9, "mainboard");
        addCard(deckId, "sf-17", 9, "mainboard");
        for (String id : List.of("sf-2", "sf-3", "sf-9", "sf-11", "sf-4", "sf-5", "sf-10", "sf-24", "sf-6", "sf-12",
                "sf-8", "sf-23", "sf-7", "sf-25", "sf-26")) {
            addCard(deckId, id, 4, "mainboard");
        }
        addCard(deckId, "sf-13", 3, "mainboard");
        List<JsonObject> before = cardsOf(deckId);
        JsonArray cards = new JsonArray();
        for (JsonObject card : before) {
            if (!"mainboard".equals(card.get("zone").getAsString())) continue;
            JsonObject tc = new JsonObject();
            tc.addProperty("card_id", card.get("card_id").getAsLong());
            tc.addProperty("quantity", card.get("quantity").getAsInt());
            cards.add(tc);
        }
        JsonObject body = new JsonObject();
        body.addProperty("commander_id", ids.atraxa);
        body.add("cards", cards);
        JsonArray themes = new JsonArray();
        themes.add("counters");
        body.add("themes", themes);
        body.addProperty("bracket", 3);
        body.addProperty("lean", 50);
        body.addProperty("lands", 34);
        body.addProperty("ramp", 18);
        body.addProperty("wipes", 9);
        JsonObject proposal = post("/api/decks/wizard/tune", body);
        JsonArray adds = proposal.getAsJsonArray("adds");
        JsonArray removes = proposal.getAsJsonArray("removes");
        assertTrue(adds.size() > 0, "the offline Wizard proposes cards from the catalog");
        assertTrue(removes.size() > 0, "it removes cards to keep the count");
        int addQty = 0;
        for (var a : adds) addQty += a.getAsJsonObject().get("quantity").getAsInt();
        int removeQty = 0;
        for (var r : removes) removeQty += r.getAsJsonObject().get("quantity").getAsInt();
        assertEquals(addQty, removeQty, "every card in comes with one out");

        // Apply the proposal exactly as the deck page does.
        List<JsonObject> lines = cardsOf(deckId);
        for (var r : removes) {
            String name = r.getAsJsonObject().get("name").getAsString();
            int left = r.getAsJsonObject().get("quantity").getAsInt();
            for (JsonObject line : lines) {
                if (left <= 0 || !name.equals(line.getAsJsonObject("card").get("name").getAsString())) continue;
                long lineId = line.get("id").getAsLong();
                int have = line.get("quantity").getAsInt();
                if (have > left) {
                    send("PATCH", "/api/decks/" + deckId + "/cards/" + lineId,
                            Map.of("quantity", have - left));
                    left = 0;
                } else {
                    send("DELETE", "/api/decks/" + deckId + "/cards/" + lineId, Map.of());
                    left -= have;
                }
            }
        }
        for (var a : adds) {
            JsonObject add = a.getAsJsonObject();
            send("POST", "/api/decks/" + deckId + "/cards", Map.of(
                    "scryfall_id", add.getAsJsonObject("card").get("scryfall_id").getAsString(),
                    "quantity", add.get("quantity").getAsInt(), "zone", "mainboard"));
        }
        JsonObject detail = get("/api/decks/" + deckId);
        int total = 0;
        for (JsonObject line : cardsOf(deckId)) total += line.get("quantity").getAsInt();
        assertEquals(100, total, "the deck still has 100 cards after applying the Wizard");
        assertTrue(detail.get("can_edit").getAsBoolean());
    }

    @Test
    void deckWritesValidateAndCommunityDecksAreReadOnly() throws Exception {
        JsonObject created = send("POST", "/api/decks", Map.of("name", "Test", "format", "commander"));
        long deckId = created.getAsJsonObject("deck").get("id").getAsLong();

        JsonObject added = send("POST", "/api/decks/" + deckId + "/cards",
                Map.of("scryfall_id", "sf-2", "quantity", 1, "zone", "mainboard"));
        long lineId = added.getAsJsonObject("card").get("id").getAsLong();
        JsonObject merged = send("POST", "/api/decks/" + deckId + "/cards",
                Map.of("scryfall_id", "sf-2", "quantity", 2, "zone", "mainboard"));
        assertEquals(3, merged.getAsJsonObject("card").get("quantity").getAsInt());
        JsonObject patched = send("PATCH", "/api/decks/" + deckId + "/cards/" + lineId,
                Map.of("quantity", 1, "finish", "foil"));
        assertEquals("foil", patched.getAsJsonObject("card").get("finish").getAsString());
        send("DELETE", "/api/decks/" + deckId + "/cards/" + lineId, Map.of());
        assertEquals(0, cardsOf(deckId).size());

        JsonObject banned = JsonParser.parseString("""
                {"name":"Banned","format":"standard"}""").getAsJsonObject();
        long standardId = send("POST", "/api/decks", banned).getAsJsonObject("deck").get("id").getAsLong();
        ApiException refused = assertThrows(ApiException.class,
                () -> send("POST", "/api/decks/" + standardId + "/cards",
                        Map.of("scryfall_id", "sf-27", "quantity", 1, "zone", "mainboard")));
        assertEquals(422, refused.status);
        assertTrue(refused.errors.containsKey("cards"));
        assertEquals(0, cardsOf(standardId).size(), "a refused card is not saved");

        // A deck of the community is visible but read-only, and copying it makes an editable copy.
        store.saveCommunityDeck(new AppStore.RemoteDeck(77, "Shared", "commander", "Shared deck", "Atraxa",
                "B,G,U,W", "2026-12-10T00:00:00Z", List.of(
                        new AppStore.RemoteLine("sf-1", "Atraxa, Praetors' Voice", 1, "commander"),
                        new AppStore.RemoteLine("sf-2", "Sol Ring", 1, "mainboard"))), "Alice");
        long communityId = store.communityDecks().get(0).id();
        JsonObject communityDetail = get("/api/decks/" + communityId);
        assertFalse(communityDetail.get("can_edit").getAsBoolean());
        ApiException forbidden = assertThrows(ApiException.class,
                () -> send("PATCH", "/api/decks/" + communityId, Map.of("name", "Mine now")));
        assertEquals(403, forbidden.status);
        ApiException forbiddenDelete = assertThrows(ApiException.class,
                () -> send("DELETE", "/api/decks/" + communityId, Map.of()));
        assertEquals(403, forbiddenDelete.status);
        JsonObject copy = send("POST", "/api/decks/" + communityId + "/copy", Map.of());
        long copyId = copy.getAsJsonObject("deck").get("id").getAsLong();
        assertTrue(get("/api/decks/" + copyId).get("can_edit").getAsBoolean());
        assertEquals(2, cardsOf(copyId).size());
        send("DELETE", "/api/decks/" + copyId, Map.of());
        ApiException gone = assertThrows(ApiException.class, () -> get("/api/decks/" + copyId));
        assertEquals(404, gone.status);
    }

    @Test
    void importReadsPlainListsAndRejectsUnknownFormatRules() throws Exception {
        JsonObject created = send("POST", "/api/decks/import", Map.of(
                "name", "Imported", "format", "commander",
                "text", "Commander:\n1 Atraxa, Praetors' Voice\n\nDeck\n1 Sol Ring\n1 Swords to Plowshares\n1 Missing Card"));
        long deckId = created.getAsJsonObject("deck").get("id").getAsLong();
        assertEquals(3, created.get("imported").getAsInt());
        assertEquals("Missing Card", created.getAsJsonArray("unresolved").get(0).getAsString());
        assertEquals("Atraxa, Praetors' Voice", created.getAsJsonObject("deck").get("commander_name").getAsString());
        assertEquals(3, cardsOf(deckId).size());

        long decksBefore = store.decks().size();
        ApiException refused = assertThrows(ApiException.class, () -> send("POST", "/api/decks/import", Map.of(
                "name", "Bad", "format", "standard", "text", "1 Banned Card")));
        assertEquals(422, refused.status);
        assertTrue(refused.errors.containsKey("cards"));
        assertEquals(decksBefore, store.decks().size(), "a refused import saves nothing");
    }

    @Test
    void constructedWizardTuneAndBuildWorkFromTheCatalog() throws Exception {
        Card ids = ids();
        JsonObject created = send("POST", "/api/decks", Map.of("name", "Red", "format", "casual"));
        long deckId = created.getAsJsonObject("deck").get("id").getAsLong();
        addCard(deckId, "sf-19", 4, "mainboard");
        addCard(deckId, "sf-20", 4, "mainboard");
        addCard(deckId, "sf-21", 4, "mainboard");
        addCard(deckId, "sf-18", 22, "mainboard");
        List<JsonObject> lines = cardsOf(deckId);
        JsonArray cards = new JsonArray();
        for (JsonObject line : lines) {
            JsonObject tc = new JsonObject();
            tc.addProperty("card_id", line.get("card_id").getAsLong());
            tc.addProperty("quantity", line.get("quantity").getAsInt());
            cards.add(tc);
        }
        JsonObject baselineBody = new JsonObject();
        baselineBody.addProperty("format", "casual");
        baselineBody.add("cards", cards);
        JsonObject baseline = post("/api/decks/wizard/constructed/tune", baselineBody);
        JsonObject current = baseline.getAsJsonObject("current");
        assertEquals(34, current.get("Size").getAsInt());
        assertEquals(22, current.get("Lands").getAsInt());
        assertEquals(8, current.get("Creatures").getAsInt());
        assertEquals(4, current.get("Removal").getAsInt());
        assertEquals("R", baseline.get("colors").getAsString());

        JsonObject goal = baselineBody.deepCopy();
        goal.addProperty("creatures", 20);
        goal.addProperty("lands", 22);
        JsonObject proposal = post("/api/decks/wizard/constructed/tune", goal);
        assertTrue(proposal.getAsJsonArray("adds").size() > 0, "it proposes more creatures");
        assertTrue(proposal.getAsJsonArray("removes").size() > 0);

        JsonObject archetypes = get("/api/decks/wizard/constructed/archetypes?format=standard");
        assertEquals(0, archetypes.getAsJsonArray("archetypes").size());
        assertFalse(archetypes.get("available").getAsBoolean());

        JsonObject built = post("/api/decks/wizard/constructed/build", Map.of(
                "format", "casual", "colors", "R", "plan", "aggro", "lands", 22, "curve", 3));
        assertEquals("catalog", built.get("source").getAsString());
        int total = 0;
        for (var e : built.getAsJsonArray("entries")) total += e.getAsJsonObject().get("quantity").getAsInt();
        assertEquals(60, total);
        assertTrue(built.get("name").getAsString().contains("Aggro"));

        JsonObject commanderBuilt = post("/api/decks/wizard/build", Map.of(
                "commander_id", ids.atraxa, "themes", List.of("counters"), "pace", "Midrange",
                "land_count", 36, "ramp_target", 4, "draw_target", 4, "removal_target", 2, "wipe_target", 1));
        assertEquals("catalog", commanderBuilt.get("source").getAsString());
        int commanderTotal = 0;
        for (var e : commanderBuilt.getAsJsonArray("entries")) {
            commanderTotal += e.getAsJsonObject().get("quantity").getAsInt();
        }
        assertEquals(99, commanderTotal, "the Wizard fills the 99 around the commander");
        assertEquals(0, JsonParser.parseString(getRaw("/api/decks/wizard/trending?window=week")).getAsJsonArray().size());
    }

    @Test
    void wizardSkipsCardsBannedOrUnknownToForge() throws Exception {
        Card ids = ids();
        JsonObject built = post("/api/decks/wizard/build", Map.of(
                "commander_id", ids.atraxa, "themes", List.of("counters"), "pace", "Midrange",
                "land_count", 36, "ramp_target", 2, "draw_target", 8, "removal_target", 2, "wipe_target", 1));
        for (var e : built.getAsJsonArray("entries")) {
            String name = e.getAsJsonObject().getAsJsonObject("card").get("name").getAsString();
            assertFalse(name.equals("Forbidden Insight"), "banned in Commander, so never proposed");
            assertFalse(name.equals("Oracle-less Gem"), "unknown to Forge, so never proposed");
        }
        JsonObject created = send("POST", "/api/decks", Map.of("name", "Tune", "format", "commander"));
        long deckId = created.getAsJsonObject("deck").get("id").getAsLong();
        addCard(deckId, "sf-1", 1, "commander");
        addCard(deckId, "sf-2", 1, "mainboard");
        addCard(deckId, "sf-14", 98, "mainboard");
        List<JsonObject> lines = cardsOf(deckId);
        JsonArray cards = new JsonArray();
        for (JsonObject line : lines) {
            if (!"mainboard".equals(line.get("zone").getAsString())) continue;
            JsonObject tc = new JsonObject();
            tc.addProperty("card_id", line.get("card_id").getAsLong());
            tc.addProperty("quantity", line.get("quantity").getAsInt());
            cards.add(tc);
        }
        JsonObject body = new JsonObject();
        body.addProperty("commander_id", ids.atraxa);
        body.add("cards", cards);
        body.add("themes", new JsonArray());
        body.addProperty("bracket", 3);
        body.addProperty("lean", 50);
        body.addProperty("draw", 5);
        JsonObject proposal = post("/api/decks/wizard/tune", body);
        for (var a : proposal.getAsJsonArray("adds")) {
            String name = a.getAsJsonObject().getAsJsonObject("card").get("name").getAsString();
            assertFalse(name.equals("Forbidden Insight"), "tune skips cards banned in Commander");
            assertFalse(name.equals("Oracle-less Gem"), "tune skips cards unknown to Forge");
        }
    }

    @Test
    void powerFindsTwoCardWinsAndGameChangersLikeTheServer() {
        Catalog.Card oracle = catalog.byName("Thassa's Oracle").orElseThrow();
        Catalog.Card consultation = catalog.byId(ids().demonicConsultation).orElseThrow();
        Catalog.Card forest = catalog.byName("Forest").orElseThrow();
        var power = com.manaforge.mobile.decks.DeckPower.estimate(List.of(
                new com.manaforge.mobile.decks.DeckPower.Entry(oracle, 1, "mainboard"),
                new com.manaforge.mobile.decks.DeckPower.Entry(consultation, 1, "mainboard"),
                new com.manaforge.mobile.decks.DeckPower.Entry(forest, 98, "mainboard")));
        assertEquals(1, power.combos());
        assertEquals(1, power.gameChangers());
        assertTrue(power.bracket() >= 3);
    }

    private record Card(long atraxa, long demonicConsultation) {}

    private Card ids() {
        return new Card(catalog.byName("Atraxa, Praetors' Voice").orElseThrow().id(),
                catalog.byName("Demonic Consultation").orElseThrow().id());
    }

    private void addCard(long deckId, String scryfallId, int quantity, String zone) throws Exception {
        send("POST", "/api/decks/" + deckId + "/cards",
                Map.of("scryfall_id", scryfallId, "quantity", quantity, "zone", zone));
    }

    private List<JsonObject> cardsOf(long deckId) throws Exception {
        List<JsonObject> out = new ArrayList<>();
        for (var el : get("/api/decks/" + deckId).getAsJsonArray("cards")) {
            out.add(el.getAsJsonObject());
        }
        return out;
    }

    private JsonObject get(String path) throws Exception {
        return JsonParser.parseString(getRaw(path)).getAsJsonObject();
    }

    private String getRaw(String path) throws Exception {
        Reply reply = api.handle(request("GET", path, "")).orElseThrow();
        assertEquals(200, reply.status());
        return new String(reply.body(), StandardCharsets.UTF_8);
    }

    private static Request request(String method, String pathAndQuery, String body) {
        String path = pathAndQuery;
        Map<String, List<String>> query = new java.util.HashMap<>();
        int question = pathAndQuery.indexOf('?');
        if (question >= 0) {
            path = pathAndQuery.substring(0, question);
            for (String part : pathAndQuery.substring(question + 1).split("&")) {
                int equals = part.indexOf('=');
                if (equals > 0) {
                    query.computeIfAbsent(part.substring(0, equals), name -> new ArrayList<>())
                            .add(part.substring(equals + 1));
                }
            }
        }
        return new Request(method, path, query, body, Map.of());
    }

    private JsonObject post(String path, Object body) throws Exception {
        return send("POST", path, body);
    }

    private JsonObject send(String method, String path, Object body) throws Exception {
        String raw = sendRaw(method, path, body);
        return raw.isBlank() ? new JsonObject() : JsonParser.parseString(raw).getAsJsonObject();
    }

    private String sendRaw(String method, String path, Object body) throws Exception {
        String json = body == null ? "" : Json.write(body);
        Reply reply = api.handle(request(method, path, json)).orElseThrow();
        return new String(reply.body(), StandardCharsets.UTF_8);
    }

    private static final class FakeEngineCatalog implements EngineCatalog {
        @Override
        public boolean ready() {
            return true;
        }

        @Override
        public List<String> unresolved(DeckSpec deck) {
            return List.of();
        }

        @Override
        public void check(List<DeckSpec> decks) {}

        @Override
        public FormatReport formatReport(String format, DeckLines deck) {
            List<String> problems = new ArrayList<>();
            List<String> deckProblems = new ArrayList<>();
            for (var refs : List.of(deck.mainboard(), deck.sideboard(), deck.commanders())) {
                for (var ref : refs) {
                    if (ref.name().equals("Banned Card")
                            || (ref.name().equals("Forbidden Insight") && format.equals("commander"))) {
                        problems.add(ref.name() + " is not legal in " + format + ".");
                    }
                    if (ref.name().equals("Oracle-less Gem")) {
                        deckProblems.add("Forge does not know " + ref.name() + ".");
                    }
                }
            }
            return new FormatReport(format, problems, deckProblems);
        }

        @Override
        public List<PackCard> openPack() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<BoosterSet> boosterSets() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<PackCard> openPack(String setCode) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int draftPick(List<PackCard> pack, List<PackCard> pool) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DeckLines limitedDeck(List<PackCard> pool) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ScriptedCard> scriptedCards() {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeEngine implements MatchEngine {
        @Override
        public MatchView start(MatchSpec spec) {
            throw new UnsupportedOperationException();
        }

        @Override
        public MatchView view(String matchId, int seat) {
            throw new UnsupportedOperationException();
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
            throw new UnsupportedOperationException();
        }

        @Override
        public List<LogLine> transcript(String matchId, int seat) {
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
        public void release(String matchId) {}
    }
}
