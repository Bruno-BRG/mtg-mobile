package com.manaforge.mobile.store;

import com.manaforge.engine.api.PrintingIndex;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The card catalog on the phone: the same `cards` table the server imports from Scryfall (one row per printing), in
 * its own SQLite file so an update can swap it whole. It answers card lookups and search, and maps Forge printings to
 * Scryfall ids for the engine, as the server's CardPrintingIndex does.
 */
public final class Catalog implements PrintingIndex {

    /** A card as GET /api/cards/{id} answers it (docs/API.md). */
    public record Card(long id, String scryfallId, String name, String manaCost, double cmc, String typeLine,
            String oracleText, String flavorText, String colors, String colorIdentity, String power,
            String toughness, String loyalty, String rarity, String setCode, String setName,
            String collectorNumber, String artist, String keywords, String imageNormal, String imageArtCrop) {}

    private static final String COLUMNS = "id, scryfall_id, name, mana_cost, cmc, type_line, oracle_text, flavor_text, "
            + "colors, color_identity, power, toughness, loyalty, rarity, set_code, set_name, collector_number, artist, "
            + "keywords, image_normal, image_art_crop";

    /** A printed token card from one of Scryfall's token sets ("tbro" 7 is the Powerstone of The Brothers' War). */
    public record TokenPrinting(String scryfallId, String setCode, String collectorNumber, String name,
            String imageArtCrop, String imageNormal) {}

    private final Db db;
    private volatile Map<String, String> byPrinting = Map.of();
    private volatile Map<String, String> byName = Map.of();

    public Catalog(Db db) {
        this.db = db;
        db.script("CREATE INDEX IF NOT EXISTS cards_scryfall ON cards (scryfall_id);\n"
                + "CREATE INDEX IF NOT EXISTS cards_name_nocase ON cards (name COLLATE NOCASE);\n"
                // Tokens are not cards a deck can hold, so they live apart from `cards`, as on the server.
                + "CREATE TABLE IF NOT EXISTS token_printings (scryfall_id TEXT NOT NULL PRIMARY KEY, "
                + "set_code TEXT NOT NULL, collector_number TEXT NOT NULL, name TEXT NOT NULL, image_art_crop TEXT, "
                + "image_normal TEXT, updated_at TEXT NOT NULL);\n");
        rebuildIndex();
    }

    /** Reloads the printing lookup. Called after a catalog update replaced the file. */
    public void rebuildIndex() {
        var printings = new HashMap<String, String>();
        var names = new HashMap<String, String>();
        db.query("SELECT scryfall_id, name, set_code, collector_number FROM cards ORDER BY id", row -> {
            String id = row.getString(1);
            printings.putIfAbsent(key(row.getString(3), row.getString(4)), id);
            names.putIfAbsent(row.getString(2).strip().toLowerCase(Locale.ROOT), id);
            return null;
        });
        // Token sets have codes of their own ("tbro"), so their printings never shadow a card's. They stay out of the
        // name lookup: a token's name ("Soldier") says nothing of its colours or stats.
        db.query("SELECT scryfall_id, set_code, collector_number FROM token_printings", row -> {
            printings.putIfAbsent(key(row.getString(2), row.getString(3)), row.getString(1));
            return null;
        });
        byPrinting = printings;
        byName = names;
    }

    public int tokenCount() {
        return db.one("SELECT COUNT(*) FROM token_printings", row -> row.getInt(1)).orElse(0);
    }

