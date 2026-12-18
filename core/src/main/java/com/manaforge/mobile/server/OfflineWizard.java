package com.manaforge.mobile.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.manaforge.engine.api.EngineCatalog;
import com.manaforge.engine.api.EngineTypes.CardRef;
import com.manaforge.engine.api.EngineTypes.DeckLines;
import com.manaforge.engine.api.EngineTypes.FormatReport;
import com.manaforge.mobile.decks.CardTags;
import com.manaforge.mobile.decks.DeckPower;
import com.manaforge.mobile.decks.DeckProfile;
import com.manaforge.mobile.store.Catalog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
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

/**
 * The Deck Wizard answered on the phone without a server. Online the server ranks cards from EDHREC and MTGTop8; here
 * there is no network, so the same briefs are built and tuned from the local card catalog by rules text, keeping the
 * same response shapes, role counts, bracket limits and colour identity as the server's controllers.
 */
final class OfflineWizard {

    private static final Set<String> CONSTRUCTED_FORMATS = Set.of("standard", "pioneer", "modern", "pauper", "casual");
    private static final Map<Character, String> BASICS = Map.of(
            'W', "Plains", 'U', "Island", 'B', "Swamp", 'R', "Mountain", 'G', "Forest");
    private static final Set<String> BASIC_NAMES = Set.of(
            "plains", "island", "swamp", "mountain", "forest", "wastes",
            "snow-covered plains", "snow-covered island", "snow-covered swamp", "snow-covered mountain",
            "snow-covered forest");
    private static final List<String> COLOR_ORDER = List.of("W", "U", "B", "R", "G");

    private static final String PLAYABLE_BASE =
            "LOWER(c.type_line) NOT IN ('card', 'stickers', 'emblem', 'hero') "
                    + "AND LOWER(c.type_line) NOT LIKE '%token%' "
                    + "AND LOWER(c.type_line) NOT LIKE '%conspiracy%' "
                    + "AND LOWER(c.type_line) NOT LIKE '%plane %' "
                    + "AND LOWER(c.type_line) NOT LIKE '%scheme%' "
                    + "AND LOWER(c.set_code) NOT IN ('cmb1', 'cmb2', 'mb2', 'unk', 'ugl', 'unh', 'ust', 'und', 'unf')";

    private static final String RARE_FIRST =
            "CASE LOWER(COALESCE(c.rarity, '')) WHEN 'mythic' THEN 0 WHEN 'rare' THEN 1 "
                    + "WHEN 'uncommon' THEN 2 ELSE 3 END, c.id DESC";

    private static final String[][] DEFAULT_THEMES = {
            {"artifacts", "Artifacts"}, {"tokens", "Tokens"}, {"spellslinger", "Spellslinger"}, {"blink", "Blink"},
            {"voltron", "Voltron"}, {"aristocrats", "Aristocrats"}, {"lifegain", "Lifegain"},
            {"landfall", "Landfall"}, {"graveyard", "Graveyard"}, {"counters", "+1/+1 Counters"},
            {"control", "Control"}
    };

    /** Legality answers from Forge, cached per format and card name, as DeckTuner does on the server. */
    private static final Map<String, Boolean> LEGAL_CACHE = new ConcurrentHashMap<>();

