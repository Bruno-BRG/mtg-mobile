package com.manaforge.mobile.server;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.manaforge.engine.api.EngineCatalog;
import com.manaforge.engine.api.EngineTypes.BoosterSet;
import com.manaforge.engine.api.EngineTypes.CardRef;
import com.manaforge.engine.api.EngineTypes.PackCard;
import com.manaforge.engine.draft.DraftPod;
import com.manaforge.engine.draft.DraftPod.State;
import com.manaforge.mobile.store.AppStore;
import com.manaforge.mobile.store.AppStore.DraftRow;
import com.manaforge.mobile.store.AppStore.DraftSeat;
import com.manaforge.mobile.store.AppStore.SeatRow;
import com.manaforge.mobile.store.AppStore.Table;
import com.manaforge.mobile.store.Catalog;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Draft and sealed deck on the phone, against bots: the /api/drafts routes of docs/API.md for a pod with one person,
 * who holds seat 0. The packs move by the engine's DraftPod, as on the server. One change at a time: the routes hold
 * this object.
 */
final class OfflineDrafts {

    private static final String FORMAT = "limited";
    /** Decks the bots of a pod built: kept for their tables, never listed as the player's. */
    private static final String BOT_DECK = "draft";
    private static final int LIFE = 20;
    private static final int DECK_SIZE = 40;
    private static final int MAX_LANDS = 60;
    private static final String CODE_LETTERS = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final int CODE_LENGTH = 12;
    private static final List<String> BASIC_LANDS = List.of("Plains", "Island", "Swamp", "Mountain", "Forest");
    /** Some of the names the server's bots take (BotPersonas in mtg), enough for a whole pod. */
    private static final List<String> BOT_NAMES = List.of("Vex Ashwarden", "Mira Stormwhisper", "Old Thorne",
            "Korrin Ironvale", "Sable Nightbloom", "Tamsin Gale", "Brakka Cinderjaw", "Ilyra Moonwell", "Dovran Quill",
            "Grizz Mossback", "Nyssa Duskmantle", "Orrin Blackfen", "Quenna Brightforge", "Sefa Tidecaller");

    /** The deck as the page sends it, and as a seat keeps it: places in the pool, and how many of each basic land. */
    private record Build(String name, List<Integer> main, Map<String, Integer> lands) {}

    private record PickRequest(Integer card, Integer taken) {}

    private record TableRequest(List<Integer> seats) {}

    private final AppStore store;
    private final Catalog catalog;
    private final OfflineApi.Engines engines;
    private final SecureRandom random = new SecureRandom();

    OfflineDrafts(AppStore store, Catalog catalog, OfflineApi.Engines engines) {
        this.store = store;
        this.catalog = catalog;
        this.engines = engines;
    }

    boolean has(String code) {
        return store.draft(code).isPresent();
    }

    Reply sets() {
        return Reply.ok(Map.of("sets", engine().boosterSets(), "solo", true));
    }

    List<Map<String, Object>> list() {
        var out = new ArrayList<Map<String, Object>>();
        for (DraftRow draft : store.drafts()) {
            var json = new LinkedHashMap<String, Object>();
            json.put("code", draft.code());
            json.put("kind", draft.kind());
            json.put("set_name", draft.setName());
            json.put("status", draft.status());
            json.put("people", 1);
            json.put("seats", store.draftSeats(draft.code()).size());
            out.add(json);
        }
        return out;
    }

    synchronized Reply create(JsonObject body) {
        String kind = Json.string(body, "kind", "");
        if (!DraftPod.DRAFT.equals(kind) && !DraftPod.SEALED.equals(kind)) {
            throw ApiException.invalid("kind", "Choose a draft or a sealed event.");
        }
        String setCode = Json.string(body, "set", "");
        BoosterSet set = engine().boosterSets().stream().filter(known -> known.code().equals(setCode)).findFirst()
                .orElseThrow(() -> ApiException.invalid("set", "Choose a set with booster packs."));
        Long seats = Json.number(body, "seats");
        long count = seats == null ? DraftPod.MAX_SEATS : seats;
        if (count < DraftPod.MIN_SEATS || count > DraftPod.MAX_SEATS) {
            throw ApiException.invalid("seats", "A pod has two to eight seats.");
        }
        var code = new StringBuilder();
        for (int i = 0; i < CODE_LENGTH; i++) {
            code.append(CODE_LETTERS.charAt(random.nextInt(CODE_LETTERS.length())));
        }
        store.createDraft(code.toString(), kind, set.code(), set.name(), (int) count);
        return Reply.created(Map.of("draft", view(code.toString())));
    }

    synchronized Reply show(String code) {
        return answer(code);
    }

    synchronized Reply leave(String code) {
        draft(code);
        store.deleteDraft(code, BOT_DECK);
        return Reply.noContent();
    }