    /**
     * Adds the server's printings the phone lacks, matched by Scryfall id, and reloads the printing lookup. Rows the
     * phone already has stay as they are. Answers how many were added. Image addresses are left empty: the image cache
     * then asks Scryfall by id.
     */
    public int addPrintings(List<Card> printings) {
        int[] added = {0};
        db.transaction(() -> {
            for (Card card : printings) {
                added[0] += db.update("INSERT OR IGNORE INTO cards (scryfall_id, name, mana_cost, cmc, type_line, "
                                + "oracle_text, flavor_text, colors, color_identity, power, toughness, loyalty, rarity, "
                                + "set_code, set_name, collector_number, artist, keywords) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        card.scryfallId(), card.name(), orEmpty(card.manaCost()), card.cmc(), orEmpty(card.typeLine()),
                        orEmpty(card.oracleText()), card.flavorText(), orEmpty(card.colors()),
                        orEmpty(card.colorIdentity()), card.power(), card.toughness(), card.loyalty(),
                        card.rarity() == null || card.rarity().isBlank() ? "common" : card.rarity(),
                        orEmpty(card.setCode()), orEmpty(card.setName()), orEmpty(card.collectorNumber()),
                        orEmpty(card.artist()), orEmpty(card.keywords()));
            }
        });
        if (added[0] > 0) {
            rebuildIndex();
        }
        return added[0];
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    /** Every printed token's Scryfall id, for the image downloader. */
    public List<String> tokenIds() {
        return db.query("SELECT scryfall_id FROM token_printings ORDER BY set_code, collector_number",
                row -> row.getString(1));
    }

    /** The image address of a printed token, by its Scryfall id. */
    public Optional<String> tokenImage(String scryfallId, String size) {
        return db.one("SELECT image_art_crop, image_normal FROM token_printings WHERE scryfall_id = ?",
                row -> "art_crop".equals(size) ? row.getString(1) : row.getString(2), scryfallId);
    }

    /** Replaces the stored token printings with these, then reloads the printing lookup. */
    public void replaceTokens(List<TokenPrinting> tokens) {
        String now = java.time.Instant.now().toString();
        db.transaction(() -> {
            db.update("DELETE FROM token_printings");
            for (TokenPrinting token : tokens) {
                db.update("INSERT OR IGNORE INTO token_printings (scryfall_id, set_code, collector_number, name, "
                        + "image_art_crop, image_normal, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)", token.scryfallId(),
                        token.setCode(), token.collectorNumber(), token.name(), token.imageArtCrop(),
                        token.imageNormal(), now);
            }
        });
        rebuildIndex();
    }

    public int size() {
        return byPrinting.size();
    }

    public Optional<Card> byScryfallId(String scryfallId) {
        return db.one("SELECT " + COLUMNS + " FROM cards WHERE scryfall_id = ?", Catalog::card, scryfallId);
    }

    public Optional<Card> byName(String name) {
        return db.one("SELECT " + COLUMNS + " FROM cards WHERE name = ? COLLATE NOCASE ORDER BY id LIMIT 1",
                Catalog::card, name.strip());
    }

    /** Cards whose name contains the query, names that start with it first. One printing per name. */
    public List<Card> search(String query, int page, int perPage) {
        String like = "%" + query.strip().replace("%", "").replace("_", "") + "%";
        String starts = query.strip().replace("%", "").replace("_", "") + "%";
        return db.query("SELECT " + COLUMNS + " FROM cards WHERE id IN (SELECT MIN(id) FROM cards WHERE name LIKE ? "
                        + "GROUP BY name) ORDER BY (name LIKE ?) DESC, name LIMIT ? OFFSET ?",
                Catalog::card, like, starts, perPage, Math.max(0, page - 1) * perPage);
    }

    public int count(String query) {
        String like = "%" + query.strip().replace("%", "").replace("_", "") + "%";
        return db.one("SELECT COUNT(DISTINCT name) FROM cards WHERE name LIKE ?", row -> row.getInt(1), like).orElse(0);
    }

    /** All printings with their image addresses, for the image downloader. */
    public List<Card> all() {
        return db.query("SELECT " + COLUMNS + " FROM cards WHERE id IN (SELECT MIN(id) FROM cards GROUP BY name)",
                Catalog::card);
    }

    @Override
    public Optional<String> scryfallId(String setCode, String collectorNumber) {
        if (setCode == null || collectorNumber == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byPrinting.get(key(setCode, collectorNumber)));
    }

    @Override
    public Optional<String> scryfallIdByName(String name) {
        return name == null ? Optional.empty() : Optional.ofNullable(byName.get(name.strip().toLowerCase(Locale.ROOT)));
    }

    private static String key(String setCode, String collectorNumber) {
        return setCode.strip().toLowerCase(Locale.ROOT) + "|" + collectorNumber.strip().toLowerCase(Locale.ROOT);
    }

    private static Card card(SqlDriver.Columns row) {
        return new Card(row.getLong("id"), row.getString("scryfall_id"), row.getString("name"),
                text(row, "mana_cost"), row.getDouble("cmc"), text(row, "type_line"), text(row, "oracle_text"),
                row.getString("flavor_text"), text(row, "colors"), text(row, "color_identity"),
                row.getString("power"), row.getString("toughness"), row.getString("loyalty"), text(row, "rarity"),
                text(row, "set_code"), text(row, "set_name"), text(row, "collector_number"), text(row, "artist"),
                text(row, "keywords"), text(row, "image_normal"), text(row, "image_art_crop"));
    }

    private static String text(SqlDriver.Columns row, String column) {
        String value = row.getString(column);
        return value == null ? "" : value;
    }
}