    /** Candidate cards for one commander, loaded lazily and kept for the next slider move on the same deck page. */
    private static final Map<String, List<Catalog.Card>> POOL_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<Catalog.Card>> eldest) {
                    return size() > 4;
                }
            });

    private OfflineWizard() {}

    // ---------------------------------------------------------------- commander brief and create

    static Map<String, Object> commanderInfo(Catalog catalog, long cardId) {
        Catalog.Card commander = catalog.byId(cardId)
                .orElseThrow(() -> ApiException.notFound("Commander not found."));
        List<Map<String, Object>> themes = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String id : CardTags.themes(commander)) {
            if (seen.add(id)) {
                themes.add(theme(id, CardTags.theme(id).label()));
            }
        }
        for (String[] fallback : DEFAULT_THEMES) {
            if (seen.add(fallback[0])) {
                themes.add(theme(fallback[0], fallback[1]));
            }
        }
        var out = obj();
        out.put("slug", slug(commander.name()));
        out.put("num_decks", null);
        out.put("rank", null);
        out.put("themes", themes);
        out.put("brackets", new LinkedHashMap<String, Object>());
        out.put("average_lands", null);
        out.put("combos", List.of());
        out.put("available", false);
        return out;
    }

    private static Map<String, Object> theme(String slug, String label) {
        var out = obj();
        out.put("slug", slug);
        out.put("label", label);
        out.put("count", 0);
        return out;
    }

    private static String slug(String name) {
        StringBuilder out = new StringBuilder();
        for (char ch : name.toLowerCase(Locale.ROOT).toCharArray()) {
            if (Character.isLetterOrDigit(ch)) {
                out.append(ch);
            } else if (out.length() > 0 && out.charAt(out.length() - 1) != '-') {
                out.append('-');
            }
        }
        while (out.length() > 0 && out.charAt(out.length() - 1) == '-') {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    static Map<String, Object> buildCommander(Catalog catalog, EngineCatalog engineCatalog, boolean engineReady,
            JsonObject body) {
        long commanderId = longValue(body, "commander_id", 0);
        Catalog.Card commander = catalog.byId(commanderId)
                .orElseThrow(() -> ApiException.notFound("Commander not found."));
        Set<Character> allowed = parseColors(commander.colorIdentity());
        int landTarget = clamp(intValue(body, "land_count", 36), 28, 45);
        int nonlandTarget = 99 - landTarget;
        String pace = string(body, "pace", null);
        int maxCmc = "Aggro".equalsIgnoreCase(pace) ? 4 : "Control".equalsIgnoreCase(pace) ? 6 : 5;
        Set<String> used = new HashSet<>();
        used.add(lower(commander.name()));
        List<BuiltEntry> result = new ArrayList<>();
        DeckProfile plan = DeckProfile.seed(commander, "commander");

        topUpRole(catalog, engineCatalog, engineReady, "Ramp", clamp(intValue(body, "ramp_target", 0), 0, 20),
                allowed, used, maxCmc, plan, result);
        topUpRole(catalog, engineCatalog, engineReady, "Card Draw", clamp(intValue(body, "draw_target", 0), 0, 20),
                allowed, used, maxCmc, plan, result);
        topUpRole(catalog, engineCatalog, engineReady, "Removal", clamp(intValue(body, "removal_target", 0), 0, 18),
                allowed, used, maxCmc, plan, result);
        topUpRole(catalog, engineCatalog, engineReady, "Board Wipes", clamp(intValue(body, "wipe_target", 0), 0, 8),
                allowed, used, maxCmc, plan, result);

        int synergyNeed = Math.max(0, nonlandTarget - result.size());
        if (synergyNeed > 0) {
            String strategy = string(body, "strategy", null);
            if (strategy == null || strategy.isBlank()) {
                List<String> themes = strings(body, "themes");
                if (!themes.isEmpty()) {
                    strategy = themes.get(0);
                }
            }
            fillFromCatalog(catalog, engineCatalog, engineReady, "LOWER(c.type_line) NOT LIKE '%land%' AND c.cmc <= "
                            + maxCmc + " AND (" + strategyPredicate(strategy) + ")", synergyNeed, allowed, used,
                    "Synergy", plan, result);
        }
        int remaining = Math.max(0, nonlandTarget - result.size());
        if (remaining > 0) {
            fillFromCatalog(catalog, engineCatalog, engineReady,
                    "LOWER(c.type_line) NOT LIKE '%land%' AND c.cmc <= " + maxCmc, remaining, allowed, used, "Synergy",
                    plan, result);
        }
        fillFromCatalog(catalog, engineCatalog, engineReady,
                "LOWER(c.type_line) LIKE '%land%' AND LOWER(c.type_line) NOT LIKE '%basic%'",
                Math.min(14, (int) Math.floor(landTarget * 0.4)), allowed, used, "Lands", null, result);
        addBasics(catalog, allowed, result);

        List<Map<String, Object>> entries = new ArrayList<>();
        for (BuiltEntry e : result) {
            entries.add(builtEntry(e));
        }
        var out = obj();
        out.put("entries", entries);
        out.put("source", "catalog");
        out.put("num_decks", null);
        out.put("themes", List.of());
        out.put("combos", List.of());
        out.put("curve", curveOf(result));
        out.put("notes", List.of("EDHREC could not be reached, so this list comes from the local catalog by card text."));
        return out;
    }

    private record BuiltEntry(Catalog.Card card, int quantity, String role, String category, Double synergy,
            Double inclusion, Integer numDecks, boolean gameChanger) {}

    private static Map<String, Object> builtEntry(BuiltEntry e) {
        var out = obj();
        out.put("card", OfflineApi.cardJson(e.card()));
        out.put("quantity", e.quantity());
        out.put("role", e.role());
        out.put("category", e.category());
        out.put("synergy", e.synergy());
        out.put("inclusion", e.inclusion());
        out.put("num_decks", e.numDecks());
        out.put("game_changer", e.gameChanger());
        return out;
    }

    private static void topUpRole(Catalog catalog, EngineCatalog engineCatalog, boolean engineReady, String role,
            int need, Set<Character> allowed, Set<String> used, int maxCmc, DeckProfile plan, List<BuiltEntry> out) {
        if (need <= 0) {
            return;
        }
        fillFromCatalog(catalog, engineCatalog, engineReady, rolePredicate(role, maxCmc), need, allowed, used, role,
                plan, out);
    }

    private static void fillFromCatalog(Catalog catalog, EngineCatalog engineCatalog, boolean engineReady,
            String predicate, int max, Set<Character> allowed, Set<String> used, String role, DeckProfile plan,
            List<BuiltEntry> out) {
        if (max <= 0) {
            return;
        }
        List<Catalog.Card> pool = new ArrayList<>(legalCards(engineCatalog, engineReady, "commander",
                catalog.queryFirstPrintings(PLAYABLE_BASE + " AND (" + predicate + ")", RARE_FIRST, 500)));
        if (plan != null) {
            Map<String, Integer> fit = new HashMap<>();
            pool.sort(Comparator.comparingInt((Catalog.Card c) -> -fit.computeIfAbsent(lower(c.name()), k -> plan.synergy(c))));
        }
        int added = 0;
        for (Catalog.Card card : pool) {
            if (added >= max) {
                break;
            }
            if (!serves(card, role)) {
                continue;
            }
            if (!fitsIdentity(card.colorIdentity(), allowed)) {
                continue;
            }
            if (DeckPower.isGameChanger(card.name()) || DeckPower.isHighBracketOnly(card.name(), card.oracleText())) {
                continue;
            }
            if (!used.add(lower(card.name()))) {
                continue;
            }
            out.add(new BuiltEntry(card, 1, role, "Catalog", null, null, null, false));
            added++;
        }
    }

    private static void addBasics(Catalog catalog, Set<Character> allowed, List<BuiltEntry> out) {
        int basicsNeeded = Math.max(0, 99 - out.stream().mapToInt(BuiltEntry::quantity).sum());
        if (basicsNeeded == 0) {
            return;
        }
        List<String> basicNames = new ArrayList<>();
        if (allowed.isEmpty()) {
            basicNames.add("Wastes");
        } else {
            List<Character> sorted = new ArrayList<>(allowed);
            Collections.sort(sorted);
            for (Character c : sorted) {
                basicNames.add(BASICS.get(c));
            }
        }
        Map<String, Integer> pips = new HashMap<>();
        for (BuiltEntry e : out) {
            String cost = e.card().manaCost() == null ? "" : e.card().manaCost().toUpperCase(Locale.ROOT);
            for (char ch : cost.toCharArray()) {
                String basic = BASICS.get(ch);
                if (basic != null) {
                    pips.merge(basic, 1, Integer::sum);
                }
            }
        }
        int totalPips = 0;
        for (String name : basicNames) {
            totalPips += pips.getOrDefault(name, 1);
        }
        int left = basicsNeeded;
        for (int i = 0; i < basicNames.size(); i++) {
            String basicName = basicNames.get(i);
            int qty = i == basicNames.size() - 1
                    ? left
                    : Math.max(1, (int) Math.round(basicsNeeded * (double) pips.getOrDefault(basicName, 1) / totalPips));
            qty = Math.min(qty, left);
            left -= qty;
            if (qty <= 0) {
                continue;
            }
            Optional<Catalog.Card> basic = catalog.findPlayablePrinting(basicName);
            if (basic.isPresent()) {
                out.add(new BuiltEntry(basic.get(), qty, "Lands", "Basic lands", null, null, null, false));
            }
        }
    }

    private static Map<String, Integer> curveOf(List<BuiltEntry> entries) {
        Map<String, Integer> curve = new LinkedHashMap<>();
        for (String k : List.of("0", "1", "2", "3", "4", "5", "6", "7+")) {
            curve.put(k, 0);
        }
        for (BuiltEntry e : entries) {
            if (lower(e.card().typeLine()).contains("land")) {
                continue;
            }
            int mv = (int) Math.round(e.card().cmc());
            curve.merge(mv >= 7 ? "7+" : String.valueOf(Math.max(0, mv)), e.quantity(), Integer::sum);
        }
        return curve;
    }

    // ---------------------------------------------------------------- commander tune

    private static final class Held {
        final Catalog.Card card;
        int quantity;
        final String role;
        double score;
        final boolean basic;

        Held(Catalog.Card card, int quantity, String role, double score) {
            this.card = card;
            this.quantity = quantity;
            this.role = role;
            this.score = score;
            this.basic = BASIC_NAMES.contains(lower(card.name()));
        }
    }

    private static final class PoolCard {
        final Catalog.Card card;
        final String role;
        final double synergy;
        final double score;

        PoolCard(Catalog.Card card, String role, double synergy, double score) {
            this.card = card;
            this.role = role;
            this.synergy = synergy;
            this.score = score;
        }
    }

    static Map<String, Object> tuneCommander(Catalog catalog, EngineCatalog engineCatalog, boolean engineReady,
            JsonObject body) {
        long commanderId = longValue(body, "commander_id", 0);
        Catalog.Card commander = catalog.byId(commanderId)
                .orElseThrow(() -> ApiException.notFound("Commander not found."));
        int bracket = clamp(intValue(body, "bracket", 3), 1, 5);
        List<String> themes = strings(body, "themes");
        Integer lean = nullableInt(body, "lean");
        String pace = string(body, "pace", null);
        String winPlan = string(body, "win_plan", null);
        String style = string(body, "style", null);
        Integer reqLands = nullableInt(body, "lands");
        Integer reqRamp = nullableInt(body, "ramp");
        Integer reqDraw = nullableInt(body, "draw");
        Integer reqRemoval = nullableInt(body, "removal");
        Integer reqWipes = nullableInt(body, "wipes");

        Map<String, Held> deck = new LinkedHashMap<>();
        List<DeckPower.Entry> entries = new ArrayList<>();
        entries.add(new DeckPower.Entry(commander, 1, "commander"));
        JsonArray cards = body.has("cards") && body.get("cards").isJsonArray() ? body.getAsJsonArray("cards") : null;
        if (cards != null) {
            for (JsonElement el : cards) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject tc = el.getAsJsonObject();
                Long cardId = Json.number(tc, "card_id");
                Long qty = Json.number(tc, "quantity");
                if (cardId == null || qty == null || qty <= 0) {
                    continue;
                }
                Optional<Catalog.Card> found = catalog.byId(cardId);
                if (found.isEmpty()) {
                    continue;
                }
                Catalog.Card card = found.get();
                String key = lower(card.name());
                Held existing = deck.get(key);
                if (existing != null) {
                    existing.quantity += qty.intValue();
                } else {
                    deck.put(key, new Held(card, qty.intValue(), roleOf(card), 0.0));
                }
                entries.add(new DeckPower.Entry(card, qty.intValue(), "mainboard"));
            }
        }
        DeckProfile plan = deck.isEmpty() ? DeckProfile.seed(commander, "commander")
                : DeckProfile.of(entries, "commander");
        Set<Character> allowed = parseColors(commander.colorIdentity());

        List<Map<String, Object>> adds = new ArrayList<>();
        List<Map<String, Object>> removes = new ArrayList<>();

        // The deck page asks for the baseline counts first, without any goal: no candidate pool is needed for it.
        boolean baseline = lean == null && pace == null && winPlan == null && style == null
                && reqLands == null && reqRamp == null && reqDraw == null && reqRemoval == null && reqWipes == null;
        if (baseline) {
            return tuneCommanderResponse(adds, removes, roleCounts(deck), offlineScores(plan, deck),
                    gameChangersIn(deck), "catalog");
        }

        List<PoolCard> pool = scoredPool(catalog, commander, allowed, plan, themes, bracket,
                lean == null ? 50 : lean, pace, winPlan, style, engineCatalog, engineReady);
        Map<String, PoolCard> byName = new HashMap<>();
        for (PoolCard pc : pool) {
            byName.put(lower(pc.card.name()), pc);
        }
        for (Map.Entry<String, Held> e : deck.entrySet()) {
            PoolCard pc = byName.get(e.getKey());
            e.getValue().score = pc == null ? -0.5 : pc.score;
        }

        Map<String, Map<String, Object>> addMap = new LinkedHashMap<>();
        Map<String, Map<String, Object>> removeMap = new LinkedHashMap<>();
        Set<String> addedKeys = new HashSet<>();
        Set<String> removedKeys = new HashSet<>();
        int[] gcCount = {gameChangersIn(deck)};
        int gcCap = bracket <= 2 ? 0 : bracket == 3 ? 3 : 99;

        java.util.function.BiFunction<java.util.function.Predicate<Held>, String, Boolean> removeWeakest =
                (pred, reason) -> {
                    Held worst = null;
                    for (Held h : deck.values()) {
                        if (h.quantity <= 0 || addedKeys.contains(lower(h.card.name())) || !pred.test(h)) {
                            continue;
                        }
                        if (worst == null || h.score < worst.score || (h.basic && !worst.basic)) {
                            worst = h;
                        }
                    }
                    if (worst == null) {
                        return false;
                    }
                    worst.quantity--;
                    String key = lower(worst.card.name());
                    removedKeys.add(key);
                    Map<String, Object> prev = removeMap.get(key);
                    int qty = prev == null ? 1 : ((Integer) prev.get("quantity")) + 1;
                    var removal = obj();
                    removal.put("card_id", worst.card.id());
                    removal.put("name", worst.card.name());
                    removal.put("quantity", qty);
                    removal.put("role", worst.role);
                    removal.put("reason", prev == null ? reason : prev.get("reason"));
                    removeMap.put(key, removal);
                    if (DeckPower.isGameChanger(worst.card.name())) {
                        gcCount[0]--;
                    }
                    return true;
                };

        java.util.function.BiFunction<java.util.function.Predicate<PoolCard>, String, Boolean> addBest =
                (pred, reason) -> {
                    for (PoolCard c : pool) {
                        String key = lower(c.card.name());
                        Held held = deck.get(key);
                        if ((held != null && held.quantity > 0) || addedKeys.contains(key) || removedKeys.contains(key)) {
                            continue;
                        }
                        if (!pred.test(c)) {
                            continue;
                        }
                        boolean gc = DeckPower.isGameChanger(c.card.name());
                        if (gc && gcCount[0] >= gcCap) {
                            continue;
                        }
                        if (bracket <= 3
                                && DeckPower.isHighBracketOnly(c.card.name(), c.card.oracleText())) {
                            continue;
                        }
                        if (gc) {
                            gcCount[0]++;
                        }
                        addedKeys.add(key);
                        addMap.put(key, tuneAdd(c.card, 1, c.role, reason, c.synergy, gc));
                        return true;
                    }
                    return false;
                };

        // 1. Bracket: drop what the bracket does not allow, or bring in Game Changers when it opens up.
        while (gcCount[0] > gcCap
                && removeWeakest.apply(h -> DeckPower.isGameChanger(h.card.name()),
                        "Over the bracket's Game Changer limit")) {
        }
        if (bracket <= 3) {
            while (removeWeakest.apply(h -> DeckPower.isHighBracketOnly(h.card.name(), h.card.oracleText()),
                    "Mass land denial and extra turns are above bracket " + bracket)) {
            }
        } else {
            int want = bracket == 5 ? 8 : 4;
            for (int i = 0; i < want; i++) {
                if (!addBest.apply(c -> DeckPower.isGameChanger(c.card.name()) && c.score > 0.1,
                        "Game Changer the bracket now allows")) {
                    break;
                }
            }
        }

        // 2. Roles.
        Map<String, Integer> requested = new LinkedHashMap<>();
        if (reqRamp != null) {
            requested.put("Ramp", reqRamp);
        }
        if (reqDraw != null) {
            requested.put("Card Draw", reqDraw);
        }
        if (reqRemoval != null) {
            requested.put("Removal", reqRemoval);
        }
        if (reqWipes != null) {
            requested.put("Board Wipes", reqWipes);
        }
        int landsWanted = reqLands != null ? clamp(reqLands, 20, 60) : landCount(deck, addMap);
        int room = Math.max(0, deck.values().stream().mapToInt(h -> h.quantity).sum() - landsWanted);
        Map<String, Integer> targets = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> r : requested.entrySet()) {
            int capped = Math.min(clamp(r.getValue(), 0, 30), room);
            targets.put(r.getKey(), capped);
            room -= capped;
        }
        for (Map.Entry<String, Integer> t : targets.entrySet()) {
            String role = t.getKey();
            int have = roleCount(deck, addMap, role);
            int delta = t.getValue() - have;
            for (int i = 0; i < delta; i++) {
                if (!addBest.apply(c -> role.equals(c.role) && !CardTags.isLand(c.card),
                        "More " + role.toLowerCase(Locale.ROOT))) {
                    Set<String> used = new HashSet<>(deck.keySet());
                    used.addAll(addedKeys);
                    used.addAll(removedKeys);
                    Optional<PoolCard> extra = catalogRolePick(catalog, engineCatalog, engineReady, role, allowed, used, 6);
                    if (extra.isEmpty()) {
                        break;
                    }
                    Catalog.Card card = extra.get().card;
                    String key = lower(card.name());
                    addedKeys.add(key);
                    addMap.put(key, tuneAdd(card, 1, role, "More " + role.toLowerCase(Locale.ROOT), null, false));
                }
            }
            for (int i = 0; i < -delta; i++) {
                if (!removeWeakest.apply(h -> role.equals(h.role), "Fewer " + role.toLowerCase(Locale.ROOT))) {
                    break;
                }
            }
        }

        // 3. Lands: nonbasics from the pool first, then basics; cut basics before nonbasics.
        if (reqLands != null) {
            int have = landCount(deck, addMap);
            int delta = clamp(reqLands, 20, 60) - have;
            for (int i = 0; i < delta; i++) {
                boolean ok = i % 2 == 0 && addBest.apply(c -> CardTags.isLand(c.card)
                        && !BASIC_NAMES.contains(lower(c.card.name())) && c.score > 0.15, "More lands");
                if (!ok) {
                    addBasic(catalog, allowed, deck, addMap, addedKeys);
                }
            }
            for (int i = 0; i < -delta; i++) {
                if (!removeWeakest.apply(h -> h.basic, "Fewer lands")
                        && !removeWeakest.apply(h -> "Lands".equals(h.role), "Fewer lands")) {
                    break;
                }
            }
        }

        // 4. Keep the count.
        int net = addMap.values().stream().mapToInt(m -> (Integer) m.get("quantity")).sum()
                - removeMap.values().stream().mapToInt(m -> (Integer) m.get("quantity")).sum();
        Set<String> touched = new HashSet<>(targets.keySet());
        for (int i = 0; i < net; i++) {
            if (!removeWeakest.apply(h -> "Synergy".equals(h.role) && !h.basic, "Makes room")
                    && !removeWeakest.apply(h -> !"Lands".equals(h.role) && !touched.contains(h.role), "Makes room")
                    && !removeWeakest.apply(h -> !"Lands".equals(h.role), "Makes room")) {
                break;
            }
        }
        for (int i = 0; i < -net; i++) {
            if (!addBest.apply(c -> !CardTags.isLand(c.card) && !touched.contains(c.role),
                    "Best remaining card for the deck")) {
                break;
            }
        }

        adds.addAll(addMap.values());
        removes.addAll(removeMap.values());
        Map<String, Integer> current = new LinkedHashMap<>();
        for (String r : List.of("Ramp", "Card Draw", "Removal", "Board Wipes", "Synergy")) {
            current.put(r, roleCount(deck, Map.of(), r));
        }
        current.put("Lands", landCount(deck, Map.of()));
        double synergySum = 0;
        int listed = 0;
        for (Held h : deck.values()) {
            if (h.quantity <= 0) {
                continue;
            }
            PoolCard pc = byName.get(lower(h.card.name()));
            if (pc != null && !h.basic) {
                synergySum += Math.max(0, pc.synergy);
                listed++;
            }
        }
        Map<String, Double> scores = new LinkedHashMap<>();
        scores.put("synergy", listed == 0 ? 0 : synergySum / listed);
        scores.put("edhrec_share", deck.isEmpty() ? 0 : (double) listed / deck.size());
        return tuneCommanderResponse(adds, removes, current, scores, gameChangersIn(deck), "catalog");
    }

    private static Map<String, Object> tuneCommanderResponse(List<Map<String, Object>> adds,
            List<Map<String, Object>> removes, Map<String, Integer> current, Map<String, Double> scores,
            int gameChangers, String source) {
        var out = obj();
        out.put("adds", adds);
        out.put("removes", removes);
        out.put("current", current);
        out.put("scores", scores);
        out.put("game_changers", gameChangers);
        out.put("source", source);
        return out;
    }

    private static Map<String, Object> tuneAdd(Catalog.Card card, int quantity, String role, String reason,
            Double synergy, boolean gameChanger) {
        var out = obj();
        out.put("card", OfflineApi.cardJson(card));
        out.put("quantity", quantity);
        out.put("role", role);
        out.put("reason", reason);
        out.put("synergy", synergy);
        out.put("inclusion", null);
        out.put("game_changer", gameChanger);
        return out;
    }

    private static Map<String, Integer> roleCounts(Map<String, Held> deck) {
        Map<String, Integer> current = new LinkedHashMap<>();
        for (String r : List.of("Ramp", "Card Draw", "Removal", "Board Wipes", "Synergy")) {
            current.put(r, roleCount(deck, Map.of(), r));
        }
        current.put("Lands", landCount(deck, Map.of()));
        return current;
    }

    private static Map<String, Double> offlineScores(DeckProfile plan, Map<String, Held> deck) {
        double sum = 0;
        int listed = 0;
        int onPlan = 0;
        for (Held h : deck.values()) {
            if (h.quantity <= 0 || CardTags.isLand(h.card)) {
                continue;
            }
            double fit = plan.synergy(h.card) / 100.0;
            sum += fit;
            listed++;
            if (fit > 0) {
                onPlan++;
            }
        }
        Map<String, Double> scores = new LinkedHashMap<>();
        scores.put("synergy", listed == 0 ? 0 : sum / listed);
        scores.put("edhrec_share", deck.isEmpty() ? 0 : (double) onPlan / deck.size());
        return scores;
    }

    private static int gameChangersIn(Map<String, Held> deck) {
        int n = 0;
        for (Held h : deck.values()) {
            if (h.quantity > 0 && DeckPower.isGameChanger(h.card.name())) {
                n++;
            }
        }
        return n;
    }

    private static int roleCount(Map<String, Held> deck, Map<String, Map<String, Object>> adds, String role) {
        int n = 0;
        for (Held h : deck.values()) {
            if (role.equals(h.role)) {
                n += h.quantity;
            }
        }
        for (Map<String, Object> a : adds.values()) {
            if (role.equals(a.get("role"))) {
                n += (Integer) a.get("quantity");
            }
        }
        return n;
    }

    private static int landCount(Map<String, Held> deck, Map<String, Map<String, Object>> adds) {
        return roleCount(deck, adds, "Lands");
    }

    private static void addBasic(Catalog catalog, Set<Character> allowed, Map<String, Held> deck,
            Map<String, Map<String, Object>> adds, Set<String> addedKeys) {
        List<String> names = new ArrayList<>();
        if (allowed.isEmpty()) {
            names.add("Wastes");
        } else {
            List<Character> sorted = new ArrayList<>(allowed);
            Collections.sort(sorted);
            for (Character c : sorted) {
                names.add(BASICS.get(c));
            }
        }
        String pick = names.get(0);
        int fewest = Integer.MAX_VALUE;
        for (String n : names) {
            Held h = deck.get(lower(n));
            Map<String, Object> a = adds.get(lower(n));
            int have = (h == null ? 0 : h.quantity) + (a == null ? 0 : (Integer) a.get("quantity"));
            if (have < fewest) {
                fewest = have;
                pick = n;
            }
        }
        String key = lower(pick);
        Map<String, Object> prev = adds.get(key);
        if (prev != null) {
            prev.put("quantity", ((Integer) prev.get("quantity")) + 1);
            return;
        }
        Optional<Catalog.Card> basic = catalog.findPlayablePrinting(pick);
        if (basic.isPresent()) {
            addedKeys.add(key);
            adds.put(key, tuneAdd(basic.get(), 1, "Lands", "More lands", null, false));
        }
    }

    private static String roleOf(Catalog.Card card) {
        if (CardTags.isLand(card)) {
            return "Lands";
        }
        Set<String> roles = CardTags.roles(card);
        if (roles.contains("wipe")) {
            return "Board Wipes";
        }
        if (roles.contains("removal") || roles.contains("counter")) {
            return "Removal";
        }
        if (roles.contains("ramp") && card.cmc() <= 4) {
            return "Ramp";
        }
        if (roles.contains("draw")) {
            return "Card Draw";
        }
        return "Synergy";
    }

    private static boolean serves(Catalog.Card card, String role) {
        if (role.equals("Lands")) {
            return CardTags.isLand(card);
        }
        if (role.equals("Synergy")) {
            return !CardTags.isLand(card);
        }
        if (CardTags.isLand(card)) {
            return false;
        }
        Set<String> roles = CardTags.roles(card);
        return switch (role) {
            case "Ramp" -> roles.contains("ramp") && card.cmc() <= 4;
            case "Card Draw" -> roles.contains("draw");
            case "Removal" -> roles.contains("removal") || roles.contains("counter");
            case "Board Wipes" -> roles.contains("wipe");
            default -> true;
        };
    }

    private static String rolePredicate(String role, int maxCmc) {
        return switch (role) {
            case "Ramp" -> "LOWER(c.type_line) NOT LIKE '%land%' AND c.cmc <= 4 AND (LOWER(c.oracle_text) LIKE '%add %' "
                    + "OR LOWER(c.oracle_text) LIKE '%search your library for%' OR LOWER(c.oracle_text) LIKE '%treasure%' "
                    + "OR LOWER(c.oracle_text) LIKE '%additional land%')";
            case "Card Draw" -> "LOWER(c.type_line) NOT LIKE '%land%' AND c.cmc <= " + Math.max(4, maxCmc - 1)
                    + " AND (LOWER(c.oracle_text) LIKE '%draw%' OR LOWER(c.oracle_text) LIKE '%investigate%' "
                    + "OR LOWER(c.oracle_text) LIKE '%exile the top%')";
            case "Removal" -> "LOWER(c.type_line) NOT LIKE '%land%' AND c.cmc <= 4 AND (LOWER(c.oracle_text) LIKE '%target%' "
                    + "OR LOWER(c.oracle_text) LIKE '%sacrifices%')";
            case "Board Wipes" -> "LOWER(c.type_line) NOT LIKE '%land%' AND (LOWER(c.oracle_text) LIKE '%all %' "
                    + "OR LOWER(c.oracle_text) LIKE '%each %')";
            default -> "LOWER(c.type_line) NOT LIKE '%land%'";
        };
    }

    private static List<Catalog.Card> rawPool(Catalog catalog, Catalog.Card commander, Set<Character> allowed,
            EngineCatalog engineCatalog, boolean engineReady) {
        boolean checking = engineCatalog != null && engineReady;
        String cacheKey = commander.id() + "|" + catalog.version() + "|" + (checking ? "legal" : "raw");
        List<Catalog.Card> cached = POOL_CACHE.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        Map<String, Catalog.Card> byName = new LinkedHashMap<>();
        String[] roles = {"Ramp", "Card Draw", "Removal", "Board Wipes"};
        for (String role : roles) {
            int limit = role.equals("Board Wipes") ? 150 : 250;
            for (Catalog.Card card : catalog.queryFirstPrintings(
                    PLAYABLE_BASE + " AND (" + rolePredicate(role, 6) + ")", RARE_FIRST, limit)) {
                String key = lower(card.name());
                if (key.equals(lower(commander.name())) || byName.containsKey(key)) {
                    continue;
                }
                if (!fitsIdentity(card.colorIdentity(), allowed) || !serves(card, role)) {
                    continue;
                }
                byName.put(key, card);
            }
        }
        for (Catalog.Card card : catalog.queryFirstPrintings(
                PLAYABLE_BASE + " AND LOWER(c.type_line) LIKE '%land%' AND LOWER(c.type_line) NOT LIKE '%basic%'",
                RARE_FIRST, 200)) {
            String key = lower(card.name());
            if (byName.containsKey(key) || !fitsIdentity(card.colorIdentity(), allowed)) {
                continue;
            }
            byName.put(key, card);
        }
        for (Catalog.Card card : catalog.queryFirstPrintings(
                PLAYABLE_BASE + " AND LOWER(c.type_line) NOT LIKE '%land%' AND c.cmc <= 6", RARE_FIRST, 200)) {
            String key = lower(card.name());
            if (key.equals(lower(commander.name())) || byName.containsKey(key)) {
                continue;
            }
            if (!fitsIdentity(card.colorIdentity(), allowed)) {
                continue;
            }
            byName.put(key, card);
        }
        List<Catalog.Card> pool = List.copyOf(legalCards(engineCatalog, engineReady, "commander",
                new ArrayList<>(byName.values())));
        POOL_CACHE.put(cacheKey, pool);
        return pool;
    }

    private static boolean themeMatches(String slug, Catalog.Card card, Set<String> cardThemes) {
        if (cardThemes.contains(slug)) {
            return true;
        }
        if ("control".equals(slug)) {
            Set<String> roles = CardTags.roles(card);
            return roles.contains("removal") || roles.contains("counter") || roles.contains("wipe");
        }
        return false;
    }

    private static List<PoolCard> scoredPool(Catalog catalog, Catalog.Card commander, Set<Character> allowed,
            DeckProfile plan, List<String> themes, int bracket, int lean, String pace, String winPlan, String style,
            EngineCatalog engineCatalog, boolean engineReady) {
        List<Catalog.Card> raw = rawPool(catalog, commander, allowed, engineCatalog, engineReady);
        List<PoolCard> out = new ArrayList<>(raw.size());
        double leanRatio = clamp(lean, 0, 100) / 100.0;
        int maxCmc = "Aggro".equalsIgnoreCase(pace) ? 4 : "Control".equalsIgnoreCase(pace) ? 7 : 6;
        String win = winPlan == null ? "Combat" : winPlan;
        for (Catalog.Card card : raw) {
            String role = roleOf(card);
            double fit = plan.synergy(card) / 100.0;
            double score = 0.2 + fit * 0.6;
            Set<String> cardThemes = CardTags.themes(card);
            double themeHits = 0;
            for (String slug : themes) {
                if (slug != null && themeMatches(slug, card, cardThemes)) {
                    themeHits += 1;
                }
            }
            score += Math.min(1.0, themeHits) * (0.15 + 0.25 * leanRatio);
            double cmc = card.cmc();
            String type = lower(card.typeLine());
            String oracle = lower(card.oracleText());
            if (!CardTags.isLand(card) && cmc > maxCmc) {
                score -= 0.25 * (cmc - maxCmc);
            }
            if ("Combat".equalsIgnoreCase(win) && type.contains("creature")) {
                score += 0.04;
            }
            if ("Control".equalsIgnoreCase(win) && (type.contains("instant") || oracle.contains("counter target"))) {
                score += 0.05;
            }
            if ("Combo".equalsIgnoreCase(win)
                    && (oracle.contains("untap") || oracle.contains("search your library"))) {
                score += 0.05;
            }
            score += styleBonus(style == null ? "" : style.toLowerCase(Locale.ROOT), type, oracle, card);
            out.add(new PoolCard(card, role, Math.max(0, fit), score));
        }
        out.sort((a, b) -> Double.compare(b.score, a.score));
        return out;
    }

    private static double styleBonus(String style, String type, String oracle, Catalog.Card card) {
        if (style.isEmpty()) {
            return 0;
        }
        double b = 0;
        if (style.contains("creature-heavy") && type.contains("creature")) b += 0.05;
        if (style.contains("spell-heavy") && (type.contains("instant") || type.contains("sorcery"))) b += 0.05;
        if (style.contains("protection") && (oracle.contains("hexproof") || oracle.contains("indestructible")
                || oracle.contains("protection from") || oracle.contains("phase out"))) b += 0.06;
        if (style.contains("tutors") && oracle.contains("search your library for a") && !oracle.contains("land")) b += 0.06;
        if (style.contains("stax") && (oracle.contains("can't") || oracle.contains("costs {1} more"))) b += 0.05;
        if (style.contains("politics") && (oracle.contains("each opponent") || oracle.contains("goad")
                || oracle.contains("vote") || oracle.contains("each player"))) b += 0.05;
        if (style.contains("graveyard-hate") && oracle.contains("graveyard") && oracle.contains("exile")) b += 0.05;
        if (style.contains("big-spells") && card.cmc() >= 6) b += 0.05;
        if (style.contains("low-curve") && card.cmc() <= 2) b += 0.04;
        if (style.contains("instant-speed") && (type.contains("instant") || oracle.contains("flash"))) b += 0.05;
        if (style.contains("recursion") && oracle.contains("return") && oracle.contains("from your graveyard")) b += 0.05;
        if (style.contains("evasion") && (oracle.contains("flying") || oracle.contains("can't be blocked")
                || oracle.contains("trample") || oracle.contains("menace"))) b += 0.04;
        if (style.contains("no-infinites") && oracle.contains("untap")) b -= 0.03;
        return b;
    }

    /** A catalog card for one role when the pool has no more candidates, excluding the cards already in play. */
    private static Optional<PoolCard> catalogRolePick(Catalog catalog, EngineCatalog engineCatalog, boolean engineReady,
            String role, Set<Character> allowed, Set<String> used, int maxCmc) {
        List<Catalog.Card> candidates = new ArrayList<>();
        collectRoleCandidates(catalog, role, allowed, used, maxCmc, candidates);
        candidates = new ArrayList<>(legalCards(engineCatalog, engineReady, "commander", candidates));
        candidates.sort(Comparator.comparingInt((Catalog.Card c) -> DeckPower.isGameChanger(c.name()) ? 1 : 0)
                .thenComparing(c -> RARE_FIRST_RANK(c)));
        for (Catalog.Card card : candidates) {
            if (DeckPower.isGameChanger(card.name()) || DeckPower.isHighBracketOnly(card.name(), card.oracleText())) {
                continue;
            }
            return Optional.of(new PoolCard(card, roleOf(card), 0, 0.2));
        }
        return Optional.empty();
    }

    private static void collectRoleCandidates(Catalog catalog, String role, Set<Character> allowed, Set<String> used,
            int maxCmc, List<Catalog.Card> out) {
        String predicate = switch (role) {
            case "Lands" -> "LOWER(c.type_line) LIKE '%land%' AND LOWER(c.type_line) NOT LIKE '%basic%'";
            case "Board Wipes" -> rolePredicate(role, maxCmc);
            case "Ramp", "Card Draw", "Removal" -> rolePredicate(role, maxCmc);
            default -> "LOWER(c.type_line) NOT LIKE '%land%' AND c.cmc <= " + maxCmc;
        };
        for (Catalog.Card card : catalog.queryFirstPrintings(PLAYABLE_BASE + " AND (" + predicate + ")", RARE_FIRST,
                600)) {
            if (used.contains(lower(card.name())) || !fitsIdentity(card.colorIdentity(), allowed)
                    || !serves(card, role)) {
                continue;
            }
            out.add(card);
        }
    }

    private static int RARE_FIRST_RANK(Catalog.Card card) {
        return switch (lower(card.rarity())) {
            case "mythic" -> 0;
            case "rare" -> 1;
            case "uncommon" -> 2;
            default -> 3;
        };
    }

    // ---------------------------------------------------------------- constructed archetypes, build and tune

    static Map<String, Object> archetypes(String format) {
        String f = format == null ? "standard" : format.toLowerCase(Locale.ROOT);
        var out = obj();
        out.put("format", f);
        out.put("archetypes", List.of());
        out.put("available", false);
        out.put("pending", false);
        return out;
    }

    static Map<String, Object> buildConstructed(Catalog catalog, EngineCatalog engineCatalog, boolean engineReady,
            JsonObject body) {
        String format = body.has("format") ? string(body, "format", "").toLowerCase(Locale.ROOT) : "";
        if (!CONSTRUCTED_FORMATS.contains(format)) {
            throw new ApiException(422, "The Wizard builds Standard, Pioneer, Modern, Pauper and Casual decks.");
        }
        Set<Character> colors = parseColorsNoFail(string(body, "colors", ""));
        Integer keyCardId = nullableInt(body, "key_card_id");
        Optional<Catalog.Card> key = keyCardId == null ? Optional.empty() : catalog.byId(keyCardId);
        if (colors.isEmpty() && key.isPresent()) {
            colors = parseColors(key.get().colorIdentity());
        }
        if (colors.isEmpty()) {
            throw new ApiException(422, "Pick at least one colour or a card to build around.");
        }
        String plan = body.has("plan") && !body.get("plan").isJsonNull()
                ? string(body, "plan", "midrange").toLowerCase(Locale.ROOT) : "midrange";
        Integer reqLands = nullableInt(body, "lands");
        int lands = reqLands != null ? clamp(reqLands, 16, 28)
                : switch (plan) {
                    case "aggro", "burn", "tokens", "tribal" -> 22;
                    case "control", "ramp", "mill" -> 26;
                    default -> 24;
                };
        int spells = 60 - lands;
        int maxCmc = switch (plan) {
            case "aggro", "burn" -> 3;
            case "control", "ramp" -> 7;
            default -> 5;
        };
        Integer reqCurve = nullableInt(body, "curve");
        if (reqCurve != null) {
            maxCmc = clamp(reqCurve, 2, 8);
        }
        Building building = new Building(catalog, engineCatalog, engineReady, format);
        building.picked = new LinkedHashMap<>();
        building.records = new HashMap<>();
        building.roles = new HashMap<>();
        if (key.isPresent()) {
            Catalog.Card k = key.get();
            int copies = lower(k.typeLine()).contains("legendary") ? 3 : 4;
            building.picked.put(k.name(), copies);
            building.records.put(k.name(), k);
            building.roles.put(k.name(), "Key card");
        }
        DeckProfile keyPlan = key.map(k -> DeckProfile.seed(k, format)).orElse(null);
        int removal = switch (plan) {
            case "aggro", "tribal", "tokens" -> 6;
            case "control" -> 10;
            case "burn" -> 14;
            default -> 8;
        };
        int draw = plan.equals("control") || plan.equals("mill") ? 6 : plan.equals("aggro") ? 0 : 3;
        int ramp = plan.equals("ramp") ? 8 : 0;

        building.fill(colors, maxCmc, "(" + removalSql() + ")", removal, "Removal", keyPlan);
        building.fill(colors, maxCmc, "(" + drawSql() + ")", draw, "Card draw", keyPlan);
        if (ramp > 0) {
            building.fill(colors, 4, "(LOWER(c.oracle_text) LIKE '%add {%' OR LOWER(c.oracle_text) LIKE '%search your library for a basic land%')",
                    ramp, "Ramp", keyPlan);
        }
        String tribe = string(body, "tribe", null);
        String planSql = planSql(plan, tribe, key.orElse(null));
        int left = spells - total(building.picked);
        building.fill(colors, maxCmc, planSql, left, "Game plan", keyPlan);
        left = spells - total(building.picked);
        if (left > 0) {
            building.fill(colors, maxCmc, "LOWER(c.type_line) LIKE '%creature%'", left, "Game plan", keyPlan);
        }
        if (colors.size() >= 2) {
            building.fillLands(colors, Math.min(8, lands / 3));
        }
        int basicsNeeded = 60 - total(building.picked);
        Map<Character, Integer> pips = new HashMap<>();
        for (Map.Entry<String, Integer> e : building.picked.entrySet()) {
            String cost = building.records.get(e.getKey()).manaCost() == null ? ""
                    : building.records.get(e.getKey()).manaCost();
            for (char ch : cost.toUpperCase(Locale.ROOT).toCharArray()) {
                if (colors.contains(ch)) {
                    pips.merge(ch, e.getValue(), Integer::sum);
                }
            }
        }
        List<Character> order = new ArrayList<>(colors);
        Collections.sort(order);
        int totalPips = 0;
        for (Character c : order) {
            totalPips += pips.getOrDefault(c, 1);
        }
        int remaining = basicsNeeded;
        for (int i = 0; i < order.size() && remaining > 0; i++) {
            char c = order.get(i);
            int q = i == order.size() - 1 ? remaining
                    : Math.max(1, (int) Math.round(basicsNeeded * (double) pips.getOrDefault(c, 1) / totalPips));
            q = Math.min(q, remaining);
            remaining -= q;
            Optional<Catalog.Card> basic = catalog.findPlayablePrinting(BASICS.get(c));
            if (basic.isPresent()) {
                building.picked.merge(basic.get().name(), q, Integer::sum);
                building.records.put(basic.get().name(), basic.get());
                building.roles.put(basic.get().name(), "Lands");
            }
        }

        List<Map<String, Object>> entries = new ArrayList<>();
        for (Map.Entry<String, Integer> e : building.picked.entrySet()) {
            entries.add(constructedEntry(building.records.get(e.getKey()), e.getValue(), "mainboard",
                    building.roles.get(e.getKey())));
        }
        List<String> notes = new ArrayList<>();
        notes.add("Built from the card catalog for a " + plan + " plan in " + colorWord(colors)
                + (tribe != null && !tribe.isBlank() ? " (" + tribe + ")" : "")
                + ". No metagame data is used, so check the list before a tournament.");
        String name = key.map(k -> shortName(k.name()) + " " + capital(plan))
                .orElse(colorWord(colors) + " " + capital(plan));
        Map<String, Integer> curve = new LinkedHashMap<>();
        for (String k : List.of("0", "1", "2", "3", "4", "5", "6+")) {
            curve.put(k, 0);
        }
        for (Map.Entry<String, Integer> e : building.picked.entrySet()) {
            Catalog.Card card = building.records.get(e.getKey());
            if (CardTags.isLand(card)) {
                continue;
            }
            int mv = (int) Math.round(card.cmc());
            curve.merge(mv >= 6 ? "6+" : String.valueOf(Math.max(0, mv)), e.getValue(), Integer::sum);
        }
        var out = obj();
        out.put("entries", entries);
        out.put("source", "catalog");
        out.put("name", name);
        out.put("decks_sampled", 0);
        out.put("total_price", null);
        out.put("curve", curve);
        out.put("notes", notes);
        return out;
    }

    private static Map<String, Object> constructedEntry(Catalog.Card card, int quantity, String zone, String role) {
        var out = obj();
        out.put("card", OfflineApi.cardJson(card));
        out.put("quantity", quantity);
        out.put("zone", zone);
        out.put("role", role);
        out.put("inclusion", null);
        out.put("average_copies", null);
        out.put("price", null);
        return out;
    }

    private static final class Building {
        final Catalog catalog;
        final EngineCatalog engineCatalog;
        final boolean engineReady;
        final String format;
        Map<String, Integer> picked;
        Map<String, Catalog.Card> records;
        Map<String, String> roles;

        Building(Catalog catalog, EngineCatalog engineCatalog, boolean engineReady, String format) {
            this.catalog = catalog;
            this.engineCatalog = engineCatalog;
            this.engineReady = engineReady;
            this.format = format;
        }

        void fill(Set<Character> colors, int maxCmc, String predicate, int need, String role, DeckProfile keyPlan) {
            if (need <= 0) {
                return;
            }
            int got = 0;
            boolean checked = role.equals("Removal") || role.equals("Card draw");
            List<Catalog.Card> pool = constructedCandidates(catalog, engineCatalog, engineReady, format, colors,
                    maxCmc, predicate, picked.keySet());
            if (keyPlan != null) {
                Map<String, Integer> fit = new HashMap<>();
                pool.sort(Comparator.comparingInt((Catalog.Card c) -> -fit.computeIfAbsent(c.name(), k -> keyPlan.synergy(c))));
            }
            for (Catalog.Card card : pool) {
                if (got >= need) {
                    break;
                }
                if (checked && !has(card, role)) {
                    continue;
                }
                int copies = lower(card.typeLine()).contains("legendary")
                        ? Math.min(2, need - got) : Math.min(4, need - got);
                if (copies <= 0) {
                    break;
                }
                picked.put(card.name(), copies);
                records.put(card.name(), card);
                roles.put(card.name(), role);
                got += copies;
            }
        }

        void fillLands(Set<Character> colors, int need) {
            if (need <= 0) {
                return;
            }
            List<Catalog.Card> pool = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (Catalog.Card card : catalog.queryFirstPrintings(
                    PLAYABLE_BASE + " AND LOWER(c.type_line) LIKE '%land%' AND LOWER(c.type_line) NOT LIKE '%basic%'",
                    RARE_FIRST, 800)) {
                if (!seen.add(card.name()) || !fitsIdentity(card.colorIdentity(), colors)) {
                    continue;
                }
                int makes = 0;
                for (Character ch : colors) {
                    if (card.oracleText().contains("{" + ch + "}")) {
                        makes++;
                    }
                }
                if (makes >= 2) {
                    pool.add(card);
                }
            }
            pool = legalCards(engineCatalog, engineReady, format, pool);
            pool.sort(Comparator.comparingInt((Catalog.Card c) -> {
                String text = lower(c.oracleText());
                return text.contains("enters tapped") || text.contains("enters the battlefield tapped") ? 1 : 0;
            }));
            int got = 0;
            for (Catalog.Card card : pool) {
                if (got >= need) {
                    break;
                }
                int copies = Math.min(4, need - got);
                picked.put(card.name(), copies);
                records.put(card.name(), card);
                roles.put(card.name(), "Lands");
                got += copies;
            }
        }
    }

    static Map<String, Object> tuneConstructed(Catalog catalog, EngineCatalog engineCatalog, boolean engineReady,
            JsonObject body) {
        String format = body.has("format") && !body.get("format").isJsonNull()
                ? string(body, "format", "casual").toLowerCase(Locale.ROOT) : "casual";
        if (!CONSTRUCTED_FORMATS.contains(format)) {
            format = "casual";
        }
        String formatValue = format;
        Map<String, ConstructedHeld> deck = new LinkedHashMap<>();
        int size = 0;
        JsonArray cards = body.has("cards") && body.get("cards").isJsonArray() ? body.getAsJsonArray("cards") : null;
        if (cards != null) {
            for (JsonElement el : cards) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject tc = el.getAsJsonObject();
                Long cardId = Json.number(tc, "card_id");
                Long qty = Json.number(tc, "quantity");
                if (cardId == null || qty == null || qty <= 0) {
                    continue;
                }
                Optional<Catalog.Card> found = catalog.byId(cardId);
                if (found.isEmpty()) {
                    continue;
                }
                Catalog.Card card = found.get();
                size += qty.intValue();
                ConstructedHeld h = deck.get(card.name());
                if (h != null) {
                    h.quantity += qty.intValue();
                } else {
                    deck.put(card.name(), new ConstructedHeld(card, qty.intValue()));
                }
            }
        }
        Set<Character> colors = new HashSet<>();
        for (ConstructedHeld h : deck.values()) {
            if (CardTags.isLand(h.card)) {
                continue;
            }
            for (char ch : h.card.colorIdentity().toUpperCase(Locale.ROOT).toCharArray()) {
                if ("WUBRG".indexOf(ch) >= 0) {
                    colors.add(ch);
                }
            }
        }

        Map<String, Map<String, Object>> addMap = new LinkedHashMap<>();
        Map<String, Map<String, Object>> removeMap = new LinkedHashMap<>();
        Set<String> touched = new HashSet<>();
        int curveTopValue = nullableInt(body, "curve_top") != null ? nullableInt(body, "curve_top")
                : nullableInt(body, "curveTop") != null ? nullableInt(body, "curveTop") : 0;
        final int curveTop = curveTopValue;

        java.util.function.BiFunction<java.util.function.Predicate<ConstructedHeld>, String, Boolean> removeOne =
                (pred, reason) -> {
                    ConstructedHeld worst = null;
                    for (ConstructedHeld h : deck.values()) {
                        if (h.quantity <= 0 || addMap.containsKey(h.card.name()) || !pred.test(h)) {
                            continue;
                        }
                        boolean basic = BASIC_NAMES.contains(key(h.card.name()));
                        boolean worstBasic = worst != null && BASIC_NAMES.contains(key(worst.card.name()));
                        if (worst == null || (basic && !worstBasic)
                                || (basic == worstBasic && (h.quantity < worst.quantity
                                || (h.quantity == worst.quantity && h.card.cmc() > worst.card.cmc())))) {
                            worst = h;
                        }
                    }
                    if (worst == null) {
                        return false;
                    }
                    worst.quantity--;
                    Map<String, Object> prev = removeMap.get(worst.card.name());
                    int qty = prev == null ? 1 : ((Integer) prev.get("quantity")) + 1;
                    var removal = obj();
                    removal.put("card_id", worst.card.id());
                    removal.put("name", worst.card.name());
                    removal.put("quantity", qty);
                    removal.put("role", roleOfConstructed(worst.card));
                    removal.put("reason", prev == null ? reason : prev.get("reason"));
                    removeMap.put(worst.card.name(), removal);
                    return true;
                };

        java.util.function.BiFunction<String, String, Boolean> addOne = (goal, reason) -> {
            int maxCmc = curveTop == 0 ? 8 : curveTop;
            if ("Lands".equals(goal)) {
                Character fewest = null;
                int fewestCount = Integer.MAX_VALUE;
                List<Character> sortedColors = new ArrayList<>(colors);
                Collections.sort(sortedColors);
                for (Character ch : sortedColors) {
                    ConstructedHeld b = deck.get(BASICS.get(ch));
                    int count = b == null ? 0 : b.quantity;
                    if (count < fewestCount) {
                        fewestCount = count;
                        fewest = ch;
                    }
                }
                if (fewest == null) {
                    return false;
                }
                Optional<Catalog.Card> basic = catalog.findPlayablePrinting(BASICS.get(fewest));
                if (basic.isPresent()) {
                    putConstructedAdd(addMap, basic.get(), reason);
                    return true;
                }
                return false;
            }
            // Copies of a card just added first, so new cards come in sets.
            for (Map<String, Object> a : new ArrayList<>(addMap.values())) {
                int quantity = (Integer) a.get("quantity");
                Catalog.Card card = (Catalog.Card) a.get("_card");
                if (quantity < 4 && ("Any".equals(goal) || has(card, goal))
                        && !lower(card.typeLine()).contains("land")) {
                    putConstructedAdd(addMap, card, reason);
                    return true;
                }
            }
            Set<String> skip = new HashSet<>(deck.keySet());
            skip.addAll(addMap.keySet());
            skip.addAll(removeMap.keySet());
            Set<Character> poolColors = colors.isEmpty()
                    ? new HashSet<>(List.of('W', 'U', 'B', 'R', 'G')) : colors;
            List<Catalog.Card> pool = constructedCandidates(catalog, engineCatalog, engineReady, formatValue, poolColors,
                    Math.min(maxCmc, 8), predicateFor("Any".equals(goal) ? "Creatures" : goal), skip);
            if (pool.isEmpty()) {
                return false;
            }
            putConstructedAdd(addMap, pool.get(0), reason);
            return true;
        };

        // Curve: cards above the curve top go first.
        if (nullableInt(body, "curve_top") != null || nullableInt(body, "curveTop") != null) {
            touched.add("Curve");
            while (removeOne.apply(h -> !CardTags.isLand(h.card) && h.card.cmc() > curveTop,
                    "Above your curve top of " + curveTop)) {
            }
        }

        Map<String, Integer> goals = new LinkedHashMap<>();
        Integer reqLands = nullableInt(body, "lands");
        Integer reqCreatures = nullableInt(body, "creatures");
        Integer reqRemoval = nullableInt(body, "removal");
        Integer reqDraw = nullableInt(body, "draw");
        if (reqLands != null) goals.put("Lands", reqLands);
        if (reqCreatures != null) goals.put("Creatures", reqCreatures);
        if (reqRemoval != null) goals.put("Removal", reqRemoval);
        if (reqDraw != null) goals.put("Card draw", reqDraw);
        for (Map.Entry<String, Integer> g : goals.entrySet()) {
            String goal = g.getKey();
            touched.add(goal);
            int have = countConstructed(deck, addMap, goal);
            int delta = g.getValue() - have;
            for (int i = 0; i < delta; i++) {
                if (!addOne.apply(goal, "More " + goal.toLowerCase(Locale.ROOT))) {
                    break;
                }
            }
            for (int i = 0; i < -delta; i++) {
                if (!removeOne.apply(h -> has(h.card, goal), "Fewer " + goal.toLowerCase(Locale.ROOT))) {
                    break;
                }
            }
        }

        // Keep the size.
        int net = addMap.values().stream().mapToInt(m -> (Integer) m.get("quantity")).sum()
                - removeMap.values().stream().mapToInt(m -> (Integer) m.get("quantity")).sum();
        for (int i = 0; i < net; i++) {
            boolean ok = removeOne.apply(h -> !CardTags.isLand(h.card)
                            && touched.stream().noneMatch(t -> has(h.card, t)), "Makes room")
                    || removeOne.apply(h -> !CardTags.isLand(h.card) || !touched.contains("Lands"), "Makes room");
            if (!ok) {
                break;
            }
        }
        for (int i = 0; i < -net; i++) {
            if (!addOne.apply("Any", "Fills the slot")) {
                break;
            }
        }

        Map<String, Integer> current = new LinkedHashMap<>();
        for (String g : List.of("Lands", "Creatures", "Removal", "Card draw")) {
            current.put(g, countConstructed(deck, Map.of(), g));
        }
        int top = 0;
        double mvSum = 0;
        int nonland = 0;
        for (ConstructedHeld h : deck.values()) {
            if (h.quantity <= 0 || CardTags.isLand(h.card)) {
                continue;
            }
            top = Math.max(top, (int) Math.round(h.card.cmc()));
            mvSum += h.card.cmc() * h.quantity;
            nonland += h.quantity;
        }
        current.put("Curve top", top);
        current.put("Size", size);
        List<Map<String, Object>> adds = new ArrayList<>();
        for (Map<String, Object> a : addMap.values()) {
            Map<String, Object> copy = obj();
            for (Map.Entry<String, Object> e : a.entrySet()) {
                if (!e.getKey().startsWith("_")) {
                    copy.put(e.getKey(), e.getValue());
                }
            }
            adds.add(copy);
        }
        List<Map<String, Object>> removes = new ArrayList<>(removeMap.values());
        StringBuilder cs = new StringBuilder();
        List<Character> sortedColors = new ArrayList<>(colors);
        Collections.sort(sortedColors);
        for (Character c : sortedColors) {
            cs.append(c);
        }
        var out = obj();
        out.put("adds", adds);
        out.put("removes", removes);
        out.put("current", current);
        out.put("colors", cs.toString());
        out.put("average_mv", nonland == 0 ? 0.0 : mvSum / nonland);
        out.put("archetype_match", 0.0);
        return out;
    }

    private static final class ConstructedHeld {
        final Catalog.Card card;
        int quantity;

        ConstructedHeld(Catalog.Card card, int quantity) {
            this.card = card;
            this.quantity = quantity;
        }
    }

    private static void putConstructedAdd(Map<String, Map<String, Object>> adds, Catalog.Card card, String reason) {
        Map<String, Object> prev = adds.get(card.name());
        int quantity = prev == null ? 1 : ((Integer) prev.get("quantity")) + 1;
        var add = obj();
        add.put("card", OfflineApi.cardJson(card));
        add.put("quantity", quantity);
        add.put("role", roleOfConstructed(card));
        add.put("reason", prev == null ? reason : prev.get("reason"));
        add.put("average_copies", null);
        add.put("_card", card);
        adds.put(card.name(), add);
    }

    private static int countConstructed(Map<String, ConstructedHeld> deck, Map<String, Map<String, Object>> adds,
            String goal) {
        int n = 0;
        for (ConstructedHeld h : deck.values()) {
            if (has(h.card, goal)) {
                n += h.quantity;
            }
        }
        for (Map<String, Object> a : adds.values()) {
            Catalog.Card card = (Catalog.Card) a.get("_card");
            if (card != null && has(card, goal)) {
                n += (Integer) a.get("quantity");
            }
        }
        return n;
    }

    private static boolean has(Catalog.Card card, String goal) {
        if (goal.equals("Lands")) {
            return CardTags.isLand(card);
        }
        if (CardTags.isLand(card)) {
            return false;
        }
        Set<String> roles = CardTags.roles(card);
        return switch (goal) {
            case "Creatures" -> CardTags.isCreature(card);
            case "Removal" -> roles.contains("removal") || roles.contains("wipe") || roles.contains("counter");
            case "Card draw" -> roles.contains("draw");
            default -> false;
        };
    }

    private static String predicateFor(String goal) {
        return switch (goal) {
            case "Creatures" -> "LOWER(c.type_line) LIKE '%creature%'";
            case "Removal" -> removalSql();
            case "Card draw" -> drawSql();
            default -> "1=1";
        };
    }

    private static List<Catalog.Card> constructedCandidates(Catalog catalog, EngineCatalog engineCatalog,
            boolean engineReady, String format, Set<Character> colors, int maxCmc, String predicate, Set<String> skip) {
        List<Catalog.Card> pool = catalog.queryFirstPrintings(PLAYABLE_BASE
                + " AND LOWER(c.type_line) NOT LIKE '%land%' AND c.cmc <= " + maxCmc + " AND c.cmc >= 1 AND ("
                + predicate + ")", RARE_FIRST, 600);
        List<Catalog.Card> inColors = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Catalog.Card c : pool) {
            if (!fitsIdentity(c.colorIdentity(), colors) || !seen.add(c.name()) || skip.contains(c.name())) {
                continue;
            }
            inColors.add(c);
        }
        List<Catalog.Card> checked = inColors.size() > 400 ? new ArrayList<>(inColors.subList(0, 400)) : inColors;
        List<Catalog.Card> legal = new ArrayList<>(legalCards(engineCatalog, engineReady, format, checked));
        legal.sort(Comparator.comparingInt((Catalog.Card c) -> c.colorIdentity().isBlank() ? 1 : 0)
                .thenComparingInt(c -> "mythic".equalsIgnoreCase(c.rarity()) || "rare".equalsIgnoreCase(c.rarity()) ? 0 : 1)
                .thenComparingDouble(Catalog.Card::cmc));
        return legal;
    }

    private static List<Catalog.Card> legalCards(EngineCatalog engineCatalog, boolean engineReady, String format,
            List<Catalog.Card> list) {
        if (engineCatalog == null || !engineReady || format == null || "casual".equalsIgnoreCase(format)) {
            return list;
        }
        List<Catalog.Card> unknown = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Catalog.Card card : list) {
            String key = format + "|" + card.name();
            if (!LEGAL_CACHE.containsKey(key) && seen.add(key)) {
                unknown.add(card);
            }
        }
        for (int start = 0; start < unknown.size(); start += 300) {
            List<Catalog.Card> chunk = unknown.subList(start, Math.min(start + 300, unknown.size()));
            try {
                List<CardRef> refs = new ArrayList<>();
                for (Catalog.Card card : chunk) {
                    refs.add(new CardRef(card.name(), card.setCode(), card.collectorNumber(), 1));
                }
                FormatReport report = engineCatalog.formatReport(format, new DeckLines(refs, List.of(), List.of()));
                Set<String> banned = new HashSet<>();
                for (String problem : report.problems()) {
                    int at = problem.indexOf(" is not legal in ");
                    if (at > 0) {
                        banned.add(problem.substring(0, at));
                    } else if (problem.startsWith("Forge does not know ") && problem.endsWith(".")) {
                        banned.add(problem.substring("Forge does not know ".length(), problem.length() - 1));
                    }
                }
                for (Catalog.Card card : chunk) {
                    LEGAL_CACHE.put(format + "|" + card.name(), !banned.contains(card.name()));
                }
            } catch (RuntimeException ex) {
                return list;
            }
        }
        List<Catalog.Card> out = new ArrayList<>();
        for (Catalog.Card card : list) {
            Boolean legal = LEGAL_CACHE.get(format + "|" + card.name());
            if (legal == null || legal) {
                out.add(card);
            }
        }
        return out;
    }

    private static String roleOfConstructed(Catalog.Card c) {
        String t = lower(c.typeLine());
        if (CardTags.isLand(c)) return "Lands";
        if (t.contains("creature")) return "Creatures";
        if (t.contains("planeswalker")) return "Planeswalkers";
        if (t.contains("instant") || t.contains("sorcery")) return "Spells";
        return "Other spells";
    }

    private static String removalSql() {
        return "LOWER(c.oracle_text) LIKE '%destroy target%' OR LOWER(c.oracle_text) LIKE '%exile target%' "
                + "OR LOWER(c.oracle_text) LIKE '%damage to any target%' OR LOWER(c.oracle_text) LIKE '%damage to target creature%' "
                + "OR LOWER(c.oracle_text) LIKE '%counter target%' OR LOWER(c.oracle_text) LIKE '%target creature gets -%' "
                + "OR LOWER(c.oracle_text) LIKE '%fights%' OR LOWER(c.oracle_text) LIKE '%damage to target%' "
                + "OR LOWER(c.oracle_text) LIKE '%sacrifices a creature%' OR LOWER(c.oracle_text) LIKE '%to its owner''s hand%'";
    }

    private static String drawSql() {
        return "LOWER(c.oracle_text) LIKE '%draw%' OR LOWER(c.oracle_text) LIKE '%investigate%' "
                + "OR (LOWER(c.oracle_text) LIKE '%exile the top%' AND LOWER(c.oracle_text) LIKE '%you may play%')";
    }

    private static String planSql(String plan, String tribe, Catalog.Card key) {
        if (tribe != null && !tribe.isBlank()) {
            String t = tribe.toLowerCase(Locale.ROOT).replaceAll("[^a-z -]", "");
            return "(LOWER(c.type_line) LIKE '%" + t + "%' OR LOWER(c.oracle_text) LIKE '%" + t + "%')";
        }
        if (key != null) {
            List<String> words = new ArrayList<>();
            for (String w : (key.typeLine() + " " + key.keywords()).toLowerCase(Locale.ROOT).split("[^a-z+/]+")) {
                if (w.length() > 4 && !Set.of("legendary", "creature", "artifact", "enchantment", "instant", "sorcery")
                        .contains(w)) {
                    words.add(w);
                }
            }
            String o = key.oracleText().toLowerCase(Locale.ROOT);
            for (String hook : List.of("token", "counter", "sacrifice", "graveyard", "artifact", "enchantment", "life",
                    "instant", "flying", "discard", "draw", "landfall", "attack", "dies", "mill")) {
                if (o.contains(hook)) {
                    words.add(hook);
                }
            }
            if (words.isEmpty()) {
                return "LOWER(c.type_line) LIKE '%creature%'";
            }
            Set<String> distinct = new LinkedHashSet<>(words);
            List<String> limited = new ArrayList<>();
            for (String w : distinct) {
                if (limited.size() >= 8) {
                    break;
                }
                limited.add("LOWER(c.oracle_text) LIKE '%" + w + "%' OR LOWER(c.type_line) LIKE '%" + w + "%'");
            }
            return "(" + String.join(" OR ", limited) + ")";
        }
        return switch (plan) {
            case "aggro" -> "LOWER(c.type_line) LIKE '%creature%' AND (LOWER(c.oracle_text) LIKE '%haste%' OR LOWER(c.oracle_text) LIKE '%attack%' OR LOWER(c.oracle_text) LIKE '%prowess%' OR c.cmc <= 2)";
            case "burn" -> "(LOWER(c.oracle_text) LIKE '%damage to any target%' OR LOWER(c.oracle_text) LIKE '%damage to each opponent%' OR LOWER(c.oracle_text) LIKE '%damage to target player%')";
            case "control" -> "(LOWER(c.type_line) LIKE '%instant%' OR LOWER(c.oracle_text) LIKE '%counter target%' OR LOWER(c.oracle_text) LIKE '%destroy all%' OR LOWER(c.type_line) LIKE '%planeswalker%')";
            case "tokens" -> "LOWER(c.oracle_text) LIKE '%create%token%'";
            case "ramp" -> "(c.cmc >= 5 AND LOWER(c.type_line) LIKE '%creature%') OR LOWER(c.oracle_text) LIKE '%add {%'";
            case "mill" -> "LOWER(c.oracle_text) LIKE '%mill%'";
            case "lifegain" -> "LOWER(c.oracle_text) LIKE '%gain%life%'";
            case "artifacts" -> "(LOWER(c.type_line) LIKE '%artifact%' OR LOWER(c.oracle_text) LIKE '%artifact%')";
            case "spells" -> "(LOWER(c.type_line) LIKE '%instant%' OR LOWER(c.type_line) LIKE '%sorcery%' OR LOWER(c.oracle_text) LIKE '%prowess%')";
            case "graveyard" -> "LOWER(c.oracle_text) LIKE '%graveyard%'";
            case "counters" -> "LOWER(c.oracle_text) LIKE '%+1/+1 counter%'";
            case "sacrifice" -> "(LOWER(c.oracle_text) LIKE '%sacrifice%' OR LOWER(c.oracle_text) LIKE '%dies%')";
            case "flyers" -> "LOWER(c.type_line) LIKE '%creature%' AND LOWER(c.oracle_text) LIKE '%flying%'";
            case "enchantments" -> "(LOWER(c.type_line) LIKE '%enchantment%' OR LOWER(c.oracle_text) LIKE '%enchantment%')";
            default -> "LOWER(c.type_line) LIKE '%creature%' OR LOWER(c.type_line) LIKE '%planeswalker%'";
        };
    }

    private static String strategyPredicate(String strategy) {
        if (strategy == null) {
            return "LOWER(c.type_line) LIKE '%creature%'";
        }
        return switch (strategy.toLowerCase(Locale.ROOT)) {
            case "artifacts" -> "LOWER(c.type_line) LIKE '%artifact%' OR LOWER(c.oracle_text) LIKE '%artifact%'";
            case "tokens" -> "LOWER(c.oracle_text) LIKE '%create%' AND LOWER(c.oracle_text) LIKE '%token%'";
            case "spellslinger" -> "LOWER(c.type_line) LIKE '%instant%' OR LOWER(c.type_line) LIKE '%sorcery%'";
            case "blink" -> "LOWER(c.oracle_text) LIKE '%exile%' AND LOWER(c.oracle_text) LIKE '%return%'";
            case "voltron", "equipment", "auras" -> "LOWER(c.type_line) LIKE '%equipment%' OR LOWER(c.type_line) LIKE '%aura%'";
            case "aristocrats", "sacrifice" -> "LOWER(c.oracle_text) LIKE '%sacrifice%' OR LOWER(c.oracle_text) LIKE '%dies%'";
            case "lifegain" -> "LOWER(c.oracle_text) LIKE '%gain%' AND LOWER(c.oracle_text) LIKE '%life%'";
            case "ramp", "landfall", "lands" -> "LOWER(c.oracle_text) LIKE '%add {%' OR LOWER(c.oracle_text) LIKE '%land%'";
            case "graveyard", "reanimator", "self-mill" -> "LOWER(c.oracle_text) LIKE '%graveyard%'";
            case "aggro", "combat" -> "LOWER(c.type_line) LIKE '%creature%' AND (LOWER(c.oracle_text) LIKE '%haste%' OR LOWER(c.oracle_text) LIKE '%attack%')";
            case "control" -> "LOWER(c.oracle_text) LIKE '%counter%' OR LOWER(c.oracle_text) LIKE '%destroy%'";
            case "counters", "plus-1-plus-1-counters" -> "LOWER(c.oracle_text) LIKE '%+1/+1 counter%'";
            default -> "LOWER(c.oracle_text) LIKE '%draw%' OR LOWER(c.type_line) LIKE '%creature%'";
        };
    }

    // ---------------------------------------------------------------- shared helpers

    private static Map<String, Object> obj() {
        return new LinkedHashMap<>();
    }

    private static String string(JsonObject body, String key, String fallback) {
        return Json.string(body, key, fallback);
    }

    private static Integer nullableInt(JsonObject body, String key) {
        if (!body.has(key) || body.get(key).isJsonNull()) {
            return null;
        }
        Long value = Json.number(body, key);
        return value == null ? null : value.intValue();
    }

    private static int intValue(JsonObject body, String key, int fallback) {
        Integer value = nullableInt(body, key);
        return value == null ? fallback : value;
    }

    private static long longValue(JsonObject body, String key, long fallback) {
        Long value = Json.number(body, key);
        return value == null ? fallback : value;
    }

    private static List<String> strings(JsonObject body, String key) {
        List<String> out = new ArrayList<>();
        if (!body.has(key) || !body.get(key).isJsonArray()) {
            return out;
        }
        for (JsonElement el : body.getAsJsonArray(key)) {
            if (el != null && !el.isJsonNull()) {
                out.add(el.getAsString());
            }
        }
        return out;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static Set<Character> parseColors(String raw) {
        Set<Character> set = new HashSet<>();
        if (raw == null) {
            return set;
        }
        for (char ch : raw.toUpperCase(Locale.ROOT).toCharArray()) {
            if ("WUBRG".indexOf(ch) >= 0) {
                set.add(ch);
            }
        }
        return set;
    }

    private static Set<Character> parseColorsNoFail(String raw) {
        return parseColors(raw);
    }

    private static boolean fitsIdentity(String cardIdentity, Set<Character> allowed) {
        if (cardIdentity == null || cardIdentity.isBlank()) {
            return true;
        }
        for (char ch : cardIdentity.toUpperCase(Locale.ROOT).toCharArray()) {
            if ("WUBRG".indexOf(ch) >= 0 && !allowed.contains(ch)) {
                return false;
            }
        }
        return true;
    }

    private static String key(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        int split = n.indexOf('/');
        return split > 0 ? n.substring(0, split).strip() : n;
    }

    private static String shortName(String name) {
        return name.split("[,/]")[0].strip();
    }

    private static String capital(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static int total(Map<String, Integer> m) {
        int n = 0;
        for (int v : m.values()) {
            n += v;
        }
        return n;
    }

    private static String colorWord(Set<Character> colors) {
        Map<String, String> names = Map.ofEntries(
                Map.entry("W", "Mono-White"), Map.entry("U", "Mono-Blue"), Map.entry("B", "Mono-Black"),
                Map.entry("R", "Mono-Red"), Map.entry("G", "Mono-Green"), Map.entry("UW", "Azorius"),
                Map.entry("BU", "Dimir"), Map.entry("BR", "Rakdos"), Map.entry("GR", "Gruul"), Map.entry("GW", "Selesnya"),
                Map.entry("BW", "Orzhov"), Map.entry("RU", "Izzet"), Map.entry("BG", "Golgari"), Map.entry("RW", "Boros"),
                Map.entry("GU", "Simic"));
        List<Character> sorted = new ArrayList<>(colors);
        Collections.sort(sorted);
        StringBuilder sb = new StringBuilder();
        for (Character c : sorted) {
            sb.append(c);
        }
        return names.getOrDefault(sb.toString(), sb.toString());
    }
}
