package com.manaforge.mobile.server;

import com.google.gson.JsonObject;
import com.manaforge.engine.api.EngineCatalog;
import com.manaforge.engine.api.EngineExceptions;
import com.manaforge.engine.api.EngineTypes.BotLevel;
import com.manaforge.engine.api.EngineTypes.CardRef;
import com.manaforge.engine.api.EngineTypes.DeckLines;
import com.manaforge.engine.api.EngineTypes.DeckSpec;
import com.manaforge.engine.api.EngineTypes.FormatReport;
import com.manaforge.engine.api.EngineTypes.MatchRecord;
import com.manaforge.engine.api.EngineTypes.MatchSpec;
import com.manaforge.engine.api.EngineTypes.MatchView;
import com.manaforge.engine.api.EngineTypes.SeatSpec;
import com.manaforge.engine.api.MatchEngine;
import com.manaforge.engine.api.MatchJournal;
import com.manaforge.engine.tutorial.Tutorial;
import com.manaforge.mobile.decks.DeckListParser;
import com.manaforge.mobile.decks.DeckPower;
import com.manaforge.mobile.decks.DeckProfile;
import com.manaforge.mobile.decks.StarterDecks;
import com.manaforge.mobile.images.ImageCache;
import com.manaforge.mobile.store.AppStore;
import com.manaforge.mobile.store.AppStore.Deck;
import com.manaforge.mobile.store.AppStore.DeckCard;
import com.manaforge.mobile.store.AppStore.SeatRow;
import com.manaforge.mobile.store.AppStore.Table;
import com.manaforge.mobile.store.Catalog;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The ManaForge API (docs/API.md of ../mtg) answered on the phone, without the server: the player's profile, decks,
 * card lookups and images, tables with bots and the match itself, run by the engine in this process.
 *
 * The rules of the boundary are the server's. The phone has one person, who always holds seat 0, and every choice
 * still goes through MatchEngine.submitStep with the revision and prompt id of the pending prompt, so the engine
 * rejects a stale answer (409) and an option it did not offer (422) exactly as it does on the server.
 */
public final class OfflineApi {

    /** The phone's one person. The web UI compares ids; the server's own id is used once the phone has synced. */
    static final long LOCAL_USER_ID = 1;
    /** The setting that keeps the language the page last showed cards in, for the image downloads; "" is English. */
    public static final String CARD_LANGUAGE = "cards.language";
    /** The languages cards are kept in besides English, as on the server. */
    private static final Set<String> CARD_LANGUAGES = Set.of("pt");
    private static final int MAX_TRANSLATIONS = 100;
    /** Community decks belong to other players; the web UI only needs an id that is not the player's. */
    static final long COMMUNITY_USER_ID = 0;
    private static final Duration STREAM_POLL = Duration.ofSeconds(15);
    private static final List<String> FORMATS = List.of("casual", "commander", "standard", "modern", "pauper", "pioneer");
    private static final Set<String> DECK_FORMATS = Set.of(
            "commander", "brawl", "standard", "pioneer", "modern", "pauper", "limited", "casual");
    private static final Set<String> DECK_ZONES = Set.of("mainboard", "commander", "sideboard", "maybeboard");
    private static final Set<String> FINISHES = Set.of(
            "standard", "foil", "gilded", "prismatic", "ghost", "nebula", "borderless");
    private static final List<String> COLOR_ORDER = List.of("W", "U", "B", "R", "G");
    private static final Map<String, String> BOT_NAMES = Map.of(
            "easy", "Apprentice", "medium", "Duelist", "hard", "Veteran", "expert", "Master");

    private record Route(String method, Pattern pattern, Handler handler) {}

    @FunctionalInterface
    private interface Handler {
        Reply handle(Request request, Matcher path) throws IOException;
    }