    synchronized Reply start(String code) {
        DraftRow draft = draft(code);
        requireStatus(draft, "waiting", "This pod has already started.");
        List<DraftSeat> seats = store.draftSeats(code);
        var bots = new ArrayList<Boolean>();
        for (DraftSeat seat : seats) {
            bots.add(seat.seat() > 0);
        }
        State state = DraftPod.open(engine(), draft.kind(), draft.setCode(), bots, System.currentTimeMillis());
        var names = new ArrayList<>(BOT_NAMES);
        Collections.shuffle(names, random);
        for (int seat = 1; seat < seats.size(); seat++) {
            store.nameDraftBot(code, seat, names.get(seat));
        }
        save(draft, state);
        return answer(code);
    }

    /** taken is how many cards the player had when they chose, so a request sent twice does not take two cards. */
    synchronized Reply pick(String code, JsonObject body) {
        DraftRow draft = draft(code);
        requireStatus(draft, "drafting", "There is no pack to pick from.");
        PickRequest pick = read(body.toString(), PickRequest.class, "card");
        State state = state(draft);
        if (pick.taken() == null || pick.taken() != state.seats().get(0).pool().size()) {
            throw ApiException.conflict("That pick was already made.");
        }
        try {
            save(draft, DraftPod.pick(engine(), state, 0, pick.card() == null ? -1 : pick.card(),
                    System.currentTimeMillis()));
        } catch (IllegalArgumentException refused) {
            throw ApiException.invalid("card", refused.getMessage());
        }
        return answer(code);
    }

    /** The deck a bot would build from the player's pool. Nothing is saved. */
    synchronized Reply suggest(String code) {
        DraftRow draft = draft(code);
        requireStatus(draft, "building", "Finish the draft before you build a deck.");
        Build build = botBuild(state(draft).seats().get(0).pool());
        return Reply.ok(Map.of("build", Map.of("main", build.main(), "lands", build.lands())));
    }

    /** Saves the player's deck. A second one replaces the first. */
    synchronized Reply saveDeck(String code, String body) {
        DraftRow draft = draft(code);
        requireStatus(draft, "building", "Finish the draft before you build a deck.");
        List<PackCard> pool = state(draft).seats().get(0).pool();
        Build build = checked(read(body, Build.class, "main"), pool.size());
        String title = build.name() == null || build.name().isBlank() ? deckName(draft, null) : build.name().strip();
        if (title.length() > 100) {
            throw ApiException.invalid("name", "A deck name has at most 100 characters.");
        }
        saveDeck(draft, store.draftSeats(code).get(0), "local", title, pool, build);
        return answer(code);
    }

    /** A new table for the player and the chosen bots of the pod, each with the deck it drafted. */
    synchronized Table openTable(String code, JsonObject body, String level) {
        DraftRow draft = draft(code);
        requireStatus(draft, "building", "Finish the draft before you play.");
        List<DraftSeat> seats = store.draftSeats(code);
        Long mine = deckOf(seats.get(0));
        if (mine == null) {
            throw ApiException.conflict("Build your deck before you play.");
        }
        List<Integer> asked = read(body.toString(), TableRequest.class, "seats").seats();
        Set<Integer> chosen = asked == null ? Set.of() : new LinkedHashSet<>(asked);
        if (chosen.isEmpty() || chosen.size() > 3
                || chosen.stream().anyMatch(seat -> seat == null || seat < 1 || seat >= seats.size())) {
            throw ApiException.invalid("seats", "Choose one to three opponents from the pod.");
        }
        String host = store.profile().name();
        List<PlayedBot> bots = new ArrayList<>();
        for (DraftSeat seat : seats) {
            if (chosen.contains(seat.seat())) {
                Long deck = deckOf(seat);
                bots.add(new PlayedBot(seat.botName(), deck != null ? deck : botDeck(draft, seat)));
            }
        }
        Table table = store.createTable(draft.setName(), FORMAT, bots.size() + 1, LIFE, null, host);
        store.setSeat(table.code(), 0, "person", mine, null, host);
        for (int i = 0; i < bots.size(); i++) {
            store.setSeat(table.code(), i + 1, "bot", bots.get(i).deck(), level, bots.get(i).name());
        }
        store.addDraftTable(code, table.code());
        return table;
    }

    private record PlayedBot(String name, long deck) {}

    /** A bot builds its deck when the player first plays against it. */
    private long botDeck(DraftRow draft, DraftSeat seat) {
        List<PackCard> pool = state(draft).seats().get(seat.seat()).pool();
        return saveDeck(draft, seat, BOT_DECK, deckName(draft, seat.botName()), pool, botBuild(pool));
    }

    private static String deckName(DraftRow draft, String player) {
        String name = draft.setName() + (DraftPod.SEALED.equals(draft.kind()) ? " sealed" : " draft")
                + (player == null ? "" : " · " + player);
        return name.length() > 100 ? name.substring(0, 100) : name;
    }

