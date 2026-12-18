package com.manaforge.mobile.decks;

import com.manaforge.mobile.store.Catalog;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a card does in a deck, read from its rules text and type line: its roles (ramp, removal, card draw…) and the
 * strategies it belongs to (tokens, aristocrats, +1/+1 counters…). A port of the server's CardTags, so the phone's deck
 * page, profile and Wizard count the same cards and show the same tags offline as the server does online.
 */
public final class CardTags {

    /**
     * Which side of a theme must be present before a deck counts as playing it. PAYOFF: cards that merely are the
     * type (any artifact, any instant) do not make the theme without cards that reward them. ENABLER: cards that reward
     * it (creatures with an enter ability) do not make a blink deck without cards that blink. NONE: either side counts.
     */
    public enum Gate { PAYOFF, ENABLER, NONE }

    /**
     * A deck strategy: how players name it, the phrases of the cards that reward it (payoffs) and of the cards that
     * feed it (enablers), the card types that feed it, and what it does.
     */
    public record Theme(String id, String label, List<String> payoffs, List<String> enablers, List<String> types,
            Gate gate, String blurb) {

        /** Every phrase of the theme, payoffs and enablers, as the catalog search looks for them. */
        public List<String> phrases() {
            List<String> all = new ArrayList<>(payoffs);
            all.addAll(enablers);
            return all;
        }
    }

    /** How a card serves one theme. */
    public record Fit(boolean payoff, boolean enabler) {}

