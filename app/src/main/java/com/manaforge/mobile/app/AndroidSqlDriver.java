package com.manaforge.mobile.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteProgram;
import android.database.sqlite.SQLiteStatement;

import com.manaforge.mobile.store.Db;
import com.manaforge.mobile.store.SqlDriver;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** SQLite through Android's own library. Arguments keep their types (rawQuery would turn them all into text). */
final class AndroidSqlDriver implements SqlDriver {

    private final SQLiteDatabase db;

    AndroidSqlDriver(File file) {
        file.getAbsoluteFile().getParentFile().mkdirs();
        db = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null,
                SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.CREATE_IF_NECESSARY);
        db.enableWriteAheadLogging();
        db.setForeignKeyConstraintsEnabled(true);
        try (Cursor ignored = db.rawQuery("PRAGMA synchronous=FULL", null)) {
            ignored.moveToFirst();
        }
    }

    @Override
    public void execute(String sql) {
        db.execSQL(sql);
    }

    @Override
    public int update(String sql, Object[] args) {
        try (SQLiteStatement statement = db.compileStatement(sql)) {
            bind(statement, args);
            return statement.executeUpdateDelete();
        }
    }

    @Override
    public long insert(String sql, Object[] args) {
        try (SQLiteStatement statement = db.compileStatement(sql)) {
            bind(statement, args);
            return statement.executeInsert();
        }
    }

    @Override
    public <T> List<T> query(String sql, Object[] args, Db.Row<T> mapper) {
        try (Cursor cursor = db.rawQueryWithFactory((database, driver, table, query) -> {
            bind(query, args);
            return new SQLiteCursor(driver, table, query);
        }, sql, null, null)) {
            Columns columns = new CursorColumns(cursor);
            var out = new ArrayList<T>(cursor.getCount());
            while (cursor.moveToNext()) {
                out.add(mapper.read(columns));
            }
            return out;
        }
    }

    @Override
    public void begin() {
        db.beginTransaction();
    }

    @Override
    public void commit() {
        db.setTransactionSuccessful();
        db.endTransaction();
    }

    @Override
    public void rollback() {
        db.endTransaction();
    }

    @Override
    public void close() {
        db.close();
    }

    private static void bind(SQLiteProgram program, Object[] args) {
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            int index = i + 1;
            if (arg == null) {
                program.bindNull(index);
            } else if (arg instanceof Boolean flag) {
                program.bindLong(index, flag ? 1 : 0);
            } else if (arg instanceof Float || arg instanceof Double) {
                program.bindDouble(index, ((Number) arg).doubleValue());
            } else if (arg instanceof Number number) {
                program.bindLong(index, number.longValue());
            } else if (arg instanceof byte[] bytes) {
                program.bindBlob(index, bytes);
            } else {
                program.bindString(index, arg.toString());
            }
        }
    }

    /** JDBC-style columns over a cursor: indexes start at 1. The name-to-index map is built once per cursor. */
    private static final class CursorColumns implements Columns {
        private final Cursor cursor;
        private Map<String, Integer> indexes;

        CursorColumns(Cursor cursor) {
            this.cursor = cursor;
        }

        @Override
        public String getString(int column) {
            return cursor.getString(column - 1);
        }

        @Override
        public String getString(String column) {
            return cursor.getString(index(column));
        }

        @Override
        public int getInt(int column) {
            return cursor.getInt(column - 1);
        }

        @Override
        public int getInt(String column) {
            return cursor.getInt(index(column));
        }

        @Override
        public long getLong(int column) {
            return cursor.getLong(column - 1);
        }

        @Override
        public long getLong(String column) {
            return cursor.getLong(index(column));
        }

        @Override
        public double getDouble(String column) {
            return cursor.getDouble(index(column));
        }

        @Override
        public boolean isNull(int column) {
            return cursor.isNull(column - 1);
        }

        @Override
        public boolean isNull(String column) {
            return cursor.isNull(index(column));
        }

        private int index(String column) {
            Map<String, Integer> map = indexes;
            if (map == null) {
                String[] names = cursor.getColumnNames();
                map = new HashMap<>(names.length * 2);
                for (int i = 0; i < names.length; i++) {
                    map.put(names[i], i);
                }
                indexes = map;
            }
            Integer index = map.get(column);
            // Keep the cursor's own exception for a column the query did not select.
            return index == null ? cursor.getColumnIndexOrThrow(column) : index;
        }
    }
}
