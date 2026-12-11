package com.manaforge.mobile.store;

import com.manaforge.engine.api.EngineTypes.JournalEntry;
import com.manaforge.engine.api.EngineTypes.MatchRecord;
import com.manaforge.engine.api.MatchJournal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** A journal that keeps nothing across restarts. For the benchmark, which never replays. */
public final class MemoryJournal implements MatchJournal {

    private final Map<String, MatchRecord> records = new HashMap<>();
    private final Map<String, List<JournalEntry>> entries = new HashMap<>();

    @Override
    public synchronized void create(MatchRecord record) {
        records.put(record.matchId(), record);
        entries.put(record.matchId(), new ArrayList<>());
    }

    @Override
    public synchronized Optional<MatchRecord> find(String matchId) {
        return Optional.ofNullable(records.get(matchId));
    }

    @Override
    public synchronized Optional<MatchRecord> findOpenByTable(String tableCode) {
        return records.values().stream()
                .filter(record -> tableCode.equals(record.tableCode()) && isOpen(record.status()))
                .findFirst();
    }

    @Override
    public synchronized Optional<MatchRecord> findLatestByTable(String tableCode) {
        return records.values().stream()
                .filter(record -> tableCode.equals(record.tableCode()))
                .max(Comparator.comparing(MatchRecord::createdAt));
    }

    @Override
    public synchronized void append(String matchId, JournalEntry entry) {
        entries.get(matchId).add(entry);
    }

    @Override
    public synchronized List<JournalEntry> entries(String matchId) {
        return List.copyOf(entries.getOrDefault(matchId, List.of()));
    }

    @Override
    public synchronized void setStatus(String matchId, String status) {
        records.computeIfPresent(matchId, (id, record) -> withStatus(record, status, record.winnerSeat()));
    }

    @Override
    public synchronized void finish(String matchId, Integer winnerSeat) {
        records.computeIfPresent(matchId, (id, record) -> withStatus(record, "finished", winnerSeat));
    }

    /** Open means the match can still take choices: not finished, stopped by an error, or abandoned. */
    public static boolean isOpen(String status) {
        return !"finished".equals(status) && !"error".equals(status) && !"abandoned".equals(status);
    }

    private static MatchRecord withStatus(MatchRecord record, String status, Integer winnerSeat) {
        return new MatchRecord(record.matchId(), record.tableCode(), record.seed(), record.seats(), status,
                record.createdAt(), record.forgeRevision(), winnerSeat, record.clockSeconds());
    }
}