    /** The strategies a deck is built around, most specific first. */
    public static final List<Theme> THEMES = List.of(
            new Theme("tokens", "Tokens",
                    List.of("tokens you control", "token you control", "for each creature you control",
                            "whenever a creature you control enters", "whenever another creature you control enters",
                            "whenever one or more creatures you control enter",
                            "whenever one or more other creatures you control enter", "creatures you control get +",
                            "convoke"),
                    List.of("creature token", "populate", "amass"), List.of(), Gate.NONE,
                    "Goes wide with token makers and rewards a full board."),
            new Theme("aristocrats", "Aristocrats",
                    List.of("whenever a creature you control dies", "whenever another creature you control dies",
                            "whenever another creature dies", "whenever a creature dies", "or another creature dies",
                            "another creature you control dies", "creature you control dies",
                            "whenever one or more creatures you control die", "whenever you sacrifice"),
                    List.of("sacrifice a creature", "sacrifice another creature", "sacrifice an artifact or creature",
                            "sacrifice a permanent", "sacrifice another permanent"),
                    List.of(), Gate.NONE,
                    "Sacrifices its own creatures for value and drains the table as they die."),
            new Theme("counters", "+1/+1 Counters",
                    List.of("with a +1/+1 counter on it", "for each +1/+1 counter", "whenever one or more +1/+1 counters",
                            "+1/+1 counters would be put", "proliferate", "double the number of +1/+1 counters",
                            "with +1/+1 counters on them"),
                    List.of("+1/+1 counter"), List.of(), Gate.NONE,
                    "Grows creatures with +1/+1 counters and multiplies them."),
            new Theme("spellslinger", "Spellslinger",
                    List.of("whenever you cast an instant", "whenever you cast a sorcery", "instant or sorcery spell",
                            "instant and sorcery spells", "whenever you cast a noncreature spell", "magecraft", "prowess",
                            "copy target instant", "copy that spell", "storm"),
                    List.of(), List.of("instant", "sorcery"), Gate.PAYOFF,
                    "Chains instants and sorceries and rewards every spell cast."),
            new Theme("graveyard", "Graveyard",
                    List.of("from your graveyard", "cards in your graveyard", "card from your graveyard", "flashback",
                            "unearth", "escape", "embalm", "eternalize", "disturb", "delve"),
                    List.of("mill", "surveil", "dredge"), List.of(), Gate.NONE,
                    "Fills its graveyard and uses it as a second hand."),
            new Theme("reanimator", "Reanimator",
                    List.of("from your graveyard to the battlefield", "from a graveyard onto the battlefield",
                            "from your graveyard onto the battlefield", "put target creature card from a graveyard"),
                    List.of(), List.of(), Gate.NONE,
                    "Cheats big creatures from the graveyard onto the battlefield."),
            new Theme("landfall", "Landfall",
                    List.of("landfall", "whenever a land enters", "whenever a land you control enters",
                            "whenever one or more lands you control enter", "whenever one or more lands enter"),
                    List.of("play an additional land", "play two additional lands", "additional land",
                            "land card from your graveyard", "play lands from your graveyard"),
                    List.of(), Gate.NONE,
                    "Plays extra lands and triggers on every one."),
            new Theme("lifegain", "Lifegain",
                    List.of("whenever you gain life", "if you gained life", "you gained life this turn",
                            "for each 1 life you gained", "life you gained"),
                    List.of("gain life", "gains life", "lifelink", "you gain"), List.of(), Gate.NONE,
                    "Gains life every turn and turns it into threats."),
            new Theme("artifacts", "Artifacts",
                    List.of("artifact you control", "artifacts you control", "artifact spell", "whenever an artifact",
                            "affinity for artifacts", "improvise", "metalcraft", "for each artifact",
                            "if you control an artifact", "artifact creatures you control", "sacrifice an artifact"),
                    List.of(), List.of("artifact"), Gate.PAYOFF,
                    "Leans on artifacts as threats, engines and mana."),
            new Theme("enchantress", "Enchantress",
                    List.of("enchantment spell", "whenever you cast an enchantment", "constellation",
                            "enchantments you control", "whenever an enchantment", "for each enchantment"),
                    List.of(), List.of("enchantment"), Gate.PAYOFF,
                    "Draws cards off enchantments and wins with them."),
            new Theme("voltron", "Voltron",
                    List.of("equipped creature gets", "equipped creature has", "enchanted creature gets +",
                            "whenever equipped creature", "double strike", "commander damage", "for each aura",
                            "for each equipment", "auras you control", "equipment you control", "aura spells"),
                    List.of("equip {", "attach"), List.of("equipment"), Gate.NONE,
                    "Suits up one creature, often the commander, and wins with it."),
            new Theme("blink", "Blink",
                    List.of(),
                    List.of("then return it to the battlefield", "then return that card to the battlefield",
                            "return it to the battlefield", "return that card to the battlefield",
                            "return those cards to the battlefield", "flicker", "exile another target creature you control",
                            "exile target creature you control, then return"),
                    List.of(), Gate.ENABLER,
                    "Exiles and returns creatures to reuse their enter abilities."),
            new Theme("treasure", "Treasure", List.of("treasure"), List.of(), List.of(), Gate.NONE,
                    "Makes Treasure for mana and turns it into value."),
            new Theme("wheels", "Wheels & Draw",
                    List.of("each player discards their hand", "whenever you draw", "draw your second card",
                            "each player draws", "whenever an opponent draws"),
                    List.of(), List.of(), Gate.NONE,
                    "Draws piles of cards and punishes the table for it."),
            new Theme("discard", "Discard",
                    List.of("discards a card", "each opponent discards", "target player discards",
                            "target opponent discards", "madness"),
                    List.of(), List.of(), Gate.NONE,
                    "Strips opponents' hands or profits from discarding."),
            new Theme("mill", "Mill",
                    List.of("target player mills", "each opponent mills", "target opponent mills", "mills that many"),
                    List.of(), List.of(), Gate.NONE,
                    "Wins by emptying opponents' libraries."),
            new Theme("combat", "Go-wide Combat",
                    List.of("creatures you control get +", "extra combat", "additional combat",
                            "whenever one or more creatures you control attack", "attacking creatures", "battle cry",
                            "myriad", "gain trample"),
                    List.of(), List.of(), Gate.NONE,
                    "Swings with everything and pumps the team."),
            new Theme("superfriends", "Superfriends",
                    List.of("planeswalker you control", "planeswalkers you control", "loyalty abilit", "loyalty counter"),
                    List.of(), List.of("planeswalker"), Gate.NONE,
                    "Protects a crew of planeswalkers and ticks them up."),
            new Theme("grouphug", "Group Hug",
                    List.of("each player may", "each player draws", "each player adds", "each player gains"),
                    List.of(), List.of(), Gate.NONE,
                    "Helps every player and wins in the chaos."),
            new Theme("stax", "Stax",
                    List.of("can't untap", "don't untap", "costs {1} more", "costs {2} more", "each player can't",
                            "players can't", "can't cast more than", "can't search"),
                    List.of(), List.of(), Gate.NONE,
                    "Locks the table down with taxes and restrictions."),
            new Theme("dragons", "Big Flyers", List.of("flying"), List.of(), List.of("dragon", "angel", "demon"),
                    Gate.NONE, "Lands huge evasive threats."));

