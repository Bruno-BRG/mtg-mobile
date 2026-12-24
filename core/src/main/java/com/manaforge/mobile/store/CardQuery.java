package com.manaforge.mobile.store;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * A card search as typed: filters such as {@code t:dragon}, {@code c:ur}, {@code r:mythic} or {@code mv<=2}, and the
 * rest, which is looked for in the names. The filters follow Scryfall's syntax, and only the ones listed here exist: a
 * term this does not understand stays in the name, as "Circle of Protection: Red" does.
 *
 * <p>The same filters as the server's CardQuery (../mtg, backend), and with the same meaning. Change both together.
 *
 * @param name the words to find in the names, "" for none
 * @param conditions SQL conditions on the columns of {@code cards}, all of which must hold
 * @param args the arguments of the conditions, in order
 */
record CardQuery(String name, List<String> conditions, List<Object> args) {

    private static final Pattern TERM =
            Pattern.compile("(?<!\\S)(-?)([a-z]+)(>=|<=|[:=<>])(\"[^\"]+\"|[^\\s\"]+)(?!\\S)",
                    Pattern.CASE_INSENSITIVE);

    private static final String COLORS = "WUBRG";
    private static final Map<String, String> COLOR_NAMES =
            Map.of("white", "W", "blue", "U", "black", "B", "red", "R", "green", "G");
    private static final List<String> RARITIES = List.of("common", "uncommon", "rare", "mythic");

    private static final String COMMANDER = "(LOWER(type_line) LIKE 'legendary%creature%'"
            // A back face that is a legendary creature does not make its front face one.
            + " AND (type_line NOT LIKE '%//%' OR LOWER(type_line) LIKE 'legendary%creature%//%')"
            + " OR LOWER(oracle_text) LIKE '%can be your commander%')";

    static CardQuery parse(String typed) {
        String query = typed.replace('“', '"').replace('”', '"');
        List<String> conditions = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        // Android has appendReplacement for a StringBuilder only since version 14.
        StringBuffer rest = new StringBuffer();
        Matcher term = TERM.matcher(query);
        while (term.find()) {
            String value = term.group(4).replace("\"", "").toLowerCase(Locale.ROOT);
            String condition = condition(term.group(2).toLowerCase(Locale.ROOT), term.group(3), value, args);
            if (condition != null) {
                conditions.add(term.group(1).isEmpty() ? condition : "NOT (" + condition + ")");
                term.appendReplacement(rest, "");
            }
        }
        if (conditions.isEmpty()) {
            return new CardQuery(typed, conditions, args);
        }
        term.appendTail(rest);
        return new CardQuery(rest.toString().strip().replaceAll("\\s+", " "), conditions, args);
    }

    /** The condition of one term, or null for a term that is not a filter. */
    private static String condition(String key, String op, String value, List<Object> args) {
        boolean contains = op.equals(":") || op.equals("=");
        return switch (key) {
            case "t", "type" -> contains ? like("type_line", value, args) : null;
            case "o", "oracle" -> contains ? like("oracle_text", value, args) : null;
            case "c", "color", "colors" -> colors("colors", op, ">=", value);
            case "id", "identity" -> colors("color_identity", op, "<=", value);
            case "r", "rarity" -> rarity(op, value);
            case "mv", "cmc", "manavalue" -> {
                if (!value.matches("\\d{1,7}(\\.\\d)?")) {
                    yield null;
                }
                yield "cmc " + (op.equals(":") ? "=" : op) + " " + arg(Double.valueOf(value), args);
            }
            case "is" -> contains && value.equals("commander") ? COMMANDER : null;
            default -> null;
        };
    }

    private static String like(String column, String value, List<Object> args) {
        String escaped = value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        return "LOWER(" + column + ") LIKE " + arg("%" + escaped + "%", args) + " ESCAPE '!'";
    }

    private static String arg(Object value, List<Object> args) {
        args.add(value);
        return "?";
    }

    /**
     * Compares a card's colours with a set of them ("ur", "red") or with how many there are ("2", "multicolor",
     * "colorless"). A colon means {@code setOp} for a set: a card has at least these colours, or an identity within them.
     */
    private static String colors(String column, String op, String setOp, String value) {
        String count = "(" + COLORS.chars()
                .mapToObj(color -> "CASE WHEN " + column + " LIKE '%" + (char) color + "%' THEN 1 ELSE 0 END")
                .collect(Collectors.joining(" + ")) + ")";
        boolean contains = op.equals(":") || op.equals("=");
        if (value.matches("[0-5]")) {
            return count + " " + (contains ? "=" : op) + " " + value;
        }
        if (value.equals("m") || value.equals("multicolor")) {
            return contains ? count + " >= 2" : null;
        }
        if (value.equals("c") || value.equals("colorless")) {
            return contains ? count + " = 0" : null;
        }
        String wanted = COLOR_NAMES.getOrDefault(value, value.toUpperCase(Locale.ROOT));
        if (!wanted.matches("[" + COLORS + "]+")) {
            return null;
        }
        String compare = op.equals(":") ? setOp : op;
        List<String> all = new ArrayList<>();
        for (char color : COLORS.toCharArray()) {
            boolean named = wanted.indexOf(color) >= 0;
            if (named && !compare.startsWith("<")) {
                all.add(column + " LIKE '%" + color + "%'");
            }
            if (!named && !compare.startsWith(">")) {
                all.add(column + " NOT LIKE '%" + color + "%'");
            }
        }
        if (compare.equals("<") || compare.equals(">")) {
            all.add(count + " " + compare + " " + wanted.chars().distinct().count());
        }
        return all.isEmpty() ? "1 = 1" : String.join(" AND ", all);
    }

    /** Compares rarities in their order; a card's other rarities, "special" and "bonus", are never matched. */
    private static String rarity(String op, String value) {
        int wanted = -1;
        for (int i = 0; i < RARITIES.size(); i++) {
            if (RARITIES.get(i).equals(value) || RARITIES.get(i).substring(0, 1).equals(value)) {
                wanted = i;
            }
        }
        if (wanted < 0) {
            return null;
        }
        List<String> matching = new ArrayList<>();
        for (int i = 0; i < RARITIES.size(); i++) {
            boolean matches = switch (op) {
                case "<" -> i < wanted;
                case "<=" -> i <= wanted;
                case ">" -> i > wanted;
                case ">=" -> i >= wanted;
                default -> i == wanted;
            };
            if (matches) {
                matching.add("'" + RARITIES.get(i) + "'");
            }
        }
        return matching.isEmpty() ? "1 = 0" : "LOWER(rarity) IN (" + String.join(", ", matching) + ")";
    }
}
