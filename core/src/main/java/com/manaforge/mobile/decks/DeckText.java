package com.manaforge.mobile.decks;

import com.manaforge.engine.api.EngineTypes.CardRef;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Reads the plain decklists ManaForge's starter decks are written in: "Deck", "Commander" and "Sideboard" headings,
 * then "4 Lightning Bolt" lines. Only the well-formed lists the app ships go through here; imports from other sites
 * stay a server feature.
 */
public final class DeckText {

    public record Lines(List<CardRef> mainboard, List<CardRef> commanders, List<CardRef> sideboard) {}

    private static final Set<String> COMMANDER = Set.of("commander", "commanders");
    private static final Set<String> SIDEBOARD = Set.of("sideboard", "side", "companion");

    private DeckText() {}

    public static Lines parse(String text) {
        var mainboard = new ArrayList<CardRef>();
        var commanders = new ArrayList<CardRef>();
        var sideboard = new ArrayList<CardRef>();
        List<CardRef> zone = mainboard;
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("//") || line.startsWith("#")) {
                continue;
            }
            String header = line.toLowerCase(Locale.ROOT).replace(":", "");
            if (COMMANDER.contains(header)) {
                zone = commanders;
                continue;
            }
            if (SIDEBOARD.contains(header)) {
                zone = sideboard;
                continue;
            }
            if (header.equals("deck") || header.equals("mainboard")) {
                zone = mainboard;
                continue;
            }
            int space = line.indexOf(' ');
            int quantity = 1;
            String name = line;
            if (space > 0 && line.substring(0, space).replace("x", "").chars().allMatch(Character::isDigit)) {
                quantity = Integer.parseInt(line.substring(0, space).replace("x", ""));
                name = line.substring(space + 1).strip();
            }
            zone.add(new CardRef(name, "", "", quantity));
        }
        return new Lines(List.copyOf(mainboard), List.copyOf(commanders), List.copyOf(sideboard));
    }
}
