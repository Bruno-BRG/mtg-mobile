package com.manaforge.mobile.store;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** SQLite through sqlite-jdbc, for the desktop runner and the tests. */
public final class JdbcDriver implements SqlDriver {

    private final Connection connection;

    public JdbcDriver(File file) {
        try {
            Class.forName("org.sqlite.JDBC");
            file.getAbsoluteFile().getParentFile().mkdirs();
            connection = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA synchronous=FULL");
                statement.execute("PRAGMA foreign_keys=ON");
            }
        } catch (ClassNotFoundException | SQLException e) {
            throw new IllegalStateException("Could not open " + file, e);
        }
    }

    @Override
    public void execute(String sql) {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw failure(e, sql);
        }
    }

    @Override
    public int update(String sql, Object[] args) {
        try (PreparedStatement statement = prepare(sql, args)) {
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw failure(e, sql);
        }
    }

    @Override
    public long insert(String sql, Object[] args) {
        try (PreparedStatement statement = prepare(sql, args)) {
            statement.executeUpdate();
            try (Statement last = connection.createStatement();
                    ResultSet keys = last.executeQuery("SELECT last_insert_rowid()")) {
                return keys.next() ? keys.getLong(1) : -1;
            }
        } catch (SQLException e) {
            throw failure(e, sql);
        }
    }

    @Override
    public <T> List<T> query(String sql, Object[] args, Db.Row<T> mapper) {
        try (PreparedStatement statement = prepare(sql, args); ResultSet rows = statement.executeQuery()) {
            Columns columns = new ResultColumns(rows);
            var out = new ArrayList<T>();
            while (rows.next()) {
                out.add(mapper.read(columns));
            }
            return out;
        } catch (SQLException e) {
            throw failure(e, sql);
        }
    }

    @Override
    public void begin() {
        try {
            connection.setAutoCommit(false);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void commit() {
        try {
            connection.commit();
            connection.setAutoCommit(true);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void rollback() {
        try {
            connection.rollback();
            connection.setAutoCommit(true);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // Closing on shutdown; nothing to do.
        }
    }

    private PreparedStatement prepare(String sql, Object[] args) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        for (int i = 0; i < args.length; i++) {
            statement.setObject(i + 1, args[i] instanceof Boolean flag ? (flag ? 1 : 0) : args[i]);
        }
        return statement;
    }

    private static IllegalStateException failure(SQLException e, String sql) {
        return new IllegalStateException(e.getMessage() + " in " + sql, e);
    }

    private record ResultColumns(ResultSet rows) implements Columns {
        @Override
        public String getString(int column) {
            return read(() -> rows.getString(column));
        }

        @Override
        public String getString(String column) {
            return read(() -> rows.getString(column));
        }

        @Override
        public int getInt(int column) {
            return read(() -> rows.getInt(column));
        }

        @Override
        public int getInt(String column) {
            return read(() -> rows.getInt(column));
        }

        @Override
        public long getLong(int column) {
            return read(() -> rows.getLong(column));
        }

        @Override
        public long getLong(String column) {
            return read(() -> rows.getLong(column));
        }

        @Override
        public double getDouble(String column) {
            return read(() -> rows.getDouble(column));
        }

        @Override
        public boolean isNull(int column) {
            return read(() -> rows.getObject(column) == null);
        }

        @Override
        public boolean isNull(String column) {
            return read(() -> rows.getObject(column) == null);
        }

        private interface Read<T> {
            T get() throws SQLException;
        }

        private static <T> T read(Read<T> read) {
            try {
                return read.get();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
