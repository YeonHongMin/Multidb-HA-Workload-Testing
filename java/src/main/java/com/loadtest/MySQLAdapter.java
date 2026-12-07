package com.loadtest;

import com.zaxxer.hikari.HikariConfig;

import java.sql.*;
import java.util.Locale;

/**
 * MySQL JDBC 어댑터 (HikariCP 기반)
 */
public class MySQLAdapter extends AbstractDatabaseAdapter {

    @Override
    protected void configureDataSourceProperties(HikariConfig hikariConfig, DatabaseConfig config) {
        // MySQL 특수 설정
        hikariConfig.addDataSourceProperty("cachePrepStmts", "true");
        hikariConfig.addDataSourceProperty("prepStmtCacheSize", "250");
        hikariConfig.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
        hikariConfig.addDataSourceProperty("useServerPrepStmts", "true");
        hikariConfig.addDataSourceProperty("rewriteBatchedStatements", "true");
    }

    @Override
    public String buildJdbcUrl(DatabaseConfig config) {
        return String.format("jdbc:mysql://%s:%d/%s?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
                config.getHost(),
                config.getDefaultPort(),
                config.getDatabase());
    }

    @Override
    public String getDriverClassName() {
        return "com.mysql.cj.jdbc.Driver";
    }

    @Override
    public long executeInsert(Connection conn, String tableName, String threadId, String randomData) throws SQLException {
        String table = table(tableName);
        String sql = "INSERT INTO " + table + " (thread_id, value_col, random_data, created_at) "
                + "VALUES (?, ?, ?, NOW())";

        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, threadId);
            ps.setString(2, "TEST_" + threadId);
            ps.setString(3, randomData);
            ps.executeUpdate();

            try (ResultSet rs = ps.getGeneratedKeys()) {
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
                + "VALUES (?, ?, ?, NOW())";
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
        String sql = "UPDATE " + table + " SET value_col = ?, updated_at = NOW() WHERE id = ?";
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
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE " + table + " AUTO_INCREMENT = " + nextId);
            conn.commit();
        }
        logger.info("MySQL table {} AUTO_INCREMENT set to {}", table, nextId);
    }

    @Override
    public String getDDL(String tableName, DatabaseConfig config) {
        String table = table(tableName);
        return "-- MySQL DDL\n" + tableSql(table, config.isIoIntensive()) + ";\n";
    }

    @Override
    public void setupSchema(Connection conn, String tableName, DatabaseConfig config) throws SQLException {
        String table = table(tableName);
        try (Statement stmt = conn.createStatement()) {
            if (tableExists(conn, table)) {
                if (config.isIoIntensive() && !ioTableMatches(conn, table)) {
                    throw new SQLException("I/O-intensive table " + table
                            + " requires InnoDB COMPACT and VARCHAR(4000) random_data");
                }
                logger.info("MySQL table {} already exists - reusing", table);
            } else {
                stmt.execute(tableSql(table, config.isIoIntensive()));
                logger.info("MySQL table {} created", table);
            }
            conn.commit();
        }
    }

    @Override
    public void truncateTable(Connection conn, String tableName) throws SQLException {
        String table = table(tableName);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("TRUNCATE TABLE " + table);
            conn.commit();
            logger.info("MySQL table {} truncated and AUTO_INCREMENT reset to 1", table);
        }
    }

    private static String tableSql(String table, boolean ioIntensive) {
        return "CREATE TABLE " + table + " ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "thread_id VARCHAR(50) NOT NULL, "
                + "value_col VARCHAR(200), "
                + "random_data VARCHAR(" + (ioIntensive ? "4000" : "1000") + "), "
                + "status VARCHAR(20) DEFAULT 'ACTIVE', "
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, "
                + "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP, "
                + "INDEX " + TableRegistry.threadIndexName(table) + " (thread_id, created_at)"
                + ") ENGINE=InnoDB" + (ioIntensive ? " ROW_FORMAT=COMPACT" : "");
    }

    private static boolean ioTableMatches(Connection conn, String table) throws SQLException {
        String sql = "SELECT COUNT(*) FROM information_schema.tables t "
                + "JOIN information_schema.columns c ON c.table_schema = t.table_schema AND c.table_name = t.table_name "
                + "WHERE t.table_schema = DATABASE() AND t.table_name = ? "
                + "AND t.engine = 'InnoDB' AND UPPER(t.row_format) = 'COMPACT' "
                + "AND c.column_name = 'random_data' AND c.character_maximum_length >= 4000";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        }
    }

    private static boolean tableExists(Connection conn, String table) throws SQLException {
        String sql = "SELECT COUNT(*) FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name = ?";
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
