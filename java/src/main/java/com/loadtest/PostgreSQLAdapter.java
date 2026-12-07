package com.loadtest;

import java.sql.*;
import java.util.Locale;

/**
 * PostgreSQL JDBC 어댑터 (HikariCP 기반)
 */
public class PostgreSQLAdapter extends AbstractDatabaseAdapter {

    @Override
    public String buildJdbcUrl(DatabaseConfig config) {
        return String.format("jdbc:postgresql://%s:%d/%s",
                config.getHost(),
                config.getDefaultPort(),
                config.getDatabase());
    }

    @Override
    public String getDriverClassName() {
        return "org.postgresql.Driver";
    }

    @Override
    public long executeInsert(Connection conn, String tableName, String threadId, String randomData) throws SQLException {
        String table = table(tableName);
        String sql = "INSERT INTO " + table + " (thread_id, value_col, random_data, created_at) "
                + "VALUES (?, ?, ?, CURRENT_TIMESTAMP) RETURNING id";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, threadId);
            ps.setString(2, "TEST_" + threadId);
            ps.setString(3, randomData);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        }
        return -1;
    }

    @Override
    public int executeBatchInsert(Connection conn, String tableName, String threadId, int batchSize) throws SQLException {
        String table = table(tableName);
        String sql = "INSERT INTO " + table + " (thread_id, value_col, random_data, created_at) "
                + "VALUES (?, ?, ?, CURRENT_TIMESTAMP)";
        String randomData = generateRandomData(500);

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < batchSize; i++) {
                ps.setString(1, threadId);
                ps.setString(2, "TEST_" + threadId);
                ps.setString(3, randomData);
                ps.addBatch();
            }
            ps.executeBatch();
        }
        return batchSize;
    }

    @Override
    public Object[] executeSelect(Connection conn, String tableName, long recordId) throws SQLException {
        String table = table(tableName);
        String sql = "SELECT id, thread_id, value_col FROM " + table + " WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, recordId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new Object[]{rs.getLong(1), rs.getString(2), rs.getString(3)};
                }
            }
        }
        return null;
    }

    @Override
    public Object[] executeRandomSelect(Connection conn, String tableName, long minId, long maxId) throws SQLException {
        long recordId = getRandomId(minId, maxId);
        if (recordId <= 0) {
            return null;
        }
        return executeSelect(conn, tableName, recordId);
    }

    @Override
    public boolean executeUpdate(Connection conn, String tableName, long recordId) throws SQLException {
        String table = table(tableName);
        String sql = "UPDATE " + table + " SET value_col = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, "UPDATED_" + recordId);
            ps.setLong(2, recordId);
            return ps.executeUpdate() > 0;
        }
    }

    @Override
    public boolean executeDelete(Connection conn, String tableName, long recordId) throws SQLException {
        String table = table(tableName);
        String sql = "DELETE FROM " + table + " WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, recordId);
            return ps.executeUpdate() > 0;
        }
    }

    @Override
    public void setNextId(Connection conn, String tableName, long nextId) throws SQLException {
        requireNextId(nextId);
        String table = table(tableName);
        String sql = "SELECT setval(pg_get_serial_sequence(current_schema() || '.' || ?, 'id'), ?, false)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, table);
            ps.setLong(2, nextId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getObject(1) == null) {
                    throw new SQLException("No serial sequence for table " + table);
                }
            }
        }
        conn.commit();
        logger.info("PostgreSQL sequence for {} next value set to {}", table, nextId);
    }

    @Override
    public String getDDL(String tableName, DatabaseConfig config) {
        String table = table(tableName);
        return "-- PostgreSQL DDL\n" + tableSql(table, config.isIoIntensive()) + ";\n" + indexSql(table) + ";\n";
    }

    @Override
    public void setupSchema(Connection conn, String tableName, DatabaseConfig config) throws SQLException {
        String table = table(tableName);
        try (Statement stmt = conn.createStatement()) {
            if (tableExists(conn, table)) {
                logger.info("PostgreSQL table {} already exists - reusing", table);
            } else {
                stmt.execute(tableSql(table, config.isIoIntensive()));
                stmt.execute(indexSql(table));
                logger.info("PostgreSQL table {} created", table);
            }
            conn.commit();
        }
    }

    @Override
    public void truncateTable(Connection conn, String tableName) throws SQLException {
        String table = table(tableName);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("TRUNCATE TABLE " + table + " RESTART IDENTITY");
            conn.commit();
            logger.info("PostgreSQL table {} truncated and identity reset to 1", table);
        }
    }

    private static String tableSql(String table, boolean ioIntensive) {
        return "CREATE TABLE " + table + " ("
                + "id BIGSERIAL NOT NULL, "
                + "thread_id VARCHAR(50) NOT NULL, "
                + "value_col VARCHAR(200), "
                + "random_data VARCHAR(" + (ioIntensive ? "4000" : "1000") + "), "
                + "status VARCHAR(20) DEFAULT 'ACTIVE', "
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "CONSTRAINT " + TableRegistry.primaryKeyName(table) + " PRIMARY KEY (id)"
                + ")";
    }

    private static String indexSql(String table) {
        return "CREATE INDEX " + TableRegistry.threadIndexName(table)
                + " ON " + table + "(thread_id, created_at)";
    }

    private static boolean tableExists(Connection conn, String table) throws SQLException {
        String sql = "SELECT COUNT(*) FROM information_schema.tables "
                + "WHERE table_schema = current_schema() AND table_name = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        }
    }

    private static String table(String tableName) {
        return TableRegistry.validateTableName(tableName).toLowerCase(Locale.ROOT);
    }

    private static void requireNextId(long nextId) throws SQLException {
        if (nextId < 1) {
            throw new SQLException("nextId must be positive: " + nextId);
        }
    }
}