    private final AppStore store;
    private final Catalog catalog;
    private final ImageCache images;
    private final Engines engines;
    private final MatchJournal journal;
    private final OfflineMatches matches;
    private final OfflineDrafts drafts;
    private final TableEvents events = new TableEvents();
    private final SecureRandom random = new SecureRandom();
    private final List<Route> routes = new ArrayList<>();
    /** Legality per deck version ("id|updated_at"), so listing decks does not re-run Forge's checks each poll. */
    private final Map<String, Map<String, Object>> legalityCache = new ConcurrentHashMap<>();
    /** Bracket estimate per deck version ("id|updated_at"), so the deck list does not re-score every deck each poll. */
    private final Map<String, Map<String, Object>> powerCache = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Map<String, Object>> eldest) {
                    return size() > 500;
                }
            });

    /** The engine and its catalog, which may still be loading Forge's card database. */
    public interface Engines {
        boolean ready();

        MatchEngine engine();

        com.manaforge.engine.api.EngineCatalog catalog();

        String forgeRevision();
    }

    public OfflineApi(AppStore store, Catalog catalog, ImageCache images, Engines engines, MatchJournal journal) {
        this.store = store;
        this.catalog = catalog;
        this.images = images;
        this.engines = engines;
        this.journal = journal;
        this.matches = new OfflineMatches(store, journal, engines);
        this.drafts = new OfflineDrafts(store, catalog, engines);

        get("/api/health", (r, m) -> Reply.ok(health()));
        get("/api/auth/me", (r, m) -> Reply.ok(Map.of("user", user())));
        patch("/api/profile", (r, m) -> profile(r));
        post("/api/auth/logout", (r, m) -> Reply.noContent());

        get("/api/cards/search", (r, m) -> searchCards(r));
        get("/api/cards/image", (r, m) -> cardImageByName(r.param("name", ""), r.param("size", "normal")));
        get("/api/cards/translations", (r, m) -> translations(r));
        get("/api/cards/translations/names", (r, m) -> translatedNames(language(r.param("lang", ""))));
        get("/api/cards/([^/]+)/image", (r, m) -> cardImage(m.group(1), r.param("size", "normal"),
                r.param("lang", "")));
        get("/api/cards/([^/]+)/printings", (r, m) -> printings(m.group(1)));
        get("/api/cards/([^/]+)", (r, m) -> Reply.ok(cardJson(catalog.byScryfallId(m.group(1))
                .orElseThrow(() -> ApiException.notFound("Unknown card.")))));

        get("/api/decks", (r, m) -> Reply.ok(Map.of("decks", "public".equals(r.param("scope", ""))
                ? store.communityDecks().stream().map(this::deckSummary).toList()
                : store.decks().stream().map(this::deckSummary).toList())));
        post("/api/decks", (r, m) -> createDeck(r));
        post("/api/decks/import", (r, m) -> importDeck(r));
        get("/api/decks/wizard/trending", (r, m) -> Reply.ok(List.of()));
        get("/api/decks/wizard/commander", (r, m) -> Reply.ok(
                OfflineWizard.commanderInfo(catalog, parseId(r.param("id", "0")))));
        post("/api/decks/wizard/tune", (r, m) -> Reply.ok(
                OfflineWizard.tuneCommander(catalog, engines.catalog(), engines.ready(), r.json())));
        post("/api/decks/wizard/build", (r, m) -> Reply.ok(
                OfflineWizard.buildCommander(catalog, engines.catalog(), engines.ready(), r.json())));
        get("/api/decks/wizard/constructed/archetypes", (r, m) -> Reply.ok(
                OfflineWizard.archetypes(r.param("format", "standard"))));
        post("/api/decks/wizard/constructed/tune", (r, m) -> Reply.ok(
                OfflineWizard.tuneConstructed(catalog, engines.catalog(), engines.ready(), r.json())));
        post("/api/decks/wizard/constructed/build", (r, m) -> Reply.ok(
                OfflineWizard.buildConstructed(catalog, engines.catalog(), engines.ready(), r.json())));
        get("/api/decks/(\\d+)/profile", (r, m) -> Reply.ok(deckProfile(deck(m.group(1)))));
        get("/api/decks/(\\d+)", (r, m) -> Reply.ok(deckDetail(deck(m.group(1)))));
        post("/api/decks/(\\d+)/copy", (r, m) -> copyDeck(m.group(1)));
        patch("/api/decks/(\\d+)", (r, m) -> updateDeck(m.group(1), r));
        delete("/api/decks/(\\d+)", (r, m) -> deleteDeck(m.group(1)));
        post("/api/decks/(\\d+)/cards", (r, m) -> addDeckCard(m.group(1), r));
        patch("/api/decks/(\\d+)/cards/(\\d+)", (r, m) -> updateDeckCard(m.group(1), m.group(2), r));
        delete("/api/decks/(\\d+)/cards/(\\d+)", (r, m) -> deleteDeckCard(m.group(1), m.group(2)));

        get("/api/tables", (r, m) -> Reply.ok(Map.of("tables",
                store.openTables().stream().filter(table -> !tutorial(table)).map(this::tableSummary).toList())));
        get("/api/tables/stream", (r, m) -> events.stream());
        post("/api/tutorial", (r, m) -> startTutorial());
        get("/api/play", (r, m) -> Reply.ok(quickPlayView()));
        post("/api/play", (r, m) -> quickPlay(Json.number(r.json(), "deck_id")));
        post("/api/tables", (r, m) -> createTable(r));
        get("/api/tables/([A-Z0-9]+)", (r, m) -> Reply.ok(tableState(table(m.group(1)))));
        post("/api/tables/([A-Z0-9]+)/close", (r, m) -> closeTable(table(m.group(1))));
        put("/api/tables/([A-Z0-9]+)/seats/(\\d+)/deck", (r, m) -> seatDeck(table(m.group(1)),
                Integer.parseInt(m.group(2)), r.json()));
        post("/api/tables/([A-Z0-9]+)/seats/(\\d+)/bot", (r, m) -> seatBot(table(m.group(1)),
                Integer.parseInt(m.group(2)), Json.string(r.json(), "level", "medium")));
        delete("/api/tables/([A-Z0-9]+)/seats/(\\d+)", (r, m) -> emptySeat(table(m.group(1)),
                Integer.parseInt(m.group(2))));
        post("/api/tables/([A-Z0-9]+)/start", (r, m) -> start(table(m.group(1))));

        get("/api/tables/([A-Z0-9]+)/match", (r, m) -> Reply.ok(matchEnvelope(currentView(m.group(1)))));
        post("/api/tables/([A-Z0-9]+)/match/choices", (r, m) -> choose(m.group(1), r.json()));
        get("/api/tables/([A-Z0-9]+)/match/options", (r, m) -> options(m.group(1), r));
        post("/api/tables/([A-Z0-9]+)/match/concede", (r, m) -> concede(m.group(1)));
        post("/api/tables/([A-Z0-9]+)/match/emotes", (r, m) -> Reply.noContent());
        get("/api/tables/([A-Z0-9]+)/match/stream", (r, m) -> matchStream(m.group(1), r));

        get("/api/drafts/sets", (r, m) -> drafts.sets());
        get("/api/drafts", (r, m) -> Reply.ok(Map.of("drafts", drafts.list())));
        post("/api/drafts", (r, m) -> drafts.create(r.json()));
        get("/api/drafts/([^/]+)", (r, m) -> drafts.show(m.group(1)));
        post("/api/drafts/([^/]+)/join", (r, m) -> drafts.show(m.group(1)));
        post("/api/drafts/([^/]+)/leave", (r, m) -> drafts.leave(m.group(1)));
        post("/api/drafts/([^/]+)/start", (r, m) -> drafts.start(m.group(1)));
        post("/api/drafts/([^/]+)/picks", (r, m) -> drafts.pick(m.group(1), r.json()));
        get("/api/drafts/([^/]+)/build", (r, m) -> drafts.suggest(m.group(1)));
        put("/api/drafts/([^/]+)/deck", (r, m) -> drafts.saveDeck(m.group(1), r.body()));
        post("/api/drafts/([^/]+)/tables", (r, m) -> {
            Table table = drafts.openTable(m.group(1), r.json(), botLevel(Json.string(r.json(), "level", "medium")));
            events.changed(table.code());
            return Reply.created(Map.of("code", table.code()));
        });

        get("/api/matches", (r, m) -> matches.list());
        get("/api/progress", (r, m) -> matches.progress());
        get("/api/matches/([^/]+)/progress", (r, m) -> matches.progress(m.group(1)));
        get("/api/matches/([^/]+)", (r, m) -> matches.log(m.group(1)));
        get("/api/matches/([^/]+)/export", (r, m) -> matches.export(m.group(1), r.param("format", "")));
        get("/api/matches/([^/]+)/replay", (r, m) -> matches.replay(m.group(1)));
        get("/api/matches/([^/]+)/replay/steps", (r, m) -> matches.steps(m.group(1)));
    }

    /** Answers the request, or empty when no offline route matches it (the caller then answers 503). */
    public Optional<Reply> handle(Request request) throws IOException {
        for (Route route : routes) {
            if (!route.method().equals(request.method())) {
                continue;
            }
            Matcher matcher = route.pattern().matcher(request.path());
            if (matcher.matches()) {
                return Optional.of(route.handler().handle(request, matcher));
            }
        }
        return Optional.empty();
    }

    // Profile and health -------------------------------------------------------------------------------------------

    private Map<String, Object> health() {
        var out = new LinkedHashMap<String, Object>();
        out.put("status", "ok");
        out.put("engine", engines.ready() ? "ready" : "loading");
        out.put("catalog_printings", catalog.size());
        out.put("forge_revision", engines.forgeRevision());
        out.put("mode", "offline");
        return out;
    }

    Map<String, Object> user() {
        AppStore.Profile profile = store.profile();
        var out = new LinkedHashMap<String, Object>();
        out.put("id", LOCAL_USER_ID);
        out.put("name", profile.name());
        out.put("email", "");
        out.put("title", profile.title());
        out.put("avatar_icon", profile.avatarIcon());
        out.put("avatar_color", profile.avatarColor());
        out.put("default_sleeve", profile.defaultSleeve());
        out.put("default_playmat", profile.defaultPlaymat());
        out.put("card_art_mode", profile.cardArtMode());
        out.put("created_at", profile.createdAt());
        out.put("updated_at", profile.updatedAt());
        return out;
    }

    private Reply profile(Request request) {
        JsonObject body = request.json();
        String name = Json.string(body, "name", null);
        if (name != null && !name.isBlank()) {
            store.renameProfile(name.strip(), null);
        }
        return Reply.ok(Map.of("user", user()));
    }

    // Cards --------------------------------------------------------------------------------------------------------

    private Reply searchCards(Request request) {
        String query = request.param("q", "");
        int page = Math.max(1, request.intParam("page", 1));
        int perPage = Math.min(60, Math.max(1, request.intParam("per_page", 24)));
        String lang = request.param("lang", "");
        var data = catalog.search(query, lang, page, perPage).stream().map(OfflineApi::foundJson).toList();
        return Reply.ok(Map.of("data", data, "meta", Map.of("page", page, "per_page", perPage,
                "total", catalog.count(query, lang))));
    }

    /** Every card's name and type line in a language: {"Opt": ["Optar", "Mágica Instantânea"]}. */
    private Reply translatedNames(String lang) {
        Map<String, List<String>> names = catalog.translatedNames(lang);
        // Before the first sync there is nothing to keep for a day.
        return Reply.ok(Map.of("names", names))
                .header("Cache-Control", names.isEmpty() ? "no-store" : "public, max-age=86400");
    }

    private Reply translations(Request request) {
        String lang = language(request.param("lang", ""));
        List<String> names = request.params("name");
        if (names.size() > MAX_TRANSLATIONS) {
            throw ApiException.invalid("name", "Ask for up to " + MAX_TRANSLATIONS + " cards at a time.");
        }
        return Reply.ok(Map.of("data", catalog.translations(lang, names)));
    }

    private static String language(String lang) {
        if (!CARD_LANGUAGES.contains(lang)) {
            throw ApiException.invalid("lang", "Cards are not kept in that language.");
        }
        return lang;
    }

    /** Every printing of one card, for the art picker: docs/API.md answers { data: Card[] }. */
    private Reply printings(String scryfallId) {
        Catalog.Card card = catalog.byScryfallId(scryfallId)
                .orElseThrow(() -> ApiException.notFound("Unknown card."));
        List<Map<String, Object>> data = catalog.printings(card.name()).stream().map(OfflineApi::cardJson)
                .collect(java.util.stream.Collectors.toList());
        return Reply.ok(Map.of("data", data.isEmpty() ? List.of(cardJson(card)) : data));
    }

    /**
     * The image of a card by name, as the server's GET /api/cards/image. The name is matched exactly, ignoring case,
     * or by the front face of a split card ("Fire // Ice").
     */
    private Reply cardImageByName(String name, String size) throws IOException {
        String wanted = name == null ? "" : name.strip();
        if (wanted.isEmpty()) {
            throw ApiException.notFound("Unknown card.");
        }
        Catalog.Card found = cardByName(wanted).orElseThrow(() -> ApiException.notFound("Unknown card."));
        return cardImage(found.scryfallId(), size);
    }

    /** An exact name ignoring case, the card whose front face is that name ("Fire" for "Fire // Ice"), or
     * the printing that carries it instead of the card's own ("Pain Box"). */
    private Optional<Catalog.Card> cardByName(String wanted) {
        Optional<Catalog.Card> exact = catalog.byName(wanted);
        if (exact.isPresent()) {
            return exact;
        }
        int split = wanted.indexOf('/');
        String front = (split > 0 ? wanted.substring(0, split) : wanted).strip();
        String prefix = (front + " // ").toLowerCase(Locale.ROOT);
        for (Catalog.Card card : catalog.search(front, 1, 24)) {
            if (card.name().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                return Optional.of(card);
            }
        }
        return catalog.findForImport(wanted);
    }

    /**
     * A printing's image in the language the page shows cards in: the printing in it with the same art, or the
     * printing itself where there is none or where the phone has no connection to fetch it.
     */
    private Reply cardImage(String scryfallId, String size, String lang) throws IOException {
        if (!lang.isEmpty()) {
            language(lang);
        }
        if ("normal".equals(size) && !lang.equals(store.setting(CARD_LANGUAGE).orElse(""))) {
            store.setSetting(CARD_LANGUAGE, lang);
        }
        if (lang.isEmpty()) {
            return cardImage(scryfallId, size);
        }
        Optional<String> translated = catalog.translatedPrinting(lang, scryfallId);
        if ("large".equals(size)) {
            String id = translated.orElse(scryfallId).toLowerCase(Locale.ROOT);
            if (id.length() < 2) {
                throw ApiException.notFound("Unknown card.");
            }
            return new Reply(302, "text/plain", new byte[0], null, new LinkedHashMap<>())
                    .header("Location", "https://cards.scryfall.io/large/front/" + id.charAt(0) + "/" + id.charAt(1)
                            + "/" + id + ".jpg");
        }
        if (translated.isPresent()) {
            try {
                return cardImage(translated.get(), size);
            } catch (ApiException unavailable) {
                // Not on the phone and not to be had now: the English card is better than none.
            }
        }
        // Kept only for minutes: the translated picture may arrive with the next sync or connection.
        return cardImage(scryfallId, size).header("Cache-Control", "public, max-age=600");
    }

    private Reply cardImage(String scryfallId, String size) throws IOException {
        if (!ImageCache.SIZES.contains(size)) {
            throw ApiException.invalid("size", "Unknown image size.");
        }
        try {
            return Reply.bytes("image/jpeg", images.get(scryfallId, size))
                    .header("Cache-Control", "public, max-age=31536000, immutable");
        } catch (FileNotFoundException e) {
            throw ApiException.notFound("Scryfall has no such image.");
        } catch (ImageCache.Unreachable e) {
            throw new ApiException(502, "Scryfall cannot be reached to download this image.");
        }
    }

    /** A search result: the card, with the name its printing carries when that is what matched. */
    private static Map<String, Object> foundJson(Catalog.Found found) {
        Map<String, Object> out = cardJson(found.card());
        if (found.alias() != null) {
            out.put("flavor_name", found.alias());
        }
        return out;
    }

    static Map<String, Object> cardJson(Catalog.Card card) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", card.id());
        out.put("scryfall_id", card.scryfallId());
        out.put("name", card.name());
        out.put("mana_cost", card.manaCost());
        out.put("cmc", card.cmc());
        out.put("type_line", card.typeLine());
        out.put("oracle_text", card.oracleText());
        out.put("flavor_text", card.flavorText());
        out.put("colors", card.colors());
        out.put("color_identity", card.colorIdentity());
        out.put("power", card.power());
        out.put("toughness", card.toughness());
        out.put("loyalty", card.loyalty());
        out.put("rarity", card.rarity());
        out.put("set_code", card.setCode());
        out.put("set_name", card.setName());
        out.put("collector_number", card.collectorNumber());
        out.put("artist", card.artist());
        out.put("keywords", card.keywords());
        return out;
    }

    /** A card the catalog does not know (an old catalog, a renamed card): its name and nothing else. */
    private static Map<String, Object> unknownCard(DeckCard line) {
        var card = new Catalog.Card(0, line.scryfallId() == null ? "" : line.scryfallId(), line.cardName(), "", 0, "",
                "", null, "", "", null, null, null, "common", "", "", "", "", "", "", "");
        return cardJson(card);
    }

    // Decks --------------------------------------------------------------------------------------------------------

    private Deck deck(String id) {
        try {
            return store.deck(Long.parseLong(id)).orElseThrow(() -> ApiException.notFound("Deck not found."));
        } catch (NumberFormatException e) {
            throw ApiException.notFound("Deck not found.");
        }
    }

    private static long parseId(String raw) {
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** A private local copy, as the server's POST /api/decks/{id}/copy answers. */
    private Reply copyDeck(String id) {
        long sourceId = deck(id).id();
        long copyId = store.copyDeck(sourceId);
        return Reply.created(Map.of("deck", deckJson(store.deck(copyId).orElseThrow())));
    }

    private Reply createDeck(Request request) {
        JsonObject body = request.json();
        String name = requiredText(body, "name", "Give the deck a name.", 100);
        String format = validDeckFormat(Json.string(body, "format", ""));
        String description = description(body, "");
        AppStore.Profile profile = store.profile();
        long id = store.createDeck(name, format, description, profile.defaultSleeve(), profile.defaultPlaymat());
        return Reply.created(Map.of("deck", deckJson(store.deck(id).orElseThrow())));
    }

    private Reply updateDeck(String id, Request request) {
        Deck deck = ownedDeck(id);
        JsonObject body = request.json();
        String name = body.has("name") && !body.get("name").isJsonNull()
                ? requiredText(body, "name", "This field cannot be empty.", 100) : deck.name();
        String format = body.has("format") && !body.get("format").isJsonNull()
                ? validDeckFormat(Json.string(body, "format", "")) : deck.format();
        String description = body.has("description") && !body.get("description").isJsonNull()
                ? description(body, deck.description()) : deck.description();
        boolean isPublic = body.has("is_public") && !body.get("is_public").isJsonNull()
                ? body.get("is_public").getAsBoolean() : deck.isPublic();
        String sleeve = cosmetic(body, "sleeve_style", deck.sleeveStyle());
        String playmat = cosmetic(body, "playmat_style", deck.playmatStyle());
        if (!format.equals(deck.format())) {
            enforceCardRules(deck.id(), format);
        }
        store.updateDeck(deck.id(), name, format, description, isPublic, sleeve, playmat);
        return Reply.ok(Map.of("deck", deckJson(store.deck(deck.id()).orElseThrow())));
    }

    private Reply deleteDeck(String id) {
        Deck deck = ownedDeck(id);
        store.deleteDeck(deck.id());
        return Reply.noContent();
    }

    private Deck ownedDeck(String id) {
        Deck deck = deck(id);
        if (community(deck)) {
            throw new ApiException(403, "Only the owner can change this deck.");
        }
        return deck;
    }

    private Reply importDeck(Request request) {
        JsonObject body = request.json();
        String name = requiredText(body, "name", "Give the deck a name.", 100);
        String format = validDeckFormat(Json.string(body, "format", ""));
        String text = Json.string(body, "text", "");
        if (text == null || text.isBlank()) {
            throw ApiException.invalid("text", "This field cannot be empty.");
        }
        String listFormat = Json.string(body, "list_format", "text");
        listFormat = listFormat == null || listFormat.isBlank() ? "text" : listFormat.strip().toLowerCase(Locale.ROOT);
        if (!DeckListParser.LIST_FORMATS.contains(listFormat)) {
            throw ApiException.invalid("list_format", "Choose a list format ManaForge reads.");
        }
        List<DeckListParser.Line> lines = DeckListParser.parse(text, listFormat);
        if (lines.isEmpty()) {
            throw ApiException.invalid("text", "No cards found. Check that the list matches the chosen list format.");
        }
        Set<String> unresolved = new LinkedHashSet<>();
        List<ResolvedLine> resolved = new ArrayList<>();
        for (DeckListParser.Line line : lines) {
            Optional<Catalog.Card> card = catalog.findForImport(line.name());
            if (card.isEmpty()) {
                unresolved.add(line.name());
            } else {
                resolved.add(new ResolvedLine(line, card.get()));
            }
        }
        // Card rules are checked before the deck is written, so a list that breaks them leaves nothing behind.
        if (!"casual".equals(format) && engines.ready() && engines.catalog() != null) {
            List<CardRef> main = new ArrayList<>();
            List<CardRef> side = new ArrayList<>();
            List<CardRef> commanders = new ArrayList<>();
            for (ResolvedLine r : resolved) {
                CardRef ref = new CardRef(r.card().name(), r.card().setCode(), r.card().collectorNumber(),
                        r.line().quantity());
                if ("commander".equals(r.line().zone())) {
                    commanders.add(ref);
                } else if ("sideboard".equals(r.line().zone())) {
                    side.add(ref);
                } else if ("mainboard".equals(r.line().zone())) {
                    main.add(ref);
                }
            }
            FormatReport report = engines.catalog().formatReport(format, new DeckLines(main, side, commanders));
            if (!report.cardProblems().isEmpty()) {
                throw new ApiException(422, "This change breaks the " + report.format() + " card rules.",
                        Map.of("cards", report.cardProblems()), null);
            }
        }
        AppStore.Profile profile = store.profile();
        long[] deckId = new long[1];
        int[] imported = {0};
        store.db().transaction(() -> {
            deckId[0] = store.createDeck(name, format, "", profile.defaultSleeve(), profile.defaultPlaymat());
            Set<Character> colors = new LinkedHashSet<>();
            String commander = null;
            for (ResolvedLine r : resolved) {
                DeckListParser.Line line = r.line();
                Catalog.Card card = r.card();
                store.insertDeckCard(deckId[0], card.scryfallId(), card.name(), line.quantity(), line.zone(),
                        normalizeFinish(line.finish()));
                imported[0] += line.quantity();
                colors.addAll(colorsOf(card));
                if (commander == null && "commander".equals(line.zone())) {
                    commander = card.name();
                }
            }
            store.updateIdentityAndTouch(deckId[0], orderColors(colors), commander);
        });
        var out = new LinkedHashMap<String, Object>();
        out.put("deck", deckJson(store.deck(deckId[0]).orElseThrow()));
        out.put("imported", imported[0]);
        out.put("unresolved", List.copyOf(unresolved));
        return Reply.created(out);
    }

    private record ResolvedLine(DeckListParser.Line line, Catalog.Card card) {}

    private Reply addDeckCard(String id, Request request) {
        Deck deck = ownedDeck(id);
        JsonObject body = request.json();
        String scryfallId = Json.string(body, "scryfall_id", "");
        if (scryfallId == null || scryfallId.isBlank()) {
            throw ApiException.invalid("scryfall_id", "This field cannot be empty.");
        }
        Catalog.Card card = catalog.byScryfallId(scryfallId)
                .orElseThrow(() -> ApiException.notFound("No card with that id."));
        Integer requestedQty = nullableInt(body, "quantity");
        int quantity = requestedQty == null ? 1 : requestedQty;
        if (quantity < 1 || quantity > 99) {
            throw ApiException.invalid("quantity", "Choose a quantity from 1 to 99.");
        }
        String zone = Json.string(body, "zone", "mainboard");
        zone = zone == null || zone.isBlank() ? "mainboard" : zone;
        if (!DECK_ZONES.contains(zone)) {
            throw ApiException.invalid("zone", "Choose a deck zone ManaForge offers.");
        }
        String finish = validFinish(Json.string(body, "finish", "standard"), "standard");
        String zoneValue = zone;
        String finishValue = finish;
        long[] rowId = new long[1];
        store.db().transaction(() -> {
            Optional<DeckCard> existing = store.findCardInZone(deck.id(), card.scryfallId(), card.name(), zoneValue);
            if (existing.isPresent()) {
                DeckCard row = existing.get();
                int merged = Math.max(1, Math.min(99, row.quantity() + quantity));
                store.updateDeckCard(deck.id(), row.id(), row.scryfallId(), row.cardName(), merged, row.zone(),
                        finishValue);
                rowId[0] = row.id();
            } else {
                rowId[0] = store.insertDeckCard(deck.id(), card.scryfallId(), card.name(), quantity, zoneValue,
                        finishValue);
            }
            enforceCardRules(deck.id(), deck.format());
            syncDeckIdentity(deck.id());
        });
        return Reply.created(Map.of("card", deckCardJson(deck.id(), rowId[0])));
    }

    private Reply updateDeckCard(String id, String cardId, Request request) {
        Deck deck = ownedDeck(id);
        long rowId = parseId(cardId);
        DeckCard row = store.deckCard(deck.id(), rowId)
                .orElseThrow(() -> ApiException.notFound("Card not found in this deck."));
        JsonObject body = request.json();
        String scryfallId = row.scryfallId();
        String cardName = row.cardName();
        if (body.has("scryfall_id") && !body.get("scryfall_id").isJsonNull()) {
            String wanted = Json.string(body, "scryfall_id", "");
            if (wanted != null && !wanted.isBlank() && !wanted.equals(row.scryfallId())) {
                Catalog.Card printing = catalog.byScryfallId(wanted)
                        .orElseThrow(() -> ApiException.notFound("No card with that id."));
                if (!sameCard(row.cardName(), printing.name())) {
                    throw ApiException.invalid("scryfall_id", "Choose another printing of " + row.cardName() + ".");
                }
                scryfallId = printing.scryfallId();
                cardName = printing.name();
            }
        }
        Integer requestedQty = nullableInt(body, "quantity");
        int quantity = requestedQty == null ? row.quantity() : requestedQty;
        if (quantity < 1 || quantity > 99) {
            throw ApiException.invalid("quantity", "Choose a quantity from 1 to 99.");
        }
        String zone = body.has("zone") && !body.get("zone").isJsonNull()
                ? Json.string(body, "zone", row.zone()) : row.zone();
        if (!DECK_ZONES.contains(zone)) {
            throw ApiException.invalid("zone", "Choose a deck zone ManaForge offers.");
        }
        String finish = body.has("finish") && !body.get("finish").isJsonNull()
                ? validFinish(Json.string(body, "finish", ""), normalizeFinish(row.finish()))
                : normalizeFinish(row.finish());
        String scryfallValue = scryfallId;
        String nameValue = cardName;
        store.db().transaction(() -> {
            store.updateDeckCard(deck.id(), row.id(), scryfallValue, nameValue, quantity, zone, finish);
            enforceCardRules(deck.id(), deck.format());
            syncDeckIdentity(deck.id());
        });
        return Reply.ok(Map.of("card", deckCardJson(deck.id(), row.id())));
    }

    private Reply deleteDeckCard(String id, String cardId) {
        Deck deck = ownedDeck(id);
        long rowId = parseId(cardId);
        DeckCard row = store.deckCard(deck.id(), rowId)
                .orElseThrow(() -> ApiException.notFound("Card not found in this deck."));
        store.db().transaction(() -> {
            store.deleteDeckCard(deck.id(), row.id());
            syncDeckIdentity(deck.id());
        });
        return Reply.noContent();
    }

    private DeckProfile deckProfile(Deck deck) {
        List<DeckCard> rows = store.deckCards(deck.id());
        Map<Long, Catalog.Card> resolved = resolveDeckCards(rows);
        return DeckProfile.of(powerEntries(rows, resolved), deck.format());
    }

    private void enforceCardRules(long deckId, String format) {
        if (!DECK_FORMATS.contains(format)) {
            throw ApiException.invalid("format", "Change this deck's format before editing its cards.");
        }
        if ("casual".equals(format) || !engines.ready()) {
            return;
        }
        EngineCatalog engineCatalog = engines.catalog();
        if (engineCatalog == null) {
            return;
        }
        List<DeckCard> rows = store.deckCards(deckId);
        Map<Long, Catalog.Card> resolved = resolveDeckCards(rows);
        FormatReport report = engineCatalog.formatReport(format, deckLines(rows, resolved));
        if (!report.cardProblems().isEmpty()) {
            throw new ApiException(422, "This change breaks the " + report.format() + " card rules.",
                    Map.of("cards", report.cardProblems()), null);
        }
    }

    private void syncDeckIdentity(long deckId) {
        List<DeckCard> rows = store.deckCards(deckId);
        Map<Long, Catalog.Card> resolved = resolveDeckCards(rows);
        Set<Character> colors = new LinkedHashSet<>();
        String commander = null;
        for (DeckCard row : rows) {
            Catalog.Card card = resolved.get(row.id());
            if (card == null) {
                continue;
            }
            colors.addAll(colorsOf(card));
            if (commander == null && "commander".equals(row.zone())) {
                commander = card.name();
            }
        }
        store.updateIdentityAndTouch(deckId, orderColors(colors), commander);
    }

    private Map<String, Object> deckSummary(Deck deck) {
        List<DeckCard> cards = store.deckCards(deck.id());
        Map<Long, Catalog.Card> resolved = resolveDeckCards(cards);
        var out = new LinkedHashMap<String, Object>();
        out.put("deck", deckJson(deck));
        out.put("owner_name", ownerName(deck));
        out.put("total_cards", cards.stream().filter(card -> !"sideboard".equals(card.zone()))
                .mapToInt(DeckCard::quantity).sum());
        out.put("power", powerFor(deck, cards, resolved));
        out.put("cover", cover(cards));
        out.put("legality", legality(deck, cards));
        out.put("value", null);
        return out;
    }

    private Map<String, Object> deckDetail(Deck deck) {
        List<DeckCard> cards = store.deckCards(deck.id());
        Map<Long, Catalog.Card> resolved = resolveDeckCards(cards);
        var lines = new ArrayList<Map<String, Object>>();
        for (DeckCard card : cards) {
            Catalog.Card known = resolved.get(card.id());
            Map<String, Object> cardJson = known == null ? unknownCard(card) : cardJson(known);
            var line = new LinkedHashMap<String, Object>();
            line.put("id", card.id());
            line.put("deck_id", deck.id());
            line.put("card_id", cardJson.get("id"));
            line.put("quantity", card.quantity());
            line.put("zone", card.zone());
            line.put("finish", normalizeFinish(card.finish()));
            line.put("custom_art_seed", null);
            line.put("card", cardJson);
            lines.add(line);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("deck", deckJson(deck));
        out.put("cards", lines);
        out.put("power", powerFor(deck, cards, resolved));
        out.put("owner_name", ownerName(deck));
        out.put("can_edit", !community(deck));
        out.put("legality", legality(deck, cards));
        out.put("value", null);
        out.put("cover", cover(cards));
        return out;
    }

    private Map<String, Object> deckCardJson(long deckId, long cardId) {
        DeckCard card = store.deckCard(deckId, cardId)
                .orElseThrow(() -> ApiException.notFound("Card not found in this deck."));
        Map<Long, Catalog.Card> resolved = resolveDeckCards(List.of(card));
        Catalog.Card known = resolved.get(card.id());
        Map<String, Object> cardJson = known == null ? unknownCard(card) : cardJson(known);
        var line = new LinkedHashMap<String, Object>();
        line.put("id", card.id());
        line.put("deck_id", deckId);
        line.put("card_id", cardJson.get("id"));
        line.put("quantity", card.quantity());
        line.put("zone", card.zone());
        line.put("finish", normalizeFinish(card.finish()));
        line.put("custom_art_seed", null);
        line.put("card", cardJson);
        return line;
    }

    private Map<Long, Catalog.Card> resolveDeckCards(List<DeckCard> cards) {
        List<String> ids = new ArrayList<>();
        for (DeckCard card : cards) {
            if (card.scryfallId() != null && !card.scryfallId().isBlank()) {
                ids.add(card.scryfallId());
            }
        }
        Map<String, Catalog.Card> byId = catalog.byScryfallIds(ids);
        Map<Long, Catalog.Card> out = new HashMap<>();
        Map<String, Optional<Catalog.Card>> byName = new HashMap<>();
        for (DeckCard line : cards) {
            Catalog.Card card = line.scryfallId() == null ? null : byId.get(line.scryfallId());
            if (card == null) {
                card = byName.computeIfAbsent(line.cardName(), catalog::byName).orElse(null);
            }
            if (card != null) {
                out.put(line.id(), card);
            }
        }
        return out;
    }

    private List<DeckPower.Entry> powerEntries(List<DeckCard> cards, Map<Long, Catalog.Card> resolved) {
        List<DeckPower.Entry> entries = new ArrayList<>();
        for (DeckCard line : cards) {
            Catalog.Card card = resolved.get(line.id());
            if (card == null) {
                continue;
            }
            entries.add(new DeckPower.Entry(card, line.quantity(), line.zone()));
        }
        return entries;
    }

    private Map<String, Object> powerFor(Deck deck, List<DeckCard> cards, Map<Long, Catalog.Card> resolved) {
        String key = deck.id() + "|" + deck.updatedAt();
        Map<String, Object> cached = powerCache.get(key);
        if (cached != null) {
            return cached;
        }
        DeckPower power = DeckPower.estimate(powerEntries(cards, resolved));
        var out = new LinkedHashMap<String, Object>();
        out.put("bracket", power.bracket());
        out.put("label", power.label());
        out.put("score", power.score());
        out.put("game_changers", power.gameChangers());
        out.put("combos", power.combos());
        powerCache.put(key, out);
        return out;
    }

    private DeckLines deckLines(List<DeckCard> rows, Map<Long, Catalog.Card> resolved) {
        return new DeckLines(refs(rows, resolved, "mainboard"), refs(rows, resolved, "sideboard"),
                refs(rows, resolved, "commander"));
    }

    private List<CardRef> refs(List<DeckCard> rows, Map<Long, Catalog.Card> resolved, String zone) {
        List<CardRef> out = new ArrayList<>();
        for (DeckCard row : rows) {
            if (!zone.equals(row.zone())) {
                continue;
            }
            Catalog.Card card = resolved.get(row.id());
            out.add(card == null ? new CardRef(row.cardName(), "", "", row.quantity())
                    : new CardRef(card.name(), card.setCode(), card.collectorNumber(), row.quantity()));
        }
        return out;
    }

    static Set<Character> colorsOf(Catalog.Card card) {
        Set<Character> colors = new LinkedHashSet<>();
        String raw = card.colorIdentity() == null ? "" : card.colorIdentity().toUpperCase(Locale.ROOT);
        for (char ch : raw.toCharArray()) {
            if ("WUBRG".indexOf(ch) >= 0) {
                colors.add(ch);
            }
        }
        return colors;
    }

    static String orderColors(Set<Character> colors) {
        StringBuilder out = new StringBuilder();
        for (String color : COLOR_ORDER) {
            if (colors.contains(color.charAt(0))) {
                if (out.length() > 0) {
                    out.append(',');
                }
                out.append(color);
            }
        }
        return out.toString();
    }

    private static boolean sameCard(String currentName, String otherName) {
        String name = currentName == null ? "" : currentName.toLowerCase(Locale.ROOT);
        String other = otherName == null ? "" : otherName.toLowerCase(Locale.ROOT);
        if (name.equals(other)) {
            return true;
        }
        String front = name;
        int split = front.indexOf('/');
        if (split > 0) {
            front = front.substring(0, split).strip();
        }
        return front.equals(other) || other.startsWith(front + " // ");
    }

    private static String normalizeFinish(String finish) {
        if (finish == null || finish.isBlank() || "nonfoil".equalsIgnoreCase(finish)) {
            return "standard";
        }
        return finish;
    }

    private static String validFinish(String finish, String fallback) {
        if (finish == null || finish.isBlank()) {
            return normalizeFinish(fallback);
        }
        String normalized = normalizeFinish(finish);
        if (!FINISHES.contains(normalized)) {
            throw ApiException.invalid("finish", "Choose a card finish ManaForge offers.");
        }
        return normalized;
    }

    private static String validDeckFormat(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid("format", "Choose a deck format ManaForge offers.");
        }
        String format = raw.strip().toLowerCase(Locale.ROOT);
        if (!DECK_FORMATS.contains(format)) {
            throw ApiException.invalid("format", "Choose a deck format ManaForge offers.");
        }
        return format;
    }

    private static String requiredText(JsonObject body, String field, String message, int max) {
        String raw = Json.string(body, field, "");
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, message);
        }
        String value = raw.strip();
        if (value.length() > max) {
            throw ApiException.invalid(field, "This field is too long.");
        }
        return value;
    }

    private static String description(JsonObject body, String fallback) {
        String raw = Json.string(body, "description", fallback);
        if (raw == null) {
            raw = "";
        }
        if (raw.length() > 4000) {
            throw ApiException.invalid("description", "This field is too long.");
        }
        return raw;
    }

    private static String cosmetic(JsonObject body, String field, String fallback) {
        if (!body.has(field) || body.get(field).isJsonNull()) {
            return fallback;
        }
        String raw = Json.string(body, field, "");
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, "This field cannot be empty.");
        }
        String value = raw.strip();
        if (value.length() > 40) {
            throw ApiException.invalid(field, "This field is too long.");
        }
        return value;
    }

    private static Integer nullableInt(JsonObject body, String field) {
        if (!body.has(field) || body.get(field).isJsonNull()) {
            return null;
        }
        Long value = Json.number(body, field);
        return value == null ? null : value.intValue();
    }

    private static boolean community(Deck deck) {
        return "community".equals(deck.origin());
    }

    private String ownerName(Deck deck) {
        if (community(deck)) {
            return deck.ownerName() == null ? "ManaForge" : deck.ownerName();
        }
        return "starter".equals(deck.origin()) ? "ManaForge" : store.profile().name();
    }

    private Map<String, Object> deckJson(Deck deck) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", deck.id());
        out.put("user_id", community(deck) ? COMMUNITY_USER_ID : LOCAL_USER_ID);
        out.put("name", deck.name());
        out.put("format", deck.format());
        out.put("description", deck.description());
        out.put("commander_name", deck.commanderName());
        out.put("color_identity", deck.colorIdentity());
        out.put("sleeve_style", deck.sleeveStyle());
        out.put("playmat_style", deck.playmatStyle());
        out.put("is_public", deck.isPublic());
        out.put("created_at", deck.createdAt());
        out.put("updated_at", deck.updatedAt());
        return out;
    }

    private Map<String, Object> cover(List<DeckCard> cards) {
        DeckCard pick = cards.stream().filter(card -> "commander".equals(card.zone()) && card.scryfallId() != null)
                .findFirst()
                .orElse(cards.stream().filter(card -> card.scryfallId() != null && !isBasic(card.cardName()))
                        .findFirst().orElse(null));
        if (pick == null) {
            return null;
        }
        return Map.of("scryfall_id", pick.scryfallId(), "name", pick.cardName(),
                "is_commander", "commander".equals(pick.zone()));
    }

    private Map<String, Object> legality(Deck deck, List<DeckCard> cards) {
        if ("casual".equals(deck.format())) {
            return Map.of("legal", true, "problems", List.of());
        }
        // Null only while Forge's card database loads, as the server answers.
        if (!engines.ready()) {
            return null;
        }
        String key = deck.id() + "|" + deck.updatedAt();
        Map<String, Object> cached = legalityCache.get(key);
        if (cached != null) {
            return cached;
        }
        try {
            var lines = new com.manaforge.engine.api.EngineTypes.DeckLines(
                    refs(cards, "mainboard"), refs(cards, "sideboard"), refs(cards, "commander"));
            FormatReport report = engines.catalog().formatReport(deck.format(), lines);
            var problems = new ArrayList<String>(report.deckProblems());
            problems.addAll(report.cardProblems());
            Map<String, Object> answer = Map.of("legal", problems.isEmpty(), "problems", problems);
            legalityCache.put(key, answer);
            return answer;
        } catch (RuntimeException e) {
            // Logged, and left unknown for this deck only: one deck Forge cannot check must not fail the whole list.
            System.err.println("Deck " + deck.id() + " legality could not be checked: " + e);
            return null;
        }
    }

    private static List<CardRef> refs(List<DeckCard> cards, String zone) {
        List<CardRef> out = new ArrayList<>();
        for (DeckCard card : cards) {
            if (zone.equals(card.zone())) {
                out.add(new CardRef(card.cardName(), "", "", card.quantity()));
            }
        }
        return out;
    }

    private static boolean isBasic(String name) {
        return List.of("Plains", "Island", "Swamp", "Mountain", "Forest", "Wastes").contains(name);
    }

    // Tables -------------------------------------------------------------------------------------------------------

    /** A match played on this phone, whose log and replay only the phone has. */
    public boolean hasMatch(String matchId) {
        return matches.has(matchId);
    }

    /** True for a pod drafted on the phone: its requests are answered here in both modes. */
    public boolean hasDraft(String code) {
        return drafts.has(code);
    }

    /** The phone's own pods, as GET /api/drafts lists them. */
    public List<Map<String, Object>> localDrafts() {
        return drafts.list();
    }

    /** True for a table made on the phone and not closed: its requests are answered here in both modes. */
    public boolean hasTable(String code) {
        return store.table(code).filter(table -> !"closed".equals(table.status())).isPresent();
    }

    private Table table(String code) {
        return store.table(code).filter(table -> !"closed".equals(table.status()))
                .orElseThrow(() -> ApiException.notFound("Table not found."));
    }

    private Map<String, Object> tableJson(Table table, boolean withSeats) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", table.id());
        out.put("code", table.code());
        out.put("host_user_id", LOCAL_USER_ID);
        out.put("name", table.name());
        out.put("format", table.format());
        out.put("max_players", table.maxPlayers());
        out.put("starting_life", table.startingLife());
        out.put("bracket_min", null);
        out.put("bracket_max", null);
        out.put("max_deck_price", null);
        out.put("clock_seconds", table.clockSeconds());
        out.put("status", table.status());
        if (withSeats) {
            out.put("seats", seatsJson(table));
        }
        out.put("created_at", table.createdAt());
        out.put("updated_at", table.updatedAt());
        return out;
    }

    private List<Map<String, Object>> seatsJson(Table table) {
        var out = new ArrayList<Map<String, Object>>();
        for (SeatRow seat : store.seats(table.code())) {
            var json = new LinkedHashMap<String, Object>();
            boolean bot = "bot".equals(seat.holder());
            Optional<Deck> deck = seat.deckId() == null ? Optional.empty() : store.deck(seat.deckId());
            json.put("seat", seat.seat());
            json.put("user_id", "person".equals(seat.holder()) ? LOCAL_USER_ID : null);
            json.put("deck_id", deck.map(Deck::id).orElse(null));
            json.put("deck_name", deck.map(Deck::name).orElse(null));
            json.put("owner_name", seat.holder() == null ? null
                    : "person".equals(seat.holder()) ? store.profile().name() : seat.ownerName());
            json.put("is_bot", bot);
            json.put("bot_level", bot ? seat.botLevel() : null);
            json.put("sleeve", deck.map(Deck::sleeveStyle).orElse(bot ? "crimson" : null));
            boolean person = "person".equals(seat.holder());
            json.put("avatar_icon", person ? store.profile().avatarIcon() : null);
            json.put("avatar_color", person ? store.profile().avatarColor() : null);
            out.add(json);
        }
        return out;
    }

    private Map<String, Object> tableSummary(Table table) {
        Map<String, Object> out = tableJson(table, true);
        out.put("host_name", store.profile().name());
        return out;
    }

    private Map<String, Object> tableState(Table table) {
        var out = new LinkedHashMap<String, Object>();
        out.put("table", tableJson(table, false));
        out.put("host_user_id", LOCAL_USER_ID);
        out.put("seats", seatsJson(table));
        Optional<MatchRecord> open = journal.findOpenByTable(table.code());
        out.put("match_status", open.map(MatchRecord::status).orElse(null));
        out.put("last_match", open.isPresent() ? null : journal.findLatestByTable(table.code())
                .filter(record -> "finished".equals(record.status()) || "error".equals(record.status()))
                .map(record -> {
                    var last = new LinkedHashMap<String, Object>();
                    last.put("status", record.status());
                    last.put("winner_seat", record.winnerSeat());
                    last.put("winner_name", record.winnerSeat() == null ? null
                            : record.seats().get(record.winnerSeat()).name());
                    return last;
                }).orElse(null));
        // Nobody else can reach a table on the phone, so nobody watches it either.
        out.put("watching", false);
        out.put("watchers", List.of());
        out.put("invite_token", null);
        return out;
    }

    private Reply createTable(Request request) {
        JsonObject body = request.json();
        String name = Json.string(body, "name", "").strip();
        if (name.isEmpty()) {
            throw ApiException.invalid("name", "Give the table a name.");
        }
        String format = Json.string(body, "format", "casual").toLowerCase(Locale.ROOT);
        if (!FORMATS.contains(format)) {
            throw ApiException.invalid("format", "Unknown format.");
        }
        Long players = Json.number(body, "max_players");
        int maxPlayers = players == null ? 2 : players.intValue();
        if (maxPlayers < 2 || maxPlayers > 4) {
            throw ApiException.invalid("max_players", "A table has two to four seats.");
        }
        Long life = Json.number(body, "starting_life");
        int startingLife = life != null ? life.intValue() : startingLife(format);
        Long clock = Json.number(body, "clock_seconds");
        Table table = store.createTable(name, format, maxPlayers, startingLife,
                clock == null || clock <= 0 ? null : clock.intValue(), store.profile().name());
        events.changed(table.code());
        return Reply.created(Map.of("table", tableJson(table, false)));
    }

    private static boolean tutorial(Table table) {
        return Tutorial.FORMAT.equals(table.format());
    }

    /** A table of its own for the tutorial, with its match running. One left open closes. */
    private Reply startTutorial() {
        if (!engines.ready()) {
            throw new ApiException(503, "Forge is still loading its cards. Try again in a few seconds.");
        }
        for (Table old : store.openTables()) {
            if (tutorial(old)) {
                closeTable(old);
            }
        }
        Table table = store.createTable(Tutorial.TABLE_NAME, Tutorial.FORMAT, 2, Tutorial.STARTING_LIFE, null,
                store.profile().name());
        store.setSeat(table.code(), 1, "bot", null, "easy", Tutorial.BOT_NAME);
        start(table);
        return Reply.created(Map.of("table", tableJson(table, false)));
    }

    // Play now -----------------------------------------------------------------------------------------------------

    /** How many decks of each kind are tried: checking one is Forge work, and the first nearly always fits. */
    private static final int TRIED = 10;

    /** The deck the next "Play now" takes. */
    private Map<String, Object> quickPlayView() {
        var out = new LinkedHashMap<String, Object>();
        out.put("deck", quickDeck().map(this::deckSummary).orElse(null));
        return out;
    }

    /** A table against the phone's own bot with its match already running, as the server's QuickPlay makes one. */
    private Reply quickPlay(Long deckId) {
        if (!engines.ready()) {
            throw new ApiException(503, "Forge is still loading its cards. Try again in a few seconds.");
        }
        Deck deck = deckId != null
                ? store.deck(deckId).orElseThrow(() -> ApiException.invalid("deck_id", "Deck not found."))
                : quickDeck().orElseThrow(() -> ApiException.conflict("There is no deck on this device to play."));
        if (!FORMATS.contains(deck.format())) {
            throw ApiException.invalid("deck_id", "The bots on this device do not play this format.");
        }
        Table table = store.createTable(deck.name(), deck.format(), 2, startingLife(deck.format()), null,
                store.profile().name());
        try {
            store.setSeat(table.code(), 0, "person", deck.id(), null, store.profile().name());
            seatBot(table, 1, "medium");
            start(table);
        } catch (RuntimeException ex) {
            // Nobody asked for a table: one whose match did not start must not stay in the lobby.
            closeTable(table);
            throw ex;
        }
        return Reply.created(Map.of("table", tableJson(table, false)));
    }

    /**
     * The deck the player sat down with last; else their own deck, the one they changed last first; else a ready one.
     * A deck that could not start a match today is passed over.
     */
    private Optional<Deck> quickDeck() {
        List<Deck> tried = new ArrayList<>();
        store.lastDecks(TRIED).forEach(id -> store.deck(id).ifPresent(tried::add));
        store.decks().stream().filter(deck -> !"starter".equals(deck.origin())).limit(TRIED).forEach(tried::add);
        for (Deck deck : tried) {
            if (FORMATS.contains(deck.format()) && canStart(deck)) {
                return Optional.of(deck);
            }
        }
        List<Deck> starters = store.starterDecks();
        for (String name : StarterDecks.FIRST) {
            for (Deck deck : starters) {
                if (name.equals(deck.name())) {
                    return Optional.of(deck);
                }
            }
        }
        return starters.stream().findFirst();
    }

    /** Whether a match could start with this deck. True while the cards load, when nothing can be checked. */
    private boolean canStart(Deck deck) {
        if (!engines.ready()) {
            return true;
        }
        Map<String, Object> legality = legality(deck, store.deckCards(deck.id()));
        if (legality == null || !Boolean.TRUE.equals(legality.get("legal"))) {
            return false;
        }
        DeckSpec spec = store.deckSpec(deck.id());
        try {
            engines.catalog().check(List.of(spec, spec));
            return engines.catalog().unresolved(spec).isEmpty();
        } catch (EngineExceptions.UnsupportedDeck unsupported) {
            return false;
        }
    }

    private static int startingLife(String format) {
        return "commander".equals(format) ? 40 : 20;
    }

    private Reply closeTable(Table table) {
        journal.findOpenByTable(table.code()).ifPresent(open -> {
            journal.setStatus(open.matchId(), "abandoned");
            // The abandoned game would otherwise keep its Forge state in the phone's memory until the app restarts.
            if (engines.ready()) {
                engines.engine().release(open.matchId());
            }
        });
        store.touchTable(table.code(), "closed");
        events.changed(table.code());
        return Reply.noContent();
    }

    private void requireNoOpenMatch(Table table) {
        if (journal.findOpenByTable(table.code()).isPresent()) {
            throw ApiException.conflict("A match is open on this table.");
        }
    }

    private SeatRow seat(Table table, int seat) {
        return store.seats(table.code()).stream().filter(row -> row.seat() == seat).findFirst()
                .orElseThrow(() -> ApiException.notFound("Seat not found."));
    }

    private Reply seatDeck(Table table, int seatNumber, JsonObject body) {
        requireNoOpenMatch(table);
        SeatRow seat = seat(table, seatNumber);
        Long deckId = Json.number(body, "deck_id");
        Deck deck = deckId == null ? null : store.deck(deckId)
                .orElseThrow(() -> ApiException.invalid("deck_id", "Deck not found."));
        if (deck != null && !formatFits(table, deck)) {
            throw ApiException.invalid("deck_id", "This deck is not of the table's format.");
        }
        store.setSeat(table.code(), seatNumber, seat.holder(), deck == null ? null : deck.id(), seat.botLevel(),
                seat.ownerName());
        events.changed(table.code());
        return Reply.ok(Map.of("table", tableJson(table, false), "seats", seatsJson(table)));
    }

    private Reply seatBot(Table table, int seatNumber, String level) {
        requireNoOpenMatch(table);
        String lower = botLevel(level);
        SeatRow seat = seat(table, seatNumber);
        if ("person".equals(seat.holder())) {
            throw ApiException.conflict("A person holds this seat.");
        }
        Long deckId = seat.deckId();
        if (deckId == null) {
            deckId = botDeck(table);
        }
        // A bot of a draft pod keeps the name it drafted under; the others are named after their level.
        String name = "bot".equals(seat.holder()) && !BOT_NAMES.containsValue(seat.ownerName())
                ? seat.ownerName() : BOT_NAMES.get(lower);
        store.setSeat(table.code(), seatNumber, "bot", deckId, lower, name);
        events.changed(table.code());
        return Reply.ok(Map.of("table", tableJson(table, false), "seats", seatsJson(table)));
    }

    private static String botLevel(String level) {
        String lower = level.toLowerCase(Locale.ROOT);
        if (!BOT_NAMES.containsKey(lower)) {
            throw ApiException.invalid("level", "Unknown bot level.");
        }
        return lower;
    }

    /**
     * A bot plays what the server's bots play: a community deck or a starter of the table's format, at random. Only
     * when the phone has none of those does it borrow one of the player's own decks.
     */
    private Long botDeck(Table table) {
        List<Deck> fitting = new ArrayList<>(store.communityDecks());
        fitting.addAll(store.starterDecks());
        fitting.removeIf(deck -> !formatFits(table, deck));
        if (fitting.isEmpty()) {
            fitting.addAll(store.decks().stream().filter(deck -> formatFits(table, deck)).toList());
        }
        return fitting.isEmpty() ? null : fitting.get(ThreadLocalRandom.current().nextInt(fitting.size())).id();
    }

    private Reply emptySeat(Table table, int seatNumber) {
        requireNoOpenMatch(table);
        if (seatNumber == 0) {
            throw ApiException.conflict("The host's seat cannot be emptied.");
        }
        seat(table, seatNumber);
        store.setSeat(table.code(), seatNumber, null, null, null, null);
        events.changed(table.code());
        return Reply.ok(Map.of("table", tableJson(table, false), "seats", seatsJson(table)));
    }

    /** Commander tables take Commander decks; other tables take decks of their format, or any non-Commander deck when casual. */
    private static boolean formatFits(Table table, Deck deck) {
        if ("casual".equals(table.format())) {
            return !"commander".equals(deck.format());
        }
        return table.format().equals(deck.format());
    }

    // Match --------------------------------------------------------------------------------------------------------

    private Reply start(Table table) {
        requireNoOpenMatch(table);
        if (!engines.ready()) {
            throw new ApiException(503, "Forge is still loading its cards. Try again in a few seconds.");
        }
        if (tutorial(table)) {
            return start(table, Tutorial.seats(store.profile().name()), Tutorial.SEED);
        }
        var seats = new ArrayList<SeatSpec>();
        for (SeatRow seat : store.seats(table.code())) {
            if (seat.holder() == null || seat.deckId() == null) {
                throw ApiException.invalid("deck_id", "Every seat needs a player and a deck.");
            }
            boolean person = "person".equals(seat.holder());
            seats.add(new SeatSpec(person ? store.profile().name() : seat.ownerName(), person,
                    store.deckSpec(seat.deckId()), person ? null : BotLevel.valueOf(seat.botLevel().toUpperCase(Locale.ROOT))));
        }
        return start(table, seats, random.nextLong());
    }

    private Reply start(Table table, List<SeatSpec> seats, long seed) {
        String matchId = "m_" + Long.toString(System.currentTimeMillis(), 36) + Integer.toString(random.nextInt(1 << 30), 36);
        MatchView view = engines.engine().start(new MatchSpec(matchId, table.code(), seed, seats,
                table.clockSeconds()));
        store.touchTable(table.code(), null);
        events.changed(table.code());
        return Reply.created(Map.of("match", view));
    }

    private MatchView currentView(String code) {
        table(code);
        return journal.findOpenByTable(code).map(open -> engines.engine().view(open.matchId(), 0)).orElse(null);
    }

    private static Map<String, Object> matchEnvelope(MatchView view) {
        var out = new LinkedHashMap<String, Object>();
        out.put("match", view);
        return out;
    }

    private String openMatchId(String code) {
        table(code);
        return journal.findOpenByTable(code).map(MatchRecord::matchId)
                .orElseThrow(() -> ApiException.notFound("No match is open on this table."));
    }

    private Reply choose(String code, JsonObject body) {
        String matchId = openMatchId(code);
        Long revision = Json.number(body, "revision");
        Long promptId = Json.number(body, "prompt_id");
        Long optionId = Json.number(body, "option_id");
        if (revision == null || promptId == null || optionId == null) {
            throw new ApiException(422, "revision, prompt_id and option_id are required.");
        }
        MatchView view = engines.engine().submitStep(matchId, 0, revision, promptId, optionId.intValue());
        if (!"running".equals(view.status())) {
            journal.setStatus(matchId, view.status());
            events.changed(code);
        }
        store.touchTable(code, null);
        return Reply.ok(matchEnvelope(view));
    }

    private Reply options(String code, Request request) {
        String matchId = openMatchId(code);
        long promptId = Long.parseLong(request.param("prompt_id", "-1"));
        return Reply.ok(Map.of("options", engines.engine().searchOptions(matchId, 0, promptId, request.param("q", ""),
                request.intParam("limit", 50))));
    }

    private Reply concede(String code) {
        String matchId = openMatchId(code);
        MatchView view = engines.engine().concede(matchId, 0);
        // A concession may be the move that ends the match (two seats: the other seat wins at once); that is a 200,
        // as on the server. Only a match that was already over has no open record and answers 404.
        journal.setStatus(matchId, view.status());
        events.changed(code);
        store.touchTable(code, null);
        return Reply.ok(matchEnvelope(view));
    }

    /** Sends every frame of the seat's view as it is published, as the server's match stream does. */
    private Reply matchStream(String code, Request request) {
        String matchId = openMatchId(code);
        long since = Long.parseLong(request.param("since", "-1"));
        MatchEngine engine = engines.engine();
        return EventStream.open("match-stream-" + code, out -> {
            MatchView current = engine.view(matchId, 0);
            long frame = current.frame();
            if (current.revision() > since) {
                out.event("match", Json.write(current));
            }
            while (true) {
                Optional<MatchView> next = engine.awaitChange(matchId, 0, frame, STREAM_POLL);
                if (next.isEmpty()) {
                    out.comment("keepalive");
                    continue;
                }
                MatchView view = next.get();
                frame = view.frame();
                out.event("match", Json.write(view));
                if (view.finished() || "error".equals(view.status())) {
                    journal.setStatus(matchId, view.status());
                    events.changed(code);
                    return;
                }
            }
        });
    }

    /** Engine refusals in the server's statuses. */
    static ApiException fromEngine(RuntimeException failure) {
        if (failure instanceof EngineExceptions.StaleChoice) {
            return new ApiException(409, failure.getMessage());
        }
        if (failure instanceof EngineExceptions.IllegalChoice) {
            return new ApiException(422, failure.getMessage());
        }
        if (failure instanceof EngineExceptions.UnsupportedDeck unsupported) {
            return new ApiException(422, failure.getMessage(), null, unsupported.unresolved());
        }
        if (failure instanceof EngineExceptions.EngineUnavailable) {
            return new ApiException(503, failure.getMessage());
        }
        if (failure instanceof EngineExceptions.MatchNotFound) {
            return new ApiException(404, failure.getMessage());
        }
        return null;
    }

    // Routing ------------------------------------------------------------------------------------------------------

    private void get(String path, Handler handler) {
        routes.add(new Route("GET", Pattern.compile(path), handler));
    }

    private void post(String path, Handler handler) {
        routes.add(new Route("POST", Pattern.compile(path), handler));
    }

    private void put(String path, Handler handler) {
        routes.add(new Route("PUT", Pattern.compile(path), handler));
    }

    private void patch(String path, Handler handler) {
        routes.add(new Route("PATCH", Pattern.compile(path), handler));
    }

    private void delete(String path, Handler handler) {
        routes.add(new Route("DELETE", Pattern.compile(path), handler));
    }
}
