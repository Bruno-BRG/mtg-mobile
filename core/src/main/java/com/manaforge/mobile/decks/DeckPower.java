package com.manaforge.mobile.decks;

import com.manaforge.mobile.store.Catalog;
import com.manaforge.mobile.util.Io;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Bracket estimate for a deck list, following Wizards' Commander bracket rules. A port of the server's DeckPower, so
 * the phone's deck list, profile and table limits rate a deck offline exactly as the server rates it online.
 */
public record DeckPower(int bracket, String label, int score, int gameChangers, int combos) {

    /** One deck line: the card, quantity and zone. */
    public record Entry(Catalog.Card card, int quantity, String zone) {}

    /** Wizards' official Game Changers, the cards Scryfall tags is:game-changer. */
    private static final Set<String> GAME_CHANGERS = lower(
            "Ad Nauseam", "Ancient Tomb", "Aura Shards", "Biorhythm", "Bolas's Citadel", "Braids, Cabal Minion",
            "Chrome Mox", "Coalition Victory", "Consecrated Sphinx", "Crop Rotation", "Cyclonic Rift",
            "Demonic Tutor", "Drannith Magistrate", "Enlightened Tutor", "Farewell", "Field of the Dead",
            "Fierce Guardianship", "Force of Will", "Gaea's Cradle", "Gamble", "Gifts Ungiven", "Glacial Chasm",
            "Grand Arbiter Augustin IV", "Grim Monolith", "Humility", "Imperial Seal", "Intuition", "Jeska's Will",
            "Lion's Eye Diamond", "Mana Vault", "Mishra's Workshop", "Mox Diamond", "Mystical Tutor",
            "Narset, Parter of Veils", "Natural Order", "Necropotence", "Notion Thief", "Opposition Agent",
            "Orcish Bowmasters", "Panoptic Mirror", "Rhystic Study", "Seedborn Muse", "Serra's Sanctum",
            "Smothering Tithe", "Survival of the Fittest", "Teferi's Protection", "Tergrid, God of Fright",
            "Thassa's Oracle", "The One Ring", "The Tabernacle at Pendrell Vale", "Underworld Breach",
            "Vampiric Tutor", "Worldly Tutor");

    /** Scored only: fast mana and tutors make a deck stronger, but the bracket rules do not count them. */
    private static final Set<String> FAST_MANA = lower(
            "Sol Ring", "Mana Vault", "Chrome Mox", "Mox Diamond", "Grim Monolith", "Lotus Petal", "Ancient Tomb",
            "Dark Ritual", "Cabal Ritual", "Jeska's Will", "Simian Spirit Guide", "Elvish Spirit Guide",
            "Gaea's Cradle");

    private static final Set<String> MASS_LAND_DENIAL = lower(
            "Armageddon", "Ravages of War", "Winter Orb", "Static Orb", "Stasis", "Blood Moon", "Ruination",
            "Obliterate", "Jokulhaups", "Sunder", "Cataclysm", "Destructive Force");

    private static final Set<String> EXTRA_TURNS = lower(
            "Expropriate", "Time Warp", "Time Stretch", "Temporal Manipulation", "Capture of Jingzhou",
            "Nexus of Fate", "Temporal Trespass", "Alrund's Epiphany", "Walk the Aeons", "Karn's Temporal Sundering");

    /**
     * Two-card combos whose result wins or loses the game outright, one "A | B | results" line each, generated from
     * Commander Spellbook by tools/bracket/build-two-card-wins.mjs in ../mtg.
     */
    private static final List<String[]> TWO_CARD_WINS = loadTwoCardWins();

    private static final String[] MASS_LAND_PHRASES = {
            "destroy all lands", "lands don't untap", "players skip their untap"
    };

    private static final String SEARCH = "search your library for ";

