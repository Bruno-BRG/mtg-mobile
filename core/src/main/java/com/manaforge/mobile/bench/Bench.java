package com.manaforge.mobile.bench;

import com.google.gson.GsonBuilder;
import com.manaforge.engine.api.EngineTypes.BotLevel;
import com.manaforge.engine.api.EngineTypes.DeckSpec;
import com.manaforge.engine.api.EngineTypes.MatchSpec;
import com.manaforge.engine.api.EngineTypes.MatchView;
import com.manaforge.engine.api.EngineTypes.OptionView;
import com.manaforge.engine.api.EngineTypes.SeatSpec;
import com.manaforge.engine.api.MatchEngine;
import com.manaforge.engine.api.PrintingIndex;
import com.manaforge.engine.internal.MobileEngines;
import com.manaforge.mobile.ForgeRevision;
import com.manaforge.mobile.decks.DeckText;
import com.manaforge.mobile.decks.StarterDecks;
import com.manaforge.mobile.store.MemoryJournal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Measures the engine where it runs: how long Forge takes to load its card database, how long a person waits after
 * each choice (the bot's turn included), how long a whole game takes and how much memory it holds. The same code runs
 * on a desktop JVM (./gradlew :core:bench) and inside the Android app, so the numbers compare.
 *
 * Seat 0 is a person played by a seeded autopilot: it keeps its hand, plays a land when it can, casts what it can,
 * attacks with everything and otherwise passes. That gives real games, so the bot thinks about real boards.
 */
public final class Bench {

    /** The numbers of one run. Times in milliseconds, memory in megabytes. */
    public record Report(
            String machine,
            String botLevel,
            long forgeLoadMs,
            long heapAfterLoadMb,
            long heapMaxMb,
            List<Game> games,
            Stats waitAfterChoiceMs,
            long peakHeapMb) {}

    public record Game(long seed, String deckPerson, String deckBot, int turns, int choices, Integer winnerSeat,
            String status, long totalMs, long botTimeMs) {}

    public record Stats(int count, long p50, long p90, long p99, long max, long mean) {
        static Stats of(List<Long> values) {
            if (values.isEmpty()) {
                return new Stats(0, 0, 0, 0, 0, 0);
            }
            long[] sorted = values.stream().mapToLong(Long::longValue).sorted().toArray();
            return new Stats(sorted.length, at(sorted, 0.50), at(sorted, 0.90), at(sorted, 0.99),
                    sorted[sorted.length - 1], Math.round(Arrays.stream(sorted).average().orElse(0)));
        }

        private static long at(long[] sorted, double quantile) {
            return sorted[Math.min(sorted.length - 1, (int) Math.floor(quantile * sorted.length))];
        }
    }

    private static final int MAX_CHOICES = 2500;
    private static final String[][] PAIRS = {
            {"casual-mono-red-burn.txt", "casual-mono-green-ramp.txt"},
            {"casual-white-weenie.txt", "casual-mono-black-sacrifice.txt"},
            {"casual-gruul-stompy.txt", "casual-azorius-spells.txt"},
    };

    private static final PrintingIndex NO_PRINTINGS = new PrintingIndex() {
        @Override
        public Optional<String> scryfallId(String setCode, String collectorNumber) {
            return Optional.empty();
        }

        @Override
        public Optional<String> scryfallIdByName(String name) {
            return Optional.empty();
        }
    };

    private Bench() {}

    public static Report run(String forgeDir, String machine, int games, BotLevel level, Consumer<String> log) {
        long peak = 0;
        long began = System.nanoTime();
        var engines = new MobileEngines(forgeDir, ForgeRevision.current(), new MemoryJournal(), NO_PRINTINGS);
        engines.startLoading();
        if (!engines.awaitLoaded(Duration.ofMinutes(15)) || !engines.ready()) {
            throw new IllegalStateException("Forge did not load: " + engines.failure().orElse("timeout"));
        }
        long loadMs = (System.nanoTime() - began) / 1_000_000;
        long heapAfterLoad = usedHeapMb(true);
        log.accept("Forge loaded in " + loadMs + " ms, heap " + heapAfterLoad + " MB");

        MatchEngine engine = engines.engine();
        var waits = new ArrayList<Long>();
        var played = new ArrayList<Game>();
        for (int i = 0; i < games; i++) {
            String[] pair = PAIRS[i % PAIRS.length];
            long seed = 1000 + i;
            Game game = play(engine, seed, pair[0], pair[1], level, waits);
            played.add(game);
            peak = Math.max(peak, usedHeapMb(false));
            log.accept("Game " + (i + 1) + "/" + games + ": " + game.turns() + " turns, " + game.choices()
                    + " choices, " + game.totalMs() + " ms, winner " + game.winnerSeat() + " (" + game.status() + ")");
        }
        return new Report(machine, level.name(), loadMs, heapAfterLoad, Runtime.getRuntime().maxMemory() / (1 << 20),
                played, Stats.of(waits), Math.max(peak, heapAfterLoad));
    }

    private static Game play(MatchEngine engine, long seed, String personFile, String botFile, BotLevel level,
            List<Long> waits) {
        DeckSpec person = deck(personFile);
        DeckSpec bot = deck(botFile);
        String matchId = "bench-" + seed + "-" + System.nanoTime();
        var spec = new MatchSpec(matchId, "bench-" + matchId, seed, List.of(
                new SeatSpec("Autopilot", true, person, null),
                new SeatSpec("Forge bot", false, bot, level)));
        var autopilot = new Autopilot(seed);
        long began = System.nanoTime();
        long botTime = 0;
        MatchView view = engine.start(spec);
        int choices = 0;
        while (!view.finished() && !"error".equals(view.status()) && choices < MAX_CHOICES) {
            view = untilPrompt(engine, view);
            if (view.finished() || view.prompt() == null) {
                break;
            }
            int option = autopilot.pick(view);
            long sent = System.nanoTime();
            view = engine.submit(matchId, 0, view.revision(), view.prompt().promptId(), option);
            long waited = (System.nanoTime() - sent) / 1_000_000;
            waits.add(waited);
            if (view.activeSeat() != 0) {
                botTime += waited;
            }
            choices++;
        }
        long total = (System.nanoTime() - began) / 1_000_000;
        if (!view.finished() && !"error".equals(view.status())) {
            engine.concede(matchId, 0);
        }
        return new Game(seed, personFile, botFile, view.turn(), choices, view.winnerSeat(), view.status(), total, botTime);
    }

    private static MatchView untilPrompt(MatchEngine engine, MatchView from) {
        MatchView current = from;
        while (current.prompt() == null && !current.finished() && !"error".equals(current.status())) {
            MatchView last = current;
            current = engine.awaitChange(last.matchId(), 0, last.frame(), Duration.ofMinutes(2)).orElse(last);
            if (current == last) {
                break;
            }
        }
        return current;
    }

    private static DeckSpec deck(String file) {
        DeckText.Lines lines = StarterDecks.lines(file);
        return new DeckSpec(file, lines.mainboard(), lines.commanders(), null);
    }

    private static long usedHeapMb(boolean collect) {
        Runtime runtime = Runtime.getRuntime();
        if (collect) {
            System.gc();
        }
        return (runtime.totalMemory() - runtime.freeMemory()) / (1 << 20);
    }

    public static String json(Report report) {
        return new GsonBuilder().setPrettyPrinting().create().toJson(report);
    }

    /** Usage: Bench <forge-gui dir> [games] [EASY|MEDIUM|HARD|EXPERT] */
    public static void main(String[] args) {
        String forgeDir = args[0];
        int games = args.length > 1 ? Integer.parseInt(args[1]) : 3;
        BotLevel level = args.length > 2 ? BotLevel.valueOf(args[2]) : BotLevel.MEDIUM;
        String machine = System.getProperty("os.name") + " " + System.getProperty("os.arch") + ", "
                + Runtime.getRuntime().availableProcessors() + " cores, Java " + System.getProperty("java.version");
        Report report = run(forgeDir, machine, games, level, System.out::println);
        System.out.println(json(report));
        System.exit(0);
    }
}
