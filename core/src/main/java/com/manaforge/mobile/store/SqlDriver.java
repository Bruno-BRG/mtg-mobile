package com.manaforge.mobile.store;

import java.util.List;

/**
 * One open SQLite file. The desktop runner and the tests use sqlite-jdbc ({@link JdbcDriver}); the Android app uses
 * the system's SQLite, because sqlite-jdbc ships no Android libraries. {@link Db} serialises every call.
 */
public interface SqlDriver extends AutoCloseable {

    /** One result row. Column indexes start at 1, as in JDBC. */
    interface Columns {
        String getString(int column);

        String getString(String column);

        int getInt(int column);

        int getInt(String column);

        long getLong(int column);

        long getLong(String column);

        double getDouble(String column);

        boolean isNull(int column);

        boolean isNull(String column);
    }

    /** Runs one statement without arguments that answers no rows (schema scripts). */
    void execute(String sql);

    int update(String sql, Object[] args);

    /** Runs an INSERT and answers the new row id. */
    long insert(String sql, Object[] args);

    <T> List<T> query(String sql, Object[] args, Db.Row<T> mapper);

    void begin();

    void commit();

    void rollback();

    @Override
    void close();
}