    /** Entries from sideboard and maybeboard are ignored, as they are on the server. */
    public static DeckPower estimate(List<Entry> entries) {
        long total = 0;
        long tutors = 0;
        long nonLand = 0;
        double nonLandCmc = 0;
        Set<String> present = new HashSet<>();
        Set<String> gameChangers = new TreeSet<>();
        Set<String> fastMana = new TreeSet<>();
        Set<String> massLandDenial = new TreeSet<>();
        Set<String> extraTurns = new TreeSet<>();

        for (Entry entry : entries) {
            if (entry.zone().equals("sideboard") || entry.zone().equals("maybeboard")) {
                continue;
            }
            Catalog.Card card = entry.card();
            long quantity = entry.quantity();
            total += quantity;

            String oracle = card.oracleText().toLowerCase(Locale.ROOT);
            boolean isLand = CardTags.isLand(card);
            if (!isLand) {
                nonLand += quantity;
                nonLandCmc += card.cmc() * quantity;
                if (isTutor(oracle)) {
                    tutors += quantity;
                }
            }

            List<String> names = baseNames(card.name());
            present.addAll(names);
            if (listed(names, GAME_CHANGERS)) {
                gameChangers.add(card.name());
            }
            if (listed(names, FAST_MANA)) {
                fastMana.add(card.name());
            }
            if (listed(names, MASS_LAND_DENIAL) || containsAny(oracle, MASS_LAND_PHRASES)) {
                massLandDenial.add(card.name());
            }
            if (listed(names, EXTRA_TURNS) || oracle.contains("take an extra turn")) {
                extraTurns.add(card.name());
            }
        }

        int combos = 0;
        int nearCombos = 0;
        for (String[] pair : TWO_CARD_WINS) {
            int missing = 0;
            for (String name : pair) {
                if (!present.contains(name.toLowerCase(Locale.ROOT))) {
                    missing++;
                }
            }
            if (missing == 0) {
                combos++;
            } else if (missing == 1) {
                nearCombos++;
            }
        }

        int gc = gameChangers.size();
        int fast = fastMana.size();
        double avgCmc = nonLand > 0 ? nonLandCmc / nonLand : 0.0;

        double score = 18.0
                + Math.min(gc * 8.0, 36.0)
                + Math.min(fast * 4.0, 18.0)
                + Math.min(tutors * 3.5, 15.0)
                + Math.min(combos * 14.0, 20.0)
                + Math.min(nearCombos * 2.0, 6.0)
                + Math.min(massLandDenial.size() * 6.0, 10.0)
                + Math.min(extraTurns.size() * 4.0, 8.0);
        if (nonLand > 0) {
            score += cmcAdjustment(avgCmc);
        }
        int finalScore = total == 0 ? 0 : (int) Math.max(5, Math.min(100, Math.round(score)));

        int bracket = bracketFor(finalScore, gc, massLandDenial.size(), extraTurns.size(), combos);
        return new DeckPower(bracket, label(bracket), finalScore, gc, combos);
    }

    /**
     * The bracket for a deck: the floor the cards force, or the intent the score shows, whichever is higher.
     * The floors follow the rules: one to three Game Changers make a deck at least 3, more than three at least 4;
     * mass land denial makes it 4; one extra turn makes it 2 and two (they can chain) make it 4; one two-card win
     * makes it 3 (allowed only after turn 6) and two make it 4.
     */
    static int bracketFor(int score, int gc, int massLandDenial, int extraTurns, int combos) {
        int floor = 1;
        if (gc > 3) {
            floor = 4;
        } else if (gc > 0) {
            floor = 3;
        }
        if (massLandDenial > 0) {
            floor = Math.max(floor, 4);
        }
        if (extraTurns >= 2) {
            floor = Math.max(floor, 4);
        } else if (extraTurns == 1) {
            floor = Math.max(floor, 2);
        }
        if (combos >= 2) {
            floor = Math.max(floor, 4);
        } else if (combos == 1) {
            floor = Math.max(floor, 3);
        }

        int intent;
        if (score >= 88) {
            intent = gc >= 4 || combos >= 1 ? 5 : 4;
        } else if (score >= 68) {
            intent = 4;
        } else if (score >= 48) {
            intent = 3;
        } else if (score >= 24) {
            intent = 2;
        } else {
            intent = 1;
        }
        return Math.max(floor, intent);
    }

    /**
     * What raises a deck's bracket in this card alone, strongest first: Game changer, Mass land denial, Extra turn,
     * Fast mana, Tutor. Empty for a card that adds no bracket weight of its own.
     */
    public static List<String> flags(Catalog.Card card) {
        List<String> names = baseNames(card.name());
        String oracle = card.oracleText().toLowerCase(Locale.ROOT);
        boolean isLand = CardTags.isLand(card);
        List<String> flags = new ArrayList<>();
        if (listed(names, GAME_CHANGERS)) {
            flags.add("Game changer");
        }
        if (listed(names, MASS_LAND_DENIAL) || containsAny(oracle, MASS_LAND_PHRASES)) {
            flags.add("Mass land denial");
        }
        if (listed(names, EXTRA_TURNS) || oracle.contains("take an extra turn")) {
            flags.add("Extra turn");
        }
        if (listed(names, FAST_MANA)) {
            flags.add("Fast mana");
        }
        if (!isLand && isTutor(oracle)) {
            flags.add("Tutor");
        }
        return flags;
    }