    /** Roles every deck fills, with how players count them. */
    public static final List<String> ROLES = List.of(
            "ramp", "draw", "removal", "wipe", "counter", "protection", "recursion", "tutor", "wincon", "sacOutlet",
            "tokenMaker", "evasion");

    private static final List<String> CREATURE_TYPES_SKIP = List.of(
            "legendary", "creature", "artifact", "enchantment", "snow", "basic", "token", "—", "-", "tribal", "kindred");

    /** Phrases matched as whole words: they hide inside other words ("mill" in "Millstone", "storm" in "Stormcrow"). */
    private static final Set<String> WHOLE_WORDS = Set.of("mill", "storm", "escape", "flicker", "madness", "myriad",
            "attach", "treasure", "prowess", "convoke", "populate", "amass", "delve", "disturb", "unearth", "embalm",
            "eternalize", "flashback", "surveil", "dredge", "improvise", "metalcraft", "constellation", "landfall",
            "lifelink", "flying");

    private static final Pattern ADDS_MANA = Pattern.compile("\\badd (\\{[wubrgcx0-9]|one mana|two mana|three mana|x mana|"
            + "an amount of|mana)");
    private static final Pattern FETCHES_LAND_TO_PLAY = Pattern.compile(
            "search your library for [^.]*?(land|plains|island|swamp|mountain|forest)[^.]*?(onto|put [^.]*?onto) the battlefield");
    private static final Pattern DRAWS = Pattern.compile(
            "\\bdraws? (a|an|one|two|three|four|five|six|seven|x|that many|\\d+|cards?|additional)\\b");
    private static final Pattern WIPE = Pattern.compile(
            "destroy all (creatures|nonland|other|artifacts|enchantments|permanents|planeswalkers|attacking|tapped|nontoken|"
                    + "noncreature|creatures and)"
                    + "|exile all (creatures|nonland|other creatures|artifacts|enchantments|permanents|attacking)"
                    + "|destroy each (creature|nonland|other|artifact|enchantment|permanent)"
                    + "|exile each (creature|nonland|other|opponent's)"
                    + "|damage to each creature|each creature gets -|all creatures get -|creatures your opponents control get -"
                    + "|return all [^.]*?to their owners'? hands?|each player sacrifices all");
    private static final Pattern TARGETED = Pattern.compile("(destroy|exile) (another |up to (one|two|three|x) )?target ([^.]*)");
    private static final Pattern DAMAGE_REMOVAL = Pattern.compile(
            "damage[^.]*? to (any target|(another |up to (one|two|three|x) |each )?(other )?target (creature|planeswalker|"
                    + "attacking|blocking|nonland|permanent|artifact|tapped|flying|battle))");
    private static final Pattern FIGHT = Pattern.compile("\\bfights? (up to one |another )?(other )?target");
    private static final Pattern BOUNCE = Pattern.compile("return (up to (one|two) )?(another )?target ([^.]*?)to its owner's hand");
    private static final Pattern PROTECTION_WORD = Pattern.compile(
            "hexproof|indestructible|protection from|phase out|phases out|shroud|can't be countered|ward \\{|ward—"
                    + "|umbra armor|totem armor|can't be the targets?");
    private static final Pattern PROTECTION_GRANT = Pattern.compile(
            "target (creature|permanent|artifact|planeswalker)|creatures you control|permanents you control|equipped creature"
                    + "|enchanted (creature|permanent)|each creature you control|other creatures|you control gain|you control have"
                    + "|your commander|\\byou (gain|have) (hexproof|shroud|protection)|spells you control can't be countered"
                    + "|spells you cast can't be countered|creature spells you control|that spell can't be countered"
                    + "|each other|nonland permanents you control|you and permanents");
    private static final Pattern ENTER_ABILITY = Pattern.compile(
            "when (this (creature|permanent|artifact|enchantment)|it) enters|whenever this creature enters");

