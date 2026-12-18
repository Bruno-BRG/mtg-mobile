package com.manaforge.mobile.decks;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Reads a plain-text decklist, a port of the server's DeckParser: headings for the zones, "4 Name" lines, and the
 * markers Moxfield, Archidekt and Arena add (foil tags, categories, set and collector numbers). MTGGoldfish marks its
 * sideboard with a blank line. Used by the offline import endpoint.
 */
public final class DeckListParser {

    public record Line(int quantity, String name, String zone, String finish) {}

    private static final Set<String> COMMANDER_HEADERS = Set.of("commander", "commanders", "command zone");
    private static final Set<String> SIDEBOARD_HEADERS = Set.of("sideboard", "side", "companion", "companions");
    private static final Set<String> MAYBEBOARD_HEADERS = Set.of("maybeboard", "maybe");
    private static final Set<String> MAINBOARD_HEADERS = Set.of(
            "deck", "mainboard", "main", "maindeck", "creatures", "lands", "instants", "sorceries", "artifacts",
            "enchantments", "planeswalkers");

    /** The list formats the import form offers. */
    public static final Set<String> LIST_FORMATS = Set.of("text", "moxfield", "archidekt", "mtggoldfish", "arena");

    private DeckListParser() {}

    public static List<Line> parse(String raw, String listFormat) {
        boolean blankStartsSideboard = "mtggoldfish".equals(listFormat);
        List<Line> lines = new ArrayList<>();
        String zone = "mainboard";
        boolean sawHeader = false;
        boolean sawCard = false;
        for (String rawLine : raw.split("\\R")) {
            String line = rawLine.strip();
            if (line.isEmpty()) {
                // MTGGoldfish exports the main deck, a blank line, then the sideboard, with no heading.
                if (blankStartsSideboard && !sawHeader && sawCard && zone.equals("mainboard")) {
                    zone = "sideboard";
                }
                continue;
            }
            if (line.startsWith("//") || line.startsWith("#")) {
                continue;
            }
            String lower = line.toLowerCase(Locale.ROOT);
            String header = trimColons(lower);
            sawHeader |= COMMANDER_HEADERS.contains(header)
                    || SIDEBOARD_HEADERS.contains(header)
                    || MAYBEBOARD_HEADERS.contains(header)
                    || MAINBOARD_HEADERS.contains(header);
            if (COMMANDER_HEADERS.contains(header)) {
                zone = "commander";
                continue;
            }
            if (SIDEBOARD_HEADERS.contains(header)) {
                zone = "sideboard";
                continue;
            }
            if (MAYBEBOARD_HEADERS.contains(header)) {
                zone = "maybeboard";
                continue;
            }
            if (MAINBOARD_HEADERS.contains(header)) {
                zone = "mainboard";
                continue;
            }

            boolean foil = line.contains("*F*") || line.contains("*f*");
            boolean commanderTag = lower.contains("#!commander") || lower.contains("[commander]");
            String cleaned = stripMetadata(line);
            Qty qty = splitQuantity(cleaned);
            if (qty.name().isEmpty()) {
                continue;
            }
            sawCard = true;
            int quantity = Math.max(1, Math.min(99, qty.quantity()));
            lines.add(new Line(quantity, qty.name(), commanderTag ? "commander" : zone, foil ? "foil" : "standard"));
        }
        return lines;
    }

    private static String trimColons(String text) {
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == ':') {
            end--;
        }
        return text.substring(0, end);
    }

    /** Removes Moxfield and Archidekt markers: foil and etch tags, categories, and set-and-number suffixes. */
    private static String stripMetadata(String line) {
        String text = line.strip();
        for (String token : List.of("*F*", "*f*", "*E*", "*CMDR*")) {
            text = text.replace(token, "");
        }
        int category = text.indexOf(" [");
        if (category >= 0) {
            text = text.substring(0, category);
        }
        int tag = text.indexOf(" #");
        if (tag >= 0) {
            text = text.substring(0, tag);
        }
        int set = text.indexOf(" (");
        if (set >= 0 && text.substring(set + 2).contains(")")) {
            text = text.substring(0, set);
        }
        return text.strip();
    }

    private record Qty(int quantity, String name) {}

    private static Qty splitQuantity(String line) {
        String trimmed = line.strip();
        int split = -1;
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isWhitespace(trimmed.charAt(i))) {
                split = i;
                break;
            }
        }
        String first = split < 0 ? trimmed : trimmed.substring(0, split);
        String rest = split < 0 ? "" : trimmed.substring(split + 1).strip();
        String quantityText = first.strip();
        int end = quantityText.length();
        while (end > 0 && (quantityText.charAt(end - 1) == 'x' || quantityText.charAt(end - 1) == 'X')) {
            end--;
        }
        try {
            int quantity = Integer.parseInt(quantityText.substring(0, end));
            if (!rest.isEmpty()) {
                return new Qty(quantity, rest);
            }
        } catch (NumberFormatException ignored) {
            // Not a quantity: the whole line is the card name.
        }
        return new Qty(1, trimmed);
    }
}
