package com.manaforge.mobile.store;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.manaforge.mobile.store.AppStore.Deck;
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
}