    private CardTags() {}

    public static String text(Catalog.Card card) {
        return (card.oracleText() == null ? "" : card.oracleText()).toLowerCase(Locale.ROOT);
    }

    public static String type(Catalog.Card card) {
        return (card.typeLine() == null ? "" : card.typeLine()).toLowerCase(Locale.ROOT);
    }

    public static boolean isLand(Catalog.Card card) {
        return type(card).split("//")[0].contains("land");
    }

    public static boolean isCreature(Catalog.Card card) {
        return type(card).contains("creature");
    }

    /** Whether the text holds the phrase, as a whole word where it could hide inside another word. */
    static boolean has(String text, String phrase) {
        if (!WHOLE_WORDS.contains(phrase)) {
            return text.contains(phrase);
        }
        return Pattern.compile("\\b" + Pattern.quote(phrase) + "\\b").matcher(text).find();
    }

    private static boolean any(String text, List<String> phrases) {
        for (String phrase : phrases) {
            if (has(text, phrase)) {
                return true;
            }
        }
        return false;
    }

    /** The text with the clauses that deny an effect taken out ("can't gain life"), so they do not read as the effect. */
    private static String withoutDenials(String text) {
        return text.replaceAll("can't gain life|don't gain life|would gain life[^.]*|gains no life|can't draw|would draw[^.]*",
                " ");
    }

    /** How the card serves a theme: as a payoff, an enabler, both or neither. */
    public static Fit fit(Catalog.Card card, Theme theme) {
        String text = withoutDenials(text(card));
        String type = type(card);
        boolean payoff = any(text, theme.payoffs());
        boolean enabler = any(text, theme.enablers()) || theme.types().stream().anyMatch(type::contains);
        switch (theme.id()) {
            case "tokens" -> enabler |= makesCreatureTokens(text);
            case "aristocrats" -> enabler |= comesBackByItself(card, text);
            case "counters" -> enabler = enabler && (text.contains("put") || text.contains("enters with")
                    || text.contains("+1/+1 counter on each") || text.contains("+1/+1 counters on"));
            case "lifegain" -> enabler = enabler && (has(text, "lifelink")
                    || Pattern.compile("\\bgains? (\\d+|x|that much|life|an amount)").matcher(text).find());
            case "blink" -> payoff = ENTER_ABILITY.matcher(text).find()
                    || text.contains("when " + shortName(card) + " enters");
            case "dragons" -> {
                boolean bigType = type.contains("dragon") || type.contains("angel") || type.contains("demon");
                payoff = (payoff && power(card) >= 5) || bigType;
                enabler = false;
            }
            case "treasure" -> payoff = payoff && !text.contains("treasure you control can't");
            default -> {}
        }
        if (theme.id().equals("graveyard") && payoff && !enabler) {
            // "Exile target card from a graveyard" is graveyard hate, not a graveyard plan.
            payoff = !text.matches("(?s).*exile (target|all|each)[^.]*graveyard.*") || text.contains("cast");
        }
        return new Fit(payoff, enabler);
    }

    /** The themes this card belongs to, as payoff or enabler, as theme ids. */
    public static Set<String> themes(Catalog.Card card) {
        Set<String> found = new LinkedHashSet<>();
        if (isLand(card)) {
            String text = text(card);
            boolean fetch = text.contains("sacrifice") && text.contains("search your library for");
            if (has(text, "landfall") || text.contains("whenever a land") || text.contains("additional land") || fetch) {
                found.add("landfall");
            }
            return found;
        }
        for (Theme theme : THEMES) {
            Fit fit = fit(card, theme);
            if (fit.payoff() || fit.enabler()) {
                found.add(theme.id());
            }
        }
        return found;
    }