    /** The engine's deck, told as places in the pool. */
    private Build botBuild(List<PackCard> pool) {
        var main = new ArrayList<Integer>();
        var lands = new LinkedHashMap<String, Integer>();
        for (CardRef line : engine().limitedDeck(pool).mainboard()) {
            if (BASIC_LANDS.contains(line.name())) {
                lands.merge(line.name(), line.quantity(), Integer::sum);
                continue;
            }
            int left = line.quantity();
            for (int i = 0; i < pool.size() && left > 0; i++) {
                if (!main.contains(i) && pool.get(i).name().equals(line.name())) {
                    main.add(i);
                    left--;
                }
            }
        }
        Collections.sort(main);
        return new Build(null, main, lands);
    }

    private static Build checked(Build build, int poolSize) {
        List<Integer> main = build.main() == null ? new ArrayList<>() : new ArrayList<>(build.main());
        Map<String, Integer> lands = build.lands() == null ? Map.of() : build.lands();
        if (main.stream().anyMatch(place -> place == null || place < 0 || place >= poolSize)
                || new HashSet<>(main).size() != main.size()) {
            throw ApiException.invalid("main", "Choose cards from your pool, each of them once.");
        }
        if (lands.entrySet().stream().anyMatch(land -> !BASIC_LANDS.contains(land.getKey())
                || land.getValue() == null || land.getValue() < 0 || land.getValue() > MAX_LANDS)) {
            throw ApiException.invalid("lands", "Add up to 60 of each basic land.");
        }
        if (main.size() + lands.values().stream().mapToInt(Integer::intValue).sum() < DECK_SIZE) {
            throw ApiException.invalid("main", "A drafted deck has at least 40 cards.");
        }
        Collections.sort(main);
        return new Build(build.name(), main, lands);
    }

    private record Line(Catalog.Card card, String zone) {}

    /** Writes the seat's deck in the printings the packs held; the rest of the pool is its sideboard. */
    private long saveDeck(DraftRow draft, DraftSeat seat, String origin, String name, List<PackCard> pool, Build build) {
        Set<Integer> main = new HashSet<>(build.main());
        List<Catalog.Card> known = records(pool);
        var lines = new LinkedHashMap<Line, Integer>();
        var missing = new ArrayList<String>();
        for (int i = 0; i < pool.size(); i++) {
            if (known.get(i) != null) {
                lines.merge(new Line(known.get(i), main.contains(i) ? "mainboard" : "sideboard"), 1, Integer::sum);
            } else if (main.contains(i)) {
                missing.add(pool.get(i).name());
            }
        }
        build.lands().forEach((land, count) -> {
            Optional<Catalog.Card> card = catalog.findPlayablePrinting(land);
            if (card.isEmpty()) {
                missing.add(land);
            } else if (count > 0) {
                lines.merge(new Line(card.get(), "mainboard"), count, Integer::sum);
            }
        });
        if (!missing.isEmpty()) {
            throw new ApiException(422, "The card catalog does not hold every card of this deck.",
                    Map.of("main", missing), null);
        }
        AppStore.Profile profile = store.profile();
        long[] id = new long[1];
        store.db().transaction(() -> {
            Long old = deckOf(seat);
            id[0] = old != null ? old
                    : store.createDeck(name, FORMAT, "", profile.defaultSleeve(), profile.defaultPlaymat());
            store.prepareDrafted(id[0], name, FORMAT, origin);
            Set<Character> colors = new LinkedHashSet<>();
            lines.forEach((line, count) -> {
                store.insertDeckCard(id[0], line.card().scryfallId(), line.card().name(), count, line.zone(), "standard");
                if ("mainboard".equals(line.zone())) {
                    colors.addAll(OfflineApi.colorsOf(line.card()));
                }
            });
            store.updateIdentityAndTouch(id[0], OfflineApi.orderColors(colors), null);
            store.setDraftDeck(draft.code(), seat.seat(), id[0], Json.write(build));
        });
        return id[0];
    }

    /** The seat's deck, or null while it has none or once the player deleted it. */
    private Long deckOf(DraftSeat seat) {
        return seat.deckId() == null || store.deck(seat.deckId()).isEmpty() ? null : seat.deckId();
    }

    /** The catalog's card for each pool card: the same printing, or another of that name. Null where it has neither. */
    private List<Catalog.Card> records(List<PackCard> pool) {
        var ids = new ArrayList<String>();
        for (PackCard card : pool) {
            ids.add(catalog.scryfallId(card.setCode(), card.collectorNumber())
                    .or(() -> catalog.scryfallIdByName(card.name())).orElse(null));
        }
        Map<String, Catalog.Card> known = catalog.byScryfallIds(ids);
        var cards = new ArrayList<Catalog.Card>();
        ids.forEach(id -> cards.add(id == null ? null : known.get(id)));
        return cards;
    }

