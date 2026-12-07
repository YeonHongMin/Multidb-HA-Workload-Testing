package com.loadtest;

import com.zaxxer.hikari.HikariConfig;

import java.sql.*;
import java.util.Locale;

/**
 * SingleStore JDBC 어댑터 (HikariCP 기반)
 * SingleStore는 MySQL 호환 프로토콜을 사용하므로 MySQL과 유사한 구조
 */
public class SingleStoreAdapter extends AbstractDatabaseAdapter {

    private static final int SINGLESTORE_MAX_POOL_SIZE = 32;

    @Override
    public void createConnectionPool(DatabaseConfig config) {
        // SingleStore 커넥션 풀 크기 제한
        int effectiveMin = Math.min(config.getMinPoolSize(), SINGLESTORE_MAX_POOL_SIZE);
        int effectiveMax = Math.min(config.getMaxPoolSize(), SINGLESTORE_MAX_POOL_SIZE);

        if (config.getMinPoolSize() > SINGLESTORE_MAX_POOL_SIZE || config.getMaxPoolSize() > SINGLESTORE_MAX_POOL_SIZE) {
            logger.warn("[SingleStore] Pool size limited to {} (requested: min={}, max={}). " +
                    "See SINGLESTORE_MAX_POOL_SIZE for details.",
                    SINGLESTORE_MAX_POOL_SIZE, config.getMinPoolSize(), config.getMaxPoolSize());
        }

        DatabaseConfig adjustedConfig = DatabaseConfig.builder()
                .dbType(config.getDbType())
                .host(config.getHost())
                .port(config.getPort())
                .database(config.getDatabase())
                .sid(config.getSid())
                .serviceName(config.getServiceName())
                .jdbcUrl(config.getJdbcUrl())
                .user(config.getUser())
                .password(config.getPassword())
                .driverPath(config.getDriverPath())
                .minPoolSize(effectiveMin)
                .maxPoolSize(effectiveMax)
                .maxLifetimeSeconds(config.getMaxLifetimeSeconds())
                .leakDetectionThresholdSeconds(config.getLeakDetectionThresholdSeconds())
                .idleCheckIntervalSeconds(config.getIdleCheckIntervalSeconds())
                .idleTimeoutSeconds(config.getIdleTimeoutSeconds())
                .keepaliveTimeSeconds(config.getKeepaliveTimeSeconds())
                .connectionTimeoutMs(config.getConnectionTimeoutMs())
                .validationTimeoutMs(config.getValidationTimeoutMs())
                .tableCount(config.getTableCount())
                .preloadRows(config.getPreloadRows())
                .updatePct(config.getUpdatePct())
                .tablespace(config.getTablespace())
                .ioIntensive(config.isIoIntensive())
                .workUnit(config.getWorkUnit())
                .build();

        super.createConnectionPool(adjustedConfig);
    }

    @Override
    protected void configureDataSourceProperties(HikariConfig hikariConfig, DatabaseConfig config) {
        // SingleStore 특수 설정 (MySQL 호환)
        hikariConfig.addDataSourceProperty("cachePrepStmts", "true");
        hikariConfig.addDataSourceProperty("prepStmtCacheSize", "250");
        hikariConfig.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
        hikariConfig.addDataSourceProperty("useServerPrepStmts", "true");
        hikariConfig.addDataSourceProperty("rewriteBatchedStatements", "true");
    }

    @Override
    public String buildJdbcUrl(DatabaseConfig config) {
        return String.format("jdbc:singlestore://%s:%d/%s?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
                config.getHost(),
                config.getDefaultPort(),
                config.getDatabase());
    }

    @Override
    public String getDriverClassName() {
        return "com.singlestore.jdbc.Driver";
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
        logger.info("SingleStore table {} AUTO_INCREMENT set to {}", table, nextId);
    }

    @Override
    public String getDDL(String tableName, DatabaseConfig config) {
        String table = table(tableName);
        return "-- SingleStore DDL\n" + tableSql(table, config.isIoIntensive()) + ";\n";
    }

    @Override
    public void setupSchema(Connection conn, String tableName, DatabaseConfig config) throws SQLException {
        String table = table(tableName);
        try (Statement stmt = conn.createStatement()) {
            if (tableExists(conn, table)) {
                logger.info("SingleStore table {} already exists - reusing", table);
            } else {
                stmt.execute(tableSql(table, config.isIoIntensive()));
                logger.info("SingleStore table {} created", table);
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
            logger.info("SingleStore table {} truncated and AUTO_INCREMENT reset to 1", table);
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
                + "KEY " + TableRegistry.threadIndexName(table) + " (thread_id, created_at)"
                + ")";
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
