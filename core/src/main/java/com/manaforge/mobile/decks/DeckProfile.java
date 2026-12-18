package com.manaforge.mobile.decks;

import com.manaforge.mobile.decks.CardTags.Theme;
import com.manaforge.mobile.store.Catalog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A deck read the way a Commander player reads one: what it is trying to do (archetype, themes, tribe), whether it has
 * the pieces every deck needs (ramp, draw, removal…) against the usual counts, how its mana holds up, how fast and how
 * interactive it is, which cards carry its plan and which do the least for it, and what to look at first. A port of the
 * server's DeckProfile, so the deck page's profile panel and the Wizard work offline.
 */
public record DeckProfile(
        String archetype,
        String archetypeBlurb,
        List<ThemeScore> themes,
        Tribe tribe,
        List<RoleStat> roles,
        ManaStats mana,
        Interaction interaction,
        Speed speed,
        List<CardScore> core,
        List<CardScore> weakest,
        List<Note> notes) {

    /**
     * A strategy the deck follows: how many cards serve it and how strongly (0–100) the deck leans on it, with how
     * many of those cards reward the strategy (payoffs) and how many feed it (enablers).
     */
    public record ThemeScore(String id, String label, String blurb, int cards, int strength, boolean commander,
            List<String> examples, int payoffs, int enablers) {}

    /** The creature type the deck is built around: its creatures of that type, and the cards that reward it. */
    public record Tribe(String type, int creatures, int payoffs) {}

    /** One role against the count players aim for. status is low, ok or high. */
    public record RoleStat(String id, String label, int count, int min, int max, String status, List<String> cards) {}

    /** For one colour: the share of coloured costs that ask for it and the share of mana sources that make it. */
    public record ColorStat(String color, int pips, int pipShare, int sources, int sourceShare, String status) {}

    public record ManaStats(int lands, int landMin, int landMax, int nonlands, double averageCmc, List<Integer> curve,
            int manaRocksAndDorks, List<ColorStat> colors) {}

    /** Answers to what opponents do: in total, at two mana or less, and at instant speed. */
    public record Interaction(int total, int cheap, int instantSpeed, String rating) {}

    /** How quickly the deck tends to develop and threaten, and what drives that. */
    public record Speed(String label, int score, int earlyPlays, int fastMana, int tutors, String detail) {}

    /** A card with how closely it fits the deck's plan (0–100), and why. */
    public record CardScore(String name, String scryfallId, int synergy, List<String> themes, List<String> roles) {}

    /** A finding: good (a strength), tip (worth a look) or warn (likely to hurt games). */
    public record Note(String level, String text) {}

    private static final Map<String, String> ROLE_LABELS = new LinkedHashMap<>();

    static {
        ROLE_LABELS.put("ramp", "Ramp");
        ROLE_LABELS.put("draw", "Card draw");
        ROLE_LABELS.put("removal", "Spot removal");
        ROLE_LABELS.put("wipe", "Board wipes");
        ROLE_LABELS.put("counter", "Counterspells");
        ROLE_LABELS.put("protection", "Protection");
        ROLE_LABELS.put("recursion", "Recursion");
        ROLE_LABELS.put("tutor", "Tutors");
        ROLE_LABELS.put("wincon", "Finishers");
        ROLE_LABELS.put("sacOutlet", "Sac outlets");
        ROLE_LABELS.put("tokenMaker", "Token makers");
        ROLE_LABELS.put("evasion", "Evasive creatures");
    }

    /** The counts a 100-card deck aims for; [min, max]. Sac outlets and the rest only show when the plan needs them. */
    private static final Map<String, int[]> COMMANDER_TARGETS = Map.of(
            "ramp", new int[] {10, 14},
            "draw", new int[] {10, 15},
            "removal", new int[] {7, 12},
            "wipe", new int[] {2, 4},
            "counter", new int[] {0, 8},
            "protection", new int[] {2, 7},
            "recursion", new int[] {2, 7},
            "tutor", new int[] {0, 6},
            "wincon", new int[] {3, 10});

    private static final List<String> COLORS = List.of("W", "U", "B", "R", "G");

    // ---- Reading a deck ---------------------------------------------------------------------------------------------

    public static DeckProfile of(List<DeckPower.Entry> all, String format) {
        List<DeckPower.Entry> entries = new ArrayList<>();
        for (DeckPower.Entry entry : all) {
            if (entry.zone().equals("mainboard") || entry.zone().equals("commander")) {
                entries.add(entry);
            }
        }
        boolean commanderFormat = "commander".equalsIgnoreCase(format)
                || entries.stream().anyMatch(e -> e.zone().equals("commander"));
        int total = entries.stream().mapToInt(DeckPower.Entry::quantity).sum();
        double scale = commanderFormat ? 1.0 : Math.max(0.4, total / 100.0);

        // Themes, weighted by copies; the commander counts four times, as it is always there.
        Map<String, Integer> themeCards = new HashMap<>();
        Map<String, Integer> themePayoffs = new HashMap<>();
        Map<String, Integer> themeEnablers = new HashMap<>();
        Map<String, List<String>> themeExamples = new HashMap<>();
        Set<String> commanderThemes = new HashSet<>();
        Set<String> commanderPayoffs = new HashSet<>();
        int nonlands = 0;
        for (DeckPower.Entry entry : entries) {
            Catalog.Card card = entry.card();
            boolean commander = entry.zone().equals("commander");
            int weight = commander ? 4 : entry.quantity();
            if (!CardTags.isLand(card)) {
                nonlands += entry.quantity();
            }
            Set<String> cardThemes = CardTags.themes(card);
            for (String id : cardThemes) {
                themeCards.merge(id, weight, Integer::sum);
                themeExamples.computeIfAbsent(id, k -> new ArrayList<>()).add(card.name());
                if (commander) {
                    commanderThemes.add(id);
                }
                if (CardTags.isLand(card)) {
                    themeEnablers.merge(id, entry.quantity(), Integer::sum);
                    continue;
                }
                CardTags.Fit fit = CardTags.fit(card, CardTags.theme(id));
                if (fit.payoff()) {
                    themePayoffs.merge(id, entry.quantity(), Integer::sum);
                    if (commander) {
                        commanderPayoffs.add(id);
                    }
                }
                if (fit.enabler()) {
                    themeEnablers.merge(id, entry.quantity(), Integer::sum);
                }
            }
        }
        int base = Math.max(1, nonlands);
        List<ThemeScore> themes = new ArrayList<>();
        for (Theme theme : CardTags.THEMES) {
            int count = themeCards.getOrDefault(theme.id(), 0);
            int payoffs = themePayoffs.getOrDefault(theme.id(), 0);
            int enablers = themeEnablers.getOrDefault(theme.id(), 0);
            boolean onCommander = commanderThemes.contains(theme.id());
            int threshold = (int) Math.round(6 * scale);
            if (count < threshold && !(onCommander && count >= 3)) {
                continue;
            }
            // A pile of artifacts with nothing that rewards artifacts is not an artifact deck; a pile of enter
            // abilities with nothing that blinks them is not a blink deck.
            boolean gated = switch (theme.gate()) {
                case PAYOFF -> payoffs >= 2 || commanderPayoffs.contains(theme.id());
                case ENABLER -> enablers >= 2 || (onCommander && enablers >= 1);
                case NONE -> true;
            };
            if (!gated) {
                continue;
            }
            int strength = (int) Math.min(100, Math.round(count * 260.0 / base) + (onCommander ? 15 : 0));
            List<String> examples = new ArrayList<>(new java.util.LinkedHashSet<>(themeExamples.get(theme.id())));
            if (examples.size() > 6) {
                examples = new ArrayList<>(examples.subList(0, 6));
            }
            themes.add(new ThemeScore(theme.id(), theme.label(), theme.blurb(), count, strength, onCommander,
                    examples, payoffs, enablers));
        }
        themes.sort(Comparator.comparingInt(ThemeScore::strength).reversed().thenComparing(ThemeScore::label));
        if (themes.size() > 5) {
            themes = new ArrayList<>(themes.subList(0, 5));
        }

        Tribe tribe = tribe(entries);

        // Roles.
        Map<String, List<String>> roleCards = new LinkedHashMap<>();
        for (String role : ROLE_LABELS.keySet()) {
            roleCards.put(role, new ArrayList<>());
        }
        for (DeckPower.Entry entry : entries) {
            for (String role : CardTags.roles(entry.card())) {
                for (int i = 0; i < entry.quantity(); i++) {
                    roleCards.get(role).add(entry.card().name());
                }
            }
        }
        boolean blue = entries.stream()
                .anyMatch(e -> e.zone().equals("commander") && e.card().colorIdentity().contains("U"))
                || (!commanderFormat && entries.stream().anyMatch(e -> e.card().colorIdentity().contains("U")));
        Set<String> themeIds = new HashSet<>();
        for (ThemeScore theme : themes) {
            themeIds.add(theme.id());
        }
        List<RoleStat> roles = new ArrayList<>();
        for (Map.Entry<String, String> role : ROLE_LABELS.entrySet()) {
            int count = roleCards.get(role.getKey()).size();
            int[] target = COMMANDER_TARGETS.get(role.getKey());
            if (target == null) {
                // Plan-specific roles: shown when the plan uses them, with the counts that plan wants.
                if (role.getKey().equals("sacOutlet") && themeIds.contains("aristocrats")) {
                    target = new int[] {3, 8};
                } else if (role.getKey().equals("tokenMaker") && themeIds.contains("tokens")) {
                    target = new int[] {10, 30};
                } else if (role.getKey().equals("evasion") && (themeIds.contains("voltron")
                        || themeIds.contains("combat"))) {
                    target = new int[] {6, 20};
                } else if (count == 0) {
                    continue;
                } else {
                    target = new int[] {0, 99};
                }
            }
            int min = (int) Math.round(target[0] * scale);
            int max = (int) Math.max(min, Math.round(target[1] * scale));
            if (role.getKey().equals("counter") && blue) {
                min = (int) Math.round(2 * scale);
            }
            String status = count < min ? "low" : count > max ? "high" : "ok";
            roles.add(new RoleStat(role.getKey(), role.getValue(), count, min, max, status,
                    distinctLimit(roleCards.get(role.getKey()), 40)));
        }

        ManaStats mana = mana(entries, commanderFormat, total, roleCards.get("ramp").size());
        Interaction interaction = interaction(entries, scale);
        Speed speed = speed(entries, mana);

        // Synergy of each card, to show what carries the plan and what does least for it.
        DeckProfile draft = new DeckProfile("", "", themes, tribe, roles, mana, interaction, speed, List.of(),
                List.of(), List.of());
        List<CardScore> scored = new ArrayList<>();
        for (DeckPower.Entry entry : entries) {
            Catalog.Card card = entry.card();
            if (CardTags.isLand(card) || entry.zone().equals("commander")) {
                continue;
            }
            scored.add(new CardScore(card.name(), card.scryfallId(), draft.synergy(card), themeLabels(card),
                    roleLabels(card)));
        }
        List<CardScore> core = new ArrayList<>();
        List<CardScore> sortedCore = new ArrayList<>(scored);
        sortedCore.sort(Comparator.comparingInt(CardScore::synergy).reversed().thenComparing(CardScore::name));
        for (CardScore s : sortedCore) {
            if (s.synergy() > 0 && core.size() < 12) {
                core.add(s);
            }
        }
        List<CardScore> weakest = new ArrayList<>();
        List<CardScore> sortedWeakest = new ArrayList<>(scored);
        sortedWeakest.sort(Comparator.comparingInt(CardScore::synergy).thenComparing(CardScore::name));
        for (CardScore s : sortedWeakest) {
            boolean keyRole = s.roles().stream().anyMatch(KEY_ROLE_LABELS::contains);
            if (s.synergy() < 15 && !keyRole && weakest.size() < 10) {
                weakest.add(s);
            }
        }

        DeckPower power = DeckPower.estimate(entries);
        String[] archetype = archetype(themes, tribe, roles, mana, interaction, power);
        List<Note> notes = notes(themes, tribe, roles, mana, interaction, speed, power, commanderFormat);
        return new DeckProfile(archetype[0], archetype[1], List.copyOf(themes), tribe, List.copyOf(roles), mana,
                interaction, speed, core, weakest, notes);
    }

    private static List<String> distinctLimit(List<String> items, int max) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String item : items) {
            if (seen.add(item)) {
                out.add(item);
                if (out.size() >= max) {
                    break;
                }
            }
        }
        return out;
    }

    /**
     * The plan a deck built around one card would follow, before any other card is chosen: that card's themes, and
     * its creature type when it rewards that type. Used to rank catalog cards by synergy when there is no deck yet.
     */
    public static DeckProfile seed(Catalog.Card key, String format) {
        DeckProfile base = of(List.of(new DeckPower.Entry(key, 1, "commander")), format);
        if (base.tribe() != null) {
            return base;
        }
        String type = CardTags.creatureTypes(key).stream().filter(t -> CardTags.caresAbout(key, t)).findFirst()
                .orElse(null);
        if (type == null) {
            return base;
        }
        return new DeckProfile(base.archetype(), base.archetypeBlurb(), base.themes(), new Tribe(type, 1, 1),
                base.roles(), base.mana(), base.interaction(), base.speed(), base.core(), base.weakest(), base.notes());
    }

    private static final Set<String> KEY_ROLE_LABELS = Set.of(
            "Ramp", "Card draw", "Spot removal", "Board wipes", "Counterspells", "Protection", "Tutors", "Finishers");

    // ---- Synergy ------------------------------------------------------------------------------------------------------

    /** How much a theme counts by its rank in the deck: the main theme most, the fifth least. */
    private static final double[] RANK_WEIGHT = {1.0, 0.5, 0.35, 0.25, 0.2};

    /**
     * How closely a card, in the deck or not, fits this deck's plan: 0 when it serves none of its themes, up to 100 for
     * a card that serves its main themes and its tribe.
     */
    public int synergy(Catalog.Card card) {
        double themeScore = 0;
        if (!themes.isEmpty()) {
            Set<String> cardThemes = CardTags.themes(card);
            double raw = 0;
            for (int i = 0; i < themes.size(); i++) {
                ThemeScore theme = themes.get(i);
                if (cardThemes.contains(theme.id())) {
                    raw += theme.strength() * RANK_WEIGHT[Math.min(i, RANK_WEIGHT.length - 1)]
                            * (theme.commander() ? 1.15 : 1.0);
                }
            }
            double ideal = themes.get(0).strength() + (themes.size() > 1 ? themes.get(1).strength() * 0.5 : 0);
            themeScore = Math.min(1.0, raw / Math.max(1, ideal));
        }
        if (tribe == null) {
            return (int) Math.round(themeScore * 100);
        }
        double score = themeScore * 45;
        if (CardTags.isOfType(card, tribe.type())) {
            score += 40;
        }
        if (CardTags.caresAbout(card, tribe.type())) {
            score += 15;
        }
        return (int) Math.min(100, Math.round(score));
    }

    /** The labels of the deck's themes this card serves. */
    public List<String> servedThemes(Catalog.Card card) {
        Set<String> cardThemes = CardTags.themes(card);
        List<String> served = new ArrayList<>();
        for (ThemeScore theme : themes) {
            if (cardThemes.contains(theme.id())) {
                served.add(theme.label());
            }
        }
        if (tribe != null && (CardTags.isOfType(card, tribe.type()) || CardTags.caresAbout(card, tribe.type()))) {
            served.add(tribe.type() + " tribal");
        }
        return served;
    }

    static List<String> themeLabels(Catalog.Card card) {
        List<String> labels = new ArrayList<>();
        for (String id : CardTags.themes(card)) {
            labels.add(CardTags.theme(id).label());
        }
        return labels;
    }

    static List<String> roleLabels(Catalog.Card card) {
        List<String> labels = new ArrayList<>();
        for (String id : CardTags.roles(card)) {
            labels.add(ROLE_LABELS.getOrDefault(id, id));
        }
        return labels;
    }

    public static String roleLabel(String role) {
        return ROLE_LABELS.getOrDefault(role, role);
    }

    // ---- Parts --------------------------------------------------------------------------------------------------------

    private static Tribe tribe(List<DeckPower.Entry> entries) {
        Map<String, Integer> types = new HashMap<>();
        int creatures = 0;
        for (DeckPower.Entry entry : entries) {
            if (!CardTags.isCreature(entry.card())) {
                continue;
            }
            creatures += entry.quantity();
            for (String type : CardTags.creatureTypes(entry.card())) {
                types.merge(type, entry.quantity() * (entry.zone().equals("commander") ? 3 : 1), Integer::sum);
            }
        }
        String best = null;
        int bestCount = 0;
        for (Map.Entry<String, Integer> type : types.entrySet()) {
            if (type.getValue() > bestCount || (type.getValue() == bestCount && best != null
                    && type.getKey().compareTo(best) < 0)) {
                best = type.getKey();
                bestCount = type.getValue();
            }
        }
        if (best == null) {
            return null;
        }
        String chosen = best;
        // Changelings are every type: they join the count once the type is chosen.
        int members = bestCount + entries.stream()
                .filter(e -> CardTags.isCreature(e.card()) && CardTags.isChangeling(e.card())
                        && !CardTags.creatureTypes(e.card()).stream().anyMatch(t -> t.equalsIgnoreCase(chosen)))
                .mapToInt(DeckPower.Entry::quantity).sum();
        int payoffs = (int) entries.stream().filter(e -> CardTags.caresAbout(e.card(), chosen)).count();
        boolean commanderCares = entries.stream()
                .anyMatch(e -> e.zone().equals("commander") && CardTags.caresAbout(e.card(), chosen));
        // Many creatures that share a type by chance (Humans, Wizards) are not a tribal deck without cards that
        // reward the type.
        boolean many = members >= 10 && members * 100 >= creatures * 35;
        if (!(commanderCares && members >= 6) && !(many && payoffs >= 2) && !(payoffs >= 3 && members >= 8)) {
            return null;
        }
        return new Tribe(chosen, members, payoffs);
    }

    private static ManaStats mana(List<DeckPower.Entry> entries, boolean commanderFormat, int total, int ramp) {
        int lands = 0;
        int nonlands = 0;
        double cmcSum = 0;
        int[] curve = new int[8];
        int rocks = 0;
        Map<String, Integer> pips = new LinkedHashMap<>();
        Map<String, Integer> sources = new LinkedHashMap<>();
        for (String c : COLORS) {
            pips.put(c, 0);
            sources.put(c, 0);
        }
        for (DeckPower.Entry entry : entries) {
            Catalog.Card card = entry.card();
            int q = entry.quantity();
            boolean land = CardTags.isLand(card);
            if (land) {
                lands += q;
            } else if (!entry.zone().equals("commander")) {
                nonlands += q;
                cmcSum += card.cmc() * q;
                curve[(int) Math.min(7, Math.max(0, Math.floor(card.cmc())))] += q;
            }
            String cost = card.manaCost() == null ? "" : card.manaCost().toUpperCase(Locale.ROOT);
            for (String c : COLORS) {
                int n = count(cost, "{" + c + "}") + count(cost, "/" + c + "}") + count(cost, "{" + c + "/");
                pips.merge(c, n * q, Integer::sum);
            }
            Set<String> made = CardTags.produces(card);
            boolean makesMana = land || (!made.isEmpty() && CardTags.roles(card).contains("ramp"));
            if (makesMana) {
                for (String c : COLORS) {
                    if (made.contains(c)) {
                        sources.merge(c, q, Integer::sum);
                    }
                }
                if (!land) {
                    rocks += q;
                }
            }
        }
        double avg = nonlands == 0 ? 0 : cmcSum / nonlands;
        int landMin;
        int landMax;
        if (commanderFormat) {
            landMin = (int) Math.round(33 + Math.max(0, avg - 2.5) * 2.5 - Math.max(0, ramp - 10) * 0.35);
            landMin = Math.max(30, Math.min(38, landMin));
            landMax = landMin + 4;
        } else {
            double share = total / 60.0;
            landMin = (int) Math.round((20 + Math.max(0, avg - 2.0) * 2) * share);
            landMax = landMin + (int) Math.round(3 * share);
        }
        int pipTotal = pips.values().stream().mapToInt(Integer::intValue).sum();
        int sourceTotal = COLORS.stream().filter(c -> pips.get(c) > 0).mapToInt(sources::get).sum();
        List<ColorStat> colors = new ArrayList<>();
        for (String c : COLORS) {
            int p = pips.get(c);
            if (p == 0) {
                continue;
            }
            int s = sources.get(c);
            int pipShare = pipTotal == 0 ? 0 : Math.round(p * 100f / pipTotal);
            int sourceShare = sourceTotal == 0 ? 0 : Math.round(s * 100f / sourceTotal);
            boolean few = s < (commanderFormat ? 12 : 8);
            boolean behind = sourceShare + 10 < pipShare && s < (commanderFormat ? 20 : 14);
            String status = few || behind ? "low" : "ok";
            colors.add(new ColorStat(c, p, pipShare, s, sourceShare, status));
        }
        List<Integer> curveList = new ArrayList<>();
        for (int n : curve) {
            curveList.add(n);
        }
        return new ManaStats(lands, landMin, landMax, nonlands, Math.round(avg * 100) / 100.0, curveList, rocks,
                colors);
    }

    private static Interaction interaction(List<DeckPower.Entry> entries, double scale) {
        int total = 0;
        int cheap = 0;
        int instant = 0;
        for (DeckPower.Entry entry : entries) {
            Set<String> roles = CardTags.roles(entry.card());
            if (!(roles.contains("removal") || roles.contains("counter") || roles.contains("wipe"))) {
                continue;
            }
            total += entry.quantity();
            if (entry.card().cmc() <= 2) {
                cheap += entry.quantity();
            }
            if (CardTags.instantSpeed(entry.card())) {
                instant += entry.quantity();
            }
        }
        double t = total / scale;
        String rating = t >= 18 ? "Heavy" : t >= 12 ? "Solid" : t >= 8 ? "Light" : "Thin";
        return new Interaction(total, cheap, instant, rating);
    }

    private static Speed speed(List<DeckPower.Entry> entries, ManaStats mana) {
        int early = 0;
        int fast = 0;
        int tutors = 0;
        for (DeckPower.Entry entry : entries) {
            Catalog.Card card = entry.card();
            if (!CardTags.isLand(card) && card.cmc() <= 2) {
                early += entry.quantity();
            }
            if (DeckPower.flags(card).contains("Fast mana")) {
                fast += entry.quantity();
            }
            if (CardTags.roles(card).contains("tutor")) {
                tutors += entry.quantity();
            }
        }
        double score = 40 - (mana.averageCmc() - 3.0) * 18 + fast * 7 + tutors * 3 + (early - 18) * 0.6
                + (mana.manaRocksAndDorks() - 8) * 0.8;
        if (fast == 0 && tutors < 2) {
            score = Math.min(score, 74);
        }
        int s = (int) Math.max(0, Math.min(100, Math.round(score)));
        String label = s >= 80 ? "Explosive" : s >= 60 ? "Fast" : s >= 38 ? "Medium" : "Slow";
        String detail = String.format(Locale.ROOT, "Average mana value %.2f, %d plays at two or less, %d fast mana, %d tutors.",
                mana.averageCmc(), early, fast, tutors);
        return new Speed(label, s, early, fast, tutors, detail);
    }

    private static String[] archetype(List<ThemeScore> themes, Tribe tribe, List<RoleStat> roles, ManaStats mana,
            Interaction interaction, DeckPower power) {
        List<String> parts = new ArrayList<>();
        String blurb;
        if (tribe != null) {
            parts.add(tribe.type() + " Tribal");
        }
        List<ThemeScore> strong = new ArrayList<>();
        int limit = tribe == null ? 2 : 1;
        for (ThemeScore theme : themes) {
            if (theme.strength() >= 30 && strong.size() < limit) {
                strong.add(theme);
            }
        }
        for (ThemeScore theme : strong) {
            parts.add(theme.label());
        }
        if (parts.isEmpty()) {
            int counters = role(roles, "counter");
            int wipes = role(roles, "wipe");
            int ramp = role(roles, "ramp");
            if (counters + wipes >= 10 && interaction.total() >= 18) {
                parts.add("Control");
            } else if (mana.averageCmc() <= 2.6) {
                parts.add("Aggro");
            } else if (ramp >= 14 && mana.averageCmc() >= 3.4) {
                parts.add("Ramp / Big Mana");
            } else {
                parts.add("Midrange");
            }
        }
        if (power.combos() > 0) {
            parts.add("Combo");
        }
        String name = String.join(" · ", parts);
        if (tribe != null) {
            blurb = "Builds around " + tribe.type() + " creatures and the cards that reward them.";
        } else if (!strong.isEmpty()) {
            blurb = strong.get(0).blurb();
        } else if (name.startsWith("Control")) {
            blurb = "Answers everything, then wins late with few threats.";
        } else if (name.startsWith("Aggro")) {
            blurb = "Cheap threats that pressure the table early.";
        } else if (name.startsWith("Ramp")) {
            blurb = "Accelerates into big spells ahead of the table.";
        } else {
            blurb = "A good-stuff mix of threats and answers with no single engine.";
        }
        return new String[] {name, blurb};
    }

    private static List<Note> notes(List<ThemeScore> themes, Tribe tribe, List<RoleStat> roles, ManaStats mana,
            Interaction interaction, Speed speed, DeckPower power, boolean commanderFormat) {
        List<Note> notes = new ArrayList<>();
        if (mana.lands() < mana.landMin()) {
            notes.add(new Note("warn", "Only " + mana.lands() + " lands; with this curve aim for " + mana.landMin()
                    + "–" + mana.landMax() + ". Expect missed land drops."));
        } else if (mana.lands() > mana.landMax()) {
            notes.add(new Note("tip", mana.lands() + " lands is on the high side for this curve (" + mana.landMin()
                    + "–" + mana.landMax() + "); a few could be spells, or lands that do something."));
        }
        for (ColorStat color : mana.colors()) {
            if (color.status().equals("low")) {
                notes.add(new Note("warn", colorName(color.color()) + " is " + color.pipShare()
                        + "% of your coloured costs but " + color.sourceShare() + "% of your sources (" + color.sources()
                        + "). Add " + colorName(color.color()).toLowerCase(Locale.ROOT) + " sources."));
            }
        }
        for (RoleStat role : roles) {
            if (role.status().equals("low") && role.min() > 0) {
                notes.add(new Note(role.id().equals("ramp") || role.id().equals("draw") ? "warn" : "tip",
                        role.label() + ": " + role.count() + ", below the usual " + role.min() + "–" + role.max() + "."));
            }
        }
        if (mana.averageCmc() >= 3.8 && role(roles, "ramp") < 12) {
            notes.add(new Note("warn", "A heavy curve (average " + mana.averageCmc() + ") wants 12 or more ramp pieces."));
        }
        if (interaction.cheap() < 4 && commanderFormat) {
            notes.add(new Note("tip", "Few answers at two mana or less (" + interaction.cheap()
                    + "). Cheap interaction keeps you alive while you develop."));
        }
        if (role(roles, "wipe") == 0 && commanderFormat) {
            notes.add(new Note("tip", "No board wipes: a wide opposing board has no reset button."));
        }
        if (!themes.isEmpty() && themes.get(0).strength() >= 45) {
            notes.add(new Note("good", "Focused plan: " + themes.get(0).cards() + " cards push "
                    + themes.get(0).label() + "."));
        } else if (themes.isEmpty() && tribe == null) {
            notes.add(new Note("tip", "No clear theme: a few more cards that share a mechanic would make draws more consistent."));
        }
        for (ThemeScore theme : themes) {
            if (theme.strength() < 30) {
                continue;
            }
            CardTags.Theme known = CardTags.theme(theme.id());
            if (!known.payoffs().isEmpty() && theme.payoffs() < 3 && theme.enablers() >= 8) {
                notes.add(new Note("tip", theme.label() + ": " + theme.enablers() + " cards feed it but only "
                        + theme.payoffs() + " reward it. A few more payoffs turn the pieces into an engine."));
            } else if (!known.enablers().isEmpty() && theme.enablers() < 3 && theme.payoffs() >= 6) {
                notes.add(new Note("tip", theme.label() + ": " + theme.payoffs() + " payoffs but only "
                        + theme.enablers() + " cards that set them off. Add enablers so the payoffs do something."));
            }
        }
        if (tribe != null && tribe.payoffs() < 4) {
            notes.add(new Note("tip", tribe.type() + " tribal with only " + tribe.payoffs()
                    + " payoffs (lords, tribal draw). More payoffs make the type count."));
        }
        if (power.combos() > 0) {
            notes.add(new Note("tip", "Holds a known two-card combo; tell your table at Rule 0."));
        }
        if (speed.label().equals("Slow") && interaction.rating().equals("Thin")) {
            notes.add(new Note("warn", "Slow and light on interaction: faster tables will run past it."));
        }
        return notes;
    }

    private static int role(List<RoleStat> roles, String id) {
        for (RoleStat r : roles) {
            if (r.id().equals(id)) {
                return r.count();
            }
        }
        return 0;
    }

    private static String colorName(String c) {
        return switch (c) {
            case "W" -> "White";
            case "U" -> "Blue";
            case "B" -> "Black";
            case "R" -> "Red";
            default -> "Green";
        };
    }

    private static int count(String text, String part) {
        int n = 0;
        int i = text.indexOf(part);
        while (i >= 0) {
            n++;
            i = text.indexOf(part, i + part.length());
        }
        return n;
    }
}