    private List<Map<String, Object>> cards(List<PackCard> pool) {
        List<Catalog.Card> known = records(pool);
        var out = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < pool.size(); i++) {
            PackCard card = pool.get(i);
            Catalog.Card record = known.get(i);
            var json = new LinkedHashMap<String, Object>();
            json.put("name", record == null ? card.name() : record.name());
            json.put("set_code", card.setCode());
            json.put("collector_number", card.collectorNumber());
            json.put("scryfall_id", record == null ? null : record.scryfallId());
            json.put("mana_cost", record == null ? "" : record.manaCost());
            json.put("cmc", record == null ? 0 : record.cmc());
            json.put("type_line", record == null ? "" : record.typeLine());
            json.put("colors", record == null ? "" : record.colors());
            json.put("rarity", record == null ? "" : record.rarity());
            out.add(json);
        }
        return out;
    }

    private Reply answer(String code) {
        return Reply.ok(Map.of("draft", view(code)));
    }

    private Map<String, Object> view(String code) {
        DraftRow draft = draft(code);
        State state = state(draft);
        boolean building = "building".equals(draft.status());
        List<DraftSeat> seats = store.draftSeats(code);
        var players = new ArrayList<Map<String, Object>>();
        for (DraftSeat seat : seats) {
            DraftPod.Seat place = state == null ? null : state.seats().get(seat.seat());
            boolean bot = seat.botName() != null;
            var json = new LinkedHashMap<String, Object>();
            json.put("seat", seat.seat());
            json.put("name", seat.seat() == 0 ? store.profile().name() : seat.botName());
            json.put("bot", bot);
            json.put("cards", place == null ? 0 : place.pool().size());
            json.put("packs", place == null ? 0 : place.packs().size());
            json.put("deck_ready", building && (bot || deckOf(seat) != null));
            players.add(json);
        }
        DraftPod.Seat mine = state == null ? null : state.seats().get(0);
        var out = new LinkedHashMap<String, Object>();
        out.put("code", draft.code());
        out.put("kind", draft.kind());
        out.put("set_code", draft.setCode());
        out.put("set_name", draft.setName());
        out.put("status", draft.status());
        out.put("host", true);
        out.put("seat", 0);
        out.put("round", state == null ? 0 : state.round());
        out.put("rounds", DraftPod.SEALED.equals(draft.kind()) ? 0 : DraftPod.ROUNDS);
        out.put("players", players);
        out.put("pack", mine == null || mine.packs().isEmpty() ? List.of() : cards(mine.packs().get(0)));
        out.put("pool", mine == null ? List.of() : cards(mine.pool()));
        // Nobody waits for the player here, so they may take all the time they want.
        out.put("seconds_left", null);
        out.put("deck", built(seats.get(0)));
        out.put("tables", tables(code));
        return out;
    }

    private Map<String, Object> built(DraftSeat mine) {
        Long deck = deckOf(mine);
        if (deck == null || mine.build() == null) {
            return null;
        }
        Build build = Json.read(mine.build(), Build.class);
        return Map.of("id", deck, "name", store.deck(deck).orElseThrow().name(), "main", build.main(),
                "lands", build.lands());
    }

    private List<Map<String, Object>> tables(String code) {
        var out = new ArrayList<Map<String, Object>>();
        for (Table table : store.draftTables(code)) {
            var names = new ArrayList<String>();
            for (SeatRow seat : store.seats(table.code())) {
                names.add(Objects.toString(seat.ownerName(), ""));
            }
            out.add(Map.of("code", table.code(), "status", table.status(), "players", names));
        }
        return out;
    }

    private void save(DraftRow draft, State state) {
        store.saveDraft(draft.code(), state.over() ? "building" : "drafting", Json.write(state));
    }

    private static State state(DraftRow draft) {
        return draft.state() == null ? null : Json.read(draft.state(), State.class);
    }

    private DraftRow draft(String code) {
        return store.draft(code).orElseThrow(() -> ApiException.notFound("Draft not found."));
    }

    private static void requireStatus(DraftRow draft, String status, String message) {
        if (!status.equals(draft.status())) {
            throw ApiException.conflict(message);
        }
    }

    private static <T> T read(String body, Class<T> type, String field) {
        try {
            T value = Json.read(body, type);
            if (value != null) {
                return value;
            }
        } catch (JsonParseException malformed) {
            // Answered below, with the field the request is about.
        }
        throw ApiException.invalid(field, "This request cannot be read.");
    }

    private EngineCatalog engine() {
        if (!engines.ready()) {
            throw new ApiException(503, "Forge is still loading its cards. Try again in a few seconds.");
        }
        return engines.catalog();
    }
}
