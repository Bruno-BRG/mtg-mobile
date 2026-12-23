package com.manaforge.mobile.sync;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.manaforge.mobile.store.AppStore;
import com.manaforge.mobile.store.AppStore.RemoteDeck;
import com.manaforge.mobile.store.AppStore.RemoteLine;
import com.manaforge.mobile.store.AppStore.SyncedDeck;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Brings the phone in line with the player's server account when there is a connection: the profile name, and the
 * decks, through the server's own deck API (GET /api/decks and GET /api/decks/{id}).
 *
 * A deck changed only on the server is copied over the phone's copy. A deck changed on both sides is kept twice: the
 * server's version under its name, the phone's as "(conflito)", so no edit is lost. A deck the server deleted leaves
 * the phone. Decks the phone made itself (the starter decks) stay on the phone.
 */
public final class SyncService {

    /** What the last run did, for the panel. */
    public record Result(String at, boolean ok, String summary, String error) {}

    private final AppStore store;
    private final RemoteClient remote;
    private final UpdateChecker updates;
    private final CatalogUpdater catalog;
    private final TranslationUpdater translations;
    private final AliasUpdater aliases;
    private volatile boolean running;
    private volatile Result last;

    public SyncService(AppStore store, RemoteClient remote, UpdateChecker updates, CatalogUpdater catalog,
            TranslationUpdater translations, AliasUpdater aliases) {
        this.store = store;
        this.remote = remote;
        this.updates = updates;
        this.catalog = catalog;
        this.translations = translations;
        this.aliases = aliases;
        this.last = store.setting("sync.last").map(json -> com.manaforge.mobile.server.Json.read(json, Result.class))
                .orElse(null);
    }

    public boolean running() {
        return running;
    }

    public Result last() {
        return last;
    }

    /** Runs one sync. Only one runs at a time; a second call while one runs answers the running one's last result. */
    public Result run() {
        synchronized (this) {
            if (running) {
                return last;
            }
            running = true;
        }
        try {
            String summary = syncAll();
            last = new Result(Instant.now().toString(), true, summary, null);
        } catch (IOException | RuntimeException e) {
            last = new Result(Instant.now().toString(), false, null, "Failed: " + e.getMessage());
        } finally {
            running = false;
        }
        store.setSetting("sync.last", com.manaforge.mobile.server.Json.write(last));
        return last;
    }

    private String syncAll() throws IOException {
        var parts = new ArrayList<String>();
        JsonElement me = remote.getJson("/api/auth/me");
        JsonElement user = me.isJsonObject() ? me.getAsJsonObject().get("user") : null;
        if (user == null || user.isJsonNull()) {
            parts.add("sign in online to sync your decks");
        } else {
            JsonObject account = user.getAsJsonObject();
            store.saveAccount(account.get("name").getAsString(), account.get("id").getAsLong(), text(account, "title"),
                    text(account, "avatar_icon"), text(account, "avatar_color"), text(account, "default_sleeve"),
                    text(account, "default_playmat"), text(account, "card_art_mode"));
            parts.add(decks());
            parts.add(communityDecks());
        }
        // The catalog and the app's release are public: they are brought up to date signed in or not.
        try {
            int added = catalog.update();
            parts.add(added == 0 ? "catalog up to date"
                    : added + (added == 1 ? " new card in the catalog" : " new cards in the catalog"));
        } catch (IOException e) {
            parts.add("catalog not updated (" + e.getMessage() + ")");
        }
        try {
            translations.update();
        } catch (IOException e) {
            parts.add("card translations not updated (" + e.getMessage() + ")");
        }
        try {
            aliases.update();
        } catch (IOException e) {
            parts.add("alternative card names not updated (" + e.getMessage() + ")");
        }
        try {
            UpdateChecker.Check check = updates.check();
            if (check.available()) {
                parts.add("update " + check.version() + " available");
            }
        } catch (IOException e) {
            parts.add("no update information");
        }
        return String.join(" · ", parts);
    }

