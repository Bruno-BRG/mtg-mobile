package com.manaforge.mobile.store;

import com.manaforge.engine.api.EngineTypes.CardRef;
import com.manaforge.engine.api.EngineTypes.DeckSpec;
import com.manaforge.mobile.decks.DeckText;
import com.manaforge.mobile.decks.StarterDecks;
import com.manaforge.mobile.util.Io;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The player's own data on the phone: profile, decks, tables and settings. The match journal shares the file. */
public final class AppStore {

    public record Profile(String name, Long remoteUserId, String title, String avatarIcon, String avatarColor,
            String defaultSleeve, String defaultPlaymat, String cardArtMode, String createdAt, String updatedAt) {}

    public record Deck(long id, Long remoteId, String name, String format, String description, String commanderName,
            String colorIdentity, String sleeveStyle, String playmatStyle, boolean isPublic, String origin, int version,
            Integer baseVersion, String createdAt, String updatedAt, String ownerName) {}

    public record DeckCard(long id, long deckId, String scryfallId, String cardName, int quantity, String zone,
            String finish) {}

    public record Table(long id, String code, String name, String format, int maxPlayers, int startingLife,
            Integer clockSeconds, String status, String createdAt, String updatedAt) {}

    /** holder is "person", "bot" or null for an open seat. */
    public record SeatRow(int seat, String holder, Long deckId, String botLevel, String ownerName) {}

    /** A draft or sealed pod. state is null until it starts. */
    public record DraftRow(String code, String kind, String setCode, String setName, String status, String state) {}

    /** botName is null in the player's seat, and in the others until the pod starts. */
    public record DraftSeat(int seat, String botName, Long deckId, String build) {}

    private static final int SCHEMA = 2;
    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final Db db;
    private final SecureRandom random = new SecureRandom();

