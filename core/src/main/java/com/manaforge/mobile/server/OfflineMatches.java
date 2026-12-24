package com.manaforge.mobile.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.manaforge.engine.api.EngineTypes.LogLine;
import com.manaforge.engine.api.EngineTypes.MatchRecord;
import com.manaforge.engine.api.EngineTypes.SeatSpec;
import com.manaforge.engine.api.MatchJournal;
import com.manaforge.engine.replay.BoardReplays;
import com.manaforge.mobile.store.AppStore;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The matches played on this phone, as the server's match history (docs/API.md). The person always sat in seat 0. Such
 * a match has no link to share, since nobody else can reach the phone, so its replay carries no share_token.
 */
final class OfflineMatches {

    private static final int LIMIT = 50;
    /** The replays kept ready in memory; the phone has less of it than the server. */
    private static final int KEPT = 2;
    private static final int SEAT = 0;
    /** The size of a level, as on the server. */
    private static final int XP_PER_LEVEL = 500;
    private static final String FINISHED = "finished";

    private final AppStore store;
    private final MatchJournal journal;
    private final OfflineApi.Engines engines;
    private BoardReplays replays;

    OfflineMatches(AppStore store, MatchJournal journal, OfflineApi.Engines engines) {
        this.store = store;
        this.journal = journal;
        this.engines = engines;
    }

    boolean has(String matchId) {
        return journal.find(matchId).isPresent();
    }

    Reply list() {
        var matches = new ArrayList<Map<String, Object>>();
        for (String matchId : store.newestMatches(LIMIT)) {
            journal.find(matchId).ifPresent(record -> matches.add(summary(record)));
        }
        return Reply.ok(Map.of("matches", matches));
    }

    /** The level from the matches played on this phone. The account counts its own matches, so the scope says device. */
    Reply progress() {
        return Reply.ok(progressJson(store.played()));
    }

    /** What a finished match gave, as GET /api/matches/{id}/progress of the server. */
    Reply progress(String matchId) {
        String result = result(journal.find(matchId)
                .orElseThrow(() -> ApiException.notFound("No match of yours has that id.")));
        int gained = switch (result) {
            case "won" -> AppStore.Played.XP_WON;
            case "lost" -> AppStore.Played.XP_LOST;
            case "draw" -> AppStore.Played.XP_DRAWN;
            default -> throw ApiException.conflict("A match gives experience once it is over.");
        };
        AppStore.Played played = store.played();
        var out = new LinkedHashMap<String, Object>();
        out.put("gained", gained);
        out.put("leveled_up", level(played.xp() - gained) < level(played.xp()));
        out.put("progress", progressJson(played));
        return Reply.ok(out);
    }

    private static Map<String, Object> progressJson(AppStore.Played played) {
        var out = new LinkedHashMap<String, Object>();
        out.put("scope", "device");
        out.put("level", level(played.xp()));
        out.put("xp", played.xp());
        out.put("xp_in_level", played.xp() % XP_PER_LEVEL);
        out.put("xp_for_next", XP_PER_LEVEL);
        out.put("won", played.won());
        out.put("lost", played.lost());
        out.put("drawn", played.drawn());
        return out;
    }

    private static int level(long xp) {
        return (int) (xp / XP_PER_LEVEL) + 1;
    }

    Reply log(String matchId) {
        return Reply.ok(withLog(finished(matchId)));
    }

    Reply export(String matchId, String format) {
        MatchRecord record = finished(matchId);
        if (!"txt".equals(format) && !"json".equals(format)) {
            throw ApiException.invalid("format", "Choose txt or json.");
        }
        Reply reply = "json".equals(format) ? Reply.ok(withLog(record))
                : Reply.bytes("text/plain; charset=utf-8", text(record).getBytes(StandardCharsets.UTF_8));
        return reply.header("Content-Disposition",
                "attachment; filename=\"manaforge-" + matchId + "." + format + "\"");
    }

    Reply replay(String matchId) {
        return Reply.ok(Map.of("match", summary(finished(matchId))));
    }