    /** Creature tokens, the kind a go-wide deck counts. Treasure, Clue, Food and the like are not bodies. */
    private static boolean makesCreatureTokens(String text) {
        return Pattern.compile("create[^.]*?creature tokens?").matcher(text).find();
    }

    /** A creature that comes back from the graveyard by itself is sacrifice fodder an aristocrats deck wants. */
    private static boolean comesBackByItself(Catalog.Card card, String text) {
        return isCreature(card) && (text.contains("cast this card from your graveyard")
                || text.contains("from your graveyard to the battlefield")
                || text.contains("from your graveyard onto the battlefield"))
                && (text.contains("this card") || text.contains("return this creature")
                        || text.contains(shortName(card)));
    }

    private static String shortName(Catalog.Card card) {
        return card.name().toLowerCase(Locale.ROOT).split(",")[0].split(" // ")[0];
    }

    /** The jobs this card does. */
    public static Set<String> roles(Catalog.Card card) {
        String text = withoutDenials(text(card));
        String type = type(card);
        Set<String> roles = new LinkedHashSet<>();
        boolean land = isLand(card);
        if (!land && (ADDS_MANA.matcher(text).find() || FETCHES_LAND_TO_PLAY.matcher(text).find()
                || (text.contains("create") && has(text, "treasure")) || text.contains("additional land"))) {
            roles.add("ramp");
        }
        String drawText = text.replaceAll("(an )?opponents? draws?[^.]*", " ").replaceAll("each player draws[^.]*", " draws a card ");
        if (DRAWS.matcher(drawText).find() || has(text, "investigate") || text.contains("draw cards")
                || (text.contains("exile the top") && (text.contains("you may play") || text.contains("you may cast")))) {
            roles.add("draw");
        }
        if (WIPE.matcher(text).find()) {
            roles.add("wipe");
        } else if (isRemoval(text, type)) {
            roles.add("removal");
        }
        if (Pattern.compile("\\bcounter target (spell|creature spell|noncreature spell|instant|sorcery|artifact|enchantment|"
                + "activated|triggered|ability|planeswalker|legendary|multicolored|colorless|green|blue|black|red|white)")
                .matcher(text).find() || text.contains("counter that spell") || text.contains("counter it")) {
            roles.add("counter");
        }
        if (grantsProtection(text)) {
            roles.add("protection");
        }
        if (text.contains("from your graveyard to your hand") || text.contains("from your graveyard to the battlefield")
                || text.contains("from your graveyard onto the battlefield")
                || Pattern.compile("return (target|up to \\w+ target|another target|all|those)[^.]*cards? from your graveyard")
                        .matcher(text).find()) {
            roles.add("recursion");
        }
        if (!land && (DeckPower.isTutor(text) || text.contains("search your library and/or graveyard for a"))) {
            roles.add("tutor");
        }
        if (text.contains("you win the game") || text.contains("each opponent loses")
                || text.contains("extra combat") || text.contains("additional combat")
                || (text.contains("creatures you control") && text.contains("trample") && text.contains("+x/+x"))
                || (text.contains("creatures you control get +") && text.contains("trample"))
                || text.contains("gain control of all")
                || (text.contains("double") && text.contains("damage")) || text.contains("infect")
                || (isCreature(card) && power(card) >= 7)) {
            roles.add("wincon");
        }
        if (text.contains("sacrifice a creature:") || text.contains("sacrifice another creature:")
                || text.contains("sacrifice a creature, ") || text.contains("sacrifice an artifact or creature:")
                || text.contains("sacrifice a permanent:") || text.contains("sacrifice another permanent:")) {
            roles.add("sacOutlet");
        }
        if (text.contains("create") && text.contains("token")) {
            roles.add("tokenMaker");
        }
        if (isCreature(card) && evasive(card, text)) {
            roles.add("evasion");
        }
        return roles;
    }