    private String decks() throws IOException {
        JsonArray summaries = remote.getJson("/api/decks").getAsJsonObject().getAsJsonArray("decks");
        Map<Long, SyncedDeck> synced = new HashMap<>();
        for (SyncedDeck deck : store.syncedDecks()) {
            synced.put(deck.remoteId(), deck);
        }
        Set<Long> seen = new HashSet<>();
        int added = 0;
        int updated = 0;
        int conflicts = 0;
        int failed = 0;
        for (JsonElement element : summaries) {
            JsonObject deck = element.getAsJsonObject().getAsJsonObject("deck");
            long id = deck.get("id").getAsLong();
            String updatedAt = deck.get("updated_at").getAsString();
            seen.add(id);
            SyncedDeck mine = synced.get(id);
            if (mine != null && updatedAt.equals(mine.remoteUpdatedAt())) {
                continue;
            }
            RemoteDeck copy;
            try {
                copy = fetchDeck(id, updatedAt);
            } catch (IOException | RuntimeException e) {
                // One deck the phone cannot read must not keep the rest of the account's decks off it.
                System.err.println("Deck " + id + " not synced: " + e);
                failed++;
                continue;
            }
            if (mine != null && mine.changedHere()) {
                store.detachAsConflict(mine.localId());
                conflicts++;
            }
            store.saveRemoteDeck(copy);
            if (mine == null || mine.changedHere()) {
                added++;
            } else {
                updated++;
            }
        }
        int removed = 0;
        for (SyncedDeck deck : synced.values()) {
            if (!seen.contains(deck.remoteId())) {
                store.markDeleted(deck.localId());
                removed++;
            }
        }
        var out = new StringBuilder().append(summaries.size())
                .append(summaries.size() == 1 ? " deck in the account" : " decks in the account");
        if (added > 0) {
            out.append(", ").append(added).append(" new");
        }
        if (updated > 0) {
            out.append(", ").append(updated).append(" updated");
        }
        if (removed > 0) {
            out.append(", ").append(removed).append(" removed");
        }
        if (conflicts > 0) {
            out.append(", ").append(conflicts).append(" in conflict (the device's copy was kept)");
        }
        if (failed > 0) {
            out.append(", ").append(failed).append(" could not be read");
        }
        return out.toString();
    }

    /**
     * The server's public decks (GET /api/decks?scope=public): the community list, and the decks the bots play.
     * Offline, a bot seat takes one of these that fits the table. Only decks changed since the last sync are read.
     */
    private String communityDecks() throws IOException {
        JsonArray summaries = remote.getJson("/api/decks?scope=public").getAsJsonObject().getAsJsonArray("decks");
        Map<Long, SyncedDeck> synced = new HashMap<>();
        for (SyncedDeck deck : store.syncedCommunityDecks()) {
            synced.put(deck.remoteId(), deck);
        }
        Set<Long> seen = new HashSet<>();
        int changed = 0;
        for (JsonElement element : summaries) {
            JsonObject summary = element.getAsJsonObject();
            JsonObject deck = summary.getAsJsonObject("deck");
            long id = deck.get("id").getAsLong();
            String updatedAt = deck.get("updated_at").getAsString();
            seen.add(id);
            SyncedDeck mine = synced.get(id);
            if (mine != null && updatedAt.equals(mine.remoteUpdatedAt())) {
                continue;
            }
            store.saveCommunityDeck(fetchDeck(id, updatedAt), text(summary, "owner_name"));
            changed++;
        }
        for (SyncedDeck deck : synced.values()) {
            if (!seen.contains(deck.remoteId())) {
                store.markDeleted(deck.localId());
            }
        }
        return summaries.size() + (summaries.size() == 1 ? " community deck" : " community decks")
                + (changed > 0 ? " (" + changed + " downloaded)" : "");
    }

    private RemoteDeck fetchDeck(long id, String updatedAt) throws IOException {
        JsonObject detail = remote.getJson("/api/decks/" + id).getAsJsonObject();
        JsonObject deck = detail.getAsJsonObject("deck");
        var lines = new ArrayList<RemoteLine>();
        for (JsonElement element : detail.getAsJsonArray("cards")) {
            JsonObject line = element.getAsJsonObject();
            JsonObject card = line.getAsJsonObject("card");
            String zone = line.get("zone").getAsString();
            if ("maybeboard".equals(zone)) {
                continue;
            }
            lines.add(new RemoteLine(card.get("scryfall_id").getAsString(), card.get("name").getAsString(),
                    line.get("quantity").getAsInt(), zone));
        }
        return new RemoteDeck(id, deck.get("name").getAsString(), deck.get("format").getAsString(),
                orEmpty(text(deck, "description")), text(deck, "commander_name"),
                orEmpty(text(deck, "color_identity")), updatedAt, lines);
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String text(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }
}
