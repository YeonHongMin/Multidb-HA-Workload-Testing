package com.loadtest;

import java.sql.*;
import java.util.Locale;

/**
 * SQL Server JDBC 어댑터 (HikariCP 기반)
 */
public class SQLServerAdapter extends AbstractDatabaseAdapter {

    @Override
    public String buildJdbcUrl(DatabaseConfig config) {
        return String.format("jdbc:sqlserver://%s:%d;databaseName=%s;encrypt=false;trustServerCertificate=true",
                config.getHost(),
                config.getDefaultPort(),
                config.getDatabase());
    }

    @Override
    public String getDriverClassName() {
        return "com.microsoft.sqlserver.jdbc.SQLServerDriver";
    }

    @Override
    public long executeInsert(Connection conn, String tableName, String threadId, String randomData) throws SQLException {
        String table = table(tableName);
        String sql = "INSERT INTO " + table + " (thread_id, value_col, random_data, created_at) "
                + "VALUES (?, ?, ?, GETDATE())";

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
                + "VALUES (?, ?, ?, GETDATE())";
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
    public void executePreloadBatch(Connection conn, String tableName, long firstId,
                                    int batchSize, String threadId) throws SQLException {
        String table = table(tableName);
        setIdentityInsert(conn, table, true);
        SQLException preloadError = null;
        try {
            super.executePreloadBatch(conn, table, firstId, batchSize, threadId);
        } catch (SQLException e) {
            preloadError = e;
            throw e;
        } finally {
            try {
                setIdentityInsert(conn, table, false);
            } catch (SQLException offError) {
                if (preloadError != null) {
                    preloadError.addSuppressed(offError);
                } else {
                    throw offError;
                }
            }
        }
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
        String sql = "UPDATE " + table + " SET value_col = ?, updated_at = GETDATE() WHERE id = ?";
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
        // 행이 있는 테이블에서 RESEED 값은 마지막 identity다. 다음 INSERT는 reseed + 1이다.
        long reseed = nextId - 1;
        try (Statement stmt = conn.createStatement()) {
            boolean hasResult = stmt.execute("DBCC CHECKIDENT ('" + table + "', RESEED, " + reseed + ")");
            if (hasResult) {
                try (ResultSet rs = stmt.getResultSet()) {
                    // DBCC 결과 행을 소비한다.
                }
            }
            conn.commit();
        }
        logger.info("SQL Server table {} identity next value set to {}", table, nextId);
    }

    @Override
    public String getDDL(String tableName, DatabaseConfig config) {
        String table = table(tableName);
        return "-- SQL Server DDL\n" + tableSql(table, config.isIoIntensive()) + ";\n" + indexSql(table) + ";\n";
    }

    @Override
    public void setupSchema(Connection conn, String tableName, DatabaseConfig config) throws SQLException {
        String table = table(tableName);
        try (Statement stmt = conn.createStatement()) {
            if (tableExists(conn, table)) {
                logger.info("SQL Server table {} already exists - reusing", table);
            } else {
                stmt.execute(tableSql(table, config.isIoIntensive()));
                stmt.execute(indexSql(table));
                logger.info("SQL Server table {} created", table);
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
            logger.info("SQL Server table {} truncated and IDENTITY reset to 1", table);
        }
    }

    private static void setIdentityInsert(Connection conn, String table, boolean enabled) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("SET IDENTITY_INSERT " + table + (enabled ? " ON" : " OFF"));
        }
    }

    private static String tableSql(String table, boolean ioIntensive) {
        return "CREATE TABLE " + table + " ("
                + "id BIGINT IDENTITY(1,1) NOT NULL, "
                + "thread_id NVARCHAR(50) NOT NULL, "
                + "value_col NVARCHAR(200), "
                + "random_data " + (ioIntensive ? "VARCHAR(4000)" : "NVARCHAR(1000)") + ", "
                + "status NVARCHAR(20) DEFAULT 'ACTIVE', "
                + "created_at DATETIME2 DEFAULT GETDATE(), "
                + "updated_at DATETIME2 DEFAULT GETDATE(), "
                + "CONSTRAINT " + TableRegistry.primaryKeyName(table) + " PRIMARY KEY (id)"
                + ")";
    }

    private static String indexSql(String table) {
        return "CREATE INDEX " + TableRegistry.threadIndexName(table)
                + " ON " + table + "(thread_id, created_at)";
    }

    private static boolean tableExists(Connection conn, String table) throws SQLException {
        String sql = "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                + "WHERE TABLE_CATALOG = DB_NAME() AND TABLE_SCHEMA = SCHEMA_NAME() AND TABLE_NAME = ?";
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