    /** Answers one opposing permanent: destroys, exiles, burns, fights, shrinks, bounces, steals, tucks or edicts it. */
    private static boolean isRemoval(String text, String type) {
        Matcher targeted = TARGETED.matcher(text);
        while (targeted.find()) {
            String what = targeted.group(4);
            boolean own = what.matches("(?s)^(\\w+ )?(creature|permanent|artifact|enchantment|token)s? you control\\b.*");
            if (!own && !what.contains("graveyard") && !what.startsWith("card") && !what.startsWith("player")
                    && !what.startsWith("land") && !what.contains(" card from")) {
                return true;
            }
        }
        Matcher bounce = BOUNCE.matcher(text);
        while (bounce.find()) {
            if (!bounce.group(4).contains("graveyard") && !bounce.group(4).contains("you control")) {
                return true;
            }
        }
        return DAMAGE_REMOVAL.matcher(text).find() || FIGHT.matcher(text).find()
                || text.contains("target creature gets -") || text.contains("target creature an opponent controls gets -")
                || (text.contains("put target") && (text.contains("on the bottom") || text.contains("into its owner's library")))
                || text.contains("target player sacrifices") || text.contains("target opponent sacrifices")
                || text.contains("each opponent sacrifices") || text.contains("each player sacrifices a creature")
                || text.contains("shuffles it into their library") || text.contains("gain control of target")
                || (type.contains("aura") && text.contains("enchanted creature can't attack or block"))
                || (type.contains("aura") && text.contains("enchanted creature can't attack, block"));
    }

    /** Protection the card gives: to a target, the team, the equipped or enchanted creature, the player or spells. */
    private static boolean grantsProtection(String text) {
        for (String sentence : text.split("[.\\n]")) {
            if (PROTECTION_WORD.matcher(sentence).find() && PROTECTION_GRANT.matcher(sentence).find()
                    && !sentence.contains("loses hexproof") && !sentence.contains("lose hexproof")
                    && !sentence.contains("can't have hexproof")) {
                return true;
            }
        }
        return false;
    }

    private static boolean evasive(Catalog.Card card, String text) {
        String keywords = card.keywords() == null ? "" : card.keywords().toLowerCase(Locale.ROOT);
        for (String keyword : List.of("flying", "menace", "trample", "shadow", "horsemanship", "fear", "intimidate",
                "skulk")) {
            if (keywords.contains(keyword)) {
                return true;
            }
        }
        // Without keywords, read the text, leaving out what reach and flying-matters cards say about other creatures.
        String own = text.replaceAll("creatures? with flying|can block creatures with flying|without flying", " ");
        return own.contains("can't be blocked") || has(own, "flying") || own.contains("menace") || own.contains("trample")
                || own.contains("shadow") || own.contains("horsemanship");
    }

    /** The creature types on its type line, for tribal decks. */
    public static List<String> creatureTypes(Catalog.Card card) {
        String type = card.typeLine() == null ? "" : card.typeLine();
        int dash = type.indexOf('—');
        if (dash < 0 || !(isCreature(card) || type.toLowerCase(Locale.ROOT).contains("kindred")
                || type.toLowerCase(Locale.ROOT).contains("tribal"))) {
            return List.of();
        }
        String sub = type.substring(dash + 1).split("//")[0].strip();
        List<String> found = new ArrayList<>();
        for (String word : sub.split("\\s+")) {
            String lower = word.toLowerCase(Locale.ROOT);
            if (!word.isBlank() && !CREATURE_TYPES_SKIP.contains(lower)) {
                found.add(word);
            }
        }
        return found;
    }

    /** Whether the card has every creature type, as changelings do. */
    public static boolean isChangeling(Catalog.Card card) {
        return has(text(card), "changeling") || (card.keywords() != null
                && card.keywords().toLowerCase(Locale.ROOT).contains("changeling"));
    }

    /** Whether the card is of the creature type, by its type line or by having every type. */
    public static boolean isOfType(Catalog.Card card, String creatureType) {
        return creatureTypes(card).stream().anyMatch(t -> t.equalsIgnoreCase(creatureType))
                || (isCreature(card) && isChangeling(card));
    }

