package com.manaforge.mobile.store;

import java.util.List;
import java.util.Optional;

/**
 * One SQLite file. A phone has one player, so every statement takes this object's lock in turn; there is no pool.
 * The drivers open files in WAL mode with synchronous FULL, so a write is durable when its statement returns.
 */
public final class Db implements AutoCloseable {

    @FunctionalInterface
    public interface Row<T> {
        T read(SqlDriver.Columns row);
    }

    private final SqlDriver driver;

    public Db(SqlDriver driver) {
        this.driver = driver;
    }

    /** Runs a script of statements that each end with a semicolon and a line break. */
    public synchronized void script(String sql) {
        for (String part : sql.split(";\\s*\\n")) {
            if (!part.isBlank()) {
                driver.execute(part);
            }
        }
    }

    public synchronized int update(String sql, Object... args) {
        return driver.update(sql, args);
    }

    /** Runs an INSERT and answers the new row id. */
    public synchronized long insert(String sql, Object... args) {
        return driver.insert(sql, args);
    }

    public synchronized <T> List<T> query(String sql, Row<T> mapper, Object... args) {
        return driver.query(sql, args, mapper);
    }

    public <T> Optional<T> one(String sql, Row<T> mapper, Object... args) {
        List<T> rows = query(sql, mapper, args);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** Runs work in one transaction: all of it is written, or none. */
    public synchronized void transaction(Runnable work) {
        driver.begin();
        try {
            work.run();
        } catch (RuntimeException e) {
            driver.rollback();
            throw e;
        }
        driver.commit();
    }

    @Override
    public synchronized void close() {
        driver.close();
    }
}
