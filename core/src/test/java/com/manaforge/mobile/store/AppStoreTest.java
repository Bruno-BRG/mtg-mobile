package com.manaforge.mobile.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.manaforge.mobile.decks.DeckText;
import com.manaforge.mobile.store.AppStore.Deck;
import com.manaforge.mobile.store.AppStore.DeckCard;
import com.manaforge.mobile.store.AppStore.RemoteDeck;
import com.manaforge.mobile.store.AppStore.RemoteLine;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What the phone keeps of the player's account: the profile they see offline, and which decks are listed as theirs. */
class AppStoreTest {

    @TempDir
    Path dir;

    private Db db;
    private AppStore store;

    @BeforeEach
    void open() {
        db = new Db(new JdbcDriver(dir.resolve("app.db").toFile()));
        store = new AppStore(db);
    }

    @AfterEach
    void close() throws Exception {
        db.close();
    }

    private void starter(String name) {
        String now = "2026-12-01T00:00:00Z";
        db.insert("INSERT INTO decks (name, format, origin, created_at, updated_at) VALUES (?, 'casual', 'starter', ?, ?)",
                name, now, now);
    }

    @Test
    void theAccountProfileIsKeptWhole() {
        store.saveAccount("Frykits", 42L, "Planeswalker", "dragon", "#d9b26a", "mana-halo", "obsidian-aether", "full");

        AppStore.Profile profile = store.profile();
        assertEquals("Frykits", profile.name());
        assertEquals(42L, profile.remoteUserId());
        assertEquals("Planeswalker", profile.title());
        assertEquals("dragon", profile.avatarIcon());
        assertEquals("#d9b26a", profile.avatarColor());
        assertEquals("mana-halo", profile.defaultSleeve());
        assertEquals("obsidian-aether", profile.defaultPlaymat());
    }

    @Test
    void aFieldTheServerLeavesOutKeepsThePhonesValue() {
        store.saveAccount("Frykits", 42L, "Planeswalker", "dragon", null, null, null, null);
        store.saveAccount("Frykits", 42L, null, null, null, null, null, null);

        assertEquals("Planeswalker", store.profile().title());
        assertEquals("dragon", store.profile().avatarIcon());
    }

    @Test
    void startersAreListedUntilTheAccountsDecksArriveAndTheBotsKeepThem() {
        starter("Mono Red Burn");
        starter("Gruul Stomp");
        assertEquals(List.of("Gruul Stomp", "Mono Red Burn"), store.decks().stream().map(Deck::name).sorted().toList());

        store.saveRemoteDeck(new RemoteDeck(7, "My Atraxa", "commander", "", "Atraxa, Praetors' Voice", "WUBG",
                "2026-12-10T00:00:00Z", List.of(new RemoteLine(null, "Forest", 1, "mainboard"))));

        assertEquals(List.of("My Atraxa"), store.decks().stream().map(Deck::name).toList());
        assertEquals(List.of("Gruul Stomp", "Mono Red Burn"), store.starterDecks().stream().map(Deck::name).toList());
    }

    /** Seeding resolves every card name in one catalog query and writes the lines in one INSERT statement. */
    @Test
    void aDecksLinesPointAtTheFirstPrintingOfEachName() throws Exception {
        try (Db catalogDb = new Db(new JdbcDriver(dir.resolve("catalog.db").toFile()))) {
            catalogDb.script("CREATE TABLE cards (id INTEGER PRIMARY KEY, scryfall_id TEXT, name TEXT, "
                    + "set_code TEXT, collector_number TEXT);\n"
                    + "INSERT INTO cards (id, scryfall_id, name, set_code, collector_number) "
                    + "VALUES (1, 'first-bolt', 'Lightning Bolt', 'lea', '161'), "
                    + "(2, 'second-bolt', 'Lightning Bolt', 'm21', '159'), "
                    + "(3, 'monk', 'Monastery Swiftspear', 'ktk', '118');\n");
            Catalog catalog = new Catalog(catalogDb);

            long id = store.createDeck("Burn", "casual", "starter",
                    DeckText.parse("Deck\n4 lightning bolt\n2 Unknown Card\n1 Monastery Swiftspear\n"), catalog);

            List<DeckCard> cards = store.deckCards(id);
            assertEquals(3, cards.size());
            assertEquals("first-bolt", cards.stream()
                    .filter(card -> "lightning bolt".equalsIgnoreCase(card.cardName())).findFirst().orElseThrow()
                    .scryfallId(), "one query resolves the name whatever its case, first printing wins");
            assertNull(cards.stream().filter(card -> "Unknown Card".equals(card.cardName())).findFirst()
                    .orElseThrow().scryfallId(), "a name the catalog lacks stays unlinked");
            assertEquals(List.of("first-bolt", "monk"), catalog.allScryfallIds().stream().sorted().toList());
        }
    }
}