    /** Whether the card's text cares about a creature type, as lords and tribal payoffs do. */
    public static boolean caresAbout(Catalog.Card card, String creatureType) {
        String text = text(card);
        String one = Pattern.quote(creatureType.toLowerCase(Locale.ROOT));
        String many = Pattern.quote(plural(creatureType.toLowerCase(Locale.ROOT)));
        return Pattern.compile("\\b(" + many + "|" + one + "s) you control|\\b(an)?other (" + one + "|" + many + ")\\b|\\b" + one
                + " (spells?|cards?|creatures?|permanents?)\\b|\\beach " + one + "\\b|\\bfor each " + one + "\\b|\\b"
                + many + " get\\b").matcher(text).find()
                || text.contains("chosen type") || text.contains("creature type");
    }

    /** The plural of a creature type, the way Oracle text spells it. */
    static String plural(String type) {
        return switch (type) {
            case "elf" -> "elves";
            case "dwarf" -> "dwarves";
            case "wolf" -> "wolves";
            case "werewolf" -> "werewolves";
            case "fungus" -> "fungi";
            case "homunculus" -> "homunculi";
            case "mouse" -> "mice";
            case "ox" -> "oxen";
            case "sheep", "fish", "moonfolk", "kithkin", "merfolk", "deer", "elk" -> type;
            default -> type.endsWith("s") || type.endsWith("x") || type.endsWith("ch") || type.endsWith("sh")
                    ? type + "es"
                    : type.endsWith("y") && !type.matches(".*[aeiou]y") ? type.substring(0, type.length() - 1) + "ies"
                    : type + "s";
        };
    }

    private static final Pattern ADD_CLAUSE = Pattern.compile("\\badd ([^.]*)");

    /** The colours of mana the card can make, as letters WUBRG and C. Empty for a card that makes none. */
    public static Set<String> produces(Catalog.Card card) {
        String text = text(card);
        Set<String> colors = new LinkedHashSet<>();
        Matcher add = ADD_CLAUSE.matcher(text);
        while (add.find()) {
            // Only the mana an "Add" clause makes: an ability's own cost ({W}, {T}: …) is not mana the card makes.
            String clause = add.group(1);
            if (clause.contains("of any color") || clause.contains("of any one color") || clause.contains("in any combination of colors")
                    || clause.contains("any color")) {
                colors.addAll(List.of("W", "U", "B", "R", "G"));
            }
            for (String c : List.of("W", "U", "B", "R", "G", "C")) {
                if (clause.contains("{" + c.toLowerCase(Locale.ROOT) + "}")) {
                    colors.add(c);
                }
            }
        }
        String type = type(card);
        if (type.contains("plains")) colors.add("W");
        if (type.contains("island")) colors.add("U");
        if (type.contains("swamp")) colors.add("B");
        if (type.contains("mountain")) colors.add("R");
        if (type.contains("forest")) colors.add("G");
        if (isLand(card) && text.contains("search your library for a basic land")) {
            colors.addAll(List.of("W", "U", "B", "R", "G"));
        }
        // A fetch land makes the colours of the land types it finds.
        if (isLand(card) && text.contains("search your library for")) {
            if (text.contains("plains")) colors.add("W");
            if (text.contains("island")) colors.add("U");
            if (text.contains("swamp")) colors.add("B");
            if (text.contains("mountain")) colors.add("R");
            if (text.contains("forest")) colors.add("G");
        }
        return colors;
    }

    static int power(Catalog.Card card) {
        try {
            return card.power() == null ? 0 : Integer.parseInt(card.power().strip());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /** Whether a spell can be cast at instant speed. */
    public static boolean instantSpeed(Catalog.Card card) {
        return type(card).contains("instant") || has(text(card), "flash");
    }

    public static Theme theme(String id) {
        for (Theme theme : THEMES) {
            if (theme.id().equals(id)) {
                return theme;
            }
        }
        throw new IllegalArgumentException("Unknown theme " + id);
    }
}
