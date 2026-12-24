package com.manaforge.mobile.store;

import com.manaforge.engine.api.PrintingIndex;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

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

    /** A card, or one face of a two-faced card, as printed in another language, by its English name. */
    public record Translation(String name, String printedName, String typeLine, String oracleText) {}

    /** A name a printing carries instead of the card's own ("Pain Box" is Darksteel Forge), and that printing's id. */
    public record Alias(String alias, String name, String scryfallId) {}

    /** A card found by a name search, and the name a printing carries when that is what matched, else null. */
    public record Found(Card card, String alias) {}

    /** An ellipsis as Scryfall ("Things..."), Forge ("Things . . .") or a keyboard ("Things…") writes it. */
    private static final Pattern ELLIPSIS = Pattern.compile("\\s*(?:…|\\.\\s?\\.\\s?\\.)");

    private final Db db;
    private final AtomicLong version = new AtomicLong();
    /**
     * The engine asks for the printing of the cards in play, a few dozen names at most. A small cache in front of the
     * indexed reads beats the two maps of every printing and every name the catalog used to hold at startup.
     */
    private final Map<String, String> printingCache = lru();
    private final Map<String, String> nameCache = lru();

    public Catalog(Db db) {
        this.db = db;
        db.script("CREATE INDEX IF NOT EXISTS cards_scryfall ON cards (scryfall_id);\n"
                + "CREATE INDEX IF NOT EXISTS cards_name_nocase ON cards (name COLLATE NOCASE);\n"
                // The engine's printing lookups: set code and collector number, ignoring case.
                + "CREATE INDEX IF NOT EXISTS cards_printing_nocase ON cards "
                + "(set_code COLLATE NOCASE, collector_number COLLATE NOCASE);\n"
                // Tokens are not cards a deck can hold, so they live apart from `cards`, as on the server.
                + "CREATE TABLE IF NOT EXISTS token_printings (scryfall_id TEXT NOT NULL PRIMARY KEY, "
                + "set_code TEXT NOT NULL, collector_number TEXT NOT NULL, name TEXT NOT NULL, image_art_crop TEXT, "
                + "image_normal TEXT, updated_at TEXT NOT NULL);\n"
                + "CREATE INDEX IF NOT EXISTS token_printings_printing ON token_printings "
                + "(set_code COLLATE NOCASE, collector_number COLLATE NOCASE);\n"
                // Cards in another language, and for each printing the one in it with the same art, as the server
                // pairs them. lang is Scryfall's code ("pt").
                + "CREATE TABLE IF NOT EXISTS card_translations (lang TEXT NOT NULL, lower_name TEXT NOT NULL, "
                + "name TEXT NOT NULL, printed_name TEXT NOT NULL, search_name TEXT NOT NULL, type_line TEXT, "
                + "oracle_text TEXT, PRIMARY KEY (lang, lower_name));\n"
                + "CREATE TABLE IF NOT EXISTS translated_printings (lang TEXT NOT NULL, scryfall_id TEXT NOT NULL, "
                + "translated_id TEXT NOT NULL, PRIMARY KEY (lang, scryfall_id));\n"
                + "CREATE TABLE IF NOT EXISTS card_name_aliases (lower_alias TEXT NOT NULL PRIMARY KEY, "
                + "alias TEXT NOT NULL, name TEXT NOT NULL, scryfall_id TEXT);\n");
    }

    /**
     * Changes whenever printings or tokens were added, for callers that count something derived from the catalog (the
     * missing images, for one) and should not do it again when nothing changed.
     */
    public long version() {
        return version.get();
    }

    private static Map<String, String> lru() {
        return Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                return size() > 512;
            }
        });
    }

    /**
     * The server's catalog also holds cards Forge has a script for but Scryfall has no printing of, such as Arena's
     * rebalanced "A-" cards and "Borg Queen, One Who Is Many": their id is made from the name (UUID v3) and they have
     * no picture. Real Scryfall printings have random UUID v4 ids. Asking Scryfall for a script-only id only answers
     * 404, so image counts and downloads leave these rows out.
     */
    public static boolean isScriptOnly(String scryfallId) {
        if (scryfallId == null || scryfallId.length() != 36 || scryfallId.charAt(14) != '3') {
            return false;
        }
        try {
            return UUID.fromString(scryfallId).version() == 3;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public int tokenCount() {
        return db.one("SELECT COUNT(*) FROM token_printings", row -> row.getInt(1)).orElse(0);
    }

    /**
     * Adds the server's printings the phone lacks, matched by Scryfall id. Rows the phone already has stay as they
     * are. Answers how many were added. Image addresses are left empty: the image cache then asks Scryfall by id.
     * The lookups read the table directly, so there is nothing to rebuild per page.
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
            printingCache.clear();
            nameCache.clear();
            version.incrementAndGet();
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

    /** Replaces the stored token printings with these. */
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
        printingCache.clear();
        version.incrementAndGet();
    }

    /**
     * The server's last catalog id this catalog already holds, written by tools/fill-catalog.mjs when it was built
     * for the APK: 0 for a catalog without the mark. A new install then asks only for what came after it, instead of
     * reading the whole catalog again while the player waits.
     */
    public long bundledServerAfter() {
        boolean marked = db.one("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'catalog_meta'",
                row -> row.getInt(1)).isPresent();
        return !marked ? 0 : db.one("SELECT value FROM catalog_meta WHERE name = 'server_after'",
                row -> Long.parseLong(row.getString(1))).orElse(0L);
    }

    // Other languages ----------------------------------------------------------------------------------------------

    /** Writes these cards over what the phone has of them. */
    public void saveTranslations(String lang, List<Translation> cards) {
        db.transaction(() -> {
            for (Translation card : cards) {
                db.update("INSERT OR REPLACE INTO card_translations (lang, lower_name, name, printed_name, search_name, "
                                + "type_line, oracle_text) VALUES (?, ?, ?, ?, ?, ?, ?)",
                        lang, nameKey(card.name()), card.name(), card.printedName(), plain(card.printedName()),
                        card.typeLine(), card.oracleText());
            }
        });
    }

    /** Writes which printing shows each of these printings in the language, by Scryfall id. */
    public void saveTranslatedPrintings(String lang, Map<String, String> printings) {
        db.transaction(() -> printings.forEach((id, translated) -> db.update(
                "INSERT OR REPLACE INTO translated_printings (lang, scryfall_id, translated_id) VALUES (?, ?, ?)",
                lang, id, translated)));
    }

    /** Every English name with its printed name and type line. */
    public Map<String, List<String>> translatedNames(String lang) {
        var names = new LinkedHashMap<String, List<String>>();
        db.query("SELECT name, printed_name, type_line FROM card_translations WHERE lang = ? ORDER BY lower_name",
                row -> names.put(row.getString(1), List.of(row.getString(2), orEmpty(row.getString(3)))), lang);
        return names;
    }

    /** The cards of these English names that were printed in the language. */
    public List<Translation> translations(String lang, Collection<String> names) {
        var args = new ArrayList<Object>();
        args.add(lang);
        names.stream().map(Catalog::nameKey).distinct().forEach(args::add);
        return db.query("SELECT name, printed_name, type_line, oracle_text FROM card_translations WHERE lang = ? "
                        + "AND lower_name IN (" + String.join(", ", Collections.nCopies(args.size() - 1, "?")) + ")",
                row -> new Translation(row.getString(1), row.getString(2), row.getString(3), row.getString(4)),
                args.toArray());
    }

    /** The printing in the language that shows this one. */
    public Optional<String> translatedPrinting(String lang, String scryfallId) {
        return db.one("SELECT translated_id FROM translated_printings WHERE lang = ? AND scryfall_id = ?",
                row -> row.getString(1), lang, scryfallId);
    }

    /** Every printing that another one shows in the language, for the image downloader. */
    public Map<String, String> translatedPrintings(String lang) {
        var printings = new HashMap<String, String>();
        db.query("SELECT scryfall_id, translated_id FROM translated_printings WHERE lang = ?",
                row -> printings.put(row.getString(1), row.getString(2)), lang);
        return printings;
    }

    /** Replaces the names printings carry instead of the card's own with these. */
    public void replaceAliases(List<Alias> aliases) {
        db.transaction(() -> {
            db.update("DELETE FROM card_name_aliases");
            for (Alias alias : aliases) {
                db.update("INSERT OR IGNORE INTO card_name_aliases (lower_alias, alias, name, scryfall_id) "
                        + "VALUES (?, ?, ?, ?)", plain(alias.alias()), alias.alias(), alias.name(), alias.scryfallId());
            }
        });
    }

    /** The printing that carries this name instead of the card's own, or the card's first printing without it. */
    public Optional<Card> byAlias(String name) {
        Optional<Alias> alias = db.one("SELECT alias, name, scryfall_id FROM card_name_aliases WHERE lower_alias = ?",
                row -> new Alias(row.getString(1), row.getString(2), row.getString(3)), plain(name));
        if (alias.isEmpty()) {
            return Optional.empty();
        }
        Optional<Card> printing = alias.get().scryfallId() == null ? Optional.empty()
                : byScryfallId(alias.get().scryfallId());
        return printing.isPresent() ? printing : findOwnName(alias.get().name());
    }

    /** Lower case without accents, so "magica" finds "Mágica". */
    private static String plain(String text) {
        return Normalizer.normalize(nameKey(text), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
    }

    public int size() {
        return db.one("SELECT COUNT(*) FROM cards", row -> row.getInt(1)).orElse(0);
    }

    public Optional<Card> byScryfallId(String scryfallId) {
        return db.one("SELECT " + COLUMNS + " FROM cards WHERE scryfall_id = ?", Catalog::card, scryfallId);
    }

    public Optional<Card> byId(long id) {
        return db.one("SELECT " + COLUMNS + " FROM cards WHERE id = ?", Catalog::card, id);
    }

    /** The cards with these Scryfall ids, in one query per 400 ids. */
    public Map<String, Card> byScryfallIds(Collection<String> scryfallIds) {
        Map<String, Card> out = new HashMap<>();
        List<String> distinct = new ArrayList<>(new LinkedHashSet<>(scryfallIds));
        distinct.removeIf(id -> id == null || id.isBlank());
        for (int start = 0; start < distinct.size(); start += 400) {
            List<String> chunk = distinct.subList(start, Math.min(start + 400, distinct.size()));
            String placeholders = String.join(", ", Collections.nCopies(chunk.size(), "?"));
            for (Card card : db.query("SELECT " + COLUMNS + " FROM cards WHERE scryfall_id IN (" + placeholders + ")",
                    Catalog::card, chunk.toArray())) {
                out.putIfAbsent(card.scryfallId(), card);
            }
        }
        return out;
    }

    public Optional<Card> byName(String name) {
        return db.one("SELECT " + COLUMNS + " FROM cards WHERE name = ? COLLATE NOCASE ORDER BY id LIMIT 1",
                Catalog::card, name.strip());
    }

    /**
     * The printing to show for a card name, the way the server's CardRepository.findPlayablePrinting picks it: a
     * played card, with an image when one has it, avoiding list-only reprints, and the oldest among those. A name with
     * " // " or "/" matches by its front face.
     */
    public Optional<Card> findPlayablePrinting(String name) {
        String lowerName = name.toLowerCase(Locale.ROOT).strip();
        int split = lowerName.indexOf('/');
        if (split > 0) {
            lowerName = lowerName.substring(0, split).strip();
        }
        return db.one("SELECT " + COLUMNS + " FROM cards WHERE (LOWER(name) = ? OR LOWER(name) LIKE ? ESCAPE '!') "
                        + "AND LOWER(type_line) NOT IN ('card', 'stickers', 'emblem', 'hero') "
                        + "AND LOWER(type_line) NOT LIKE '%token%' "
                        + "ORDER BY CASE WHEN image_normal IS NOT NULL AND image_normal <> '' THEN 0 ELSE 1 END, "
                        + "CASE WHEN LOWER(set_code) IN ('cmb1', 'cmb2', 'mb2', 'unk', 'plst', 'sld') THEN 1 ELSE 0 END, "
                        + "id LIMIT 1",
                Catalog::card, lowerName, likeEscape(lowerName) + " // %");
    }

    /**
     * The printing a deck import means by a name: its own name, the front face of a double-faced card, or a name the
     * printing carries instead.
     */
    public Optional<Card> findForImport(String name) {
        Optional<Card> own = findOwnName(name);
        return own.isPresent() ? own : byAlias(name);
    }

    private Optional<Card> findOwnName(String name) {
        String lowerName = name.toLowerCase(Locale.ROOT).strip();
        String dotted = dotted(lowerName);
        String spaced = spaced(lowerName);
        return db.one("SELECT " + COLUMNS + " FROM cards WHERE LOWER(name) IN (?, ?) "
                        + "OR LOWER(name) LIKE ? ESCAPE '!' OR LOWER(name) LIKE ? ESCAPE '!' "
                        + "ORDER BY CASE WHEN LOWER(type_line) IN ('card', 'stickers', 'emblem', 'hero') THEN 1 ELSE 0 END, id LIMIT 1",
                Catalog::card, dotted, spaced, likeEscape(dotted) + " // %", likeEscape(spaced) + " // %");
    }

    /** The name with Scryfall's ellipsis: "All Good Things . . ." is "All Good Things...". */
    private static String dotted(String name) {
        return ELLIPSIS.matcher(name).replaceAll("...");
    }

    /** The name with Forge's ellipsis: "All Good Things..." is "All Good Things . . .". */
    private static String spaced(String name) {
        return ELLIPSIS.matcher(name).replaceAll(" . . .");
    }

    private static String likeEscape(String text) {
        return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    /**
     * First printings of the cards matching a SQL condition over the alias c, best (rare and mythic) first. Used by
     * the offline Wizard's catalog queries; the condition is always built by OfflineWizard, never from raw input.
     */
    public List<Card> queryFirstPrintings(String where, String orderBy, int limit, Object... args) {
        String sql = "SELECT " + COLUMNS + " FROM cards c "
                + "WHERE c.id = (SELECT MIN(fp.id) FROM cards fp WHERE fp.name = c.name)"
                + (where == null || where.isBlank() ? "" : " AND (" + where + ")")
                + (orderBy == null || orderBy.isBlank() ? "" : " ORDER BY " + orderBy)
                + " LIMIT " + Math.max(1, limit);
        return db.query(sql, Catalog::card, args);
    }

    /** Every printing of the card with this name, oldest row first, for the art picker. */
    public List<Card> printings(String name) {
        return db.query("SELECT " + COLUMNS + " FROM cards WHERE name = ? COLLATE NOCASE ORDER BY id",
                Catalog::card, name.strip());
    }

    /** Cards whose name contains the query, names that start with it first. One printing per name. */
    public List<Card> search(String query, int page, int perPage) {
        return search(query, "", page, perPage).stream().map(Found::card).collect(Collectors.toList());
    }

    /**
     * The same search, which also finds a card by its printed name in lang ("" for English alone) and reads filters
     * such as "t:dragon" (see {@link CardQuery}); filters alone list the most reprinted cards first, as on the server.
     * A card that only a printing's name matches is that printing, with the name.
     */
    public List<Found> search(String query, String lang, int page, int perPage) {
        CardQuery parsed = CardQuery.parse(query.strip());
        String text = searchText(parsed.name());
        var args = new ArrayList<Object>();
        String matching = matching(parsed, text, lang, args);
        String order;
        if (text.isEmpty() && !parsed.conditions().isEmpty()) {
            order = "printed.printings DESC, ";
        } else {
            order = "(name LIKE ?) DESC, ";
            args.add(text + "%");
        }
        args.add(perPage);
        args.add(Math.max(0, page - 1) * perPage);
        List<Card> cards = db.query("SELECT " + COLUMNS + matching + " ORDER BY " + order + "name LIMIT ? OFFSET ?",
                Catalog::card, args.toArray());
        List<Found> found = new ArrayList<>();
        for (Card card : cards) {
            found.add(nameKey(dotted(card.name())).contains(nameKey(dotted(text))) ? new Found(card, null)
                    : matchedPrinting(card, text));
        }
        return found;
    }

    /** The FROM and WHERE that read the first printing of each card a query means, adding their arguments. */
    private static String matching(CardQuery query, String text, String lang, List<Object> args) {
        String named = "";
        if (!text.isEmpty()) {
            named = " WHERE " + NAMED;
            args.addAll(List.of("%" + dotted(text) + "%", "%" + spaced(text) + "%", lang, "%" + plain(text) + "%",
                    "%" + plain(text) + "%", "%" + plain(text) + "%"));
        }
        var sql = new StringBuilder(" FROM cards JOIN (SELECT MIN(id) AS first_id, COUNT(*) AS printings FROM cards")
                .append(named).append(" GROUP BY name) printed ON id = printed.first_id");
        if (!query.conditions().isEmpty()) {
            sql.append(" WHERE LOWER(type_line) NOT IN ('card', 'stickers', 'emblem', 'hero') "
                    + "AND LOWER(type_line) NOT LIKE '%token%'");
            query.conditions().forEach(condition -> sql.append(" AND ").append(condition));
            args.addAll(query.args());
        }
        return sql.toString();
    }

    /** The printing of the card whose own name matched, the shortest name first as the closest to what was typed. */
    private Found matchedPrinting(Card card, String text) {
        return db.one("SELECT a.scryfall_id, a.alias FROM card_name_aliases a JOIN cards c "
                                + "ON c.scryfall_id = a.scryfall_id WHERE c.name = ? AND a.lower_alias LIKE ? "
                                + "ORDER BY LENGTH(a.alias), a.alias LIMIT 1",
                        row -> new Alias(row.getString(2), card.name(), row.getString(1)), card.name(),
                        "%" + plain(text) + "%")
                .flatMap(alias -> byScryfallId(alias.scryfallId()).map(printing -> new Found(printing, alias.alias())))
                .orElseGet(() -> new Found(card, null));
    }

    public int count(String query, String lang) {
        CardQuery parsed = CardQuery.parse(query.strip());
        var args = new ArrayList<Object>();
        String matching = matching(parsed, searchText(parsed.name()), lang, args);
        return db.one("SELECT COUNT(*)" + matching, row -> row.getInt(1), args.toArray()).orElse(0);
    }

    private static final String NAMED = "(name LIKE ? OR name LIKE ? OR name COLLATE NOCASE IN (SELECT t.name FROM card_translations t "
            + "WHERE t.lang = ? AND t.search_name LIKE ?) "
            + "OR name COLLATE NOCASE IN (SELECT a.name FROM card_name_aliases a WHERE a.lower_alias LIKE ?) "
            // The printing itself, for a name that is only one face of the card.
            + "OR name IN (SELECT p.name FROM card_name_aliases a JOIN cards p ON p.scryfall_id = a.scryfall_id "
            + "WHERE a.lower_alias LIKE ?))";

    private static String searchText(String query) {
        return query.strip().replace("%", "").replace("_", "");
    }

    /** All printings with their image addresses, for the image downloader. */
    public List<Card> all() {
        return db.query("SELECT " + COLUMNS + " FROM cards WHERE id IN (SELECT MIN(id) FROM cards GROUP BY name)",
                Catalog::card);
    }

    /**
     * The Scryfall id of every card, one printing per name as {@link #all()} does, without reading the other twenty
     * columns. This is the catalog image count's whole input.
     */
    public List<String> allScryfallIds() {
        return db.query("SELECT scryfall_id FROM cards WHERE id IN (SELECT MIN(id) FROM cards GROUP BY name)",
                row -> row.getString(1));
    }

    /**
     * The first printing's Scryfall id for each of these card names, in one indexed query per 400 names. Seeding the
     * starter decks resolves every line at once instead of one query per card.
     */
    public Map<String, String> scryfallIdsByNames(Collection<String> names) {
        var ids = new HashMap<String, String>();
        var distinct = new ArrayList<String>();
        var seen = new HashSet<String>();
        for (String name : names) {
            if (name != null) {
                String key = nameKey(name);
                if (!key.isEmpty() && seen.add(key)) {
                    distinct.add(name.strip());
                }
            }
        }
        for (int start = 0; start < distinct.size(); start += 400) {
            var chunk = distinct.subList(start, Math.min(start + 400, distinct.size()));
            String placeholders = String.join(", ", Collections.nCopies(chunk.size(), "?"));
            db.query("SELECT name, scryfall_id FROM cards WHERE name COLLATE NOCASE IN (" + placeholders
                            + ") ORDER BY id",
                    row -> {
                        ids.putIfAbsent(nameKey(row.getString(1)), row.getString(2));
                        return null;
                    }, chunk.toArray());
        }
        return ids;
    }

    @Override
    public Optional<String> scryfallId(String setCode, String collectorNumber) {
        if (setCode == null || collectorNumber == null) {
            return Optional.empty();
        }
        String key = key(setCode, collectorNumber);
        String cached = printingCache.get(key);
        if (cached != null) {
            return cached.isEmpty() ? Optional.empty() : Optional.of(cached);
        }
        // Card printings first and tokens after, as the old map's putIfAbsent order had them.
        Optional<String> found = db.one("SELECT scryfall_id FROM cards WHERE set_code COLLATE NOCASE = ? "
                        + "AND collector_number COLLATE NOCASE = ? ORDER BY id LIMIT 1",
                row -> row.getString(1), setCode.strip(), collectorNumber.strip())
                .or(() -> db.one("SELECT scryfall_id FROM token_printings WHERE set_code COLLATE NOCASE = ? "
                                + "AND collector_number COLLATE NOCASE = ? LIMIT 1",
                        row -> row.getString(1), setCode.strip(), collectorNumber.strip()));
        // A miss is remembered too (as ""): the engine asks for the same unknown printing on every frame.
        printingCache.put(key, found.orElse(""));
        return found;
    }

    @Override
    public Optional<String> scryfallIdByName(String name) {
        if (name == null) {
            return Optional.empty();
        }
        String key = nameKey(name);
        String cached = nameCache.get(key);
        if (cached != null) {
            return cached.isEmpty() ? Optional.empty() : Optional.of(cached);
        }
        // Token printings stay out of the name lookup: a token's name ("Soldier") says nothing of its colours or stats.
        Optional<String> found = db.one("SELECT scryfall_id FROM cards WHERE name COLLATE NOCASE = ? ORDER BY id LIMIT 1",
                row -> row.getString(1), name.strip());
        nameCache.put(key, found.orElse(""));
        return found;
    }

    /** The key both name lookups (single and batch) and the callers use, so stripping and case never drift. */
    public static String nameKey(String name) {
        return name == null ? "" : name.strip().toLowerCase(Locale.ROOT);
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