    public AppStore(Db db) {
        this.db = db;
        try (InputStream in = AppStore.class.getResourceAsStream("/db/app-schema.sql")) {
            db.script(Io.readText(in));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (db.one("SELECT version FROM schema_version", row -> row.getInt(1)).isEmpty()) {
            db.update("INSERT INTO schema_version (version) VALUES (?)", 1);
        }
        migrate();
    }

    /** Brings a file written by an older app up to SCHEMA, one step at a time. */
    private void migrate() {
        int version = db.one("SELECT version FROM schema_version", row -> row.getInt(1)).orElse(1);
        if (version < 2) {
            // Community decks: other players' public decks, kept so the bots have decks to play offline.
            db.update("ALTER TABLE decks ADD COLUMN owner_name TEXT");
            db.update("UPDATE schema_version SET version = 2");
        }
    }

    public Db db() {
        return db;
    }

    // Profile ------------------------------------------------------------------------------------------------------

    public Profile profile() {
        return db.one("SELECT * FROM profile WHERE id = 1", AppStore::profile).orElseGet(() -> {
            String now = Instant.now().toString();
            db.update("INSERT INTO profile (id, name, created_at, updated_at) VALUES (1, ?, ?, ?)", "Player", now, now);
            return profile();
        });
    }

    public void renameProfile(String name, Long remoteUserId) {
        profile();
        db.update("UPDATE profile SET name = ?, remote_user_id = COALESCE(?, remote_user_id), updated_at = ? WHERE id = 1",
                name, remoteUserId, Instant.now().toString());
    }

    /**
     * The account's profile as the server has it (GET /api/auth/me), so the phone shows the same name, title, avatar,
     * sleeve and playmat offline. A field the server leaves out keeps the phone's value.
     */
    public void saveAccount(String name, long remoteUserId, String title, String avatarIcon, String avatarColor,
            String defaultSleeve, String defaultPlaymat, String cardArtMode) {
        profile();
        db.update("UPDATE profile SET name = ?, remote_user_id = ?, title = COALESCE(?, title), "
                        + "avatar_icon = COALESCE(?, avatar_icon), avatar_color = COALESCE(?, avatar_color), "
                        + "default_sleeve = COALESCE(?, default_sleeve), default_playmat = COALESCE(?, default_playmat), "
                        + "card_art_mode = COALESCE(?, card_art_mode), updated_at = ? WHERE id = 1",
                name, remoteUserId, title, avatarIcon, avatarColor, defaultSleeve, defaultPlaymat, cardArtMode,
                Instant.now().toString());
    }

    // Settings -----------------------------------------------------------------------------------------------------

    public Optional<String> setting(String key) {
        return db.one("SELECT value FROM settings WHERE key = ?", row -> row.getString(1), key);
    }

    public void setSetting(String key, String value) {
        db.update("INSERT OR REPLACE INTO settings (key, value) VALUES (?, ?)", key, value);
    }

    // Decks --------------------------------------------------------------------------------------------------------

    /**
     * The player's own decks: the decks of their account and those made on the phone, without the ones the bots of a
     * draft built (origin draft). The bundled starters are listed
     * only until the account's decks reach the phone; the bots keep playing them (starterDecks).
     */
    public List<Deck> decks() {
        return db.query("SELECT * FROM decks WHERE deleted = 0 AND origin NOT IN ('community', 'draft') AND (origin <> 'starter' "
                + "OR NOT EXISTS (SELECT 1 FROM decks r WHERE r.deleted = 0 AND r.origin = 'remote')) "
                + "ORDER BY updated_at DESC", AppStore::deck);
    }

    /** The starter decks bundled with the app, which the offline bots play. */
    public List<Deck> starterDecks() {
        return db.query("SELECT * FROM decks WHERE deleted = 0 AND origin = 'starter' ORDER BY name", AppStore::deck);
    }

    /** Other players' public decks, copied from the server for the bots and the community list. */
    public List<Deck> communityDecks() {
        return db.query("SELECT * FROM decks WHERE deleted = 0 AND origin = 'community' ORDER BY name", AppStore::deck);
    }

    public Optional<Deck> deck(long id) {
        return db.one("SELECT * FROM decks WHERE id = ? AND deleted = 0", AppStore::deck, id);
    }

    public Optional<Deck> deckByRemoteId(long remoteId) {
        return db.one("SELECT * FROM decks WHERE remote_id = ?", AppStore::deck, remoteId);
    }

    public List<DeckCard> deckCards(long deckId) {
        return db.query("SELECT * FROM deck_cards WHERE deck_id = ? ORDER BY zone, card_name", AppStore::deckCard, deckId);
    }

    /** Creates a deck from decklist lines; each card is linked to the catalog's first printing of its name. */
    public long createDeck(String name, String format, String origin, DeckText.Lines lines, Catalog catalog) {
        long[] id = new long[1];
        db.transaction(() -> {
            String now = Instant.now().toString();
            String commander = lines.commanders().isEmpty() ? null : lines.commanders().get(0).name();
            id[0] = db.insert("INSERT INTO decks (name, format, commander_name, origin, created_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?)", name, format, commander, origin, now, now);
            replaceCards(id[0], lines, catalog);
        });
        return id[0];
    }

    /**
     * A private local copy of a deck the player can see (their own, a community deck or a starter), with all its
     * lines. The phone's answer to the server's POST /api/decks/{id}/copy when it is offline.
     */
    public long copyDeck(long sourceId) {
        Deck source = deck(sourceId).orElseThrow();
        long[] id = new long[1];
        db.transaction(() -> {
            String now = Instant.now().toString();
            id[0] = db.insert("INSERT INTO decks (name, format, description, commander_name, color_identity, "
                            + "sleeve_style, playmat_style, is_public, origin, version, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, 0, 'local', 1, ?, ?)",
                    copyName(source.name()), source.format(), source.description(), source.commanderName(),
                    source.colorIdentity(), source.sleeveStyle(), source.playmatStyle(), now, now);
            for (DeckCard card : deckCards(sourceId)) {
                db.insert("INSERT INTO deck_cards (deck_id, scryfall_id, card_name, quantity, zone, finish) "
                                + "VALUES (?, ?, ?, ?, ?, ?)",
                        id[0], card.scryfallId(), card.cardName(), card.quantity(), card.zone(), card.finish());
            }
        });
        return id[0];
    }

    private static String copyName(String name) {
        String suffix = " (copy)";
        String base = name.length() + suffix.length() <= 100 ? name
                : name.substring(0, 100 - suffix.length()).stripTrailing();
        return base + suffix;
    }

    /** Creates a private deck of the player's own, the phone's answer to POST /api/decks. */
    public long createDeck(String name, String format, String description, String sleeveStyle, String playmatStyle) {
        String now = Instant.now().toString();
        return db.insert("INSERT INTO decks (name, format, description, color_identity, sleeve_style, playmat_style, "
                        + "is_public, origin, version, created_at, updated_at) VALUES (?, ?, ?, '', ?, ?, 0, 'local', 1, ?, ?)",
                name, format, description, sleeveStyle, playmatStyle, now, now);
    }

    /** Updates the fields of one of the player's decks and marks it changed. */
    public void updateDeck(long id, String name, String format, String description, boolean isPublic,
            String sleeveStyle, String playmatStyle) {
        db.update("UPDATE decks SET name = ?, format = ?, description = ?, is_public = ?, sleeve_style = ?, "
                        + "playmat_style = ?, updated_at = ?, version = version + 1 WHERE id = ?",
                name, format, description, isPublic ? 1 : 0, sleeveStyle, playmatStyle, Instant.now().toString(), id);
    }

    /** Deletes a deck and its lines. A synced deck deleted here leaves the phone. */
    public void deleteDeck(long id) {
        db.transaction(() -> {
            db.update("DELETE FROM deck_cards WHERE deck_id = ?", id);
            db.update("DELETE FROM decks WHERE id = ?", id);
        });
    }

    public Optional<DeckCard> deckCard(long deckId, long cardId) {
        return db.one("SELECT * FROM deck_cards WHERE id = ? AND deck_id = ?", AppStore::deckCard, cardId, deckId);
    }

    /** The line of one printing in a zone, so adding the same card merges into it, as the server does. */
    public Optional<DeckCard> findCardInZone(long deckId, String scryfallId, String cardName, String zone) {
        if (scryfallId != null && !scryfallId.isBlank()) {
            return db.one("SELECT * FROM deck_cards WHERE deck_id = ? AND scryfall_id = ? AND zone = ? ORDER BY id LIMIT 1",
                    AppStore::deckCard, deckId, scryfallId, zone);
        }
        return db.one("SELECT * FROM deck_cards WHERE deck_id = ? AND LOWER(card_name) = LOWER(?) AND zone = ? "
                + "ORDER BY id LIMIT 1", AppStore::deckCard, deckId, cardName, zone);
    }

    public long insertDeckCard(long deckId, String scryfallId, String cardName, int quantity, String zone, String finish) {
        return db.insert("INSERT INTO deck_cards (deck_id, scryfall_id, card_name, quantity, zone, finish) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                deckId, scryfallId, cardName, quantity, zone, finish);
    }

    public void updateDeckCard(long deckId, long cardId, String scryfallId, String cardName, int quantity, String zone,
            String finish) {
        db.update("UPDATE deck_cards SET scryfall_id = ?, card_name = ?, quantity = ?, zone = ?, finish = ? "
                + "WHERE id = ? AND deck_id = ?", scryfallId, cardName, quantity, zone, finish, cardId, deckId);
    }

    public void deleteDeckCard(long deckId, long cardId) {
        db.update("DELETE FROM deck_cards WHERE id = ? AND deck_id = ?", cardId, deckId);
    }

    /** Writes the deck's colours and commander and marks the deck changed. */
    public void updateIdentityAndTouch(long deckId, String colorIdentity, String commanderName) {
        db.update("UPDATE decks SET color_identity = ?, commander_name = ?, updated_at = ?, version = version + 1 "
                + "WHERE id = ?", colorIdentity, commanderName, Instant.now().toString(), deckId);
    }

    /** Replaces a deck's cards. The caller holds the transaction. */
    public void replaceCards(long deckId, DeckText.Lines lines, Catalog catalog) {
        db.update("DELETE FROM deck_cards WHERE deck_id = ?", deckId);
        var cardNames = new ArrayList<String>();
        for (List<CardRef> refs : List.of(lines.commanders(), lines.mainboard(), lines.sideboard())) {
            for (CardRef ref : refs) {
                cardNames.add(ref.name());
            }
        }
        // One catalog query for every line of the deck, then one INSERT statement for the lot.
        var scryfallIds = catalog == null ? java.util.Map.<String, String>of() : catalog.scryfallIdsByNames(cardNames);
        var rows = new ArrayList<Object[]>();
        collectLines(deckId, lines.commanders(), "commander", scryfallIds, rows);
        collectLines(deckId, lines.mainboard(), "mainboard", scryfallIds, rows);
        collectLines(deckId, lines.sideboard(), "sideboard", scryfallIds, rows);
        insertCards(rows);
    }

    private static void collectLines(long deckId, List<CardRef> refs, String zone,
            java.util.Map<String, String> scryfallIds, List<Object[]> rows) {
        for (CardRef ref : refs) {
            rows.add(new Object[] {deckId, scryfallIds.get(Catalog.nameKey(ref.name())), ref.name(), ref.quantity(),
                    zone});
        }
    }

    /** Writes the card lines in as few statements as SQLite allows (its bound-parameter limit is 999). */
    private void insertCards(List<Object[]> rows) {
        final int perStatement = 150; // five parameters a row
        for (int start = 0; start < rows.size(); start += perStatement) {
            int end = Math.min(start + perStatement, rows.size());
            var sql = new StringBuilder("INSERT INTO deck_cards (deck_id, scryfall_id, card_name, quantity, zone) VALUES ");
            var args = new Object[(end - start) * 5];
            for (int row = start; row < end; row++) {
                sql.append(row == start ? "" : ", ").append("(?, ?, ?, ?, ?)");
                System.arraycopy(rows.get(row), 0, args, (row - start) * 5, 5);
            }
            db.update(sql.toString(), args);
        }
    }

    /** One card line of a deck as the server lists it. */
    public record RemoteLine(String scryfallId, String name, int quantity, String zone) {}

    /** A deck of the player's server account, as sync last saw it. */
    public record RemoteDeck(long remoteId, String name, String format, String description, String commanderName,
            String colorIdentity, String updatedAt, List<RemoteLine> lines) {}

    /** The server's updated_at of each synced deck, by server id, and whether the phone changed that deck since. */
    public record SyncedDeck(long localId, long remoteId, String remoteUpdatedAt, boolean changedHere) {}

    public List<SyncedDeck> syncedDecks() {
        return db.query("SELECT id, remote_id, remote_updated_at, version, base_version FROM decks "
                + "WHERE remote_id IS NOT NULL AND deleted = 0 AND origin = 'remote'", row -> new SyncedDeck(row.getLong(1),
                row.getLong(2), row.getString(3), !row.isNull(5) && row.getInt(4) != row.getInt(5)));
    }

    /** The community decks on the phone: server id to the server's updated_at at the last sync. */
    public List<SyncedDeck> syncedCommunityDecks() {
        return db.query("SELECT id, remote_id, remote_updated_at FROM decks WHERE origin = 'community' AND deleted = 0",
                row -> new SyncedDeck(row.getLong(1), row.getLong(2), row.getString(3), false));
    }

    /**
     * Writes another player's public deck over its phone copy, or adds it. A deck of the player's own account is
     * already on the phone as theirs and stays so.
     */
    public void saveCommunityDeck(RemoteDeck remote, String ownerName) {
        Optional<Deck> existing = deckByRemoteId(remote.remoteId());
        if (existing.isPresent() && !"community".equals(existing.get().origin())) {
            return;
        }
        db.transaction(() -> {
            String now = Instant.now().toString();
            long id;
            if (existing.isPresent()) {
                id = existing.get().id();
                db.update("UPDATE decks SET name = ?, format = ?, description = ?, commander_name = ?, color_identity = ?, "
                                + "owner_name = ?, remote_updated_at = ?, deleted = 0, updated_at = ? WHERE id = ?",
                        remote.name(), remote.format(), remote.description(), remote.commanderName(),
                        remote.colorIdentity(), ownerName, remote.updatedAt(), now, id);
            } else {
                id = db.insert("INSERT INTO decks (remote_id, name, format, description, commander_name, color_identity, "
                                + "owner_name, is_public, origin, remote_updated_at, created_at, updated_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, 1, 'community', ?, ?, ?)",
                        remote.remoteId(), remote.name(), remote.format(), remote.description(), remote.commanderName(),
                        remote.colorIdentity(), ownerName, remote.updatedAt(), now, now);
            }
            db.update("DELETE FROM deck_cards WHERE deck_id = ?", id);
            for (RemoteLine line : remote.lines()) {
                db.insert("INSERT INTO deck_cards (deck_id, scryfall_id, card_name, quantity, zone) VALUES (?, ?, ?, ?, ?)",
                        id, line.scryfallId(), line.name(), line.quantity(), line.zone());
            }
        });
    }

    /** Writes a server deck over its phone copy, or adds it. The copy then counts as unchanged since this sync. */
    public long saveRemoteDeck(RemoteDeck remote) {
        long[] id = new long[1];
        db.transaction(() -> {
            String now = Instant.now().toString();
            Optional<Deck> existing = deckByRemoteId(remote.remoteId());
            if (existing.isPresent()) {
                id[0] = existing.get().id();
                db.update("UPDATE decks SET name = ?, format = ?, description = ?, commander_name = ?, color_identity = ?, "
                                + "remote_updated_at = ?, version = version + 1, base_version = version + 1, deleted = 0, origin = 'remote', "
                                + "updated_at = ? WHERE id = ?",
                        remote.name(), remote.format(), remote.description(), remote.commanderName(),
                        remote.colorIdentity(), remote.updatedAt(), now, id[0]);
            } else {
                id[0] = db.insert("INSERT INTO decks (remote_id, name, format, description, commander_name, color_identity, "
                                + "origin, version, base_version, remote_updated_at, created_at, updated_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, 'remote', 1, 1, ?, ?, ?)",
                        remote.remoteId(), remote.name(), remote.format(), remote.description(), remote.commanderName(),
                        remote.colorIdentity(), remote.updatedAt(), now, now);
            }
            db.update("DELETE FROM deck_cards WHERE deck_id = ?", id[0]);
            for (RemoteLine line : remote.lines()) {
                db.insert("INSERT INTO deck_cards (deck_id, scryfall_id, card_name, quantity, zone) VALUES (?, ?, ?, ?, ?)",
                        id[0], line.scryfallId(), line.name(), line.quantity(), line.zone());
            }
        });
        return id[0];
    }

    /** Keeps the phone's edited copy as a deck of its own, unlinked from the server, so neither side's edit is lost. */
    public void detachAsConflict(long localId) {
        db.update("UPDATE decks SET remote_id = NULL, origin = 'local', name = name || ' (conflito)', base_version = NULL "
                + "WHERE id = ?", localId);
    }

    /** The server deleted this deck; the phone stops showing it. */
    public void markDeleted(long localId) {
        db.update("UPDATE decks SET deleted = 1, updated_at = ? WHERE id = ?", Instant.now().toString(), localId);
    }

    /** Ids of every card image the player's decks need, for the image download. */
    public List<String> deckScryfallIds() {
        return db.query("SELECT DISTINCT c.scryfall_id FROM deck_cards c JOIN decks d ON d.id = c.deck_id "
                + "WHERE d.deleted = 0 AND c.scryfall_id IS NOT NULL", row -> row.getString(1));
    }

    /** Gives a phone that has no decks the starter decks, so it can play before it ever reaches the server. */
    public void seedStarterDecks(Catalog catalog) {
        if (db.one("SELECT COUNT(*) FROM decks", row -> row.getInt(1)).orElse(0) > 0) {
            return;
        }
        for (StarterDecks.Starter starter : StarterDecks.OFFLINE) {
            createDeck(starter.name(), starter.format(), "starter", StarterDecks.lines(starter.file()), catalog);
        }
    }

    /** What the engine plays: the deck's lines by name. Forge picks the printing. */
    public DeckSpec deckSpec(long deckId) {
        Deck deck = deck(deckId).orElseThrow();
        var mainboard = new ArrayList<CardRef>();
        var commanders = new ArrayList<CardRef>();
        for (DeckCard card : deckCards(deckId)) {
            var ref = new CardRef(card.cardName(), "", "", card.quantity());
            if ("commander".equals(card.zone())) {
                commanders.add(ref);
            } else if ("mainboard".equals(card.zone())) {
                mainboard.add(ref);
            }
        }
        return new DeckSpec(deck.name(), mainboard, commanders, null);
    }

    // Tables -------------------------------------------------------------------------------------------------------

    public List<Table> openTables() {
        return db.query("SELECT * FROM game_tables WHERE status <> 'closed' ORDER BY updated_at DESC", AppStore::table);
    }

    /** The ids of the matches played on this phone, newest first. */
    public List<String> newestMatches(int limit) {
        return db.query("SELECT match_id FROM matches ORDER BY created_at DESC LIMIT ?", row -> row.getString("match_id"),
                limit);
    }

    /** The decks the player sat down with, the table used last first, each once. */
    public List<Long> lastDecks(int limit) {
        return db.query("SELECT s.deck_id FROM table_seats s JOIN game_tables t ON t.code = s.table_code "
                + "WHERE s.holder = 'person' AND s.deck_id IS NOT NULL "
                + "GROUP BY s.deck_id ORDER BY MAX(t.updated_at) DESC, MAX(t.id) DESC LIMIT ?",
                row -> row.getLong("deck_id"), limit);
    }

    /** What the matches played on this phone add up to. */
    public record Played(int won, int lost, int drawn) {

        /** The experience a match gives, as the server's JdbcMatchJournal counts it. */
        public static final int XP_WON = 120;
        public static final int XP_DRAWN = 70;
        public static final int XP_LOST = 50;

        public long xp() {
            return (long) won * XP_WON + (long) lost * XP_LOST + (long) drawn * XP_DRAWN;
        }
    }

    /** Every finished match on this phone, not only the ones a history lists. The player always sat in seat 0. */
    public Played played() {
        return db.one("SELECT COUNT(CASE WHEN winner_seat = 0 THEN 1 END) AS won, "
                + "COUNT(CASE WHEN winner_seat > 0 THEN 1 END) AS lost, "
                + "COUNT(CASE WHEN winner_seat IS NULL THEN 1 END) AS drawn FROM matches WHERE status = 'finished'",
                row -> new Played(row.getInt("won"), row.getInt("lost"), row.getInt("drawn"))).orElseThrow();
    }

    public Optional<Table> table(String code) {
        return db.one("SELECT * FROM game_tables WHERE code = ?", AppStore::table, code);
    }

    public Table createTable(String name, String format, int maxPlayers, int startingLife, Integer clockSeconds,
            String hostName) {
        String code = newCode();
        db.transaction(() -> {
            String now = Instant.now().toString();
            db.insert("INSERT INTO game_tables (code, name, format, max_players, starting_life, clock_seconds, "
                    + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    code, name, format, maxPlayers, startingLife, clockSeconds, now, now);
            for (int seat = 0; seat < maxPlayers; seat++) {
                db.update("INSERT INTO table_seats (table_code, seat, holder, owner_name) VALUES (?, ?, ?, ?)", code,
                        seat, seat == 0 ? "person" : null, seat == 0 ? hostName : null);
            }
        });
        return table(code).orElseThrow();
    }

    public void touchTable(String code, String status) {
        db.update("UPDATE game_tables SET status = COALESCE(?, status), updated_at = ? WHERE code = ?", status,
                Instant.now().toString(), code);
    }

    public List<SeatRow> seats(String code) {
        return db.query("SELECT * FROM table_seats WHERE table_code = ? ORDER BY seat", row -> new SeatRow(
                row.getInt("seat"), row.getString("holder"), (Long) longOrNull(row, "deck_id"),
                row.getString("bot_level"), row.getString("owner_name")), code);
    }

    public void setSeat(String code, int seat, String holder, Long deckId, String botLevel, String ownerName) {
        db.update("UPDATE table_seats SET holder = ?, deck_id = ?, bot_level = ?, owner_name = ? "
                + "WHERE table_code = ? AND seat = ?", holder, deckId, botLevel, ownerName, code, seat);
        touchTable(code, null);
    }

    // Drafts -------------------------------------------------------------------------------------------------------

    /** The player's pods, the one used last first. */
    public List<DraftRow> drafts() {
        return db.query("SELECT * FROM drafts ORDER BY updated_at DESC LIMIT 20", AppStore::draft);
    }

    public Optional<DraftRow> draft(String code) {
        return db.one("SELECT * FROM drafts WHERE code = ?", AppStore::draft, code);
    }

    public List<DraftSeat> draftSeats(String code) {
        return db.query("SELECT * FROM draft_seats WHERE draft_code = ? ORDER BY seat", row -> new DraftSeat(
                row.getInt("seat"), row.getString("bot_name"), (Long) longOrNull(row, "deck_id"),
                row.getString("build_json")), code);
    }

    public void createDraft(String code, String kind, String setCode, String setName, int seats) {
        db.transaction(() -> {
            db.update("INSERT INTO drafts (code, kind, set_code, set_name, status, updated_at) "
                    + "VALUES (?, ?, ?, ?, 'waiting', ?)", code, kind, setCode, setName, Instant.now().toString());
            for (int seat = 0; seat < seats; seat++) {
                db.update("INSERT INTO draft_seats (draft_code, seat) VALUES (?, ?)", code, seat);
            }
        });
    }

    public void nameDraftBot(String code, int seat, String name) {
        db.update("UPDATE draft_seats SET bot_name = ? WHERE draft_code = ? AND seat = ?", name, code, seat);
    }

    public void saveDraft(String code, String status, String state) {
        db.update("UPDATE drafts SET status = ?, state_json = ?, updated_at = ? WHERE code = ?", status, state,
                Instant.now().toString(), code);
    }

    public void setDraftDeck(String code, int seat, long deckId, String build) {
        db.update("UPDATE draft_seats SET deck_id = ?, build_json = ? WHERE draft_code = ? AND seat = ?", deckId, build,
                code, seat);
    }

    /** Clears a drafted deck for its new cards and gives it its name, format and origin. */
    public void prepareDrafted(long deckId, String name, String format, String origin) {
        db.update("DELETE FROM deck_cards WHERE deck_id = ?", deckId);
        db.update("UPDATE decks SET name = ?, format = ?, origin = CASE origin WHEN 'local' THEN ? ELSE origin END "
                + "WHERE id = ?", name, format, origin, deckId);
    }

    public void addDraftTable(String code, String tableCode) {
        db.update("INSERT INTO draft_tables (draft_code, table_code) VALUES (?, ?)", code, tableCode);
    }

    /** The pod's tables still open, the newest first. */
    public List<Table> draftTables(String code) {
        return db.query("SELECT t.* FROM draft_tables d JOIN game_tables t ON t.code = d.table_code "
                + "WHERE d.draft_code = ? AND t.status <> 'closed' ORDER BY t.id DESC", AppStore::table, code);
    }

    /** Deletes a pod with the decks its bots built, except those of a table still open. The player's deck stays. */
    public void deleteDraft(String code, String botOrigin) {
        db.transaction(() -> {
            String unused = "SELECT d.id FROM decks d JOIN draft_seats s ON s.deck_id = d.id WHERE s.draft_code = ? "
                    + "AND d.origin = ? AND d.id NOT IN (SELECT p.deck_id FROM table_seats p JOIN game_tables t "
                    + "ON t.code = p.table_code WHERE t.status <> 'closed' AND p.deck_id IS NOT NULL)";
            for (long deck : db.query(unused, row -> row.getLong(1), code, botOrigin)) {
                db.update("DELETE FROM deck_cards WHERE deck_id = ?", deck);
                db.update("DELETE FROM decks WHERE id = ?", deck);
            }
            db.update("DELETE FROM draft_tables WHERE draft_code = ?", code);
            db.update("DELETE FROM draft_seats WHERE draft_code = ?", code);
            db.update("DELETE FROM drafts WHERE code = ?", code);
        });
    }

    private static DraftRow draft(SqlDriver.Columns row) {
        return new DraftRow(row.getString("code"), row.getString("kind"), row.getString("set_code"),
                row.getString("set_name"), row.getString("status"), row.getString("state_json"));
    }

    private String newCode() {
        while (true) {
            var code = new StringBuilder("L");
            for (int i = 0; i < 5; i++) {
                code.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
            }
            if (table(code.toString()).isEmpty()) {
                return code.toString();
            }
        }
    }

    // Rows ---------------------------------------------------------------------------------------------------------

    private static Profile profile(SqlDriver.Columns row) {
        return new Profile(row.getString("name"), (Long) longOrNull(row, "remote_user_id"), row.getString("title"),
                row.getString("avatar_icon"), row.getString("avatar_color"), row.getString("default_sleeve"),
                row.getString("default_playmat"), row.getString("card_art_mode"), row.getString("created_at"),
                row.getString("updated_at"));
    }

    private static Deck deck(SqlDriver.Columns row) {
        return new Deck(row.getLong("id"), (Long) longOrNull(row, "remote_id"), row.getString("name"),
                row.getString("format"), row.getString("description"), row.getString("commander_name"),
                row.getString("color_identity"), row.getString("sleeve_style"), row.getString("playmat_style"),
                row.getInt("is_public") != 0, row.getString("origin"), row.getInt("version"),
                row.isNull("base_version") ? null : row.getInt("base_version"), row.getString("created_at"), row.getString("updated_at"),
                row.getString("owner_name"));
    }

    private static DeckCard deckCard(SqlDriver.Columns row) {
        return new DeckCard(row.getLong("id"), row.getLong("deck_id"), row.getString("scryfall_id"),
                row.getString("card_name"), row.getInt("quantity"), row.getString("zone"), row.getString("finish"));
    }

    private static Table table(SqlDriver.Columns row) {
        return new Table(row.getLong("id"), row.getString("code"), row.getString("name"), row.getString("format"),
                row.getInt("max_players"), row.getInt("starting_life"), row.isNull("clock_seconds") ? null : row.getInt("clock_seconds"),
                row.getString("status"), row.getString("created_at"), row.getString("updated_at"));
    }

    static Object longOrNull(SqlDriver.Columns row, String column) {
        return row.isNull(column) ? null : row.getLong(column);
    }
}
