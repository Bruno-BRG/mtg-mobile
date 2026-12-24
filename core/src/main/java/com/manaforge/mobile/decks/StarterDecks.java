package com.manaforge.mobile.decks;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The ManaForge starter decks bundled with the app (backend/src/main/resources/starter-decks of ../mtg), so a phone
 * that never reached the server still has decks to play with. The file name says the format: casual-, commander-,
 * standard-, modern-, pauper-.
 */
public final class StarterDecks {

    public record Starter(String file, String name, String format) {}

    /** A spread of formats and colours. The full set is in the resources; this list is what a new phone receives. */
    public static final List<Starter> OFFLINE = List.of(
            new Starter("casual-mono-red-burn.txt", "Mono Red Burn", "casual"),
            new Starter("casual-mono-green-ramp.txt", "Mono Green Ramp", "casual"),
            new Starter("casual-white-weenie.txt", "White Weenie", "casual"),
            new Starter("casual-mono-blue-tempo.txt", "Mono Blue Tempo", "casual"),
            new Starter("casual-mono-black-sacrifice.txt", "Mono Black Sacrifice", "casual"),
            new Starter("casual-gruul-stompy.txt", "Gruul Stompy", "casual"),
            new Starter("casual-azorius-spells.txt", "Azorius Spells", "casual"),
            new Starter("casual-tokens.txt", "Tokens", "casual"),
            new Starter("commander-animar.txt", "Animar, Soul of Elements", "commander"),
            new Starter("commander-atraxa-superfriends.txt", "Atraxa Superfriends", "commander"));

    /** The ready decks "Play now" gives someone who has none: creatures and burn, nothing to combine or to count. */
    public static final List<String> FIRST = List.of("Mono Red Burn", "Mono Green Ramp", "White Weenie", "Tokens");

    private StarterDecks() {}

    public static String text(String file) {
        try (InputStream in = StarterDecks.class.getResourceAsStream("/starter-decks/" + file)) {
            if (in == null) {
                throw new IllegalArgumentException("No starter deck " + file);
            }
            return com.manaforge.mobile.util.Io.readText(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static DeckText.Lines lines(String file) {
        return DeckText.parse(text(file));
    }
}