    /** The names (as given) of the cards that complete a two-card combo with another card among them. */
    public static Set<String> comboPieces(Set<String> names) {
        Set<String> lowered = new HashSet<>();
        for (String name : names) {
            lowered.addAll(baseNames(name));
        }
        Set<String> pieces = new HashSet<>();
        for (String[] pair : TWO_CARD_WINS) {
            String first = pair[0].toLowerCase(Locale.ROOT);
            String second = pair[1].toLowerCase(Locale.ROOT);
            if (lowered.contains(first) && lowered.contains(second)) {
                for (String name : names) {
                    List<String> base = baseNames(name);
                    if (base.contains(first) || base.contains(second)) {
                        pieces.add(name);
                    }
                }
            }
        }
        return pieces;
    }

    private static List<String[]> loadTwoCardWins() {
        try (InputStream in = DeckPower.class.getResourceAsStream("/bracket/two-card-wins.txt")) {
            if (in == null) {
                throw new IllegalStateException("bracket/two-card-wins.txt is missing from the classpath");
            }
            List<String[]> pairs = new ArrayList<>();
            String text = new String(Io.readAll(in), StandardCharsets.UTF_8);
            for (String line : text.split("\\R")) {
                String[] parts = line.split(" \\| ", 3);
                if (parts.length >= 2) {
                    pairs.add(new String[] {parts[0].strip(), parts[1].strip()});
                }
            }
            return List.copyOf(pairs);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static double cmcAdjustment(double avgCmc) {
        if (avgCmc <= 2.1) {
            return 12.0;
        }
        if (avgCmc <= 2.6) {
            return 7.0;
        }
        if (avgCmc <= 3.1) {
            return 3.0;
        }
        if (avgCmc >= 3.9) {
            return -6.0;
        }
        return 0.0;
    }

    private static String label(int bracket) {
        return switch (bracket) {
            case 1 -> "Exhibition";
            case 2 -> "Core";
            case 3 -> "Upgraded";
            case 4 -> "Optimized";
            default -> "cEDH";
        };
    }

    /** True for Wizards' Game Changers, matching either face of a double-faced card. */
    public static boolean isGameChanger(String name) {
        return listed(baseNames(name), GAME_CHANGERS);
    }

    /** True for mass land denial and extra-turn cards, which bracket 3 and lower keep out. */
    public static boolean isHighBracketOnly(String name, String oracleText) {
        List<String> names = baseNames(name);
        String oracle = oracleText == null ? "" : oracleText.toLowerCase(Locale.ROOT);
        return listed(names, MASS_LAND_DENIAL) || listed(names, EXTRA_TURNS)
                || containsAny(oracle, MASS_LAND_PHRASES) || oracle.contains("take an extra turn");
    }

    private static List<String> baseNames(String name) {
        String trimmed = name.strip();
        List<String> names = new ArrayList<>();
        names.add(trimmed.toLowerCase(Locale.ROOT));
        for (String face : trimmed.split("//")) {
            names.add(face.strip().toLowerCase(Locale.ROOT));
        }
        return names;
    }

    private static boolean listed(List<String> names, Set<String> list) {
        for (String name : names) {
            if (list.contains(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(String text, String[] phrases) {
        for (String phrase : phrases) {
            if (text.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    /** A search for any card, not just a basic land fetch. */
    static boolean isTutor(String oracle) {
        List<String> rests = new ArrayList<>();
        int index = oracle.indexOf(SEARCH);
        while (index >= 0) {
            rests.add(oracle.substring(index + SEARCH.length()));
            index = oracle.indexOf(SEARCH, index + SEARCH.length());
        }
        boolean anyCard = rests.stream().anyMatch(rest -> startsWithAny(rest, "a ", "an ", "up to "));
        return anyCard && rests.stream().noneMatch(DeckPower::fetchesLand);
    }

    static boolean fetchesLand(String rest) {
        String text = rest;
        if (text.startsWith("up to ")) {
            String afterUpTo = text.substring("up to ".length());
            int space = afterUpTo.indexOf(' ');
            if (space >= 0) {
                String count = afterUpTo.substring(0, space);
                if (count.equals("one") || count.equals("two") || count.equals("three") || allDigits(count)) {
                    text = afterUpTo.substring(space + 1);
                }
            }
        }
        if (text.startsWith("a ")) {
            text = text.substring(2);
        } else if (text.startsWith("an ")) {
            text = text.substring(3);
        }
        if (text.startsWith("basic ")) {
            text = text.substring("basic ".length());
        }
        return startsWithAny(text, "land", "plains", "island", "swamp", "mountain", "forest");
    }

    private static boolean allDigits(String value) {
        return value.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    private static boolean startsWithAny(String text, String... prefixes) {
        for (String prefix : prefixes) {
            if (text.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> lower(String... names) {
        Set<String> out = new HashSet<>();
        for (String name : names) {
            out.add(name.toLowerCase(Locale.ROOT));
        }
        return Set.copyOf(out);
    }
}