    /** 202 with how far it is while Forge plays the match again, then the steps. */
    Reply steps(String matchId) {
        finished(matchId);
        BoardReplays.Answer answer;
        try {
            answer = replays().open(matchId, SEAT);
        } catch (BoardReplays.Busy busy) {
            throw new ApiException(503, "Many replays are being prepared. Try again shortly.");
        }
        if (answer.failed()) {
            throw new ApiException(422, "This match can no longer be played again with the current rules engine.");
        }
        if (answer.json() == null) {
            return Reply.json(202, Map.of("percent", answer.percent()));
        }
        return Reply.bytes("application/json", answer.json());
    }

    private synchronized BoardReplays replays() {
        if (!engines.ready()) {
            throw new ApiException(503, "Forge is still loading its cards. Try again in a few seconds.");
        }
        if (replays == null) {
            replays = new BoardReplays(engines.engine(), view -> (Map<?, ?>) plain(Json.GSON.toJsonTree(view)),
                    tree -> Json.write(tree).getBytes(StandardCharsets.UTF_8), KEPT);
        }
        return replays;
    }

    private MatchRecord finished(String matchId) {
        MatchRecord record = journal.find(matchId)
                .orElseThrow(() -> ApiException.notFound("No match of yours has that id."));
        if (!FINISHED.equals(record.status())) {
            throw ApiException.conflict("A match can be watched again once it is over.");
        }
        return record;
    }

    private Map<String, Object> withLog(MatchRecord record) {
        var out = new LinkedHashMap<String, Object>();
        out.put("match", summary(record));
        out.put("log", engines.engine().transcript(record.matchId(), SEAT));
        return out;
    }

    private static Map<String, Object> summary(MatchRecord record) {
        var out = new LinkedHashMap<String, Object>();
        out.put("match_id", record.matchId());
        out.put("table_code", record.tableCode());
        out.put("created_at", record.createdAt().toString());
        out.put("status", record.status());
        out.put("your_seat", SEAT);
        out.put("result", result(record));
        var seats = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < record.seats().size(); i++) {
            SeatSpec seat = record.seats().get(i);
            seats.add(Map.of("seat", i, "name", seat.name(), "human", seat.human()));
        }
        out.put("seats", seats);
        return out;
    }

    private static String result(MatchRecord record) {
        if (FINISHED.equals(record.status())) {
            return record.winnerSeat() == null ? "draw" : record.winnerSeat() == SEAT ? "won" : "lost";
        }
        return "error".equals(record.status()) ? "stopped" : "in_progress";
    }

    /** The log as the server's plain-text export writes it. */
    private String text(MatchRecord record) {
        var out = new StringBuilder();
        out.append("ManaForge match ").append(record.matchId()).append('\n');
        out.append("Table: ").append(record.tableCode()).append('\n');
        out.append("Played: ").append(record.createdAt()).append('\n');
        out.append("You: seat ").append(SEAT).append('\n');
        out.append("Result: ").append(result(record)).append('\n');
        out.append("Seats:\n");
        for (int i = 0; i < record.seats().size(); i++) {
            SeatSpec seat = record.seats().get(i);
            out.append("  ").append(i).append(' ').append(seat.name())
                    .append(seat.human() ? " (player)" : " (bot)").append('\n');
        }
        out.append('\n');
        for (LogLine line : engines.engine().transcript(record.matchId(), SEAT)) {
            out.append('[').append(line.type()).append("] ").append(line.text());
            if (line.count() > 1) {
                out.append(" (\u00d7").append(line.count()).append(')');
            }
            out.append('\n');
        }
        return out.toString();
    }

    /** A JSON tree as maps and lists. Scalars stay as Gson holds them, which compares and writes them by value. */
    private static Object plain(JsonElement json) {
        if (json.isJsonObject()) {
            JsonObject object = json.getAsJsonObject();
            var out = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                out.put(entry.getKey(), plain(entry.getValue()));
            }
            return out;
        }
        if (json.isJsonArray()) {
            JsonArray array = json.getAsJsonArray();
            List<Object> out = new ArrayList<>(array.size());
            for (JsonElement value : array) {
                out.add(plain(value));
            }
            return out;
        }
        return json.isJsonNull() ? null : json;
    }
}
