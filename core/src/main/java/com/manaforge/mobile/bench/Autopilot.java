package com.manaforge.mobile.bench;

import com.manaforge.engine.api.EngineTypes.MatchView;
import com.manaforge.engine.api.EngineTypes.OptionView;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Plays a person's seat for the benchmark: keeps its hand, plays a land, casts what it can, attacks and blocks with
 * Forge's suggestions, and otherwise moves on. Within one step it never repeats an answer, because some answers
 * (auto-block, an attacker, a spell it cannot pay) bring the same prompt back. Seeded, so a seed replays the same game.
 */
final class Autopilot {

    private static final List<String> WANTED = List.of(
            "keep", "play_first", "auto_pay", "play_land", "cast", "attack", "auto_block");
    private static final List<String> FINISH = List.of("confirm", "pass", "no_attack", "no_block");
    private static final Set<String> NEVER = Set.of("set_stop", "full_control", "undo_mana", "pass_turn");

    private final Random random;
    private final Set<String> tried = new HashSet<>();
    private String step = "";

    Autopilot(long seed) {
        this.random = new Random(seed);
    }

    int pick(MatchView view) {
        String here = view.turn() + "|" + view.phase() + "|" + view.prompt().kind();
        if (!here.equals(step)) {
            step = here;
            tried.clear();
        }
        List<OptionView> options = view.prompt().options().stream()
                .filter(option -> !NEVER.contains(option.kind()))
                .filter(option -> !tried.contains(key(option)))
                .toList();
        if (options.isEmpty()) {
            return view.prompt().options().get(0).id();
        }
        OptionView chosen = choose(options);
        tried.add(key(chosen));
        return chosen.id();
    }

    private OptionView choose(List<OptionView> options) {
        for (String kind : WANTED) {
            List<OptionView> matching = options.stream().filter(option -> kind.equals(option.kind())).toList();
            if (!matching.isEmpty()) {
                return matching.get(random.nextInt(matching.size()));
            }
        }
        for (String kind : FINISH) {
            for (OptionView option : options) {
                if (kind.equals(option.kind())) {
                    return option;
                }
            }
        }
        return options.get(random.nextInt(options.size()));
    }

    private static String key(OptionView option) {
        return option.kind() + "|" + option.label() + "|" + option.cardId();
    }
}
