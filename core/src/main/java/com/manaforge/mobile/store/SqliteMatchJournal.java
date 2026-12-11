package com.manaforge.mobile.store;

import com.google.gson.reflect.TypeToken;
import com.manaforge.engine.api.EngineTypes.JournalEntry;
import com.manaforge.engine.api.EngineTypes.MatchRecord;
import com.manaforge.engine.api.EngineTypes.SeatSpec;
import com.manaforge.engine.api.MatchJournal;
import com.manaforge.mobile.server.Json;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * The match journal on the phone, in the app's SQLite file. As on the server, a choice is written (synchronous=FULL)
 * before the engine advances, and a match that is not in memory is replayed from here: seed, seats with their decks
 * and bot levels, Forge revision and every accepted choice.
 */
public final class SqliteMatchJournal implements MatchJournal {

    private static final java.lang.reflect.Type SEATS = new TypeToken<List<SeatSpec>>() {}.getType();

    private final Db db;

    public SqliteMatchJournal(Db db) {
        this.db = db;
    }

    @Override
    public void create(MatchRecord record) {
        String now = Instant.now().toString();
        db.update("INSERT INTO matches (match_id, table_code, seed, seats_json, status, forge_revision, winner_seat, "
                        + "clock_seconds, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                record.matchId(), record.tableCode(), record.seed(), Json.GSON.toJson(record.seats(), SEATS),
                record.status(), record.forgeRevision(), record.winnerSeat(), record.clockSeconds(),
                record.createdAt().toString(), now);
    }

    @Override
    public Optional<MatchRecord> find(String matchId) {
        return db.one("SELECT * FROM matches WHERE match_id = ?", SqliteMatchJournal::record, matchId);
    }

    @Override
    public Optional<MatchRecord> findOpenByTable(String tableCode) {
        return db.one("SELECT * FROM matches WHERE table_code = ? AND status NOT IN ('finished', 'error', 'abandoned') "
                + "ORDER BY created_at DESC LIMIT 1", SqliteMatchJournal::record, tableCode);
    }

    @Override
    public Optional<MatchRecord> findLatestByTable(String tableCode) {
        return db.one("SELECT * FROM matches WHERE table_code = ? ORDER BY created_at DESC LIMIT 1",
                SqliteMatchJournal::record, tableCode);
    }

    @Override
    public void append(String matchId, JournalEntry entry) {
        db.update("INSERT INTO match_choices (match_id, seq, seat, prompt_id, option_id, option_key, bank_after_ms) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                matchId, entry.seq(), entry.seat(), entry.promptId(), entry.optionId(), entry.optionKey(),
                entry.bankAfterMs());
    }

    @Override
    public List<JournalEntry> entries(String matchId) {
        return db.query("SELECT * FROM match_choices WHERE match_id = ? ORDER BY seq", row -> new JournalEntry(
                row.getInt("seq"), row.getInt("seat"), row.getLong("prompt_id"), row.getInt("option_id"),
                row.getString("option_key"), row.isNull("bank_after_ms") ? null : row.getLong("bank_after_ms")), matchId);
    }

    @Override
    public void setStatus(String matchId, String status) {
        db.update("UPDATE matches SET status = ?, updated_at = ? WHERE match_id = ?", status, Instant.now().toString(),
                matchId);
    }

    @Override
    public void finish(String matchId, Integer winnerSeat) {
        db.update("UPDATE matches SET status = 'finished', winner_seat = ?, updated_at = ? WHERE match_id = ?",
                winnerSeat, Instant.now().toString(), matchId);
    }

    private static MatchRecord record(SqlDriver.Columns row) {
        List<SeatSpec> seats = Json.GSON.fromJson(row.getString("seats_json"), SEATS);
        return new MatchRecord(row.getString("match_id"), row.getString("table_code"), row.getLong("seed"), seats,
                row.getString("status"), Instant.parse(row.getString("created_at")), row.getString("forge_revision"),
                row.isNull("winner_seat") ? null : row.getInt("winner_seat"),
                row.isNull("clock_seconds") ? null : row.getInt("clock_seconds"));
    }
}
